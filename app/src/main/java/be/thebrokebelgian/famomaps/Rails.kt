package be.thebrokebelgian.famomaps

import android.content.Context
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.util.PriorityQueue
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot

/**
 * Het spoornet uit OpenStreetMap (zie tools/rails.py). Voor sommige treinen geeft de bron tussen twee haltes enkel een rechte lijn, soms tientallen
 * kilometers lang. Dan zoeken we hier de weg over de sporen, zodat de trein niet over de stad zweeft.
 */
class Rails(private val nodes: List<Point>, private val edges: List<Edge>) {
    class Edge(val a: Int, val b: Int, val line: List<Point>) { val length: Double = (1 until line.size).sumOf { Geo.metres(line[it - 1], line[it]) } }

    private val out = Array(nodes.size) { ArrayList<Int>(3) }
    private val cells = HashMap<Long, MutableList<Int>>()
    private fun cell(p: Point, x: Int = 0, y: Int = 0) = (floor(p.lat * 100).toLong() + x) * 100_000 + floor(p.lon * 65).toLong() + y

    init {
        edges.forEachIndexed { i, e ->
            out[e.a] += i * 2; out[e.b] += i * 2 + 1
            val seen = HashSet<Long>()
            for (k in 1 until e.line.size) {
                val p = e.line[k - 1]; val q = e.line[k]; val n = (Geo.metres(p, q) / 500).toInt() + 1
                for (s in 0..n) seen += cell(Point(p.lat + (q.lat - p.lat) * s / n, p.lon + (q.lon - p.lon) * s / n))
            }
            seen.forEach { c -> cells.getOrPut(c) { ArrayList() } += i }
        }
    }

    private class Near(val edge: Int, val along: Double, val off: Double)
    private fun near(p: Point, within: Double): List<Near> {
        val found = HashSet<Int>()
        for (x in -1..1) for (y in -1..1) cells[cell(p, x, y)]?.let(found::addAll)
        return found.mapNotNull { i -> place(edges[i].line, p).takeIf { it.second <= within }?.let { Near(i, it.first, it.second) } }.sortedBy { it.off }
    }
    /** Meters langs de lijn en afstand ernaast van het dichtste punt. */
    private fun place(line: List<Point>, p: Point): Pair<Double, Double> {
        val ky = 111_195.0; val kx = ky * cos(Math.toRadians(p.lat)); var gone = 0.0; var best = 0.0 to Double.MAX_VALUE
        for (i in 1 until line.size) {
            val ax = (line[i - 1].lon - p.lon) * kx; val ay = (line[i - 1].lat - p.lat) * ky; val dx = (line[i].lon - line[i - 1].lon) * kx; val dy = (line[i].lat - line[i - 1].lat) * ky
            val n = hypot(dx, dy); val f = if (n > 0) (-(ax * dx + ay * dy) / (n * n)).coerceIn(0.0, 1.0) else 0.0
            val d = hypot(ax + f * dx, ay + f * dy); if (d < best.second) best = gone + f * n to d
            gone += n
        }
        return best
    }

    // Een tak in een richting: nummer * 2 vooruit, + 1 achteruit.
    private fun end(d: Int) = edges[d / 2].let { if (d % 2 == 0) it.b else it.a }
    private fun leaving(d: Int) = edges[d / 2].line.let { l -> if (d % 2 == 0) Geo.bearing(l[0], l[1]) else Geo.bearing(l[l.size - 1], l[l.size - 2]) }
    private fun arriving(d: Int) = edges[d / 2].line.let { l -> if (d % 2 == 0) Geo.bearing(l[l.size - 2], l[l.size - 1]) else Geo.bearing(l[1], l[0]) }
    private fun run(d: Int, from: Double, to: Double): List<Point> {
        val line = edges[d / 2].line.let { if (d % 2 == 0) it else it.asReversed() }; val out = ArrayList<Point>(); var gone = 0.0
        for (i in 1 until line.size) {
            val n = Geo.metres(line[i - 1], line[i]); fun at(m: Double) = ((m - gone) / n).coerceIn(0.0, 1.0).let { f -> Point(line[i - 1].lat + (line[i].lat - line[i - 1].lat) * f, line[i - 1].lon + (line[i].lon - line[i - 1].lon) * f) }
            if (n > 0) { if (out.isEmpty() && from <= gone + n) out += at(from); if (out.isNotEmpty()) { if (to <= gone + n) { out += at(to); return out }; out += line[i] } }
            gone += n
        }
        return out
    }

