package com.benkio.chatcore

import cats.effect.kernel.Ref
import cats.effect.IO
import com.benkio.chatcore.llm.LlmSettings
import com.benkio.chatcore.mocks.FakePlatformAdapter
import com.benkio.chatcore.model.reply.Text
import com.benkio.chatcore.model.ChatId
import com.benkio.chatcore.model.Message
import com.benkio.chatcore.model.MessageId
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
        override def reply(msg: Message): IO[Option[Text]] =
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
        override def reply(msg: Message): IO[Option[Text]] =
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

  test("a failing typing action is swallowed and the LLM still answers") {
    for {
      adapter <- FakePlatformAdapter(
        capabilities = slashCommands,
        typingFailure = Some(new RuntimeException("typing down"))
      )
      (llm, asked) <- recordingLlm(Some(Text("llm answer")))
      engine = engineWith(llmEngine = Some(llm), llmSettings = llmOn)
      _       <- engine.onMessage(message("something else"))(using adapter)
      sent    <- adapter.sent.get
      askedOn <- asked.get
      typings <- adapter.typings.get
    } yield {
      assertEquals(typings, 1)
      assertEquals(sent.map(_.replyValue), List(Text("llm answer")))
      assertEquals(askedOn, List("something else"))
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
      override def reply(msg: Message): IO[Option[Text]] = IO.raiseError(new RuntimeException("llm down"))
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
}
