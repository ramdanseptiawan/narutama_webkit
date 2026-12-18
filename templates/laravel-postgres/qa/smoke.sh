#!/bin/sh
set -eu

cd /opt/narutama-laravel
export LC_ALL=C.UTF-8
postgres=/usr/lib/postgresql/17/bin
work=$(mktemp -d /tmp/l.XXXXXX)
pg_pid=''
fpm_pid=''
nginx_pid=''
cleanup() {
    status=$?
    trap - EXIT
    if [ "$status" -ne 0 ]; then
        for log in "$work"/*.log; do
            [ -f "$log" ] && tail -30 "$log"
        done
    fi
    for pid in "$nginx_pid" "$fpm_pid" "$pg_pid"; do
        [ -z "$pid" ] || kill "$pid" 2>/dev/null || true
    done
    wait 2>/dev/null || true
    rm -rf "$work"
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

as_db() {
    if [ "$(id -u)" = 0 ]; then
        runuser -u postgres -- "$@"
    else
        "$@"
    fi
}
if [ "$(id -u)" = 0 ]; then
    chmod 755 "$work"
    install -d -o postgres -g postgres "$work/db"
else
    mkdir "$work/db"
fi

as_db "$postgres/initdb" -D "$work/db" -U postgres --no-instructions \
    --auth-host=scram-sha-256 --auth-local=trust > "$work/initdb.log" 2>&1
as_db "$postgres/postgres" -D "$work/db" -k "$work/db" -h 127.0.0.1 -p 15439 \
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
retry "$postgres/pg_isready" -q -U postgres -h "$work/db" -p 15439
psql -X -h "$work/db" -p 15439 -U postgres -v ON_ERROR_STOP=1 <<'SQL'
CREATE ROLE migrate LOGIN PASSWORD 'fixture-migrate';
CREATE ROLE notes_api LOGIN PASSWORD 'fixture-api';
CREATE DATABASE catatan OWNER migrate;
\connect catatan
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
SQL
export APP_ENV=production APP_DEBUG=false APP_URL=http://127.0.0.1:8080
export APP_KEY="base64:$(php -r 'echo base64_encode(random_bytes(32));')"
export SESSION_DRIVER=file CACHE_STORE=file QUEUE_CONNECTION=sync
export DB_CONNECTION=pgsql DB_HOST=127.0.0.1 DB_PORT=15439 DB_DATABASE=catatan
DB_USERNAME=migrate DB_PASSWORD=fixture-migrate php artisan migrate --force
psql -X -h "$work/db" -p 15439 -U postgres -d catatan -v ON_ERROR_STOP=1 <<'SQL'
GRANT USAGE ON SCHEMA public TO notes_api;
GRANT SELECT, INSERT, UPDATE, DELETE ON notes TO notes_api;
GRANT USAGE ON SEQUENCE notes_id_seq TO notes_api;
SQL
export DB_USERNAME=notes_api DB_PASSWORD=fixture-api
export NARUTAMA_QA_WORK="$work"

{
cat <<CONF
[global]
error_log = $work/fpm.log

[narutama]
listen = $work/fpm.sock
listen.mode = 0600
pm = static
pm.max_children = 2
clear_env = no
catch_workers_output = yes
CONF
if [ "$(id -u)" = 0 ]; then
    cat <<CONF
user = www-data
group = www-data
listen.owner = www-data
listen.group = www-data
CONF
fi
} > "$work/fpm.conf"
php-fpm8.4 --nodaemonize --fpm-config "$work/fpm.conf" &
fpm_pid=$!
retry test -S "$work/fpm.sock"
{
    if [ "$(id -u)" = 0 ]; then printf 'user www-data;\n'; fi
    sed -e 's|__PUBLIC_ROOT__|/opt/narutama-laravel/public|g' \
        -e "s|__FPM_SOCKET__|$work/fpm.sock|g" gateway/dev.conf
} > "$work/nginx.conf"
nginx -t -p "$work/" -c "$work/nginx.conf"
nginx -p "$work/" -c "$work/nginx.conf" -g 'daemon off;' > "$work/nginx.log" 2>&1 &
nginx_pid=$!
retry curl -fsS -o /dev/null http://127.0.0.1:8080/
node qa/assert-http.mjs write
kill "$fpm_pid"
wait "$fpm_pid" || true
fpm_pid=''
as_db "$postgres/pg_ctl" -D "$work/db" -m fast -w stop
wait "$pg_pid" || true
pg_pid=''
as_db "$postgres/postgres" -D "$work/db" -k "$work/db" -h 127.0.0.1 -p 15439 \
    >> "$work/postgres.log" 2>&1 &
pg_pid=$!
retry "$postgres/pg_isready" -q -U postgres -h "$work/db" -p 15439
php-fpm8.4 --nodaemonize --fpm-config "$work/fpm.conf" &
fpm_pid=$!
retry curl -fsS -o /dev/null http://127.0.0.1:8080/
node qa/assert-http.mjs recover
printf 'laravel=ok fastcgi=ok persistence=ok\n'
