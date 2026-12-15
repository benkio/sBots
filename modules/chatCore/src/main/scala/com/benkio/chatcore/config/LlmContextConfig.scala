package com.benkio.chatcore.config

import pureconfig.*

import scala.concurrent.duration.*

/** The retained context of the LLM chats (#1668), read from the `llm-context` section of the application config.
  *
  * @param windowSize
  *   how many of the last messages of a chat are read back
  * @param retention
  *   the time a message is kept: older ones are not read and are deleted
  * @param cleanupInterval
  *   the minimum time between two lazy cleanups of the expired messages
  */
final case class LlmContextConfig(
    windowSize: Int = 20,
    retention: FiniteDuration = 24.hours,
    cleanupInterval: FiniteDuration = 1.hour
) derives ConfigReader
