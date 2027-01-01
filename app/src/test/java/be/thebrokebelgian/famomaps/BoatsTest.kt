package be.thebrokebelgian.famomaps

import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class BoatsTest {
    private val boats = Boats(File("src/main/assets/veren.json").readText())
    private fun at(s: String): Instant = java.time.LocalDateTime.parse(s).atZone(ZoneId.of("Europe/Brussels")).toInstant()
    private fun Instant.hm() = atZone(ZoneId.of("Europe/Brussels")).toLocalTime().toString()
    private fun pier(name: String, line: String) = boats.piers.first { it.name == name && line in it.lines }.at
    private fun times(name: String, line: String, now: String, n: Int) = boats.departures(pier(name, line), at(now), 40).filter { it.line == line }.take(n).map { it.halt.time!!.hm() to it.towards }

    @Test fun veerTijdensEnNaDeWinter() {
        assertEquals(listOf("18:15", "18:35", "18:55"), times("Linkeroever", Boats.FERRY, "2026-12-29T18:10", 3).map { it.first })
        assertEquals("gewone week", listOf("18:15", "18:30", "19:00", "19:30"), times("Linkeroever", Boats.FERRY, "2027-01-05T18:10", 4).map { it.first })
        assertEquals("zaterdag", listOf("09:10" to "Linkeroever", "09:30" to "Linkeroever"), times("Het Steen", Boats.FERRY, "2027-01-02T09:00", 2))
        assertEquals("over middernacht", listOf("23:45", "00:15", "00:45"), times("Het Steen", Boats.FERRY, "2027-01-06T23:40", 3).map { it.first })
    }
    @Test fun waterbusPerDagsoort() {
        assertEquals(listOf("11:30" to "Kallosluis", "11:47" to "Hemiksem").first(), times("Steenplein", Boats.BUS, "2027-01-04T11:25", 9).first { it.first == "11:30" && it.second != "Hemiksem" })
        assertEquals("op zaterdag vaart die door", "Lillo-Fort", times("Steenplein", Boats.BUS, "2027-01-09T11:25", 4).first { it.first == "11:30" && it.second != "Hemiksem" }.second)
        assertEquals("feestdag is zondag", times("Steenplein", Boats.BUS, "2027-01-03T19:50", 5), times("Steenplein", Boats.BUS, "2027-01-01T19:50", 5))
        assertTrue("eindhalte is geen vertrek", times("Lillo-Fort", Boats.BUS, "2027-01-04T09:00", 5).all { it.second == "Hemiksem" || it.second == "Steenplein" })
    }
    @Test fun heleAfvaart() {
        val d = boats.departures(pier("Hemiksem", Boats.BUS), at("2027-01-04T08:55"), 1).single()
        val t = boats.trip(d.trip!!)!!
        assertEquals(listOf("Hemiksem", "Kruibeke", "Steenplein", "Sint-Anna", "Zwijndrecht", "Kallosluis", "Liefkenshoek", "Lillo-Fort"), t.stops.map { it.name })
        assertEquals("09:00", t.stops.first().departure!!.hm()); assertEquals("10:30", t.stops.last().arrival!!.hm()); assertTrue(boats.owns(d.trip)); assertFalse(boats.owns("20270101_be-sncb_x"))
    }
    @Test fun reisOverDeSchelde() {
        val from = Point(51.2194, 4.4010); val to = Point(51.2262, 4.3880)
        val j = boats.journeys(from, to, at("2027-01-04T12:00"), false)
        assertTrue(j.isNotEmpty()); assertEquals(Boats.FERRY, j.first().rides.single().line); assertTrue(j.first().minutes in 15..45)
        assertTrue(j.zipWithNext().all { (a, b) -> a.start < b.start && a.end < b.end }); assertEquals("START", j.first().legs.first().from.name)
        assertTrue("met de waterbus naar Lillo", boats.journeys(from, Point(51.3040, 4.2900), at("2027-01-04T12:00"), false).let { l -> l.isNotEmpty() && l.all { it.rides.single().line == Boats.BUS } })
        assertTrue("de boot lost de verkeerde oever niet op", boats.journeys(from, to, at("2027-01-04T12:00"), false).all { it.rides.single().to.name in setOf("Linkeroever", "Sint-Anna") })
        assertTrue("te ver van het water", boats.journeys(Point(51.03, 3.72), to, at("2027-01-04T12:00"), false).isEmpty())
        assertTrue("aan dezelfde kant heb je geen boot nodig", boats.journeys(from, Point(51.2215, 4.4000), at("2027-01-04T12:00"), false).isEmpty())
        assertTrue(boats.journeys(from, to, at("2027-01-04T12:00"), true).all { it.end <= at("2027-01-04T12:00") })
    }
    @Test fun zoeken() {
        assertEquals(listOf("Linkeroever", "Het Steen"), boats.find("sint-annaveer").map { it.name }); assertTrue(boats.find("waterbus").size == 4); boats.find("Lillo").single().let { assertEquals("Lillo-Fort", it.name); assertTrue("aan de Schelde, niet in Limburg", it.at.lon < 4.3) }
        assertTrue(boats.find("Brugge").isEmpty()); assertTrue(boats.find("antwerpen").isEmpty())
        assertTrue("Cruiseterminal" in Boats.note(Boats.FERRY, LocalDate.of(2027, 2, 1))); assertFalse("Cruiseterminal" in Boats.note(Boats.FERRY, LocalDate.of(2027, 4, 1)))
    }
}
