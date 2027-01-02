package be.thebrokebelgian.famomaps

import kotlin.math.cos
import org.junit.Assert.*
import org.junit.Test

class RouteTest {
    private val gent = Route.parse(RouteTest::class.java.getResource("/gent.json")!!.readText(), Flavour.BIKE_BALANCED)
    private val x = 111_195 * cos(Math.toRadians(51.0)); private val y = 111_195.0
    private fun at(e: Double, n: Double) = Point(51.0 + n / y, 3.7 + e / x)

    /** 500 m noord, links 300 m west, rechts 1000 m noord. */
    private fun simple(f: Flavour = Flavour.BIKE_BALANCED): Route {
        val p = listOf(at(0.0, 0.0), at(0.0, 500.0), at(-300.0, 500.0), at(-300.0, 1500.0))
        return Route(p, FloatArray(4), listOf(Turn(Side.LEFT, 500.0, 1, street = "Kraanlei"), Turn(Side.RIGHT, 800.0, 2), Turn(Side.ARRIVE, 1800.0, 3)), 0, 300, f, emptyMap(), 0, 0)
    }
    private class Ride(val guide: Guide) { var time = 0L; val said = ArrayList<Pair<Int, String>>() }
    private fun Ride.go(p: Point, speed: Float = 5f, accuracy: Float = 5f): Guide.Step {
        time += 1000
        return guide.update(p, accuracy, speed, time).also { s -> s.say?.let { said += s.progress.along.toInt() to it } }
    }

    @Test fun leestEchteRoute() {
        assertEquals(4471.0, gent.length, 25.0)
        assertEquals(907, gent.seconds)
        assertEquals(6, gent.ascent)
        assertEquals(Side.ARRIVE, gent.turns.last().side)
        assertTrue(gent.turns.none { it.at < 0 } && gent.turns.zipWithNext().all { (a, b) -> a.at <= b.at })
        assertEquals(4471.0, gent.ways.values.sum().toDouble(), 45.0)
        assertEquals(gent.seconds, gent.named(emptyMap()).seconds)
    }

    @Test fun wegsoorten() {
        fun kind(vararg t: Pair<String, String>) = Route.kind(mapOf(*t))
        assertEquals(WayKind.PATH, kind("highway" to "cycleway")); assertEquals(WayKind.TRAFFIC, kind("highway" to "primary_link"))
        assertEquals(WayKind.CALM, kind("highway" to "residential", "cyclestreet" to "yes")); assertEquals(WayKind.FERRY, kind("route" to "ferry"))
        assertTrue(Route.busy(mapOf("highway" to "secondary"))); assertFalse(Route.busy(mapOf("highway" to "secondary", "cycleway:right" to "track")))
        assertTrue(Route.unpaved(mapOf("highway" to "track"))); assertFalse(Route.unpaved(mapOf("highway" to "track", "surface" to "asphalt")))
    }

    @Test fun puntEnRichting() {
        val r = simple()
        assertEquals(1800.0, r.length, 5.0)
        assertEquals(0.0, r.bearingAt(100.0), .5); assertEquals(270.0, r.bearingAt(600.0), .5)
        assertEquals(0.0, Geo.metres(r.pointAt(250.0), at(0.0, 250.0)), 2.0)
        assertEquals(0.0, Geo.metres(r.pointAt(9999.0), r.points.last()), .01)
    }

    @Test fun volledigeRitZegtAllesPreciesEenKeer() {
        val ride = Ride(Guide(simple()))
        var m = 0.0
        while (m < 1800) { val s = ride.go(ride.guide.route.pointAt(m)); assertFalse(s.lost); m += 5 }
        ride.go(ride.guide.route.points.last())
        val words = ride.said.map { it.second }
        assertEquals(listOf("Over 500 meter links, Kraanlei.", "Over 100 meter links, Kraanlei.", "Links, Kraanlei.", "Over 100 meter rechts.", "Rechts.", "Volg de weg 1 kilometer.", "Over 200 meter ben je er.", "Je bent er."),
            words.map { it.replace("Over 150 meter ben", "Over 200 meter ben") })
        // De laatste aankondiging komt op tijd, niet op het kruispunt zelf.
        assertTrue(ride.said.first { it.second == "Links, Kraanlei." }.first in 465..475)
    }

