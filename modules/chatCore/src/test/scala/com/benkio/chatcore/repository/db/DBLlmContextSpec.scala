package com.benkio.chatcore.repository.db

import cats.effect.IO
import cats.effect.Resource
import cats.syntax.all.*
import com.benkio.chatcore.model.ChatId
import com.benkio.chatcore.model.Platform
import com.benkio.chatcore.model.SBotInfo.SBotId
import com.benkio.chatcore.paths.SBotPaths
import com.benkio.chatcore.Logger.given
import doobie.implicits.*
import doobie.util.fragment.Fragment
import doobie.Transactor
import munit.CatsEffectSuite

import java.nio.file.Files
import java.nio.file.Path
import scala.concurrent.duration.*
import scala.util.Using

/** Exercises the doobie LLM context window and its TTL against the real Flyway migration files: the table and the
  * queries must agree with what the migration creates.
  */
class DBLlmContextSpec extends CatsEffectSuite {

  private val botA      = SBotId("bot-a")
  private val botB      = SBotId("bot-b")
  private val chat      = ChatId(Platform.Telegram, "-100123")
  private val otherChat = ChatId(Platform.Irc, "#sbots")

  private def tempDb: Resource[IO, Transactor[IO]] =
    Resource
      .make(IO.blocking {
        val dir = Files.createTempDirectory("sbots-llm-db-test")
        val db  = dir.resolve("test.sqlite")
        (dir, db)
      }) { case (dir, _) =>
        IO.blocking {
          def deleteRec(x: Path): Unit = {
            if Files.isDirectory(x) then {
              val s = Files.list(x)
              try s.forEach(deleteRec)
              finally s.close()
            }
            Files.deleteIfExists(x)
            ()
          }
          deleteRec(dir)
        }
      }
      .map { case (_, db) =>
        Transactor.fromDriverManager[IO](
          "org.sqlite.JDBC",
          s"jdbc:sqlite:${db.toAbsolutePath.toString}",
          None
        )
      }

  private val migrationsDir: Path =
    SBotPaths.repoRoot
      .resolve("modules")
      .resolve("botDB")
      .resolve("src")
      .resolve("main")
      .resolve("resources")
      .resolve("db")
      .resolve("migrations")

  private def sqlStatements(fileContent: String): List[String] =
    fileContent.linesIterator
      .map(_.trim)
      .filterNot(_.startsWith("--"))
      .mkString("\n")
      .split(';')
      .toList
      .map(_.trim)
      .filter(_.nonEmpty)

  private def setupSchema(xa: Transactor[IO]): IO[Unit] =
    IO.blocking {
      Using.resource(Files.list(migrationsDir)) { stream =>
        stream
          .filter(path => path.getFileName.toString.endsWith(".sql"))
          .toArray
          .map(_.asInstanceOf[Path])
          .toList
          .sortBy(_.getFileName.toString.stripPrefix("V").takeWhile(_.isDigit).toInt)
      }
    }.flatMap(_.traverse_ { path =>
      for {
        content <- IO.blocking(Files.readString(path))
        _       <- sqlStatements(content).traverse_(statement => Fragment.const(statement).update.run.transact(xa).void)
      } yield ()
    })

  private def contextWith(
      xa: Transactor[IO],
      bot: SBotId,
      clock: cats.effect.Ref[IO, Long],
      size: Int,
      ttl: FiniteDuration
  ) =
    DBLlmContext[IO](xa, bot, size, ttl, 1.hour, clock.get)

  test("window gives the last N messages of the chat, oldest first") {
    tempDb.use { xa =>
      for {
        _     <- setupSchema(xa)
        clock <- IO.ref(100L)
        ctx   <- contextWith(xa = xa, bot = botA, clock = clock, size = 3, ttl = 1.hour)
        _     <- (1 to 5).toList.traverse_(i => clock.update(_ + 1) *> ctx.append(chat, "user", s"m$i"))
        win   <- ctx.window(chat)
      } yield assertEquals(win.map(_.content), List("m3", "m4", "m5"))
    }
  }

  test("window keeps the insertion order of messages stored in the same second") {
    tempDb.use { xa =>
      for {
        _     <- setupSchema(xa)
        clock <- IO.ref(100L)
        ctx   <- contextWith(xa = xa, bot = botA, clock = clock, size = 10, ttl = 1.hour)
        _     <- ctx.append(chat, "user", "question")
        _     <- ctx.append(chat, "assistant", "answer")
        win   <- ctx.window(chat)
      } yield assertEquals(win.map(e => (e.role, e.content)), List("user" -> "question", "assistant" -> "answer"))
    }
  }

  test("window is kept apart per chat, platform and bot") {
    tempDb.use { xa =>
      for {
        _     <- setupSchema(xa)
        clock <- IO.ref(100L)
        ctxA  <- contextWith(xa = xa, bot = botA, clock = clock, size = 10, ttl = 1.hour)
        ctxB  <- contextWith(xa = xa, bot = botB, clock = clock, size = 10, ttl = 1.hour)
        _     <- ctxA.append(chat, "user", "a")
        _     <- ctxA.append(otherChat, "user", "other chat")
        _     <- ctxB.append(chat, "user", "other bot")
        winA  <- ctxA.window(chat)
        winO  <- ctxA.window(otherChat)
        winB  <- ctxB.window(chat)
      } yield {
        assertEquals(winA.map(_.content), List("a"))
        assertEquals(winO.map(_.content), List("other chat"))
        assertEquals(winB.map(_.content), List("other bot"))
      }
    }
  }

  test("rows older than the TTL are not in the window and are deleted lazily on append") {
    tempDb.use { xa =>
      for {
        _      <- setupSchema(xa)
        clock  <- IO.ref(100L)
        ctx    <- contextWith(xa = xa, bot = botA, clock = clock, size = 10, ttl = 60.seconds)
        _      <- ctx.append(chat, "user", "old")
        _      <- clock.set(150L)
        _      <- ctx.append(chat, "user", "recent")
        _      <- clock.set(170L) // "old" is now 70s old: expired, but the hourly cleanup already ran at 100
        win    <- ctx.window(chat)
        before <- sql"SELECT COUNT(*) FROM llm_context".query[Int].unique.transact(xa)
        _      <- clock.set(100L + 3600L)
        _      <- ctx.append(chat, "user", "new")
        after  <- sql"SELECT COUNT(*) FROM llm_context".query[Int].unique.transact(xa)
        win2   <- ctx.window(chat)
      } yield {
        assertEquals(win.map(_.content), List("recent"))
        assertEquals(before, 2)
        assertEquals(after, 1)
        assertEquals(win2.map(_.content), List("new"))
      }
    }
  }

  test("deleteOlderThan forgets only the older rows") {
    tempDb.use { xa =>
      for {
        _       <- setupSchema(xa)
        clock   <- IO.ref(100L)
        ctx     <- contextWith(xa = xa, bot = botA, clock = clock, size = 10, ttl = 1.day)
        _       <- ctx.append(chat, "user", "old")
        _       <- clock.set(200L)
        _       <- ctx.append(chat, "user", "kept")
        deleted <- ctx.deleteOlderThan(150L)
        win     <- ctx.window(chat)
      } yield {
        assertEquals(deleted, 1)
        assertEquals(win.map(_.content), List("kept"))
      }
    }
  }
}
