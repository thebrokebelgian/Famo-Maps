#!/usr/bin/env python3
"""Haalt de lijnen en haltes van trein, tram en bus uit een OSM-uittreksel, voor de OV-laag.

Gebruik: ov.py ov.pbf > ov.geojsonl   (daarna tippecanoe, zie ov.sh)
Lagen: lijn (soort en nummers per stuk weg) en halte (één punt per halte, met de lijnen die er stoppen).
"""
import json
import math
import re
import sys
from collections import defaultdict

MODES = {"train": "TRAIN", "tram": "TRAM", "subway": "TRAM", "light_rail": "TRAM", "bus": "BUS", "trolleybus": "BUS"}
STOPS = {"TRAM": "tram_stop", "BUS": "bus_stop"}
PLATFORM = re.compile(r"\s*[,(]?\s*\b(perron|halte|quai|platform)\s+\w{1,3}\)?$", re.I)
S_BAHN = re.compile(r"S\s?\d")
APART = {"TRAIN": 600, "TRAM": 200, "BUS": 200}  # meter: dezelfde naam binnen deze afstand is één halte
# Vanaf welke zoom iets in het bestand zit. Bussen pas dichtbij: anders is heel Vlaanderen één vlek.
LINE_ZOOM = {"TRAIN": 6, "TRAM": 10, "BUS": 11}
STOP_ZOOM = {"station": 8, "halt": 9, "tram_stop": 12, "bus_stop": 13}


def metres(a, b):
    k = math.cos(math.radians((a[0] + b[0]) / 2))
    return 111_195 * math.hypot(a[0] - b[0], (a[1] - b[1]) * k)


def natural(ref):
    """5 voor 10, en T1 na de gewone nummers."""
    return [(0, int(p), "") if p.isdigit() else (1, 0, p) for p in re.findall(r"\d+|\D+", ref)]


def numbers(refs, most):
    """Leesbare lijst van lijnnummers, ingekort als het er te veel zijn."""
    ordered = sorted(refs, key=natural)
    rest = len(ordered) - most
    return ordered if rest <= 0 else ordered[:most] + [f"+{rest}"]


def mode_of(tags):
    """De soort van een route-relatie, of None als ze niet (meer) rijdt."""
    if tags.get("type") != "route" or tags.get("state") == "proposed" or tags.get("disused") == "yes" or tags.get("abandoned") == "yes":
        return None
    # De S-Bahn van Berlijn en Hamburg staat als light_rail, maar is voor een reiziger een trein.
    if tags.get("route") == "light_rail" and S_BAHN.match(tags.get("ref", "")):
        return "S_BAHN"
    return MODES.get(tags.get("route"))


def is_track(role, tags):
    """Perrons en haltes staan ook als weg in een route, maar horen niet bij de lijn."""
    return not role.startswith(("platform", "stop")) and tags.get("public_transport") != "platform" and "platform" not in (tags.get("highway"), tags.get("railway"))


def chains(ways):
    """Plakt wegen met een gemeenschappelijk eindpunt aaneen: veel minder en langere lijnen."""
    ends = defaultdict(set)
    for i, w in enumerate(ways):
        ends[w[0]].add(i)
        ends[w[-1]].add(i)
    left = set(range(len(ways)))

    def grow(line):
        while True:
            # Alleen doorgaan waar precies één stuk aansluit; op een splitsing stopt de lijn.
            here = [i for i in ends[line[-1]] if i in left]
            if len(here) != 1 or len(ends[line[-1]]) > 2:
                return line
            left.discard(here[0])
            w = ways[here[0]]
            line = line + (w[1:] if w[0] == line[-1] else w[-2::-1])

    out = []
    for i in range(len(ways)):
        if i in left:
            left.discard(i)
            out.append(grow(grow(list(ways[i]))[::-1]))
    return out


def lines(served, ways):
    """served: (soort, weg) -> lijnnummers; ways: weg -> plaatsen."""
    groups = defaultdict(list)
    for (mode, way), refs in served.items():
        if len(ways.get(way, ())) >= 2:
            groups[(mode, frozenset(refs))].append(ways[way])
    for (mode, refs), group in sorted(groups.items(), key=lambda g: (g[0][0], sorted(g[0][1]))):
        props = {"soort": mode, "z": LINE_ZOOM[mode]}
        if refs:
            props["nr"] = "  ".join(numbers(refs, 4))
        for line in chains(group):
            yield {"type": "Feature", "tippecanoe": {"layer": "lijn"}, "properties": props,
                   "geometry": {"type": "LineString", "coordinates": [[round(lon, 6), round(lat, 6)] for lat, lon in line]}}


