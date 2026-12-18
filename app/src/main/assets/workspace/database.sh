#!/bin/sh
set -eu
cd /workspace
pg=/usr/lib/postgresql/17/bin
admin() {
    PGPASSWORD="$NARUTAMA_DB_ADMIN" "$pg/psql" -X -h 127.0.0.1 -p "$NARUTAMA_DB_PORT" -U postgres -v ON_ERROR_STOP=1 "$@"
}
if [ "$1" = backup ]; then
    PGPASSWORD="$NARUTAMA_DB_ADMIN" "$pg/pg_dump" -Fc --no-owner --no-acl \
        -h 127.0.0.1 -p "$NARUTAMA_DB_PORT" -U postgres -d "$NARUTAMA_DB_NAME" \
        -f /narutama/notes.dump
    exit 0
fi
[ "$1" = restore ]
name="$2"
case "$name" in restored_*) ;; *) exit 2 ;; esac
success=no
cleanup() {
    if [ "$success" = no ]; then
        admin -d postgres -v "db=$name" <<'SQL' || true
SELECT format('DROP DATABASE %I', :'db') \gexec
SQL
    fi
}
trap cleanup EXIT
admin -d postgres -v "db=$name" <<'SQL'
SELECT format('CREATE DATABASE %I OWNER migrate', :'db') \gexec
SQL
PGPASSWORD="$NARUTAMA_DB_MIGRATE" "$pg/pg_restore" --exit-on-error --single-transaction \
    --no-owner --no-acl -h 127.0.0.1 -p "$NARUTAMA_DB_PORT" -U migrate \
    -d "$name" /narutama/notes.dump
admin -d "$name" <<'SQL'
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO notes_api;
GRANT SELECT, INSERT, UPDATE, DELETE ON notes TO notes_api;
GRANT USAGE ON SEQUENCE notes_id_seq TO notes_api;
SQL
PGPASSWORD="$NARUTAMA_DB_API" "$pg/psql" -X -h 127.0.0.1 -p "$NARUTAMA_DB_PORT" -U notes_api \
    -d "$name" -v ON_ERROR_STOP=1 -Atqc 'SELECT count(*) FROM public.notes; SELECT id,body,created_at FROM public.notes LIMIT 1;'
success=yes
