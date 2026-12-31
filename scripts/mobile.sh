#!/usr/bin/env bash
# The Android app: scripts/mobile.sh test | apk
set -euo pipefail
cd "$(dirname "$0")/.."
unset SHIRUBE_DATABASE
export SHIRUBE_PORT=8026 SHIRUBE_DB=shirube_mobile
. scripts/env.sh
[ -d "${ANDROID_HOME:-/nowhere}/platforms" ] || { echo "Android SDK が見つかりません（ANDROID_HOME で場所を指定してください）" >&2; exit 1; }
case "${1:-test}" in
  test)
    scripts/services.sh start db >/dev/null
    psql_ -d postgres -q -c "DROP DATABASE IF EXISTS shirube_mobile WITH (FORCE)" -c "CREATE DATABASE shirube_mobile TEMPLATE shirube_test" 2>&1 | grep -v 'does not exist' || true
    scripts/app.sh seed >/dev/null; trap 'scripts/app.sh stop >/dev/null' EXIT; scripts/app.sh start >/dev/null
    export SHIRUBE_URL="http://127.0.0.1:$SHIRUBE_PORT"
    # Compiling and testing each get a process of their own: together they need more than 2 GB of memory.
    (cd mobile && ./gradlew --no-daemon compileDebugUnitTestSources --console=plain -q && ./gradlew --no-daemon testDebugUnitTest --console=plain -q)
    python3 - <<'P'
import glob, xml.etree.ElementTree as E
t = [E.parse(f).getroot() for f in glob.glob("mobile/app/build/test-results/testDebugUnitTest/*.xml")]
n = lambda k: sum(int(x.get(k)) for x in t)
print("mobile:", n("tests"), "tests,", n("failures") + n("errors"), "failed,", n("skipped"), "skipped")
P
    ;;
  apk) (cd mobile && ./gradlew --no-daemon assembleDebug lintDebug --console=plain -q) && ls -la mobile/app/build/outputs/apk/debug/*.apk ;;
  *) echo "使い方: $0 test | apk" >&2; exit 1 ;;
esac