def merge(points):
    """points: [(soort, naam, nl, plaats, lijnen)]. Beide kanten van de straat en alle perrons worden één halte."""
    groups = defaultdict(list)
    # Per vak van 0,02 graden: "Mairie" en "Kirche" bestaan duizenden keren, die niet allemaal met elkaar vergelijken.
    cells = defaultdict(list)
    for kind, name, dutch, at, refs in points:
        reach = APART[{"tram_stop": "TRAM", "bus_stop": "BUS"}.get(kind, "TRAIN")]
        y, x = math.floor(at[0] * 50), math.floor(at[1] * 50)
        for g in [g for dy in (0, -1, 1) for dx in (0, -1, 1) for g in cells.get((kind, name, y + dy, x + dx), ())]:
            if metres(g["at"], at) <= reach:
                n = g["n"]
                g["at"] = ((g["at"][0] * n + at[0]) / (n + 1), (g["at"][1] * n + at[1]) / (n + 1))
                g["n"] = n + 1
                g["refs"] |= refs
                g["nl"] = g["nl"] or dutch
                break
        else:
            fresh = {"at": at, "n": 1, "refs": set(refs), "nl": dutch}
            groups[(kind, name)].append(fresh)
            cells[(kind, name, y, x)].append(fresh)
    for (kind, name), group in sorted(groups.items()):
        for g in group:
            props = {"naam": name, "soort": kind, "z": STOP_ZOOM[kind], "druk": len(g["refs"])}
            if g["nl"]:
                props["nl"] = g["nl"]
            if g["refs"]:
                props["lijnen"] = ", ".join(numbers(g["refs"], 12))
            yield {"type": "Feature", "tippecanoe": {"layer": "halte"}, "properties": props,
                   "geometry": {"type": "Point", "coordinates": [round(g["at"][1], 6), round(g["at"][0], 6)]}}


def stop_kinds(tags, modes):
    """Wat voor halte een punt is: volgens de lijnen die er stoppen, en anders volgens zijn eigen kenmerken."""
    railway = tags.get("railway")
    if railway in ("station", "halt") and tags.get("station") not in ("subway", "light_rail", "tram", "miniature", "funicular", "monorail") and tags.get("train") != "no":
        return {railway}
    kinds = {STOPS[m] for m in modes if m in STOPS}
    if "S_BAHN" in modes:
        kinds.add("station")
    if tags.get("highway") == "bus_stop":
        kinds.add("bus_stop")
    if railway == "tram_stop":
        kinds.add("tram_stop")
    return kinds


def build(relations, ways, way_tags, nodes):
    """relations: [(kenmerken, [(type, id, rol)])]; ways: id -> plaatsen; nodes: id -> (plaats, kenmerken)."""
    served = defaultdict(set)
    calls = defaultdict(lambda: defaultdict(set))
    for tags, members in relations:
        mode = mode_of(tags)
        if not mode:
            continue
        ref = re.sub(r"\s+", " ", tags.get("ref", "")).strip()
        refs = {ref} if 0 < len(ref) <= 8 else set()
        for kind, number, role in members:
            if kind == "w" and is_track(role, way_tags.get(number, {})):
                served[("TRAIN" if mode == "S_BAHN" else mode, number)] |= refs
            elif kind == "n":
                calls[number][mode] |= refs
    points = []
    for number, (at, tags) in sorted(nodes.items()):
        name = PLATFORM.sub("", tags.get("name", "")).strip()
        if not name:
            continue
        for kind in sorted(stop_kinds(tags, calls.get(number, {}))):
            mode = {"tram_stop": "TRAM", "bus_stop": "BUS"}.get(kind, "S_BAHN")
            refs = calls[number][mode] if number in calls else set()
            dutch = PLATFORM.sub("", tags.get("name:nl", "")).strip()
            points.append((kind, name, dutch if dutch != name else "", at, refs))
    yield from lines(served, ways)
    yield from merge(points)


def read(path):
    import osmium

    relations, ways, way_tags, nodes = [], {}, {}, {}

    class Handler(osmium.SimpleHandler):
        def node(self, n):
            if n.tags:
                nodes[n.id] = ((n.location.lat, n.location.lon), {k: n.tags[k] for k in ("name", "name:nl", "railway", "highway", "station", "train") if k in n.tags})

        def way(self, w):
            ways[w.id] = [(n.lat, n.lon) for n in w.nodes if n.location.valid()]
            way_tags[w.id] = {k: w.tags[k] for k in ("public_transport", "highway", "railway") if k in w.tags}

        def relation(self, r):
            relations.append((dict(r.tags), [(m.type, m.ref, m.role) for m in r.members]))

    Handler().apply_file(path, locations=True)
    return relations, ways, way_tags, nodes


def check(rows):
    """Een geslaagde bouw zegt niets over de inhoud: in deze steden moeten er echt haltes en lijnen zijn."""
    count = defaultdict(int)
    near = defaultdict(set)
    places = {"Gent": (51.054, 3.722), "Brussel": (50.847, 4.353), "Antwerpen": (51.218, 4.409), "Utrecht": (52.090, 5.115), "Luxemburg": (49.606, 6.130),
              "Parijs": (48.853, 2.349), "Lyon": (45.760, 4.850), "Straatsburg": (48.580, 7.750), "Rijsel": (50.637, 3.063), "Keulen": (50.938, 6.957), "Berlijn": (52.520, 13.405), "München": (48.137, 11.575)}
    for row in rows:
        soort = row["properties"]["soort"]
        count[soort] += 1
        if row["geometry"]["type"] == "Point":
            lon, lat = row["geometry"]["coordinates"]
            for name, at in places.items():
                if metres((lat, lon), at) < 2500:
                    near[name].add(soort)
        yield row
    print(dict(count), {k: sorted(v) for k, v in near.items()}, file=sys.stderr)
    for soort, least in {"TRAIN": 3000, "TRAM": 2000, "BUS": 200_000, "station": 5000, "tram_stop": 4000, "bus_stop": 200_000}.items():
        assert count[soort] >= least, f"te weinig van {soort}: {count[soort]}"
    for name in places:
        assert {"tram_stop", "bus_stop"} <= near[name], f"geen tram of bus in {name}"


