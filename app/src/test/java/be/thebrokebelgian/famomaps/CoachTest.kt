package be.thebrokebelgian.famomaps

import java.io.File
import java.time.Instant
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CoachTest {
    private val c = Coaches(File("src/main/assets/autocar.json").readText())
    private fun t(s: String): Instant = ZonedDateTime.parse("$s+01:00[Europe/Brussels]").toInstant()
    private val roosevelt = Point(51.2193, 4.4170); private val zaventem = Point(50.8993, 4.4800); private val midi = Point(50.8351, 4.3330); private val crl = Point(50.4704, 4.4713)
    private val never: suspend (Point, Point, Instant, Boolean) -> List<Journey> = { _, _, _, _ -> fail("geen ander vervoer nodig"); emptyList() }
    /** Een trein van een uur, elk half uur. */
    private fun train(from: Point, to: Point, start: Instant) = Journey("x", start, start.plusSeconds(3600), 0, listOf(Leg(Ride.TRAIN, "IC 1", null, "NMBS", 0, Halt("START", from, null, start, start), Halt("END", to, null, start.plusSeconds(3600), start.plusSeconds(3600)), emptyList(), listOf(from, to), false, false, 1.0, emptyList(), "t")))

    @Test fun vertrekbord() {
        val a = c.departures(roosevelt, t("2027-01-04T08:30:00"), 3)
        assertEquals(listOf("09:00", "11:00", "13:00"), a.map { it.halt.time!!.atZone(java.time.ZoneId.of("Europe/Brussels")).toLocalTime().toString() }); assertEquals("Brussels Airport", a[0].towards); assertEquals(Ride.COACH, a[0].ride)
        val f = c.departures(midi, t("2027-01-04T08:30:00"), 100).filter { it.line == "Flibco" }
        assertTrue("${f.size}", f.size > 30); assertEquals(listOf("Flibco"), Sites.still(f)); assertTrue(Sites.of("Flibco").official && Sites.of("Airport Express").official)
        assertTrue("vertrekt niet aan het eindpunt", c.departures(crl, t("2027-01-04T08:30:00"), 200).all { it.towards == "Brussel-Zuid" })
        assertTrue("Flibco gaf enkel uren tot eind maart", c.departures(midi, t("2027-05-04T08:30:00"), 10).isEmpty()); assertTrue(c.departures(Point(51.0, 3.7), t("2027-01-04T08:30:00"), 5).isEmpty())
    }

    @Test fun helERitOokNaMiddernacht() {
        val late = c.departures(crl, t("2027-01-04T23:50:00"), 1).single(); assertEquals(t("2027-01-04T23:59:00"), late.halt.time)
        val trip = c.trip(late.trip!!)!!; assertEquals(t("2027-01-05T00:54:00"), trip.stops.last().arrival); assertTrue("over de weg, niet recht", trip.path.size > 50); assertTrue(c.owns(late.trip))
        val x = c.trip(c.departures(roosevelt, t("2027-01-04T08:30:00"), 1).single().trip!!)!!; assertEquals(3, x.stops.size); assertTrue(Geo.metres(x.path.first(), x.stops.first().at) < 150 && Geo.metres(x.path.last(), x.stops.last().at) < 300)
    }

    @Test fun rechtstreeksMetStappen() = runBlocking {
        val j = c.journeys(Point(51.2175, 4.4210), zaventem, t("2027-01-04T08:30:00"), false, never)
        assertEquals(t("2027-01-04T09:00:00"), j.first().rides.single().from.time); assertTrue(j.first().start >= t("2027-01-04T08:30:00")); assertEquals(0, j.first().transfers)
        val back = c.journeys(zaventem, Point(51.1910, 4.4050), t("2027-01-04T12:00:00"), true, never)
        assertEquals("uitstappen aan het Crowne Plaza", "Antwerpen-Zuid, Crowne Plaza", back.last().rides.single().to.name); assertTrue(back.all { it.end <= t("2027-01-04T12:00:00") })
        assertTrue("de Airport Express is geen stadsbus", c.journeys(roosevelt, Point(51.1910, 4.4050), t("2027-01-04T08:30:00"), false, never).isEmpty())
    }

    @Test fun metTreinNaarCharleroi() = runBlocking {
        val start = Point(51.2172, 4.4211); var asked = 0
        val j = c.journeys(start, crl, t("2027-01-04T10:00:00"), false) { a, b, at, last -> asked++; assertEquals(start, a); assertTrue(Geo.metres(b, midi) < 100); assertFalse(last); listOf(0L, 300L, 1800L).map { train(a, b, at.plusSeconds(it)) } }
        assertEquals(1, asked); assertEquals("twee treinen halen dezelfde autocar: enkel de laatste", 2, j.size)
        assertEquals(listOf(Ride.TRAIN, Ride.COACH), j[0].rides.map { it.ride }); assertEquals("Brussel-Zuid, Flibco", j[0].legs[0].to.name); assertEquals(t("2027-01-04T11:20:00"), j[0].rides[1].from.time); assertEquals(t("2027-01-04T10:05:00"), j[0].start); assertEquals(1, j[0].transfers)
        assertTrue(Coaches.own(j[0].id)); assertNull(j[0].missed)
        val home = c.journeys(crl, start, t("2027-01-04T10:00:00"), false) { a, b, at, _ -> assertTrue(Geo.metres(a, midi) < 100); assertEquals(start, b); listOf(train(a, b, at.plusSeconds(600))) }
        assertEquals(listOf(Ride.COACH, Ride.TRAIN), home.single().rides.map { it.ride }); assertTrue(home.single().rides[0].to.time!! < home.single().rides[1].from.time!!)
        val by = c.journeys(start, crl, t("2027-01-04T14:00:00"), true) { a, b, at, last -> assertTrue(last); listOf(train(a, b, at.minusSeconds(3600))) }
        assertTrue(by.single().end <= t("2027-01-04T14:00:00")); assertEquals(t("2027-01-04T13:55:00"), by.single().rides[1].to.time)
    }

    @Test fun zoekenEnVergelijken() {
        assertEquals(listOf("Charleroi Airport, Flibco"), c.find("flibco charleroi").map { it.name }); assertEquals(3, c.find("airport express").size); assertTrue(c.find("bakker").isEmpty())
        assertTrue(c.stop(c.find("flibco")[0])); assertFalse(c.stop(Place("x", "Bushalte", midi)))
        val quick = train(roosevelt, zaventem, t("2027-01-04T09:00:00")); assertTrue(Coaches.worth(quick, emptyList())); assertFalse(Coaches.worth(train(roosevelt, zaventem, t("2027-01-04T14:00:00")), listOf(quick)))
    }
}
