#!/usr/bin/env bash
# The server: scripts/app.sh start | stop | restart | seed | log
set -euo pipefail
cd "$(dirname "$0")/.."
. scripts/env.sh
BIN=server/build/install/shirube-server/bin/shirube-server
RUN="$DATA_DIR/app-$SHIRUBE_PORT"
[ -x "$BIN" ] || { echo "先に scripts/build.sh を実行してください" >&2; exit 1; }
export SHIRUBE_WEB="$PWD/web/dist"

start() {
  alive "$RUN.pid" && { echo "起動しています: http://localhost:$SHIRUBE_PORT"; return; }
  (export JAVA_OPTS="${JAVA_OPTS:-}"; exec nohup "$BIN" serve >"$RUN.log" 2>&1) &
  echo $! >"$RUN.pid"
  wait_for "http://127.0.0.1:$SHIRUBE_PORT/healthz" 30 || { cat "$RUN.log"; exit 1; }
  echo "Shirube: http://localhost:$SHIRUBE_PORT"
}
case "${1:-start}" in
  start) start ;;
  stop) stop_pid "$RUN.pid" Shirube ;;
  restart) stop_pid "$RUN.pid" Shirube; start ;;
  seed) "$BIN" seed ;;
  log) tail -n 40 "$RUN.log" ;;
  *) echo "使い方: $0 start | stop | restart | seed | log" >&2; exit 1 ;;
esac
