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
class Guide(val route: Route, /** De route vertrekt van waar je bent. Sta je daar niet, dan klopte de eerste positie niet en is een nieuwe route beter. */ private val own: Boolean = false,
            /** Wat je hoort bij aankomst; null als er nog een stuk reis volgt. */ private val end: String? = "Je bent er.",
            /** Een herberekende route: je eerste knooppunten had je al. */ private val resumed: Boolean = false) {
    /** [say] is wat nu uitgesproken moet worden; [lost] vraagt om een nieuwe route. Bij [doubt] lijk je van de route te gaan, maar is het nog niet zeker: tijd om alvast te rekenen. */
    class Step(val progress: Progress, val say: String?, val lost: Boolean, val doubt: Boolean = false)

    private val car = route.flavour.travel == Travel.CAR
    private var along = 0.0
    private var joined = false
    private var strays = 0
    private var strayedAt = 0L
    private var arrived = false
    private val spoken = HashSet<String>()
    /** Het verste punt dat je al bereikte. */
    private var peak = 0.0

    /** Waar je begint, zolang er nog geen enkele positie is. */
    fun start(): Progress = progress(0.0, true)

    /** Verwerkt een positie. Op een knooppuntenroute hoor je eerst naar welk knooppunt je rijdt, en dan pas de rest. */
    fun update(at: Point, accuracy: Float, speed: Float, time: Long, heading: Float? = null): Step {
        val first = route.nodes.firstOrNull { it.at > along }
        val told = introduced
        if (!told && first != null && silent(progress(0.0, true).next)) spoken += "eerste"
        val s = follow(at, accuracy, speed, time, heading)
        if (told || !s.progress.onRoute || s.progress.arrived) { if (!told) spoken -= "eerste"; return s }
        introduced = true
        val node = route.nodes.firstOrNull { it.at > along } ?: return s
        // Sta je al op het eerste, dan noemt de stem meteen het volgende.
        if (s.say?.startsWith("Rij verder naar knooppunt ${aloud(node)}.") == true) return s
        // Komt er geen afslag meer voor, dan is dit ook de eerste aanwijzing: zeg er dan bij hoe ver.
        val far = if (s.say == null && node.at - along > 100) ", over ${metres(node.at - along)}" else ""
        return Step(s.progress, listOfNotNull((if (resumed) "Het volgende knooppunt is " else "Je eerste knooppunt is ") + aloud(node) + far + ".", s.say).joinToString(" "), s.lost, s.doubt)
    }
    private var introduced = false

    private fun follow(at: Point, accuracy: Float, speed: Float, time: Long, heading: Float?): Step {
        val (m, offset) = locate(at)
        if (accuracy > ROUGH) { vague = true; return rough(m, offset, accuracy, speed) }
        vague = false
        // Wat de stem op goed geluk al zei, mag nog eens zodra we wel weten waar je bent, als die afslag nog moet komen.
        if (guessed.isNotEmpty()) { if (offset < 45) spoken.removeAll(guessed.filter { id -> route.turns.any { it.index == id.substringBefore(' ').toInt() && it.at > m + 15 } }.toSet()); guessed.clear() }
        val margin = max(30.0, accuracy * 1.5).coerceAtMost(75.0)
        val near = offset <= margin
        // Wie een zijstraat inrijdt, is al van de route voor de afstand groot wordt. Je rijrichting verraadt dat vroeger.
        // Te voet is die richting wat grilliger, dus daar moet de meting beter zijn.
        val foot = route.flavour.travel == Travel.FOOT
        val brisk = speed > (if (car) 4f else if (foot) .9f else 2.5f) && accuracy <= (if (foot) 12 else 25)
        val away = near && joined && heading != null && brisk && offset > max(if (foot) 12.0 else 14.0, accuracy.toDouble()) && turned(heading, m)
        if (near && !away) peak = max(peak, m)
        val back = near && !away && joined && heading != null && !foot && speed > 2.5f && m < peak - 45 && abs(angle(heading, m)) > 135
        if (near && !away && !back) { along = m; joined = true; strays = 0 }
        else if (joined || own && offset > max(margin, 50.0)) { if (near) along = m; if (strays++ == 0) strayedAt = time }
        // Een gps-sprong mag geen nieuwe route uitlokken, maar lang wachten is even erg. Rijd je ook een andere richting uit, dan volstaan twee metingen.
        val off = time - strayedAt
        val sure = back || heading != null && speed > 2.5f && offset > max(14.0, accuracy.toDouble()) && turned(heading, m)
        val lost = !arrived && (strays >= 3 && off >= 2000 || strays >= 2 && off >= 900 && sure)
        val doubt = !arrived && strays >= 1
        val p = progress(offset, near)
        val node = if (near && !arrived && !p.arrived) node(speed) else null
        val say = when {
            arrived -> null
            p.arrived -> { arrived = true; end }
            !near -> if (!joined && spoken.add("start")) "Ga naar de route." else null
            else -> speech(p, speed)
        }
        return Step(p, listOfNotNull(node, say).joinToString(" ").ifEmpty { null }, lost, doubt)
    }

    /**
     * Een grove positie, van wifi of zendmasten. Goed genoeg om al te vertrekken, niet om te zeggen dat je fout zit of er al bent.
     * Waar je volgens de route al was, blijft gelden zolang dat binnen de onzekerheid valt.
     */
    private fun rough(m: Double, offset: Double, accuracy: Float, speed: Float): Step {
        val near = offset <= max(80.0, accuracy * 1.3).coerceAtMost(1500.0)
        // Tot een honderdtal meter onzeker kunnen we wel al meeschuiven met waar je naartoe gaat.
        if (near && abs(m - along) > accuracy * (if (accuracy <= 100) .5f else 1f)) along = m
        val p = progress(offset, near).copy(arrived = false)
        if (!near) return Step(p, if (!joined && !own && spoken.add("start")) "Ga naar de route." else null, false)
        if (arrived) return Step(p, null, false)
        // Nog vager: dan enkel de eerste aanwijzing. De volgende zouden op de verkeerde plek komen.
        if (accuracy > 100) return Step(p, if (silent(p.next)) toFirst(p, route.flavour.travel == Travel.FOOT) else if (begun) null else first(p), false)
        val before = spoken.toSet()
        val say = speech(p, speed)
        guessed += (spoken - before).filter { it.endsWith(" nu") || it.endsWith(" vroeg") }
        return Step(p, say, false)
    }
    private var vague = false
    /** Aankondigingen die op een onzekere positie steunden. */
    private val guessed = HashSet<String>()
    /** De stem heeft op deze route al iets gezegd over de weg. */
    private var begun = false
    private fun angle(heading: Float, at: Double) = (heading - route.bearingAt(at) + 540).mod(360.0) - 180
    /** Rijd je een andere kant op dan de route hier, vlak ervoor en vlak erna? */
    private fun turned(heading: Float, at: Double) = listOf(-30.0, 0.0, 30.0).all { abs(angle(heading, (at + it).coerceIn(0.0, route.length))) > 50 }

    /** Dezelfde begeleiding voor dezelfde weg, die intussen straatnamen kreeg. Wat al gezegd is, blijft gezegd. */
    fun named(r: Route): Guide = Guide(r, own, end, resumed).also { g ->
        g.introduced = introduced; g.along = along; g.joined = joined; g.strays = strays; g.strayedAt = strayedAt; g.arrived = arrived; g.peak = peak; g.spoken += spoken; g.guessed += guessed; g.begun = begun; g.vague = vague; g.announced = announced
    }

    /** Het laatste knooppunt waar je op [ahead] meter of minder van bent. Liggen er twee dicht bij elkaar, dan tellen ze toch elk apart. */
    private fun reached(ahead: Double) = route.nodes.withIndex().indexOfLast { (i, n) -> n.at - (if (i == 0) ahead else minOf(ahead, (n.at - route.nodes[i - 1].at) / 2)) <= along }

    /** Vlak voor een knooppunt: naar welk je daarna rijdt. */
    private fun node(speed: Float): String? {
        val i = reached(max(NODE, speed.coerceIn(0f, 14f) * 10.0))
        if (i <= announced) return null
        // Wie er midden in de route bij komt, hoort niet eerst alle vorige knooppunten.
        val fresh = along - route.nodes[i].at < 60
        announced = i
        if (!fresh) return null
        val next = route.nodes.getOrNull(i + 1)
        return if (next != null) "Rij verder naar knooppunt ${aloud(next)}." else if (route.length - route.nodes[i].at < END) null else "Dit is je laatste knooppunt."
    }
    private var announced = -1
    /** Op het bord staat 03, maar je zegt drie. */
    private fun aloud(n: NodeMark) = n.number.trimStart('0').ifEmpty { "0" }

    /**
     * Van het eerste tot het laatste knooppunt volg je de bordjes, dus daar zwijgt de stem over afslagen. De afslag op het eerste
     * knooppunt hoort daar al bij, die op het laatste hoort bij de weg naar je bestemming.
     */
    private fun silent(t: Turn): Boolean {
        val first = route.nodes.firstOrNull() ?: return false
        if (t.side == Side.ARRIVE && route.length - route.nodes.last().at < END) return true
        return t.at > first.at - CROSSING && (announced < route.nodes.lastIndex || t.at < route.nodes.last().at - CROSSING)
    }

    private fun progress(offset: Double, near: Boolean): Progress {
        val i = route.turns.indexOfFirst { it.at > along + PASSED || it.side == Side.ARRIVE }
        val next = route.turns[i]
        val left = (route.length - along).coerceAtLeast(0.0)
        return Progress(along, offset, next, (next.at - along).coerceAtLeast(0.0), route.turns.getOrNull(i + 1), left,
            route.secondsFrom(along), left < (if (car) 35.0 else ARRIVAL) && near, near)
    }

    private fun speech(p: Progress, speed: Float): String? {
        val foot = route.flavour.travel == Travel.FOOT
        // Vooraankondiging en aankondiging schalen mee met je snelheid.
        val v = speed.coerceIn(if (foot) 1.2f else 3f, if (car) 36f else 14f)
        val early = if (foot) 60.0 else max(if (car) 200.0 else 120.0, v * 22.0)
        val late = if (foot) 15.0 else max(30.0, v * 6.0)
        val t = p.next
        val id = "${t.index}"
        if (silent(t)) return toFirst(p, foot)
        if (t.side == Side.ARRIVE) return when {
            p.toNext <= early * 1.5 && spoken.add("$id vroeg") -> "Over ${metres(p.toNext)} ben je er."
            else -> first(p)
        }
        val then = p.after?.takeIf { it.side != Side.ARRIVE && !silent(it) && it.at - t.at < if (foot) 25.0 else if (car) max(80.0, v * 9.0) else 60.0 }?.let { ", en dan ${bare(it)}" }.orEmpty()
        return when {
            p.toNext <= late && spoken.add("$id nu") -> { begun = true; spoken += "$id vroeg"; t.text() + then + "." }
            // Zo dicht bij de afslag dat de aankondiging zelf zo meteen komt: dan geen dubbele boodschap.
            p.toNext <= early && p.toNext > late * 1.9 && spoken.add("$id vroeg") -> { begun = true; "Over ${metres(p.toNext)} ${t.text().replaceFirstChar { it.lowercase() }}$then." }
            // Op de snelweg wil je ruim op tijd van rijstrook wisselen.
            car && v > 21 && p.toNext in 1600.0..2100.0 && spoken.add("$id ver") -> "Over 2 kilometer ${t.text().replaceFirstChar { it.lowercase() }}."
            else -> first(p)
        }
    }

    /** Na een afslag of bij de start: hoe lang het nu rechtdoor gaat, als dat lang genoeg is om te weten. */
    private fun first(p: Progress): String? {
        if (!spoken.add("na ${p.next.index}")) return null
        val long = if (route.flavour.travel == Travel.FOOT) 250 else if (car) 1000 else 600
        val start = !begun
        begun = true
        return if (p.toNext > long) "Volg de weg ${metres(p.toNext)}."
            // Bij de start wil je meteen weten wat er komt, ook als de afslag nog niet vlakbij is.
            else if (start && p.next.side != Side.ARRIVE && p.toNext > 12) "Over ${metres(p.toNext)} ${p.next.text().replaceFirstChar { it.lowercase() }}."
            else null
    }
    /** Geen afslag meer voor het eerste knooppunt: hoe ver het nog is, als dat lang genoeg is om te weten. */
    private fun toFirst(p: Progress, foot: Boolean): String? {
        val node = route.nodes.first()
        val left = node.at - p.along
        if (announced >= 0 || left <= 0 || !spoken.add("eerste")) return null
        return if (left > if (foot) 100 else 200) "Volg de weg ${metres(left)} tot knooppunt ${aloud(node)}." else null
    }
    private fun bare(t: Turn) = t.copy(street = null).text().replaceFirstChar { it.lowercase() }

    /**
     * Dichtste punt op de lijn. Eerst rond de vorige positie, en aan de start vooraan: bij een lus of een weg heen en terug
     * ligt het einde anders even dichtbij en zou je er meteen zijn.
     */
    private fun locate(at: Point): Pair<Double, Double> {
        // Na een onzekere positie kan je evengoed een heel stuk terug zitten.
        val close = nearest(at, along - (if (vague) 400 else 60), along + 400, JUMP)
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
        /** Onnauwkeuriger dan dit, in meter, zegt een meting niet aan welke kant van het kruispunt je staat. */
        const val ROUGH = 60f
        /** Zo ver voor een knooppunt hoor je het volgende, of tien seconden als je snel rijdt. */
        private const val NODE = 50.0
        /** Een afslag die zo dicht bij een knooppunt ligt, is de afslag op het knooppunt zelf. */
        private const val CROSSING = 15.0
        /** Ligt het laatste knooppunt zo dicht bij het einde, dan is "Je bent er." genoeg. */
        private const val END = 60.0

        /** Afstand zoals je ze zegt: "40 meter", "250 meter", "1,3 kilometer". */
        fun metres(m: Double): String = when {
            m < 100 -> "${maxOf(10, Math.round(m / 10).toInt() * 10)} meter"
            m < 975 -> "${Math.round(m / 50).toInt() * 50} meter"
            else -> Math.round(m / 100).let { if (it % 10 == 0L) "${it / 10} kilometer" else "${it / 10},${it % 10} kilometer" }
        }
    }
}
