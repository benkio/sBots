#!/bin/sh
# Self-signed certificate for the webhook, for a host with no DNS name: Telegram accepts it when the certificate is
# uploaded with setWebhook (the app does it from WEBHOOK_CERTIFICATE) and its CN is the host.
# Usage: docker/gen-cert.sh <public ip or host> [output dir, default docker/certs]
set -eu
host="${1:?usage: gen-cert.sh <public ip or host> [output dir]}"
out="${2:-$(dirname "$0")/certs}"
mkdir -p "$out"
case "$host" in
  *[!0-9.]*) san="DNS:$host" ;;
  *) san="IP:$host" ;;
esac
openssl req -x509 -newkey rsa:2048 -nodes -days 3650 \
  -keyout "$out/key.pem" -out "$out/cert.pem" \
  -subj "/CN=$host" -addext "subjectAltName=$san"
chmod 644 "$out/cert.pem"
chmod 600 "$out/key.pem"
echo "[gen-cert] $out/cert.pem (CN=$host, valid 10 years)"
