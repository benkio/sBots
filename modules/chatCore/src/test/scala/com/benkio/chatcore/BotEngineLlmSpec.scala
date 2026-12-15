package com.benkio.chatcore

import cats.effect.kernel.Ref
import cats.effect.IO
import com.benkio.chatcore.config.LlmContextConfig
import com.benkio.chatcore.llm.ContextMessage
import com.benkio.chatcore.llm.ContextRole
import com.benkio.chatcore.llm.LlmSettings
import com.benkio.chatcore.mocks.FakePlatformAdapter
import com.benkio.chatcore.model.reply.Text
import com.benkio.chatcore.model.ChatId
import com.benkio.chatcore.model.Mention
import com.benkio.chatcore.model.Message
import com.benkio.chatcore.model.MessageId
import com.benkio.chatcore.model.Platform
import com.benkio.chatcore.repository.db.DBLlmContext
import munit.CatsEffectSuite

/** The LLM section of the [[BotEngine]]: it asks the [[LlmEngine]] only for the messages the reactive part left
  * unanswered, and delivers the text the engine returns.
  */
class BotEngineLlmSpec extends CatsEffectSuite with BotEngineFixtures {

  /** The `/llm` switch of the chat is on: the guard lets the messages through. */
  private val llmOn: LlmSettings[IO] = new LlmSettings[IO] {
    override def enable(chat: ChatId): IO[Unit]               = IO.unit
    override def disable(chat: ChatId): IO[Unit]              = IO.unit
    override def status(chat: ChatId): IO[LlmSettings.Status] = IO.pure(LlmSettings.Status(enabled = true))
  }

  /** An LLM engine that records the messages it is asked about and answers with the given text. */
  private def recordingLlm(answer: Option[Text]): IO[(LlmEngine[IO], Ref[IO, List[String]])] =
    Ref.of[IO, List[String]](List.empty).map { asked =>
      val llm = new LlmEngine[IO] {
        override def reply(msg: Message, context: List[ContextMessage]): IO[Option[Text]] =
          asked.update(_ :+ msg.text.getOrElse("")).as(answer)
      }
      (llm, asked)
    }

  test("an unanswered message is delivered the text of the LLM as a reply to the message") {
    for {
      (llm, asked) <- recordingLlm(Some(Text("llm answer")))
      adapter      <- FakePlatformAdapter(capabilities = slashCommands)
      engine = engineWith(llmEngine = Some(llm), llmSettings = llmOn)
      _       <- engine.onMessage(message("something else"))(using adapter)
      sent    <- adapter.sent.get
      askedOn <- asked.get
    } yield {
      assertEquals(sent.map(_.replyValue), List(Text("llm answer")))
      assertEquals(sent.map(_.replyToMessage), List(true))
      assertEquals(askedOn, List("something else"))
    }
  }

  test("typing is requested before the LLM is asked") {
    for {
      adapter     <- FakePlatformAdapter(capabilities = slashCommands)
      typingAtAsk <- Ref.of[IO, List[Int]](List.empty)
      llm = new LlmEngine[IO] {
        override def reply(msg: Message, context: List[ContextMessage]): IO[Option[Text]] =
          adapter.typings.get.flatMap { count =>
            typingAtAsk.update(_ :+ count).as(Some(Text("llm answer")))
          }
      }
      engine = engineWith(llmEngine = Some(llm), llmSettings = llmOn)
      _                <- engine.onMessage(message("something else"))(using adapter)
      typings          <- adapter.typings.get
      askedAfterTyping <- typingAtAsk.get
    } yield {
      assertEquals(typings, 1)
      assertEquals(askedAfterTyping, List(1))
    }
  }

  test("no typing is requested when the LLM is not reached") {
    for {
      adapter      <- FakePlatformAdapter(capabilities = slashCommands)
      (llm, asked) <- recordingLlm(Some(Text("llm answer")))
      engine = engineWith(llmEngine = Some(llm))
      _       <- engine.onMessage(message("ciao"))(using adapter)
      _       <- engine.onMessage(message("something else"))(using adapter)
      typings <- adapter.typings.get
      askedOn <- asked.get
    } yield {
      assertEquals(typings, 0)
      assertEquals(askedOn, List.empty)
    }
  }

