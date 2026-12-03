# Monitoring and logs

Part of the monitoring epic (#1438).

## Production logs in Grafana Cloud

The bots ship their logs to Grafana Cloud Loki (free tier, 14 days of retention).

- **Dashboard:** [sbots Alerts Overview](https://glowingdate3125.grafana.net/d/be4zdbd/sbots-alerts-overview): the three alert queries and the usage and health stats, in three rows (Alerts, Usage and health, LLM providers).
  The JSON is in [`docs/grafana/sbots-overview-dashboard.json`](grafana/sbots-overview-dashboard.json): after a change of the
  stats lines or of the queries below, edit the dashboard in Grafana, export it (Share, Export, Export as JSON) and commit it
  here. To restore it: Dashboards, New, Import, paste the file (the `be4zdbd` uid replaces the existing dashboard).
- **Logs dashboard:** `sbots Logs` (uid `sbots-logs`, JSON in [`docs/grafana/sbots-logs-dashboard.json`](grafana/sbots-logs-dashboard.json),
  imported like the other one). Variables: `Bot` (All or one bot), `Level` (multi-select), `Contains` (a case-insensitive regex on the
  line) and `Noise` (hide the `[stats]` lines and the healthcheck heartbeat, on by default). The Loki labels are only `app` and
  `level`, so the bot is matched in the text of the line (its name, the `<id>_` prefix of its media, the `bot=<id>` of the stats): a
  line that names no bot (e.g. a repository log) shows only for All. `sbt "newBot ..."` adds a new bot to the variable.
  When a panel has more than one query, each query needs a distinct `refId` (`A`, `B`, `C`, ...): duplicated IDs crash the panel with a React error.
- **Read the logs:** [Grafana Explore](https://glowingdate3125.grafana.net/explore) with the `grafanacloud-glowingdate3125-logs` data source, query `{app="sbots"}`.
  Anyone who needs access has to be invited to the Grafana Cloud stack (Administration, Users and access).
- **Labels:** `app` (always `sbots`) and `level`. Everything else is in the JSON line; filter it with
  `{app="sbots"} | json | line_format "{{.message}}"` or a text match like `{app="sbots"} |= "error"`.
- **Without Grafana:** the same lines go to `sbots.log` next to the jar on the VM (plain text).

## Usage and health stats

Two kinds of `[stats]` lines, logged at `info` in the `logfmt` style (`UsageStats`, `StatsLogger`). Keep the keys stable: the
dashboard depends on them.

- `[stats] type=message bot=<bot> platform=<platform> outcome=<outcome> latency_ms=<n>`: one per message that reaches a bot
  (`BotEngine.onMessage`). `outcome` is `reactive-replied` (the reactive logic replied), `unreplied` (processed, nothing replied), `duplicate` (skipped, #1432), `timeout`
  (dropped after the request timeout), `failed` (an error ended the processing) or `llm-replied` (the provider returned
  non-blank plain text).
- `[stats] type=system heap_used_mb=<n> heap_max_mb=<n> uptime_s=<n> db_mb=<n> mem_total_mb=<n> mem_available_mb=<n>
  load1=<n.nn> load5=<n.nn> load15=<n.nn> cpu_usage_pct=<n> mem_free_mb=<n> proc_rss_mb=<n> disk_total_mb=<n> disk_free_mb=<n>`: once a minute. `db_mb=-1`
  when the DB file is missing; `mem_total_mb=-1`, `mem_available_mb=-1`, `mem_free_mb=-1`, `proc_rss_mb=-1`, `load*=-1.00`,
  `cpu_usage_pct=-1`, `disk_total_mb=-1` and `disk_free_mb=-1` when the OS value cannot be read. On Linux `mem_available_mb` is `MemAvailable` from
  `/proc/meminfo` (memory usable by new processes, including reclaimable cache), `mem_free_mb` is its `MemFree` (unused
  RAM, excluding the page cache) and `proc_rss_mb` is `VmRSS` from `/proc/self/status` (resident memory of the bot
  process); the loads come from `/proc/loadavg`. Disk total/free are read from the filesystem containing the DB file.
  Elsewhere the JDK MX bean provides the 1-minute load, free memory and
  CPU load.

Panels of the dashboard (the lines are JSON: the `regexp` parser reads the `[stats]` text inside, no `json` step needed). Use
backticks for the regexp in the Grafana editor, so the backslashes are not escaped twice.

| Panel | LogQL |
|---|---|
| Messages per bot and platform | ``sum by (bot, platform) (count_over_time({app="sbots"} \|= "[stats] type=message" \| regexp `bot=(?P<bot>\S+) platform=(?P<platform>\S+)` [$__interval]))`` |
| Timeouts | ``sum by (bot) (count_over_time({app="sbots"} \|= "[stats] type=message" \|= "outcome=timeout" \| regexp `bot=(?P<bot>\S+)` [$__interval]))`` |
| Duplicates skipped | ``sum by (bot) (count_over_time({app="sbots"} \|= "[stats] type=message" \|= "outcome=duplicate" \| regexp `bot=(?P<bot>\S+)` [$__interval]))`` |
| Latency p95 | ``quantile_over_time(0.95, {app="sbots"} \|= "[stats] type=message" \| regexp `bot=(?P<bot>\S+).*latency_ms=(?P<l>\d+)` \| unwrap l [$__interval]) by (bot)`` |
| Heap used (MB) | ``max_over_time({app="sbots"} \|= "[stats] type=system" \| regexp `heap_used_mb=(?P<h>\d+)` \| unwrap h [$__interval])`` |
| DB and disk size (MB) | ``max_over_time({app="sbots"} \|= "[stats] type=system" \| regexp `db_mb=(?P<d>-?\d+)` \| unwrap d [$__interval])`` (db), ``max_over_time(... \| regexp `disk_total_mb=(?P<d>-?\d+)` \| unwrap d [$__interval])`` (disk total), ``min_over_time(... \| regexp `disk_free_mb=(?P<d>-?\d+)` \| unwrap d [$__interval])`` (disk free) |
| Memory available (MB) | ``min_over_time({app="sbots"} \|= "[stats] type=system" \| regexp `mem_available_mb=(?P<m>-?\d+)` \| unwrap m [$__interval])`` (the lowest in the bucket, so pressure shows up) |
| Memory total (MB) | ``max_over_time({app="sbots"} \|= "[stats] type=system" \| regexp `mem_total_mb=(?P<t>-?\d+)` \| unwrap t [$__interval])`` |
| Memory free (MB) | ``min_over_time({app="sbots"} \|= "[stats] type=system" \| regexp `mem_free_mb=(?P<f>-?\d+)` \| unwrap f [$__interval])`` |
| Process RSS (MB) | ``max_over_time({app="sbots"} \|= "[stats] type=system" \| regexp `proc_rss_mb=(?P<r>-?\d+)` \| unwrap r [$__interval])`` |
| System load (1m) | ``max_over_time({app="sbots"} \|= "[stats] type=system" \| regexp `load1=(?P<l>-?\d+\.\d+)` \| unwrap l [$__interval])`` |
| System load (5m) | ``max_over_time({app="sbots"} \|= "[stats] type=system" \| regexp `load5=(?P<l>-?\d+\.\d+)` \| unwrap l [$__interval])`` |
| System load (15m) | ``max_over_time({app="sbots"} \|= "[stats] type=system" \| regexp `load15=(?P<l>-?\d+\.\d+)` \| unwrap l [$__interval])`` |
| CPU usage (%) | ``max_over_time({app="sbots"} \|= "[stats] type=system" \| regexp `cpu_usage_pct=(?P<c>-?\d+)` \| unwrap c [$__interval])`` |
| Media errors | ``sum(count_over_time({app="sbots", level=~"ERROR\|WARN"} \|~ "(?i)media" [$__interval]))`` (approximate: it matches the log lines that mention media) |

## LLM provider stats (#1617)

`llm4s.metrics.enabled` (default `true`, override `LLM_METRICS_ENABLED`) gives every configured provider client and
every `ReliableClient` one llm4s metrics collector. It logs at `info`, in the same `logfmt` style:

| Event | Line |
|---|---|
| Provider call | `[stats] type=llm event=request provider=<name> model=<name> outcome=<success\|error_type> latency_ms=<n>` |
| Reliability counter | `[stats] type=llm event=counter metric=<llm4s.retries\|llm4s.circuit.breaker.transitions\|llm4s.reliability.errors> <labels> count=<n>` |
| Tokens / cost | `[stats] type=llm event=tokens provider=<name> model=<name> input_tokens=<n> output_tokens=<n>` and `event=cost ... cost_usd=<n>` |
| Generic llm4s metrics | `[stats] type=llm event=timer metric=<name> <labels> seconds=<n>` and `event=gauge metric=<name> <labels> value=<n>` |

`outcome` is `success` or the llm4s error kind (`rate_limit`, `timeout`, `authentication`, ...). Circuit-breaker
transitions carry the `state` label (`closed`, `open`, `half-open`). Set `llm4s.metrics.enabled = false` to get the
llm4s noop collector instead. No prompt, completion or chat message reaches these lines: the collector only sees
provider, model and metric labels, and every label value is sanitised and bounded. Likewise `llm4s.tracing.mode` is
`noop` by default, which leaves provider clients unwrapped. `TRACING_MODE` opts into a backend by wrapping each client
with the llm4s tracing decorator; an unknown backend aborts startup. Console content capture is forced to `false` even
if an operator config tries to enable it.

New dashboard panels, in the "LLM providers" row:

| Panel | LogQL |
|---|---|
| LLM provider latency p95 | ``quantile_over_time(0.95, {app="sbots"} \|= "[stats] type=llm event=request" \| regexp `provider=(?P<provider>\S+).*latency_ms=(?P<l>\d+)` \| unwrap l [$__interval]) by (provider)`` |
| LLM provider outcomes | ``sum by (outcome) (count_over_time({app="sbots"} \|= "[stats] type=llm event=request" \| regexp `outcome=(?P<outcome>\S+)` [$__interval]))`` |
| LLM retries | ``sum by (provider) (count_over_time({app="sbots"} \|= "[stats] type=llm" \|= "metric=llm4s.retries" \| regexp `provider=(?P<provider>\S+)` [$__interval]))`` |
| LLM circuit breaker transitions | ``sum by (state) (count_over_time({app="sbots"} \|= "[stats] type=llm" \|= "metric=llm4s.circuit.breaker.transitions" \| regexp `state=(?P<state>\S+)` [$__interval]))`` |

## How it works

- `chatcore.Logger` is the only `LogWriter`: it goes through log4s and logback. The llm metrics collector logs through
  log4s directly (the llm4s `MetricsCollector` interface is synchronous), so it reaches the same appenders.
- Production starts with `-Dlogback.configurationFile=logback-main.xml` (`deploy.yml`). Logback only reads this from a
  system property, and every module ships its own `logback.xml`, so the file needs a unique name.
- `logback-main.xml` logs to the console and includes `${LOG_EXTRA:-logback-noop.xml}`. When `LOG_EXTRA=logback-loki.xml`
  the loki4j appender is added. An empty Loki url breaks the whole logback startup, so the appender is declared only
  when it is enabled.
- Local runs and tests do not set `LOG_EXTRA`, so nothing is shipped.

## Setup

| Name | Kind | Value |
|---|---|---|
| `LOKI_URL` | repository variable | base url of the stack's Loki, e.g. `https://logs-prod-XXX.grafana.net` (the push path is added by the deploy) |
| `LOKI_USER` | repository variable | numeric Loki user (instance id) |
| `LOKI_TOKEN` | repository secret | Grafana Cloud access policy token with the `logs:write` scope |

Url and user are in Grafana Cloud, My Account, the stack, Loki, Details. The deploy writes them into the OpenRC
script (`/etc/init.d/sbots`, readable by root only) only when all three are set; otherwise shipping stays off.

## Fallback

If the appender causes trouble (memory, blocking), remove `LOG_EXTRA` from the deploy and tail `sbots.log` with
Grafana Alloy instead (see #1445).
