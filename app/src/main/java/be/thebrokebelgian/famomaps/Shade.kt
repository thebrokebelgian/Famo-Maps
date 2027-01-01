package be.thebrokebelgian.famomaps

import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Reliëfschaduw volgens de formule van Organic Maps: licht uit het noordwesten, 45° hoog. Een helling telt ten opzichte van vlak land,
 * en de schaduwkant krijgt een wortel, zodat ook zachte hellingen zichtbaar blijven. De ingebouwde schaduw van MapLibre kan dat niet.
 * Het resultaat is enkel zwart en wit met doorzichtigheid en past zo op elke kaartkleur.
 */
object Shade {
    const val ID = "schaduw"
    const val SIZE = 256
    /** Zo fijn als de hoogtelijnen. Verder inzoomen voegt niets toe: de bron heeft ongeveer 30 m per punt. */
    const val MAX_ZOOM = 14
    private const val LIGHT = .70710677f
    /** Donkerder dan Organic Maps zelf (.38 en .16): onze hellingen zijn zachter dan de Alpen. */
    private const val SHADOW = .72f
    private const val HIGHLIGHT = .26f

    /** Meter per beeldpunt in het midden van een tegel. */
    fun metres(t: TileId, pixels: Int = SIZE): Double = cos(Math.toRadians(Geo.lat(t.y + .5, t.z))) * 2 * Geo.MERCATOR / (1 shl t.z) / pixels

    /** Doorzichtigheid voor een helling: negatief is schaduw, positief is licht. [dx] en [dy] zijn stijging per meter naar het oosten en het zuiden. */
    fun intensity(dx: Float, dy: Float): Float {
        // Licht uit het noordwesten: wie naar het oosten of het zuiden stijgt, kijkt naar de zon.
        val light = (.5f * dx + .5f * dy + LIGHT) / sqrt(1 + dx * dx + dy * dy)
        return if (light < LIGHT) -sqrt(((LIGHT - light) / LIGHT).coerceIn(0f, 1f)) * SHADOW else ((light - LIGHT) / (1 - LIGHT)).coerceIn(0f, 1f) * HIGHLIGHT
    }

    /**
     * Tekent één tegel. [grid] is [part] hoogtes breed met twee extra rondom, [step] is meter per hoogtepunt.
     * Een kubische B-spline geeft een vloeiende helling, ook als één hoogtepunt vele beeldpunten beslaat, en dempt meteen de ruis.
     */
    fun draw(grid: FloatArray, part: Int, step: Double, size: Int = SIZE): IntArray {
        val n = part + 4
        require(grid.size == n * n)
        val first = IntArray(size)
        val weight = Array(size) { FloatArray(4) }
        val slope = Array(size) { FloatArray(4) }
        for (i in 0 until size) {
            val at = (i + .5f) * part / size - .5f + 2
            val cell = at.toInt().coerceIn(1, n - 3)
            val t = at - cell
            first[i] = cell - 1
            val u = 1 - t
            weight[i] = floatArrayOf(u * u * u / 6, (3 * t * t * t - 6 * t * t + 4) / 6, (3 * u * u * u - 6 * u * u + 4) / 6, t * t * t / 6)
            slope[i] = floatArrayOf(-u * u / 2, (3 * t * t - 4 * t) / 2, (-3 * u * u + 4 * u) / 2, t * t / 2)
        }
        val out = IntArray(size * size)
        val scale = (1 / step).toFloat()
        for (y in 0 until size) for (x in 0 until size) {
            var dx = 0f
            var dy = 0f
            for (j in 0..3) {
                val row = (first[y] + j) * n + first[x]
                var value = 0f
                var change = 0f
                for (i in 0..3) { val h = grid[row + i]; value += h * weight[x][i]; change += h * slope[x][i] }
                dx += change * weight[y][j]
                dy += value * slope[y][j]
            }
            val i = intensity(dx * scale, dy * scale)
            out[y * size + x] = if (i < 0) (-i * 255 + .5f).toInt() shl 24 else ((i * 255 + .5f).toInt() shl 24) or 0xFFFFFF
        }
        return out
    }
}