  test("the last interaction is logged after the LLM reply, and not when the LLM has nothing to say") {
    def postComputedAfter(answer: Option[Text]): IO[Int] = for {
      (llm, _)     <- recordingLlm(answer)
      adapter      <- FakePlatformAdapter(capabilities = slashCommands)
      postComputed <- Ref.of[IO, Int](0)
      engine = engineWith(postComputation = _ => postComputed.update(_ + 1), llmEngine = Some(llm), llmSettings = llmOn)
      _     <- engine.onMessage(message("something else"))(using adapter)
      count <- postComputed.get
    } yield count
    for {
      replied   <- postComputedAfter(Some(Text("llm answer")))
      unreplied <- postComputedAfter(None)
    } yield {
      assertEquals(replied, 1)
      assertEquals(unreplied, 0)
    }
  }

  test("an LLM with nothing to say sends nothing") {
    for {
      (llm, asked) <- recordingLlm(None)
      adapter      <- FakePlatformAdapter(capabilities = slashCommands)
      engine = engineWith(llmEngine = Some(llm), llmSettings = llmOn)
      _       <- engine.onMessage(message("something else"))(using adapter)
      sent    <- adapter.sent.get
      askedOn <- asked.get
    } yield {
      assertEquals(sent, List.empty)
      assertEquals(askedOn, List("something else"))
    }
  }

  test("a chat with the LLM off is never handed to the LLM") {
    for {
      (llm, asked) <- recordingLlm(Some(Text("llm answer")))
      adapter      <- FakePlatformAdapter(capabilities = slashCommands)
      engine = engineWith(llmEngine = Some(llm))
      _       <- engine.onMessage(message("something else"))(using adapter)
      sent    <- adapter.sent.get
      askedOn <- asked.get
    } yield {
      assertEquals(sent, List.empty)
      assertEquals(askedOn, List.empty)
    }
  }

  test("a message answered by the reactive part is not handed to the LLM") {
    for {
      (llm, asked) <- recordingLlm(Some(Text("llm answer")))
      adapter      <- FakePlatformAdapter(capabilities = slashCommands)
      engine = engineWith(llmEngine = Some(llm), llmSettings = llmOn)
      _       <- engine.onMessage(message("ciao"))(using adapter)
      sent    <- adapter.sent.get
      askedOn <- asked.get
    } yield {
      assertEquals(sent.map(_.replyValue), List(Text("hello")))
      assertEquals(askedOn, List.empty)
    }
  }

  test("a duplicate message is not handed to the LLM again") {
    for {
      (llm, asked) <- recordingLlm(Some(Text("llm answer")))
      adapter      <- FakePlatformAdapter(capabilities = slashCommands)
      engine = engineWith(llmEngine = Some(llm), llmSettings = llmOn)
      _       <- engine.onMessage(message("something else", Some(MessageId("1"))))(using adapter)
      _       <- engine.onMessage(message("something else", Some(MessageId("1"))))(using adapter)
      sent    <- adapter.sent.get
      askedOn <- asked.get
    } yield {
      assertEquals(sent.map(_.replyValue), List(Text("llm answer")))
      assertEquals(askedOn.size, 1)
    }
  }

  test("a failing LLM is swallowed: nothing is sent and the message is still handled") {
    val failing = new LlmEngine[IO] {
      override def reply(msg: Message, context: List[ContextMessage]): IO[Option[Text]] =
        IO.raiseError(new RuntimeException("llm down"))
    }
    for {
      adapter <- FakePlatformAdapter(capabilities = slashCommands)
      engine = engineWith(llmEngine = Some(failing), llmSettings = llmOn)
      result <- engine.onMessage(message("something else"))(using adapter).attempt
      sent   <- adapter.sent.get
    } yield {
      assertEquals(result, Right(()))
      assertEquals(sent, List.empty)
    }
  }

