package be.thebrokebelgian.famomaps

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class TripTest {
    private val zero = Instant.parse("2027-01-04T09:00:00Z")
    private fun t(min: Double) = zero.plusMillis((min * 60_000).toLong())
    private val m = 1 / 111_195.0
    /** Alles op één lijn naar het noorden, in meter. */
    private fun p(north: Double, east: Double = 0.0) = Point(51.0 + north * m, 4.0 + east * m / .6293)
    private fun halt(name: String, at: Double, min: Double, track: String? = null) = Halt(name, p(at), track, t(min), t(min))
    private fun line(a: Double, b: Double) = generateSequence(a) { it + 100 }.takeWhile { it < b }.map { p(it) }.toList() + p(b)
    private fun leg(ride: Ride, line: String, from: Halt, to: Halt, stops: List<Halt> = emptyList(), number: String? = null) =
        Leg(ride, line, "Eindpunt", "NMBS", 0, from, to, stops, line((from.at.lat - 51) / m, (to.at.lat - 51) / m), true, false, Geo.metres(from.at, to.at), emptyList(), line, number)

    /** 400 m stappen, trein van 10 km met één tussenhalte, even overstappen, bus van 2 km, 200 m stappen. */
    private fun trip(busAt: Double = 21.0) = Journey("x", t(0.0), t(30.0), 1, listOf(
        leg(Ride.WALK, "", halt("START", 0.0, 0.0), halt("Berchem", 400.0, 6.0)),
        leg(Ride.TRAIN, "S32", halt("Berchem", 400.0, 8.0, "5"), halt("Mechelen", 10_400.0, 18.0), listOf(halt("Mortsel", 5_400.0, 13.0)), "18650"),
        leg(Ride.WALK, "", halt("Mechelen", 10_400.0, 18.0), halt("Mechelen", 10_450.0, 19.0)),
        leg(Ride.BUS, "32", halt("Mechelen", 10_450.0, busAt), halt("Markt", 12_450.0, 26.0), listOf(halt("Brug", 11_450.0, 23.0))),
        leg(Ride.WALK, "", halt("Markt", 12_450.0, 26.0), halt("END", 12_650.0, 30.0))))

    private class Log { val said = ArrayList<String>(); val phases = ArrayList<Pair<Phase, Int>>(); var done = false
        fun add(s: TripGuide.Step) { s.say?.let(said::add); if (s.moved) phases += s.trip.phase to s.trip.leg; done = done || s.done } }

    /** Waar de reiziger echt is na zoveel minuten. */
    private fun north(min: Double): Double {
        fun go(a: Double, b: Double, from: Double, to: Double) = from + (to - from) * ((min - a) / (b - a)).coerceIn(0.0, 1.0)
        return if (min < 6) go(0.0, 6.0, 0.0, 400.0) else if (min < 8) 400.0 else if (min < 13) go(8.0, 12.7, 400.0, 5_400.0) else if (min < 18) go(13.0, 17.8, 5_400.0, 10_400.0)
        else if (min < 21) go(18.2, 19.0, 10_400.0, 10_450.0) else if (min < 26) go(21.0, 25.8, 10_450.0, 12_450.0) else go(26.3, 30.0, 12_450.0, 12_650.0)
    }

    private fun run(signal: (Double) -> Boolean): Log {
        val g = TripGuide(trip()) { if (it.ride == Ride.TRAIN) ExitSide.LEFT else null }; val log = Log(); log.add(g.begin())
        var min = 0.0
        while (min < 31 && !log.done) {
            val n = north(min); val speed = ((north(min + .05) - n) / 3).toFloat()
            val last = log.phases.last()
            val walked = last.first == Phase.WALK && signal(min) && Geo.metres(p(n), if (last.second == 0) p(400.0) else p(12_650.0)) < 15
            log.add(g.update(if (signal(min)) p(n) else null, 10f, speed, t(min), walked)); min += .05
        }
        return log
    }

    @Test fun volledigeReisMetGps() {
        val log = run { true }
        assertEquals(listOf(Phase.WALK to 0, Phase.WAIT to 1, Phase.RIDE to 1, Phase.WAIT to 3, Phase.RIDE to 3, Phase.WALK to 4), log.phases)
        assertTrue(log.done)
        val zone = { min: Double -> aloud(t(min).local()) }
        assertEquals(listOf("Ga naar Berchem.", "Neem de trein S32 18650 richting Eindpunt, om ${zone(8.0)}, spoor 5.", "Je stapt uit in Mechelen, over 2 haltes, om ${zone(18.0)}.",
            "Volgende halte: Mechelen. Daar stap je uit, langs links.", "Neem bus 32 richting Eindpunt, om ${zone(21.0)}.", "Je stapt uit in Markt, over 2 haltes, om ${zone(26.0)}.", "Volgende halte: Markt. Daar stap je uit.", "Je bent er."), log.said)
    }

    @Test fun zonderGpsInDeTreinLooptDeKlok() {
        val log = run { it < 7.5 || it > 20 }
        assertEquals(listOf(Phase.WALK to 0, Phase.WAIT to 1, Phase.RIDE to 1, Phase.WAIT to 3, Phase.RIDE to 3, Phase.WALK to 4), log.phases)
        assertEquals(1, log.said.count { it.startsWith("Volgende halte: Mechelen") }); assertTrue(log.done)
    }

    @Test fun wieOpHetPerronBlijftStaanMistDeTrein() {
        val g = TripGuide(trip()); g.skip(1)
        assertNull(g.update(p(400.0), 10f, 0f, t(8.5)).trip.trouble)
        g.update(p(400.0), 10f, 0f, t(11.0)).let { assertEquals(Trouble.MISSED, it.trip.trouble); assertEquals(Trouble.MISSED.text, it.say) }
        assertNull("maar één keer zeggen", g.update(p(400.0), 10f, 0f, t(11.1)).say)
    }

    @Test fun teLaatVertrokkenEnGemisteOverstap() {
        val g = TripGuide(trip())
        assertNull(g.update(p(0.0), 10f, 1f, t(1.0), false, 360).trip.trouble)
        assertEquals(Trouble.LATE, g.update(p(0.0), 10f, 1f, t(6.0), false, 300).trip.trouble)
        val late = trip().let { j -> j.copy(j.legs.mapIndexed { i, l -> if (i == 1) l.copy(to = l.to.copy(time = t(25.0))) else if (i == 2) l.copy(from = l.from.copy(time = t(25.0)), to = l.to.copy(time = t(26.0))) else l }) }
        g.renew(late); assertEquals(Trouble.CONNECTION, g.update(p(0.0), 10f, 1f, t(1.0)).trip.trouble)
    }

    @Test fun anderSpoorHoorJeMeteen() {
        val g = TripGuide(trip()); g.begin()
        val new = trip().let { j -> j.copy(j.legs.mapIndexed { i, l -> if (i == 1) l.copy(from = l.from.copy(track = "7")) else l }) }
        assertEquals("Let op, ander spoor: de trein S32 18650 vertrekt van spoor 7.", g.renew(new).say)
        assertNull(g.renew(new).say)
    }

    @Test fun zelfStappenOverslaanEnVerderMetEenNieuweReis() {
        val g = TripGuide(trip())
        assertEquals(Phase.WAIT, g.skip(1).trip.phase); assertEquals(Phase.RIDE, g.skip(1).trip.phase); assertEquals(3, g.skip(1).trip.leg)
        g.skip(-1).let { assertEquals(Phase.RIDE, it.trip.phase); assertEquals(1, it.trip.leg) }
        val j = trip().let { Journey("y", it.start, it.end, 1, it.legs.drop(1)) }
        TripGuide(j).aboard(6_000.0).begin().let { assertEquals(Phase.RIDE, it.trip.phase); assertEquals(2, it.trip.next); assertEquals(1, it.trip.stopsLeft) }
    }
}