    @Test fun snelleBochtenNaElkaarWordenSamengevoegd() {
        val p = listOf(at(0.0, 0.0), at(0.0, 300.0), at(-30.0, 300.0), at(-30.0, 900.0))
        val r = Route(p, FloatArray(4), listOf(Turn(Side.LEFT, 300.0, 1), Turn(Side.RIGHT, 330.0, 2, street = "Hoogstraat"), Turn(Side.ARRIVE, 930.0, 3)), 0, 300, Flavour.BIKE_BALANCED, emptyMap(), 0, 0)
        val ride = Ride(Guide(r))
        for (m in 0..320 step 5) ride.go(r.pointAt(m.toDouble()))
        assertTrue(ride.said.any { it.second == "Links, en dan rechts." })
    }

    @Test fun korteStukjesKrijgenMaarEenAankondiging() {
        val p = listOf(at(0.0, 0.0), at(0.0, 300.0), at(-50.0, 300.0), at(-50.0, 900.0))
        val r = Route(p, FloatArray(4), listOf(Turn(Side.LEFT, 300.0, 1), Turn(Side.RIGHT, 350.0, 2), Turn(Side.ARRIVE, 950.0, 3)), 0, 300, Flavour.BIKE_BALANCED, emptyMap(), 0, 0)
        val ride = Ride(Guide(r))
        for (m in 0..360 step 5) ride.go(r.pointAt(m.toDouble()))
        assertEquals(1, ride.said.count { it.second.startsWith("Rechts") }); assertTrue(ride.said.none { it.second.startsWith("Over") && "rechts" in it.second && "links" !in it.second })
    }

    @Test fun zelfdeStraatWordtNietHerhaald() {
        val r = simple().let { Route(it.points, it.heights, listOf(Turn(Side.LEFT, 500.0, 1), Turn(Side.KEEP_RIGHT, 800.0, 2), Turn(Side.ARRIVE, 1800.0, 3)), 0, 300, it.flavour, emptyMap(), 0, 0) }
        assertEquals(listOf("Veldstraat", null, null), r.named(mapOf(1 to "Veldstraat", 2 to "Veldstraat")).turns.map { it.street })
        assertEquals("Kouter", r.named(mapOf(1 to "Veldstraat", 2 to "Kouter")).turns[1].street)
    }

    @Test fun eenGpsSprongIsGeenOmweg() {
        val ride = Ride(Guide(simple()))
        for (m in 0..200 step 5) ride.go(at(0.0, m.toDouble()))
        assertFalse(ride.go(at(90.0, 205.0)).lost); assertFalse(ride.go(at(95.0, 210.0)).lost)
        assertFalse(ride.go(at(0.0, 215.0)).lost)
        assertEquals(215.0, ride.go(at(0.0, 215.0)).progress.along, 3.0)
    }

    @Test fun echtVanDeRouteVraagtEenNieuwe() {
        val ride = Ride(Guide(simple()))
        for (m in 0..200 step 5) ride.go(at(0.0, m.toDouble()))
        val lost = (1..8).map { ride.go(at(it * 15.0, 200.0)).lost }
        // Vanaf 30 meter ernaast telt het, na twee seconden is het zeker.
        assertFalse(lost.take(4).any { it }); assertTrue(lost[4])
    }

    @Test fun verkeerdeStraatInValtSnelOp() {
        val g = Guide(simple(Flavour.CAR_BEST)); var time = 0L
        fun go(p: Point, heading: Float) = g.update(p, 6f, 10f, 1000L.also { time += it }.let { time }, heading)
        for (m in 0..300 step 10) assertFalse(go(at(0.0, m.toDouble()), 0f).doubt)
        // Rechts afgeslagen waar de route rechtdoor gaat.
        assertFalse(go(at(10.0, 303.0), 80f).lost)
        go(at(20.0, 303.0), 90f).let { assertTrue("meteen beginnen rekenen", it.doubt); assertFalse(it.lost) }
        assertTrue("binnen twee seconden zeker", go(at(30.0, 303.0), 90f).lost)
        // Een bocht die de route zelf ook neemt, is geen vergissing.
        val h = Guide(simple(Flavour.CAR_BEST)); time = 0
        for (m in 0..490 step 10) h.update(at(0.0, m.toDouble()), 6f, 10f, (m * 100).toLong(), 0f)
        listOf(-8.0 to 498.0, -18.0 to 496.0, -28.0 to 502.0, -38.0 to 500.0).forEachIndexed { i, (e, n) -> assertFalse(h.update(at(e, n), 6f, 10f, 50_000L + i * 1000, 275f).doubt) }
    }

