#!/usr/bin/env python3
"""Maakt app/src/main/assets/meetnl.bin: waar de Nederlandse meetpunten liggen en welke rijrichting ze meten.

Bron: NDW Open Data. De lijst zelf is uitgepakt 160 MB; de app heeft per punt maar 14 bytes nodig: CRC32 van de naam,
breedte en lengte in honderdduizendsten van een graad, en de richting in graden. Zonder argument haalt het de lijst zelf op.
"""
import gzip, re, struct, sys, urllib.request, zlib
URL = "https://opendata.ndw.nu/snelheden_en_intensiteiten_configuratie_meetlocaties.xml.gz"
OUT = "app/src/main/assets/meetnl.bin"
ROW = re.compile(rb'measurementSite id="([^"]+)"|specificMeasurementValueType>(trafficSpeed)<|bearing>(\d+)<|latitude>([-0-9.]+)<|longitude>([-0-9.]+)<')

def rows(data):
    name = lat = bearing = None; speed = False
    for m in ROW.finditer(data):
        if m[1]: name, lat, bearing, speed = m[1], None, None, False
        elif m[2]: speed = True
        elif m[3]: bearing = int(m[3]) % 360
        elif m[4]: lat = float(m[4])
        elif m[5] and name and speed and bearing is not None and lat:
            yield zlib.crc32(name), round(lat * 1e5), round(float(m[5]) * 1e5), bearing; name = None

def main():
    raw = open(sys.argv[1], "rb").read() if len(sys.argv) > 1 else urllib.request.urlopen(urllib.request.Request(URL, headers={"User-Agent": "FamoMaps (Android; open source)"}), timeout=120).read()
    all_ = {r[0]: r for r in rows(gzip.decompress(raw))}
    if len(all_) < 10000: sys.exit(f"Te weinig meetpunten: {len(all_)}")
    with open(OUT, "wb") as f:
        f.write(b"MNL1" + struct.pack(">I", len(all_)))
        for r in sorted(all_.values(), key=lambda r: r[0]): f.write(struct.pack(">IiiH", *r))
    print(len(all_), "meetpunten")

if __name__ == "__main__": main()
