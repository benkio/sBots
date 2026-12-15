package com.benkio.chatcore.config

import pureconfig.*

import scala.concurrent.duration.*

/** The retained context of the LLM chats (#1668), read from the `llm-context` section of the application config.
  *
  * @param windowSize
  *   how many of the last messages of a chat are read back; it is the context the LLM gets (#1670)
  * @param retention
  *   the time a message is kept: older ones are not read and are deleted
  * @param cleanupInterval
  *   the minimum time between two lazy cleanups of the expired messages
  * @param messageMaxChars
  *   the most characters of a stored message that go in the prompt: longer ones are cut (#1670)
  */
final case class LlmContextConfig(
    windowSize: Int = 10,
    retention: FiniteDuration = 24.hours,
    cleanupInterval: FiniteDuration = 1.hour,
    messageMaxChars: Int = 500
) derives ConfigReader
