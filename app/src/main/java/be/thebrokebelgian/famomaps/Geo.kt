package be.thebrokebelgian.famomaps

import kotlin.math.*

/** Punt op aarde in graden. */
data class Point(val lat: Double, val lon: Double)

data class Box(val south: Double, val west: Double, val north: Double, val east: Double) { fun holds(p: Point) = p.lat in south..north && p.lon in west..east }

data class TileId(val z: Int, val x: Int, val y: Int)

/** Rekenwerk voor webmercator-tegels. */
object Geo {
    /** Het punt [metres] verder in de richting [bearing]. */
    fun ahead(p: Point, bearing: Double, metres: Double): Point {
        val r = Math.toRadians(bearing)
        return Point(p.lat + metres * Math.cos(r) / 111_195.0, p.lon + metres * Math.sin(r) / (111_195.0 * Math.cos(Math.toRadians(p.lat))))
    }
    const val MERCATOR = 20037508.342789244

    fun tileX(lon: Double, z: Int) = (lon + 180) / 360 * (1 shl z)
    fun tileY(lat: Double, z: Int): Double {
        val r = Math.toRadians(lat.coerceIn(-85.05112878, 85.05112878))
        return (1 - asinh(tan(r)) / PI) / 2 * (1 shl z)
    }
    fun lon(x: Double, z: Int) = x / (1 shl z) * 360 - 180
    fun lat(y: Double, z: Int) = Math.toDegrees(atan(sinh(PI * (1 - 2 * y / (1 shl z)))))

    /** Alle tegels die een gebied raken op één zoomniveau. */
    fun tiles(box: Box, z: Int): Sequence<TileId> {
        val max = (1 shl z) - 1
        val xs = floor(tileX(box.west, z)).toInt().coerceIn(0, max)..floor(tileX(box.east, z)).toInt().coerceIn(0, max)
        val ys = floor(tileY(box.north, z)).toInt().coerceIn(0, max)..floor(tileY(box.south, z)).toInt().coerceIn(0, max)
        return xs.asSequence().flatMap { x -> ys.asSequence().map { y -> TileId(z, x, y) } }
    }
    fun count(box: Box, zooms: IntRange): Int = zooms.sumOf { z ->
        val max = (1 shl z) - 1
        fun span(a: Double, b: Double) = floor(b).toInt().coerceIn(0, max) - floor(a).toInt().coerceIn(0, max) + 1
        span(tileX(box.west, z), tileX(box.east, z)) * span(tileY(box.north, z), tileY(box.south, z))
    }

    /** Hoeken van een tegel in EPSG:3857, voor diensten die enkel WMS spreken. */
    fun mercatorBox(t: TileId): String {
        val size = 2 * MERCATOR / (1 shl t.z)
        val west = -MERCATOR + t.x * size
        val north = MERCATOR - t.y * size
        return listOf(west, north - size, west + size, north).joinToString(",") { "%.4f".format(java.util.Locale.ROOT, it) }
    }

    /** Richting van a naar b, 0 = noord, met de klok mee. */
    fun bearing(a: Point, b: Point): Double {
        val x = (b.lon - a.lon) * cos(Math.toRadians((a.lat + b.lat) / 2))
        return (Math.toDegrees(atan2(x, b.lat - a.lat)) + 360) % 360
    }

    fun metres(a: Point, b: Point): Double {
        val p = Math.toRadians(b.lat - a.lat)
        val l = Math.toRadians(b.lon - a.lon)
        val h = sin(p / 2).pow(2) + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(l / 2).pow(2)
        return 2 * 6371008.8 * asin(sqrt(h))
    }
}
