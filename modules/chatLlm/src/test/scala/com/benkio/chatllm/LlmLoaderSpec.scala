package com.benkio.chatllm

import cats.effect.IO
import cats.effect.Resource
import com.benkio.chatcore.Logger.given
import com.typesafe.config.Config
import com.typesafe.config.ConfigFactory
import munit.CatsEffectSuite
import org.llm4s.error.LLMError
import org.llm4s.http.HttpClientOptions
import org.llm4s.http.Llm4sHttpClient
import org.llm4s.llmconnect.config.TracingSettings
import org.llm4s.llmconnect.model.AssistantMessage
import org.llm4s.llmconnect.model.Completion
import org.llm4s.llmconnect.model.CompletionOptions
import org.llm4s.llmconnect.model.Conversation
import org.llm4s.llmconnect.model.StreamedChunk
import org.llm4s.llmconnect.model.TokenUsage
import org.llm4s.llmconnect.provider.MetricsRecording
import org.llm4s.llmconnect.LLMClient
import org.llm4s.llmconnect.LlmClientOptions
import org.llm4s.metrics.MetricsCollector
import org.llm4s.trace.TracingLLMClient
import org.llm4s.trace.TracingMode
import org.llm4s.types.ProviderModelTypes.ModelName
import org.llm4s.types.ProviderModelTypes.ProviderId
import org.llm4s.types.ProviderModelTypes.ProviderName
import org.llm4s.types.Result

import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import scala.collection.mutable.ListBuffer

class LlmLoaderSpec extends CatsEffectSuite {

  private final class StubClient extends LLMClient {
    override def complete(
        conversation: Conversation,
        options: CompletionOptions
    ): Either[LLMError, Completion] =
      Right(Completion("id", Instant.now(), ModelName("stub"), AssistantMessage(Some("answer"))))

    override def streamComplete(
        conversation: Conversation,
        options: CompletionOptions
    )(onChunk: StreamedChunk => Unit): Either[LLMError, Completion] = complete(conversation, options)

    override def contextWindow: Int     = 1000
    override def reserveCompletion: Int = 100
  }

  private val stubBuilder: LlmLoader.ClientBuilder =
    (_, _, _, _) => Right(new StubClient)

  private val httpResource: Resource[IO, Llm4sHttpClient] =
    Resource.fromAutoCloseable(IO(Llm4sHttpClient.create(HttpClientOptions.default)))

  private def config(mode: String, captureContent: Boolean = false): Config =
    ConfigFactory.parseString(
      s"""llm4s {
         |  defaultProvider = "gemini-free"
         |  tracing {
         |    mode = "$mode"
         |    console.captureContent = $captureContent
         |  }
         |  providers {
         |    gemini-free {
         |      provider = "gemini"
         |      model = "gemini-flash-lite-latest"
         |      apiKey = "stub-key"
         |    }
         |  }
         |}""".stripMargin
    )

  test("loadClient passes the configured metrics collector and http client to llm4s") {
    val captured                         = new AtomicReference[LlmClientOptions]()
    val metrics                          = LogMetricsCollector(_ => ())
    val builder: LlmLoader.ClientBuilder = (_, options, _, _) => {
      val _ = captured.set(options)
      Right(new StubClient)
    }

    for {
      settings <- LlmLoader.loadSettings[IO](config("noop"))
      _        <- httpResource.use { http =>
        LlmLoader.loadClientWith[IO](settings, http, None, metrics, builder).use_
      }
    } yield {
      val options = captured.get()
      assert(options != null, "the client builder was not called")
      assert(options.metrics.asInstanceOf[AnyRef] eq metrics, options)
      assert(options.httpClient.isDefined, options)
    }
  }

  test("a provider call through the loader's collector emits event=request without message content") {
    val lines   = ListBuffer.empty[String]
    val metrics = LogMetricsCollector(lines += _)

    // A minimal llm4s-style client: the real provider clients record calls through MetricsRecording.withMetrics,
    // using the collector handed to LlmClientOptions by the loader.
    val recordingBuilder: LlmLoader.ClientBuilder = (_, options, _, _) =>
      Right(new LLMClient with MetricsRecording {
        protected override def metrics: MetricsCollector = options.metrics

        override def complete(
            conversation: Conversation,
            options: CompletionOptions
        ): Either[LLMError, Completion] =
          withMetrics(
            ProviderId("gemini-free"),
            ModelName("gemini-flash"),
            Result.success(Completion("id", Instant.now(), ModelName("stub"), AssistantMessage(Some("secret answer")))),
            (_: Completion) => Option.empty[TokenUsage],
            (_: Completion) => Option.empty[Double]
          )

        override def streamComplete(
            conversation: Conversation,
            options: CompletionOptions
        )(onChunk: StreamedChunk => Unit): Either[LLMError, Completion] = complete(conversation, options)

        override def contextWindow: Int     = 1000
        override def reserveCompletion: Int = 100
      })

    for {
      settings <- LlmLoader.loadSettings[IO](config("noop"))
      _        <- httpResource.use { http =>
        LlmLoader.loadClientWith[IO](settings, http, None, metrics, recordingBuilder).use { client =>
          IO(client.complete(Conversation.empty))
        }
      }
    } yield {
      assertEquals(lines.size, 1)
      assert(
        lines.head.startsWith(
          "[stats] type=llm event=request provider=gemini-free model=gemini-flash outcome=success latency_ms="
        ),
        lines.head
      )
      assert(!lines.head.contains("secret answer"), lines.head)
    }
  }

  test("loadClient keeps the original positional providerName signature") {
    for {
      settings <- LlmLoader.loadSettings[IO](config("noop"))
    } yield {
      val legacyCall: (Llm4sHttpClient, Option[ProviderName]) => Resource[IO, LLMClient] =
        (http, providerName) => LlmLoader.loadClient[IO](settings, http, providerName)
      assert(legacyCall != null)
    }
  }

  test("a non-noop tracing mode wraps provider clients while noop leaves them unwrapped") {
    def isTraced(mode: String): IO[Boolean] =
      for {
        settings <- LlmLoader.loadSettings[IO](config(mode))
        traced   <- httpResource.use { http =>
          LlmLoader
            .loadClientWith[IO](settings, http, None, MetricsCollector.noop, stubBuilder)
            .use(client => IO(client.isInstanceOf[TracingLLMClient]))
        }
      } yield traced

    for {
      noop    <- isTraced("noop")
      console <- isTraced("console")
    } yield {
      assertEquals(noop, false)
      assertEquals(console, true)
    }
  }

  test("an invalid tracing mode aborts loading before a provider client is built") {
    val called                           = new AtomicBoolean(false)
    val builder: LlmLoader.ClientBuilder = (_, _, _, _) => {
      val _ = called.set(true)
      Right(new StubClient)
    }

    for {
      settings <- LlmLoader.loadSettings[IO](config("not-a-backend"))
      _        <- httpResource.use { http =>
        LlmLoader
          .loadClientWith[IO](settings, http, None, MetricsCollector.noop, builder)
          .use_
          .intercept[LLMLoadingError]
      }
    } yield assert(!called.get(), "the client was built despite the invalid tracing mode")
  }

  test("console tracing never captures message content, even if the config asks for it") {
    val settings = TracingSettings(TracingMode.Console, Map("captureContent" -> "true"))
    assertEquals(LlmLoader.withoutContentCapture(settings).extras.get("captureContent"), Some("false"))
  }
}
