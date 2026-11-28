package com.benkio.chatllm

import cats.effect.Async
import cats.syntax.either.*
import cats.syntax.flatMap.*
import com.typesafe.config.Config
import com.typesafe.config.ConfigFactory
import org.llm4s.metrics.MetricsCollector
import pureconfig.*
import pureconfig.ConfigSource

/** The llm4s observability switch, read from `llm4s.metrics` in the application configuration.
  *
  * Enabled, the clients built by [[LlmLoader]] and wrapped by [[LlmFallbackClients]] share a
  * [[LogMetricsCollector]]: llm4s records provider latency, outcome, retries and circuit-breaker transitions through
  * llm4s' [[MetricsCollector]] interface. Only provider, model, outcome and metric labels are ever written: prompts,
  * completions and chat messages never reach the collector. Disabled, both wiring points get
  * [[MetricsCollector.noop]].
  */
final case class LlmMetricsSettings(enabled: Boolean) derives ConfigReader

object LlmMetricsSettings {

  /** Loads and validates the metrics block at startup, like the reliability one. */
  def load[F[_]: Async](config: => Config = ConfigFactory.load()): F[MetricsCollector] =
    Async[F].blocking(parse(config)).flatMap(parsed => Async[F].fromEither(parsed.map(collector)))

  def parse(config: Config): Either[LLMLoadingError, LlmMetricsSettings] =
    ConfigSource
      .fromConfig(config)
      .at("llm4s.metrics")
      .load[LlmMetricsSettings]
      .leftMap(errors => LLMLoadingError(s"invalid llm4s.metrics: ${errors.prettyPrint()}"))

  def collector(settings: LlmMetricsSettings): MetricsCollector =
    if settings.enabled then LogMetricsCollector() else MetricsCollector.noop
}
