#!/usr/bin/env bash
# Bouwt uitstap.json (kant van het perron per spoor) en lez.json (lage-emissiezones) in app/src/main/assets uit wat sporen.sh ophaalde.
# Nodig: osmium-tool en python3 met het pakket osmium.
set -euo pipefail
cd "$(dirname "$0")/.."
[ -d sporen ] || tools/sporen.sh
mkdir -p app/src/main/assets
python3 tools/uitstap.py sporen/uitstap.json $(ls sporen/*.pbf | grep -v /lez-)
python3 tools/lez.py sporen/lez.json sporen/lez-*.pbf
mv sporen/uitstap.json sporen/lez.json app/src/main/assets/
ls -l app/src/main/assets/{uitstap,lez}.json
