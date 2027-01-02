#!/usr/bin/env python3
"""Maakt app/src/main/assets/wegen.bin: bij elk meetpunt het stuk weg dat erbij hoort, om files op de kaart te kleuren.

  tools/wegen.py <uit.bin> <wegen.osm.pbf>...     de wegen komen uit OpenStreetMap, gefilterd met osmium (zie wegen.sh)
  tools/wegen.py --test

Meetpunten: Nederland uit meetnl.bin, Vlaanderen uit de open gegevens van het Agentschap Wegen en Verkeer. Vanaf elk meetpunt volgen we de weg
in beide richtingen tot halfweg het volgende meetpunt, zodat de stukken op elkaar aansluiten.
"""
import math, re, struct, sys, urllib.request
import xml.etree.ElementTree as ET
LOOPS = "http://miv.opendata.belfla.be/miv/configuratie/xml"
RANK = {"motorway": 0, "trunk": 1, "primary": 2, "secondary": 3, "motorway_link": 4, "trunk_link": 5}
REACH = {0: 1500, 1: 1000, 2: 400, 3: 300, 4: 300, 5: 300}
CELL = 0.004

def metres(a, b):
    return math.hypot((b[0] - a[0]) * 111195, (b[1] - a[1]) * 111195 * math.cos(math.radians((a[0] + b[0]) / 2)))
def bearing(a, b):
    return math.degrees(math.atan2((b[1] - a[1]) * math.cos(math.radians((a[0] + b[0]) / 2)), b[0] - a[0])) % 360
def turn(a, b): return abs((a - b + 540) % 360 - 180)

def dutch(path):
    d = open(path, "rb").read(); n = struct.unpack(">I", d[4:8])[0]
    return [([i], (lat / 1e5, lon / 1e5), float(c)) for i, lat, lon, c in struct.iter_unpack(">IiiH", d[8:8 + 14 * n])]

def flemish(xml):
    """Zelfde regels als Traffic.sites in de app: lussen per plaats samen, rijrichting uit de buren."""
    loops = []
    for m in ET.fromstring(xml).iter("meetpunt"):
        v = {c.tag.lower(): (c.text or "").strip() for c in m}
        try: lon, lat, km = (float(v[k].replace(",", ".")) for k in ("lengtegraad_epsg_4326", "breedtegraad_epsg_4326", "kmp_rsys"))
        except (KeyError, ValueError): continue
        road, lane = v.get("ident_8", ""), v.get("rijstrook", "")
        if lat > 49 and len(road) == 8 and road[-1] in "12" and (not lane or lane.startswith("R")): loops.append((road, km, (lat, lon), int(m.get("unieke_id") or v["unieke_id"])))
    roads, out = {}, []
    for l in loops: roads.setdefault(l[0][:-1], []).append(l)
    for road in roads.values():
        road.sort(key=lambda l: l[1]); places = {}
        for l in road: places.setdefault((l[0], round(l[1] * 20)), []).append(l)
        for g in places.values():
            f = g[0]; i = road.index(f)
            def near(items): return next((o for o in items if 150 <= abs(o[1] - f[1]) * 1000 <= 6000 and abs(o[1] - f[1]) * 500 < metres(o[2], f[2]) < abs(o[1] - f[1]) * 1200 + 60), None)
            before, after = near(reversed(road[:i])), near(road[i:])
            if not before and not after: continue
            up = bearing((before or f)[2], (after or f)[2])
            out.append(([l[3] for l in g], f[2], up if f[0][-1] == "1" else (up + 180) % 360))
    return out

