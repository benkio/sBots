# Adding a new bot

This guide walks you through adding a new bot to the sBots project. After the improvements (single list, shared settings, template), you only need to touch a few places.

## Prerequisites

- Choose a **bot name** (e.g. `MyNewBot`) and a **short id** (e.g. `mynew`). The short id is used in `SBotId`, file names (`mynew_replies.json`), and config. Use lowercase.

## Step 1: Create the bot module from the template

**Option A – Copy manually**

1. Copy the folder `modules/bots/_template` to `modules/bots/YourBotName` (e.g. `modules/bots/MyNewBot`).
2. Rename and replace:
   - Directory: `src/main/scala/com/benkio/TemplateBot/` → `src/main/scala/com/benkio/MyNewBot/`
   - Files: `TemplateBot.scala` → `MyNewBot.scala`, `TemplateBotMainDataEntry.scala` → `MyNewBotMainDataEntry.scala`
   - Files: `tpl_replies.json` → `mynew_replies.json`, `tpl_commands.json` → `mynew_commands.json`, `tpl_list.json` → `mynew_list.json`, `tpl_shows.json` → `mynew_shows.json`, `tpl_triggers.md` → `mynew_triggers.md`
   - In **all** Scala and JSON/txt files: replace `TemplateBot` with `MyNewBot` and `tpl` with `mynew`.
3. Add the bot to the `bot` variable of `docs/grafana/sbots-logs-dashboard.json`: one entry in the `query` string (`MyNewBot : MyNewBot|mynew_|bot=mynew\\b`) and one in the `options` array (same text and value), then import the file again in Grafana (see `docs/monitoring.md`).

**Option B – Use the sbt task**

From the project root:

```bash
sbt "newBot MyNewBot mynew"
```

This:

- Copies the template to `modules/bots/MyNewBot` (contents directly under `MyNewBot/`, not `MyNewBot/_template/...`) and substitutes the name and id in paths and file contents.
- **Updates `modules/botDB/src/main/resources/application.conf`**: adds the new bot to `json-location` and to `show-config.show-sources` with **empty sources** (`youtube-sources = []`, `caption-language = "it"`, `output-file-path = "../bots/<BotName>/<id>_shows.json"`). You can edit the config later to add YouTube sources or change the caption language.
- **Updates `modules/botDB/src/main/resources/db/migrations/V1__CreateBotTable.sql`**: adds an `INSERT` for the new bot (`id`, `bot_name`, `bot_full_name`). The full name is set to the bot name by default; you can edit the SQL to set a human-readable name later.
- **Updates `.github/workflows/deploy.yml`** so the deploy workflow injects the bot token during assembly (see Step 3 for adding the secret).
- **Updates `modules/integration-tests/.../MediaIntegrityParSpec.scala`** so link-integrity checks include the new bot in the parallel suite.
- **Updates `filesCheck/src/Config.ts`** with the bot metadata used by the file checks.
- **Updates `docs/grafana/sbots-logs-dashboard.json`**: adds the bot to the `bot` variable of the Grafana logs dashboard (import the file again in Grafana to apply it, see `docs/monitoring.md`).

The registration script (Step 2) updates **main** `application.conf`, **healthcheck.yml**, and **deploy.yml**; `newBot` does not update `main` `application.conf` or `healthcheck.yml`.

## Step 2: Register the bot in the build

**Option A – Automated (recommended)**

