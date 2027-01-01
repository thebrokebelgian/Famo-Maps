#!/usr/bin/env python3
"""Maakt app/src/main/assets/veren.json: de dienstregeling van DeWaterbus en het Sint-Annaveer in Antwerpen.

Bronnen: DeWaterbus, "Nieuwe dienstregeling vanaf 1 november" (2026); Agentschap MDK, uurregeling Sint-Annaveer tot en met 3 januari 2027
en de gewone uurregeling vanaf 15 september 2025. Aanlegplaatsen uit OpenStreetMap. Wijzigt er iets, pas het hier aan en draai dit opnieuw.
"""
import json


def m(t):
    return int(t[:2]) * 60 + int(t[3:])


def span(a, b, step):
    return list(range(m(a), m(b) + 1, step))


def text(v):
    return f"{v // 60:02d}:{v % 60:02d}"


# Zuid naar noord: Hemiksem, Kruibeke, Steenplein, Sint-Anna, Zwijndrecht, Kallo, Liefkenshoek, Lillo
UP = (-30, -20, 0, 7, 28, 36, 53, 60)
# Noord naar zuid: Lillo, Liefkenshoek, Kallo, Zwijndrecht, Sint-Anna, Steenplein, Kruibeke, Hemiksem
DOWN = (0, 5, 22, 29, 50, 60, 77, 90)


def run(offsets, base, first=0, last=7):
    """Een volledige afvaart, van halte [first] tot [last]."""
    return [text(base + o) if first <= i <= last and base + o < 1440 else "" for i, o in enumerate(offsets)]


def own(**stops):
    """Een afwijkende afvaart: halte op naam h0..h7."""
    return [stops.get(f"h{i}", "") for i in range(8)]


def up(a, b, first=0, last=7):
    return [run(UP, t, first, last) for t in span(a, b, 30)]


def down(a, b, first=0, last=7):
    return [run(DOWN, t, first, last) for t in span(a, b, 30)]


week_up = (
    [own(h2="04:30", h5="04:55"), own(h4="04:45", h5="04:57", h6="05:05", h7="05:10"), own(h2="05:20", h5="05:45")]
    + up("05:00", "06:30", 2) + up("07:00", "11:00") + up("11:30", "11:30", 0, 5) + up("12:00", "12:30")
    + [own(h2="12:35", h5="13:05"), own(h2="12:45", h3="12:52", h4="13:13", h5="13:21")]
    + up("13:00", "13:00") + up("14:00", "14:00") + [own(h2="14:15", h5="14:45")] + up("14:30", "15:00")
    + [own(h1="15:10", h2="15:30")] + up("15:30", "15:30", 2)
    + [own(h0="15:30", h1="15:40", h2="16:00", h5="16:20"), own(h0="16:00", h1="16:10", h2="16:30", h7="17:10"), own(h6="17:23", h7="17:30"), own(h2="16:55", h5="17:22")]
    + up("17:00", "19:00") + up("19:30", "19:30", 0, 5) + up("20:00", "20:00") + up("20:30", "20:30", 0, 2) + up("21:00", "21:00", 2)
    + up("21:30", "21:30", 0, 5) + [own(h5="22:22", h6="22:30", h7="22:35"), own(h0="21:30", h1="21:40", h2="22:00", h3="22:07", h5="22:30"), own(h0="22:30", h1="22:40", h2="23:00", h3="23:07", h5="23:30")]
)
week_down = (
    [own(h2="04:55", h5="05:20"), own(h0="05:10", h1="05:15", h4="05:50", h5="06:00", h6="06:17", h7="06:30"), own(h2="05:45", h3="05:59", h4="06:20", h5="06:30", h7="07:00")]
    + down("06:00", "11:00") + down("11:30", "11:30", 0, 5) + [own(h2="12:06", h5="12:35")] + down("12:00", "12:00")
    + [own(h2="13:05", h5="13:30", h6="13:47", h7="14:00")] + down("13:00", "13:00") + [own(h0="13:30", h1="13:35", h5="14:15"), own(h2="14:15", h5="14:45", h6="15:10")]
    + down("14:00", "14:00") + [own(h5="15:30", h6="15:47", h7="16:00"), own(h2="14:45", h3="14:59", h4="15:20", h5="15:30")]
    + down("15:00", "15:30") + [own(h2="16:20", h5="16:55")] + down("16:00", "16:30")
    + [own(h0="17:10", h1="17:15"), own(h2="17:22", h3="17:29", h4="17:50", h5="18:00", h6="18:17", h7="18:30")]
    + down("17:30", "18:30") + down("19:00", "19:30", 0, 5) + [own(h5="20:30", h6="20:47", h7="21:00"), own(h2="20:06", h4="20:40", h5="21:00")]
    + down("20:00", "20:00") + down("21:00", "21:00")
    + [own(h2="22:15", h5="22:45"), own(h0="22:00", h1="22:05", h2="22:22"), own(h2="22:30", h4="22:50", h5="23:00"), own(h0="22:35", h1="22:40", h2="22:52", h3="22:59", h4="23:20", h5="23:30"), own(h2="23:30", h4="23:50", h5="23:59")]
)
early = [own(h2="05:22", h3="05:29", h4="05:50", h5="06:00")]
sat_up = up("04:30", "08:30", 2) + up("09:00", "22:00") + up("22:30", "23:00", 0, 3)
sat_down = early + down("05:30", "06:30", 0, 5) + down("07:00", "21:00") + down("21:30", "22:30", 0, 5) + [own(h0="23:00", h1="23:05", h2="23:22", h3="23:29", h4="23:50", h5="23:59")]
sun_up = (up("04:30", "08:30", 2) + up("09:00", "19:30") + up("20:00", "20:00", 0, 2) + up("20:30", "20:30") + up("21:00", "21:00", 0, 2) + up("21:00", "21:30", 2)
          + up("22:00", "22:00", 0, 2) + [own(h0="22:30", h1="22:40", h2="23:00", h3="23:07", h5="23:30")])
