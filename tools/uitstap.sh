#!/usr/bin/env bash
# Bouwt uitstap.json (kant van het perron per spoor) in app/src/main/assets uit het OSM-uittreksel van België van Geofabrik.
# Nodig: osmium-tool en python3 met het pakket osmium.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
curl -fsSL --retry 3 -o "$work/land.pbf" https://download.geofabrik.de/europe/belgium-latest.osm.pbf
osmium tags-filter --no-progress -O -o "$work/spoor.pbf" "$work/land.pbf" w/railway=rail nwr/railway=platform,platform_edge nwr/public_transport=platform n/public_transport=stop_position n/railway=station,halt,stop
mkdir -p app/src/main/assets
python3 tools/uitstap.py "$work/spoor.pbf" "$work/uitstap.json"
mv "$work/uitstap.json" app/src/main/assets/
ls -l app/src/main/assets/uitstap.json
