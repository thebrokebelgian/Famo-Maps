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

    @Test fun stemNoemtKnooppunten() {
        val r = route(Point(51.0, 3.7), Point(51.0, 3.71), Point(51.01, 3.71)).let { it.with(listOf(NodeMark("12", 200.0, it.pointAt(200.0)), NodeMark("04", it.length - 300, it.pointAt(it.length - 300)))) }
        val g = Guide(r); val said = ArrayList<String>()
        var m = 0.0; var t = 0L
        while (m < r.length) { g.update(r.pointAt(m), 5f, 5f, t).say?.let { said += it }; m += 5; t += 1000 }
        assertEquals(1, said.count { "Knooppunt 12. Volg 4." in it }); assertEquals(1, said.count { "Knooppunt 4. Dat is je laatste knooppunt." in it })
        // Met straatnamen blijven de knooppunten staan, en wie midden in de route begint, hoort de vorige niet meer.
        assertEquals(2, r.named(emptyMap()).nodes.size)
        val late = Guide(r); assertFalse(late.update(r.pointAt(700.0), 5f, 5f, 0).say.orEmpty().contains("Knooppunt"))
    }
}
