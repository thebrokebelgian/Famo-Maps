#!/usr/bin/env python3
"""Aan welke kant het perron ligt, per spoor in elk station, uit OSM.

Gebruik: uitstap.py uitstap.json land.pbf...
Uitvoer: een rij per station: [breedte, lengte, {spoor: [richting, kant]}]. De richting is in graden vanaf het noorden;
kant is L of R voor wie in die richting rijdt, en B als er aan beide kanten een perron ligt. Wat niet zeker is, staat er niet in.
"""
import json
import math
import multiprocessing
import re
import sys
from collections import defaultdict

REACH = 5.0  # meter van het midden van het spoor tot het perron; het perron achter het spoor ernaast ligt verder
CELL = 12.0
REF = re.compile(r"^(\d{1,3})[A-Za-z]?$|^([A-Z])$")


def refs(text):
    """"5;6", "5-6" en "5/6" zijn twee sporen."""
    out = []
    for part in re.split(r"[;,/+\-–]", text or ""):
        # 4a en 4b zijn twee helften van spoor 4. In Frankrijk heten sporen ook A of B.
        m = REF.match(part.strip())
        if m and (m[1] or m[2]) not in out:
            out.append(m[1] or m[2])
    return out


def cross(p, q, a, b):
    """Waar p-q het stuk a-b snijdt, als deel van p-q, of None."""
    rx, ry = q[0] - p[0], q[1] - p[1]
    sx, sy = b[0] - a[0], b[1] - a[1]
    d = rx * sy - ry * sx
    if abs(d) < 1e-9:
        return None
    t = ((a[0] - p[0]) * sy - (a[1] - p[1]) * sx) / d
    u = ((a[0] - p[0]) * ry - (a[1] - p[1]) * rx) / d
    return t if 0 <= t <= 1 and 0 <= u <= 1 else None


