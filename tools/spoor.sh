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
tippecanoe --quiet --force -o "$work/spoor.pmtiles" -P --minimum-zoom=5 --maximum-zoom=13 --simplification=4 \
    --drop-rate=1 --no-feature-limit --no-tile-size-limit -j "$(python3 tools/spoor.py --filter)" --attribution '© OpenStreetMap' "$work/spoor.geojsonl"
# Controle: een geslaagde bouw zegt niets over de inhoud. Rond deze stations moeten er echt sporen liggen.
while read -r plaats z x y minstens; do
    n=$(tippecanoe-decode "$work/spoor.pmtiles" "$z" "$x" "$y" | grep -c '"LineString"\|"MultiLineString"' || true)
    echo "$plaats: $n lijnen op zoom $z"
    if [ "$n" -lt "$minstens" ]; then echo "Te weinig sporen bij $plaats, verwacht minstens $minstens" >&2; exit 1; fi
done <<'LIJST'
Gent-Sint-Pieters 13 4180 2741 40
Brussel-Zuid 13 4194 2748 60
Utrecht 13 4212 2702 60
Koln 13 4254 2744 60
Paris-Nord 13 4149 2817 40
Belgie 7 65 42 40
LIJST
mv "$work/spoor.pmtiles" app/src/main/assets/spoor.pmtiles
ls -l app/src/main/assets/spoor.pmtiles