sun_down = (early + down("05:30", "06:30", 0, 5) + down("07:00", "18:30") + down("19:00", "20:30", 0, 5) + down("21:30", "22:30", 0, 5)
            + [own(h5="20:00", h6="20:17", h7="20:30"), own(h5="21:00", h6="21:17", h7="21:30"), own(h5="22:00", h6="22:17", h7="22:30"), own(h2="23:30", h4="23:50", h5="23:59")])


def times(*parts):
    return [text(t) for t in sorted({t for p in parts for t in p})]


night_left, night_steen = span("00:00", "06:30", 30), span("00:15", "06:45", 30)
winter = {
    "van": "2026-12-04", "tot": "2027-01-03",
    "week": [times(night_left, span("07:00", "18:15", 15), span("18:35", "21:35", 20), span("22:00", "23:30", 30)),
             times(night_steen, span("07:15", "18:15", 15), span("18:25", "21:45", 20), span("22:15", "23:45", 30))],
    "weekend": [times(night_left, span("07:00", "09:00", 30), [m("09:20"), m("09:40")], span("10:00", "21:15", 15), [m("21:35")], span("22:00", "23:30", 30)),
                times(night_steen, span("07:15", "08:45", 30), [m("09:10"), m("09:30"), m("09:50")], span("10:15", "21:15", 15), [m("21:25"), m("21:45")], span("22:15", "23:45", 30))],
}
plain = {
    "van": "2025-09-15", "tot": "2099-12-31",
    "week": [times(night_left, span("07:00", "18:30", 15), span("19:00", "23:30", 30)), times(night_steen, span("07:15", "18:15", 15), span("18:45", "23:45", 30))],
    "weekend": [times(span("00:00", "09:30", 30), span("10:00", "21:30", 15), span("22:00", "23:30", 30)), times(span("00:15", "09:45", 30), span("10:15", "21:15", 15), span("21:45", "23:45", 30))],
}

STOPS = [["Hemiksem", 51.1431918, 4.3300947], ["Kruibeke", 51.1759327, 4.3255413], ["Steenplein", 51.2216347, 4.3956152], ["Sint-Anna", 51.2339794, 4.3972368],
         ["Zwijndrecht", 51.2498766, 4.3099317], ["Kallosluis", 51.2680953, 4.2991584], ["Liefkenshoek", 51.2966661, 4.2861897], ["Lillo-Fort", 51.3022432, 4.2865038]]

# De loop van de Schelde, uit OpenStreetMap en vereenvoudigd: zo weet de app op welke oever iets ligt.
RIVER = [[51.1155, 4.24], [51.1162, 4.2567], [51.1214, 4.2707], [51.1239, 4.2848], [51.1239, 4.2946], [51.1258, 4.3096], [51.1298, 4.3203], [51.1345, 4.3255], [51.1439, 4.3286], [51.1519, 4.3297], [51.1657, 4.3285], [51.1801, 4.3282], [51.1876, 4.3307], [51.1957, 4.3382], [51.2022, 4.3585], [51.206, 4.3716], [51.2132, 4.3861], [51.2183, 4.3913], [51.2263, 4.396], [51.2327, 4.3989], [51.2355, 4.3986], [51.2374, 4.395], [51.2386, 4.3839], [51.2389, 4.3728], [51.2388, 4.3601], [51.2409, 4.349], [51.2443, 4.3414], [51.2504, 4.3295], [51.2537, 4.3136], [51.2559, 4.3039], [51.2596, 4.301], [51.2651, 4.3027], [51.2709, 4.3087], [51.2783, 4.3179], [51.2826, 4.3209], [51.2865, 4.3201], [51.2898, 4.3164], [51.2938, 4.3071], [51.2982, 4.2888], [51.302, 4.2792], [51.3069, 4.2744], [51.3179, 4.2716], [51.3396, 4.2685]]


def check(rows):
    for r in rows:
        t = [m(x) for x in r if x]
        assert len(t) >= 2 and t == sorted(t), r
    return sorted(rows, key=lambda r: next(x for x in r if x))


if __name__ == "__main__":
    out = {
        "waterbus": {"haltes": STOPS, "van": "2026-11-01",
                     "week": [check(week_up), check(week_down)], "zaterdag": [check(sat_up), check(sat_down)], "zondag": [check(sun_up), check(sun_down)]},
        "veer": {"haltes": [["Linkeroever", 51.2244338, 4.3926336], ["Het Steen", 51.2224391, 4.3961577]], "duur": 10, "perioden": [winter, plain]},
        "schelde": RIVER,
    }
    with open("app/src/main/assets/veren.json", "w") as f:
        json.dump(out, f, separators=(",", ":"), ensure_ascii=False)
    for k in ("week", "zaterdag", "zondag"):
        print(k, [len(x) for x in out["waterbus"][k]])
    for p in (winter, plain):
        print(p["tot"], [len(x) for x in p["week"] + p["weekend"]])
