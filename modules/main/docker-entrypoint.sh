#!/bin/sh
# Migrates the DB on the /data volume (first run: the new DB is used as is), then starts the bots.
# `docker-entrypoint.sh prepare` stops after the checks and the migration (used by scripts/dockerSmokeTest.sh).
set -eu

: "${WEBHOOK_HOST_URL:?set WEBHOOK_HOST_URL (https://<public host>:443, where Telegram reaches the proxy)}"
: "${GEMINI_API_KEY:?set GEMINI_API_KEY}"
: "${OPENROUTER_API_KEY:?set OPENROUTER_API_KEY}"

if ls /app/tokens/*.token >/dev/null 2>&1; then :; else
  echo "[entrypoint] no *.token file in /app/tokens: mount the tokens directory" >&2
  exit 1
fi

cp /app/botDBBase.sqlite3 /app/DBMigration.sql /data/
sh /app/updateProdDB.sh /data
rm -f /data/DBMigration.sql

if [ -n "${WEBHOOK_CERTIFICATE:-}" ] && [ ! -r "$WEBHOOK_CERTIFICATE" ]; then
  echo "[entrypoint] WEBHOOK_CERTIFICATE=$WEBHOOK_CERTIFICATE is not readable: mount the certificate" >&2
  exit 1
fi

[ "${1:-}" = "prepare" ] && exit 0

exec java \
  -Xms64m -Xmx256m -Xss512k -XX:+UseG1GC -XX:G1PeriodicGCInterval=600000 -XX:MaxMetaspaceSize=160m \
  -XX:ReservedCodeCacheSize=64m -XX:+ExitOnOutOfMemoryError \
  -XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=/data/oom.hprof \
  -Dsbots.repoRoot=/data -Dsbots.projectRoot=/data -Dsbots.logFile=/data/log.txt \
  -Dlogback.configurationFile=logback-main.xml \
  -cp /app/main.jar:/app/tokens com.benkio.main.MainWebhook
