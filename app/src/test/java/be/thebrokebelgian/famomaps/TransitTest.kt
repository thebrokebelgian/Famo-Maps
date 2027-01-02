package be.thebrokebelgian.famomaps

import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TransitTest {
    private fun file(n: String) = TransitTest::class.java.getResource("/$n")!!.readText()

    @Test fun leestEchteReis() {
        val page = Transit.page(file("reis.json"))
        assertEquals(2, page.list.size); assertNotNull(page.later)
        val j = page.list[0]
        assertTrue(j.rides.isNotEmpty() && j.rides.last().ride == Ride.TRAIN)
        assertTrue("Nederlandse namen", j.legs.any { "Antwerpen-Centraal" in it.to.name } && j.legs.none { "Anvers" in it.to.name || it.from.name.startsWith("Gand-") })
        assertEquals(j.minutes, java.time.Duration.between(j.start, j.end).toMinutes().toInt())
        // De lijn begint en eindigt aan de haltes zelf.
        val t = j.rides.last()
        assertTrue(Geo.metres(t.path.first(), t.from.at) < 300 && Geo.metres(t.path.last(), t.to.at) < 300)
        assertNull(j.missed)
        j.legs.zipWithNext().forEach { (a, b) -> assertTrue(a.to.time!! <= b.from.time!!) }
    }

    @Test fun leestVertrektijden() {
        val d = Transit.departures(file("vertrek.json"))
        assertTrue(d.size >= 8); assertEquals(d.map { it.halt.time }, d.map { it.halt.time }.sortedBy { it })
        assertTrue(d.any { it.ride == Ride.TRAIN } && d.any { it.ride == Ride.TRAM || it.ride == Ride.BUS })
        assertTrue("perron niet dubbel", d.none { it.halt.track != null && it.halt.name.endsWith("perron ${it.halt.track}") })
    }

    @Test fun dezelfdeTreinUitTweeBronnen() {
        fun at(line: String, to: String, time: String, live: Boolean, track: String? = null, trip: String = "$line$to$time") = """{"mode":"REGIONAL_RAIL","displayName":"$line","headsign":"$to","realTime":$live,"tripId":"$trip","place":{"name":"Bad Bentheim","lat":52.3,"lon":7.15,"departure":"2027-01-01T$time:00Z","scheduledDeparture":"2027-01-01T$time:00Z"${track?.let { ""","track":"$it"""" }.orEmpty()}}}"""
        fun seen(vararg t: String) = Transit.departures("""{"stopTimes":[${t.joinToString(",")}]}""").map { Triple(it.towards, it.live, it.halt.track) }
        assertEquals(listOf(Triple("Coevorden Station NS", true, "3")), seen(at("RB56", "Coevorden Station NS", "17:09", true), at("RB56", "Coevorden", "17:09", false, "3")))
        assertEquals(1, seen(at("ICE 141", "S Südkreuz Bhf (Berlin)", "17:12", true, "1"), at("ICE 141", "Berlin Südkreuz", "17:12", true, "1")).size)
        assertEquals(1, seen(at("ICE", "Amsterdam Centraal", "16:51", true, "2"), at("ICE", "Amsterdam Centraal", "16:51", true, "2", "x")).size)
        assertEquals("twee richtingen blijven staan", 2, seen(at("RB61", "Hengelo", "17:14", true), at("RB61", "Bielefeld Hbf", "17:14", true)).size)
        assertEquals("een andere trein ook", 2, seen(at("RB61", "Hengelo", "17:14", true), at("RB61", "Hengelo", "18:14", true)).size)
        assertEquals("zelfde soort eindpunt is niet genoeg", 2, seen(at("RE1", "Köln Hbf", "17:14", true), at("RE1", "Aachen Hbf", "17:14", true)).size)
    }

    @Test fun enkelDeHalteZelf() {
        // Melkmarkt: enkel lijn 11. Tram 4 en 7 stoppen om de hoek, aan andere haltes.
        fun at(stop: String, line: String, lat: Double) = """{"mode":"TRAM","displayName":"$line","headsign":"x","place":{"name":"$stop","lat":$lat,"lon":4.402,"departure":"2027-01-01T15:20:00Z"}}"""
        val all = Transit.departures("""{"stopTimes":[${at("Antwerpen Melkmarkt", "11", 51.2200)},${at("Antwerpen Groenplaats perron 2", "4", 51.2190)},${at("Antwerpen Meirbrug", "7", 51.2185)}]}""")
        val here = Point(51.2200, 4.402)
        assertEquals(listOf("11"), Transit.only(all, "Melkmarkt", here).map { it.line })
        assertEquals("naam niet gekend: de dichtste halte", listOf("11"), Transit.only(all, "Iets Anders", here).map { it.line })
        assertEquals(emptyList<Departure>(), Transit.only(emptyList(), "Melkmarkt", here))
        for ((a, b) in listOf("Gent Korenmarkt perron 3" to "Korenmarkt", "Gent Sint-Pietersstation perron 7" to "Gent-Sint-Pieters-Station", "Brugge St.-Jan" to "Sint-Jan", "Liège Théâtre" to "Theatre")) assertTrue("$a = $b", Transit.sameStop(a, b))
        for ((a, b) in listOf("Antwerpen Melkmarkt" to "Markt", "Antwerpen Groenplaats" to "Melkmarkt", "Antwerpen Melkmarkt" to "Antwerpen Meirbrug")) assertFalse("$a niet $b", Transit.sameStop(a, b))
    }

    private fun leg(mode: String, from: String, to: String, planned: String = from, extra: String = "") = """{"mode":"$mode","startTime":"$from","endTime":"$to","realTime":true,"legGeometry":{"points":"","precision":6},"distance":500,
        "from":{"name":"A","lat":51,"lon":3,"departure":"$from","scheduledDeparture":"$planned","track":"4","scheduledTrack":"3"},"to":{"name":"B","lat":51.1,"lon":3.1,"arrival":"$to"}$extra}"""
    private fun trip(vararg legs: String) = Transit.journey(JSONObject("""{"id":"x","startTime":"2027-01-01T08:00:00Z","endTime":"2027-01-01T10:00:00Z","transfers":1,"legs":[${legs.joinToString()}]}"""))

    @Test fun vertragingEnGemisteOverstap() {
        val late = trip(leg("BUS", "2027-01-01T08:05:00Z", "2027-01-01T08:35:00Z", "2027-01-01T08:00:00Z"), leg("WALK", "2027-01-01T08:35:00Z", "2027-01-01T08:40:00Z"), leg("RAIL", "2027-01-01T08:38:00Z", "2027-01-01T09:20:00Z", extra = ""","displayName":"IC 1807""""))
        assertEquals(5, late.legs[0].from.delay); assertTrue(late.legs[0].from.trackChanged)
        assertEquals("IC 1807", late.missed?.line)
        val fine = trip(leg("BUS", "2027-01-01T08:00:00Z", "2027-01-01T08:30:00Z"), leg("RAIL", "2027-01-01T08:38:00Z", "2027-01-01T09:20:00Z"))
        assertNull(fine.missed); assertEquals(0, fine.legs[0].from.delay)
    }

    @Test fun kleurenBlijvenZichtbaar() {
        fun color(c: String) = trip(leg("BUS", "2027-01-01T08:00:00Z", "2027-01-01T08:30:00Z", extra = ""","routeColor":"$c"""")).legs[0].color
        assertEquals(0x8c2b87, color("8c2b87")); assertEquals(Ride.BUS.color, color("ffffff")); assertEquals(Ride.BUS.color, color("onzin"))
        assertTrue(darkInk(0xFFDD00)); assertFalse(darkInk(0x006C35))
    }

    @Test fun lijnOntcijferen() {
        val p = Transit.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@", 5)
        assertEquals(listOf(Point(38.5, -120.2), Point(40.7, -120.95), Point(43.252, -126.453)), p)
    }

    @Test fun vraagBevatVoorkeuren() {
        val a = Point(51.0, 3.7); val b = Point(51.2, 4.4)
        val plain = Transit.planUrl(a, b, null, false, TransitChoice(), null)
        assertNull("Flixbus hoort erbij", plain.queryParameter("transitModes")); Transit.planUrl(a, b, null, false, TransitChoice(skip = setOf(Ride.COACH, Ride.TRAIN)), null).queryParameter("transitModes")!!.split(",").let { m -> assertTrue("BUS" in m && "TRAM" in m && "SUBWAY" in m); assertFalse("COACH" in m || "RAIL" in m) }; assertNull(plain.queryParameter("time")); assertEquals("51.000000,3.700000", plain.queryParameter("fromPlace"))
        val full = Transit.planUrl(a, b, Instant.parse("2027-01-01T08:00:00Z"), true, TransitChoice(bike = true, slack = 5), "LATER|1")
        assertNull(full.queryParameter("transitModes")); assertEquals("BIKE", full.queryParameter("preTransitModes")); assertEquals("5", full.queryParameter("additionalTransferTime"))
        assertEquals("true", full.queryParameter("arriveBy")); assertEquals("LATER|1", full.queryParameter("pageCursor")); assertEquals("2027-01-01T08:00:00Z", full.queryParameter("time"))
        assertEquals("2027-01-01T08:00:12Z", Transit.planUrl(a, b, Instant.parse("2027-01-01T08:00:12.123456Z"), false, TransitChoice(), null).queryParameter("time"))
    }

    @Test fun tijdsduur() { assertEquals("56 min", span(56)); assertEquals("1 u 04", span(64)) }

    @Test fun nmbsStationEnTreinnummer() {
        val t = Transit.page(file("reis.json")).list[0].rides.last()
        assertEquals("1819", t.number); assertEquals("8893120", t.from.station); assertEquals("8821006", t.to.station)
        assertNull("De Lijn heeft geen NMBS-nummer", Transit.page(file("reis.json")).list[0].rides.first().from.station)
    }

    @Test fun treinNaarRijselRijdtVastAanBinnenlandse() {
        fun ic(n: Int, time: Long, sp: String) = """{"time":"$time","vehicle":"BE.NMBS.IC$n","vehicleinfo":{"number":"$n","type":"IC"},"platforminfo":{"name":"$sp","normal":"1"}}"""
        val b = Perrons.read("""{"departures":{"departure":[${ic(718, 600, "7")},${ic(540, 900, "12")},${ic(2219, 900, "8")},${ic(5, 1200, "?")},${ic(6, 1200, "2")}]}}""")
        fun find(n: String, t: Long) = b.find(n, Instant.ofEpochSecond(t))?.name
        assertEquals("7", find("19728", 600)); assertNull("twee IC's tegelijk", find("19728", 900)); assertNull("tweede IC zonder spoor", find("19728", 1200))
        assertNull(find("19728", 660)); assertNull("alleen de Rijselse nummers", find("999", 600)); assertEquals("12", find("540", 0))
    }

    @Test fun spoorUitVertrekbord() {
        val b = Perrons.read("""{"departures":{"number":"3","departure":[
            {"vehicle":"BE.NMBS.IC1819","vehicleinfo":{"shortname":"IC 1819","number":"1819"},"platform":"4","platforminfo":{"name":"4","normal":"1"}},
            {"vehicle":"BE.NMBS.S532064","vehicleinfo":{"shortname":"S53 2064","number":"2064"},"platform":"11","platforminfo":{"name":"11","normal":"0"}},
            {"vehicle":"BE.NMBS.IC740","platform":"?","platforminfo":{"name":"?","normal":"1"}}]}}""")
        assertEquals(mapOf("1819" to Perron("4", false), "2064" to Perron("11", true), "740" to Perron("?", false)), b.numbers)
        assertTrue(Perrons.read("""{"arrivals":{"arrival":[]}}""").numbers.isEmpty())
        // Belgische tijd, ook als je toestel elders staat.
        val u = Perrons.url("8893120", Instant.parse("2026-12-31T23:30:00Z"), true)
        assertEquals("BE.NMBS.008893120", u.queryParameter("id")); assertEquals("010127", u.queryParameter("date")); assertEquals("0030", u.queryParameter("time")); assertEquals("arrival", u.queryParameter("arrdep"))
    }

    @Test fun spoorUitEenAndereBron() {
        val at = Instant.parse("2027-01-02T08:21:00Z")
        fun d(line: String, number: String, track: String?, time: Instant = at) = Departure(Ride.TRAIN, line, "Brussel", 0, Halt("Eindhoven", Point(51.44, 5.48), track, time, time), false, false, number)
        assertEquals("3", Transit.trackOf(listOf(d("ES 400", "400", null), d("INT 400", "400", "3"), d("IC 3521", "3521", "5")), "400", at))
        assertNull("twee bronnen spreken elkaar tegen", Transit.trackOf(listOf(d("ES 400", "400", "1"), d("INT 400", "400", "3")), "400", at))
        assertNull("ander uur", Transit.trackOf(listOf(d("IC 400", "400", "3", at.plusSeconds(3600))), "400", at))
    }

    @Test fun treinnummerIsNietDeNaamVanDeVerbinding() {
        assertEquals("18650", Transit.trainNumber("S32", "18650")); assertEquals("30256", Transit.trainNumber("S2", "030256")); assertEquals("1903", Transit.trainNumber("IC 1903"))
        assertEquals("26842", Transit.trainNumber("RE1 (26842)")); assertEquals("67", Transit.trainNumber("OUIGO_TC 67")); assertEquals("80", Transit.trainNumber("GV 80"))
        listOf("S32", "RB61", "S 5", "TER", "IC15", "FLX30").forEach { assertNull(it, Transit.trainNumber(it)) }
        assertEquals("S32 18650", Transit.trainName("S32", "18650")); assertEquals("IC 1903", Transit.trainName("IC 1903", "1903")); assertEquals("RE1 26842", Transit.trainName("RE1 (26842)", "26842")); assertEquals("S32", Transit.trainName("S32", null))
        assertEquals(mapOf("a" to "4567"), TrainFeed.numbers("""{"stopTimes":[{"tripId":"a","displayName":"S61","tripShortName":"4567"},{"tripId":"b","displayName":"S9"}]}"""))
    }
}
