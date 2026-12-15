package com.benkio.chatcore

import cats.Applicative
import com.benkio.chatcore.llm.ContextMessage
import com.benkio.chatcore.model.reply.Text
import com.benkio.chatcore.model.Message

/** The LLM entry point of the [[BotEngine]]. It runs after, and outside, the request timeout, for the messages the
  * reactive part left unanswered. chatCore owns this port; chatLlm supplies the implementation, so the engine never
  * sees the LLM library. The engine only asks for the text: delivering it and the outcome stay with the [[BotEngine]].
  */
trait LlmEngine[F[_]] {

  /** The text to reply to `msg` with, or `None` when the LLM is off for the chat or has nothing to say. `context` is
    * the window of the messages that came before `msg` (#1670), from the oldest to the newest, `msg` excluded.
    */
  def reply(msg: Message, context: List[ContextMessage]): F[Option[Text]]
}

object LlmEngine {

  /** Never answers. */
  def noop[F[_]: Applicative]: LlmEngine[F] = new LlmEngine[F] {
    override def reply(_msg: Message, _context: List[ContextMessage]): F[Option[Text]] = Applicative[F].pure(None)
  }
}
