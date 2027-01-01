#!/usr/bin/env python3
"""Lage-emissiezones uit OSM, om er met de auto omheen te rijden.

Gebruik: lez.py lez.json zones.pbf...
Uitvoer: een rij per zone: [naam, [[breedte, lengte, breedte, lengte, ...], ...]]. Elke lijst is een rand; gaten tellen gewoon mee als rand.
"""
import json
import math
import sys


def thin(points, tolerance=12.0):
    """Douglas-Peucker in meter: minder punten, dezelfde vorm."""
    if len(points) < 3:
        return points
    k = math.cos(math.radians(points[0][0]))
    flat = [(lon * k * 111_195, lat * 111_195) for lat, lon in points]
    keep = {0, len(points) - 1}
    # Een gesloten rand heeft twee gelijke uiteinden: begin dan met het verste punt.
    far = max(range(len(points)), key=lambda i: math.dist(flat[0], flat[i]))
    keep.add(far)
    stack = [(0, far), (far, len(points) - 1)]
    while stack:
        a, b = stack.pop()
        best, where = 0.0, None
        (ax, ay), (bx, by) = flat[a], flat[b]
        size = math.hypot(bx - ax, by - ay) or 1.0
        for i in range(a + 1, b):
            x, y = flat[i]
            t = max(0.0, min(1.0, ((x - ax) * (bx - ax) + (y - ay) * (by - ay)) / (size * size)))
            d = math.hypot(x - ax - t * (bx - ax), y - ay - t * (by - ay))
            if d > best:
                best, where = d, i
        if best > tolerance:
            keep.add(where)
            stack += [(a, where), (where, b)]
    return [points[i] for i in sorted(keep)]


def test():
    ring = [(51.0, 4.0), (51.00001, 4.01), (51.0, 4.02), (51.01, 4.02), (51.01, 4.0), (51.0, 4.0)]
    assert thin(ring) == [ring[0], ring[2], ring[3], ring[4], ring[5]], thin(ring)
    print("lez: in orde")


def main(target, *sources):
    import osmium

    out = {}

    class Read(osmium.SimpleHandler):
        def area(self, a):
            t = a.tags
            if t.get("boundary") != "low_emission_zone" or any(k in t for k in ("disused", "proposed", "end_date")):
                return
            rings = []
            for o in a.outer_rings():
                rings.append([(n.lat, n.lon) for n in o])
                rings += [[(n.lat, n.lon) for n in i] for i in a.inner_rings(o)]
            name = t.get("name:nl") or t.get("name") or ""
            out[(a.from_way(), a.orig_id())] = [name, [[round(v, 5) for p in thin(r) for v in p] for r in rings]]

    for s in sources:
        before = len(out)
        Read().apply_file(s, locations=True)
        print(s.split("/")[-1], len(out) - before, "zones")
    for name, rings in sorted(out.values(), key=lambda z: z[0]):
        print(" ", name or "(zonder naam)", sum(len(r) // 2 for r in rings), "punten")
    if len(out) < 20:
        sys.exit("Te weinig zones gevonden")
    with open(target, "w") as f:
        json.dump(list(out.values()), f, separators=(",", ":"), ensure_ascii=False)


if __name__ == "__main__":
    test() if sys.argv[1:] == ["--test"] else main(*sys.argv[1:])
