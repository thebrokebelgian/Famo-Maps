package be.thebrokebelgian.famomaps

import java.io.DataInputStream
import java.io.InputStream
import java.util.PriorityQueue
import kotlin.math.floor

/** Een fietsknooppunt op de route, op [at] meter van de start. */
data class NodeMark(val number: String, val at: Double, val place: Point)

/**
 * Het fietsknooppuntennetwerk van België, Nederland, Luxemburg en de streken errond, uit OpenStreetMap (zie tools/knopen.py).
 * Hiermee kiest de app welke knopen je volgt; de weg ertussen berekent BRouter.
 */
class NodeNet(private val numbers: Array<String>, private val lat: DoubleArray, private val lon: DoubleArray, a: IntArray, b: IntArray, metres: IntArray) {
    val size: Int get() = numbers.size
    private val first = IntArray(size + 1)
    private val to: IntArray
    private val cost: IntArray
    private val cells = HashMap<Long, MutableList<Int>>()

    init {
        // Alle buren van een knoop achter elkaar: klein en snel voor tienduizenden knopen.
        for (i in a.indices) { first[a[i] + 1]++; first[b[i] + 1]++ }
        for (i in 0 until size) first[i + 1] += first[i]
        val next = first.copyOf()
        to = IntArray(a.size * 2); cost = IntArray(a.size * 2)
        for (i in a.indices) { val x = next[a[i]]++; to[x] = b[i]; cost[x] = metres[i]; val y = next[b[i]]++; to[y] = a[i]; cost[y] = metres[i] }
        for (i in 0 until size) cells.getOrPut(cell(lat[i], lon[i])) { ArrayList() } += i
    }

    fun number(i: Int) = numbers[i]
    fun place(i: Int) = Point(lat[i], lon[i])
    private fun cell(lat: Double, lon: Double) = floor(lat / CELL).toLong() * 100_000 + floor(lon / CELL).toLong()

    /** Knopen binnen [radius] meter, dichtste eerst. */
    fun near(p: Point, radius: Double): List<Pair<Int, Double>> {
        val rows = (radius / 111_195 / CELL).toInt() + 1
        val cols = (radius / 111_195 / Math.cos(Math.toRadians(p.lat)) / CELL).toInt() + 1
        return (-rows..rows).flatMap { y -> (-cols..cols).flatMap { x -> cells[cell(p.lat + y * CELL, p.lon + x * CELL)].orEmpty() } }
            .map { it to Geo.metres(p, place(it)) }.filter { it.second <= radius }.sortedBy { it.second }
    }
    /** Het knooppunt [number] vlak bij een tik op de kaart. */
    fun at(p: Point, number: String): Int? = near(p, 400.0).firstOrNull { numbers[it.first] == number }?.first

    /** Knopen van de start tot de bestemming; null als er geen zinvolle weg over het netwerk is. */
    fun chain(from: Point, target: Point): List<Int>? {
        fun ends(p: Point) = near(p, 5000.0).ifEmpty { near(p, 15_000.0) }.take(14)
        val into = ends(from); val out = ends(target).associate { it.first to it.second * OFF }
        if (into.isEmpty() || out.isEmpty()) return null
        val path = search(into.map { it.first to it.second * OFF }, target, out) ?: return null
        // Eén knoop is geen knooppuntenroute.
        return path.takeIf { p -> p.map { numbers[it] }.distinct().size >= 2 }
    }
    /** Kortste keten tussen twee knopen, beide inbegrepen. */
    fun between(a: Int, b: Int): List<Int>? = if (a == b) listOf(a) else search(listOf(a to 0.0), place(b), mapOf(b to 0.0))

    private class Entry(val node: Int, val gone: Double, val total: Double)
    private fun search(start: List<Pair<Int, Double>>, target: Point, end: Map<Int, Double>): List<Int>? {
        val best = HashMap<Int, Double>(); val back = HashMap<Int, Int>()
        val queue = PriorityQueue<Entry>(64) { x, y -> x.total.compareTo(y.total) }
        for ((n, c) in start) if (c < (best[n] ?: Double.MAX_VALUE)) { best[n] = c; queue += Entry(n, c, c + Geo.metres(place(n), target)) }
        var found = -1; var price = Double.MAX_VALUE
        while (true) {
            val e = queue.poll() ?: break
            if (e.total >= price) break
            if (e.gone > best.getValue(e.node)) continue
            end[e.node]?.let { if (e.gone + it < price) { price = e.gone + it; found = e.node } }
            for (i in first[e.node] until first[e.node + 1]) {
                val d = e.gone + cost[i]
                if (d < (best[to[i]] ?: Double.MAX_VALUE)) { best[to[i]] = d; back[to[i]] = e.node; queue += Entry(to[i], d, d + Geo.metres(place(to[i]), target)) }
            }
        }
        if (found < 0) return null
        return generateSequence(found) { back[it] }.toList().asReversed()
    }

    companion object {
        private const val CELL = .02
        /** Buiten het netwerk rijden telt zwaarder dan erop. */
        private const val OFF = 1.6

        fun read(input: InputStream): NodeNet = DataInputStream(input.buffered(1 shl 16)).use { d ->
            require(ByteArray(4).also(d::readFully).decodeToString() == "KNP1") { "Onbekend knooppuntenbestand" }
            val n = d.readInt()
            val numbers = Array(n) { "" }; val lat = DoubleArray(n); val lon = DoubleArray(n)
            for (i in 0 until n) { lat[i] = d.readInt() / 1e6; lon[i] = d.readInt() / 1e6; numbers[i] = ByteArray(d.readUnsignedByte()).also(d::readFully).decodeToString() }
            val m = d.readInt()
            val a = IntArray(m); val b = IntArray(m); val metres = IntArray(m)
            for (i in 0 until m) { a[i] = d.readInt(); b[i] = d.readInt(); metres[i] = d.readInt() }
            NodeNet(numbers, lat, lon, a, b, metres)
        }

        /** Knooppunten waar de route enkel naartoe rijdt om meteen om te keren. */
        fun spurs(route: Route, via: List<Pair<String, Point>>): Set<Int> = route.turns.filter { it.side == Side.AROUND }.flatMap { t ->
            val here = route.pointAt(t.at)
            via.indices.filter { Geo.metres(via[it].second, here) < 8 }
        }.toSet()

        /** Zoekt waar de route langs elke knoop komt. Twee punten van hetzelfde kruispunt worden één knooppunt. */
        fun marks(route: Route, nodes: List<Pair<String, Point>>): List<NodeMark> {
            val out = ArrayList<NodeMark>()
            var from = 0
            for ((number, p) in nodes) {
                var best = -1; var distance = Double.MAX_VALUE
                for (i in from until route.points.size) { val d = Geo.metres(route.points[i], p); if (d < distance - .5) { distance = d; best = i } else if (distance < 30 && d > 1500) break }
                if (best < 0 || distance > 120) continue
                from = best
                val at = route.along[best]
                if (out.lastOrNull()?.let { it.number == number && at - it.at < 400 } != true) out += NodeMark(number, at, p)
            }
            return out
        }
    }
}
