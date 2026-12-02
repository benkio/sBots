# Tune Bots From a Test Chat Export

## Goal

The test chat has every bot enabled as `/llm` and a few beta testers. Given a Telegram export of it
(`result.json`), improve the system prompt and personas from how people use the bots and react to the replies.

## Required Inputs (ask developer if missing)

- path of the export (`result.json`, Telegram Desktop "Export chat history", JSON),
- extra feedback the developer collected outside the chat (it counts as evidence, say so in the report).

## Execution Steps

1. Flatten: `python3 -I agent-context/tools/chat-export/flatten.py <result.json> > /tmp/chat.txt`. Adjust the sender
   map in the script. Drop media-only lines (audio, animations: they are trigger replies, not LLM) before reading, and
   read the rest with `Read` in chunks; do not `cat` it.
2. Separate bots (LLM replies are text with a reply-to) from humans. Note bots with no messages: no evidence, do not
   touch them unless the developer feedback names them.
3. Timeline: `git log --since=<export start> --format='%h %ad %s' --date=format:'%m-%d %H:%M' -- 'modules/bots/*/src/main/resources/*_persona.md' modules/chatLlm/src/main/resources/prompts/system.md`.
   Compare commit times with the chat to split replies into before/after each change. Replies after the last commit
   judge the current files. The chat and `git` timezones can differ; check against a chat message that announces a
   change.
4. Read for reactions: laughs/emoji on a reply (good), the same user complaining about the bot (`dice troppo ...`,
   `disco rotto`, `irrecuperabile`), the developer reacting, users switching the bot off, questions rephrased because
   the bot did not answer.
5. Look for these recurring failure modes:
   - a catchphrase, greeting or closing in nearly every reply (count it with `grep -c`);
   - a favourite topic injected into unrelated answers;
   - the persona's tone (aggression, formality) used on neutral or friendly messages;
   - the reply parroting the user's words, or echoing a loop (`No` -> `No cosa?`);
   - markdown (`*x*`), replies over `maxChars` (500 in `LlmResponder`), degenerate repetition on emoji spam;
   - invented facts accepted from the user's premise.
6. Edit the smallest piece that fixes it (`agentDocs/PromptTuning.md` for the template). Fix a pattern with a positive
   frequency rule ("at most one per reply, often none") instead of a list of phrases followed by "do not overuse": a
   numbered or ordered list of phrases, or a "do not start with X" sentence, makes the model use them. Put rules that
   apply to every bot in `system.md`, bot-specific ones in the persona.
7. Validate: `sbt "check; checkInstructions"` and `sh scripts/checkSpecs.sh`, then `sbt fix` before committing.

## Expected Agent Output

Per bot: what the users did, how they reacted, what was changed and why; bots left untouched and why; open issues
that are code, not prompt (for example replies over `maxChars`). Do not log the changes in `agent-context`: git is
the history.
