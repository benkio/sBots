# The runtime image of the bots (webhook mode). It is built from a staging directory prepared by
# `scripts/buildDockerImage.sh` (jar, freshly generated DB, migration files): run that script, not `docker build` alone.
#
# Nothing secret is baked in:
#  - the bot tokens (`<botId>_<botName>[_discord|_irc].token`) are mounted as a directory on /app/tokens, which is on the
#    classpath like the resources the tokens are read from;
#  - the LLM keys, the ops chat, the healthcheck url, the webhook host are environment variables (see docker/.env.example);
#  - the DB lives on the /data volume.
FROM eclipse-temurin:21-jre-alpine

RUN apk add --no-cache sqlite tini \
 && addgroup -S sbots && adduser -S -G sbots -h /data sbots \
 && mkdir -p /app /app/tokens /data/run && chown -R sbots:sbots /data

COPY main.jar botDBBase.sqlite3 DBMigration.sql updateProdDB.sh docker-entrypoint.sh /app/
RUN chmod +x /app/docker-entrypoint.sh

USER sbots
# the config reads the DB as `../botDB.sqlite3`: the working directory is one level below the volume root
WORKDIR /data/run
VOLUME /data

# plain HTTP behind the reverse proxy (Caddy) that terminates TLS for Telegram
ENV HOST_URL=0.0.0.0 \
    PORT=8443
EXPOSE 8443

ENTRYPOINT ["/sbin/tini", "--", "/app/docker-entrypoint.sh"]