  // Retained context (#1669) ///////////////////////////////////////////////

  private final case class Stored(chatId: ChatId, role: String, content: String)

  /** A context repository that keeps what the engine appends. */
  private def recordingContext: IO[(DBLlmContext[IO], Ref[IO, List[Stored]])] =
    Ref.of[IO, List[Stored]](List.empty).map { stored =>
      val context = new DBLlmContext[IO] {
        override def append(chatId: ChatId, role: String, content: String): IO[Unit] =
          stored.update(_ :+ Stored(chatId, role, content))
        override def window(chatId: ChatId): IO[List[DBLlmContext.Entry]] =
          stored.get.map(_.filter(_.chatId == chatId).map(s => DBLlmContext.Entry(s.role, s.content, 0L)))
        override def deleteOlderThan(epochSeconds: Long): IO[Int] = IO.pure(0)
      }
      (context, stored)
    }

  private def recordedFor(msg: Message, llmEnabled: Boolean = true, answer: Option[Text] = Some(Text("llm answer"))) =
    for {
      (context, stored) <- recordingContext
      (llm, _)          <- recordingLlm(answer)
      adapter           <- FakePlatformAdapter(capabilities = slashCommands)
      engine = engineWith(
        llmEngine = Some(llm),
        llmSettings = if llmEnabled then llmOn else LlmSettings.noop[IO],
        dbLlmContext = context
      )
      _       <- engine.onMessage(msg)(using adapter)
      recoded <- stored.get
    } yield recoded

  test("the triggering message and the reply are recorded, in this order, with their roles") {
    recordedFor(msg = message("something else")).map(recorded =>
      assertEquals(
        recorded.map(s => (s.role, s.content)),
        List(("user", "something else"), ("assistant", "llm answer"))
      )
    )
  }

  test("Telegram shape: a private message with a message id is recorded") {
    recordedFor(msg = message("hi", Some(MessageId("42")))).map(recorded =>
      assertEquals(recorded.map(_.content), List("hi", "llm answer"))
    )
  }

  test("Discord shape: a mention in a guild channel is recorded") {
    val msg = message("hey bot", Some(MessageId("9"))).copy(
      chatId = ChatId(Platform.Discord, "chan"),
      chatType = "guild",
      mentions = List(Mention(name = Some("EngineBot")))
    )
    recordedFor(msg = msg).map(recorded =>
      assertEquals(
        recorded.map(s => (s.chatId.platform, s.content)),
        List((Platform.Discord, "hey bot"), (Platform.Discord, "llm answer"))
      )
    )
  }

  test("IRC shape: no message id, called by name in a channel, is recorded") {
    val msg = message("EngineBot: hello").copy(
      chatId = ChatId(Platform.Irc, "#chan"),
      chatType = "channel",
      authorId = Some("nick"),
      messageId = None
    )
    recordedFor(msg = msg).map(recorded =>
      assertEquals(
        recorded.map(s => (s.chatId.platform, s.content)),
        List((Platform.Irc, "EngineBot: hello"), (Platform.Irc, "llm answer"))
      )
    )
  }

  test("a chat with the LLM off records nothing") {
    recordedFor(msg = message("something else"), llmEnabled = false).map(recorded => assertEquals(recorded, List.empty))
  }

  test("a message not addressed to the bot in a group chat records nothing") {
    recordedFor(msg = message("chatter").copy(chatType = "group")).map(recorded => assertEquals(recorded, List.empty))
  }

  test("a message answered by the reactive part records nothing") {
    recordedFor(msg = message("ciao")).map(recorded => assertEquals(recorded, List.empty))
  }

  test("an LLM with nothing to say records only the triggering message") {
    recordedFor(msg = message("something else"), answer = None).map(recorded =>
      assertEquals(recorded.map(s => (s.role, s.content)), List(("user", "something else")))
    )
  }

