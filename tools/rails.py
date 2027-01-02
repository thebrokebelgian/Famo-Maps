#!/usr/bin/env python3
"""Maakt app/src/main/assets/rails.bin: het spoornet als graaf, om treinen over het spoor te laten rijden waar de bron enkel een rechte lijn geeft.

  tools/rails.py <uit.bin> <sporen.osm.pbf>...     gefilterd door sporen.sh
  tools/rails.py --test

Formaat: "RLS1", aantal knopen, per knoop breedte en lengte (honderdduizendsten van een graad), aantal takken, per tak de twee knopen,
het aantal tussenpunten en die punten als verschil met het vorige (varint).
"""
import math, struct, sys
SKIP_SERVICE = {"yard", "siding", "spur"}
SKIP_USAGE = {"industrial", "military", "test", "scientific"}

def metres(a, b): return math.hypot((b[0] - a[0]) * 1.11195, (b[1] - a[1]) * 1.11195 * math.cos(math.radians((a[0] + b[0]) / 2e5)))
def simplify(p, eps):
    """Douglas-Peucker zonder recursie: een lijn kan tienduizenden punten lang zijn."""
    keep = {0, len(p) - 1}; todo = [(0, len(p) - 1)]
    while todo:
        i, j = todo.pop()
        if j - i < 2: continue
        k = math.cos(math.radians(p[i][0] / 1e5)) * 1.11195; dx, dy = (p[j][1] - p[i][1]) * k, (p[j][0] - p[i][0]) * 1.11195; n = math.hypot(dx, dy); best, at = eps, None
        for m in range(i + 1, j):
            x, y = (p[m][1] - p[i][1]) * k, (p[m][0] - p[i][0]) * 1.11195; d = abs(x * dy - y * dx) / n if n else math.hypot(x, y)
            if d > best: best, at = d, m
        if at is not None: keep.add(at); todo += [(i, at), (at, j)]
    return [p[i] for i in sorted(keep)]

def graph(ways, eps=6.0, least=3000):
    """[ways]: lijsten van (nummer, (breedte, lengte) als gehele getallen). Geeft knopen en takken, zonder losse eindjes spoor."""
    at, link = {}, {}
    for w in ways:
        for (a, p), (b, q) in zip(w, w[1:]):
            if a == b: continue
            at[a], at[b] = p, q; link.setdefault(a, set()).add(b); link.setdefault(b, set()).add(a)
    ends = [n for n, l in link.items() if len(l) != 2]; used = set(); edges = []
    def walk(a, b):
        line = [a, b]; used.add((a, b)); used.add((b, a))
        while len(link[line[-1]]) == 2 and line[-1] != line[0]:
            c = next(x for x in link[line[-1]] if x != line[-2])
            used.add((line[-1], c)); used.add((c, line[-1])); line.append(c)
        edges.append(line)
    for n in ends:
        for m in link[n]:
            if (n, m) not in used: walk(n, m)
    # Wat overblijft zijn gesloten lussen.
    for n in link:
        for m in link[n]:
            if (n, m) not in used: walk(n, m)
    # Kleine eilanden, zoals een museumspoor of een werkplaats, leiden nergens heen.
    boss = {}
    def root(x):
        while boss.setdefault(x, x) != x: boss[x] = boss[boss[x]]; x = boss[x]
        return x
    size = {}
    for e in edges: boss[root(e[0])] = root(e[-1])
    for e in edges: size[root(e[0])] = size.get(root(e[0]), 0) + sum(metres(at[a], at[b]) for a, b in zip(e, e[1:]))
    edges = [e for e in edges if size[root(e[0])] >= least]
    ids = {}; out = []
    for e in edges: out.append((ids.setdefault(e[0], len(ids)), ids.setdefault(e[-1], len(ids)), simplify([at[n] for n in e], eps)[1:-1]))
    return [at[n] for n in ids], out

def varint(v):
    v = v * 2 if v >= 0 else -v * 2 - 1; out = bytearray()
    while v > 127: out.append(v & 127 | 128); v >>= 7
    out.append(v); return bytes(out)
def pack(nodes, edges):
    out = [b"RLS1", struct.pack(">I", len(nodes))] + [struct.pack(">ii", *n) for n in nodes] + [struct.pack(">I", len(edges))]
    for a, b, pts in edges:
        out.append(struct.pack(">II", a, b) + varint(len(pts))); last = nodes[a]
        for p in pts: out.append(varint(p[0] - last[0]) + varint(p[1] - last[1])); last = p
    return b"".join(out)

def read(paths):
    import osmium
    ways = []
    class Lines(osmium.SimpleHandler):
        def way(self, w):
            if w.tags.get("railway") not in ("rail", "light_rail") or w.tags.get("service") in SKIP_SERVICE or w.tags.get("usage") in SKIP_USAGE: return
            ways.append([(n.ref, (round(n.lat * 1e5), round(n.lon * 1e5))) for n in w.nodes if n.location.valid()])
    for path in paths: Lines().apply_file(path, locations=True)
    return ways

def test():
    line = [(i, (5100000 + i * 100, 400000)) for i in range(101)]; branch = [(50, line[50][1])] + [(200 + i, (5105000 + i * 90, 400000 + i * 40)) for i in range(1, 60)]
    nodes, edges = graph([line[:31], line[30:], branch, [(900, (5000000, 300000)), (901, (5000100, 300000))]])
    assert len(edges) == 3 and len(nodes) == 4, (len(nodes), len(edges)); assert all(len(e[2]) == 0 for e in edges), "recht spoor heeft geen tussenpunten nodig"
    bend = [(i, (5100000 + i * 500, 400000 + (i - 10) ** 2 * 20)) for i in range(21)]; n, e = graph([bend]); assert 3 < len(e[0][2]) < 20
    d = pack(n, e); assert d[:4] == b"RLS1" and struct.unpack(">I", d[4:8])[0] == 2; assert varint(0) == b"\0" and varint(-1) == b"\1" and varint(300) == bytes([0xd8, 4])
    print("in orde")

if __name__ == "__main__":
    if "--test" in sys.argv: test()
    else:
        nodes, edges = graph(read(sys.argv[2:])); d = pack(nodes, edges); open(sys.argv[1], "wb").write(d)
        print(f"{len(nodes)} knopen, {len(edges)} takken, {sum(len(e[2]) for e in edges)} tussenpunten, {len(d) // 1024} kB")
        if len(edges) < 3000: sys.exit("Te weinig spoor")
