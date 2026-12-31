#!/usr/bin/env python3
"""Zet OSM-spoorgegevens (GeoJSON-regels van `osmium export`) om naar het kleine schema van de spoorlaag.

Lagen: spoor (lijnen), station (punten), sein (punten). Gebruik: osmium export ... | spoor.py | tippecanoe ...
"""
import json
import re
import sys

LINES = {"rail", "light_rail", "subway", "tram", "narrow_gauge", "monorail", "funicular", "preserved"}
IDLE = {"disused", "construction"}


def first_number(value):
    m = re.match(r"\s*(\d+(?:\.\d+)?)", value or "")
    return float(m.group(1)) if m else None


def speed(tags):
    """Hoogste gekende snelheid in km/u; mph omgerekend."""
    found = []
    for key in ("maxspeed", "maxspeed:forward", "maxspeed:backward"):
        for part in (tags.get(key) or "").split(";"):
            n = first_number(part)
            if n:
                found.append(round(n * 1.609) if "mph" in part else round(n))
    return max(found) if found else None


def line(tags):
    kind = tags.get("railway")
    idle = kind in IDLE
    if idle:
        kind = tags.get(kind) if tags.get(kind) in LINES else "rail"
    if kind not in LINES:
        return None
    out = {}
    if idle:
        out["soort"] = "oud"
    elif kind in ("rail", "narrow_gauge", "preserved"):
        usage = tags.get("usage")
        if tags.get("service"):
            out["soort"] = "zij"
        elif tags.get("highspeed") == "yes":
            out["soort"] = "snel"
        elif usage in ("main", "branch", "industrial", "tourism", "military"):
            out["soort"] = {"main": "hoofd", "branch": "zijlijn", "tourism": "toerisme"}.get(usage, "industrie")
        else:
            out["soort"] = "toerisme" if kind == "preserved" else "onbekend"
    else:
        out["soort"] = kind
        if tags.get("service"):
            out["dienst"] = 1
    v = speed(tags)
    if v:
        out["kmu"] = v
    volt = first_number(tags.get("voltage"))
    if volt and tags.get("electrified") != "no":
        out["volt"] = round(volt)
        out["hz"] = first_number(tags.get("frequency")) or 0
    elif tags.get("electrified") == "no":
        out["volt"] = 0
    if tags.get("ref") and out["soort"] != "zij":
        out["lijn"] = tags["ref"]
    # Hoofdnet van ver, zijsporen en trams pas dichterbij: zo blijft het bestand klein.
    far = {"snel": 5, "hoofd": 5, "zijlijn": 7, "onbekend": 8, "light_rail": 9, "subway": 9, "narrow_gauge": 9}
    zoom = 11 if out.get("dienst") else far.get(out["soort"], 10)
    return "spoor", zoom, out


def point(tags):
    kind = tags.get("railway")
    if kind == "signal":
        out = {}
        if tags.get("ref"):
            out["naam"] = tags["ref"]
        return "sein", 13, out
    names = {"station": "station", "halt": "halt", "yard": "yard", "junction": "junction", "tram_stop": "tram_stop"}
    if kind not in names or not tags.get("name"):
        return None
    out = {"naam": tags["name"], "soort": names[kind]}
    if tags.get("name:nl"):
        out["nl"] = tags["name:nl"]
    if tags.get("railway:ref"):
        out["code"] = tags["railway:ref"]
    if tags.get("station") in ("subway", "light_rail", "tram", "miniature", "funicular"):
        out["soort"] = "tram_stop"
    return "station", {"station": 8, "halt": 10}.get(out["soort"], 12), out


def convert(feature):
    tags = feature.get("properties") or {}
    shape = feature["geometry"]["type"]
    found = line(tags) if shape == "LineString" else point(tags) if shape == "Point" else None
    if not found:
        return None
    layer, zoom, props = found
    # Het eigen `minzoom` van tippecanoe 2.49 laat bijna alles vallen. Daarom een gewoon kenmerk `z`, dat zoom_filter() gebruikt.
    return {"type": "Feature", "tippecanoe": {"layer": layer}, "properties": {**props, "z": zoom}, "geometry": feature["geometry"]}


def zoom_filter():
    """Toont elk object pas vanaf zijn eigen zoom `z`."""
    rule = ["any", ["==", "z", 5]] + [["all", ["==", "z", z], [">=", "$zoom", z]] for z in range(6, 14)]
    return json.dumps({"*": rule})


def test():
    def geo(kind, **tags):
        r = convert({"properties": {k.replace("_", ":") if k == "railway_ref" else k: v for k, v in tags.items()}, "geometry": {"type": kind, "coordinates": []}})
        return r and (r["tippecanoe"]["layer"], r["properties"].pop("z"), r["properties"])
    assert geo("LineString", railway="rail", usage="main", maxspeed="160", electrified="contact_line", voltage="3000", frequency="0", ref="50A") == \
        ("spoor", 5, {"soort": "hoofd", "kmu": 160, "volt": 3000, "hz": 0, "lijn": "50A"})
    assert geo("LineString", railway="rail", service="yard", ref="12")[2] == {"soort": "zij"}
    assert geo("LineString", railway="rail", highspeed="yes", maxspeed="300;320", voltage="25000", frequency="50")[2] == {"soort": "snel", "kmu": 320, "volt": 25000, "hz": 50}
    assert geo("LineString", railway="disused", disused="rail")[2] == {"soort": "oud"}
    assert geo("LineString", railway="construction", construction="tram")[2] == {"soort": "oud"}
    assert geo("LineString", railway="tram", service="yard")[2] == {"soort": "tram", "dienst": 1}
    assert geo("LineString", railway="rail", electrified="no")[2] == {"soort": "onbekend", "volt": 0}
    assert geo("LineString", highway="residential") is None
    assert geo("LineString", railway="platform") is None
    assert geo("Point", railway="station", name="Gent-Sint-Pieters", railway_ref="FGSP") == ("station", 8, {"naam": "Gent-Sint-Pieters", "soort": "station", "code": "FGSP"})
    assert geo("Point", railway="station", name="Montgomery", station="subway")[1:] == (12, {"naam": "Montgomery", "soort": "tram_stop"})
    assert geo("Point", railway="signal", ref="A-B.12") == ("sein", 13, {"naam": "A-B.12"})
    assert geo("Point", railway="station") is None
    print("spoor.py: in orde", file=sys.stderr)


if __name__ == "__main__":
    if sys.argv[1:] == ["--test"]:
        test()
    elif sys.argv[1:] == ["--filter"]:
        print(zoom_filter())
    else:
        for row in sys.stdin:
            row = row.strip("\x1e\n ")
            if row:
                result = convert(json.loads(row))
                if result:
                    print(json.dumps(result, ensure_ascii=False, separators=(",", ":")))