  test("a failing context repository never blocks the reply") {
    val failingContext = new DBLlmContext[IO] {
      override def append(chatId: ChatId, role: String, content: String): IO[Unit] =
        IO.raiseError(new RuntimeException("db down"))
      override def window(chatId: ChatId): IO[List[DBLlmContext.Entry]] = IO.pure(List.empty)
      override def deleteOlderThan(epochSeconds: Long): IO[Int]         = IO.pure(0)
    }
    for {
      (llm, _) <- recordingLlm(Some(Text("llm answer")))
      adapter  <- FakePlatformAdapter(capabilities = slashCommands)
      engine = engineWith(llmEngine = Some(llm), llmSettings = llmOn, dbLlmContext = failingContext)
      _    <- engine.onMessage(message("something else"))(using adapter)
      sent <- adapter.sent.get
    } yield assertEquals(sent.map(_.replyValue), List(Text("llm answer")))
  }

  // Context window (#1670) /////////////////////////////////////////////////

  /** An LLM that records the context window it is given on each call. */
  private def contextRecordingLlm: IO[(LlmEngine[IO], Ref[IO, List[List[ContextMessage]]])] =
    Ref.of[IO, List[List[ContextMessage]]](List.empty).map { seen =>
      val llm = new LlmEngine[IO] {
        override def reply(msg: Message, context: List[ContextMessage]): IO[Option[Text]] =
          seen.update(_ :+ context).as(Some(Text(s"answer to ${msg.text.getOrElse("")}")))
      }
      (llm, seen)
    }

  test("the LLM gets the previous messages, oldest first, and never the current one") {
    for {
      (context, _) <- recordingContext
      (llm, seen)  <- contextRecordingLlm
      adapter      <- FakePlatformAdapter(capabilities = slashCommands)
      engine = engineWith(llmEngine = Some(llm), llmSettings = llmOn, dbLlmContext = context)
      _        <- engine.onMessage(message("first"))(using adapter)
      _        <- engine.onMessage(message("second"))(using adapter)
      contexts <- seen.get
    } yield assertEquals(
      contexts,
      List(
        List.empty,
        List(ContextMessage(ContextRole.User, "first"), ContextMessage(ContextRole.Assistant, "answer to first"))
      )
    )
  }

  test("each message of the context is cut to the configured size") {
    for {
      (context, _) <- recordingContext
      (llm, seen)  <- contextRecordingLlm
      adapter      <- FakePlatformAdapter(capabilities = slashCommands)
      engine = engineWith(
        llmEngine = Some(llm),
        llmSettings = llmOn,
        dbLlmContext = context,
        config = sBotConfig.copy(llmContext = LlmContextConfig(messageMaxChars = 4))
      )
      _        <- engine.onMessage(message("abcdefgh"))(using adapter)
      _        <- engine.onMessage(message("second"))(using adapter)
      contexts <- seen.get
    } yield assertEquals(
      contexts.last,
      List(ContextMessage(ContextRole.User, "abcd"), ContextMessage(ContextRole.Assistant, "answ"))
    )
  }

  test("a context that cannot be read gives an empty window and the reply is still sent") {
    val unreadable = new DBLlmContext[IO] {
      override def append(chatId: ChatId, role: String, content: String): IO[Unit] = IO.unit
      override def window(chatId: ChatId): IO[List[DBLlmContext.Entry]] = IO.raiseError(new RuntimeException("db down"))
      override def deleteOlderThan(epochSeconds: Long): IO[Int]         = IO.pure(0)
    }
    for {
      (llm, seen) <- contextRecordingLlm
      adapter     <- FakePlatformAdapter(capabilities = slashCommands)
      engine = engineWith(llmEngine = Some(llm), llmSettings = llmOn, dbLlmContext = unreadable)
      _        <- engine.onMessage(message("something else"))(using adapter)
      sent     <- adapter.sent.get
      contexts <- seen.get
    } yield {
      assertEquals(contexts, List(List.empty[ContextMessage]))
      assertEquals(sent.map(_.replyValue), List(Text("answer to something else")))
    }
  }
}
