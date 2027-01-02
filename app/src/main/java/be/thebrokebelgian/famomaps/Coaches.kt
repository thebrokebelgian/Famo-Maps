package be.thebrokebelgian.famomaps

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject

/**
 * Autocars naar de luchthaven die de reisplanner niet kent: Flibco en de Airport Express van De Decker-Van Riet. Hun uren zitten in de app
 * (zie tools/autocar.py). Live vertraging is er niet. Zonder Android, dus te testen.
 */
class Coaches(json: String) {
    /** [times]: per halte aankomst en vertrek, in minuten na middernacht; na middernacht telt door boven 1440. [days]: per dag sinds het begin 1 of 0, of "*" voor elke dag. */
    private class Row(val days: String, val back: Boolean, val times: List<Int>)
    /** [ports]: welke haltes luchthavens zijn. [ways]: de weg tussen de haltes, heen en terug. */
    private class Line(val name: String, val stops: List<Pier>, val ports: Set<Int>, val from: LocalDate, val rows: List<Row>, val ways: List<List<List<Point>>>, val note: String) {
        /** In een reis staat de maatschappij erbij: "Brussel-Zuid" alleen is het station. */
        fun full(p: Pier) = if (',' in p.name) p.name else "${p.name}, $name"
    }
    private class Call(val stop: Pier, val arrival: Instant, val departure: Instant)
    private class Run(val id: String, val line: Line, val back: Boolean, val calls: List<Call>) {
        fun path(i: Int, j: Int): List<Point> = line.ways[if (back) 1 else 0].subList(i, j).flatten()
        val last: String get() = short(calls.last().stop)
        /** Waar hij naartoe gaat, met de andere steden ertussen: wie naar Antwerpen wil, zoekt niet naar "Breda". */
        fun towards(i: Int): String {
            fun city(p: Pier) = p.name.takeWhile { it.isLetter() }
            val known = setOf(city(calls[i].stop), city(calls.last().stop))
            return last + calls.subList(i + 1, calls.size - 1).filter { city(it.stop) !in known }.takeIf { it.isNotEmpty() }?.joinToString(", ", " via ") { short(it.stop) }.orEmpty()
        }
    }

    private val lines: List<Line> = JSONObject(json).getJSONArray("lijnen").objects().map { o ->
        val name = o.getString("naam"); val patterns = o.getJSONArray("patronen").let { a -> (0 until a.length()).map(a::getString) }
        Line(name, o.getJSONArray("haltes").lists().map { Pier(it.getString(0), Point(it.getDouble(1), it.getDouble(2)), listOf(name)) }, o.getJSONArray("luchthavens").numbers().toSet(), LocalDate.parse(o.getString("van")),
            o.getJSONArray("ritten").lists().map { r -> r.numbers().let { Row(patterns[it[0]], it[1] == 1, it.drop(2)) } },
            o.getJSONArray("weg").lists().map { way -> way.lists().map { leg -> leg.lists().map { Point(it.getDouble(0), it.getDouble(1)) } } }, o.getString("nota"))
    }
    /** Elke plek één keer, ook als er meer lijnen of maatschappijen stoppen. */
    val stops: List<Pier> = lines.flatMap { it.stops }.fold(ArrayList<Pier>()) { all, p ->
        val k = all.indexOfFirst { Geo.metres(it.at, p.at) < 80 }
        if (k < 0) all += p else if (p.lines[0] !in all[k].lines) all[k] = Pier(all[k].name, all[k].at, all[k].lines + p.lines)
        all
    }
    private val made = HashMap<LocalDate, List<Run>>()

