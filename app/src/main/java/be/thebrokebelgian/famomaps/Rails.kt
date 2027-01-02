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
class Rails private constructor(private val from: IntArray, private val to: IntArray, /** Waar de punten van elke tak beginnen. */ private val first: IntArray, private val ys: IntArray, private val xs: IntArray, nodes: Int) {
    // Alles in platte rijen getallen: als losse objecten nam dit net vijf keer zoveel geheugen.
    private val length = DoubleArray(from.size) { e -> var m = 0.0; for (k in first[e] + 1 until first[e + 1]) m += Geo.metres(at(k - 1), at(k)); m }
    private val outStart = IntArray(nodes + 1)
    private val out = IntArray(from.size * 2)
    /** Vak op de kaart en tak samen in een getal, gesorteerd. */
    private val cells: LongArray

    private fun at(k: Int) = Point(ys[k] / 1e5, xs[k] / 1e5)
    private fun cell(lat: Double, lon: Double, x: Int = 0, y: Int = 0): Long = ((floor(lat * 100).toLong() + 9000 + x) * 65_536 + floor(lon * 65).toLong() + 20_000 + y) shl 20

    init {
        for (e in from.indices) { outStart[from[e] + 1]++; outStart[to[e] + 1]++ }
        for (n in 0 until nodes) outStart[n + 1] += outStart[n]
        val put = outStart.copyOf()
        for (e in from.indices) { out[put[from[e]]++] = e * 2; out[put[to[e]]++] = e * 2 + 1 }
        var all = LongArray(from.size * 2 + 16); var size = 0
        for (e in from.indices) {
            var last = -1L
            for (k in first[e] + 1 until first[e + 1]) {
                val p = at(k - 1); val q = at(k); val n = (Geo.metres(p, q) / 500).toInt() + 1
                for (s in 0..n) { val c = cell(p.lat + (q.lat - p.lat) * s / n, p.lon + (q.lon - p.lon) * s / n) or e.toLong(); if (c != last) { if (size == all.size) all = all.copyOf(size * 2); all[size++] = c; last = c } }
            }
        }
        all.sort(0, size); var kept = 0
        for (k in 0 until size) if (k == 0 || all[k] != all[k - 1]) all[kept++] = all[k]
        cells = all.copyOf(kept)
    }

    private class Near(val edge: Int, val along: Double, val off: Double)
    private fun near(p: Point, within: Double): List<Near> {
        val found = HashSet<Int>()
        for (x in -1..1) for (y in -1..1) { val c = cell(p.lat, p.lon, x, y); var k = cells.binarySearch(c).let { if (it < 0) -it - 1 else it }; while (k < cells.size && cells[k] shr 20 == c shr 20) found += (cells[k++] and 0xFFFFF).toInt() }
        return found.mapNotNull { e -> place(e, p).takeIf { it.second <= within }?.let { Near(e, it.first, it.second) } }.sortedBy { it.off }
    }
    /** Meters langs de tak en afstand ernaast van het dichtste punt. */
    private fun place(e: Int, p: Point): Pair<Double, Double> {
        val ky = 111_195.0; val kx = ky * cos(Math.toRadians(p.lat)); var gone = 0.0; var along = 0.0; var best = Double.MAX_VALUE
        for (k in first[e] + 1 until first[e + 1]) {
            val ax = (xs[k - 1] / 1e5 - p.lon) * kx; val ay = (ys[k - 1] / 1e5 - p.lat) * ky; val dx = (xs[k] - xs[k - 1]) / 1e5 * kx; val dy = (ys[k] - ys[k - 1]) / 1e5 * ky
            val n = hypot(dx, dy); val f = if (n > 0) (-(ax * dx + ay * dy) / (n * n)).coerceIn(0.0, 1.0) else 0.0
            val d = hypot(ax + f * dx, ay + f * dy); if (d < best) { best = d; along = gone + f * n }
            gone += n
        }
        return along to best
    }

