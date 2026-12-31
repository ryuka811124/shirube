#!/usr/bin/env bash
# Terrain and hazards with GDAL: city -> hillshade, contours, depth and shaking polygons -> PostGIS.
#   gis/build.sh [make|load]     without an argument both
set -euo pipefail
cd "$(dirname "$0")/.."
. scripts/env.sh
need GDAL "$GDALINFO" GDAL_BIN
OUT=gis/out
g() { local p=$1; shift; with_libs "$GDAL/$p" "$@" >/dev/null; }
gpy() { local p=$1; shift; with_libs python3 "$GDAL/$p" "$@" >/dev/null; }

make_files() {
  mkdir -p "$OUT"
  with_libs python3 gis/make_city.py "$OUT" 2>&1 | grep -v 'swig/python detected'
  # GDAL would add to files left from an earlier run.
  rm -f gis/out/contour.gpkg gis/out/flood_l1.gpkg gis/out/flood_l2.gpkg gis/out/quake.gpkg gis/out/zone.gpkg gis/out/district.gpkg gis/out/hillshade.tif

  # Relief for the base map: in Web Mercator with overviews, as GeoServer serves it.
  g gdaldem hillshade -z 1.6 -multidirectional -compute_edges "$OUT/dem.tif" "$OUT/hillshade_utm.tif"
  g gdalwarp -t_srs EPSG:3857 -r cubic -dstalpha "$OUT/hillshade_utm.tif" "$OUT/hillshade_merc.tif"
  g gdal_translate -of COG -co COMPRESS=DEFLATE -co OVERVIEW_RESAMPLING=AVERAGE "$OUT/hillshade_merc.tif" "$OUT/hillshade.tif"
  rm -f gis/out/hillshade_utm.tif gis/out/hillshade_merc.tif
  g gdal_contour -a elev -i 10 "$OUT/dem.tif" "$OUT/contour.gpkg" -nln contour

  # Depth and shaking classes as smooth polygons.
  for s in flood_l1 flood_l2; do
    g gdal_translate -a_nodata none "$OUT/$s.tif" "$OUT/tmp.tif"
    g gdal_contour -p -amin dmin -amax dmax -fl 0.05 0.3 0.5 1 2 3 5 -f GPKG "$OUT/tmp.tif" "$OUT/$s.gpkg" -nln "$s"
  done
  g gdal_translate -a_nodata none "$OUT/quake.tif" "$OUT/tmp.tif"
  g gdal_contour -p -amin imin -amax imax -fl 4 4.5 5 5.5 6 6.5 -f GPKG "$OUT/tmp.tif" "$OUT/quake.gpkg" -nln quake
  rm -f gis/out/tmp.tif
  gpy gdal_polygonize.py -8 "$OUT/zone.tif" -f GPKG "$OUT/zone.gpkg" zone kind
  gpy gdal_polygonize.py "$OUT/district.tif" -f GPKG "$OUT/district.gpkg" district id
}

load_files() {
  need "PostgreSQL 16 と PostGIS" "$PG_CTL" PG_BIN
  local pg="PG:host=127.0.0.1 port=$PGPORT dbname=$SHIRUBE_DB user=shirube schemas=load active_schema=load"
  psql_ -d "$SHIRUBE_DB" -q -c "SET client_min_messages = warning; DROP SCHEMA IF EXISTS load CASCADE; CREATE SCHEMA load"
  local files=(city contour flood_l1 flood_l2 quake zone district)
  for f in "${files[@]}"; do
    PG_USE_COPY=YES g ogr2ogr -f PostgreSQL "$pg" "$OUT/$f.gpkg" -lco GEOMETRY_NAME=geom -lco FID=fid -lco SPATIAL_INDEX=NONE -nlt PROMOTE_TO_MULTI
  done
  psql_ -d "$SHIRUBE_DB" -q -f db/load.sql
  psql_ -d "$SHIRUBE_DB" -tAc "SELECT format('道路 %s 区間（%s km）、建物 %s 棟、町 %s、避難所 %s か所', (SELECT count(*) FROM road_edge), (SELECT round((sum(length_m)/1000)::numeric) FROM road_edge), (SELECT count(*) FROM building), (SELECT count(*) FROM district), (SELECT count(*) FROM shelter))"
}

case "${1:-all}" in
  make) make_files ;;
  load) load_files ;;
  all) make_files; load_files ;;
  *) echo "使い方: $0 [make|load]" >&2; exit 1 ;;
esac
