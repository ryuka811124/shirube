#!/usr/bin/env bash
# PostgreSQL with PostGIS, and GeoServer, without root or Docker, on 127.0.0.1 only.
#   scripts/services.sh start | stop | status | psql | new-db
set -euo pipefail
cd "$(dirname "$0")/.."
. scripts/env.sh
need "PostgreSQL 16 と PostGIS" "$PG_CTL" PG_BIN

start_db() {
  local d="$DATA_DIR/pg"
  [ -f "$d/PG_VERSION" ] || with_libs "$PG/initdb" -D "$d" -U shirube --auth=trust --encoding=UTF8 --no-locale >/dev/null
  if ! with_libs "$PG_CTL" -D "$d" status >/dev/null 2>&1; then
    with_libs "$PG_CTL" -D "$d" -l "$DATA_DIR/pg.log" -w -o "-p $PGPORT -k '' -c listen_addresses=127.0.0.1 -c shared_buffers=128MB -c max_connections=40 -c jit=off -c timezone=Asia/Tokyo" start >/dev/null
  fi
  echo "PostgreSQL: 127.0.0.1:$PGPORT"
}

new_db() {
  psql_ -d postgres -q -c "DROP DATABASE IF EXISTS $SHIRUBE_DB WITH (FORCE)" -c "CREATE DATABASE $SHIRUBE_DB" 2>&1 | grep -v 'does not exist' || true
  psql_ -d "$SHIRUBE_DB" -q -f db/schema.sql -f db/people.sql
}

start_geoserver() {
  local d="$DATA_DIR/geoserver"
  need GeoServer "$(pick "$GEOSERVER_HOME/bin/startup.sh")" GEOSERVER_HOME
  mkdir -p "$d/data" "$d/tmp" "$d/base"
  [ -f "$DATA_DIR/geoserver-password" ] || (umask 077; head -c 12 /dev/urandom | base64 | tr '+/' 'ab' >"$DATA_DIR/geoserver-password")
  if ! alive "$d/pid"; then
    (cd "$GEOSERVER_HOME" && exec nohup java -Xms128m -Xmx512m -XX:+UseSerialGC -DGEOSERVER_DATA_DIR="$d/data" -Djava.awt.headless=true -Djava.io.tmpdir="$d/tmp" \
      -DGEOSERVER_CSRF_DISABLED=true -DALLOW_ENV_PARAMETRIZATION=false \
      -jar start.jar jetty.http.host=127.0.0.1 jetty.http.port="$GSPORT" >"$d/geoserver.log" 2>&1) &
    echo $! >"$d/pid"
    wait_for "http://127.0.0.1:$GSPORT/geoserver/web/" 60 || { tail -30 "$d/geoserver.log"; exit 1; }
  fi
  # The first start with a loaded city: own password, layers and styles.
  if [ ! -f "$d/published" ]; then
    if [ -f gis/out/hillshade.tif ]; then geoserver/publish.sh; else echo "地図のデータがまだありません。gis/build.sh のあとに geoserver/publish.sh を実行してください" >&2; fi
  fi
  echo "GeoServer: http://localhost:$GSPORT/geoserver（admin、パスワードは $DATA_DIR/geoserver-password）"
}

mkdir -p "$DATA_DIR"
case "${1:-status}" in
  start) start_db; [ "${2:-}" = db ] || start_geoserver ;;
  new-db) new_db ;;
  stop)
    stop_pid "$DATA_DIR/geoserver/pid" GeoServer
    with_libs "$PG_CTL" -D "$DATA_DIR/pg" -m fast -w stop >/dev/null 2>&1 && echo "PostgreSQL を停止しました" || true ;;
  status)
    curl -sf -o /dev/null "http://127.0.0.1:$GSPORT/geoserver/web/" && echo "GeoServer: 起動中" || echo "GeoServer: 停止"
    psql_ -d postgres -tAc "SELECT 'PostgreSQL: 起動中'" 2>/dev/null || echo "PostgreSQL: 停止" ;;
  psql) shift; psql_ -d "$SHIRUBE_DB" "$@" ;;
  *) echo "使い方: $0 start [db] | stop | status | psql | new-db" >&2; exit 1 ;;
esac