class Grid:
    def __init__(self):
        self.cells = defaultdict(list)

    def add(self, a, b, what):
        n = max(1, int(math.dist(a, b) / (CELL / 2)) + 1)
        seen = set()
        for i in range(n + 1):
            x, y = a[0] + (b[0] - a[0]) * i / n, a[1] + (b[1] - a[1]) * i / n
            k = (int(x // CELL), int(y // CELL))
            if k not in seen:
                seen.add(k)
                self.cells[k].append((a, b, what))

    def near(self, p):
        cx, cy = int(p[0] // CELL), int(p[1] // CELL)
        return [s for i in (-1, 0, 1) for j in (-1, 0, 1) for s in self.cells.get((cx + i, cy + j), ())]


def unit(a, b):
    d = math.dist(a, b) or 1.0
    return (b[0] - a[0]) / d, (b[1] - a[1]) / d


def bearing(d):
    return (math.degrees(math.atan2(d[0], d[1])) + 360) % 360


def build(at, rails, platforms, stops, stations):
    """at: knoop -> (x, y) in meter; rails: [(knopen, spoornummer, laag)]; platforms: [(lijnen van punten, nummers, laag)]; stops: [(knoop, nummer)]; stations: [(x, y)]."""
    track, edge, links = Grid(), Grid(), defaultdict(set)
    height = {}
    for nodes, _, layer in rails:
        for n in nodes:
            height.setdefault(n, layer)
        for a, b in zip(nodes, nodes[1:]):
            if a != b and a in at and b in at:
                track.add(at[a], at[b], None)
                links[a].add(b)
                links[b].add(a)
    for i, (lines, _, _) in enumerate(platforms):
        for line in lines:
            for a, b in zip(line, line[1:]):
                if a != b:
                    edge.add(a, b, i)

    def beside(p, d):
        """Perrons links en rechts van een punt op het spoor, zonder een ander spoor ertussen."""
        out = []
        close = edge.near(p)
        if not close:
            return set(), set()
        for side in (1, -1):
            q = (p[0] - d[1] * side * REACH, p[1] + d[0] * side * REACH)
            hits = [(t, w) for a, b, w in close if (t := cross(p, q, a, b)) is not None]
            rail = [t for a, b, _ in track.near(p) if hits and (t := cross(p, q, a, b)) is not None and t > .15]
            hits = [h for h in hits if not rail or h[0] < min(rail)]
            out.append({w for _, w in hits})
        return out

    def walk(p, d, a, b):
        """Punten om de tien meter, in beide richtingen tot 150 meter, rechtdoor bij een wissel. De richting blijft die van d."""
        out = [(p, d)]
        passed.add(frozenset((a, b)))
        for here, ahead, back, sign in ((p, b, a, 1), (p, a, b, -1)):
            left, rest = 150.0, 10.0
            while left > 0:
                end = at[ahead]
                u = unit(here, end)
                size = math.dist(here, end)
                while rest <= size and left > 0:
                    out.append(((here[0] + u[0] * rest, here[1] + u[1] * rest), (u[0] * sign, u[1] * sign)))
                    rest += 10
                    left -= 10
                rest -= size
                best = max(((unit(end, at[n])[0] * u[0] + unit(end, at[n])[1] * u[1], n) for n in links[ahead] if n != back), default=(0, None))
                if best[1] is None or best[0] < .9:
                    break
                here, back, ahead = end, ahead, best[1]
                passed.add(frozenset((back, ahead)))
        return out

    def judge(p, d, a, b, ref):
        left = right = 0
        which = [set(), set()]
        seen = [beside(q, e) for q, e in walk(p, d, a, b)]
        # Het perron met dit nummer gaat voor. Anders een perron op dezelfde verdieping: daaronder of erboven, zoals in Antwerpen-Centraal, hoort bij een ander spoor.
        near = {w for l, r in seen for w in l | r}
        named = {w for w in near if ref in platforms[w][1]}
        mine = named or {w for w in near if platforms[w][2] == height.get(a, 0)}
        for l, r in seen:
            l, r = l & mine, r & mine
            left += bool(l)
            right += bool(r)
            which[0] |= l
            which[1] |= r
        if min(left, right) >= 4 and min(left, right) * 3 >= max(left, right):
            return ("B" if named else None), which
        if max(left, right) < 2 or min(left, right) * 4 > max(left, right):
            return None, which
        return ("L" if left > right else "R"), which

    found = []  # (punt, nummer, richting, kant)
    taken = defaultdict(set)  # perron -> nummers waarvan het spoor gekend is
    passed = set()  # stukken spoor waar een wandeling over liep
    known = set()  # stukken spoor waarvan het nummer gekend is

    good = [0]

    def note(p, ref, a, b):
        d = unit(at[a], at[b])
        side, which = judge(p, d, a, b, ref)
        for w in which[0] | which[1]:
            taken[w].add(ref)
        if side:
            found.append((p, ref, bearing(d), side))
            good[0] += 1
        passed.clear()
        walk(p, d, a, b)
        known.update(passed)

    for node, ref in stops:
        if node in links and node in at:
            other = min(links[node], key=lambda n: -math.dist(at[node], at[n]))
            note(at[node], ref, node, other)
    for nodes, ref, _ in rails:
        if ref:
            # Twee geslaagde metingen per spoor volstaan, en na zes mislukte ligt er geen perron.
            before, tries = good[0], 0
            for a, b in zip(nodes, nodes[1:]):
                if good[0] - before >= 2 or tries >= 6:
                    break
                if a in at and b in at and a != b and math.dist(at[a], at[b]) > 5:
                    m = ((at[a][0] + at[b][0]) / 2, (at[a][1] + at[b][1]) / 2)
                    if any(beside(m, unit(at[a], at[b]))):
                        tries += 1
                        note(m, ref, a, b)

    place = {at[n]: n for n in links if n in at}

    def touching(i):
        """Punten op de sporen die langs perron i liggen, elk met hun stuk spoor, om de tien meter."""
        hits = []
        for line in platforms[i][0]:
            for a, b in zip(line, line[1:]):
                u = unit(a, b)
                for k in range(1, int(math.dist(a, b) // 10) + 1):
                    p = (a[0] + u[0] * (k - .5) * 10, a[1] + u[1] * (k - .5) * 10)
                    for side in (1, -1):
                        q = (p[0] - u[1] * side * REACH, p[1] + u[0] * side * REACH)
                        best = min(((t, s) for s in track.near(p) if (t := cross(p, q, s[0], s[1])) is not None), default=None, key=lambda h: h[0])
                        if best:
                            t, s = best
                            hits.append(((p[0] + (q[0] - p[0]) * t, p[1] + (q[1] - p[1]) * t), s))
        return hits

    def single(hits):
        """Het stuk spoor waar al deze punten op liggen, of None als het er meer dan één zijn."""
        if len(hits) < 3:
            return None
        mid = hits[len(hits) // 2]
        a, b = place[mid[1][0]], place[mid[1][1]]
        line = [q for q, _ in walk(mid[0], unit(at[a], at[b]), a, b)]
        near = [min(math.dist(p, q) for q in line) < 6 for p, _ in hits if math.dist(p, mid[0]) < 130]
        return (mid[0], a, b) if sum(near) >= len(near) * .95 else None

    # Perrons met een nummer waarvan het spoor er zelf geen heeft: alleen als er maar één mogelijkheid overblijft.
    for i, (lines, names, _) in enumerate(platforms):
        open_ = [r for r in names if r not in taken[i]]
        if len(open_) != 1 or len(names) > 2:
            continue
        spot = single([(p, s) for p, s in touching(i) if frozenset((place[s[0]], place[s[1]])) not in known])
        if spot and (len(names) == 1 or len(taken[i]) == 1):
            note(spot[0], open_[0], spot[1], spot[2])

    def home(p):
        s = min(nearby(p), key=lambda k: math.dist(stations[k], p), default=None)
        return s if s is not None and math.dist(stations[s], p) <= 700 else None

    yard = defaultdict(list)
    for k, s in enumerate(stations):
        yard[(int(s[0] // 1000), int(s[1] // 1000))].append(k)

    def nearby(p):
        x, y = int(p[0] // 1000), int(p[1] // 1000)
        return [k for i in (-1, 0, 1) for j in (-1, 0, 1) for k in yard.get((x + i, y + j), ())]

    # Eilandperrons met twee nummers waarvan geen enkel spoor gekend is. Lopen de nummers in het hele station netjes op van de ene kant naar de andere, dan weten we welk spoor welk is.
    groups = defaultdict(list)
    middle = {}
    for i, (lines, names, _) in enumerate(platforms):
        pts = [p for line in lines for p in line]
        if not pts or not names or not all(r.isdigit() for r in names):
            continue
        middle[i] = (sum(p[0] for p in pts) / len(pts), sum(p[1] for p in pts) / len(pts))
        s = home(middle[i])
        if s is not None:
            groups[s].append(i)
    marks = defaultdict(list)
    for p, ref, deg, _ in found:
        s = home(p)
        if s is not None and ref.isdigit():
            marks[s].append((p, int(ref), deg))
    ordered = 0
    for s, members in groups.items():
        todo = [i for i in members if len(platforms[i][1]) == 2 and not taken[i] and abs(int(platforms[i][1][0]) - int(platforms[i][1][1])) <= 2]
        if not todo or len(members) + len({m[1] for m in marks[s]}) < 3:
            continue
        for i in todo:
            hits = touching(i)
            if len(hits) < 6:
                continue
            u = unit(*hits[len(hits) // 2][1][:2])
            n = (-u[1], u[0])
            side = lambda p: p[0] * n[0] + p[1] * n[1]
            zero = side(middle[i])
            rows = sorted([(side(middle[m]), sum(map(int, platforms[m][1])) / len(platforms[m][1])) for m in members] + [(side(p), r) for p, r, _ in marks[s]])
            rows = [r for r in rows if abs(r[0] - zero) < 250]
            # Twee punten op bijna dezelfde plek zeggen niets over de volgorde.
            steps = [(b[1] - a[1]) for a, b in zip(rows, rows[1:]) if b[0] - a[0] > 2.5 and b[1] != a[1]]
            if len(steps) < 2 or not (all(d > 0 for d in steps) or all(d < 0 for d in steps)):
                continue
            low, high = sorted(platforms[i][1], key=int)
            if steps[0] < 0:
                low, high = high, low
            for ref, part in ((low, [h for h in hits if side(h[0]) < zero]), (high, [h for h in hits if side(h[0]) > zero])):
                spot = single(part)
                if spot and frozenset(spot[1:]) not in known:
                    note(spot[0], ref, spot[1], spot[2])
                    ordered += 1
    if ordered:
        print(f"{ordered} sporen gekend uit de volgorde van de nummers")

    out = defaultdict(dict)
    bad = set()
    for p, ref, deg, side in found:
        s = home(p)
        if s is None:
            continue
        old = out[s].get(ref)
        if old:
            turned = math.cos(math.radians(old[0] - deg)) < 0
            same = side if not turned or side == "B" else ("R" if side == "L" else "L")
            if same != old[1]:
                bad.add((s, ref))
        else:
            out[s][ref] = [round(deg), side]
    for s, ref in bad:
        del out[s][ref]
    return {s: v for s, v in out.items() if v}


def test():
    at, k = {}, [0]

    def line(y, xs=(0, 100, 200, 300)):
        ids = []
        for x in xs:
            k[0] += 1
            at[k[0]] = (float(x), float(y))
            ids.append(k[0])
        return ids

    def box(y0, y1, x0=50, x1=250):
        return [[(x0, y0), (x1, y0), (x1, y1), (x0, y1), (x0, y0)]]

    # Spoor 1 (y=0) met perron eronder, eilandperron tussen 2 (y=4) en 3 (y=14), en spoor 4 (y=18) zonder nummer op de kaart.
    one, two, three, four = line(0), line(4), line(14), line(18)
    got = build(at, [(one, None, 0), (two, None, 0), (three, "3", 0), (four, None, 0)],
                [(box(-6, -2), ["1"], 0), (box(6, 12), ["2", "3"], 0), (box(20, 24), ["4"], 0)], [(two[1], "2")], [(150.0, 8.0)])[0]
    # Dezelfde kant, maar altijd naar het oosten bekeken.
    east = {ref: side if deg == 90 else {"L": "R", "R": "L"}[side] for ref, (deg, side) in got.items()}
    assert east == {"1": "R", "2": "L", "3": "R", "4": "L"}, got
    # Perrons aan beide kanten.
    k[0] = 1000
    t = line(0)
    got = build(at, [(t, "7", 0)], [(box(-6, -2), ["7"], 0), (box(2, 6), ["6", "7"], 0)], [], [(150.0, 0.0)])[0]
    assert got["7"][1] == "B", got
    # Een perron met enkel andere nummers, van een andere verdieping, telt niet.
    got = build(at, [(t, "7", 0)], [(box(-6, -2), ["7"], 0), (box(2, 6), ["21"], -1)], [], [(150.0, 0.0)])[0]
    assert got["7"][1] == "R", got
    # Eilandperron zonder enig gekend spoor: niet gokken.
    a, b = line(0), line(10)
    assert build(at, [(a, None, 0), (b, None, 0)], [(box(2, 8), ["1", "2"], 0)], [], [(150.0, 5.0)]) == {}
    # Enkel een perron met een ander nummer, maar op dezelfde verdieping en aan één kant: dat is het.
    got = build(at, [(a, "5", 0)], [(box(2, 8), ["1"], 0)], [], [(150.0, 5.0)])[0]
    assert got["5"][1] == "L", got
    # Drie eilanden waarvan de nummers van onder naar boven oplopen: dan is ook 3 van 4 te onderscheiden.
    rows = [line(y) for y in (0, 10, 14, 24, 28, 38)]
    got = build(at, [(r, None, 0) for r in rows], [(box(2, 8), ["1", "2"], 0), (box(16, 22), ["3", "4"], 0), (box(30, 36), ["5", "6"], 0)], [], [(150.0, 20.0)])[0]
    east = {ref: side if deg == 90 else {"L": "R", "R": "L"}[side] for ref, (deg, side) in got.items()}
    assert east == {"1": "L", "2": "R", "3": "L", "4": "R", "5": "L", "6": "R"}, got
    assert refs("5;6") == ["5", "6"] and refs("3a") == ["3"] and refs("4a;4b") == ["4"] and refs("A") == ["A"] and refs("Kiss&Ride") == []
    print("uitstap: in orde")


def country(source):
    import osmium

    class Read(osmium.SimpleHandler):
        def __init__(self):
            super().__init__()
            self.at, self.rails, self.ways, self.platforms, self.stops, self.stations, self.rel = {}, [], {}, [], [], [], []
            self.areas = []

        def station(self, t):
            return t.get("railway") in ("station", "halt") and t.get("station") not in ("subway", "light_rail", "tram", "miniature", "funicular") and t.get("usage") != "tourism"

        def layer(self, t):
            try:
                return int((t.get("layer") or "0").split(";")[0])
            except ValueError:
                return 0

        def node(self, n):
            t = n.tags
            if not n.location.valid():
                return
            self.at[n.id] = (n.location.lon, n.location.lat)
            if self.station(t):
                self.stations.append((n.location.lat, n.location.lon, t.get("name", "")))
            if t.get("public_transport") == "stop_position" or t.get("railway") == "stop":
                r = refs(t.get("local_ref") or t.get("railway:track_ref") or t.get("ref"))
                if len(r) == 1:
                    self.stops.append((n.id, r[0]))

        def train(self, t):
            if t.get("railway") in ("platform", "platform_edge"):
                return t.get("tram") != "yes" and t.get("subway") != "yes"
            return t.get("public_transport") == "platform" and t.get("train") == "yes"

        def way(self, w):
            t = w.tags
            nodes = [n.ref for n in w.nodes]
            self.ways[w.id] = nodes
            if self.station(t):
                self.areas.append((nodes, t.get("name", "")))
            if t.get("railway") in ("rail", "light_rail", "narrow_gauge"):
                r = refs(t.get("railway:track_ref"))
                self.rails.append((nodes, r[0] if len(r) == 1 else None, self.layer(t)))
            elif self.train(t):
                self.platforms.append(([nodes], refs(t.get("ref") or t.get("local_ref")), self.layer(t)))

        def relation(self, r):
            if r.tags.get("type") == "multipolygon" and self.train(r.tags):
                self.rel.append(([m.ref for m in r.members if m.type == "w"], refs(r.tags.get("ref") or r.tags.get("local_ref")), self.layer(r.tags)))

    o = Read()
    o.apply_file(source)
    # Een station dat enkel als gebied op de kaart staat, krijgt zijn midden als plaats.
    for nodes, name in o.areas:
        pts = [o.at[n] for n in nodes if n in o.at]
        if pts:
            lon, lat = sum(p[0] for p in pts) / len(pts), sum(p[1] for p in pts) / len(pts)
            if not any(abs(s[0] - lat) < .004 and abs(s[1] - lon) < .006 for s in o.stations):
                o.stations.append((lat, lon, name))
    # Per land een eigen schaal: de lengtegraden liggen in het noorden dichter bij elkaar.
    k = math.cos(math.radians(sum(s[0] for s in o.stations) / len(o.stations))) * 111_195
    flat = {n: (x * k, y * 111_195) for n, (x, y) in o.at.items()}
    shapes = [([[flat[n] for n in line if n in flat] for line in lines], r, h) for lines, r, h in o.platforms]
    shapes += [([[flat[n] for n in o.ways[w] if n in flat] for w in ways if w in o.ways], r, h) for ways, r, h in o.rel]
    got = build(flat, o.rails, shapes, o.stops, [(lon * k, lat * 111_195) for lat, lon, _ in o.stations])
    rows = [[round(o.stations[s][0], 5), round(o.stations[s][1], 5), v] for s, v in sorted(got.items())]
    total = sum(len(v) for v in got.values())
    print(f"{len(o.stations)} stations, {len(o.platforms) + len(o.rel)} perrons ({sum(bool(r) for _, r, _ in shapes)} met nummer), {len(o.stops)} stopplaatsen met nummer, {sum(r is not None for _, r, _ in o.rails)} sporen met nummer")
    print(f"gekend: {total} sporen in {len(got)} stations; kanten " + ", ".join(f"{c} {sum(x[1] == c for v in got.values() for x in v.values())}" for c in "LRB"))
    for name in ("Gent-Sint-Pieters", "Antwerpen-Centraal", "Brussel-Zuid", "Brussel-Centraal", "Brussel-Noord", "Leuven", "Mechelen", "Brugge", "Liège-Guillemins", "Antwerpen-Berchem", "Kortrijk", "Roosendaal", "Amsterdam Centraal", "Utrecht Centraal", "Den Haag HS", "Deventer", "Berlin Hauptbahnhof", "Köln Hauptbahnhof", "Luxembourg", "Gare de Lille-Flandres", "Strasbourg-Ville", "Arth-Goldau", "Aarau", "Zürich HB", "Eindhoven Centraal", "Breda", "Rotterdam Centraal", "Hamburg-Altona", "Praha hlavní nádraží"):
        for s, v in got.items():
            if name in o.stations[s][2]:
                print(" ", o.stations[s][2], dict(sorted(v.items(), key=lambda i: (len(i[0]), i[0]))))
    return rows


def quiet(source):
    """Eén land, met wat het zou afdrukken als tekst: zo lopen de landen naast elkaar en blijft het logboek leesbaar."""
    import contextlib
    import io
    import time
    out, start = io.StringIO(), time.time()
    with contextlib.redirect_stdout(out):
        part = country(source)
    return out.getvalue() + f"  {time.time() - start:.0f} s\n", part


def main(target, *sources):
    rows = []
    with multiprocessing.Pool() as pool:
        for s, (text, part) in zip(sources, pool.imap(quiet, sources)):
            print("==", s.split("/")[-1])
            print(text, end="", flush=True)
            rows += part
    # Grensstations staan in twee uittreksels; de rij met de meeste sporen telt.
    best = {}
    for r in rows:
        key = (round(r[0], 4), round(r[1], 4))
        if key not in best or len(best[key][2]) < len(r[2]):
            best[key] = r
    with open(target, "w") as f:
        json.dump(sorted(best.values(), key=lambda r: r[:2]), f, separators=(",", ":"))
    if sum(len(r[2]) for r in best.values()) < 3000:
        sys.exit("Te weinig sporen gevonden")


if __name__ == "__main__":
    test() if sys.argv[1:] == ["--test"] else main(*sys.argv[1:])
