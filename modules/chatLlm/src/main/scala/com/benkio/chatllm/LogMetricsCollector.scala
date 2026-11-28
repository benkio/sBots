package com.benkio.chatllm

import org.llm4s.metrics.Metric
import org.llm4s.metrics.MetricsCollector
import org.llm4s.metrics.Outcome
import org.llm4s.reliability.ReliabilityMetrics
import org.log4s.getLogger

import scala.concurrent.duration.FiniteDuration
import scala.util.Try

/** llm4s' [[MetricsCollector]] as `[stats] type=llm` log lines, so the same Loki pipeline as the other stats works.
  *
  * Every line carries only metric metadata: provider and model names, outcome/error/circuit-state labels, token counts
  * and costs. The collector has no access to the conversation, and label values are sanitised so that a provider or
  * model name can never inject text into a line.
  */
final class LogMetricsCollector(emit: String => Unit) extends MetricsCollector {

  import LogMetricsCollector.*

  /** A broken metrics sink must never fail the LLM request that produced the measurement. */
  private def safeEmit(line: String): Unit =
    Try(emit(line)).getOrElse(())

  override def observeRequest(provider: String, model: String, outcome: Outcome, latency: FiniteDuration): Unit =
    safeEmit(
      s"[stats] type=llm event=request provider=${label(provider)} model=${label(model)} " +
        s"outcome=${outcomeLabel(outcome)} latency_ms=${latency.toMillis}"
    )

  override def addTokens(provider: String, model: String, inputTokens: Long, outputTokens: Long): Unit =
    safeEmit(
      s"[stats] type=llm event=tokens provider=${label(provider)} model=${label(model)} " +
        s"input_tokens=$inputTokens output_tokens=$outputTokens"
    )

  override def recordCost(provider: String, model: String, costUsd: Double): Unit =
    emitNumber(costUsd) { value =>
      s"[stats] type=llm event=cost provider=${label(provider)} model=${label(model)} " +
        s"cost_usd=$value"
    }

  override def increment(metric: Metric.Counter, labelValues: Seq[String], amount: Double): Unit =
    emitNumber(amount) { value =>
      s"[stats] type=llm event=counter metric=${label(metric.name)} ${labels(metric, labelValues)} count=$value"
    }

  override def observe(metric: Metric.Timer, labelValues: Seq[String], duration: FiniteDuration): Unit =
    emitNumber(duration.toUnit(java.util.concurrent.TimeUnit.SECONDS)) { value =>
      s"[stats] type=llm event=timer metric=${label(metric.name)} ${labels(metric, labelValues)} seconds=$value"
    }

  override def set(metric: Metric.Gauge, labelValues: Seq[String], value: Double): Unit =
    emitNumber(value) { numberValue =>
      s"[stats] type=llm event=gauge metric=${label(metric.name)} ${labels(metric, labelValues)} value=$numberValue"
    }

  /** Invalid measurements are dropped rather than emitted as a successful-looking zero. */
  private def emitNumber(value: Double)(line: String => String): Unit =
    if java.lang.Double.isFinite(value) then safeEmit(line(number(value)))
}

object LogMetricsCollector {

  /** The default sink is the same log4s/logback pipeline used by `chatcore.Logger`. */
  def apply(emit: String => Unit = message => getLogger("sbots").info(message)): LogMetricsCollector =
    new LogMetricsCollector(emit)

  def outcomeLabel(outcome: Outcome): String =
    outcome match {
      case Outcome.Success     => "success"
      case Outcome.Error(kind) => ReliabilityMetrics.errorTypeLabel(kind)
    }

  private def labels(metric: Metric, values: Seq[String]): String =
    metric.labelNames.zip(values).map { (name, value) => s"${label(name)}=${label(value)}" }.mkString(" ")

  /** logfmt values must not contain whitespace, quotes or newlines; unknown values stay bounded and identifiable. */
  private def label(value: String): String = {
    val cleaned = Option(value).getOrElse("").take(64).map { c =>
      if c.isLetterOrDigit || c == '.' || c == '_' || c == '-' || c == ':' || c == '/' || c == '@' then c else '_'
    }
    if cleaned.isEmpty then "unknown" else cleaned
  }

  private def number(value: Double): String =
    if value == math.floor(value) && math.abs(value) <= Long.MaxValue then java.lang.Long.toString(value.toLong)
    else java.lang.Double.toString(value)
}
