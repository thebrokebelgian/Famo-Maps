#!/usr/bin/env python3
"""Maakt app/src/main/assets/autocar.json: de dienstregeling van Flibco en de Airport Express (De Decker-Van Riet), die de reisplanner niet kent.

  tools/autocar.py [bewaard.json]      met een bestand worden de antwoorden van Flibco bewaard en hergebruikt

Flibco: de openbare urentabel achter https://www.flibco.com/nl/timetable, die het op transportdata.be als open gegevens aanmeldt
("Planning Travel - Flibco Time Table & Bus Stops location"). Het geeft de uren per dag, tot het einde van het seizoen. Eén vraag tegelijk, met pauzes.
Airport Express: de uren op airportexpress.be, overgenomen op 2 januari 2027. Wijzigen ze, pas TABEL aan. De weg op de kaart komt van Valhalla bij FOSSGIS.
"""
import datetime, json, os, sys, time, urllib.request

AGENT = {"User-Agent": "FamoMaps (Android; open source)"}
API = "https://api.flibco.com/s2s-booking/public/v1/bus-lines"
DAYS = int(os.environ.get("DAGEN", 95))
# Lijnen in en rond België, met de namen zoals ze in de app komen.
LINES = ("S2S_003", "S2S_004", "S2S_006", "CRL - BRU - CRL", "S2S_002", "S2S_005", "S2S_111", "S2S_112", "S2S_107", "S2S_200")
NAMES = {"15": "Charleroi Airport", "63": "Brussel-Zuid", "80": "Bergen", "54": "Rijsel Europe", "52": "Aarlen", "12": "Luxemburg, P+R Bouillon", "1012": "Brussels Airport, busstation",
         "1028": "Antwerpen Rooseveltplaats, perron B5", "1029": "Breda", "72": "Gent-Sint-Pieters", "73": "Brugge", "1071": "Liège Airport", "319": "Luik-Guillemins", "320": "Maastricht",
         "211": "Weeze Airport", "1086": "Düsseldorf", "1090": "Eindhoven", "1089": "Eindhoven Airport", "1091": "Tilburg", "56": "Frankfurt", "55": "Frankfurt Airport", "57": "Mainz",
         "243": "Simmern", "53": "Frankfurt-Hahn Airport", "1018": "Lille Airport", "1019": "Rijsel Flandres"}
ROOSEVELT = [NAMES["1028"], 51.21930, 4.41698]
CROWNE = ["Antwerpen-Zuid, Crowne Plaza", 51.19020, 4.40460]
ZAVENTEM = [NAMES["1012"], 50.89868, 4.47992]
# Vertrek aan de eerste halte; de minuten erna zijn overal dezelfde.
TABEL = {"heen": ([0, 10, 45], [f"{u:02d}:00" for u in range(3, 24, 2)]), "terug": ([0, 35, 45], [f"{u:02d}:00" for u in range(0, 23, 2) if u != 2])}
MONTHS = "januari februari maart april mei juni juli augustus september oktober november december".split()


def get(url, data=None): return urllib.request.urlopen(urllib.request.Request(url, data=data, headers=AGENT), timeout=60).read()
def minutes(t): u, m = t.strip().split(":")[:2]; return int(u) * 60 + int(m)


def decode(s):
    out, i, la, lo = [], 0, 0, 0
    def step():
        nonlocal i
        r = sh = 0
        while True:
            b = ord(s[i]) - 63; i += 1; r |= (b & 31) << sh; sh += 5
            if b < 32: return ~(r >> 1) if r & 1 else r >> 1
    while i < len(s): la += step(); lo += step(); out.append((la / 1e6, lo / 1e6))
    return out


def road(stops):
    """Per stuk tussen twee haltes de weg, vereenvoudigd tot op een vijftiental meter."""
    from wegen import simplify
    q = {"locations": [{"lat": s[1], "lon": s[2]} for s in stops], "costing": "bus", "directions_type": "none"}
    legs = json.loads(get("https://valhalla1.openstreetmap.de/route?json=" + urllib.request.quote(json.dumps(q))))["trip"]["legs"]
    return [[[round(a, 5), round(b, 5)] for a, b in simplify(decode(l["shape"]), 15)] for l in legs]