def zoom_filter():
    """Toont elk object pas vanaf zijn eigen zoom `z`, zoals bij de spoorkaart."""
    return json.dumps({"*": ["any"] + [["all", ["==", "z", z], [">=", "$zoom", z]] for z in range(6, 14)]})


def test():
    assert mode_of({"type": "route", "route": "subway"}) == "TRAM" and mode_of({"type": "route", "route": "bicycle"}) is None
    assert mode_of({"type": "route", "route": "bus", "state": "proposed"}) is None
    assert numbers({"10", "5", "T2", "12a", "12b"}, 9) == ["5", "10", "12a", "12b", "T2"] and numbers({"1", "2", "3"}, 2) == ["1", "2", "+1"]
    assert mode_of({"type": "route", "route": "light_rail", "ref": "S7"}) == "S_BAHN" and mode_of({"type": "route", "route": "light_rail", "ref": "U6"}) == "TRAM"
    berlin = list(build([({"type": "route", "route": "light_rail", "ref": "S7"}, [("w", 1, ""), ("n", 1, "stop")])], {1: [(52.5, 13.4), (52.5, 13.5)]}, {}, {1: ((52.5, 13.4), {"name": "Westkreuz", "railway": "stop"})}))
    assert [r["properties"]["soort"] for r in berlin] == ["TRAIN", "station"] and berlin[1]["properties"]["lijnen"] == "S7", berlin
    far = [("bus_stop", "Mairie", "", (48.0 + i / 50 + 0.0199 * (i % 2), 2.0), {"1"}) for i in range(4)]
    assert len(list(merge(far))) == 3, "ook over de rand van een vak samen"
    a, b, c, d = (51.0, 3.0), (51.0, 3.01), (51.0, 3.02), (51.01, 3.01)
    assert chains([[a, b], [c, b]]) in ([[a, b, c]], [[c, b, a]]), "stukken in tegengestelde richting"
    assert len(chains([[a, b], [b, c], [b, d]])) == 3, "een splitsing wordt niet overbrugd"
    assert len(chains([[a, b, c, a]])) == 1, "een lus"
    bus = ({"type": "route", "route": "bus", "ref": "10"}, [("w", 1, ""), ("w", 2, "forward"), ("w", 9, "platform"), ("n", 1, "platform"), ("n", 2, "platform_exit_only")])
    five = ({"type": "route", "route": "bus", "ref": "5"}, [("w", 1, ""), ("n", 1, "platform")])
    tram = ({"type": "route", "route": "tram", "ref": "T2"}, [("w", 1, ""), ("n", 3, "stop")])
    gone = ({"type": "route", "route": "bus", "ref": "99", "disused": "yes"}, [("w", 2, "")])
    nodes = {1: (a, {"name": "Korenmarkt perron 3", "highway": "bus_stop"}), 2: ((51.0005, 3.0), {"name": "Korenmarkt"}), 3: (a, {"name": "Korenmarkt", "railway": "tram_stop"}),
             4: (c, {"name": "Gare du Nord", "name:nl": "Noordstation", "railway": "station"}), 5: (c, {"name": "Rogier", "railway": "station", "station": "subway"}), 6: (c, {"highway": "bus_stop"})}
    rows = list(build([bus, five, tram, gone], {1: [a, b], 2: [b, c], 9: [a, d]}, {9: {"public_transport": "platform"}}, nodes))
    track = {(r["properties"]["soort"], r["properties"].get("nr")) for r in rows if r["geometry"]["type"] == "LineString"}
    assert track == {("BUS", "5  10"), ("BUS", "10"), ("TRAM", "T2")}, track
    halts = [r["properties"] for r in rows if r["geometry"]["type"] == "Point"]
    assert [(h["naam"], h["soort"], h.get("lijnen"), h.get("nl")) for h in halts] == \
        [("Korenmarkt", "bus_stop", "5, 10", None), ("Gare du Nord", "station", None, "Noordstation"), ("Korenmarkt", "tram_stop", "T2", None)], halts
    print("ov.py: in orde", file=sys.stderr)


if __name__ == "__main__":
    if sys.argv[1:] == ["--test"]:
        test()
    elif sys.argv[1:] == ["--filter"]:
        print(zoom_filter())
    else:
        found = build(*read(sys.argv[1]))
        # --vrij slaat de controle op aantallen over, voor een klein proefgebied.
        for row in found if "--vrij" in sys.argv else check(found):
            print(json.dumps(row, ensure_ascii=False, separators=(",", ":")))
