#!/bin/sh
# Replaces the production DB with the freshly generated one, carrying over the production data (DBMigration.sql).
# Usage: updateProdDB.sh <deploy dir>
# Expects in <deploy dir>: botDBBase.sqlite3 (new DB), DBMigration.sql and, unless it is the first deploy, botDB.sqlite3 (prod).
# The production DB is only replaced when the migration succeeds: otherwise it is restored. On success the previous prod
# DB is kept as botDB.sqlite3.bak.
# A run that was interrupted (a container killed, a lost ssh session) leaves botDBProdOld.sqlite3 behind: it is recovered
# before anything else, so a missing botDB.sqlite3 is never mistaken for a first deploy while the production data sits
# in the leftover.
set -eu
cd "$1"

# The new DB is always a fresh, untouched copy: a journal left by a sqlite3 that was killed on the previous copy would
# be taken for a hot journal of this one and roll it back (corrupting it).
rm -f botDBBase.sqlite3-journal botDBBase.sqlite3-wal botDBBase.sqlite3-shm

if [ -f botDBProdOld.sqlite3 ]; then
  if [ ! -f botDB.sqlite3 ]; then
    # interrupted after the production DB was set aside, before the new one was installed: put it back and migrate again
    echo "[updateProdDB] interrupted migration found: restoring the production DB from botDBProdOld.sqlite3" >&2
    mv botDBProdOld.sqlite3 botDB.sqlite3
  else
    # the new DB is only installed after a successful migration: only the rename of the backup was interrupted
    echo "[updateProdDB] interrupted migration found: the new DB was installed, keeping the previous one as botDB.sqlite3.bak" >&2
    mv -f botDBProdOld.sqlite3 botDB.sqlite3.bak
  fi
fi

if [ ! -f botDB.sqlite3 ]; then
  echo "[updateProdDB] no production DB found: first deploy, using the new DB as is"
  mv botDBBase.sqlite3 botDB.sqlite3
  exit 0
fi

mv botDB.sqlite3 botDBProdOld.sqlite3
if sqlite3 -bail botDBBase.sqlite3 < DBMigration.sql; then
  mv botDBBase.sqlite3 botDB.sqlite3
  mv -f botDBProdOld.sqlite3 botDB.sqlite3.bak
  echo "[updateProdDB] migration done, previous production DB kept as botDB.sqlite3.bak"
else
  echo "[updateProdDB] migration FAILED: restoring the production DB" >&2
  mv -f botDBProdOld.sqlite3 botDB.sqlite3
  rm -f botDBBase.sqlite3
  exit 1
fi