    @Test fun teVoetVerkeerdValtOokOp() {
        val g = Guide(simple(Flavour.FOOT_SHORT))
        for (m in 0..100) g.update(at(0.0, m * 1.5), 5f, 1.5f, m * 1000L, 2f)
        val lost = (1..20).first { g.update(at(it * 1.5, 150.0), 5f, 1.5f, 200_000L + it * 1000, 88f).lost }
        assertTrue("na $lost seconden", lost in 9..12)
        // Slingeren op het voetpad is geen vergissing.
        val h = Guide(simple(Flavour.FOOT_SHORT))
        for (m in 0..200) assertFalse(h.update(at(if (m % 20 < 10) 9.0 else -9.0, m * 1.5), 8f, 1.5f, m * 1000L, if (m % 2 == 0) 60f else 300f).lost)
    }

    @Test fun terugrijdenOpDeRouteIsOokFout() {
        val g = Guide(simple(Flavour.CAR_BEST))
        for (m in 0..300 step 10) g.update(at(0.0, m.toDouble()), 6f, 10f, m * 100L, 0f)
        assertTrue((1..10).any { g.update(at(0.0, 300.0 - it * 10), 6f, 10f, 30_000L + it * 1000, 180f).lost })
    }

    @Test fun groveWifiPositieVolstaatOmTeBeginnen() {
        val g = Guide(simple(), own = true)
        assertEquals("zonder positie toont het scherm al de eerste afslag", Side.LEFT, g.start().next.side)
        val s = g.update(at(150.0, 40.0), 180f, 0f, 1000)
        assertTrue(s.progress.onRoute); assertEquals("binnen de onzekerheid blijf je aan de start", 0.0, s.progress.along, .01); assertFalse(s.lost || s.doubt)
        repeat(20) { assertFalse(g.update(at(900.0, 40.0), 180f, 0f, 2000L + it * 1000).lost) }
        // Blijkt gps je ergens anders te zetten, dan komt er wel een nieuwe route.
        assertTrue((0..3).map { g.update(at(300.0, 40.0), 8f, 1f, 40_000L + it * 1000).lost }.last())
    }

    @Test fun stemBegintMeteenOokAlIsDePositieOnzeker() {
        fun say(f: Flavour, at: Double, accuracy: Float) = Guide(simple(f), own = true).update(at(0.0, at), accuracy, 0f, 0).say
        // Zonder eigen positie vertrekt de app van het begin van de route, met 150 meter onzekerheid.
        for (f in listOf(Flavour.BIKE_BALANCED, Flavour.CAR_BEST)) { assertEquals("Over 500 meter links, Kraanlei.", say(f, 0.0, 150f)); assertEquals("Over 500 meter links, Kraanlei.", say(f, 0.0, 8f)) }
        assertEquals("Volg de weg 500 meter.", say(Flavour.FOOT_SHORT, 0.0, 400f))
        val g = Guide(simple(), own = true)
        g.update(at(0.0, 0.0), 150f, 0f, 0); repeat(10) { assertNull("geen herhaling", g.update(at(5.0, 3.0), 150f, 0f, it * 1000L).say) }
        // Met wifi alleen hoor je de afslagen ook. Blijkt gps je nog voor de bocht te zetten, dan komt ze opnieuw.
        assertEquals("Over 100 meter links, Kraanlei.", g.update(at(0.0, 390.0), 80f, 4f, 60_000).say)
        assertEquals("Links, Kraanlei.", g.update(at(0.0, 480.0), 80f, 4f, 80_000).say)
        assertEquals("Over 100 meter links, Kraanlei.", g.update(at(0.0, 395.0), 6f, 4f, 81_000).say)
        assertEquals("Links, Kraanlei.", g.update(at(0.0, 475.0), 6f, 4f, 90_000).say)
        // Zat de gok goed, dan hoor je niets dubbel.
        val h = Guide(simple(), own = true); h.update(at(0.0, 0.0), 150f, 0f, 0); h.update(at(0.0, 490.0), 70f, 4f, 50_000)
        assertNull(h.update(at(0.0, 492.0), 6f, 4f, 51_000).say)
    }

