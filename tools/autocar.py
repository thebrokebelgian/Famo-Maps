#!/usr/bin/env python3
"""Maakt app/src/main/assets/autocar.json: de dienstregeling van Flibco en de Airport Express (De Decker-Van Riet), die de reisplanner niet kent.

Bronnen: Flibco, open gegevens "FLIBCO CRL AIRPORT GTFS" op data.gouv.fr (Licence Ouverte 2.0). Flibco geeft enkel Brussel-Zuid - Charleroi vrij.
Airport Express: de uren op airportexpress.be, overgenomen op 2 januari 2027. Wijzigen ze, pas TABEL aan. De weg op de kaart komt van Valhalla bij FOSSGIS.
"""
import csv, io, json, os, urllib.request, zipfile

AGENT = {"User-Agent": "FamoMaps (Android; open source)"}
DATASET = "https://www.data.gouv.fr/api/1/datasets/flibco-crl-airport-gtfs/"
ROOSEVELT = ["Antwerpen Rooseveltplaats, perron B5", 51.21929, 4.41697]
CROWNE = ["Antwerpen-Zuid, Crowne Plaza", 51.19020, 4.40460]
ZAVENTEM = ["Brussels Airport, intercitybussen", 50.89934, 4.48002]
# Vertrek aan de eerste halte; de minuten erna zijn overal dezelfde.
TABEL = {"heen": ([0, 10, 45], [f"{u:02d}:00" for u in range(3, 24, 2)]), "terug": ([0, 35, 45], [f"{u:02d}:00" for u in range(0, 23, 2) if u != 2])}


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


def flibco():
    url = next(r["url"] for r in json.loads(get(DATASET))["resources"] if r["format"] == "zip")
    z = zipfile.ZipFile(io.BytesIO(get(url)))
    rows = lambda n: [{k.strip(): (v or "").strip() for k, v in r.items()} for r in csv.DictReader(io.TextIOWrapper(z.open(n), "utf-8-sig"))]
    at = {s["stop_id"]: s for s in rows("stops.txt")}; trips = {t["trip_id"]: t for t in rows("trips.txt")}; cal = rows("calendar.txt"); calls = {}
    for c in rows("stop_times.txt"): calls.setdefault(c["trip_id"], []).append(c)
    city = next(s for s in at.values() if "Midi" in s["stop_name"]); port = next(s for s in at.values() if "Charleroi" in s["stop_name"])
    assert len(at) == 2, "Flibco heeft er haltes bij: kijk het script na"
    stops = [["Brussel-Zuid, Flibco", float(city["stop_lat"]), float(city["stop_lon"])], ["Charleroi Airport, Flibco", float(port["stop_lat"]), float(port["stop_lon"])]]
    table = {}
    for c in cal:
        for d, name in enumerate(("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"), 1):
            if c[name] != "1": continue
            for i, t in trips.items():
                if t["service_id"] != c["service_id"]: continue
                s = sorted(calls[i], key=lambda x: int(x["stop_sequence"])); table.setdefault((d, s[0]["stop_id"] == port["stop_id"]), set()).add((minutes(s[0]["departure_time"]), minutes(s[-1]["arrival_time"])))
    runs = []
    for back in (False, True):
        days = {}
        for d in range(1, 8): days.setdefault(tuple(sorted(table.get((d, back), ()))), []).append(d)
        runs += [{"dagen": d, "terug": back, "ritten": [list(r) for r in t]} for t, d in days.items() if t]
    day = lambda v: f"{v[:4]}-{v[4:6]}-{v[6:]}"
    return {"naam": "Flibco", "haltes": stops, "luchthaven": 1, "van": day(min(c["start_date"] for c in cal)), "tot": day(max(c["end_date"] for c in cal)), "tijden": runs,
            "nota": "Uren zoals Flibco ze zelf vrijgeeft. Je hebt een ticket nodig."}


def express():
    runs = [{"dagen": list(range(1, 8)), "terug": w == "terug", "ritten": [[minutes(u) + o for o in off] for u in uren]} for w, (off, uren) in TABEL.items()]
    return {"naam": "Airport Express", "haltes": [ROOSEVELT, CROWNE, ZAVENTEM], "luchthaven": 2, "van": "2027-01-01", "tot": None, "tijden": runs,
            "nota": "Uren van De Decker-Van Riet, van januari 2027 en volgens hen bij benadering. Enkel voor luchtreizigers, wie hen brengt of haalt, en personeel van de luchthaven."}


if __name__ == "__main__":
    lines = [flibco(), express()]
    for l in lines: l["weg"] = [road(l["haltes"]), road(l["haltes"][::-1])]
    path = os.path.join(os.path.dirname(__file__), "../app/src/main/assets/autocar.json")
    json.dump({"lijnen": lines}, open(path, "w"), ensure_ascii=False, separators=(",", ":"))
    for l in lines: print(l["naam"], [(r["terug"], r["dagen"], len(r["ritten"]), r["ritten"][0], r["ritten"][-1]) for r in l["tijden"]], l["van"], l["tot"], [[len(x) for x in w] for w in l["weg"]])
    print(os.path.getsize(path) // 1024, "kB")
