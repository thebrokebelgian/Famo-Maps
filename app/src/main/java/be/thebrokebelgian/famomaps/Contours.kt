package be.thebrokebelgian.famomaps

/** Hoogtelijnen uit een hoogteraster (marching squares). Zo werken ze ook offline en volgen ze het thema van de app. */
object Contours {
    /** Lijn op één hoogte; punten afwisselend x en y in rastereenheden. */
    class Line(val height: Int, val points: DoubleArray)

    /** Interval in meter: hoe verder uitgezoomd, hoe minder lijnen. */
    fun interval(zoom: Int) = when { zoom <= 10 -> 100; zoom == 11 -> 50; zoom == 12 -> 20; else -> 10 }

    /** Terrarium-codering: hoogte = rood * 256 + groen + blauw / 256 - 32768. */
    fun terrarium(argb: Int): Float = ((argb shr 16 and 255) * 256 + (argb shr 8 and 255) + (argb and 255) / 256f) - 32768f

    /** Lichte vervaging, zodat ruis in het raster geen kartels geeft. De rand blijft ongemoeid: zo sluiten buurtegels aan. */
    fun smooth(grid: FloatArray, n: Int): FloatArray {
        val out = grid.copyOf()
        for (y in 1 until n - 1) for (x in 1 until n - 1) {
            val i = y * n + x
            out[i] = (grid[i] * 4 + (grid[i - 1] + grid[i + 1] + grid[i - n] + grid[i + n]) * 2 +
                grid[i - n - 1] + grid[i - n + 1] + grid[i + n - 1] + grid[i + n + 1]) / 16
        }
        return out
    }

    fun trace(grid: FloatArray, n: Int, interval: Int): List<Line> {
        require(grid.size == n * n)
        var low = Float.MAX_VALUE
        var high = -Float.MAX_VALUE
        for (h in grid) { if (h < low) low = h; if (h > high) high = h }
        val first = Math.floorDiv(low.toInt(), interval) + 1
        val last = Math.floorDiv(high.toInt(), interval)
        return (first..last).flatMap { level(grid, n, it * interval) }
    }

    /** Randen krijgen een uniek nummer: horizontaal 2i, verticaal 2i+1. Zo klikken segmenten exact aan elkaar. */
    private fun level(grid: FloatArray, n: Int, height: Int): List<Line> {
        // Net naast een heel getal: een hoekpunt ligt dan nooit exact op de lijn.
        val h = height + .01f
        val links = HashMap<Int, IntArray>()
        fun link(a: Int, b: Int) {
            for ((p, q) in arrayOf(a to b, b to a)) {
                val l = links.getOrPut(p) { intArrayOf(-1, -1) }
                if (l[0] < 0) l[0] = q else l[1] = q
            }
        }
        for (y in 0 until n - 1) for (x in 0 until n - 1) {
            val i = y * n + x
            val a = grid[i] > h; val b = grid[i + 1] > h; val c = grid[i + n + 1] > h; val d = grid[i + n] > h
            val code = (if (a) 8 else 0) or (if (b) 4 else 0) or (if (c) 2 else 0) or (if (d) 1 else 0)
            if (code == 0 || code == 15) continue
            val top = 2 * i; val bottom = 2 * (i + n); val left = 2 * i + 1; val right = 2 * (i + 1) + 1
            when (code) {
                1, 14 -> link(left, bottom)
                2, 13 -> link(bottom, right)
                3, 12 -> link(left, right)
                4, 11 -> link(top, right)
                6, 9 -> link(top, bottom)
                7, 8 -> link(left, top)
                else -> {
                    // Zadelpunt: het gemiddelde bepaalt welke hoeken samenhoren.
                    val up = (grid[i] + grid[i + 1] + grid[i + n] + grid[i + n + 1]) / 4 > h
                    if ((code == 5) == up) { link(left, top); link(bottom, right) } else { link(left, bottom); link(top, right) }
                }
            }
        }
        fun point(edge: Int, out: MutableList<Double>) {
            val i = edge / 2
            val j = if (edge % 2 == 0) i + 1 else i + n
            val t = ((h - grid[i]) / (grid[j] - grid[i])).toDouble().coerceIn(0.0, 1.0)
            out += i % n + if (edge % 2 == 0) t else 0.0
            out += i / n + if (edge % 2 == 0) 0.0 else t
        }
        val lines = ArrayList<Line>()
        val seen = HashSet<Int>()
        fun walk(start: Int) {
            val points = ArrayList<Double>()
            var previous = -1
            var current = start
            while (current >= 0 && seen.add(current)) {
                point(current, points)
                val l = links.getValue(current)
                val next = if (l[0] != previous) l[0] else l[1]
                previous = current
                current = next
            }
            if (current == start && points.size > 4) point(start, points)
            if (points.size >= 4) lines += Line(height, points.toDoubleArray())
        }
        // Eerst de open lijnen vanaf hun uiteinde, dan wat overblijft: gesloten ringen.
        links.keys.filter { links.getValue(it)[1] < 0 }.forEach { if (it !in seen) walk(it) }
        links.keys.forEach { if (it !in seen) walk(it) }
        return lines
    }
}
