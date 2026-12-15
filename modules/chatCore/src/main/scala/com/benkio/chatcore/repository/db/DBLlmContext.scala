package com.benkio.chatcore.repository.db

import cats.effect.kernel.Ref
import cats.effect.Async
import cats.implicits.*
import cats.Applicative
import com.benkio.chatcore.config.LlmContextConfig
import com.benkio.chatcore.model.ChatId
import com.benkio.chatcore.model.SBotInfo.SBotId
import doobie.*
import doobie.implicits.*
import log.effect.LogWriter

import java.time.Instant
import scala.concurrent.duration.*

/** The retained context of the chats of a bot (#1668): the messages stored in `llm_context`, read back as a window of
  * the last ones. The bot id is fixed when the implementation is built, like the other bot-scoped repositories.
  */
trait DBLlmContext[F[_]] {

  /** Stores a message of the chat's context, stamped with the current time. */
  def append(chatId: ChatId, role: String, content: String): F[Unit]

  /** The last messages of the chat, at most the window size, from the oldest to the newest. Expired rows are never part
    * of it.
    */
  def window(chatId: ChatId): F[List[DBLlmContext.Entry]]

  /** Forgets the context rows created before the given time (epoch seconds), gives back how many. */
  def deleteOlderThan(epochSeconds: Long): F[Int]
}

object DBLlmContext {

  final case class Entry(role: String, content: String, createdAt: Long)

  /** Does nothing and keeps no context. */
  def noop[F[_]: Applicative]: DBLlmContext[F] = new DBLlmContext[F] {
    override def append(chatId: ChatId, role: String, content: String): F[Unit] = ().pure[F]
    override def window(chatId: ChatId): F[List[Entry]]                         = List.empty[Entry].pure[F]
    override def deleteOlderThan(epochSeconds: Long): F[Int]                    = 0.pure[F]
  }

  /** The old rows are deleted lazily while appending, at most once per `cleanupInterval`, so no background job is
    * needed; reads also skip the rows older than the retention, so a due cleanup never changes what the window shows.
    */
  def apply[F[_]: Async](
      transactor: Transactor[F],
      botId: SBotId,
      config: LlmContextConfig
  )(using log: LogWriter[F]): F[DBLlmContext[F]] =
    apply(
      transactor = transactor,
      botId = botId,
      windowSize = config.windowSize,
      retention = config.retention,
      cleanupInterval = config.cleanupInterval,
      now = Async[F].delay(Instant.now().getEpochSecond)
    )

  /** The clock is injectable to test the TTL without waiting. */
  def apply[F[_]: Async](
      transactor: Transactor[F],
      botId: SBotId,
      windowSize: Int,
      retention: FiniteDuration,
      cleanupInterval: FiniteDuration,
      now: F[Long]
  )(using log: LogWriter[F]): F[DBLlmContext[F]] =
    Ref
      .of[F, Long](0L)
      .map(lastCleanup =>
        DBLlmContextImpl[F](transactor, botId, windowSize, retention, cleanupInterval, now, lastCleanup)
      )

  private[chatcore] class DBLlmContextImpl[F[_]: Async](
      transactor: Transactor[F],
      botId: SBotId,
      windowSize: Int,
      retention: FiniteDuration,
      cleanupInterval: FiniteDuration,
      now: F[Long],
      lastCleanup: Ref[F, Long]
  )(using log: LogWriter[F])
      extends DBLlmContext[F] {

    override def append(chatId: ChatId, role: String, content: String): F[Unit] =
      for {
        timestamp <- now
        _ <- insertQuery(chatId = chatId, botId = botId, role = role, content = content, createdAt = timestamp).run
          .transact(transactor)
        _ <- cleanupIfDue(timestamp)
      } yield ()

    override def window(chatId: ChatId): F[List[Entry]] =
      now.flatMap(timestamp =>
        windowQuery(chatId = chatId, botId = botId, notBefore = timestamp - retention.toSeconds, limit = windowSize)
          .to[List]
          .transact(transactor)
          .map(_.reverse)
      )

    override def deleteOlderThan(epochSeconds: Long): F[Int] =
      deleteOlderThanQuery(epochSeconds).run.transact(transactor)

    private def cleanupIfDue(timestamp: Long): F[Unit] = {
      val cleanup: F[Unit] =
        deleteOlderThan(timestamp - retention.toSeconds).attempt.flatMap(
          _.fold(
            e => log.error(s"DB failed to delete the old LLM context: $e"),
            deleted => log.debug(s"DB deleted $deleted LLM context rows older than $retention")
          )
        )
      lastCleanup
        .modify(last => if timestamp - last >= cleanupInterval.toSeconds then (timestamp, true) else (last, false))
        .flatMap(cleanup.whenA)
    }
  }

  def insertQuery(chatId: ChatId, botId: SBotId, role: String, content: String, createdAt: Long): Update0 =
    sql"""INSERT INTO llm_context (platform, chat_id, bot_id, role, content, created_at)
          VALUES (${chatId.platform.id}, ${chatId.id}, ${botId.value}, $role, $content, $createdAt)""".update

  /** Newest first; `rowid` breaks the ties of messages stored in the same second. */
  def windowQuery(chatId: ChatId, botId: SBotId, notBefore: Long, limit: Int): Query0[Entry] =
    sql"""SELECT role, content, created_at FROM llm_context
          WHERE platform = ${chatId.platform.id} AND chat_id = ${chatId.id} AND bot_id = ${botId.value}
            AND created_at >= $notBefore
          ORDER BY created_at DESC, rowid DESC
          LIMIT $limit""".query[Entry]

  def deleteOlderThanQuery(epochSeconds: Long): Update0 =
    sql"DELETE FROM llm_context WHERE created_at < $epochSeconds".update
}
