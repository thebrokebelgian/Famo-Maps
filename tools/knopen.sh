#!/usr/bin/env bash
# Bouwt knopen.bin en knopen.pmtiles (fietsknooppunten) in app/src/main/assets uit de OSM-uittreksels van Geofabrik.
# Nodig: osmium-tool, tippecanoe, python3 met het pakket osmium.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
for land in belgium netherlands luxembourg germany france; do
    echo "== $land"
    curl -fsSL --retry 3 -o "$work/land.pbf" "https://download.geofabrik.de/europe/$land-latest.osm.pbf"
    osmium tags-filter --no-progress -O -o "$work/$land.pbf" "$work/land.pbf" r/network=rcn n/rcn_ref
    rm "$work/land.pbf"
done
osmium merge --no-progress -O -o "$work/alles.pbf" "$work"/{belgium,netherlands,luxembourg,germany,france}.pbf
mkdir -p app/src/main/assets
python3 tools/knopen.py "$work/alles.pbf" "$work/knopen.bin" "$work/knopen.geojsonl"
tippecanoe --quiet --force -o "$work/knopen.pmtiles" -P --minimum-zoom=8 --maximum-zoom=13 --simplification=4 \
    --drop-rate=1 --no-feature-limit --no-tile-size-limit --attribution '© OpenStreetMap' "$work/knopen.geojsonl"
n=$(tippecanoe-decode "$work/knopen.pmtiles" 13 4180 2741 | grep -c '"nr"' || true)
echo "Gent: $n knooppunten op zoom 13"
[ "$n" -ge 1 ] || { echo "Geen knooppunten bij Gent" >&2; exit 1; }
mv "$work/knopen.bin" "$work/knopen.pmtiles" app/src/main/assets/
ls -l app/src/main/assets/knopen.*
