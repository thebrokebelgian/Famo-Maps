package be.thebrokebelgian.famomaps

import java.time.Instant
import java.util.zip.GZIPInputStream
import org.junit.Assert.*
import org.junit.Test

class JamTest {
    private fun file(n: String) = JamTest::class.java.getResourceAsStream("/$n")!!
    private val now = Instant.parse("2027-01-02T09:20:00Z")
    private fun crc(s: String) = java.util.zip.CRC32().apply { update(s.toByteArray()) }.value.toInt()
    /** Snelweg recht naar het noorden, 100 km/u. */
    private fun road(km: Int, lon: Double = 5.0, seconds: Int = km * 36, flavour: Flavour = Flavour.CAR_BEST) = (0..km * 10).map { Point(52.0 + it * 100 / 111_195.0, lon) }.let { p ->
        Route(p, FloatArray(p.size), listOf(Turn(Side.ARRIVE, km * 1000.0, p.size - 1)), 0, seconds, flavour, emptyMap(), 0, 0).paced(listOf(Pace(0.0, km * 1000.0, seconds.toDouble(), true)), "A2").along(setOf("A2")) }

    @Test fun nederlandseSnelheden() {
        val s = Traffic.dutchSpeeds(GZIPInputStream(file("ndw-snelheid.xml.gz")), now)
        val wanted = mapOf("GAD02_Amstd_31_0" to 48.0, "GAD02_Amstd_33_0" to 61.62, "GAD02_Amstd_33_2" to 51.0, "GAD02_Amstd_34_0" to 74.91, "GAD02_Amstd_34_2" to 64.0, "GEO0B_MONI_043" to 74.19)
        assertEquals("punten zonder voertuigen tellen niet", wanted.size, s.size)
        wanted.forEach { (id, v) -> assertEquals(id, v, s.getValue(crc(id)).speed, .01) }
        assertTrue("een uur oud is geen live verkeer", Traffic.dutchSpeeds(GZIPInputStream(file("ndw-snelheid.xml.gz")), now.plusSeconds(3600)).isEmpty())
    }

    @Test fun nederlandseMeetpunten() {
        val all = java.io.File("src/main/assets/meetnl.bin").inputStream().use(Traffic::dutchSites)
        assertTrue("${all.size}", all.size > 15_000)
        val a = all.first { it.ids[0] == crc("GAD02_Amstd_31_0") }; assertEquals(300.0, a.course, .01); assertTrue(Geo.metres(a.at, Point(52.379673, 4.901155)) < 3)
        assertTrue(all.count { Traffic.dutch(it.at) } > all.size * .995)
    }

    @Test fun nederlandZonderVlaanderen() {
        for ((n, p) in listOf("Antwerpen" to Point(51.22, 4.40), "Brasschaat" to Point(51.29, 4.49), "Turnhout" to Point(51.32, 4.94), "Genk" to Point(50.97, 5.50), "Luik" to Point(50.63, 5.57), "Brugge" to Point(51.21, 3.22), "Aken" to Point(50.77, 6.10))) assertFalse(n, Traffic.dutch(p))
        for ((n, p) in listOf("Breda" to Point(51.59, 4.78), "Maastricht" to Point(50.85, 5.70), "Terneuzen" to Point(51.33, 3.83), "Groningen" to Point(53.22, 6.57), "Venlo" to Point(51.37, 6.15), "Amsterdam" to Point(52.37, 4.90))) assertTrue(n, Traffic.dutch(p))
    }

    @Test fun nederlandseMeldingen() {
        val all = Traffic.reports(GZIPInputStream(file("ndw-beeld.xml.gz")), now, dutch = true)
        assertTrue("een verwachte file van maanden is geen file", all.none { it.kind == Hazard.BLOCKED || it.kind == Hazard.QUEUE })
        assertTrue(all.any { it.kind == Hazard.ACCIDENT }); assertTrue(all.flatMap { it.lines.flatten() }.all { it.lat in 50.0..54.0 && it.lon in 3.0..7.5 })
    }