def flibco(path):
    kept = json.load(open(path)) if path and os.path.exists(path) else {}
    def ask(key, url):
        if key not in kept or "fout" in kept[key]:
            kept[key] = json.loads(get(url)); time.sleep(.2)
        return kept[key]
    today = datetime.date.today(); dates = [today + datetime.timedelta(d) for d in range(DAYS)]; out = []
    for l in ask("lijnen", API + "?showBusLinesWithoutStops=false&locale=en")["busLines"]:
        if not l["busLineName"].startswith(LINES) or l["hideFromTimetable"] or l["disabled"]: continue
        stops = {s["busStopId"]: s for s in l["busStops"]}; runs = {}
        for n, d in enumerate(dates):
            for tours in (ask(f"{l['busLineId']} {d}", f"{API}/{l['busLineId']}/timetable/{d}").get("timeTableTours") or {}).values():
                for t in tours:
                    # De datum ontbreekt op veel dagen. Wordt het uur kleiner dan aan de vorige halte, dan is het na middernacht.
                    times = [minutes(t["stops"][0]["departureTime"])] * 2
                    for c in t["stops"][1:]:
                        for v in (minutes(c["arrivalTime"]), minutes(c["departureTime"])): times.append(v + (times[-1] // 1440 + (v < times[-1] % 1440)) * 1440)
                    runs.setdefault((tuple(c["stopId"] for c in t["stops"]), tuple(times)), set()).add(n)
        if not runs: print("Geen uren voor", l["busLineName"]); continue
        # Op sommige dagen stopt een lijn ook ergens anders. Elke volgorde van haltes wordt een eigen lijn, met heen en terug samen.
        while runs:
            order = list(max((k[0] for k in runs), key=lambda o: sum(len(v) for k, v in runs.items() if k[0] == o)))
            mine = {k: v for k, v in runs.items() if k[0] in (tuple(order), tuple(reversed(order)))}; runs = {k: v for k, v in runs.items() if k not in mine}
            last = max(max(v) for v in mine.values()); patterns = []; rows = []
            for (ids, times), on in sorted(mine.items(), key=lambda r: (r[0][0] != tuple(order), r[0][1])):
                p = "".join("1" if n in on else "0" for n in range(last + 1))
                if p not in patterns: patterns.append(p)
                rows.append([patterns.index(p), int(ids != tuple(order)), *times])
            end = dates[last]
            out.append({"naam": "Flibco", "haltes": [[NAMES[i], round(stops[i]["latitude"], 5), round(stops[i]["longitude"], 5)] for i in order], "luchthavens": [n for n, i in enumerate(order) if stops[i]["airport"]],
                        "van": str(today), "patronen": patterns, "ritten": rows, "nota": f"Uren van Flibco, opgehaald op {today.day} {MONTHS[today.month - 1]} {today.year} en gekend tot {end.day} {MONTHS[end.month - 1]}. Je hebt een ticket nodig."})
    if path: json.dump(kept, open(path, "w"))
    return out


def express():
    rows = []
    for w, (off, uren) in TABEL.items():
        for u in uren: rows.append([0, int(w == "terug")] + [minutes(u) + o for o in off for _ in (0, 1)])
    return {"naam": "Airport Express", "haltes": [ROOSEVELT, CROWNE, ZAVENTEM], "luchthavens": [2], "van": "2027-01-01", "patronen": ["*"], "ritten": rows,
            "nota": "Uren van De Decker-Van Riet, van januari 2027 en volgens hen bij benadering. Enkel voor luchtreizigers, wie hen brengt of haalt, en personeel van de luchthaven."}


if __name__ == "__main__":
    lines = flibco(sys.argv[1] if len(sys.argv) > 1 else None) + [express()]
    if len(lines) < 8: sys.exit("Te weinig lijnen")
    for l in lines: l["weg"] = [road(l["haltes"]), road(l["haltes"][::-1])]; time.sleep(1)
    path = os.path.join(os.path.dirname(__file__), "../app/src/main/assets/autocar.json")
    json.dump({"lijnen": lines}, open(path, "w"), ensure_ascii=False, separators=(",", ":"))
    for l in lines: print(l["naam"], [h[0] for h in l["haltes"]], l["luchthavens"], len(l["patronen"]), "patronen", len(l["ritten"]), "ritten", len(l["patronen"][0]), "dagen", [[len(x) for x in w] for w in l["weg"]])
    print(os.path.getsize(path) // 1024, "kB")