class Roads:
    def __init__(self): self.at, self.out, self.back, self.cells, self.seg = {}, {}, {}, {}, []
    def add(self, nodes, rank, speed, one):
        """[nodes]: (nummer, (breedte, lengte)). Elke richting waarin je mag rijden, wordt een eigen stuk."""
        for (a, pa), (b, pb) in zip(nodes, nodes[1:]):
            if a == b or pa == pb: continue
            self.at[a], self.at[b] = pa, pb
            for x, y in ((a, b),) if one else ((a, b), (b, a)):
                i = len(self.seg); self.seg.append((x, y, rank, speed, one)); self.out.setdefault(x, []).append(i); self.back.setdefault(y, []).append(i)
                steps = int(metres(pa, pb) / 200) + 1
                for c in {(int((pa[0] + (pb[0] - pa[0]) * k / steps) / CELL), int((pa[1] + (pb[1] - pa[1]) * k / steps) / CELL)) for k in range(steps + 1)}: self.cells.setdefault(c, []).append(i)
    def course(self, i): s = self.seg[i]; return bearing(self.at[s[0]], self.at[s[1]])
    def snap(self, p, course):
        best = None; c = (int(p[0] / CELL), int(p[1] / CELL))
        for i in {i for x in (-1, 0, 1) for y in (-1, 0, 1) for i in self.cells.get((c[0] + x, c[1] + y), ())}:
            a, b = self.at[self.seg[i][0]], self.at[self.seg[i][1]]; k = 111195 * math.cos(math.radians(p[0]))
            ax, ay, dx, dy = (a[1] - p[1]) * k, (a[0] - p[0]) * 111195, (b[1] - a[1]) * k, (b[0] - a[0]) * 111195
            f = max(0.0, min(1.0, -(ax * dx + ay * dy) / (dx * dx + dy * dy))); d = math.hypot(ax + f * dx, ay + f * dy); t = turn(self.course(i), course)
            if d <= 35 and t <= 45:
                # Naast een snelweg ligt vaak een oprit: bij twijfel de grote weg.
                cost = d + t * .2 + (6 if self.seg[i][2] >= 4 else 0)
                if best is None or cost < best[0]: best = (cost, i, f)
        return best and best[1:]
    def step(self, i, ahead):
        """Het volgende stuk van dezelfde weg: zo recht mogelijk door, liefst dezelfde soort weg."""
        s = self.seg[i]; here = self.course(i); best = None
        for j in (self.out.get(s[1], ()) if ahead else self.back.get(s[0], ())):
            o = self.seg[j]
            if (o[1] == s[0]) if ahead else (o[0] == s[1]): continue
            t = turn(self.course(j), here)
            if t > 60 or (o[2] >= 4) != (s[2] >= 4): continue
            cost = t + 15 * abs(o[2] - s[2])
            if best is None or cost < best[0]: best = (cost, j)
        return best and best[1]
    def trace(self, i, f, others, ahead):
        """Punten vanaf het meetpunt, tot halfweg het volgende of tot het bereik op is."""
        reach = REACH[self.seg[i][2]]; done = 0.0; pts = []; seen = {i}; first = True
        while True:
            a, b = self.at[self.seg[i][0]], self.at[self.seg[i][1]]; size = metres(a, b); start = f if first else (0.0 if ahead else 1.0)
            # Enkel op het eerste stuk ligt het meetpunt zelf; op de volgende telt ook wie precies op de rand ligt.
            hits = [g for g in others.get(i, ()) if not first or (g > start + 1e-9 if ahead else g < start - 1e-9)]
            if hits:
                stop = done + abs((min(hits) if ahead else max(hits)) - start) * size
                return pts, min(stop / 2, reach)
            done += ((1 - start) if ahead else start) * size; pts.append((done, b if ahead else a)); first = False
            if done >= reach: return pts, reach
            j = self.step(i, ahead)
            if j is None or j in seen: return pts, done
            seen.add(j); i = j
    def cut(self, p, pts, size):
        out = [p]; last = (0.0, p)
        for d, q in pts:
            if d >= size:
                if d > last[0]: k = (size - last[0]) / (d - last[0]); out.append((last[1][0] + (q[0] - last[1][0]) * k, last[1][1] + (q[1] - last[1][1]) * k))
                return out
            out.append(q); last = (d, q)
        return out

def simplify(p, eps=4.0):
    if len(p) < 3: return p
    a, b = p[0], p[-1]; k = 111195 * math.cos(math.radians(a[0])); dx, dy = (b[1] - a[1]) * k, (b[0] - a[0]) * 111195; n = math.hypot(dx, dy)
    def off(q): x, y = (q[1] - a[1]) * k, (q[0] - a[0]) * 111195; return abs(x * dy - y * dx) / n if n > 0 else math.hypot(x, y)
    i = max(range(1, len(p) - 1), key=lambda i: off(p[i]))
    return simplify(p[:i + 1], eps)[:-1] + simplify(p[i:], eps) if off(p[i]) > eps else [a, b]

def pieces(roads, sites):
    spots = [(s, roads.snap(s[1], s[2])) for s in sites]; others = {}
    for _, x in spots:
        if x: others.setdefault(x[0], []).append(x[1])
    for (ids, _, _), x in spots:
        if not x: continue
        i, f = x; a, b = roads.at[roads.seg[i][0]], roads.at[roads.seg[i][1]]; p = (a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f)
        line = list(reversed(roads.cut(p, *roads.trace(i, f, others, False))))[:-1] + roads.cut(p, *roads.trace(i, f, others, True))
        line = simplify([q for k, q in enumerate(line) if k == 0 or q != line[k - 1]])
        if len(line) >= 2 and len(line) < 250: yield ids, roads.seg[i][2], roads.seg[i][3], line

def speed(tags, rank, netherlands):
    m = re.match(r"^(\d+)$", tags.get("maxspeed", "")); v = int(m[1]) if m else {0: 120, 1: 100, 2: 70, 3: 50, 4: 70, 5: 60}[rank]
    # Overdag mag het op de Nederlandse snelweg nergens harder dan 100.
    return min(v, 100) if netherlands and rank == 0 else min(v, 120)

