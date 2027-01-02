package be.thebrokebelgian.famomaps

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.*
import org.junit.Test

class NodeTest {
    /** Rooster van 5 op 5 knopen, telkens 0,02 graad uit elkaar, plus een los eiland. */
    private val net: NodeNet by lazy {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeBytes("KNP1"); writeInt(27)
            fun node(n: String, lat: Double, lon: Double) { writeInt((lat * 1e6).toInt()); writeInt((lon * 1e6).toInt()); writeByte(n.length); writeBytes(n) }
            for (y in 0..4) for (x in 0..4) node("${y * 10 + x + 1}", 51.0 + y * .02, 3.7 + x * .02)
            node("90", 48.0, 2.0); node("91", 48.02, 2.0)
            writeInt(41)
            fun edge(a: Int, b: Int, m: Int) { writeInt(a); writeInt(b); writeInt(m) }
            for (y in 0..4) for (x in 0..3) edge(y * 5 + x, y * 5 + x + 1, 1500)
            for (y in 0..3) for (x in 0..4) edge(y * 5 + x, (y + 1) * 5 + x, 2300)
            edge(25, 26, 2300)
        }
        NodeNet.read(ByteArrayInputStream(out.toByteArray()))
    }
    private fun numbers(c: List<Int>?) = c?.map(net::number)

    @Test fun kortsteKeten() {
        val c = net.chain(Point(51.001, 3.699), Point(51.0, 3.781))
        assertEquals(listOf("1", "2", "3", "4", "5"), numbers(c))
        assertEquals(6, net.chain(Point(51.0, 3.70), Point(51.021, 3.78))!!.size)
        assertEquals(listOf("1", "2"), numbers(net.between(0, 1))); assertEquals(listOf("3"), numbers(net.between(2, 2)))
        assertNull("geen verbinding", net.between(0, 25))
        assertNull("geen netwerk in de buurt", net.chain(Point(45.0, 5.0), Point(51.0, 3.7)))
        assertNull("te dicht bij elkaar voor knooppunten", net.chain(Point(51.0, 3.7), Point(51.001, 3.7)))
    }

    @Test fun knoopOnderJeVinger() {
        assertEquals(0, net.at(Point(51.001, 3.701), "1")); assertNull(net.at(Point(51.001, 3.701), "2")); assertNull(net.at(Point(51.01, 3.71), "1"))
        assertEquals(net.near(Point(51.04, 3.74), 3000.0).map { it.second }, net.near(Point(51.04, 3.74), 3000.0).map { it.second }.sorted())
        assertTrue(net.near(Point(51.04, 3.74), 3000.0).size >= 5)
    }

    private fun route(vararg p: Point) = Route(p.toList(), FloatArray(p.size), listOf(Turn(Side.LEFT, Geo.metres(p[0], p[1]), 1), Turn(Side.ARRIVE, p.toList().zipWithNext { a, b -> Geo.metres(a, b) }.sum(), p.size - 1)), 0, 900, Flavour.BIKE_NODES, emptyMap(), 0, 0)

    @Test fun knopenOpDeRoute() {
        val r = route(Point(51.0, 3.7), Point(51.0, 3.71), Point(51.01, 3.71), Point(51.01, 3.7105), Point(51.02, 3.7105))
        val m = NodeNet.marks(r, listOf("12" to Point(51.0, 3.71), "34" to Point(51.01, 3.71), "34" to Point(51.01, 3.7105), "56" to Point(51.02, 3.7105), "99" to Point(51.5, 3.0)))
        assertEquals("zelfde kruispunt één keer, en wat er niet op ligt niet", listOf("12", "34", "56"), m.map { it.number })
        assertTrue(m.zipWithNext().all { (a, b) -> a.at < b.at })
    }

    @Test fun heenEnTerugNaarEenBord() {
        // Even naar het noorden en terug voor knooppunt 7, dan verder naar het oosten.
        val r = Route(listOf(Point(51.0, 3.7), Point(51.0, 3.71), Point(51.0003, 3.71), Point(51.0, 3.71), Point(51.0, 3.72)), FloatArray(5), listOf(Turn(Side.AROUND, Geo.metres(Point(51.0, 3.7), Point(51.0, 3.71)) + Geo.metres(Point(51.0, 3.71), Point(51.0003, 3.71)), 2), Turn(Side.ARRIVE, 1470.0, 4)), 0, 300, Flavour.BIKE_NODES, emptyMap(), 0, 0)
        assertEquals(setOf(1), NodeNet.spurs(r, listOf("5" to Point(51.0, 3.7), "7" to Point(51.0003, 3.71), "9" to Point(51.0, 3.72))))
    }

    /** Recht naar het noorden, met afslagen en knooppunten op de gegeven afstanden. */
    private fun ride(length: Int, turns: List<Pair<Side, Int>>, nodes: List<Pair<String, Int>>, speed: Float = 5f, from: Int = 0): List<Pair<Int, String>> {
        val y = 111_195.0
        val points = (0..length step 10).map { Point(51.0 + it / y, 3.7) }
        val r = Route(points, FloatArray(points.size), turns.mapIndexed { i, (s, m) -> Turn(s, m.toDouble(), i) } + Turn(Side.ARRIVE, length.toDouble(), turns.size), 0, 600, Flavour.BIKE_NODES, emptyMap(), 0, 0)
            .with(nodes.map { (n, m) -> NodeMark(n, m.toDouble(), Point(51.0 + m / y, 3.7)) })
        val g = Guide(r)
        return (from..length step 5).mapNotNull { m -> g.update(r.pointAt(m + .01), 5f, speed, m * 200L).say?.let { m to it } }
    }

    @Test fun stemTussenKnooppunten() {
        // Afslag op weg naar het eerste knooppunt, op het eerste knooppunt zelf, ertussen, op het laatste en erna.
        val said = ride(4000, listOf(Side.LEFT to 400, Side.RIGHT to 1000, Side.LEFT to 1500, Side.AROUND to 1700, Side.RIGHT to 2200, Side.LEFT to 3000, Side.RIGHT to 3500), listOf("12" to 1000, "04" to 2000, "56" to 3000))
        assertEquals(listOf("Je eerste knooppunt is 12. Over 400 meter links.", "Over 100 meter links.", "Links.", "Volg de weg 600 meter tot knooppunt 12.", "Rij verder naar knooppunt 4.", "Rij verder naar knooppunt 56.", "Dit is je laatste knooppunt.",
            "Links.", "Over 100 meter rechts.", "Rechts.", "Over 200 meter ben je er.", "Je bent er."), said.map { it.second.replace("Over 150 meter ben", "Over 200 meter ben") })
        assertEquals("vlak voor het knooppunt", listOf(950, 1950), said.filter { "Rij verder" in it.second }.map { it.first })
    }

    @Test fun routeDieEindigtOpEenKnooppunt() {
        assertEquals(listOf("Je eerste knooppunt is 7, over 500 meter.", "Rij verder naar knooppunt 8.", "Je bent er."), ride(2000, listOf(Side.LEFT to 900), listOf("7" to 500, "08" to 2000)).map { it.second })
    }

    @Test fun startOpHetEersteKnooppunt() = assertEquals(listOf("Rij verder naar knooppunt 8.", "Je bent er."), ride(2000, listOf(Side.LEFT to 5, Side.LEFT to 900), listOf("7" to 0, "8" to 2000)).map { it.second })

    @Test fun eersteKnooppuntKomtVoorDeRest() {
        val r = Route((0..200).map { Point(51.0 + it * 10 / 111_195.0, 3.7) }, FloatArray(201), listOf(Turn(Side.LEFT, 300.0, 30), Turn(Side.ARRIVE, 2000.0, 200)), 0, 400, Flavour.BIKE_NODES, emptyMap(), 0, 0).let { it.with(listOf(NodeMark("05", 530.0, it.pointAt(530.0)), NodeMark("56", 1500.0, it.pointAt(1500.0)))) }
        // Ook met een onzekere positie, en na een herberekening heet het niet opnieuw je eerste.
        for (accuracy in listOf(5f, 90f, 200f)) assertEquals("$accuracy", "Je eerste knooppunt is 5. Over 300 meter links.", Guide(r, true).update(r.points[0], accuracy, 0f, 0).say)
        assertEquals("Het volgende knooppunt is 5. Over 300 meter links.", Guide(r, true, resumed = true).update(r.points[0], 5f, 0f, 0).say)
        // Vlak voor het eerste begonnen: je hoort het eerste en waar je daarna heen rijdt.
        assertEquals("Je eerste knooppunt is 5. Rij verder naar knooppunt 56.", Guide(r, true).update(r.pointAt(500.0), 5f, 0f, 0).say)
        // Nog niet op de route: eerst daarheen, het knooppunt hoor je zodra je er bent.
        val g = Guide(r); assertEquals("Ga naar de route.", g.update(Point(51.0, 3.71), 5f, 2f, 0).say)
        assertEquals("Je eerste knooppunt is 5. Over 300 meter links.", g.update(r.points[0], 5f, 2f, 60_000).say)
    }

    @Test fun snelleFietsHoortHetVroegerEnDichteKnooppuntenApart() {
        val said = ride(2000, emptyList(), listOf("1" to 500, "2" to 540, "3" to 2000), speed = 10f)
        assertEquals(listOf("Rij verder naar knooppunt 2." to 400, "Rij verder naar knooppunt 3." to 520), said.filter { "Rij" in it.second }.map { it.second to it.first })
    }

    @Test fun middenInDeRouteBeginnen() {
        // Wie midden in de route begint, hoort de vorige knooppunten niet meer, en met straatnamen blijven ze staan.
        assertEquals(listOf("Je eerste knooppunt is 2, over 800 meter.", "Rij verder naar knooppunt 3.", "Je bent er."), ride(3000, listOf(Side.LEFT to 900, Side.LEFT to 1200), listOf("1" to 500, "2" to 1500, "3" to 3000), from = 700).map { it.second })
        val r = route(Point(51.0, 3.7), Point(51.0, 3.71), Point(51.01, 3.71)).let { it.with(listOf(NodeMark("12", 200.0, it.pointAt(200.0)))) }
        assertEquals(1, r.named(emptyMap()).nodes.size)
    }
}
