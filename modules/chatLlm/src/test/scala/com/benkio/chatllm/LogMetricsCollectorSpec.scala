package com.benkio.chatllm

import munit.FunSuite
import org.llm4s.metrics.ErrorKind
import org.llm4s.metrics.Metric
import org.llm4s.metrics.Outcome

import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*

class LogMetricsCollectorSpec extends FunSuite {

  private def collector(): (LogMetricsCollector, ListBuffer[String]) = {
    val lines = ListBuffer.empty[String]
    (LogMetricsCollector(lines += _), lines)
  }

  test("provider requests log latency and outcome") {
    val (metrics, lines) = collector()
    metrics.observeRequest("gemini-free", "gemini-flash", Outcome.Success, 123.millis)
    metrics.observeRequest("openrouter-free", "openrouter/free", Outcome.Error(ErrorKind.Timeout), 7.millis)
    assertEquals(
      lines.toList,
      List(
        "[stats] type=llm event=request provider=gemini-free model=gemini-flash outcome=success latency_ms=123",
        "[stats] type=llm event=request provider=openrouter-free model=openrouter/free outcome=timeout latency_ms=7"
      )
    )
  }

  test("retries and circuit breaker transitions keep the llm4s metric and label names") {
    val (metrics, lines) = collector()
    val retries          = Metric.counter("llm4s.retries", "Total number of retry attempts", "provider")
    val transitions      =
      Metric.counter("llm4s.circuit.breaker.transitions", "State transitions", "provider", "state")

    metrics.increment(retries, Seq("primary"))
    metrics.increment(transitions, Seq("fallback-0", "half-open"), 2)

    assertEquals(
      lines.toList,
      List(
        "[stats] type=llm event=counter metric=llm4s.retries provider=primary count=1",
        "[stats] type=llm event=counter metric=llm4s.circuit.breaker.transitions provider=fallback-0 state=half-open count=2"
      )
    )
  }

  test("tokens and costs are logged without any conversation text") {
    val (metrics, lines) = collector()
    metrics.addTokens("primary", "a-model", 12L, 34L)
    metrics.recordCost("primary", "a-model", 0.0012d)
    assertEquals(
      lines.toList,
      List(
        "[stats] type=llm event=tokens provider=primary model=a-model input_tokens=12 output_tokens=34",
        "[stats] type=llm event=cost provider=primary model=a-model cost_usd=0.0012"
      )
    )
  }

  test("non-finite measurements are dropped instead of becoming a successful-looking zero") {
    val (metrics, lines) = collector()
    val gauge            = Metric.gauge("llm4s.gauge", "Gauge", "provider")

    metrics.recordCost("primary", "a-model", Double.NaN)
    metrics.increment(Metric.counter("llm4s.retries", "Retries", "provider"), Seq("primary"), Double.NaN)
    metrics.set(gauge, Seq("primary"), Double.PositiveInfinity)

    assertEquals(lines.toList, Nil)
  }

  test("label values are sanitised, so no message content can be injected into a stats line") {
    val (metrics, lines) = collector()
    val secret           = "the user's private prompt\nsecond line"
    metrics.observeRequest(secret, "model\"with spaces", Outcome.Success, 1.millis)
    val line = lines.head
    assert(!line.contains(secret), line)
    assert(!line.contains("\n"), line)
    assert(!line.contains("\""), line)
    assert(line.contains("outcome=success latency_ms=1"), line)
  }
}
