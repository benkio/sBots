#!/bin/sh
# Builds the Docker image of the bots: sbt generates the DB and the jar, then they are staged with the entrypoint and the
# migration files in target/docker (the build context of modules/main/Dockerfile).
# Usage (repository root): scripts/buildDockerImage.sh [image tag, default sbots:local]
# The jar holds no token: they are mounted at run time (docker/docker-compose.yml). Do not run it with the *.token files
# in the module resources, or they would end up in the image.
set -eu
tag="${1:-sbots:local}"

# botDB is not a dependency of main (its tracked youTubeApiKey.token never reaches the jar)
if find modules -name '*.token' -path '*/src/main/resources/*' ! -path 'modules/botDB/*' | grep -q .; then
  echo "[buildDockerImage] *.token files found in the module resources: they would be baked into the jar. Move them out." >&2
  exit 1
fi

sbt "dbSetup; assembly"
stage=target/docker
rm -rf "$stage" && mkdir -p "$stage"
cp target/out/jvm/scala-*/main/main.jar "$stage/main.jar"
cp botDB.sqlite3 "$stage/botDBBase.sqlite3"
cp DBMigration.sql scripts/updateProdDB.sh modules/main/docker-entrypoint.sh "$stage/"
docker build -f modules/main/Dockerfile -t "$tag" "$stage"
