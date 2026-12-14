# Replies Editor (GUI)

This module provides a **local single-page web app** to view and edit bot `*_replies.json` files, with:

- A **GUI** (Preact + htm + Bootstrap, no build step)
- A local **HTTP server** (http4s) that reads/writes the real files on disk
- **Filename constraints** from each bot’s `*_list.json`
- Automatic regeneration of `*_triggers.md` after a successful save

The UI is plain static ES modules in `src/main/resources/public/`, served as-is by the server: there is no bundler, no
npm install and no transpile step. Preact and htm are vendored in `preact-htm.js` (htm 3.1.1 `preact/standalone`).
The code is split so the logic can be tested without a browser:

- `mapping.js`: raw reply JSON <-> editable form model
- `logic.js`: pagination arithmetic and edits of an entry (pure)
- `api.js`: `fetch` wrappers for the API below (the `fetch` function is injectable)
- `controller.js`: editor state and actions, no DOM
- `components.js`, `app.js`: the Preact view and the entry point

Tests use Node's built-in runner and need no dependencies (Node 22+): `cd modules/repliesEditorServer && npm test`.
CI runs them in the `repliesEditorUiTests` job.

## Run

From repository root:

```bash
SBT_NATIVE_CLIENT=false sbt -Dsbt.server.autostart=false "repliesEditorServer/run"
```

Then open:

- `http://127.0.0.1:8088/`

## What it edits

- **Replies**: `modules/bots/<BotName>/src/main/resources/<botId>_replies.json`
- **Allowed filenames**: `modules/bots/<BotName>/<botId>_list.json`
- **Triggers (generated)**: `modules/bots/<BotName>/<botId>_triggers.md`

On save, the server:

1. Decodes the posted JSON as `List[ReplyBundleMessage]`
2. Validates that every `mediaFile.filepath` exists in `<botId>_list.json`
3. Writes `<botId>_replies.json` (pretty-printed JSON)
4. Regenerates `<botId>_triggers.md`

## UI behavior

- The UI renders entries in a **3-column grid** to save space.
- Entries that don’t match the “TextTrigger + MediaReply” shape are currently shown as **non-editable** and are **preserved as-is** on save.

## API

- `GET /api/bots`
- `GET /api/bot/{botId}/replies`
- `GET /api/bot/{botId}/replies-chunk?offset=&limit=`
- `POST /api/bot/{botId}/replies-filter-chunk?offset=&limit=` with body `{"message": "..."}`: the entries the bot would
  match for that message (the filtering logic lives on the server, in chatCore's `MessageMatches`)
- `GET /api/bot/{botId}/allowed-files`
- `POST /api/bot/{botId}/reload`: re-read the bot's files from disk
- `POST /api/bot/{botId}/replies`
- `POST /api/bot/{botId}/replies/update` with body `{"index": n, "value": <reply>}`
- `POST /api/bot/{botId}/replies/insert` with body `{"index": n, "value": <reply>}`
- `POST /api/bot/{botId}/replies/delete` with body `{"index": n}`
- `POST /api/bot/{botId}/replies/commit`: validate and write the files to disk

## Code layout

- `src/main/scala/com/benkio/replieseditor/server/module/`: API + internal models
- `src/main/scala/com/benkio/replieseditor/server/load/`: repo-root detection + bot discovery
- `src/main/scala/com/benkio/replieseditor/server/jsonio/`: read/write helpers for replies/list/triggers
- `src/main/scala/com/benkio/replieseditor/server/validation/`: save-time validation
- `src/main/scala/com/benkio/replieseditor/server/endpoints/`: one file per endpoint
- `src/main/scala/com/benkio/replieseditor/server/server/`: wiring + server builder

