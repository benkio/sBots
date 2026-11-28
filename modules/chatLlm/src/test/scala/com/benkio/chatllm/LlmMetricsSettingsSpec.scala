package com.benkio.chatllm

import cats.effect.IO
import com.typesafe.config.Config
import com.typesafe.config.ConfigFactory
import munit.CatsEffectSuite
import org.llm4s.metrics.MetricsCollector

class LlmMetricsSettingsSpec extends CatsEffectSuite {

  private def config(body: String = "enabled = true"): Config =
    ConfigFactory.parseString(s"llm4s { metrics { $body } }")

  test("maps the configured switch to the llm4s collector") {
    assertEquals(LlmMetricsSettings.parse(config()), Right(LlmMetricsSettings(true)))
    assertEquals(LlmMetricsSettings.parse(config("enabled = false")), Right(LlmMetricsSettings(false)))
  }

  test("enabled uses the stats collector, disabled uses the llm4s noop collector") {
    assert(LlmMetricsSettings.collector(LlmMetricsSettings(true)).isInstanceOf[LogMetricsCollector])
    assert(LlmMetricsSettings.collector(LlmMetricsSettings(false)) eq MetricsCollector.noop)
  }

  test("load reads the metrics block from a Config") {
    LlmMetricsSettings.load[IO](config()).map(collector => assert(collector.isInstanceOf[LogMetricsCollector]))
  }

  test("missing or malformed values fail with the name of the block") {
    val invalid = List(ConfigFactory.empty(), ConfigFactory.parseString("llm4s { metrics { enabled = maybe } }"))
    invalid.foreach { bad =>
      val failure = LlmMetricsSettings.parse(bad).left.toOption.get
      assert(failure.getMessage.contains("llm4s.metrics"), failure.getMessage)
    }
  }
}
