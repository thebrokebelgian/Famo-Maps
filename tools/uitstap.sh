#!/usr/bin/env bash
# Bouwt uitstap.json (kant van het perron per spoor) en lez.json (lage-emissiezones) in app/src/main/assets uit de OSM-uittreksels van Geofabrik.
# Nodig: osmium-tool en python3 met het pakket osmium.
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
    osmium tags-filter --no-progress -O -o "$work/$land.pbf" "$work/land.pbf" w/railway=rail nwr/railway=platform,platform_edge nwr/public_transport=platform n/public_transport=stop_position n/railway=station,halt,stop
    osmium tags-filter --no-progress -O -o "$work/lez-$land.pbf" "$work/land.pbf" wr/boundary=low_emission_zone
    rm "$work/land.pbf"
done
mkdir -p app/src/main/assets
python3 tools/uitstap.py "$work/uitstap.json" "$work"/{belgium,netherlands,luxembourg,germany,france}.pbf
python3 tools/lez.py "$work/lez.json" "$work"/lez-*.pbf
mv "$work/uitstap.json" "$work/lez.json" app/src/main/assets/
ls -l app/src/main/assets/{uitstap,lez}.json
