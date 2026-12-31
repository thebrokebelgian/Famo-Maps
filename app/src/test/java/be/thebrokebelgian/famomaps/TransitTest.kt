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
        assertNull("Flixbus hoort erbij", plain.queryParameter("transitModes")); assertFalse("COACH" in Transit.planUrl(a, b, null, false, TransitChoice(coaches = false), null).queryParameter("transitModes")!!); assertNull(plain.queryParameter("time")); assertEquals("51.000000,3.700000", plain.queryParameter("fromPlace"))
        val full = Transit.planUrl(a, b, Instant.parse("2027-01-01T08:00:00Z"), true, TransitChoice(bike = true, coaches = true, slack = 5), "LATER|1")
        assertNull(full.queryParameter("transitModes")); assertEquals("BIKE", full.queryParameter("preTransitModes")); assertEquals("5", full.queryParameter("additionalTransferTime"))
        assertEquals("true", full.queryParameter("arriveBy")); assertEquals("LATER|1", full.queryParameter("pageCursor")); assertEquals("2027-01-01T08:00:00Z", full.queryParameter("time"))
    }

    @Test fun tijdsduur() { assertEquals("56 min", span(56)); assertEquals("1 u 04", span(64)) }
}
