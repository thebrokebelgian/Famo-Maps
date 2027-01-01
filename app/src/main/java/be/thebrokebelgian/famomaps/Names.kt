package be.thebrokebelgian.famomaps

import java.io.IOException
import kotlin.math.abs
import kotlin.math.hypot

/** Kleine lezer voor vectortegels: lijnen met een naam uit één laag, en namen omzetten naar Latijns schrift. */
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

    /** Waar een naam in ons schrift kan staan, beste eerst. */
    private val LATIN = listOf("name:nl", "name:latin", "name:en", "name_en", "name_int", "int_name", "name:fr", "name:de", "name:ja_rm", "name:ja-Latn", "name:ko_rm", "name:ko-Latn")
    /** Japanse namen in kana: die zeggen hoe je ze uitspreekt, de gewone tekens niet. */
    private val SPOKEN = listOf("name:ja-Hira", "name:ja_kana", "name:ja-Kana")
    /** Onder deze sleutel blijft de naam in het eigen schrift bewaard, om een zaak mee op te zoeken. */
    const val OWN = "eigen"

    private class Writer { val out = java.io.ByteArrayOutputStream()
        fun varint(v: Long) { var x = v; while (x and 127L.inv() != 0L) { out.write((x and 127 or 128).toInt()); x = x ushr 7 }; out.write(x.toInt()) }
        fun bytes(field: Int, b: ByteArray, at: Int = 0, n: Int = b.size) { varint((field shl 3 or 2).toLong()); varint(n.toLong()); out.write(b, at, n) }
        fun raw(b: ByteArray, at: Int, end: Int) = out.write(b, at, end - at)
    }

    /** Dezelfde tegel, maar met elke naam in Latijns schrift. Staat er niets in een ander schrift, dan krijg je [data] zelf terug. */
    fun latin(data: ByteArray): ByteArray {
        val w = Writer(); var changed = false; val tile = Reader(data)
        while (tile.more()) {
            val from = tile.at; val t = tile.varint().toInt()
            val layer = if (t shr 3 == 3) tile.sub() else { tile.skip(t and 7); null }
            val new = layer?.let { latin(it) }
            if (new != null) { changed = true; w.bytes(3, new) } else w.raw(data, from, tile.at)
        }
        return if (changed) w.out.toByteArray() else data
    }
    private fun latin(r: Reader): ByteArray? {
        val keys = ArrayList<String>(); val values = ArrayList<String?>(); val features = ArrayList<Reader>(); val w = Writer()
        while (r.more()) {
            val from = r.at; val t = r.varint().toInt()
            when (t shr 3) {
                2 -> { features += r.sub(); continue }
                3 -> keys += r.text()
                4 -> { val v = r.sub(); var s: String? = null; while (v.more()) { val k = v.varint().toInt(); if (k shr 3 == 1) s = v.text() else v.skip(k and 7) }; values += s }
                else -> r.skip(t and 7)
            }
            w.raw(r.b, from, r.at)
        }
        val name = keys.indexOf("name")
        if (name < 0 || values.none { it != null && Latin.foreign(it) }) return null
        val latin = LATIN.map(keys::indexOf).filter { it >= 0 }; val spoken = SPOKEN.map(keys::indexOf).filter { it >= 0 }
        val own = keys.size; var count = values.size; var changed = false
        val added = HashMap<String, Int>()
        for (f in features) {
            val start = f.at; val tags = ArrayList<Int>(); val rest = Writer()
            while (f.more()) {
                val from = f.at; val t = f.varint().toInt()
                if (t shr 3 == 2) { val g = f.sub(); while (g.more()) tags += g.varint().toInt() } else { f.skip(t and 7); rest.raw(f.b, from, f.at) }
            }
            fun value(key: Int): String? = (0 until tags.size - 1 step 2).firstOrNull { tags[it] == key }?.let { values.getOrNull(tags[it + 1]) }?.takeIf { it.isNotBlank() }
            val at = (0 until tags.size - 1 step 2).firstOrNull { tags[it] == name }
            val old = at?.let { values.getOrNull(tags[it + 1]) }
            val new = if (old == null || !Latin.foreign(old)) null else latin.firstNotNullOfOrNull { k -> value(k)?.takeIf { !Latin.foreign(it) } } ?: Latin.of(spoken.firstNotNullOfOrNull(::value) ?: old).takeIf { it != old }
            if (new == null) { w.bytes(2, f.b, start, f.end - start); continue }
            changed = true
            tags += own; tags += tags[at!! + 1]
            tags[at + 1] = added.getOrPut(new) { count++ }
            val packed = Writer().also { p -> tags.forEach { p.varint(it.toLong()) } }.out.toByteArray()
            w.bytes(2, Writer().also { it.bytes(2, packed); rest.out.toByteArray().let { b -> it.raw(b, 0, b.size) } }.out.toByteArray())
        }
        if (!changed) return null
        w.bytes(3, OWN.toByteArray())
        added.entries.sortedBy { it.value }.forEach { (s, _) -> w.bytes(4, Writer().also { it.bytes(1, s.toByteArray()) }.out.toByteArray()) }
        return w.out.toByteArray()
    }

    /** Alle waarden van [key] in een laag, voor de tests. */
    internal fun texts(data: ByteArray, layer: String, key: String): List<String> {
        val out = ArrayList<String>(); val tile = Reader(data)
        while (tile.more()) { val t = tile.varint().toInt(); if (t shr 3 != 3) { tile.skip(t and 7); continue }
            val r = tile.sub(); val keys = ArrayList<String>(); val values = ArrayList<String?>(); val features = ArrayList<Reader>(); var name = ""
            while (r.more()) { val k = r.varint().toInt(); when (k shr 3) { 1 -> name = r.text(); 2 -> features += r.sub(); 3 -> keys += r.text()
                4 -> { val v = r.sub(); var s: String? = null; while (v.more()) { val x = v.varint().toInt(); if (x shr 3 == 1) s = v.text() else v.skip(x and 7) }; values += s }
                else -> r.skip(k and 7) } }
            if (name == layer) for (f in features) while (f.more()) { val k = f.varint().toInt(); if (k shr 3 == 2) { val g = f.sub(); while (g.more()) { val a = g.varint().toInt(); val b = g.varint().toInt(); if (keys[a] == key) values[b]?.let(out::add) } } else f.skip(k and 7) }
        }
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