    private fun on(day: LocalDate): List<Run> = synchronized(made) { made.getOrPut(day) {
        if (made.size > 8) made.clear()
        val zero = day.atStartOfDay(); fun at(m: Int) = zero.plusMinutes(m.toLong()).atZone(ZONE).toInstant()
        lines.flatMapIndexed { k, l -> val n = java.time.temporal.ChronoUnit.DAYS.between(l.from, day).toInt()
            val ahead = l.stops; val back = l.stops.reversed()
            l.rows.withIndex().filter { (_, r) -> n >= 0 && (r.days == "*" || r.days.getOrNull(n) == '1') }.map { (i, r) ->
                Run("$ID-$k-$day-$i", l, r.back, (if (r.back) back else ahead).mapIndexed { h, p -> Call(p, at(r.times[h * 2]), at(r.times[h * 2 + 1])) }) }
        }
    } }
    /** De dag ervoor hoort erbij: een rit van 23.59 uur komt pas na middernacht aan. */
    private fun around(t: Instant) = t.atZone(ZONE).toLocalDate().let { d -> listOf(d.minusDays(1), d, d.plusDays(1)) }.flatMap(::on)

    /** De volgende autocars vlak bij [at], hoogstens [count]. */
    fun departures(at: Point, now: Instant, count: Int): List<Departure> = if (stops.none { Geo.metres(it.at, at) < NEAR }) emptyList() else
        around(now).flatMap { r -> r.calls.withIndex().filter { (i, c) -> i < r.calls.lastIndex && c.departure >= now.minusSeconds(30) && Geo.metres(c.stop.at, at) < NEAR }.map { (i, c) ->
            Departure(Ride.COACH, r.line.name, r.towards(i), Ride.COACH.color, Halt(c.stop.name, c.stop.at, null, c.departure, c.departure), false, false, null, r.id, r.line.name) } }.sortedBy { it.halt.time }.take(count)

    /** Welke autocars stoppen er aan deze halte op de kaart? Leeg als het geen halte van een autocar is. */
    fun at(p: Place): List<String> = stops.firstOrNull { it.detail == p.detail && Geo.metres(it.at, p.at) < 80 }?.lines.orEmpty()
    fun stop(p: Place): Boolean = at(p).isNotEmpty()
    fun owns(trip: String?): Boolean = trip?.startsWith(ID) == true
    fun trip(id: String): Train? = Regex("\\d{4}-\\d\\d-\\d\\d").find(id)?.let { d -> on(LocalDate.parse(d.value)).firstOrNull { it.id == id } }?.let { r ->
        Train(r.id, r.line.name, TrainKind.REGIONAL, r.last, r.line.name, r.calls.mapIndexed { i, c -> Stop(c.stop.name, c.stop.at, c.arrival.takeIf { i > 0 }, c.departure.takeIf { i < r.calls.lastIndex }) }, r.path(0, r.calls.lastIndex), false, fixed = true, number = null)
    }
    fun note(line: String): String? = lines.firstOrNull { it.name == line }?.note

    fun find(text: String): List<Place> {
        val words = text.lowercase().replace("-", " ").split(" ").filter { it.length > 1 }
        if (words.isEmpty()) return emptyList()
        fun plain(t: String) = t.lowercase().replace("-", " ")
        return stops.filter { p ->
            val brand = plain(p.lines.joinToString(" ") + " autocar shuttle"); val own = plain(p.name)
            // Enkel de naam van de stad volstaat niet: wie "Brugge" typt, zoekt geen autocar. Een luchthaven wel.
            words.all { it in "$own $brand bus luchthaven" } && (words.any { it.length > 3 && it in brand } || "airport" in own && words.any { it == "airport" || it == "luchthaven" })
        }.map { Place(it.name, it.detail, it.at) }.take(4)
    }

