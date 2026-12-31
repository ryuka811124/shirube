#!/usr/bin/env bash
# All tests: scripts/check.sh [server|web|mobile|e2e]. The database tests use shirube_test, never the real one.
set -euo pipefail
cd "$(dirname "$0")/.."
PART=${1:-all}
part() { [ "$PART" = all ] || [ "$PART" = "$1" ]; }

if part web; then
  echo "== web"; (cd web && npx tsc --noEmit && npx vitest run)
fi
if part server; then
  echo "== server"
  (
    unset SHIRUBE_DATABASE; export SHIRUBE_DB=shirube_test
    . scripts/env.sh
    scripts/services.sh start db >/dev/null
    [ -f gis/out/city.gpkg ] || gis/build.sh make
    # Loading takes 15 seconds; it is repeated only when the schema or the city has changed.
    stamp=$(cat db/*.sql gis/*.py gis/build.sh | sha256sum | cut -d' ' -f1)
    if [ "$(psql_ -d shirube_test -tAc "SELECT obj_description('road_edge'::regclass)" 2>/dev/null || true)" != "$stamp" ]; then
      scripts/services.sh new-db; gis/build.sh load
      psql_ -d shirube_test -qc "COMMENT ON TABLE road_edge IS '$stamp'"
    fi
    cd server && ./gradlew test --console=plain -q
    python3 - <<'P'
import glob, xml.etree.ElementTree as E
t = [E.parse(f).getroot() for f in glob.glob("build/test-results/test/*.xml")]
print("server:", sum(int(x.get("tests")) for x in t), "tests,", sum(int(x.get("failures")) + int(x.get("errors")) for x in t), "failed")
P
  )
fi
if part mobile; then echo "== mobile"; scripts/mobile.sh test; fi
if part e2e; then echo "== browser"; scripts/e2e.sh; fi
echo "すべての確認が終わりました"
