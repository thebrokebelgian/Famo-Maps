package be.thebrokebelgian.famomaps

import kotlin.math.hypot
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FamoTest {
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
        for (dark in listOf(true, false)) for (base in BaseMap.entries) for (rail in RailMode.entries + null) {
            val style = JSONObject(MapStyle.json(dark, base, rail))
            val layers = style.getJSONArray("layers").let { a -> List(a.length()) { a.getJSONObject(it) } }
            assertEquals("unieke namen", layers.size, layers.map { it.getString("id") }.toSet().size)
            layers.forEach { l ->
                if (l.has("source")) assertTrue(style.getJSONObject("sources").has(l.getString("source")))
                val visible = l.optJSONObject("layout")?.optString("visibility") != "none"
                if (l.getString("id").startsWith(MapStyle.RAIL_PREFIX)) assertEquals(l.getString("id"), MapStyle.railVisible(l.getString("id"), rail), visible)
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

    @Test fun spoorpunten() {
        val rail = Search.facilities("""[{"name":"Gent-Sint-Pieters","localized_name":"Gent-Sint-Pieters","feature":"station","railway_ref":"FGSP","latitude":3.7103,"longitude":51.0355}]""")
        assertEquals(listOf(Place("Gent-Sint-Pieters", "Station, FGSP", Point(51.0355, 3.7103))), rail)
        assertEquals(1, Search.merge(listOf(Place("gent-sint-pieters", "Halte", Point(51.0361, 3.7108))), rail).size)
    }

    @Test fun bewaardePlekken() {
        val places = listOf(Place("Thuis; \"test\"", "", Point(51.0, 3.7), 12), Place("Werk", "Adres", Point(50.0, 4.0), 13))
        assertEquals(places, Store.decode(Store.encode(places)))
    }

    @Test fun eigenLagenBotsenNietMetDeStijl() {
        for (dark in listOf(true, false)) for (base in BaseMap.entries) {
            val o = org.json.JSONObject(MapStyle.json(dark, base, RailMode.INFRA, true))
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

    @Test fun fietspadenUitTeZetten() {
        fun shown(paths: Boolean) = org.json.JSONObject(MapStyle.json(false, BaseMap.PLAIN, null, false, paths)).getJSONArray("layers").let { a -> (0 until a.length()).map(a::getJSONObject).single { it.getString("id") == MapStyle.CYCLE_PATHS } }
            .getJSONObject("layout").optString("visibility", "visible")
        assertEquals("visible", shown(true)); assertEquals("none", shown(false))
    }
}
