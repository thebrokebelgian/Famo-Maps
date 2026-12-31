package be.thebrokebelgian.famomaps

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max

/** Waar je bent op de route, en wat er nu komt. */
data class Progress(val along: Double, val offset: Double, val next: Turn, val toNext: Double, val after: Turn?, val left: Double, val seconds: Int, val arrived: Boolean, val onRoute: Boolean)

/**
 * Volgt een route: plaatst elke gps-positie op de lijn, bepaalt de volgende afslag en beslist wat er gezegd wordt.
 * Bewust zonder Android, zodat alles te testen is.
 */
class Guide(val route: Route) {
    /** [say] is wat nu uitgesproken moet worden; [lost] vraagt om een nieuwe route. */
    class Step(val progress: Progress, val say: String?, val lost: Boolean)

    private var along = 0.0
    private var joined = false
    private var strays = 0
    private var strayedAt = 0L
    private var arrived = false
    private val spoken = HashSet<String>()

    fun update(at: Point, accuracy: Float, speed: Float, time: Long): Step {
        val (m, offset) = locate(at)
        val margin = max(35.0, accuracy * 1.5).coerceAtMost(80.0)
        val near = offset <= margin
        if (near) { along = m; joined = true; strays = 0 } else if (joined) { if (strays++ == 0) strayedAt = time }
        // Drie metingen én vier seconden naast de route: één gps-sprong mag geen nieuwe route uitlokken.
        val lost = joined && !arrived && strays >= 3 && time - strayedAt >= 4000
        val p = progress(offset, near)
        val say = when {
            arrived -> null
            p.arrived -> { arrived = true; "Je bent er." }
            !near -> if (!joined && spoken.add("start")) "Ga naar de route." else null
            else -> speech(p, speed)
        }
        return Step(p, listOfNotNull(say, if (near && !arrived) node() else null).joinToString(" ").ifEmpty { null }, lost)
    }

    /** Meldt een knooppunt vlak voor je er bent, met het nummer dat je daarna volgt. */
    private fun node(): String? {
        val i = route.nodes.indexOfLast { it.at - NODE <= along }
        if (i < 0 || i <= announced) return null
        // Wie er midden in de route bij komt, hoort niet eerst alle vorige knooppunten.
        val fresh = along - route.nodes[i].at < 60
        announced = i
        if (!fresh) return null
        val next = route.nodes.getOrNull(i + 1)
        // Op het bord staat 03, maar je zegt drie.
        fun say(n: NodeMark) = n.number.trimStart('0').ifEmpty { "0" }
        return "Knooppunt ${say(route.nodes[i])}. " + if (next != null) "Volg ${say(next)}." else "Dat is je laatste knooppunt."
    }
    private var announced = -1

    /** Neemt een positie over zonder iets te zeggen: voor dezelfde route die intussen straatnamen kreeg. */
    fun quiet(at: Point) { along = locate(at).first; joined = true; spoken += "na ${progress(0.0, true).next.index}"; announced = route.nodes.indexOfLast { it.at - NODE <= along } }

    private fun progress(offset: Double, near: Boolean): Progress {
        val i = route.turns.indexOfFirst { it.at > along + PASSED || it.side == Side.ARRIVE }
        val next = route.turns[i]
        val left = (route.length - along).coerceAtLeast(0.0)
        return Progress(along, offset, next, (next.at - along).coerceAtLeast(0.0), route.turns.getOrNull(i + 1), left,
            if (route.length > 0) (route.seconds * left / route.length).toInt() else 0, left < ARRIVAL && near, near)
    }

