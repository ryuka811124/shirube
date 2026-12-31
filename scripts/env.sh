# Shared by the other scripts: finds the programs and sets ports and addresses.
# PG_BIN / GDAL_BIN / GEOSERVER_HOME / JAVA_HOME / ANDROID_HOME may point at them when they are elsewhere.
pick() { for p in "$@"; do [ -n "$p" ] && [ -x "$p" ] && { echo "$p"; return; }; done; echo ""; }
need() { [ -n "$2" ] || { echo "$1 が見つかりません（$3 で場所を指定してください）" >&2; exit 1; }; }

LOCAL_ROOT="$HOME/.local/opt/pggis" # packages unpacked without root keep their libraries here
PG_CTL=$(pick "${PG_BIN:+$PG_BIN/pg_ctl}" "$LOCAL_ROOT/usr/lib/postgresql/16/bin/pg_ctl" /usr/lib/postgresql/16/bin/pg_ctl "$(command -v pg_ctl || true)")
GDALINFO=$(pick "${GDAL_BIN:+$GDAL_BIN/gdalinfo}" "$LOCAL_ROOT/usr/bin/gdalinfo" "$(command -v gdalinfo || true)")
GEOSERVER_HOME=${GEOSERVER_HOME:-$HOME/.local/opt/geoserver}
[ -n "${JAVA_HOME:-}" ] || { [ -d "$HOME/.local/opt/jdk21" ] && export JAVA_HOME="$HOME/.local/opt/jdk21"; }
[ -n "${ANDROID_HOME:-}" ] || { [ -d "$HOME/.local/opt/android-sdk" ] && export ANDROID_HOME="$HOME/.local/opt/android-sdk"; }
[ -n "${JAVA_HOME:-}" ] && export PATH="$JAVA_HOME/bin:$PATH"

LIBS=""
if [ -d "$LOCAL_ROOT" ]; then
  L="$LOCAL_ROOT/usr/lib/x86_64-linux-gnu"
  LIBS="$LOCAL_ROOT/usr/lib:$L:$L/blas:$L/lapack:$L/ogdi/4.1"
fi
# Runs a program with the libraries of the unpacked packages, and only that program.
with_libs() {
  if [ -n "$LIBS" ]; then
    LD_LIBRARY_PATH="$LIBS" GDAL_DATA="$LOCAL_ROOT/usr/share/gdal" PROJ_LIB="$LOCAL_ROOT/usr/share/proj" PROJ_DATA="$LOCAL_ROOT/usr/share/proj" \
      PYTHONPATH="$LOCAL_ROOT/usr/lib/python3/dist-packages" "$@"
  else "$@"; fi
}

DATA_DIR=${SHIRUBE_SERVICES:-$HOME/.local/share/shirube}
PGPORT=${SHIRUBE_DB_PORT:-5444}
GSPORT=${SHIRUBE_GEOSERVER_PORT:-8094}
export SHIRUBE_PORT=${SHIRUBE_PORT:-8024}
export SHIRUBE_DB=${SHIRUBE_DB:-shirube}
export SHIRUBE_DATABASE=${SHIRUBE_DATABASE:-jdbc:postgresql://127.0.0.1:$PGPORT/$SHIRUBE_DB?user=shirube}
export SHIRUBE_GEOSERVER=${SHIRUBE_GEOSERVER:-http://127.0.0.1:$GSPORT/geoserver}
# The scripts use the name and the programs the address: both must mean the same database.
case "$SHIRUBE_DATABASE" in *"/$SHIRUBE_DB?"*) ;; *) echo "SHIRUBE_DATABASE と SHIRUBE_DB が別のデータベースを指しています" >&2; exit 1 ;; esac

PG=$(dirname "${PG_CTL:-/}")
GDAL=$(dirname "${GDALINFO:-/}")
psql_() { with_libs "$PG/psql" -h 127.0.0.1 -p "$PGPORT" -U shirube -v ON_ERROR_STOP=1 "$@"; }
alive() { [ -f "$1" ] && kill -0 "$(cat "$1")" 2>/dev/null; }
stop_pid() { # file name
  if alive "$1"; then kill "$(cat "$1")"; for _ in $(seq 1 80); do alive "$1" || break; sleep 0.25; done; echo "$2 を停止しました"; fi
  rm -f "$1"
}
wait_for() { # url seconds
  for _ in $(seq 1 $(($2 * 5))); do curl -sf -o /dev/null "$1" && return 0; sleep 0.2; done; return 1
}