    // Een tak in een richting: nummer * 2 vooruit, + 1 achteruit.
    private fun end(d: Int) = if (d % 2 == 0) to[d / 2] else from[d / 2]
    private fun last(d: Int) = if (d % 2 == 0) at(first[d / 2 + 1] - 1) else at(first[d / 2])
    private fun leaving(d: Int) = (d / 2).let { e -> if (d % 2 == 0) Geo.bearing(at(first[e]), at(first[e] + 1)) else Geo.bearing(at(first[e + 1] - 1), at(first[e + 1] - 2)) }
    private fun arriving(d: Int) = (d / 2).let { e -> if (d % 2 == 0) Geo.bearing(at(first[e + 1] - 2), at(first[e + 1] - 1)) else Geo.bearing(at(first[e] + 1), at(first[e])) }
    private fun run(d: Int, from: Double, to: Double): List<Point> {
        val line = (first[d / 2] until first[d / 2 + 1]).map(::at).let { if (d % 2 == 0) it else it.asReversed() }; val out = ArrayList<Point>(); var gone = 0.0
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
        fun entry(n: Near, d: Int) = if (d % 2 == 0) n.along else length[d / 2] - n.along
        val aim = HashMap<Int, Near>(); for (g in goals) { aim.putIfAbsent(g.edge * 2, g); aim.putIfAbsent(g.edge * 2 + 1, g) }
        val cost = HashMap<Int, Double>(); val before = HashMap<Int, Int>(); val open = PriorityQueue<Triple<Double, Int, Double>>(compareBy { it.first })
        val begin = HashMap<Int, Near>()
        var best = Double.MAX_VALUE; var final = -1
        fun finish(d: Int, g: Near, total: Double) { if (total < best) { best = total; final = d } }
        for (s in starts) for (d in listOf(s.edge * 2, s.edge * 2 + 1)) {
            begin[d] = s
            aim[d]?.let { g -> val m = entry(g, d) - entry(s, d); if (m >= 0) finish(d, g, m + (s.off + g.off) * 4) }
            val c = length[d / 2] - entry(s, d) + s.off * 4
            if (c < (cost[d] ?: Double.MAX_VALUE)) { cost[d] = c; open += Triple(c + Geo.metres(last(d), to), d, c) }
        }
        var steps = 0
        while (open.isNotEmpty() && steps++ < 300_000) {
            val (guess, d, c) = open.poll()!!
            if (guess >= best || guess > limit) break
            if (c > cost.getValue(d)) continue
            val course = arriving(d)
            val node = end(d)
            for (slot in outStart[node] until outStart[node + 1]) {
                val n = out[slot]
                if (n / 2 == d / 2 || Traffic.turn(leaving(n), course) > BEND) continue
                aim[n]?.let { g -> val t = c + entry(g, n) + g.off * 4; if (t < best) { finish(n, g, t); before[n + GOAL] = d } }
                val t = c + length[n / 2]
                if (t < (cost[n] ?: Double.MAX_VALUE)) { cost[n] = t; before[n] = d; open += Triple(t + Geo.metres(last(n), to), n, t) }
            }
        }
        if (final < 0 || best > limit) return null
        val chain = ArrayList<Int>().apply { add(final) }
        var d: Int? = before[final + GOAL]
        // Zit begin en einde op dezelfde tak, dan is er niets voor.
        if (d == null || begin[final]?.let { b -> entry(aim.getValue(final), final) >= entry(b, final) && length[final / 2] >= best } == true) return run(final, entry(begin[final] ?: return null, final), entry(aim.getValue(final), final))
        while (d != null) { chain += d; d = before[d]; if (chain.size > 20_000) return null }
        chain.reverse()
        val line = ArrayList<Point>()
        chain.forEachIndexed { i, e -> line += run(e, if (i == 0) entry(begin[e] ?: return null, e) else 0.0, if (i == chain.lastIndex) entry(aim.getValue(e), e) else length[e / 2]) }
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
            val n = d.readInt(); val ny = IntArray(n); val nx = IntArray(n); for (i in 0 until n) { ny[i] = d.readInt(); nx[i] = d.readInt() }
            fun number(): Int { var v = 0; var s = 0; while (true) { val b = d.readUnsignedByte(); v = v or ((b and 127) shl s); if (b < 128) break; s += 7 }; return if (v and 1 == 0) v ushr 1 else -((v ushr 1) + 1) }
            val count = d.readInt(); val from = IntArray(count); val to = IntArray(count); val first = IntArray(count + 1)
            var ys = IntArray(count * 7 + 16); var xs = IntArray(ys.size); var size = 0
            fun add(y: Int, x: Int) { if (size == ys.size) { ys = ys.copyOf(size * 3 / 2); xs = xs.copyOf(size * 3 / 2) }; ys[size] = y; xs[size++] = x }
            for (e in 0 until count) {
                from[e] = d.readInt(); to[e] = d.readInt(); var y = ny[from[e]]; var x = nx[from[e]]; first[e] = size; add(y, x)
                repeat(number()) { y += number(); x += number(); add(y, x) }
                add(ny[to[e]], nx[to[e]])
            }
            first[count] = size
            Rails(from, to, first, ys.copyOf(size), xs.copyOf(size), n)
        }

        /** Voor proeven: takken als lijsten punten, met de nummers van hun twee knopen. */
        internal fun of(nodes: Int, edges: List<Triple<Int, Int, List<Point>>>): Rails {
            val all = edges.flatMap { it.third }; val first = IntArray(edges.size + 1); edges.forEachIndexed { i, e -> first[i + 1] = first[i] + e.third.size }
            return Rails(IntArray(edges.size) { edges[it].first }, IntArray(edges.size) { edges[it].second }, first, IntArray(all.size) { Math.round(all[it].lat * 1e5).toInt() }, IntArray(all.size) { Math.round(all[it].lon * 1e5).toInt() }, nodes)
        }
    }
}
