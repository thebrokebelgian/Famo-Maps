#!/usr/bin/env bash
# Bouwt wegen.bin (het stuk weg bij elk meetpunt, voor de autolaag) in app/src/main/assets uit de OSM-uittreksels van België en Nederland.
# Nodig: osmium-tool en python3 met het pakket osmium.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
. tools/haal.sh
for land in belgium netherlands; do
    echo "== $land $(date +%H:%M)"
    haal "$land" "$work/land.pbf"
    osmium tags-filter --no-progress -O -o "$work/$land.pbf" "$work/land.pbf" w/highway=motorway,motorway_link,trunk,trunk_link,primary,secondary
    rm "$work/land.pbf"
done
mkdir -p app/src/main/assets
python3 tools/wegen.py "$work/wegen.bin" "$work"/belgium.pbf "$work"/netherlands.pbf
mv "$work/wegen.bin" app/src/main/assets/wegen.bin
ls -l app/src/main/assets/wegen.bin
