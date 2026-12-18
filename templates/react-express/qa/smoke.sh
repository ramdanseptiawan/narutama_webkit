#!/bin/sh
set -eu

cd /opt/narutama
postgres=/usr/lib/postgresql/17/bin
work=$(mktemp -d)
port=15439
pg_pid=''
nginx_pid=''
api_pid=''
vite_pid=''
cleanup() {
    status=$?
    trap - EXIT
    if [ "$status" -ne 0 ]; then
        for log in "$work"/*.log; do
            [ -f "$log" ] && tail -30 "$log"
        done
    fi
    for pid in "$nginx_pid" "$api_pid" "$vite_pid" "$pg_pid"; do
        [ -z "$pid" ] || kill "$pid" 2>/dev/null || true
    done
    wait 2>/dev/null || true
    rm -rf "$work"
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# Docker uses postgres for initdb. An Android PRoot container runs as the app UID.
as_db() {
    if [ "$(id -u)" = 0 ]; then
        runuser -u postgres -- "$@"
    else
        "$@"
    fi
}
if [ "$(id -u)" = 0 ]; then
    chown postgres:postgres "$work"
fi
export LC_ALL=C.UTF-8
as_db "$postgres/initdb" -U postgres --auth-host=scram-sha-256 --auth-local=trust \
    --no-instructions -D "$work/pg" > "$work/initdb.log" 2>&1
as_db "$postgres/postgres" -D "$work/pg" -h 127.0.0.1 -p "$port" -k "$work" \
    > "$work/postgres.log" 2>&1 &
pg_pid=$!

retry() {
    remaining=60
    until "$@"; do
        remaining=$((remaining - 1))
        [ "$remaining" -gt 0 ] || return 1
        sleep 0.5
    done
}
retry "$postgres/pg_isready" -q -h "$work" -p "$port"
psql -X -h "$work" -p "$port" -U postgres -v ON_ERROR_STOP=1 <<'SQL'
CREATE ROLE migrate LOGIN PASSWORD 'fixture-migrate';
CREATE ROLE notes_api LOGIN PASSWORD 'fixture-api';
CREATE DATABASE catatan OWNER migrate;
\connect catatan
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
SQL

MIGRATION_DATABASE_URL="postgresql://migrate:fixture-migrate@127.0.0.1:$port/catatan" node backend/migrate.js
psql -X -h "$work" -p "$port" -U postgres -d catatan -v ON_ERROR_STOP=1 <<'SQL'
GRANT USAGE ON SCHEMA public TO notes_api;
GRANT SELECT, INSERT, UPDATE, DELETE ON notes TO notes_api;
GRANT USAGE ON SEQUENCE notes_id_seq TO notes_api;
SQL

export DATABASE_URL="postgresql://notes_api:fixture-api@127.0.0.1:$port/catatan"
node backend/server.js > "$work/api.log" 2>&1 &
api_pid=$!
retry curl -fsS -o /dev/null http://127.0.0.1:8081/health/ready
node frontend/node_modules/vite/bin/vite.js frontend --host 127.0.0.1 --port 5173 --strictPort \
    > "$work/vite.log" 2>&1 &
vite_pid=$!
retry curl -fsS -o /dev/null http://127.0.0.1:5173/
nginx -t -p "$work/" -c /opt/narutama/gateway/dev.conf
nginx -p "$work/" -c /opt/narutama/gateway/dev.conf -g 'daemon off;' > "$work/nginx.log" 2>&1 &
nginx_pid=$!
retry curl -fsS -o /dev/null http://127.0.0.1:8080/

node qa/assert-http.mjs write
kill "$api_pid"
wait "$api_pid" || true
api_pid=''
as_db "$postgres/pg_ctl" -D "$work/pg" -m fast -w stop
wait "$pg_pid" || true
pg_pid=''
as_db "$postgres/postgres" -D "$work/pg" -h 127.0.0.1 -p "$port" -k "$work" \
    >> "$work/postgres.log" 2>&1 &
pg_pid=$!
retry "$postgres/pg_isready" -q -h "$work" -p "$port"
node backend/server.js > "$work/api.log" 2>&1 &
api_pid=$!
retry curl -fsS -o /dev/null http://127.0.0.1:8081/health/ready
node qa/assert-http.mjs recover
printf 'fullstack=ok gateway=ok persistence=ok\n'
