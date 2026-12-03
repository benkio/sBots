#!/bin/sh
# Validates the Docker image of the bots and the TLS proxy, with no real credential and no Telegram call that matters
# (fake tokens and keys). Usage (repository root, after scripts/buildDockerImage.sh): scripts/dockerSmokeTest.sh [image]
#
# What it proves: the image is clean (no token baked in, non-root, DB inside), it refuses to start misconfigured, the DB
# migration runs on first start and on the next one, the app boots and stays up, and the proxy serves TLS with the
# self-signed certificate (verified, not -k) and forwards to the backend.
# What it cannot prove: the registration of the webhook at Telegram (needs the real tokens and would hijack the
# production webhook). That is checked after the deploy by scripts/healthProbe.sh (getWebhookInfo).
set -u
image="${1:-sbots:local}"
work=$(mktemp -d)
suffix=$$
fail=0
vol="sbots-smoke-data-$suffix"
net="sbots-smoke-net-$suffix"
containers=""

cleanup() {
  for c in $containers; do docker rm -f "$c" >/dev/null 2>&1; done
  docker volume rm -f "$vol" >/dev/null 2>&1
  docker network rm "$net" >/dev/null 2>&1
  rm -rf "$work"
}
trap cleanup EXIT

check() { # check <description> <command...>
  desc="$1"; shift
  if "$@" >"$work/out" 2>&1; then echo "ok:   $desc"; else echo "FAIL: $desc"; sed 's/^/      /' "$work/out" | tail -15; fail=1; fi
}

FAKE_TOKEN="000000:smoke-test-token-must-not-leak"
mkdir -p "$work/tokens"
for t in abar_ABarberoBot cala_CalandroBot; do printf '%s' "$FAKE_TOKEN" > "$work/tokens/$t.token"; done
env_args="-e WEBHOOK_HOST_URL=https://127.0.0.1:443 -e GEMINI_API_KEY=fake -e OPENROUTER_API_KEY=fake -e TELEGRAM_OPS_CHAT_ID=1 -e HEALTHCHECK_PING_URL=http://127.0.0.1:9/ping"

echo "== image content"
check "runs as a non-root user" sh -c "[ \"\$(docker run --rm --entrypoint id $image -u)\" != 0 ]"
check "no token file inside the image" sh -c "[ -z \"\$(docker run --rm --entrypoint find $image / -xdev -name '*.token')\" ]"
check "the generated DB holds the media" sh -c "[ \"\$(docker run --rm --entrypoint sqlite3 $image /app/botDBBase.sqlite3 'select count(*) from media')\" -gt 0 ]"

echo "== fail fast when misconfigured"
check "no configuration: exits non-zero" sh -c "! docker run --rm $image"
check "no tokens mounted: exits non-zero" sh -c "! docker run --rm $env_args $image prepare"

echo "== DB migration on the data volume"
docker volume create "$vol" >/dev/null
run_prepare() { docker run --rm $env_args -v "$vol:/data" -v "$work/tokens:/app/tokens:ro" "$image" prepare; }
check "first start: the DB is installed" run_prepare
count1=$(docker run --rm --entrypoint sqlite3 -v "$vol:/data" "$image" /data/botDB.sqlite3 'select count(*) from media' 2>/dev/null)
check "next start: migrates the existing DB and keeps a backup" sh -c "
  docker run --rm $env_args -v $vol:/data -v $work/tokens:/app/tokens:ro $image prepare &&
  docker run --rm --entrypoint test -v $vol:/data $image -f /data/botDB.sqlite3.bak"
count2=$(docker run --rm --entrypoint sqlite3 -v "$vol:/data" "$image" /data/botDB.sqlite3 'select count(*) from media' 2>/dev/null)
check "the media survive the migration ($count1 -> $count2)" test -n "$count1" -a "$count1" = "$count2"

echo "== boot"
boot="sbots-smoke-app-$suffix"
containers="$containers $boot"
docker run -d --name "$boot" $env_args -v "$vol:/data" -v "$work/tokens:/app/tokens:ro" "$image" >/dev/null
ready=0
for _ in $(seq 1 90); do
  docker logs "$boot" 2>&1 | grep -qF '[Main] [CRITICAL] dbLayer ready' && { ready=1; break; }
  [ "$(docker inspect -f '{{.State.Running}}' "$boot")" = "true" ] || break
  sleep 1
done
check "the configuration and the DB layer are loaded" test "$ready" = 1
sleep 10
check "the app is still running after the boot" test "$(docker inspect -f '{{.State.Running}}' "$boot")" = "true"
check "no secret in the logs" sh -c "! docker logs $boot 2>&1 | grep -q 'smoke-test-token-must-not-leak'"
docker logs "$boot" 2>&1 | tail -5 | sed 's/^/      log: /'

echo "== TLS proxy"
docker network create "$net" >/dev/null
"$(dirname "$0")/../docker/gen-cert.sh" 127.0.0.1 "$work/certs" >/dev/null
stub="sbots-smoke-stub-$suffix"; proxy="sbots-smoke-proxy-$suffix"
containers="$containers $stub $proxy"
docker run -d --name "$stub" --network "$net" busybox sh -c 'mkdir /www && echo backend-reached > /www/index.html && httpd -f -p 8443 -h /www' >/dev/null
docker run -d --name "$proxy" --network "$net" -p 127.0.0.1:18443:443 \
  -e WEBHOOK_HOST=127.0.0.1 -e BACKEND="$stub:8443" \
  -v "$(pwd)/docker/Caddyfile:/etc/caddy/Caddyfile:ro" -v "$work/certs:/certs:ro" caddy:2-alpine >/dev/null
body=""
for _ in $(seq 1 30); do
  body=$(curl -s --max-time 3 --cacert "$work/certs/cert.pem" https://127.0.0.1:18443/ 2>/dev/null) && [ -n "$body" ] && break
  sleep 1
done
check "HTTPS answers with the self-signed certificate verified and reaches the backend" test "$body" = "backend-reached"
if [ "$body" != "backend-reached" ]; then
  echo "      --- diagnostics (body='$body')"
  curl -sv --max-time 5 --cacert "$work/certs/cert.pem" https://127.0.0.1:18443/ 2>&1 | tail -15 | sed 's/^/      curl: /'
  docker logs "$proxy" 2>&1 | tail -15 | sed 's/^/      proxy: /'
  docker logs "$stub" 2>&1 | tail -5 | sed 's/^/      stub: /'
fi
check "the certificate is rejected without trusting it (it is really the self-signed one)" sh -c "! curl -sf --max-time 5 https://127.0.0.1:18443/"

[ "$fail" = 0 ] && echo "ALL CHECKS PASSED" || echo "SOME CHECKS FAILED"
exit "$fail"
