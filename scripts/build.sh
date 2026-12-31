#!/usr/bin/env bash
# Builds the web app and the server.
set -euo pipefail
cd "$(dirname "$0")/.."
. scripts/env.sh
(cd web && { [ -d node_modules ] || npm ci; } && npm run -s build)
(cd server && ./gradlew installDist --console=plain -q)
