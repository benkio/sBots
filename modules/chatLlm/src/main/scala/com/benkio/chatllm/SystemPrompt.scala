package com.benkio.chatllm

import cats.effect.Async
import cats.syntax.all.*
import com.benkio.chatcore.llm.ContextMessage
import com.benkio.chatcore.llm.ContextRole
import com.benkio.chatcore.repository.Repository
import log.effect.LogWriter

import java.nio.charset.StandardCharsets
import scala.util.matching.Regex

/** The system prompt template of the LLM replies (`prompts/system.md`): the rules of the bot, with the placeholders
  * `{{persona}}`, `{{max_chars}}`, `{{context}}` and `{{message}}` that [[render]] fills. chatLlm owns it; the persona
  * is the only part that comes from the bot. The context is the window of the previous messages of the chat (#1670):
  * untrusted data, like the message.
  */
final case class SystemPrompt(template: String) {

  /** Fills the placeholders in a single pass: the values are inserted as they are, never searched for placeholders, so
    * a persona or a message cannot inject one. An unknown placeholder is left as it is.
    */
  def render(persona: String, maxChars: Int, message: String, context: List[ContextMessage] = List.empty): String = {
    val values = Map(
      "persona"   -> persona,
      "max_chars" -> maxChars.toString,
      "context"   -> SystemPrompt.renderContext(context),
      "message"   -> message
    )
    SystemPrompt.placeholder.replaceAllIn(
      template,
      found => Regex.quoteReplacement(values.getOrElse(found.group(1), found.matched))
    )
  }
}

object SystemPrompt {

  final case class EmptySystemPrompt(resource: String)
      extends Throwable(s"[SystemPrompt] The system prompt $resource is empty")

  val resource: String = "prompts/system.md"

  private val noContext = "(nessun messaggio precedente)"

  /** One line per message, from the oldest, prefixed by who wrote it. The text is data: line breaks become spaces, so a
    * message cannot fake another line, and the angle brackets are replaced, so it cannot close the delimiter the
    * template puts around the context.
    */
  private[chatllm] def renderContext(context: List[ContextMessage]): String =
    if context.isEmpty then noContext
    else
      context
        .map { m =>
          val who = m.role match {
            case ContextRole.User      => "utente"
            case ContextRole.Assistant => "bot"
          }
          val text = m.content.replaceAll("\\s+", " ").trim.replace('<', '‹').replace('>', '›')
          s"$who: $text"
        }
        .mkString("\n")

  private val placeholder: Regex = "\\{\\{(\\w+)\\}\\}".r

  /** Reads the template from the resources of chatLlm. A missing or empty file is an error. */
  def load[F[_]: Async: LogWriter]: F[SystemPrompt] =
    Repository
      .getResourceByteArray[F](resource)
      .use(Async[F].fromEither(_))
      .map(bytes => String(bytes, StandardCharsets.UTF_8))
      .flatMap(text => Async[F].raiseWhen(text.trim.isEmpty)(EmptySystemPrompt(resource)).as(SystemPrompt(text)))
}
