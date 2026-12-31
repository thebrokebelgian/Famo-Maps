#!/usr/bin/env bash
# Bouwt app/src/main/assets/spoor.pmtiles uit de OSM-uittreksels van Geofabrik. Nodig: osmium-tool, tippecanoe, python3.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
for land in belgium netherlands luxembourg germany france; do
    echo "== $land"
    curl -fsSL --retry 3 -o "$work/land.pbf" "https://download.geofabrik.de/europe/$land-latest.osm.pbf"
    osmium tags-filter --no-progress -O -o "$work/$land.pbf" "$work/land.pbf" \
        w/railway=rail,light_rail,subway,tram,narrow_gauge,monorail,funicular,preserved,disused,construction \
        n/railway=station,halt,yard,junction,tram_stop,signal
    rm "$work/land.pbf"
done
# Grensstukken staan in twee uittreksels; samenvoegen haalt de dubbels eruit.
osmium merge --no-progress -O -o "$work/alles.pbf" "$work"/{belgium,netherlands,luxembourg,germany,france}.pbf
osmium export --no-progress -f geojsonseq --geometry-types=point,linestring -o - "$work/alles.pbf" | python3 tools/spoor.py > "$work/spoor.geojsonl"
wc -l "$work/spoor.geojsonl"
mkdir -p app/src/main/assets
tippecanoe --quiet --force -o "$work/spoor.pmtiles" -P --minimum-zoom=5 --maximum-zoom=13 --simplification=4 --no-tiny-polygon-reduction \
    --drop-rate=1 --no-feature-limit --no-tile-size-limit --coalesce --reorder --attribution '© OpenStreetMap' "$work/spoor.geojsonl"
mv "$work/spoor.pmtiles" app/src/main/assets/spoor.pmtiles
ls -l app/src/main/assets/spoor.pmtiles
