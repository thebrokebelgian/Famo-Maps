package be.thebrokebelgian.famomaps

import java.io.File
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class TrainTest {
    @Test fun treinVanGisteren() {
        // S32 Puurs-Essen vertrekt om 23.06 en rijdt door na middernacht.
        val start = Instant.parse("2027-01-01T22:06:00Z")
        assertFalse(Perrons.overnight(start, Instant.parse("2027-01-01T22:59:00Z"))); assertTrue(Perrons.overnight(start, Instant.parse("2027-01-01T23:12:00Z")))
        val b = Perrons.read("""{"arrivals":{"arrival":[{"time":"1798845300","delay":"120","canceled":"0","vehicle":"BE.NMBS.S3218689","vehicleinfo":{"shortname":"S32 18689","number":"18689","type":"S32"},"platform":"1","platforminfo":{"name":"1","normal":"1"}}]}}""")
        assertEquals("1", b.exact("18689", Instant.ofEpochSecond(1798845300))?.name); assertNull("de trein van morgen", b.exact("18689", Instant.ofEpochSecond(1798845300 + 86400)))
    }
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

    @Test fun groveLijnVanVer() {
        // Alle punten vallen samen: dan rijdt de trein recht van halte naar halte.
        val t = TrainFeed.read("""[{"trips":[{"tripId":"a","displayName":"RB"}],"mode":"REGIONAL_RAIL","from":{"name":"A","lat":49.60,"lon":6.13},"to":{"name":"B","lat":49.62,"lon":6.13},
            "departure":"2027-01-01T10:00:00Z","arrival":"2027-01-01T10:04:00Z","realTime":false,"polyline":"??"}]""", 2).single()
        val s = t.spot(at("2027-01-01T10:02:00Z"))!!
        assertEquals(49.61, s.at.lat, .001); assertEquals(0.0, s.bearing, 1.0); assertTrue(s.moving)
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

    @Test fun buitenlandseTreinOpBelgischBord() {
        val b = Perrons.read("""{"departures":{"departure":[{"time":"1798830000","delay":"60","canceled":"0","vehicle":"BE.NMBS.ICE313","vehicleinfo":{"shortname":"ICE 313","number":"313","type":"ICE"},"platform":"21","platforminfo":{"name":"21","normal":"1"}}]}}""")
        assertEquals("21", b.exact("313", Instant.ofEpochSecond(1798830060))!!.name); assertNull("ander uur", b.exact("313", Instant.ofEpochSecond(1798833600))); assertNull(b.exact("453", Instant.ofEpochSecond(1798830000)))
        assertEquals(listOf("8821006" to Point(51.2172, 4.421101)), Perrons.stations("""{"station":[{"id":"BE.NMBS.008821006","locationX":"4.421101","locationY":"51.2172"},{"id":"BE.NMBS.007015400","locationX":"-0.12","locationY":"51.53"}]}"""))
    }

    @Test fun nmbsLiveViaIrail() {
        val t = Train("x", "S53", TrainKind.LOCAL, null, "NMBS/SNCB", listOf(Stop("A", Point(51.0, 3.0), null, at("2027-01-01T10:00:00Z"), station = "8892007"), Stop("B", Point(51.0, 3.2), at("2027-01-01T10:10:00Z"), at("2027-01-01T10:11:00Z"), station = "8893120"),
            Stop("C", Point(51.0, 3.4), at("2027-01-01T10:22:00Z"), null, station = "8894508")), listOf(Point(51.0, 3.0), Point(51.0, 3.4)), false, number = "669")
        fun stop(id: String, a: Int, d: Int, p: String, gone: Int = 0) = """{"stationinfo":{"id":"BE.NMBS.00$id"},"arrivalDelay":"$a","departureDelay":"$d","platform":"$p","arrivalCanceled":"$gone","departureCanceled":"$gone"}"""
        val live = Perrons.ride(t, """{"stops":{"stop":[${stop("8892007", 0, 120, "4")},${stop("8893120", 300, 240, "?")},${stop("8894508", 360, 0, "2", 1)}]}}""")!!
        assertEquals(listOf(2, 5, 6), live.stops.map { it.delay }); assertEquals(listOf("4", null, "2"), live.stops.map { it.track })
        assertTrue("nooit weg voor je aankomt", live.stops[1].departure!! >= live.stops[1].arrival!!)
        assertTrue(live.live && live.cancelled && live.stops[2].skipped); assertEquals("669", live.number)
        assertNull("andere trein", Perrons.ride(t, """{"stops":{"stop":[${stop("8800000", 0, 0, "1")}]}}"""))
        assertEquals(7, t.late(420).stops[1].delay)
        // Op de kaart heet een S-trein enkel naar zijn lijn: dan telt ook het uur.
        val time = at("2027-01-01T10:10:00Z")
        val b = Perrons.read("""{"arrivals":{"arrival":[{"time":"${time.epochSecond}","delay":"180","canceled":"0","vehicle":"BE.NMBS.S53669","vehicleinfo":{"shortname":"S53 669","number":"669","type":"S53"},"platform":"2","platforminfo":{"name":"2","normal":"1"}}]}}""")
        assertEquals(180, b.onLine("S53", time)?.delay); assertNull(b.onLine("S53", time.plusSeconds(60))); assertNull(b.onLine("S51", time)); assertEquals(180, b.find("669", time)?.delay)
    }

    @Test fun goVoltaUitNederlandseOpenData() {
        val v = volta; val day = LocalDate.of(2027, 1, 7)
        val trip = TrainFeed.trip(file("govolta-rit.json"), "rit")
        assertEquals("GV 80", trip.line); assertEquals("GoVolta", trip.company)
        val before = v.on(day).first { it.line == "GV 80" }; v.today(before.id, trip)
        val t = v.find(before.id)!!
        fun Train.stop(n: String) = stops.first { it.name == n }
        assertFalse(t.fixed); assertEquals("8", t.stop("Haarlem").track)
        assertEquals("alle ingebouwde haltes blijven", before.stops.map { it.name }, t.stops.map { it.name })
        assertEquals("Arras staat niet in de open data", before.stop("Arras").arrival, t.stop("Arras").arrival)
        // Twaalf minuten te laat in Nederland, waarvan iRail er in Antwerpen nog zeven ziet.
        v.today(before.id, trip.copy(trip.stops.map { it.copy(arrival = it.arrival?.plusSeconds(720), departure = it.departure?.plusSeconds(720)) }, live = true))
        assertEquals(12, v.find(before.id)!!.stop("Arras").delay)
        v.live(before.id, mapOf("Antwerpen-Centraal" to Perron("4", false, 420)))
        val late = v.find(before.id)!!
        assertEquals(12, late.stop("Roosendaal").delay); assertEquals(7, late.stop("Antwerpen-Centraal").delay); assertEquals(7, late.stop("Paris Gare du Nord").delay); assertEquals("4", late.stop("Antwerpen-Centraal").track)
        // Een onmogelijke dienstregeling nemen we niet over.
        v.today(before.id, trip.copy(trip.stops.map { if (it.name == "Roosendaal") it.copy(arrival = it.arrival!!.minusSeconds(4 * 3600)) else it }))
        assertNull(v.find(before.id)!!.stop("Haarlem").track)
        // Een verouderde tijd in het buitenland ook niet.
        v.today(before.id, trip.copy(trip.stops.map { if (it.name == "Paris-Nord") it.copy(arrival = it.arrival!!.minusSeconds(1800), plannedArrival = it.plannedArrival!!.minusSeconds(1800)) else it }))
        assertEquals("8", v.find(before.id)!!.stop("Haarlem").track); assertEquals(before.stop("Paris Gare du Nord").plannedArrival, v.find(before.id)!!.stop("Paris Gare du Nord").plannedArrival)
        assertEquals("GV 80 en IC 80 blijven apart", 2, at("2027-01-01T10:05:00Z").let { now -> Train.unique(listOf(train("a", "GV 80"), train("20270101_10:00_be-sncb_9", "IC 80")).map { it to it.spot(now)!! }).size })
    }

    @Test fun sporenUitDeBordenAlsDeRitNietAntwoordt() {
        fun t(s: String) = Instant.parse("2027-01-02T$s:00Z")
        val ic = Train("x", "IC 2604", TrainKind.REGIONAL, "Leuven", "NMBS", listOf(Stop("Antwerpen-Centraal", Point(51.217, 4.421), null, t("03:49"), station = "8821006"), Stop("Mechelen", Point(51.017, 4.483), t("04:06"), t("04:08"), station = "8822004"),
            Stop("Leuven", Point(50.881, 4.716), t("04:34"), null, station = "8833001")), listOf(Point(51.217, 4.421), Point(50.881, 4.716)), false)
        assertNull("geen enkel bord kent hem", Perrons.fromBoards(ic, emptyMap()))
        val got = Perrons.fromBoards(ic, mapOf(0 to Perron("21", false), 1 to Perron("12", false, 180), 2 to Perron("?", false, 120)))!!
        assertEquals(listOf("21", "12", null), got.stops.map { it.track }); assertEquals(listOf(0, 3, 2), got.stops.map { it.delay }); assertTrue(got.live && !got.cancelled)
        assertEquals(t("04:09"), got.stops[1].arrival)
    }
}
