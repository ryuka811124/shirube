#!/usr/bin/env bash
# Browser tests on their own port and database; the map tiles come from the running GeoServer.
set -euo pipefail
cd "$(dirname "$0")/.."
unset SHIRUBE_DATABASE
export SHIRUBE_PORT=8025 SHIRUBE_DB=shirube_e2e
. scripts/env.sh
[ -d web/dist/assets ] || { echo "先に scripts/build.sh を実行してください" >&2; exit 1; }
scripts/services.sh start >/dev/null
# A copy of the prepared test city is much faster than loading it again.
psql_ -d postgres -q -c "DROP DATABASE IF EXISTS shirube_e2e WITH (FORCE)" -c "CREATE DATABASE shirube_e2e TEMPLATE shirube_test" 2>&1 | grep -v 'does not exist' || true
scripts/app.sh seed >/dev/null
trap 'scripts/app.sh stop' EXIT
scripts/app.sh start
(cd web && npx playwright test "$@")
