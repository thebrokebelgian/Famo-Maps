package be.thebrokebelgian.famomaps

import java.io.File
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class TrainTest {
    private fun file(n: String) = TrainTest::class.java.getResource("/$n")!!.readText()
    private val volta get() = GoVolta(File("src/main/assets/govolta.json").readText())
    private fun at(s: String) = Instant.parse(s)

    @Test fun optrekkenRijdenRemmen() {
        assertEquals(0.0, Train.run(0.0, 600.0, 15_000.0).first, .01)
        assertEquals(15_000.0, Train.run(600.0, 600.0, 15_000.0).first, .01)
        assertEquals(7_500.0, Train.run(300.0, 600.0, 15_000.0).first, 1.0)
        // Altijd vooruit, nooit sneller dan nodig, en ook als er te weinig tijd is.
        for (total in listOf(100.0, 600.0)) { var last = -1.0; for (t in 0..total.toInt()) { val m = Train.run(t.toDouble(), total, 15_000.0).first; assertTrue(m >= last && m <= 15_000.0); last = m } }
        assertTrue(Train.run(300.0, 600.0, 15_000.0).second * 3.6 in 90.0..130.0)
    }

    private fun train(id: String, line: String, live: Boolean = false, dy: Double = 0.0) = Train(id, line, TrainKind.REGIONAL, null, null, listOf(
        Stop("A", Point(51.0 + dy, 3.0), null, at("2027-01-01T10:00:00Z")), Stop("B", Point(51.0 + dy, 3.2), at("2027-01-01T10:10:00Z"), at("2027-01-01T10:12:00Z")), Stop("C", Point(51.0 + dy, 3.4), at("2027-01-01T10:22:00Z"), null)),
        listOf(Point(51.0 + dy, 3.0), Point(51.0 + dy, 3.1), Point(51.0 + dy, 3.3), Point(51.0 + dy, 3.4)), live)

    @Test fun plaatsVolgensDeTijd() {
        val t = train("x", "IC 1")
        assertNull(t.spot(at("2027-01-01T09:45:00Z"))); assertNull(t.spot(at("2027-01-01T10:30:00Z")))
        t.spot(at("2027-01-01T09:55:00Z"))!!.let { assertFalse(it.moving); assertEquals(3.0, it.at.lon, 1e-6); assertEquals(1, it.next) }
        t.spot(at("2027-01-01T10:05:00Z"))!!.let { assertTrue(it.moving); assertEquals(3.1, it.at.lon, 1e-3); assertEquals(90.0, it.bearing, 1.0); assertEquals(1, it.next) }
        t.spot(at("2027-01-01T10:11:00Z"))!!.let { assertFalse(it.moving); assertEquals(3.2, it.at.lon, 1e-4); assertEquals(2, it.next) }
        assertEquals(3.4, t.spot(at("2027-01-01T10:22:20Z"))!!.at.lon, 1e-6)
    }

    @Test fun kopmakenGeeftDeEersteDoortocht() {
        // Naar een kopstation en over hetzelfde spoor terug.
        val t = Train("k", "IC 2", TrainKind.REGIONAL, null, null, listOf(Stop("A", Point(51.0, 3.0), null, at("2027-01-01T10:00:00Z")), Stop("M", Point(51.0, 3.1), at("2027-01-01T10:05:00Z"), at("2027-01-01T10:06:00Z")),
            Stop("Kop", Point(51.0, 3.2), at("2027-01-01T10:10:00Z"), at("2027-01-01T10:15:00Z")), Stop("Z", Point(51.1, 3.1), at("2027-01-01T10:30:00Z"), null)),
            listOf(Point(51.0, 3.0), Point(51.0, 3.2), Point(51.0, 3.1), Point(51.1, 3.1)), false)
        assertEquals(7000.0, t.mark(1), 60.0); assertEquals(14_000.0, t.mark(2), 60.0)
    }

    @Test fun dubbeleTreinenEenKeer() {
        val now = at("2027-01-01T10:05:00Z")
        fun n(vararg t: Train) = Train.unique(t.map { it to it.spot(now)!! }).map { it.first.id }
        assertEquals(listOf("20270101_10:00_de-DELFI_1"), n(train("20270101_10:00_be-sncb_9", "ICE 313"), train("20270101_10:00_de-DELFI_1", "ICE 313", live = true)))
        assertEquals("zelfde lijnnummer, zelfde bron", 2, n(train("20270101_10:00_de-DELFI_1", "S 11"), train("20270101_10:01_de-DELFI_2", "S 11")).size)
        assertEquals("ver uit elkaar", 2, n(train("20270101_10:00_be-sncb_9", "IC 313"), train("20270101_10:00_de-DELFI_1", "ICE 313", dy = .5)).size)
    }

    @Test fun leestKaartVanTransitous() {
        val all = TrainFeed.read(file("treinen.json"), 3)
        assertTrue(all.size > 15); assertTrue("geen autocars", all.none { "Bus" in it.line })
        val now = at("2026-12-31T18:40:00Z")
        all.forEach { t -> assertTrue(t.stops.size >= 2 && t.path.size >= 2); t.spot(t.start.plusSeconds(60))?.let { s -> assertTrue("${t.line} ligt op zijn lijn", t.path.minOf { p -> Geo.metres(p, s.at) } < 20_000) } }
        assertTrue(all.any { it.line.startsWith("IC ") })
        val u = TrainFeed.areaUrl(Box(50.0, 3.0, 51.0, 4.0), true, 3, now)
        assertEquals("50.0000,4.0000", u.queryParameter("min")); assertEquals("51.0000,3.0000", u.queryParameter("max")); assertEquals("6", u.queryParameter("zoom"))
    }

    @Test fun goVoltaIngebouwd() {
        val v = volta
        assertTrue("dinsdag rijdt niets", v.on(LocalDate.of(2027, 1, 5)).isEmpty()); assertEquals(4, v.on(LocalDate.of(2027, 1, 7)).size); assertTrue(v.on(LocalDate.of(2027, 1, 1)).isEmpty())
        assertTrue("na maart weten we het niet", v.on(LocalDate.of(2027, 4, 5)).isEmpty())
        val t = v.on(LocalDate.of(2027, 1, 8)).first { it.line == "GV 80" }
        // Elke halte ligt op het spoor, in de juiste volgorde.
        t.stops.indices.drop(1).forEach { assertTrue(t.stops[it].name, t.mark(it) > t.mark(it - 1) + 8000) }
        fun near(time: String, p: Point) = Geo.metres(t.spot(at(time))!!.at, p)
        assertTrue(near("2027-01-08T10:37:00Z", Point(51.0357, 3.7105)) < 400) // 11:37 in Gent
        assertTrue(near("2027-01-08T09:35:00Z", Point(51.2172, 4.4211)) < 400) // 10:35 in Antwerpen
        assertEquals("Paris Gare du Nord", t.towards)
        // Nooit sneller dan mogelijk: anders klopt een stuk van het traject niet.
        v.on(LocalDate.of(2027, 1, 8)).forEach { x -> var s = x.start; while (s < x.end) { x.spot(s)!!.let { assertTrue("${x.line} ${x.stops[it.next].name}: ${it.speed}", it.speed < 210) }; s = s.plusSeconds(60) } }
        assertEquals(listOf("GV 327", "GV 80", "GV 328", "GV 83"), v.coming(at("2027-01-04T23:30:00Z")).map { it.line })
    }

    @Test fun goVoltaLiveUitBelgischeStations() {
        val board = Perrons.read("""{"departures":{"departure":[
            {"time":"1798886520","delay":"600","canceled":"0","vehicle":"BE.NMBS.GV80","vehicleinfo":{"shortname":"GV 80","number":"80","type":"GV"},"platform":"5","platforminfo":{"name":"5","normal":"1"}},
            {"time":"1798886520","delay":"0","canceled":"0","vehicle":"BE.NMBS.IC80","vehicleinfo":{"shortname":"IC 80","number":"80","type":"IC"},"platform":"9","platforminfo":{"name":"9","normal":"1"}}]}}""")
        assertEquals(Perron("5", false, 600), board.goVolta["80"])
        val v = volta; val day = LocalDate.of(2027, 1, 2)
        val before = v.on(day).first { it.line == "GV 80" }
        v.live(before.id, mapOf("Gent-Sint-Pieters" to board.goVolta.getValue("80")))
        val t = v.find(before.id)!!
        assertTrue(t.live && !t.cancelled)
        val gent = t.stops.indexOfFirst { it.name == "Gent-Sint-Pieters" }
        assertEquals("5", t.stops[gent].track); assertEquals(10, t.stops[gent].delay)
        assertEquals("ook erna", 10, t.stops.last().delay); assertEquals("niet ervoor", 0, t.stops[gent - 1].delay)
        // Een volgende bevraging zonder nieuws wist niets uit.
        v.live(before.id, emptyMap()); assertEquals(10, v.find(before.id)!!.stops.last().delay)
        assertFalse("andere dagen ongemoeid", v.on(day.plusDays(1)).first { it.line == "GV 80" }.live)
    }

    @Test fun goVoltaVanDeWebsite() {
        val v = volta; val day = LocalDate.of(2027, 1, 8)
        v.take(day, file("govolta-8jan.html"))
        val t = v.on(day).first { it.line == "GV 80" }
        assertFalse(t.fixed); assertEquals("08:35", t.stops.first { it.name == "Den Haag HS" }.arrival!!.atZone(GoVolta.ZONE).toLocalTime().toString())
        // Op een dag zonder trein toont de site de volgende rijdag: die tijden mogen we niet voor vandaag nemen.
        val none = LocalDate.of(2027, 1, 5)
        assertTrue(GoVolta.read(file("govolta-5jan.html"), none)!!.values.all { it.isEmpty() })
        assertNull(GoVolta.read("<html>nieuwe opmaak</html>", day))
        v.take(day, "<html>nieuwe opmaak</html>"); assertEquals(4, v.on(day).size)
    }
}