def write(path, all_):
    with open(path, "wb") as f:
        f.write(b"WEG1" + struct.pack(">I", len(all_)))
        for ids, rank, v, line in all_:
            f.write(struct.pack(">BBBB", len(ids), rank, v, len(line)) + b"".join(struct.pack(">I", i & 0xffffffff) for i in ids))
            q = [(round(a * 1e5), round(b * 1e5)) for a, b in line]; f.write(struct.pack(">ii", *q[0]))
            for a, b in zip(q, q[1:]): f.write(struct.pack(">hh", max(-32768, min(32767, b[0] - a[0])), max(-32768, min(32767, b[1] - a[1]))))

def test():
    k = 1 / 111195; r = Roads()
    main = [(i, (51 + i * 100 * k, 4.0)) for i in range(41)]; r.add(main, 0, 120, True)
    r.add([(100 + i, (51 + (40 - i) * 100 * k, 4.0003)) for i in range(41)], 0, 120, True)
    r.add([(20, main[20][1]), (200, (51 + 2050 * k, 4.0006)), (201, (51 + 2100 * k, 4.003))], 4, 70, True)
    got = list(pieces(r, [([1], (51 + 1000 * k, 4.0), 0.0), ([2], (51 + 2000 * k, 4.00002), 5.0), ([3], (51 + 2000 * k, 4.0003), 180.0), ([9], (51.5, 4.0), 0.0)]))
    assert [g[0] for g in got] == [[1], [2], [3]]
    size = lambda l: sum(metres(a, b) for a, b in zip(l, l[1:]))
    assert abs(size(got[0][3]) - 1500) < 20, size(got[0][3]); assert abs(size(got[1][3]) - 2000) < 20, size(got[1][3]); assert abs(size(got[2][3]) - 3000) < 20
    assert metres(got[0][3][-1], got[1][3][0]) < 2, "stukken sluiten aan"; assert got[2][3][0][0] > got[2][3][-1][0], "rijrichting"; assert len(got[1][3]) == 2, "recht blijft recht"
    xml = "<r>" + "".join(f'<meetpunt unieke_id="{n}"><Ident_8>{road}</Ident_8><Kmp_Rsys>{km}</Kmp_Rsys><Rijstrook>R10</Rijstrook><lengtegraad_EPSG_4326>4,0</lengtegraad_EPSG_4326><breedtegraad_EPSG_4326>{str(51 + float(km.replace(",", ".")) * 1000 * k).replace(".", ",")}</breedtegraad_EPSG_4326></meetpunt>' for n, road, km in ((1, "A0010001", "1,0"), (2, "A0010001", "1,0"), (3, "A0010001", "2,0"), (4, "A0010002", "2,0"))) + "</r>"
    s = flemish(xml); assert sorted(x[0] for x in s) == [[1, 2], [3], [4]], s; assert all(turn(c, 180 if i == [4] else 0) < 1 for i, _, c in s), s
    print("in orde")

def main():
    import os, osmium
    sites = dutch(os.path.join(os.path.dirname(__file__), "../app/src/main/assets/meetnl.bin")); north = len(sites)
    try: sites += flemish(urllib.request.urlopen(urllib.request.Request(LOOPS, headers={"User-Agent": "FamoMaps (Android; open source)"}), timeout=60).read())
    except OSError as e:
        if "--zonder-vlaanderen" not in sys.argv: raise
        print("Zonder Vlaanderen:", e)
    roads = Roads()
    for path in [a for a in sys.argv[2:] if not a.startswith("--")]:
        nl = "netherlands" in path
        class Lines(osmium.SimpleHandler):
            def way(self, w):
                t = {x.k: x.v for x in w.tags}; rank = RANK.get(t.get("highway"))
                if rank is None or t.get("junction") in ("roundabout", "circular"): return
                n = [(x.ref, (x.lat, x.lon)) for x in w.nodes if x.location.valid()]; one = t.get("oneway") in ("yes", "1", "true") or rank in (0, 4) and t.get("oneway") != "no"
                if t.get("oneway") == "-1": n.reverse(); one = True
                roads.add(n, rank, speed(t, rank, nl), one)
        Lines().apply_file(path, locations=True)
    all_ = list(pieces(roads, sites)); fl = sum(1 for p in all_ if max(p[0]) < 100000)
    print(f"{len(sites)} meetpunten ({len(sites) - north} in Vlaanderen), {len(all_)} op een weg gelegd, waarvan {fl} in Vlaanderen; {sum(len(p[3]) for p in all_)} punten")
    if len(all_) < 8000: sys.exit("Te weinig stukken weg")
    write(sys.argv[1], all_); print(os.path.getsize(sys.argv[1]) // 1024, "kB")

if __name__ == "__main__": test() if "--test" in sys.argv else main()