    @Test fun werkOpEnkeleNachten() {
        fun closed(at: String) = Traffic.reports("""<a><situationRecord xsi:type="sit:RoadOrCarriagewayOrLaneManagement" xmlns:xsi="x"><validityStatus>definedByValidityTimeSpec</validityStatus><overallStartTime>2027-01-01T00:00:00Z</overallStartTime>
            <validPeriod><startOfPeriod>2027-01-01T21:00:00Z</startOfPeriod><endOfPeriod>2027-01-02T04:00:00Z</endOfPeriod></validPeriod><validPeriod><startOfPeriod>2027-01-02T21:00:00Z</startOfPeriod><endOfPeriod>2027-01-03T04:00:00Z</endOfPeriod></validPeriod>
            <posList>52.0 5.0 52.01 5.0</posList><roadOrCarriagewayOrLaneManagementType>roadClosed</roadOrCarriagewayOrLaneManagementType></situationRecord></a>""".byteInputStream(), Instant.parse(at)).size
        assertEquals(1, closed("2027-01-02T02:00:00Z")); assertEquals("overdag open", 0, closed("2027-01-02T12:00:00Z")); assertEquals(1, closed("2027-01-02T23:00:00Z"))
    }

    @Test fun duitseFiles() {
        val q = Traffic.queues(file("autobahn.json").reader().readText())
        assertEquals(listOf(480, 660), q.map { it.delay }); assertEquals(10, q[0].speed); assertTrue(Geo.metres(q[0].line[0], Point(51.2691, 6.7382)) < 20)
        // Helemaal op je weg telt ze volledig, in de andere richting niet.
        val line = (20..40).map { Point(52.0 + it * 100 / 111_195.0, 5.0) }; val r = road(10)
        val s = Traffic.on(r, emptyList(), emptyMap(), emptyList(), now, listOf(Traffic.Queue(line, 10, 480)))
        assertEquals(480.0, s.delay().toDouble(), 15.0); assertEquals(2000.0, s.jams.single().from, 60.0)
        assertTrue(Traffic.on(r, emptyList(), emptyMap(), emptyList(), now, listOf(Traffic.Queue(line.reversed(), 10, 480))).jams.isEmpty())
        val json = """{"closure":[{"display_type":"CLOSURE","isBlocked":"true","future":false,"geometry":"{'type': 'LineString', 'coordinates': [[5.0, 52.0], [5.0, 52.01]]}"},{"display_type":"CLOSURE_ENTRY_EXIT","isBlocked":"true","future":false,"geometry":"[[5.0, 52.0], [5.0, 52.01]]"},{"display_type":"CLOSURE","isBlocked":"true","future":true,"geometry":"[[5.0, 52.0], [5.0, 52.01]]"}]}"""
        assertEquals("enkel de rijbaan zelf, en enkel nu", 1, Traffic.shut(json).size)
    }

    @Test fun rondDeFile() {
        val r = road(40); val s = RoadState(listOf(Jam(5000.0, 5400.0, 60, 40), Jam(10_000.0, 14_000.0, 15, 800), Jam(39_500.0, 40_000.0, 10, 150)), emptyList(), 0.0)
        val p = Jams.dodge(r, s, 0.0)
        assertTrue(p.isNotEmpty() && p.all { x -> Traffic.Track(r).find(x, 5.0)!!.first in 9_999.0..39_701.0 })
        assertTrue("kleine hinder mijden we niet", p.none { Traffic.Track(r).find(it, 5.0)!!.first < 9_000 })
        assertTrue("wat voorbij is ook niet", Jams.dodge(r, s, 13_900.0).all { Traffic.Track(r).find(it, 5.0)!!.first > 14_000 })
        val detour = road(40, 5.1, 40 * 36 + 300)
        assertSame("vijf minuten om is beter dan dertien minuten file", detour, Jams.rank(listOf(r to s, detour to null))[0].first)
        val far = road(40, 5.2, 40 * 36 + 2000); assertSame("een halfuur om niet", r, Jams.rank(listOf(far to null, r to s))[0].first)
        assertEquals("dezelfde weg maar één keer", 2, Jams.rank(listOf(r to s, road(40) to s, detour to null)).size)
    }

    @Test fun voorstelEnkelAlsJeErNogOpKan() {
        val old = road(40); val new = road(40, 5.1); val goal = Place("x", "", new.points.last())
        fun take(at: Point): Boolean { Nav.state = NavState(old, goal, at = at, offer = Offer(new, null, 300, 0)); return Nav.take() }
        assertTrue(take(new.points[3])); assertSame(new, Nav.state!!.route)
        assertFalse("de splitsing is voorbij", take(old.points[200])); assertSame(old, Nav.state!!.route); assertNull(Nav.state!!.offer); Nav.state = null
    }
}
