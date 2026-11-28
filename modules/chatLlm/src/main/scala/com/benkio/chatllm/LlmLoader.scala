package com.benkio.chatllm

import cats.effect.Async
import cats.effect.Resource
import cats.syntax.either.*
import cats.syntax.flatMap.*
import cats.syntax.functor.*
import cats.syntax.traverse.*
import com.typesafe.config.Config
import com.typesafe.config.ConfigFactory
import log.effect.LogWriter
import org.llm4s.config.Llm4sConfig
import org.llm4s.config.Llm4sSettings
import org.llm4s.error.LLMError
import org.llm4s.http.Llm4sHttpClient
import org.llm4s.llmconnect.config.ProviderConfig
import org.llm4s.llmconnect.config.TracingSettings
import org.llm4s.llmconnect.spi.ProviderRegistry
import org.llm4s.llmconnect.LLMClient
import org.llm4s.llmconnect.LLMConnect
import org.llm4s.llmconnect.LlmClientOptions
import org.llm4s.metrics.MetricsCollector
import org.llm4s.model.ModelRegistryService
import org.llm4s.reliability.ReliabilityConfig
import org.llm4s.trace.Tracing
import org.llm4s.trace.TracingLLMClient
import org.llm4s.trace.TracingMode
import org.llm4s.types.ProviderModelTypes.ProviderName

final case class LLMLoadingError(message: String) extends Throwable(s"Error during component loading: $message")

object LLMLoadingError {
  def fromLLMError(err: LLMError): LLMLoadingError =
    LLMLoadingError(err.message)
}

/** Loads the llm4s settings and clients from the application configuration. `Llm4sSettings.of` is private to llm4s, so
  * this is the public edge for loading them.
  */
object LlmLoader {

  private[chatllm] type ClientBuilder = (
      ProviderConfig,
      LlmClientOptions,
      ModelRegistryService,
      ProviderRegistry
  ) => Either[LLMError, LLMClient]

  private val defaultClientBuilder: ClientBuilder =
    (config, options, registry, providerRegistry) =>
      LLMConnect.getClient(config, options)(using registry, providerRegistry)

  // llm4s keeps this key private to its trace package; the deployed config uses the same name.
  private val ConsoleCaptureContentKey = "captureContent"

  def loadSettings[F[_]: Async](config: => Config = ConfigFactory.load()): F[Llm4sSettings] =
    Async[F]
      .blocking(Llm4sConfig.from(config))
      .flatMap(settings => Async[F].fromEither(settings.leftMap(LLMLoadingError.fromLLMError(_))))

  private[chatllm] def loadClients[F[_]: Async](
      settings: Llm4sSettings,
      http: Llm4sHttpClient,
      reliability: ReliabilityConfig,
      metrics: MetricsCollector
  )(using
      log: LogWriter[F]
  ): Resource[F, LlmFallbackClients] =
    for {
      _         <- Resource.eval(log.info("[LlmLoader] 🚀 Loading clients: Configs"))
      providers <- Resource.eval(
        Async[F].fromEither(
          settings
            .providerConfigs()
            .flatMap(_.toList.traverse((name, config) => config.as(name)))
            .leftMap(LLMLoadingError.fromLLMError(_))
        )
      )
      defaultProvider <- Resource.eval(
        Async[F].fromEither(settings.defaultProviderName().leftMap(LLMLoadingError.fromLLMError(_)))
      )
      _                     <- Resource.eval(log.info("[LlmLoader] 🚀 Loading clients"))
      defaultProviderClient <- loadClient[F](settings = settings, http = http, metrics = metrics)
      clients               <- providers.filterNot(_ == defaultProvider).traverse { providerName =>
        LlmLoader
          .loadClient[F](settings = settings, http = http, metrics = metrics, providerName = Some(providerName))
          .map(Some(_))
      }
      _ <- Resource.eval(log.info("[LlmLoader] 🏁 Loading clients"))
    } yield LlmFallbackClients(
      primary = defaultProviderClient,
      fallbacks = clients.flatten,
      config = reliability,
      metrics = metrics
    )

  /** Acquires one configured provider client. The caller owns the client for the lifetime of the returned Resource.
    *
    * `metrics` was appended after `providerName` so callers that pass the provider positionally keep compiling.
    */
  def loadClient[F[_]: Async](
      settings: Llm4sSettings,
      http: Llm4sHttpClient,
      providerName: Option[ProviderName] = None,
      metrics: MetricsCollector = MetricsCollector.noop
  )(using
      log: LogWriter[F]
  ): Resource[F, LLMClient] =
    loadClientWith[F](
      settings = settings,
      http = http,
      providerName = providerName,
      metrics = metrics,
      buildClient = defaultClientBuilder
    )

  /** The injection point used by the tests to see the options and the traced client without calling a real provider. */
  private[chatllm] def loadClientWith[F[_]: Async](
      settings: Llm4sSettings,
      http: Llm4sHttpClient,
      providerName: Option[ProviderName],
      metrics: MetricsCollector,
      buildClient: ClientBuilder
  )(using
      log: LogWriter[F]
  ): Resource[F, LLMClient] =
    for {
      tracingSettings <- Resource.eval(
        Async[F].blocking(settings.tracing()).flatMap { result =>
          Async[F].fromEither(result.leftMap(LLMLoadingError.fromLLMError(_)))
        }
      )
      tracing <- tracingSettings.mode match {
        case TracingMode.NoOp => Resource.pure(Option.empty[Tracing])
        case _                =>
          Resource
            .fromAutoCloseable[F, Tracing](
              Async[F]
                .blocking(Tracing.fromSettings(withoutContentCapture(tracingSettings)))
                .flatMap(result => Async[F].fromEither(result.leftMap(LLMLoadingError.fromLLMError(_))))
            )
            .map(Some(_))
      }
      client <- Resource.fromAutoCloseable {
        Async[F].flatMap(
          Async[F].blocking {
            for {
              config   <- providerName.fold(settings.defaultProvider())(settings.provider(_))
              registry <- settings.modelRegistryService()
              options = LlmClientOptions.default.withMetrics(metrics).withHttpClient(http)
              client <- buildClient(config, options, registry, ProviderRegistry.default)
            } yield tracing.fold[LLMClient](client)(traced => TracingLLMClient(client, traced, config))
          }
        ) {
          case Right(client) => Async[F].pure(client)
          case Left(err)     =>
            log.error(s"[LlmLoader] Error loading provider $providerName: ${err.message}") >> Async[F].raiseError(
              LLMLoadingError.fromLLMError(err)
            )
        }
      }
    } yield client

  /** Console tracing is useful for debugging, but it must not turn LLM conversations into log lines. Forcing the extra
    * here as well as in application.conf means a config overlay cannot re-enable content capture by accident.
    */
  private[chatllm] def withoutContentCapture(settings: TracingSettings): TracingSettings =
    settings.mode match {
      case TracingMode.Console =>
        TracingSettings(settings.mode, settings.extras.updated(ConsoleCaptureContentKey, "false"))
      case _ => settings
    }
}
