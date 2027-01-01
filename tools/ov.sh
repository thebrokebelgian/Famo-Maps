#!/usr/bin/env bash
# Bouwt app/src/main/assets/ov.pmtiles (lijnen en haltes van trein, tram en bus) uit de OSM-uittreksels van Geofabrik.
# Nodig: osmium-tool, tippecanoe, python3 met het pakket osmium.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
# Geofabrik is soms heel traag, en Duitsland en Frankrijk zijn elk bijna 5 GB. Haalt hij geen 4 MB per seconde, dan proberen we de spiegel van OSM Frankrijk.
haal() {
    local geofabrik="https://download.geofabrik.de/europe/$1-latest.osm.pbf" spiegel="https://download.openstreetmap.fr/extracts/europe/$1-latest.osm.pbf"
    curl -fsSL --retry 0 --speed-limit 4000000 --speed-time 60 -o "$2" "$geofabrik" && return
    echo "Geofabrik is traag of onbereikbaar, nu de spiegel"
    local datum; datum=$(curl -fsSIL --retry 1 "$spiegel" | tr -d '\r' | sed -n 's/^last-modified: //Ip' | tail -1)
    if [ -n "$datum" ] && [ "$(date -d "$datum" +%s)" -gt "$(date -d '45 days ago' +%s)" ]; then
        curl -fsSL --retry 0 --speed-limit 1000000 --speed-time 120 -o "$2" "$spiegel" && return
    else echo "De spiegel is te oud of onbereikbaar: ${datum:-geen datum}"; fi
    curl -fsSL --retry 3 -o "$2" "$geofabrik"
}
for land in belgium netherlands luxembourg germany france; do
    echo "== $land $(date +%H:%M)"
    haal "$land" "$work/land.pbf"
    osmium tags-filter --no-progress -O -o "$work/$land.pbf" "$work/land.pbf" \
        r/route=train,tram,subway,light_rail,bus,trolleybus n/highway=bus_stop n/railway=station,halt,tram_stop
    rm "$work/land.pbf"
done
osmium merge --no-progress -O -o "$work/alles.pbf" "$work"/{belgium,netherlands,luxembourg,germany,france}.pbf
mkdir -p app/src/main/assets
python3 tools/ov.py "$work/alles.pbf" > "$work/ov.geojsonl"
wc -l "$work/ov.geojsonl"
tippecanoe --quiet --force -o "$work/ov.pmtiles" -P --minimum-zoom=6 --maximum-zoom=13 --simplification=4 \
    --drop-rate=1 --no-feature-limit --no-tile-size-limit -j "$(python3 tools/ov.py --filter)" --attribution '© OpenStreetMap' "$work/ov.geojsonl"
n=$(tippecanoe-decode "$work/ov.pmtiles" 13 4180 2740 | grep -c '"soort"' || true)
echo "Gent: $n lijnen en haltes op zoom 13"
[ "$n" -ge 10 ] || { echo "Geen openbaar vervoer bij Gent" >&2; exit 1; }
mv "$work/ov.pmtiles" app/src/main/assets/ov.pmtiles
ls -l app/src/main/assets/ov.pmtiles
