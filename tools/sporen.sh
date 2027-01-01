#!/usr/bin/env bash
# Haalt sporen, perrons, stations en lage-emissiezones uit de OSM-uittreksels van Geofabrik, naar de map sporen/.
# Apart van uitstap.sh: dit duurt lang, en zo blijft het resultaat een maand bruikbaar.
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
mkdir -p "$work/sporen"
for land in belgium netherlands luxembourg germany france switzerland austria czech-republic italy; do
    echo "== $land $(date +%H:%M)"
    haal "$land" "$work/land.pbf"
    osmium tags-filter --no-progress -O -o "$work/sporen/$land.pbf" "$work/land.pbf" w/railway=rail,light_rail,narrow_gauge nwr/railway=platform,platform_edge,station,halt nwr/public_transport=platform n/public_transport=stop_position n/railway=stop
    osmium tags-filter --no-progress -O -o "$work/sporen/lez-$land.pbf" "$work/land.pbf" wr/boundary=low_emission_zone
    rm "$work/land.pbf"
done
rm -rf sporen; mv "$work/sporen" sporen
ls -l sporen