From the project root, run the script (requires [scala-cli](https://scala-cli.virtuslab.org/) for the shebang). If needed, make it executable first: `chmod +x scripts/CompleteBotRegistration.sc`

```bash
./scripts/CompleteBotRegistration.sc MyNewBot mynew
```

This updates:

- **build.sbt**: defines the project, adds it to `botProjects`, and adds the data-entry alias (e.g. `mynewAddData`).
- **modules/main/.../BotsRegistry.scala**: adds the import and `BotRegistryEntry` (no custom callbacks).
- **modules/main/src/main/resources/application.conf**: adds the new bot’s db block under `main.<id>.db`.
- **.github/workflows/healthcheck.yml**: adds the new bot’s token to `BOT_TOKENS`.
- **.github/workflows/deploy.yml**: adds a `printf` token line so CI writes `<id>_<BotName>.token` during assembly.
- **scripts/copyTokensFromFileStorage.sh**: adds the new bot to the list.
- **modules/integration-tests/.../MediaIntegrityParSpec.scala**: adds import + media collection block so `checkAllLinksTest` checks the new bot too.
- **filesCheck/src/Config.ts**: adds the bot entry (id/artist/path/json) for file checks.

If your bot needs `commandEffectfulCallback` (like RichardPHJBensonBot), add it manually in BotsRegistry after running the script.

**Optional – Discord**: a bot registered here runs on Telegram only. To also run it on Discord (see
[Running a bot on Discord](bot-logic-overview.md#running-a-bot-on-discord)), add `Platform.Discord` to its
`platforms` in `BotsRegistry.scala`, update the platform expectation in `RunnerSpec.scala`, add the bot to
`discord_bots` in `scripts/copyTokensFromFileStorage.sh`, add a `printf` for the `<ID>_DISCORD_TOKEN` secret to
`.github/workflows/deploy.yml` (the token becomes `<id>_<BotName>_discord.token`), and add its OAuth2 link to the
README table.

**Option B – Manual**

1. **Define the project and add it to `botProjects`**
   In `build.sbt`:
   - Add a lazy val for your bot (same pattern as the others):
     ```scala
     lazy val MyNewBot =
       Project("MyNewBot", file("modules/bots/MyNewBot"))
         .settings(Settings.settings *)
         .settings(Settings.botProjectSettings("MyNewBot")*)
         .dependsOn(chatCore % "compile->compile;test->test")
     ```
   - Add it to the `botProjects` seq:
     ```scala
     lazy val botProjects = Seq(
       ...
       MyNewBot
     )
     ```

2. **Register in BotsRegistry**
   In `modules/main/src/main/scala/com/benkio/main/BotsRegistry.scala`:

   - Add the import:
   ```scala
   import com.benkio.MyNewBot.MyNewBot
   ```
   - Add an entry to the registry list:
   ```scala
   BotRegistryEntry[IO](sBotInfo = MyNewBot.sBotInfo),
   ```
   If your bot has custom command callbacks (like RichardPHJBensonBot), use:
   ```scala
   BotRegistryEntry[IO](
     sBotInfo = MyNewBot.sBotInfo,
     commandEffectfulCallback = MyNewBot.commandEffectfulCallback[IO]
   )
   ```

By default a bot runs on Telegram, the only platform with a runtime so far. A bot is bound to its platforms with the
`platforms` field of the entry (`platforms = List(Platform.Telegram)` is the default): a platform without a
`PlatformRuntime` (see `modules/main/.../runner`) makes the application fail at startup with the name of the bot and of the
platform.

Aggregate and `main.dependsOn` will then include your bot automatically.

## Manual steps after registration

After Step 2 (and before or alongside the steps below), do the following as needed:

- **Platforms**: a bot runs on Telegram unless its `BotRegistryEntry` says otherwise (`platforms = List(Platform.Telegram)` is the default). Add another platform only when that platform has a runtime.
- **Custom command callbacks**: If your bot needs `commandEffectfulCallback` (e.g. like RichardPHJBensonBot), edit `BotsRegistry.scala` and add it to the bot’s `BotRegistryEntry` (see Option B in Step 2).
- **Bot full name**: To set a human-readable name in the DB, edit `modules/botDB/src/main/resources/db/migrations/V1__CreateBotTable.sql` and change the `bot_full_name` value for your bot’s `INSERT`.
- **MediaIntegrity placement**: automation adds bots to `MediaIntegrityParSpec` by default. If the bot is Mega-heavy (or you need lower bandwidth pressure), move it to `MediaIntegritySeqSpec`.
- **Performance integration test**: add `modules/integration-tests/src/test/scala/com/benkio/integration/integrationmunit/performance/IT<BotName>PerformanceSpec.scala` extending `BaseBotPerformanceSpec` with the bot’s `botEntry` and an explicit, switchable `perfCase` (representative request; include/note any large/heavy media case), then call `registerPerformanceTest()`. The template bot is not tested. See `docs/bot-logic-overview.md` (Performance integration tests).
- **CI token**: Add the bot token as a repository secret so deploy works (Step 3).
- **Shows / YouTube sources**: To enable show fetching, edit `modules/botDB/src/main/resources/application.conf` and add YouTube sources (or other settings) to your bot’s entry in `show-config.show-sources`.

## Step 3: Add the bot token to GitHub Actions secrets (deploy and healthcheck)

The `newBot` task updates `.github/workflows/deploy.yml`; the registration script also ensures `.github/workflows/deploy.yml` and `.github/workflows/healthcheck.yml` are updated. You must add the token as a repository secret so the workflows can use it:

1. Get the bot token from [@BotFather](https://t.me/BotFather) (create a bot or use /token for an existing one).
2. Add the default commands to the new bot. from the `commands.txt` file in the root of the new bot folder.
3. In your GitHub repository: **Settings** → **Secrets and variables** → **Actions**.
4. Click **New repository secret**.
5. **Name:** `<ID>_TOKEN` in **UPPERCASE** (e.g. for id `mynew` use `MYNEW_TOKEN`).
6. **Value:** paste the token from BotFather.

After that, the deploy workflow will write the token into the bot’s resources in CI, and the healthcheck workflow will include it when checking bot health.

## Step 4: Verify

- From the project root: `sbt compile`
- Run only the new bot in polling mode (e.g. `sbt "main/runMain com.benkio.main.MainPolling mynew"`: the id or the name of the bot) once you have added a token and any needed resources. The bot projects depend on `chatCore` only, so they cannot run a platform by themselves: running a bot is the job of `main`.

### Optional: LLM persona

The LLM replies are being rebuilt, so a persona is not used yet. To prepare the data for it, create
`<id>_persona.md` in the bot's resources as described in `agent-context/agentDocs/GeneratePersona.md`, and see "LLM
Replies" in the `README.org` for what exists today.

## Step 5: Update README

Update the `README.org` file with the new bot entry in the table.

## Data entry alias

The template includes a main class for data entry (`TemplateBotMainDataEntry` → `MyNewBotMainDataEntry`). The registration script adds the command alias automatically (e.g. `mynewAddData` for id `mynew`). If you register manually, add in `build.sbt`:

```scala
addCommandAlias("mynewAddData", "MyNewBot/runMain com.benkio.MyNewBot.MyNewBotMainDataEntry")
```

## Triggers

- **Triggers file**: The template includes an empty `{id}_triggers.md`. The task `generateTriggerDocumentation` (run via `sbt generateTriggerDocumentation`) regenerates trigger files from the JSON data for all bots in the registry. Likewise `sbt generateCalendar` regenerates the `{id}_calendar.ics` file (yearly events from the shows JSON) of every bot.

## Summary

| Step | What to do |
|------|------------|
| 1. Create module | Copy `_template` to `modules/bots/YourBotName` (so you get `YourBotName/...`, not `YourBotName/_template/...`) and replace TemplateBot → YourBotName, tpl → yourid — or run `sbt newBot YourBotName yourid`. The task updates **botDB** `application.conf`, **V1__CreateBotTable.sql** (INSERT), **deploy.yml**, **MediaIntegrityParSpec.scala**, and **filesCheck/src/Config.ts**. |
| 2. Register in build & registry | Run `./scripts/CompleteBotRegistration.sc YourBotName yourid` **or** manually edit build.sbt and BotsRegistry.scala. The script updates **main** `application.conf`, **healthcheck.yml**, **deploy.yml**, **scripts/copyTokensFromFileStorage.sh**, **MediaIntegrityParSpec.scala**, **filesCheck/src/Config.ts**, plus build.sbt and BotsRegistry. |
| 2b. Manual steps after registration | As needed: add `commandEffectfulCallback` in BotsRegistry, set `bot_full_name` in V1__CreateBotTable.sql, add CI secret (Step 3), add YouTube sources in application.conf |
| 3. CI secret | In the repo: **Settings** → **Secrets and variables** → **Actions** → New repository secret: name `YOURID_TOKEN` (uppercase), value = token from BotFather (used by deploy and healthcheck) |
| 4. Verify | `sbt compile` and optionally run the bot with `main/runMain com.benkio.main.MainPolling yourid` |
| 5. Docs | Update the README with the new bot |

No changes are needed in `project/Settings.scala` or `project/Dependencies.scala`; the shared `botProjectSettings` and `BotDependencies` apply to every bot. If you add the bot manually (Option A in Step 1), remember to add it to: `modules/botDB/src/main/resources/application.conf` (`json-location` and `show-config.show-sources` with empty `youtube-sources`), `modules/main/src/main/resources/application.conf` (db block under `main.<id>.db`), `modules/botDB/src/main/resources/db/migrations/V1__CreateBotTable.sql` (e.g. `INSERT INTO bot (id, bot_name, bot_full_name) VALUES ('yourid', 'YourBotName', 'Your Bot Full Name');`), `.github/workflows/deploy.yml` (printf line for the token), `.github/workflows/healthcheck.yml` (add `${{ secrets.YOURID_TOKEN }}` to `BOT_TOKENS`), `modules/integration-tests/.../MediaIntegrityParSpec.scala` (or `MediaIntegritySeqSpec.scala` if needed), and `filesCheck/src/Config.ts`. Then run the registration script (Step 2) to update build.sbt, BotsRegistry, and `scripts/copyTokensFromFileStorage.sh`; or edit those by hand. When registering a bot that uses Mega, also move its entry from `dropbox_bots` to `mega_bots` in `scripts/copyTokensFromFileStorage.sh`.
