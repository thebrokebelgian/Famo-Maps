package be.thebrokebelgian.famomaps

import java.io.IOException
import kotlin.math.abs
import kotlin.math.hypot

/** Kleine lezer voor vectortegels: enkel lijnen met een naam uit één laag. */
object VectorTile {
    class Line(val name: String, /** x en y afwisselend, van 0 tot 1 binnen de tegel. */ val points: FloatArray)

    private class Reader(val b: ByteArray, var at: Int = 0, val end: Int = b.size) {
        fun more() = at < end
        fun varint(): Long {
            var r = 0L; var s = 0
            while (true) { val x = b[at++].toInt(); r = r or ((x and 127).toLong() shl s); if (x >= 0) return r; s += 7 }
        }
        fun sub(): Reader { val n = varint().toInt(); val r = Reader(b, at, at + n); at += n; return r }
        fun text(): String { val r = sub(); return String(b, r.at, r.end - r.at, Charsets.UTF_8) }
        fun skip(wire: Int) { when (wire) { 0 -> varint(); 1 -> at += 8; 2 -> sub(); 5 -> at += 4; else -> throw IOException("Onbekend veld in tegel") } }
    }

    fun lines(data: ByteArray, layer: String, key: String = "name"): List<Line> {
        val out = ArrayList<Line>()
        val tile = Reader(data)
        while (tile.more()) { val t = tile.varint().toInt(); if (t shr 3 == 3) read(tile.sub(), layer, key, out) else tile.skip(t and 7) }
        return out
    }

    private fun read(r: Reader, layer: String, key: String, out: MutableList<Line>) {
        val keys = ArrayList<String>(); val values = ArrayList<String?>(); val features = ArrayList<Reader>()
        var name = ""; var extent = 4096
        while (r.more()) {
            val t = r.varint().toInt()
            when (t shr 3) {
                1 -> name = r.text()
                2 -> features += r.sub()
                3 -> keys += r.text()
                4 -> { val v = r.sub(); var s: String? = null; while (v.more()) { val w = v.varint().toInt(); if (w shr 3 == 1) s = v.text() else v.skip(w and 7) }; values += s }
                5 -> extent = r.varint().toInt()
                else -> r.skip(t and 7)
            }
        }
        if (name != layer) return
        val wanted = keys.indexOf(key)
        for (f in features) {
            var title: String? = null; var type = 0; var shape: Reader? = null
            while (f.more()) {
                val t = f.varint().toInt()
                when (t shr 3) {
                    2 -> { val g = f.sub(); while (g.more()) { val k = g.varint().toInt(); val v = g.varint().toInt(); if (k == wanted) title = values.getOrNull(v) } }
                    3 -> type = f.varint().toInt()
                    4 -> shape = f.sub()
                    else -> f.skip(t and 7)
                }
            }
            if (title.isNullOrBlank() || type != 2 || shape == null) continue
            var x = 0; var y = 0
            var line = ArrayList<Float>()
            fun close() { if (line.size >= 4) out += Line(title, line.toFloatArray()); line = ArrayList() }
            while (shape.more()) {
                val c = shape.varint().toInt()
                if (c and 7 == 7) continue
                if (c and 7 == 1) close()
                repeat(c shr 3) {
                    fun step(): Int { val v = shape.varint().toInt(); return (v ushr 1) xor -(v and 1) }
                    x += step(); y += step()
                    line.add(x.toFloat() / extent); line.add(y.toFloat() / extent)
                }
            }
            close()
        }
    }
}

/** BRouter kent geen straatnamen. We halen ze uit de kaarttegels: die zijn er offline ook. */
class StreetNames(private val tile: (TileId) -> ByteArray) {
    private val cache = HashMap<TileId, List<VectorTile.Line>>()

    /** Naam van de straat na elke afslag, per index van het punt op de route. */
    fun of(route: Route): Map<Int, String> = route.turns.filter { it.side != Side.ARRIVE }.mapNotNull { t ->
        // Een eindje na de bocht meten: vlak op het kruispunt liggen beide straten even dichtbij.
        val next = route.turns.firstOrNull { it.at > t.at }?.at ?: route.length
        val at = t.at + minOf(22.0, (next - t.at) / 2)
        find(route.pointAt(at), route.bearingAt(at, 8.0))?.let { t.index to it }
    }.toMap()

    fun find(p: Point, bearing: Double): String? {
        val x = Geo.tileX(p.lon, ZOOM); val y = Geo.tileY(p.lat, ZOOM)
        val id = TileId(ZOOM, x.toInt(), y.toInt())
        val lines = cache.getOrPut(id) { try { VectorTile.lines(tile(id), "transportation_name") } catch (_: IOException) { return null } catch (_: RuntimeException) { emptyList() } }
        val px = (x - id.x).toFloat(); val py = (y - id.y).toFloat()
        val metres = 40_075_016.7 * kotlin.math.cos(Math.toRadians(p.lat)) / (1 shl ZOOM)
        var name: String? = null
        var best = REACH / metres
        for (l in lines) for (i in 0 until l.points.size / 2 - 1) {
            val ax = l.points[2 * i] - px; val ay = l.points[2 * i + 1] - py
            val dx = l.points[2 * i + 2] - l.points[2 * i]; val dy = l.points[2 * i + 3] - l.points[2 * i + 1]
            val len = dx * dx + dy * dy
            if (len <= 0) continue
            val f = (-(ax * dx + ay * dy) / len).coerceIn(0f, 1f)
            val d = hypot((ax + f * dx).toDouble(), (ay + f * dy).toDouble())
            if (d >= best) continue
            // Enkel een straat die dezelfde kant op loopt, anders krijg je de naam van de dwarsstraat.
            val way = Math.toDegrees(kotlin.math.atan2(dx.toDouble(), -dy.toDouble()))
            val turn = abs(((way - bearing) % 180 + 270) % 180 - 90)
            if (turn < 35) { best = d; name = l.name }
        }
        return name
    }

    private companion object { const val ZOOM = 14; const val REACH = 14.0 }
}
