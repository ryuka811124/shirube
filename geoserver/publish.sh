#!/usr/bin/env bash
# Sets up GeoServer through its REST interface: one workspace, the PostGIS views as vector tiles,
# the relief as a raster layer, and styles for partners who use WMS (for example in QGIS). Safe to repeat.
set -euo pipefail
cd "$(dirname "$0")/.."
. scripts/env.sh
R="http://127.0.0.1:$GSPORT/geoserver/rest"
PASS=$(cat "$DATA_DIR/geoserver-password")
TMP=$(mktemp -d); AUTH="$TMP/auth"; ANSWER="$TMP/answer"; trap 'rm -rf "$TMP"' EXIT
curl_() { curl -sS --config "$AUTH" -o "$ANSWER" -w '%{http_code}' "$@"; }
ok() { # expected-codes, then curl arguments
  local want=$1 code; shift
  code=$(curl_ "$@")
  [[ " $want " == *" $code "* ]] || { echo "GeoServer: $code"; head -c 600 "$ANSWER"; echo; exit 1; } >&2
}

# The first start has a known password: replace it at once. The new one is valid after a moment; the old one
# stays valid until the configuration is read again, so that is asked for and checked.
login() { echo "user = \"admin:$1\"" >"$AUTH"; }
login geoserver
if [ "$(curl_ "$R/about/version.json")" = 200 ]; then
  ok 200 -X PUT -H 'Content-Type: application/json' "$R/security/self/password" -d "{\"newPassword\":\"$PASS\"}"
  login "$PASS"
  for _ in $(seq 40); do [ "$(curl_ "$R/about/version.json")" = 200 ] && break; sleep 0.5; done
  ok 200 -X POST "$R/reload"
  login geoserver
  ok 401 "$R/about/version.json"
fi
login "$PASS"

J='Content-Type: application/json'
if [ "$(curl_ "$R/workspaces/shirube.json")" = 200 ]; then ok 200 -X DELETE "$R/workspaces/shirube?recurse=true"; fi
ok 201 -H "$J" "$R/workspaces" -d '{"workspace":{"name":"shirube"}}'
ok 201 -H "$J" "$R/workspaces/shirube/datastores" -d "{\"dataStore\":{\"name\":\"postgis\",\"connectionParameters\":{\"entry\":[
  {\"@key\":\"dbtype\",\"\$\":\"postgis\"},{\"@key\":\"host\",\"\$\":\"127.0.0.1\"},{\"@key\":\"port\",\"\$\":\"$PGPORT\"},{\"@key\":\"database\",\"\$\":\"$SHIRUBE_DB\"},
  {\"@key\":\"schema\",\"\$\":\"pub\"},{\"@key\":\"user\",\"\$\":\"shirube_map\"},{\"@key\":\"max connections\",\"\$\":\"4\"},{\"@key\":\"min connections\",\"\$\":\"0\"}]}}}"
ok 201 -X POST -H "$J" "$R/workspaces/shirube/coveragestores" -d "{\"coverageStore\":{\"name\":\"hillshade\",\"type\":\"GeoTIFF\",\"enabled\":true,\"workspace\":{\"name\":\"shirube\"},\"url\":\"file://$PWD/gis/out/hillshade.tif\"}}"
ok 201 -H "$J" "$R/workspaces/shirube/coveragestores/hillshade/coverages" -d '{"coverage":{"name":"hillshade","nativeName":"hillshade","nativeCoverageName":"hillshade","title":"陰影起伏"}}'

for s in flood quake; do
  ok 201 -H "$J" "$R/workspaces/shirube/styles" -d "{\"style\":{\"name\":\"$s\",\"filename\":\"$s.sld\"}}"
  ok 200 -X PUT -H 'Content-Type: application/vnd.ogc.sld+xml' "$R/workspaces/shirube/styles/$s" --data-binary "@geoserver/$s.sld"
done

cache() { # layer, tile format
  ok "200 201" -X PUT -H 'Content-Type: text/xml' "http://127.0.0.1:$GSPORT/geoserver/gwc/rest/layers/shirube:$1.xml" -d "<GeoServerLayer><enabled>true</enabled><name>shirube:$1</name>
    <mimeFormats><string>$2</string></mimeFormats><gridSubsets><gridSubset><gridSetName>EPSG:900913</gridSetName></gridSubset></gridSubsets>
    <metaWidthHeight><int>1</int><int>1</int></metaWidthHeight><gutter>0</gutter></GeoServerLayer>"
}
while IFS='|' read -r name title style; do
  ok 201 -H "$J" "$R/workspaces/shirube/datastores/postgis/featuretypes" -d "{\"featureType\":{\"name\":\"$name\",\"title\":\"$title\",\"srs\":\"EPSG:32654\"}}"
  [ -z "$style" ] || ok 200 -X PUT -H "$J" "$R/layers/shirube:$name" -d "{\"layer\":{\"defaultStyle\":{\"name\":\"shirube:$style\"}}}"
  cache "$name" application/vnd.mapbox-vector-tile
done <<'L'
ground|地形|
contour|等高線|
road|道路|
rail|鉄道|
building|建物|
district|町|
flood_l1|洪水浸水想定（計画規模）|flood
flood_l2|洪水浸水想定（想定最大規模）|flood
quake|想定震度|quake
L
cache hillshade image/png

# Fill the tile cache, so that the first look at the map is as fast as the later ones.
for layer in ground contour road rail building district flood_l1 flood_l2 quake hillshade; do
  format=application/vnd.mapbox-vector-tile; [ $layer = hillshade ] && format=image/png
  ok 200 -H "$J" "http://127.0.0.1:$GSPORT/geoserver/gwc/rest/seed/shirube:$layer.json" -d "{\"seedRequest\":{\"name\":\"shirube:$layer\",\"gridSetId\":\"EPSG:900913\",\"zoomStart\":10,\"zoomStop\":15,\"format\":\"$format\",\"type\":\"reseed\",\"threadCount\":1}}"
done
touch "$DATA_DIR/geoserver/published"
echo "GeoServer: 10 レイヤーを公開しました"
