#!/usr/bin/env bash
# Bouwt uitstap.json (kant van het perron per spoor), lez.json (lage-emissiezones) en rails.bin (het spoornet) in app/src/main/assets uit wat sporen.sh ophaalde.
# Nodig: osmium-tool en python3 met het pakket osmium.
set -euo pipefail
cd "$(dirname "$0")/.."
[ -d sporen ] || tools/sporen.sh
mkdir -p app/src/main/assets
python3 tools/uitstap.py sporen/uitstap.json $(ls sporen/*.pbf | grep -v /lez-)
python3 tools/lez.py sporen/lez.json sporen/lez-*.pbf
python3 tools/rails.py sporen/rails.bin $(ls sporen/*.pbf | grep -v /lez-)
mv sporen/uitstap.json sporen/lez.json sporen/rails.bin app/src/main/assets/
ls -l app/src/main/assets/{uitstap.json,lez.json,rails.bin}
