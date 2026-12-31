#!/usr/bin/env python3
"""Haalt het fietsknooppuntennetwerk uit OSM-uittreksels.

Gebruik: knopen.py netwerk.pbf knopen.bin knopen.geojsonl
  knopen.bin      graaf voor de routeplanner in de app: knopen met nummer en plaats, en de trajecten ertussen met hun lengte
  knopen.geojsonl kaartlaag voor tippecanoe: lijnen `traject` en punten `knoop`
"""
import heapq
import json
import math
import re
import struct
import sys
from collections import defaultdict

MAGIC = b"KNP1"
PAIR = re.compile(r"^\s*[A-Za-z]?\d{1,3}[A-Za-z]?\s*[-–/]\s*[A-Za-z]?\d{1,3}[A-Za-z]?\s*$")
NUMBER = re.compile(r"^[A-Za-z]?\d{1,3}[A-Za-z]?$")
SAME = 200  # meter: een kruispunt met hetzelfde nummer op meerdere punten is één knooppunt


def metres(a, b):
    k = math.cos(math.radians((a[0] + b[0]) / 2))
    return 111_195 * math.hypot(a[0] - b[0], (a[1] - b[1]) * k)


def in_network(tags):
    """Alleen trajecten tussen twee knopen, geen gewone bewegwijzerde regionale routes."""
    if tags.get("type") != "route" or tags.get("route") != "bicycle" or tags.get("network") != "rcn" or tags.get("state") == "proposed":
        return False
    return tags.get("network:type") == "node_network" or bool(PAIR.match(tags.get("ref", "")))


def legs(ways, places, numbered):
    """Kortste weg tussen elk paar opeenvolgende knopen binnen één traject."""
    near = defaultdict(list)
    for way in ways:
        for a, b in zip(way, way[1:]):
            if a in places and b in places:
                d = metres(places[a], places[b])
                near[a].append((b, d))
                near[b].append((a, d))
    out = {}
    for start in [n for n in near if n in numbered]:
        best = {start: 0.0}
        queue = [(0.0, start)]
        while queue:
            d, n = heapq.heappop(queue)
            if d > best[n]:
                continue
            if n != start and n in numbered:
                out[(min(start, n), max(start, n))] = d
                continue  # niet voorbij het volgende knooppunt
            for m, step in near[n]:
                if d + step < best.get(m, math.inf):
                    best[m] = d + step
                    heapq.heappush(queue, (d + step, m))
    return out


def twins(numbered, places):
    """Verbindt punten van hetzelfde kruispunt die elk hetzelfde nummer dragen."""
    cells = defaultdict(list)
    for n in numbered:
        lat, lon = places[n]
        cells[(numbered[n], int(lat / .003), int(lon / .005))].append(n)
    out = {}
    for (ref, y, x), group in cells.items():
        around = [m for dy in (-1, 0, 1) for dx in (-1, 0, 1) for m in cells.get((ref, y + dy, x + dx), ())]
        for a in group:
            for b in around:
                if a < b:
                    d = metres(places[a], places[b])
                    if d <= SAME:
                        out[(a, b)] = d
    return out


def pack(nodes, edges):
    """nodes: [(ref, lat, lon)], edges: [(i, j, meter)]. Alles big-endian, zoals DataInputStream het leest."""
    out = [MAGIC, struct.pack(">i", len(nodes))]
    for ref, lat, lon in nodes:
        text = ref.encode()
        out.append(struct.pack(">iiB", round(lat * 1e6), round(lon * 1e6), len(text)) + text)
    out.append(struct.pack(">i", len(edges)))
    out.extend(struct.pack(">iii", a, b, max(1, round(d))) for a, b, d in edges)
    return b"".join(out)


def build(relations, ways, places, refs):
    """relations: lijsten van weg-id's; ways: id -> knoop-id's; places: id -> (lat, lon); refs: id -> nummer."""
    edges = {}
    used = set()
    for members in relations:
        here = [ways[w] for w in members if w in ways]
        used.update(w for w in members if w in ways)
        for pair, d in legs(here, places, refs).items():
            edges[pair] = min(d, edges.get(pair, math.inf))
    on = {n for pair in edges for n in pair}
    numbered = {n: refs[n] for n in on}
    for pair, d in twins(numbered, places).items():
        edges.setdefault(pair, d)
    order = sorted(on)
    index = {n: i for i, n in enumerate(order)}
    nodes = [(refs[n], *places[n]) for n in order]
    return nodes, sorted((index[a], index[b], d) for (a, b), d in edges.items()), used


def rows(nodes, ways, used, places):
    seen = set()
    for ref, lat, lon in nodes:
        # Eén bolletje per kruispunt op de kaart.
        if any((ref, round(lat / .0015) + dy, round(lon / .0025) + dx) in seen for dy in (-1, 0, 1) for dx in (-1, 0, 1)):
            continue
        seen.add((ref, round(lat / .0015), round(lon / .0025)))
        yield {"type": "Feature", "tippecanoe": {"layer": "knoop"}, "properties": {"nr": ref}, "geometry": {"type": "Point", "coordinates": [round(lon, 6), round(lat, 6)]}}
    for w in sorted(used):
        line = [[round(places[n][1], 6), round(places[n][0], 6)] for n in ways[w] if n in places]
        if len(line) >= 2:
            yield {"type": "Feature", "tippecanoe": {"layer": "traject"}, "properties": {}, "geometry": {"type": "LineString", "coordinates": line}}