    /**
     * Reizen met één autocar van of naar de luchthaven, te voet naar de halte of met het gewone openbaar vervoer erbij.
     * [other] zoekt dat deel van de reis: van, naar, tijd, en of het de aankomst is.
     */
    suspend fun journeys(from: Point, to: Point, time: Instant, arrive: Boolean, other: suspend (Point, Point, Instant, Boolean) -> List<Journey>): List<Journey> = coroutineScope {
        fun near(a: Point, b: Point) = walk(a, b) <= WALK
        class Way(val runs: List<Trip>, val leaving: Boolean, val off: Double)
        val found = ArrayList<Way>(); val direct = ArrayList<Journey>()
        for (l in lines) for (port in l.ports.map { l.stops[it] }) {
            val leaving = near(from, port.at); if (leaving == near(to, port.at)) continue
            val end = if (leaving) to else from
            fun runs(city: Pier): List<Trip> { val a = if (leaving) port else city; val b = if (leaving) city else port
                return around(time).filter { it.line === l }.mapNotNull { r -> val i = r.calls.indexOfFirst { it.stop === a }; val j = r.calls.indexOfFirst { it.stop === b }; if (i in 0 until j) Trip(r, i, j) else null }.sortedBy { it.leave } }
            val close = l.stops.filter { it !== port && near(it.at, end) }.minByOrNull { Geo.metres(it.at, end) }
            if (close != null) { direct += onFoot(runs(close), from, to, time, arrive); continue }
            // Geen halte vlakbij: de halte in een stad die het dichtst bij je ligt.
            val city = l.stops.filterIndexed { i, _ -> i !in l.ports }.minBy { Geo.metres(it.at, end) }; val off = Geo.metres(city.at, end)
            if (off <= FAR && off <= Geo.metres(port.at, end) * 1.3) found += Way(runs(city), leaving, off)
        }
        // Elke lijn kost een vraag aan de reisplanner: enkel de twee dichtste. Is er een rechtstreekse, dan nog één: met de trein naar een drukkere lijn ben je er soms vroeger.
        val more = found.sortedBy { it.off }.take(if (direct.isEmpty()) 2 else 1).map { w -> async { joined(w.runs, from, to, time, arrive, w.leaving, other) } }.awaitAll().flatten()
        (direct + more).distinctBy { it.id }
    }
    private class Trip(val run: Run, val i: Int, val j: Int) { val leave: Instant = run.calls[i].departure; val there: Instant = run.calls[j].arrival; val a: Pier = run.calls[i].stop; val b: Pier = run.calls[j].stop; val nameA = run.line.full(a); val nameB = run.line.full(b) }

    private fun onFoot(runs: List<Trip>, from: Point, to: Point, time: Instant, arrive: Boolean): List<Journey> {
        val all = runs.map { build(it, listOf(foot(from, it.a.at, "START", it.nameA, it.leave.minusSeconds(walk(from, it.a.at) * 60L + 60))), listOf(foot(it.b.at, to, it.nameB, "END", it.there))) }
        return if (arrive) all.filter { it.end <= time }.takeLast(3) else all.filter { it.start >= time }.take(3)
    }

    private suspend fun joined(runs: List<Trip>, from: Point, to: Point, time: Instant, arrive: Boolean, leaving: Boolean, other: suspend (Point, Point, Instant, Boolean) -> List<Journey>): List<Journey> {
        val found = ArrayList<Pair<Trip, Journey>>()
        fun tail(t: Trip) = listOf(foot(t.b.at, to, t.nameB, "END", t.there))
        fun head(t: Trip) = listOf(foot(from, t.a.at, "START", t.nameA, t.leave.minusSeconds(walk(from, t.a.at) * 60L + 60)))
        if (!leaving) {
            // Eerst trein of bus naar de halte, dan de autocar naar de luchthaven.
            val after = walk(runs.firstOrNull()?.b?.at ?: return emptyList(), to) * 60L
            val last = if (arrive) runs.lastOrNull { it.there.plusSeconds(after) <= time } ?: return emptyList() else null
            for (p in other(from, runs[0].a.at, last?.leave?.minusSeconds(CHANGE) ?: time, arrive)) {
                val t = (if (arrive) runs.filter { it.there.plusSeconds(after) <= time } else runs).firstOrNull { it.leave >= p.end.plusSeconds(CHANGE) } ?: continue
                found += t to build(t, p.legs.renamed(last = t.nameA), tail(t))
            }
            // Meerdere treinen naar dezelfde autocar: de laatste die je haalt volstaat.
            return found.groupBy { it.first }.values.map { g -> g.maxBy { it.second.start }.second }.filter { it.start >= time || arrive }.sortedBy { it.start }.let { if (arrive) it.takeLast(3) else it.take(3) }
        }
        val before = walk(from, runs.firstOrNull()?.a?.at ?: return emptyList()) * 60L + 60
        val first = if (arrive) null else runs.firstOrNull { it.leave.minusSeconds(before) >= time } ?: return emptyList()
        for (p in other(runs[0].b.at, to, first?.there?.plusSeconds(CHANGE) ?: time, arrive)) {
            val t = runs.lastOrNull { it.there.plusSeconds(CHANGE) <= p.start && (arrive || it.leave.minusSeconds(before) >= time) } ?: continue
            found += t to build(t, head(t), p.legs.renamed(first = t.nameB))
        }
        return found.groupBy { it.first }.values.map { g -> g.minBy { it.second.end }.second }.sortedBy { it.start }.let { if (arrive) it.takeLast(3) else it.take(3) }
    }

