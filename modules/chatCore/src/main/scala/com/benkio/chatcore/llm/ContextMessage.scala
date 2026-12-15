package com.benkio.chatcore.llm

/** Who wrote a message of the retained LLM context (#1669): the chat user or the bot. `id` is what `llm_context.role`
  * stores.
  */
enum ContextRole(val id: String) {
  case User      extends ContextRole("user")
  case Assistant extends ContextRole("assistant")
}

object ContextRole {
  def fromId(id: String): Option[ContextRole] = ContextRole.values.find(_.id == id)
}

/** A message of the context window the LLM gets before the current message (#1670). */
final case class ContextMessage(role: ContextRole, content: String)
