package be.thebrokebelgian.famomaps

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class FlowTest {
    private val m = 1 / 111_195.0
    private fun p(n: Double, e: Double = 0.0) = Point(51.0 + n * m, 4.0 + e * m / .6293)
    /** Spoor recht naar het noorden met een zijlijn naar het oosten na 5 km, in een ruime bocht. */
    private fun rails(): Rails {
        val bend = (0..18).map { a -> Math.toRadians(a * 5.0).let { p(5000 + 1500 * Math.sin(it), 1500 * (1 - Math.cos(it))) } }
        val nodes = listOf(p(0.0), p(5000.0), p(20_000.0), p(6500.0, 12_000.0))
        return Rails(nodes, listOf(Rails.Edge(0, 1, listOf(nodes[0], nodes[1])), Rails.Edge(1, 2, listOf(nodes[1], nodes[2])), Rails.Edge(1, 3, bend + nodes[3])))
    }

    @Test fun treinVolgtHetSpoorWaarDeBronEenRechteLijnGeeft() {
        val r = rails(); val a = p(1000.0); val b = p(6500.0, 9000.0)
        val line = r.fix(listOf(a, b)); val size = (1 until line.size).sumOf { Geo.metres(line[it - 1], line[it]) }
        assertTrue("$size", size in 13_500.0..14_500.0); assertEquals(a, line.first()); assertEquals(b, line.last())
        assertTrue("langs de splitsing", line.any { Geo.metres(it, p(5000.0)) < 30 })
        assertTrue("geen terugkeren", (2 until line.size).all { i -> Traffic.turn(Geo.bearing(line[i - 2], line[i - 1]), Geo.bearing(line[i - 1], line[i])) < 60 })
    }

    @Test fun rechtSpoorEnOnbekendGebiedBlijvenZoalsZeZijn() {
        val r = rails()
        val straight = listOf(p(1000.0), p(4000.0), p(19_000.0)); assertSame(straight, r.fix(straight))
        val away = listOf(p(0.0, -40_000.0), p(9000.0, -40_000.0)); assertSame("geen spoor in de buurt", away, r.fix(away))
        // Van de zijlijn naar het noorden moet een trein keren: dan liever de oude lijn dan een onmogelijke rit.
        val turn = listOf(p(6500.0, 9000.0), p(15_000.0)); assertSame(turn, r.fix(turn))
        val same = r.route(p(1000.0, 20.0), p(4000.0, -15.0))!!; assertEquals(3000.0, Geo.metres(same.first(), same.last()), 5.0)
        val back = r.route(p(4000.0), p(1000.0))!!; assertTrue(back.first().lat > back.last().lat)
    }

    @Test fun leestSpoorEnWegen() {
        val o = ByteArrayOutputStream(); DataOutputStream(o).run { writeBytes("RLS1"); writeInt(2); writeInt(5100000); writeInt(400000); writeInt(5101000); writeInt(400000); writeInt(1); writeInt(0); writeInt(1); writeByte(2); writeByte(0xe8); writeByte(7); writeByte(0x13) }
        // Eén tussenpunt: 500 naar het noorden, 10 naar het westen.
        val r = Rails.read(o.toByteArray().inputStream()); val line = r.route(Point(51.0001, 4.0), Point(51.0099, 4.0))!!
        assertTrue(line.any { Geo.metres(it, Point(51.005, 3.9999)) < 2 })
        val w = ByteArrayOutputStream(); DataOutputStream(w).run { writeBytes("WEG1"); writeInt(1); writeByte(2); writeByte(0); writeByte(120); writeByte(3); writeInt(7); writeInt(-5); writeInt(5100000); writeInt(400000); writeShort(100); writeShort(-20); writeShort(100); writeShort(0) }
        val s = Traffic.stretches(w.toByteArray().inputStream()).single()
        assertArrayEquals(intArrayOf(7, -5), s.ids); assertTrue(s.fast); assertEquals(120, s.free); assertEquals(Point(51.002, 3.9998), s.line.last())
    }

    @Test fun kleurVolgensWegEnSnelheid() {
        fun f(v: Double, free: Int, fast: Boolean) = Traffic.Flow.of(v, free, fast)
        assertEquals(Traffic.Flow.FREE, f(95.0, 120, true)); assertEquals(Traffic.Flow.SLOW, f(70.0, 120, true)); assertEquals(Traffic.Flow.JAM, f(35.0, 120, true)); assertEquals(Traffic.Flow.STILL, f(8.0, 100, true))
        assertEquals("lichten in de stad zijn geen file", Traffic.Flow.FREE, f(25.0, 50, false)); assertEquals(Traffic.Flow.JAM, f(10.0, 50, false))
        val s = listOf(Traffic.Stretch(intArrayOf(1, 2), true, 100, listOf(p(0.0), p(500.0))), Traffic.Stretch(intArrayOf(3), true, 100, listOf(p(0.0), p(500.0))))
        val strips = Traffic.strips(s, mapOf(1 to Traffic.Speed(20.0, 3), 2 to Traffic.Speed(40.0, 1)), listOf(Traffic.Queue(listOf(p(0.0), p(900.0)), 10, 600)))
        assertEquals("zonder meting geen kleur", listOf(25 to Traffic.Flow.JAM, 10 to Traffic.Flow.STILL), strips.map { it.speed to it.flow })
    }

    @Test fun meldingenOpDeKaart() {
        val now = Instant.parse("2027-01-02T10:00:00Z")
        fun r(k: Hazard, n: Double, until: String? = null, since: String? = null) = Report(k, listOf(listOf(p(n), p(n + 50), p(n + 100))), since?.let(Instant::parse), until?.let(Instant::parse))
        val s = Traffic.signs(listOf(r(Hazard.ACCIDENT, 0.0, since = "2027-01-02T09:30:00Z"), r(Hazard.WORKS, 5000.0), r(Hazard.WORKS, 5010.0), r(Hazard.CLOSED, 9000.0, until = "2027-01-02T09:00:00Z"), r(Hazard.LANES, 9000.0, since = "2027-01-03T09:00:00Z"), r(Hazard.QUEUE, 0.0)), now)
        assertEquals("voorbij, later, dubbel en files vallen weg", setOf(Hazard.ACCIDENT, Hazard.WORKS), s.map { it.kind }.toSet()); assertEquals(2, s.size)
        assertEquals("Verkeer, sinds ${Instant.parse("2027-01-02T09:30:00Z").clock()}", FlowLayer.detail(s.first { it.kind == Hazard.ACCIDENT }, now))
    }

    @Test fun echteWegenEnSnelheden() {
        val all = java.io.File("src/main/assets/wegen.bin").takeIf { it.exists() }?.inputStream()?.use(Traffic::stretches) ?: return
        assertTrue("${all.size}", all.size > 8000); assertTrue(all.all { it.line.size >= 2 && it.free in 15..130 && it.line.all { q -> q.lat in 49.0..54.0 && q.lon in 2.0..7.6 } })
    }

    @Test fun fransSpoorKomtLaat() {
        val now = Instant.parse("2027-01-02T10:00:00Z")
        fun s(name: String, id: String?, minutes: Long) = Stop(name, p(0.0), null, now.plusSeconds(minutes * 60), id = id)
        assertTrue(s("Lille Flandres (FR)", null, 0).french); assertTrue(s("Roubaix", "StopPoint:OCETrain TER-87286542", 0).french); assertTrue(s("Roubaix", "8728654", 0).french)
        assertFalse(s("Moeskroen", "8885001", 0).french); assertFalse(s("Kortrijk", "0088700", 0).french)
        assertEquals(listOf(false, true, true, false), listOf(-45L, -20L, 100L, 130L).map { s("x", null, it).soon(now) })
        assertEquals("Antwerpen-\u200BBerchem", soft("Antwerpen-Berchem"))
    }
}