def read(path):
    import osmium

    relations, ways, places, refs = [], {}, {}, {}

    class Handler(osmium.SimpleHandler):
        def node(self, n):
            places[n.id] = (n.location.lat, n.location.lon)
            ref = (n.tags.get("rcn_ref") or "").strip()
            if NUMBER.match(ref):
                refs[n.id] = ref

        def way(self, w):
            ways[w.id] = [n.ref for n in w.nodes]

        def relation(self, r):
            if in_network(dict(r.tags)):
                relations.append([m.ref for m in r.members if m.type == "w"])

    Handler().apply_file(path)
    return relations, ways, places, refs


def reach(nodes, edges, start, end):
    """Lengte van de kortste keten tussen de knopen het dichtst bij twee plaatsen, of None."""
    near = defaultdict(list)
    for a, b, d in edges:
        near[a].append((b, d))
        near[b].append((a, d))
    first, last = (min(range(len(nodes)), key=lambda i: metres(nodes[i][1:], p)) for p in (start, end))
    best = {first: 0.0}
    queue = [(0.0, first)]
    while queue:
        d, n = heapq.heappop(queue)
        if n == last:
            return d
        if d > best[n]:
            continue
        for m, step in near[n]:
            if d + step < best.get(m, math.inf):
                best[m] = d + step
                heapq.heappush(queue, (d + step, m))
    return None


def check(nodes, edges):
    """Een geslaagde bouw zegt niets over de inhoud: tussen deze steden moet er echt een keten van knopen liggen."""
    print(f"{len(nodes)} knopen, {len(edges)} trajecten", file=sys.stderr)
    assert len(nodes) > 12_000 and len(edges) > 15_000, "te weinig knooppunten"
    for name, a, b, low, high in (
        ("Gent-Brugge", (51.05, 3.72), (51.21, 3.22), 40, 80),
        ("Antwerpen-Leuven", (51.22, 4.40), (50.88, 4.70), 45, 95),
        ("Hasselt-Maastricht", (50.93, 5.34), (50.85, 5.69), 25, 60),
        ("Utrecht-Arnhem", (52.09, 5.12), (51.98, 5.90), 55, 110),
    ):
        d = reach(nodes, edges, a, b)
        print(f"{name}: {d / 1000:.0f} km" if d else f"{name}: geen verbinding", file=sys.stderr)
        assert d and low * 1000 <= d <= high * 1000, f"onverwachte afstand voor {name}"


def test():
    assert in_network({"type": "route", "route": "bicycle", "network": "rcn", "network:type": "node_network"})
    assert in_network({"type": "route", "route": "bicycle", "network": "rcn", "ref": "12-34"})
    assert not in_network({"type": "route", "route": "bicycle", "network": "rcn", "ref": "Vlaanderen Fietsroute"})
    assert not in_network({"type": "route", "route": "hiking", "network": "rcn", "ref": "12-34"})
    # 1 --- 2 --- 3 op een rij, met een omweg tussen 1 en 2; 2 staat er twee keer (20 en 21), 60 m uit elkaar.
    places = {10: (51.0, 3.0), 11: (51.0, 3.005), 12: (51.004, 3.005), 20: (51.0, 3.01), 21: (51.0, 3.0109), 30: (51.0, 3.02)}
    refs = {10: "1", 20: "2", 21: "2", 30: "3"}
    ways = {1: [10, 11, 20], 2: [11, 12, 20], 3: [21, 30], 4: [99, 98]}
    nodes, edges, used = build([[1, 2, 77], [3, 4]], ways, places, refs)
    assert [n[0] for n in nodes] == ["1", "2", "2", "3"] and [(a, b) for a, b, _ in edges] == [(0, 1), (1, 2), (2, 3)]
    assert 690 < edges[0][2] < 710 and 55 < edges[1][2] < 70
    assert 1390 < reach(nodes, edges, (51.0, 2.99), (51.0, 3.03)) < 1410
    made = list(rows(nodes, ways, used, places))
    assert [f["properties"]["nr"] for f in made if f["geometry"]["type"] == "Point"] == ["1", "2", "3"], "één bolletje per kruispunt"
    assert sum(f["geometry"]["type"] == "LineString" for f in made) == 3
    data = pack(nodes, edges)
    assert data[:4] == MAGIC and struct.unpack(">i", data[4:8])[0] == 4 and struct.unpack(">iiB", data[8:17]) == (51_000_000, 3_000_000, 1)
    print("knopen.py: in orde", file=sys.stderr)


if __name__ == "__main__":
    if sys.argv[1:] == ["--test"]:
        test()
    else:
        relations, ways, places, refs = read(sys.argv[1])
        nodes, edges, used = build(relations, ways, places, refs)
        check(nodes, edges)
        with open(sys.argv[2], "wb") as f:
            f.write(pack(nodes, edges))
        with open(sys.argv[3], "w") as f:
            for row in rows(nodes, ways, used, places):
                f.write(json.dumps(row, separators=(",", ":")) + "\n")
