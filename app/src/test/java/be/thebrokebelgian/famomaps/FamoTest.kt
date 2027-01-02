package be.thebrokebelgian.famomaps

import kotlin.math.hypot
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FamoTest {
    @Test fun elkeStemEenKeer() {
        assertEquals("de standaardkeuze van Google is een van de twee", listOf("nl-be-x-bed-local", "nl-be-x-bec-local"), Speaker.distinct(listOf("nl-BE-language", "nl-be-x-bec-local", "nl-be-x-bed-local")))
        assertEquals(listOf("nl-BE-language"), Speaker.distinct(listOf("nl-BE-language"))); assertEquals(listOf("a", "b"), Speaker.distinct(listOf("a", "b")))
    }
    @Test fun tegelsKloppen() {
        // Gent, Korenmarkt.
        assertEquals(TileId(14, 8361, 5481), Geo.tiles(Box(51.0541, 3.7222, 51.0541, 3.7222), 14).single())
        val box = Box(50.9, 3.5, 51.2, 4.5)
        for (z in 0..12) assertEquals(Geo.count(box, z..z), Geo.tiles(box, z).count())
        assertEquals(51.0541, Geo.lat(Geo.tileY(51.0541, 14), 14), 1e-9)
        assertEquals(3.7222, Geo.lon(Geo.tileX(3.7222, 14), 14), 1e-9)
    }

    @Test fun luchtfotoEnkelWaarZeBestaat() {
        fun at(lat: Double, lon: Double) = Geo.tiles(Box(lat, lon, lat, lon), 15).single()
        val gent = at(51.054, 3.722); val namen = at(50.467, 4.867); val utrecht = at(52.09, 5.12); val maastricht = at(50.85, 5.69); val lille = at(50.63, 3.06); val terneuzen = at(51.33, 3.83)
        fun covering(t: TileId) = Layer.entries.filter { it.covers(t) && it.id in listOf("vlaanderen", "wallonie", "nederland", "frankrijk") }.map { it.id }
        assertEquals(listOf("vlaanderen"), covering(gent)); assertEquals(listOf("wallonie"), covering(namen)); assertEquals(listOf("nederland"), covering(utrecht))
        assertTrue("nederland" in covering(maastricht)); assertTrue("frankrijk" in covering(lille)); assertTrue("nederland" in covering(terneuzen))
        assertTrue(Layer.BASE.covers(gent))
    }

    @Test fun mercatorVanDeWereld() = assertEquals("-20037508.3428,-20037508.3428,20037508.3428,20037508.3428", Geo.mercatorBox(TileId(0, 0, 0)))

    @Test fun afstanden() {
        assertEquals(51_000.0, Geo.metres(Point(51.0357, 3.7105), Point(51.2172, 4.4211)), 3_000.0)
        assertEquals("340\u00A0m", distance(347.0)); assertEquals("4,3\u00A0km", distance(4312.0)); assertEquals("51\u00A0km", distance(51_000.0))
    }

    @Test fun terrarium() {
        assertEquals(0f, Contours.terrarium(0xFF800000.toInt()), 0f)
        assertEquals(395.5f, Contours.terrarium((128 shl 16) or (256 + 139 shl 8 and 0xFF00) or (1 shl 16) or 128), .01f)
    }

    @Test fun hoogtelijnenVanEenKegel() {
        val n = 65
        val grid = FloatArray(n * n) { 100f - hypot((it % n - 32).toDouble(), (it / n - 32).toDouble()).toFloat() * 2 }
        val lines = Contours.trace(grid, n, 10).filter { it.height in 50..90 }
        assertEquals(listOf(50, 60, 70, 80, 90), lines.map { it.height }.sorted())
        lines.forEach { l ->
            val p = l.points
            assertEquals("ring sluit", 0.0, hypot(p[0] - p[p.size - 2], p[1] - p[p.size - 1]), 1e-9)
            for (i in p.indices step 2) assertEquals((100 - l.height) / 2.0, hypot(p[i] - 32, p[i + 1] - 32), .15)
        }
    }

    @Test fun hoogtelijnenSluitenAanOverDeNaad() {
        fun h(x: Int, y: Int) = (x * 1.7 + y * .6 + 3 * kotlin.math.sin(y / 5.0)).toFloat()
        val n = 33
        fun ends(x0: Int, edge: Double) = Contours.trace(FloatArray(n * n) { h(x0 + it % n, it / n) }, n, 10).flatMap { l ->
            listOf(0, l.points.size - 2).filter { l.points[it] == edge }.map { l.height to l.points[it + 1] }
        }.sortedBy { it.first }
        val left = ends(0, 32.0)
        assertTrue(left.isNotEmpty())
        assertEquals(left, ends(32, 0.0))
    }

    @Test fun zadelpuntGeeftTweeLijnen() = assertEquals(2, Contours.trace(floatArrayOf(5f, 15f, 15f, 5f), 2, 10).size)

    @Test fun elkeStijlIsVolledig() {
        for (dark in listOf(true, false)) for (base in BaseMap.entries) {
            val style = JSONObject(MapStyle.json(Look(dark, base)))
            val layers = style.getJSONArray("layers").let { a -> List(a.length()) { a.getJSONObject(it) } }
            assertEquals("unieke namen", layers.size, layers.map { it.getString("id") }.toSet().size)
            layers.forEach { l ->
                if (l.has("source")) assertTrue(style.getJSONObject("sources").has(l.getString("source")))
            }
            if (base != BaseMap.SATELLITE) assertTrue(layers.any { it.getString("id") == MapStyle.ABOVE_CONTOURS })
        }
    }

    @Test fun zoekresultaten() {
        val found = Search.parse("""[
            {"type":"STOP","name":"Gent-Sint-Pieters","lat":51.03612,"lon":3.710823,"country":"BE","zip":"9000","modes":["REGIONAL_RAIL","BUS"],
             "areas":[{"name":"België","adminLevel":2,"default":false},{"name":"Gent","adminLevel":8,"default":true},{"name":"Gent","adminLevel":9,"default":false}]},
            {"type":"ADDRESS","name":"Damrak","street":"Damrak","houseNumber":"1","lat":52.37,"lon":4.9,"country":"NL","areas":[{"name":"Amsterdam","adminLevel":8,"default":true}]},
            {"type":"PLACE","lat":0,"lon":0}]""")
        assertEquals(listOf(Place("Gent-Sint-Pieters", "Station, 9000 Gent", Point(51.03612, 3.710823)), Place("Damrak 1", "Amsterdam, Nederland", Point(52.37, 4.9))), found)
    }

    @Test fun bewaardePlekken() {
        val places = listOf(Place("Thuis; \"test\"", "", Point(51.0, 3.7), 12), Place("Werk", "Adres", Point(50.0, 4.0), 13))
        assertEquals(places, Store.decode(Store.encode(places)))
    }

    @Test fun eigenLagenBotsenNietMetDeStijl() {
        for (dark in listOf(true, false)) for (base in BaseMap.entries) {
            val o = org.json.JSONObject(MapStyle.json(Look(dark, base, Cycle.entries.toSet(), Ov.entries.toSet())))
            val ids = o.getJSONArray("layers").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("id") } }
            assertEquals("dubbele naam in de stijl", ids.size, ids.toSet().size)
            assertEquals(emptyList<String>(), MapControl.OWN.filter { it in ids || it in o.getJSONObject("sources").keys().asSequence() })
            assertTrue(MapStyle.FIRST_LABEL in ids && MapStyle.NODES in ids)
        }
    }

    @Test fun drukkeServerIsGeenInternetprobleem() {
        assertTrue(Net.busy(400, "operation killed by thread-priority-watchdog after 0 seconds")); assertTrue(Net.busy(503, "")); assertTrue(Net.busy(429, ""))
        assertFalse(Net.busy(400, "to-position not mapped in existing datafile"))
        assertFalse(Net.offline(BusyError("x"))); assertFalse(Net.offline(java.net.SocketTimeoutException()))
        assertTrue(Net.offline(java.io.IOException(java.net.UnknownHostException("brouter.de"))))
    }

    @Test fun geduldigOpnieuwProberen() = kotlinx.coroutines.runBlocking {
        var n = 0
        assertEquals("route", Net.patient(listOf(1, 1, 1)) { if (++n < 3) throw BusyError("druk"); "route" }); assertEquals(3, n)
        n = 0
        try { Net.patient(listOf(1, 1)) { n++; throw BusyError("druk") }; fail() } catch (_: BusyError) { }
        assertEquals("nooit eindeloos", 3, n); n = 0
        try { Net.patient(listOf(1, 1)) { n++; throw RouteError("geen weg") }; fail() } catch (_: RouteError) { }
        assertEquals("een duidelijk antwoord herhalen we niet", 1, n)
    }

    private fun visible(look: Look) = JSONObject(MapStyle.json(look)).getJSONArray("layers").let { a -> (0 until a.length()).map(a::getJSONObject) }
        .filter { it.optJSONObject("layout")?.optString("visibility") != "none" }.map { it.getString("id") }

    @Test fun elkOnderdeelApartTeSchakelen() {
        val none = Look(true, BaseMap.TOPO, emptySet(), emptySet(), emptySet())
        fun added(look: Look) = visible(look) - visible(none).toSet()
        assertEquals(listOf(MapStyle.CYCLE_PATHS), added(none.copy(cycle = setOf(Cycle.PATHS))))
        assertEquals(listOf("knoop-lijn", "knoop-punt", MapStyle.NODES), added(none.copy(cycle = setOf(Cycle.NODES))))
        assertEquals(listOf(Shade.ID), added(none.copy(relief = setOf(Relief.SHADE))))
        assertEquals(listOf(MapStyle.DEPTH), added(none.copy(depth = true)))
        for (o in Ov.LINES) added(none.copy(ov = setOf(o))).let { a ->
            assertFalse("haltes niet dubbel", "poi-halte" in visible(none.copy(ov = setOf(o))))
            assertTrue(o.name, a.size >= 4 && a.all { it.startsWith("net-${o.name}-") })
            assertTrue(MapStyle.stopImage(o) in a && "net-${o.name}-lijn" in a)
        }
        for (s in Venue.entries) none.copy(spots = setOf(s)).let { l -> assertEquals(listOf("poi-overig", "plek-${s.name}"), added(l)); assertFalse("zaken niet dubbel", "poi" in visible(l)) }
        assertTrue(Venue.entries.flatMap { it.kinds }.let { it.size == it.toSet().size })
        // De hoogtelijnen voegt de kaart zelf toe, maar volgen dezelfde regel.
        assertEquals(listOf(true, false), listOf(setOf(Relief.LINES), setOf(Relief.SHADE)).map { MapStyle.visible("hoogtelijn-groot", none.copy(relief = it)) })
        assertNull(MapStyle.visible("water", none))
        MapStyle.TAPPABLE.forEach { id -> assertTrue(id, id == "top" || id == "poi" || id == "poi-halte" || id in visible(Look(false, BaseMap.PLAIN, emptySet(), Ov.entries.toSet(), spots = Venue.entries.toSet()))) }
    }

    @Test fun zakenHerkennen() {
        for (soort in listOf("Restaurant", "Winkel, op 200 m", "Kapper", "Hotel", "Advocaat")) assertTrue(soort, Kinds.rated(soort))
        for (soort in listOf("Station", "Bushalte, lijn 5", "Stad", "Plek", "Adres", "", "Parking", "Velo-station, 3 fietsen, 2 vrije plaatsen")) assertFalse(soort, Kinds.rated(soort))
        assertEquals("Juwelier", Kinds.label(null, "jewelry", "shop")); assertEquals("onbekende winkel", "Winkel", Kinds.label(null, "iets_nieuws", "shop"))
    }

    @Test fun laagOnthoudtHaarOnderdelen() {
        val both = Pick(true, setOf(Cycle.NODES, Cycle.PATHS))
        assertEquals(Pick(true, setOf(Cycle.PATHS)), both.flip(Cycle.NODES))
        val off = both.flip(Cycle.NODES).flip(Cycle.PATHS)
        assertEquals("het laatste uitzetten zet de laag uit", emptySet<Cycle>(), off.shown); assertFalse(off.on)
        assertEquals("en weer aan geeft wat er stond", setOf(Cycle.PATHS), off.turn(true, Cycle.entries).shown)
        assertEquals("een lege laag toont alles", Cycle.entries.toSet(), Pick(false, emptySet<Cycle>()).turn(true, Cycle.entries).shown)
        assertEquals(setOf(Cycle.PATHS), both.turn(false, Cycle.entries).flip(Cycle.PATHS).shown)
    }

    @Test fun schaduwKomtUitHetNoordwesten() {
        assertEquals("vlak land blijft zoals het is", 0f, Shade.intensity(0f, 0f), 1e-4f)
        assertTrue("stijgt naar het zuidoosten: licht", Shade.intensity(.2f, .2f) > .03f)
        assertTrue("stijgt naar het noordwesten: schaduw", Shade.intensity(-.2f, -.2f) < -.3f)
        assertTrue("ook een zachte helling is te zien", Shade.intensity(-.02f, -.02f) < -.1f)
        for (dx in -30..30) for (dy in -30..30) assertTrue(Shade.intensity(dx / 10f, dy / 10f) in -.721f..(.261f))
    }

    @Test fun schaduwtegel() {
        // Een vlak dat 1 m per 10 m naar het noordwesten stijgt, geeft overal dezelfde schaduw, hoe ver je ook inzoomt.
        for (part in listOf(256, 128, 64)) {
            val n = part + 4
            val image = Shade.draw(FloatArray(n * n) { i -> -(i % n + i / n) * 2f }, part, 20.0)
            assertEquals(1, image.toSet().size)
            assertEquals(-Shade.intensity(-.1f, -.1f) * 255, (image[0] ushr 24).toFloat(), 1f)
            assertEquals("zwart", 0, image[0] and 0xFFFFFF)
        }
        assertEquals(0, Shade.draw(FloatArray(68 * 68) { 100f }, 64, 20.0).maxOf { it ushr 24 })
        assertEquals(24.0, Shade.metres(Geo.tiles(Box(51.05, 3.72, 51.05, 3.72), 12).single()), .5)
    }

    @Test fun schaduwSluitAanOverDeNaad() {
        fun h(x: Int, y: Int) = 40 * kotlin.math.sin(x / 9.0).toFloat() + 25 * kotlin.math.cos(y / 7.0).toFloat()
        fun tile(x0: Int) = Shade.draw(FloatArray(68 * 68) { h(x0 + it % 68 - 2, it / 68 - 2) }, 64, 20.0)
        fun signed(c: Int) = (c ushr 24) * if (c and 0xFFFFFF == 0) -1 else 1
        val left = tile(0); val right = tile(64)
        for (y in 0 until 256) {
            val step = signed(left[y * 256 + 255]) - signed(left[y * 256 + 254])
            assertEquals("rij $y", signed(left[y * 256 + 255]) + step.toFloat(), signed(right[y * 256]).toFloat(), 12f)
        }
    }

    @Test fun updatesHerkennen() {
        fun json(tag: String, body: String, pre: Boolean = false, file: String = "FamoMaps.apk", host: String = "https://github.com/thebrokebelgian/Famo-Maps/releases/download/x/") =
            org.json.JSONObject().put("tag_name", tag).put("body", body).put("prerelease", pre).put("assets", org.json.JSONArray().put(org.json.JSONObject().put("name", "ov.pmtiles")).put(org.json.JSONObject().put("name", file).put("size", 5L).put("digest", "sha256:" + "a".repeat(64)).put("browser_download_url", host + file))).toString()
        val r = Release.read(json("v1.10", "### Nieuw\r\n- **Knooppunten**: [lijst](https://x)\n\nSHA-256 van het certificaat: `1`"))!!
        assertEquals("1.10", r.name); assertNull(r.code); assertEquals("a".repeat(64), r.sha); assertEquals("Nieuw\n• Knooppunten: lijst", r.notes)
        assertTrue(r.newer("1.9", 99)); assertFalse(r.newer("1.10.0", 1)); assertFalse(r.newer("1.10.1", 1)); assertFalse(r.newer("2", 1))
        val t = Release.read(json("test", "Versie 1.2 (39).\n\nIets nieuws", true))!!
        assertTrue(t.test && t.newer("1.2", 38)); assertFalse(t.newer("1.2", 39)); assertEquals(39, t.code)
        assertNull("geen versie te lezen", Release.read(json("test", "Gebouwd uit main"))); assertNull("geen APK", Release.read(json("v2", "", file = "x.zip"))); assertNull("vreemd adres", Release.read(json("v2", "", host = "https://elders.be/")))
    }
}
