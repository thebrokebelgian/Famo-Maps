# Haalt een OSM-uittreksel op: haal <land> <bestand>. Wordt ingelezen door ov.sh en sporen.sh.
# Geofabrik is soms heel traag, en Duitsland en Frankrijk zijn elk bijna 5 GB. Haalt hij geen 4 MB per seconde, dan proberen we de spiegel van OSM Frankrijk.
# Lukt ook dat niet, dan is traag nog altijd beter dan niets.
haal() {
    # De spiegel schrijft namen met een laag streepje: czech_republic.
    local geofabrik="https://download.geofabrik.de/europe/$1-latest.osm.pbf" spiegel="https://download.openstreetmap.fr/extracts/europe/${1//-/_}-latest.osm.pbf" datum
    curl -fsSL --retry 0 --speed-limit 4000000 --speed-time 60 -o "$2" "$geofabrik" && return
    echo "Geofabrik is traag of onbereikbaar, nu de spiegel"
    # Zonder "|| true" zou een fout van de spiegel het hele script stoppen (set -e).
    datum=$(curl -fsSIL --retry 2 --retry-all-errors --max-time 30 "$spiegel" | tr -d '\r' | sed -n 's/^last-modified: //Ip' | tail -1) || true
    if [ -n "$datum" ] && [ "$(date -d "$datum" +%s)" -gt "$(date -d '45 days ago' +%s)" ]; then
        curl -fsSL --retry 0 --speed-limit 1000000 --speed-time 120 -o "$2" "$spiegel" && return
    else echo "De spiegel is te oud of onbereikbaar: ${datum:-geen datum}"; fi
    echo "Dan toch Geofabrik, hoe traag ook"
    curl -fsSL --retry 3 --retry-all-errors --speed-limit 100000 --speed-time 120 -o "$2" "$geofabrik"
}
