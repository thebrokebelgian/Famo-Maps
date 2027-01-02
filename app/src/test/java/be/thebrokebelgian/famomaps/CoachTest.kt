package be.thebrokebelgian.famomaps

import java.io.File
import java.time.Instant
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CoachTest {
    private val c = Coaches(File("src/test/resources/autocar.json").readText())
    private fun t(s: String): Instant = ZonedDateTime.parse("$s+01:00[Europe/Brussels]").toInstant()
    private val roosevelt = Point(51.2193, 4.4170); private val zaventem = Point(50.8993, 4.4800); private val midi = Point(50.8351, 4.3330); private val crl = Point(50.4704, 4.4713)
    private val nothing: suspend (Point, Point, Instant, Boolean) -> List<Journey> = { _, _, _, _ -> emptyList() }
    /** Een trein van een uur, elk half uur. */
    private fun train(from: Point, to: Point, start: Instant) = Journey("x", start, start.plusSeconds(3600), 0, listOf(Leg(Ride.TRAIN, "IC 1", null, "NMBS", 0, Halt("START", from, null, start, start), Halt("END", to, null, start.plusSeconds(3600), start.plusSeconds(3600)), emptyList(), listOf(from, to), false, false, 1.0, emptyList(), "t")))

    private fun hours(d: List<Departure>) = d.map { it.halt.time!!.atZone(java.time.ZoneId.of("Europe/Brussels")).toLocalTime().toString() }

    @Test fun vertrekbord() {
        val a = c.departures(roosevelt, t("2027-01-04T08:30:00"), 200); val express = a.filter { it.line == "Airport Express" }
        assertEquals(listOf("09:00", "11:00", "13:00"), hours(express).take(3)); assertEquals("Brussels Airport", express[0].towards); assertEquals(Ride.COACH, express[0].ride)
        assertEquals("op dezelfde halte ook Flibco, in beide richtingen", setOf("Charleroi Airport via Brussels Airport", "Breda"), a.filter { it.line == "Flibco" }.map { it.towards }.toSet())
        val f = c.departures(midi, t("2027-01-04T08:30:00"), 200); assertTrue("${f.size}", f.size > 30); assertEquals(listOf("Flibco"), Sites.still(f)); assertTrue(Sites.of("Flibco").official && Sites.of("Airport Express").official)
        val from = c.departures(crl, t("2027-01-04T08:30:00"), 400).map { it.towards }.toSet()
        assertEquals(setOf("Brussel-Zuid", "Brugge via Gent-Sint-Pieters", "Rijsel Europe via Bergen", "Luxemburg via Aarlen", "Breda via Brussels Airport, Antwerpen Rooseveltplaats", "Maastricht via Liège Airport, Luik-Guillemins"), from)
        assertTrue("na het seizoen weten we niets", c.departures(midi, t("2027-06-04T08:30:00"), 10).isEmpty()); assertTrue(c.departures(Point(51.0, 3.2), t("2027-01-04T08:30:00"), 5).isEmpty())
    }

    @Test fun urenPerDag() {
        val frankfurt = Point(50.10447, 8.66238); val days = (4..10).map { d -> c.departures(frankfurt, t("2027-01-%02dT00:00:00".format(d)), 400).filter { it.halt.time!! < t("2027-01-%02dT00:00:00".format(d + 1)) }.size }
        assertEquals("elke dag zijn eigen uren", listOf(14, 11, 7, 7, 11, 10, 10), days)
        assertEquals(53, c.departures(crl, t("2027-01-05T00:00:00"), 900).count { it.towards == "Brussel-Zuid" && it.halt.time!! < t("2027-01-06T00:00:00") })
    }

    @Test fun helERitOokNaMiddernacht() {
        val late = c.departures(crl, t("2027-01-04T23:50:00"), 9).first { it.towards == "Brussel-Zuid" }; assertEquals(t("2027-01-04T23:59:00"), late.halt.time)
        val trip = c.trip(late.trip!!)!!; assertEquals(t("2027-01-05T00:54:00"), trip.stops.last().arrival); assertTrue("over de weg, niet recht", trip.path.size > 50); assertTrue(c.owns(late.trip))
        val x = c.trip(c.departures(roosevelt, t("2027-01-04T08:30:00"), 9).first { it.line == "Airport Express" }.trip!!)!!; assertEquals(3, x.stops.size); assertEquals("Brussels Airport", x.towards); assertTrue(Geo.metres(x.path.first(), x.stops.first().at) < 150 && Geo.metres(x.path.last(), x.stops.last().at) < 300)
    }

    @Test fun rechtstreeksMetStappen() = runBlocking {
        val j = c.journeys(Point(51.2175, 4.4210), zaventem, t("2027-01-04T08:30:00"), false, nothing)
        val express = j.filter { it.rides[0].line == "Airport Express" }; assertEquals(t("2027-01-04T09:00:00"), express.first().rides.single().from.time); assertTrue("Flibco rijdt daar ook", j.any { it.rides[0].line == "Flibco" }); assertTrue(j.first().start >= t("2027-01-04T08:30:00")); assertEquals(0, j.first().transfers)
        val back = c.journeys(zaventem, Point(51.1910, 4.4050), t("2027-01-04T12:00:00"), true, nothing)
        assertTrue("uitstappen aan het Crowne Plaza", back.any { it.rides.single().to.name == "Antwerpen-Zuid, Crowne Plaza" }); assertTrue(back.all { it.end <= t("2027-01-04T12:00:00") })
        assertTrue("de Airport Express is geen stadsbus", c.journeys(roosevelt, Point(51.1910, 4.4050), t("2027-01-04T08:30:00"), false, nothing).isEmpty())
    }

    @Test fun metTreinNaarCharleroi() = runBlocking {
        val start = Point(50.8798, 4.7005); var asked = 0
        val j = c.journeys(start, crl, t("2027-01-04T10:00:00"), false) { a, b, at, last -> asked++; assertEquals(start, a); assertFalse(last); listOf(0L, 300L, 1800L).map { train(a, b, at.plusSeconds(it)) } }
        assertEquals("Leuven: enkel de twee dichtste haltes", 2, asked); val midiOnly = j.filter { it.legs[0].to.name == "Brussel-Zuid, Flibco" }; assertEquals("twee treinen halen dezelfde autocar: enkel de laatste", 2, midiOnly.size)
        assertEquals(listOf(Ride.TRAIN, Ride.COACH), midiOnly[0].rides.map { it.ride }); assertEquals(t("2027-01-04T11:20:00"), midiOnly[0].rides[1].from.time); assertEquals(t("2027-01-04T10:05:00"), midiOnly[0].start); assertEquals(1, midiOnly[0].transfers)
        assertTrue(Coaches.own(midiOnly[0].id)); assertNull(midiOnly[0].missed)
        val home = c.journeys(crl, start, t("2027-01-04T10:00:00"), false) { a, b, at, _ -> assertEquals(start, b); listOf(train(a, b, at.plusSeconds(600))) }
        assertEquals(listOf(Ride.COACH, Ride.TRAIN), home[0].rides.map { it.ride }); assertTrue(home.all { it.rides[0].to.time!! < it.rides[1].from.time!! })
        val by = c.journeys(start, crl, t("2027-01-04T14:00:00"), true) { a, b, at, last -> assertTrue(last); listOf(train(a, b, at.minusSeconds(3600))) }
        assertTrue(by.isNotEmpty() && by.all { it.end <= t("2027-01-04T14:00:00") }); assertEquals(t("2027-01-04T13:55:00"), by.first { it.legs[0].to.name == "Brussel-Zuid, Flibco" }.rides[1].to.time)
    }

    @Test fun rechtstreeksVanAntwerpenEnGentNaarCharleroi() = runBlocking {
        val a = c.journeys(Point(51.2180, 4.4200), crl, t("2027-01-04T08:30:00"), false, nothing); assertTrue(a.isNotEmpty() && a.all { it.transfers == 0 && it.rides[0].line == "Flibco" })
        assertEquals("Antwerpen Rooseveltplaats, perron B5", a[0].rides[0].from.name); assertEquals("onderweg", listOf("Brussels Airport, busstation"), a[0].rides[0].stops.map { it.name })
        assertTrue(c.journeys(Point(51.0360, 3.7105), crl, t("2027-01-04T08:30:00"), false, nothing).all { it.transfers == 0 && it.rides[0].from.name == "Gent-Sint-Pieters, Flibco" })
        val between = c.journeys(zaventem, crl, t("2027-01-04T08:30:00"), false, nothing); assertTrue("van luchthaven naar luchthaven, één keer", between.isNotEmpty() && between.map { it.id }.distinct().size == between.size)
    }

    @Test fun zoekenEnVergelijken() {
        assertEquals(listOf("Charleroi Airport"), c.find("flibco charleroi").map { it.name }); assertEquals(3, c.find("airport express").count { "Airport Express" in it.detail }); assertTrue(c.find("bakker").isEmpty())
        assertTrue("wie een stad zoekt, zoekt geen autocar", c.find("brugge").isEmpty() && c.find("co").isEmpty() && c.find("antwerpen").isEmpty()); assertEquals("Charleroi Airport", c.find("charleroi airport")[0].name)
        val both = c.find("flibco antwerpen").single(); assertEquals("Halte, Flibco en Airport Express", both.detail); assertEquals(listOf("Flibco", "Airport Express"), c.at(both))
        assertEquals("elke halte één keer", c.stops.size, c.stops.map { it.name }.distinct().size); assertFalse(c.stop(Place("x", "Bushalte", midi)))
        val quick = train(roosevelt, zaventem, t("2027-01-04T09:00:00")); assertTrue(Coaches.worth(quick, emptyList())); assertFalse(Coaches.worth(train(roosevelt, zaventem, t("2027-01-04T14:00:00")), listOf(quick)))
    }
}