    /** De kortste weg over het spoor, of null als er geen geloofwaardige is. Een trein keert niet en neemt geen scherpe hoek. */
    fun route(from: Point, to: Point): List<Point>? {
        val straight = Geo.metres(from, to); val limit = straight * 1.8 + 8000
        val starts = near(from, SNAP).take(8); val goals = near(to, SNAP).take(8)
        if (starts.isEmpty() || goals.isEmpty()) return null
        fun entry(n: Near, d: Int) = if (d % 2 == 0) n.along else edges[d / 2].length - n.along
        val aim = HashMap<Int, Near>(); for (g in goals) { aim.putIfAbsent(g.edge * 2, g); aim.putIfAbsent(g.edge * 2 + 1, g) }
        val cost = HashMap<Int, Double>(); val before = HashMap<Int, Int>(); val open = PriorityQueue<Triple<Double, Int, Double>>(compareBy { it.first })
        val begin = HashMap<Int, Near>()
        var best = Double.MAX_VALUE; var last = -1
        fun finish(d: Int, g: Near, total: Double) { if (total < best) { best = total; last = d } }
        for (s in starts) for (d in listOf(s.edge * 2, s.edge * 2 + 1)) {
            begin[d] = s
            aim[d]?.let { g -> val m = entry(g, d) - entry(s, d); if (m >= 0) finish(d, g, m + (s.off + g.off) * 4) }
            val c = edges[d / 2].length - entry(s, d) + s.off * 4
            if (c < (cost[d] ?: Double.MAX_VALUE)) { cost[d] = c; open += Triple(c + Geo.metres(nodes[end(d)], to), d, c) }
        }
        var steps = 0
        while (open.isNotEmpty() && steps++ < 300_000) {
            val (guess, d, c) = open.poll()!!
            if (guess >= best || guess > limit) break
            if (c > cost.getValue(d)) continue
            val course = arriving(d)
            for (n in out[end(d)]) {
                if (n / 2 == d / 2 || Traffic.turn(leaving(n), course) > BEND) continue
                aim[n]?.let { g -> val t = c + entry(g, n) + g.off * 4; if (t < best) { finish(n, g, t); before[n + GOAL] = d } }
                val t = c + edges[n / 2].length
                if (t < (cost[n] ?: Double.MAX_VALUE)) { cost[n] = t; before[n] = d; open += Triple(t + Geo.metres(nodes[end(n)], to), n, t) }
            }
        }
        if (last < 0 || best > limit) return null
        val chain = ArrayList<Int>().apply { add(last) }
        var d: Int? = before[last + GOAL]
        // Zit begin en einde op dezelfde tak, dan is er niets voor.
        if (d == null || begin[last]?.let { b -> entry(aim.getValue(last), last) >= entry(b, last) && edges[last / 2].length >= best } == true) return run(last, entry(begin[last] ?: return null, last), entry(aim.getValue(last), last))
        while (d != null) { chain += d; d = before[d]; if (chain.size > 20_000) return null }
        chain.reverse()
        val line = ArrayList<Point>()
        chain.forEachIndexed { i, e -> line += run(e, if (i == 0) entry(begin[e] ?: return null, e) else 0.0, if (i == chain.lastIndex) entry(aim.getValue(e), e) else edges[e / 2].length) }
        return line.filterIndexed { i, p -> i == 0 || p != line[i - 1] }.takeIf { it.size >= 2 }
    }

    /** Een lange rechte sprong die nergens langs een spoor ligt. Een hogesnelheidslijn kan kilometers recht zijn, en dat is dan wel juist. */
    private fun floats(a: Point, b: Point): Boolean {
        val n = (Geo.metres(a, b) / 400).toInt().coerceIn(2, 40)
        val off = (1 until n).count { k -> near(Point(a.lat + (b.lat - a.lat) * k / n, a.lon + (b.lon - a.lon) * k / n), 120.0).isEmpty() }
        return off * 4 >= n - 1
    }

    private val fixed = java.util.concurrent.ConcurrentHashMap<Pair<Point, Point>, List<Point>>()
    /** Dezelfde lijn, met sprongen vervangen door de weg over het spoor. Zonder gaten komt dezelfde lijst terug. */
    fun fix(path: List<Point>): List<Point> {
        if ((1 until path.size).none { Geo.metres(path[it - 1], path[it]) > JUMP }) return path
        val out = ArrayList<Point>(); out += path[0]; var changed = false
        for (i in 1 until path.size) {
            val a = path[i - 1]; val b = path[i]
            if (Geo.metres(a, b) > JUMP) {
                if (fixed.size > 500) fixed.clear()
                val way = fixed.getOrPut(a to b) { if (floats(a, b)) route(a, b).orEmpty() else emptyList() }
                // Punten die zo goed als samenvallen met de halte geven een schijnbare bocht, en dus een trein die even de verkeerde kant op wijst.
                if (way.isNotEmpty()) { out += way.filter { Geo.metres(it, a) > 2 && Geo.metres(it, b) > 2 }; changed = true }
            }
            out += b
        }
        return if (changed) out else path
    }

    companion object {
        private const val JUMP = 900.0
        private const val SNAP = 350.0
        private const val BEND = 50.0
        private const val GOAL = 1 shl 29
        @Volatile private var loaded: Rails? = null
        /** Wordt op de achtergrond gelezen; tot dan en zonder het bestand blijven lijnen zoals ze zijn. */
        fun load(context: Context) { if (loaded == null) loaded = try { context.assets.open("rails.bin").use(::read) } catch (_: IOException) { null } }
        internal fun use(r: Rails?) { loaded = r }
        fun fix(path: List<Point>): List<Point> = loaded?.fix(path) ?: path

        fun read(input: InputStream): Rails = DataInputStream(input.buffered(1 shl 16)).use { d ->
            val magic = ByteArray(4); d.readFully(magic); if (String(magic) != "RLS1") throw IOException("Onbekend bestand")
            val nodes = List(d.readInt()) { Point(d.readInt() / 1e5, d.readInt() / 1e5) }
            fun number(): Int { var v = 0; var s = 0; while (true) { val b = d.readUnsignedByte(); v = v or ((b and 127) shl s); if (b < 128) break; s += 7 }; return if (v and 1 == 0) v ushr 1 else -((v ushr 1) + 1) }
            Rails(nodes, List(d.readInt()) {
                val a = d.readInt(); val b = d.readInt(); val n = number()
                var y = Math.round(nodes[a].lat * 1e5).toInt(); var x = Math.round(nodes[a].lon * 1e5).toInt()
                Edge(a, b, ArrayList<Point>(n + 2).apply { add(nodes[a]); repeat(n) { y += number(); x += number(); add(Point(y / 1e5, x / 1e5)) }; add(nodes[b]) })
            })
        }
    }
}