    @Test fun besteMetingWint() {
        val gps = Fix(2, 8f, 10_000)
        assertFalse("wifi vlak na gps", Fix(0, 30f, 10_500).beats(gps)); assertTrue("gps zweeg te lang", Fix(0, 30f, 15_000).beats(gps))
        assertTrue(Fix(2, 10f, 11_000).beats(gps)); assertTrue("gps na wifi", Fix(2, 20f, 10_100).beats(Fix(0, 15f, 10_000))); assertTrue("slechte gps binnenshuis", Fix(1, 20f, 10_100).beats(Fix(2, 90f, 10_000)))
        assertTrue(Fix(0, 900f, 0).beats(null))
    }

    @Test fun straatnamenHerhalenNiets() {
        val g = Guide(simple()); var said = 0
        for (m in 0..480 step 5) if (g.update(at(0.0, m.toDouble()), 5f, 5f, m * 200L).say != null) said++
        val n = g.named(simple())
        assertEquals(3, said); assertNull(n.update(at(0.0, 481.0), 5f, 5f, 100_000).say)
    }

    @Test fun wieNietOpDeRouteBegintKrijgtGeenHerberekening() {
        val ride = Ride(Guide(simple()))
        repeat(10) { assertFalse(ride.go(at(200.0, -50.0)).lost) }
        assertEquals(listOf("Ga naar de route."), ride.said.map { it.second })
    }

    @Test fun heenEnTerugOverDezelfdeWeg() {
        // Zelfde straat heen en terug: de positie mag niet naar het andere rijvak springen.
        val p = listOf(at(0.0, 0.0), at(0.0, 1000.0), at(2.0, 1000.0), at(2.0, 0.0))
        val r = Route(p, FloatArray(4), listOf(Turn(Side.AROUND, 1000.0, 1), Turn(Side.ARRIVE, 2002.0, 3)), 0, 300, Flavour.FOOT_PATHS, emptyMap(), 0, 0)
        val ride = Ride(Guide(r))
        for (m in 0..700 step 4) assertEquals(m.toDouble(), ride.go(at(1.2, m.toDouble()), 1.4f).progress.along, 6.0)
        for (m in 704..1996 step 4) ride.go(r.pointAt(m.toDouble()), 1.4f)
        assertTrue(ride.said.last().second == "Je bent er.")
    }

    @Test fun afstandenInWoorden() {
        assertEquals("10 meter", Guide.metres(3.0)); assertEquals("40 meter", Guide.metres(42.0)); assertEquals("250 meter", Guide.metres(262.0))
        assertEquals("1 kilometer", Guide.metres(980.0)); assertEquals("2,3 kilometer", Guide.metres(2312.0))
        assertEquals("Op het rondpunt de 2e afslag, Kouter", Turn(Side.ROUNDABOUT, 0.0, 0, 2, "Kouter").text())
    }

    @Test fun straatnamenUitEchteTegel() {
        val tile = RouteTest::class.java.getResource("/gent-14-8361-5481.pbf")!!.readBytes()
        val lines = VectorTile.lines(tile, "transportation_name")
        assertTrue("genoeg straten: ${lines.size}", lines.size > 100)
        assertTrue(listOf("Graslei", "Veldstraat", "Korenmarkt").all { n -> lines.any { it.name == n } })
        // Midden op de Veldstraat, die ongeveer noord-zuid loopt.
        val l = lines.filter { it.name == "Veldstraat" }.maxBy { it.points.size }
        val k = l.points.size / 4 * 2
        val a = Point(Geo.lat(5481.0 + l.points[k - 1], 14), Geo.lon(8361.0 + l.points[k - 2], 14)); val b = Point(Geo.lat(5481.0 + l.points[k + 1], 14), Geo.lon(8361.0 + l.points[k], 14))
        val names = StreetNames { if (it == TileId(14, 8361, 5481)) tile else throw java.io.IOException() }
        assertEquals("Veldstraat", names.find(a, Geo.bearing(a, b)))
        assertNotEquals("Veldstraat", names.find(a, Geo.bearing(a, b) + 90))
        assertNull(names.find(Point(50.0, 4.0), 0.0))
    }

    @Test fun enkelVlaamsTelt() {
        val l = java.util.Locale("nl", "BE")
        assertTrue(Speaker.belgian(l)); assertTrue(Speaker.belgian(java.util.Locale("nld", "BEL")))
        assertFalse(Speaker.belgian(java.util.Locale("nl", "NL"))); assertFalse(Speaker.belgian(java.util.Locale("fr", "BE"))); assertFalse(Speaker.belgian(java.util.Locale("nl")))
    }
}
