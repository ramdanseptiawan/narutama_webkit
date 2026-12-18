#!/bin/sh
set -eu
cd /workspace
export LC_ALL=C.UTF-8
pg=/usr/lib/postgresql/17/bin
work=$(mktemp -d /tmp/nw.XXXXXX)
dbpid=
apipid=
webpid=
gatewaypid=
cleanup() {
    trap - EXIT
    for pid in "$gatewaypid" "$webpid" "$apipid"; do
        [ -z "$pid" ] || kill "$pid" 2>/dev/null || true
    done
    if [ -n "$dbpid" ]; then
        "$pg/pg_ctl" -D /workspace/.narutama/postgres -m fast -w -t 10 stop >/dev/null 2>&1 ||
            kill "$dbpid" 2>/dev/null || true
    fi
    wait 2>/dev/null || true
    rm -rf "$work"
}
trap cleanup EXIT
trap 'exit 143' TERM
trap 'exit 130' INT
retry() {
    remaining=60
    until "$@"; do
        remaining=$((remaining - 1))
        [ "$remaining" -gt 0 ] || return 1
        sleep 0.5
    done
}
query() {
    PGPASSWORD="$NARUTAMA_DB_ADMIN" psql -X -h 127.0.0.1 -p "$NARUTAMA_DB_PORT" -U postgres -v ON_ERROR_STOP=1 "$@"
}
start_gateway() {
    printf 'phase=gateway\n'
    nginx -t -p "$work/" -c "$work/nginx.conf"
    nginx -p "$work/" -c "$work/nginx.conf" -g 'daemon off;' &
    gatewaypid=$!
    retry curl -fs -o /dev/null "$NARUTAMA_ORIGIN/"
    kill -0 "$gatewaypid"
}
ready() {
    printf 'ready=%s\n' "$NARUTAMA_RUN_TOKEN"
    IFS= read -r control || true
}
react_gateway() {
    sed -e "s/127.0.0.1:8080/127.0.0.1:$NARUTAMA_GATEWAY_PORT/g" \
        -e "s/127.0.0.1:8081/127.0.0.1:$NARUTAMA_API_PORT/g" \
        -e "s/127.0.0.1:5173/127.0.0.1:$NARUTAMA_WEB_PORT/g" gateway/dev.conf > "$work/nginx.conf"
}
api_gateway() {
    cat > "$work/nginx.conf" <<CONF
pid nginx.pid;
error_log stderr;
events { worker_connections 32; }
http {
    server {
        listen 127.0.0.1:$NARUTAMA_GATEWAY_PORT default_server;
        server_name "";
        return 404;
    }
    server {
        listen 127.0.0.1:$NARUTAMA_GATEWAY_PORT;
        server_name localhost 127.0.0.1;
        client_max_body_size 8k;
        location = / { default_type application/json; return 200 '{"api":"/api/notes"}'; }
        location /api/ { proxy_pass http://127.0.0.1:$NARUTAMA_API_PORT; }
        location / { return 404; }
    }
}
CONF
}
export NARUTAMA_ORIGIN="http://127.0.0.1:$NARUTAMA_GATEWAY_PORT"
if [ "$NARUTAMA_STACK" = frontend ]; then
    printf 'phase=application\n'
    node frontend/node_modules/vite/bin/vite.js frontend --host 127.0.0.1 --port "$NARUTAMA_WEB_PORT" --strictPort &
    webpid=$!
    retry curl -fs -o /dev/null "http://127.0.0.1:$NARUTAMA_WEB_PORT/"
    kill -0 "$webpid"
    react_gateway
    start_gateway
    ready
    exit 0
fi
if [ "$NARUTAMA_STACK" = go ]; then
    printf 'phase=application\n'
    mkdir -p .narutama/go-cache
    GOCACHE=/workspace/.narutama/go-cache CGO_ENABLED=0 GOTOOLCHAIN=local GOPROXY=off GOSUMDB=off \
        /opt/go/bin/go build -trimpath -o "$work/notes" .
    "$work/notes" &
    apipid=$!
    retry curl -fs -o /dev/null "http://127.0.0.1:$NARUTAMA_API_PORT/health/ready"
    kill -0 "$apipid"
    api_gateway
    start_gateway
    ready
    exit 0
fi

printf 'phase=database\n'
if [ ! -f .narutama/postgres/PG_VERSION ]; then
    mkdir -p .narutama/postgres
    printf '%s\n' "$NARUTAMA_DB_ADMIN" > "$work/password"
    chmod 600 "$work/password"
    "$pg/initdb" -U postgres --auth=scram-sha-256 --pwfile="$work/password" \
        --no-instructions -D .narutama/postgres
    rm "$work/password"
fi
"$pg/postgres" -D /workspace/.narutama/postgres -h 127.0.0.1 -p "$NARUTAMA_DB_PORT" -k '' &
dbpid=$!
retry query -d postgres -Atqc 'select 1' >/dev/null
kill -0 "$dbpid"
query -d postgres -v "migrate=$NARUTAMA_DB_MIGRATE" -v "api=$NARUTAMA_DB_API" -v "dbname=$NARUTAMA_DB_NAME" <<'SQL'
SELECT format('CREATE ROLE migrate LOGIN PASSWORD %L', :'migrate')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='migrate') \gexec
SELECT format('CREATE ROLE notes_api LOGIN PASSWORD %L', :'api')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='notes_api') \gexec
SELECT format('CREATE DATABASE %I OWNER migrate', :'dbname')
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname=:'dbname') \gexec
SQL

