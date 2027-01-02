#!/usr/bin/env bash
# Haalt sporen, perrons, stations en lage-emissiezones uit de OSM-uittreksels van Geofabrik, naar de map sporen/.
# Apart van uitstap.sh: dit duurt lang, en zo blijft het resultaat een maand bruikbaar.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
. tools/haal.sh
# Elk land dat klaar is, blijft staan: loopt het halverwege mis, dan gaat de volgende poging daar verder.
deel=sporen-deel
mkdir -p "$deel"
find "$deel" -name '*.pbf' -mtime +2 -delete
for land in belgium netherlands luxembourg germany france switzerland austria czech-republic italy; do
    if [ -s "$deel/$land.pbf" ]; then echo "== $land is er al"; continue; fi
    echo "== $land $(date +%H:%M)"
    haal "$land" "$work/land.pbf"
    osmium tags-filter --no-progress -O -o "$work/$land.pbf" "$work/land.pbf" w/railway=rail,light_rail,narrow_gauge nwr/railway=platform,platform_edge,station,halt nwr/public_transport=platform n/public_transport=stop_position n/railway=stop
    osmium tags-filter --no-progress -O -o "$work/lez-$land.pbf" "$work/land.pbf" wr/boundary=low_emission_zone
    rm "$work/land.pbf"
    mv "$work/lez-$land.pbf" "$deel/"; mv "$work/$land.pbf" "$deel/"
done
rm -rf sporen; mv "$deel" sporen
ls -l sporen