    private fun build(t: Trip, before: List<Leg>, after: List<Leg>): Journey {
        val r = t.run
        val ride = Leg(Ride.COACH, r.line.name, r.last, r.line.name, Ride.COACH.color, halt(t.nameA, t.a.at, t.leave), halt(t.nameB, t.b.at, t.there),
            r.calls.subList(t.i + 1, t.j).map { halt(it.stop.name, it.stop.at, it.arrival) }, r.path(t.i, t.j), false, false, 0.0, emptyList(), r.id)
        val legs = (before + ride + after).filter { !it.ride.onFoot || it.metres >= 60 }
        return Journey("${r.id}-${t.i}-${t.j}-${legs.first().from.time?.epochSecond}", legs.first().from.time ?: t.leave, legs.last().to.time ?: t.there, legs.count { !it.ride.onFoot } - 1, legs)
    }
    private fun halt(name: String, at: Point, time: Instant) = Halt(name, at, null, time, time)
    private fun foot(a: Point, b: Point, from: String, to: String, time: Instant) = Leg(Ride.WALK, "", null, null, Ride.WALK.color, halt(from, a, time), halt(to, b, time.plusSeconds(walk(a, b) * 60L)), emptyList(), listOf(a, b), false, false, Geo.metres(a, b) * DETOUR, emptyList(), null)
    /** Waar twee delen samenkomen heet het begin of einde van het ene deel naar de halte van de autocar. */
    private fun List<Leg>.renamed(first: String? = null, last: String? = null) = mapIndexed { i, l -> l.copy(if (i == 0 && first != null) l.from.copy(name = first) else l.from, if (i == lastIndex && last != null) l.to.copy(name = last) else l.to) }

    companion object {
        private const val ID = "autocar"
        private fun short(p: Pier) = p.name.substringBefore(',')
        fun own(id: String) = id.startsWith(ID)
        private const val NEAR = 350.0
        private const val DETOUR = 1.3
        /** Hoe lang je hoogstens naar een halte stapt, in minuten. */
        private const val WALK = 25
        /** Tijd om over te stappen, in seconden. */
        private const val CHANGE = 480L
        /** Verder dan dit van de stad zoeken we geen reis met de autocar, in meter. */
        private const val FAR = 160_000.0
        private val ZONE: ZoneId = ZoneId.of("Europe/Brussels")
        private fun walk(a: Point, b: Point) = Math.ceil(Geo.metres(a, b) * DETOUR / 78).toInt()
        /** Past een gevonden reis met de autocar tussen de andere? Hij mag wat later zijn: je betaalt ervoor om niet over te stappen. */
        fun worth(j: Journey, others: List<Journey>): Boolean = others.isEmpty() || j.end <= others.maxOf { it.end }.plusSeconds(3600) && Duration.between(j.start, j.end).toMinutes() <= others.minOf { it.minutes } + 60
        private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)
        private fun JSONArray.lists() = (0 until length()).map(::getJSONArray)
        private fun JSONArray.numbers() = (0 until length()).map(::getInt)
    }
}