printf 'phase=migration\n'
export NARUTAMA_ORIGIN="http://127.0.0.1:$NARUTAMA_GATEWAY_PORT"
case "$NARUTAMA_STACK" in
    react|backend)
        export MIGRATION_DATABASE_URL="postgresql://migrate:$NARUTAMA_DB_MIGRATE@127.0.0.1:$NARUTAMA_DB_PORT/$NARUTAMA_DB_NAME"
        node backend/migrate.js
        ;;
    react-go)
        PGPASSWORD="$NARUTAMA_DB_MIGRATE" psql -X -h 127.0.0.1 -p "$NARUTAMA_DB_PORT" \
            -U migrate -d "$NARUTAMA_DB_NAME" -v ON_ERROR_STOP=1 -f backend/migrations/001-notes.sql
        ;;
    laravel)
        export APP_ENV=local APP_DEBUG=false APP_URL="$NARUTAMA_ORIGIN"
        export SESSION_DRIVER=file CACHE_STORE=file QUEUE_CONNECTION=sync
        export DB_CONNECTION=pgsql DB_HOST=127.0.0.1 DB_PORT="$NARUTAMA_DB_PORT" DB_DATABASE="$NARUTAMA_DB_NAME"
        export APP_KEY="$NARUTAMA_APP_KEY"
        DB_USERNAME=migrate DB_PASSWORD="$NARUTAMA_DB_MIGRATE" php artisan migrate --force
        ;;
    *) exit 2 ;;
esac
query -d "$NARUTAMA_DB_NAME" <<'SQL'
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO notes_api;
GRANT SELECT, INSERT, UPDATE, DELETE ON notes TO notes_api;
GRANT USAGE ON SEQUENCE notes_id_seq TO notes_api;
SQL

printf 'phase=application\n'
if [ "$NARUTAMA_STACK" = react ] || [ "$NARUTAMA_STACK" = backend ]; then
    export DATABASE_URL="postgresql://notes_api:$NARUTAMA_DB_API@127.0.0.1:$NARUTAMA_DB_PORT/$NARUTAMA_DB_NAME"
    HOST=127.0.0.1 PORT="$NARUTAMA_API_PORT" node backend/server.js &
    apipid=$!
    retry curl -fs -o /dev/null "http://127.0.0.1:$NARUTAMA_API_PORT/health/ready"
    kill -0 "$apipid"
    if [ "$NARUTAMA_STACK" = react ]; then
        node frontend/node_modules/vite/bin/vite.js frontend --host 127.0.0.1 --port "$NARUTAMA_WEB_PORT" --strictPort &
        webpid=$!
        retry curl -fs -o /dev/null "http://127.0.0.1:$NARUTAMA_WEB_PORT/"
        kill -0 "$webpid"
        react_gateway
    else
        api_gateway
    fi
elif [ "$NARUTAMA_STACK" = react-go ]; then
    mkdir -p .narutama/go-cache
    (
        cd backend
        GOCACHE=/workspace/.narutama/go-cache CGO_ENABLED=0 GOTOOLCHAIN=local GOPROXY=off GOSUMDB=off \
            /opt/go/bin/go build -mod=vendor -trimpath -o "$work/notes" .
    )
    export DATABASE_URL="postgresql://notes_api:$NARUTAMA_DB_API@127.0.0.1:$NARUTAMA_DB_PORT/$NARUTAMA_DB_NAME?sslmode=disable"
    "$work/notes" &
    apipid=$!
    retry curl -fs -o /dev/null "http://127.0.0.1:$NARUTAMA_API_PORT/health/ready"
    kill -0 "$apipid"
    node frontend/node_modules/vite/bin/vite.js frontend --host 127.0.0.1 --port "$NARUTAMA_WEB_PORT" --strictPort &
    webpid=$!
    retry curl -fs -o /dev/null "http://127.0.0.1:$NARUTAMA_WEB_PORT/"
    kill -0 "$webpid"
    react_gateway
else
    export DB_USERNAME=notes_api DB_PASSWORD="$NARUTAMA_DB_API"
    cat > "$work/fpm.conf" <<CONF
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
    php-fpm8.4 --nodaemonize --fpm-config "$work/fpm.conf" &
    apipid=$!
    retry test -S "$work/fpm.sock"
    kill -0 "$apipid"
    sed -e "s/127.0.0.1:8080/127.0.0.1:$NARUTAMA_GATEWAY_PORT/g" \
        -e 's|__PUBLIC_ROOT__|/workspace/public|g' \
        -e "s|__FPM_SOCKET__|$work/fpm.sock|g" gateway/dev.conf > "$work/nginx.conf"
    if ! grep -Eq 'fastcgi_param[[:space:]]+HTTP_HOST' "$work/nginx.conf"; then
        awk '{ print } /include \/etc\/nginx\/fastcgi_params;/ { print "            fastcgi_param HTTP_HOST $host:$server_port;" }' \
            "$work/nginx.conf" > "$work/nginx.conf.tmp" && mv "$work/nginx.conf.tmp" "$work/nginx.conf"
    fi
fi
start_gateway
if [ "$NARUTAMA_STACK" = react ] || [ "$NARUTAMA_STACK" = react-go ] || [ "$NARUTAMA_STACK" = backend ]; then
    retry curl -fs -o /dev/null "$NARUTAMA_ORIGIN/api/notes"
fi
ready