    private fun speech(p: Progress, speed: Float): String? {
        val foot = route.flavour.travel == Travel.FOOT
        // Vooraankondiging en aankondiging schalen mee met je snelheid.
        val v = speed.coerceIn(if (foot) 1.2f else 3f, 14f)
        val early = if (foot) 60.0 else max(120.0, v * 22.0)
        val late = if (foot) 15.0 else max(30.0, v * 6.0)
        val t = p.next
        val id = "${t.index}"
        if (t.side == Side.ARRIVE) return when {
            p.toNext <= early * 1.5 && spoken.add("$id vroeg") -> "Over ${metres(p.toNext)} ben je er."
            else -> first(p)
        }
        val then = p.after?.takeIf { it.side != Side.ARRIVE && it.at - t.at < if (foot) 25 else 60 }?.let { ", en dan ${bare(it)}" }.orEmpty()
        return when {
            p.toNext <= late && spoken.add("$id nu") -> { spoken += "$id vroeg"; t.text() + then + "." }
            // Zo dicht bij de afslag dat de aankondiging zelf zo meteen komt: dan geen dubbele boodschap.
            p.toNext <= early && p.toNext > late * 1.9 && spoken.add("$id vroeg") -> "Over ${metres(p.toNext)} ${t.text().replaceFirstChar { it.lowercase() }}$then."
            else -> first(p)
        }
    }

    /** Na een afslag of bij de start: hoe lang het nu rechtdoor gaat, als dat lang genoeg is om te weten. */
    private fun first(p: Progress): String? {
        if (!spoken.add("na ${p.next.index}")) return null
        val long = if (route.flavour.travel == Travel.FOOT) 250 else 600
        return if (p.toNext > long) "Volg de weg ${metres(p.toNext)}." else null
    }
    private fun bare(t: Turn) = t.copy(street = null).text().replaceFirstChar { it.lowercase() }

    /**
     * Dichtste punt op de lijn. Eerst rond de vorige positie, en aan de start vooraan: bij een lus of een weg heen en terug
     * ligt het einde anders even dichtbij en zou je er meteen zijn.
     */
    private fun locate(at: Point): Pair<Double, Double> {
        val close = nearest(at, along - 60, along + 400, JUMP)
        return if (close.second < 45) close else nearest(at, 0.0, route.length, 0.0)
    }

    /** [jump] maakt verder weggelegen stukken minder aantrekkelijk: per meter langs de route zoveel meter extra afstand. */
    private fun nearest(at: Point, from: Double, to: Double, jump: Double): Pair<Double, Double> {
        val ky = 111_195.0; val kx = ky * cos(Math.toRadians(at.lat))
        var best = 0.0
        var distance = Double.MAX_VALUE
        var score = Double.MAX_VALUE
        val pts = route.points
        for (i in 0 until pts.size - 1) {
            if (route.along[i + 1] < from || route.along[i] > to) continue
            val ax = (pts[i].lon - at.lon) * kx; val ay = (pts[i].lat - at.lat) * ky
            val bx = (pts[i + 1].lon - at.lon) * kx; val by = (pts[i + 1].lat - at.lat) * ky
            val dx = bx - ax; val dy = by - ay
            val len = dx * dx + dy * dy
            val span = route.along[i + 1] - route.along[i]
            // Enkel het deel van dit stuk dat binnen het zoekvenster valt.
            val low = if (span > 0) ((from - route.along[i]) / span).coerceIn(0.0, 1.0) else 0.0
            val high = if (span > 0) ((to - route.along[i]) / span).coerceIn(low, 1.0) else 1.0
            val f = if (len > 0) (-(ax * dx + ay * dy) / len).coerceIn(low, high) else low
            val d = hypot(ax + f * dx, ay + f * dy)
            val m = route.along[i] + f * span
            val cost = d + abs(m - along) * jump
            if (cost < score - .01) { score = cost; distance = d; best = m }
        }
        return best to distance
    }

    companion object {
        private const val PASSED = 4.0
        private const val ARRIVAL = 20.0
        private const val JUMP = .03
        private const val NODE = 35.0

        /** Afstand zoals je ze zegt: "40 meter", "250 meter", "1,3 kilometer". */
        fun metres(m: Double): String = when {
            m < 100 -> "${maxOf(10, Math.round(m / 10).toInt() * 10)} meter"
            m < 975 -> "${Math.round(m / 50).toInt() * 50} meter"
            else -> Math.round(m / 100).let { if (it % 10 == 0L) "${it / 10} kilometer" else "${it / 10},${it % 10} kilometer" }
        }
    }
}
