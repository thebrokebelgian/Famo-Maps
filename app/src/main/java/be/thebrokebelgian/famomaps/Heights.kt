package be.thebrokebelgian.famomaps

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Leest hoogtetegels en knipt er een raster uit dat doorloopt in de buurtegels. Hoogtelijnen en schaduw delen ze. */
class Heights(private val tiles: Tiles) {
    private val cache = object : LinkedHashMap<TileId, FloatArray>(32, .75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<TileId, FloatArray>?) = size > 24
    }

    private fun tile(t: TileId): FloatArray? {
        synchronized(cache) { cache[t] }?.let { return it }
        val data = try { tiles.load(Layer.HEIGHT, t) } catch (_: IOException) { return null }
        val image = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return null
        val pixels = IntArray(SIZE * SIZE)
        image.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        image.recycle()
        return FloatArray(pixels.size) { Contours.terrarium(pixels[it]) }.also { synchronized(cache) { cache[t] = it } }
    }

    /** [points] is [part] hoogtes breed met twee extra rondom; het eerste echte punt ligt op ([x], [y]) in [source]. */
    class Cut(val source: TileId, val x: Int, val y: Int, val part: Int, val points: FloatArray)

    /** De hoogtes onder een kaarttegel, of null als ze nu niet te krijgen zijn. */
    fun cut(t: TileId): Cut? {
        // Boven zoom 12 delen we een hoogtetegel op: fijner dan 30 m wordt de bron toch niet.
        val z = minOf(t.z, 12)
        val step = 1 shl (t.z - z)
        val source = TileId(z, t.x / step, t.y / step)
        val middle = tile(source) ?: return null
        val part = SIZE / step
        val x0 = (t.x % step) * part
        val y0 = (t.y % step) * part
        // Twee punten extra rondom, uit de buurtegels: één voor het vervagen, één om lijnen over de naad te laten doorlopen.
        val n = part + 4
        // Vooraf ophalen, ook wat ontbreekt: anders probeert elk punt een ontbrekende buurtegel opnieuw.
        val near = Array(9) { i ->
            val dx = i % 3 - 1
            val dy = i / 3 - 1
            val needed = (dx == 0 || if (dx < 0) x0 == 0 else x0 + part == SIZE) && (dy == 0 || if (dy < 0) y0 == 0 else y0 + part == SIZE)
            if (dx == 0 && dy == 0) middle else if (needed) tile(source.copy(x = source.x + dx, y = source.y + dy)) else null
        }
        return Cut(source, x0, y0, part, FloatArray(n * n) { i ->
            val x = x0 + i % n - 2
            val y = y0 + i / n - 2
            val there = near[(Math.floorDiv(y, SIZE) + 1) * 3 + Math.floorDiv(x, SIZE) + 1]
            if (there != null) there[Math.floorMod(y, SIZE) * SIZE + Math.floorMod(x, SIZE)]
            else middle[y.coerceIn(0, SIZE - 1) * SIZE + x.coerceIn(0, SIZE - 1)]
        })
    }

    /** Schaduwtegel als PNG. Zonder hoogtes een onderbroken verzoek: dan probeert MapLibre het later opnieuw. */
    fun shade(t: TileId): ByteArray {
        val cut = cut(t) ?: throw java.io.InterruptedIOException("Geen hoogtegegevens")
        val image = Bitmap.createBitmap(Shade.draw(cut.points, cut.part, Shade.metres(t, cut.part)), Shade.SIZE, Shade.SIZE, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream(40_000).also { image.compress(Bitmap.CompressFormat.PNG, 100, it); image.recycle() }.toByteArray()
    }

    private companion object { const val SIZE = 256 }
}
