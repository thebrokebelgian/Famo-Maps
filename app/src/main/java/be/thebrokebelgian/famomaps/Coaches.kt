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
    /** [days]: 1 is maandag. [runs]: minuten na middernacht per halte; na middernacht telt door boven 1440. */
    private class Table(val days: Set<Int>, val back: Boolean, val runs: List<List<Int>>)
    /** [port]: de halte aan de luchthaven. [ways]: de weg tussen de haltes, heen en terug. */
    private class Line(val name: String, val stops: List<Pier>, val port: Int, val from: LocalDate, val until: LocalDate?, val tables: List<Table>, val ways: List<List<List<Point>>>, val note: String)
    private class Run(val id: String, val line: Line, val back: Boolean, val calls: List<Pair<Pier, Instant>>) {
        fun path(i: Int, j: Int): List<Point> = line.ways[if (back) 1 else 0].subList(i, j).flatten()
    }

    private val lines: List<Line> = JSONObject(json).getJSONArray("lijnen").objects().map { o ->
        val name = o.getString("naam")
        Line(name, o.getJSONArray("haltes").lists().map { Pier(it.getString(0), Point(it.getDouble(1), it.getDouble(2)), listOf(name)) }, o.getInt("luchthaven"), LocalDate.parse(o.getString("van")),
            if (o.isNull("tot")) null else LocalDate.parse(o.getString("tot")),
            o.getJSONArray("tijden").objects().map { t -> Table(t.getJSONArray("dagen").numbers().toSet(), t.getBoolean("terug"), t.getJSONArray("ritten").lists().map { it.numbers() }) },
            o.getJSONArray("weg").lists().map { way -> way.lists().map { leg -> leg.lists().map { Point(it.getDouble(0), it.getDouble(1)) } } }, o.getString("nota"))
    }
    val stops: List<Pier> get() = lines.flatMap { it.stops }
    private val made = HashMap<LocalDate, List<Run>>()

    private fun on(day: LocalDate): List<Run> = synchronized(made) { made.getOrPut(day) {
        if (made.size > 8) made.clear()
        lines.filter { day >= it.from && (it.until == null || day <= it.until) }.flatMap { l -> l.tables.filter { day.dayOfWeek.value in it.days }.flatMap { t ->
            val stops = if (t.back) l.stops.reversed() else l.stops
            t.runs.map { r -> Run("$ID-${l.name.replace(' ', '_')}-$day-${if (t.back) "t" else "h"}${r[0]}", l, t.back, stops.zip(r.map { day.atStartOfDay().plusMinutes(it.toLong()).atZone(ZONE).toInstant() })) }
        } }
    } }
    /** De dag ervoor hoort erbij: een rit van 23.59 uur komt pas na middernacht aan. */
    private fun around(t: Instant) = t.atZone(ZONE).toLocalDate().let { d -> listOf(d.minusDays(1), d, d.plusDays(1)) }.flatMap(::on)

    /** De volgende autocars vlak bij [at], hoogstens [count]. */
    fun departures(at: Point, now: Instant, count: Int): List<Departure> = if (stops.none { Geo.metres(it.at, at) < NEAR }) emptyList() else
        around(now).flatMap { r -> r.calls.dropLast(1).filter { (p, t) -> t >= now.minusSeconds(30) && Geo.metres(p.at, at) < NEAR }.map { (p, t) ->
            Departure(Ride.COACH, r.line.name, r.calls.last().first.name.substringBefore(','), Ride.COACH.color, Halt(p.name, p.at, null, t, t), false, false, null, r.id, r.line.name) } }.sortedBy { it.halt.time }.take(count)

    /** Is dit een halte van een autocar? Dan toont het bord enkel die. */
    fun stop(p: Place): Boolean = lines.any { p.detail == "Halte, ${it.name}" }
    fun owns(trip: String?): Boolean = trip?.startsWith(ID) == true
    fun trip(id: String): Train? = Regex("\\d{4}-\\d\\d-\\d\\d").find(id)?.let { d -> on(LocalDate.parse(d.value)).firstOrNull { it.id == id } }?.let { r ->
        Train(r.id, r.line.name, TrainKind.REGIONAL, r.calls.last().first.name.substringBefore(','), r.line.name, r.calls.mapIndexed { i, (p, t) -> Stop(p.name, p.at, t.takeIf { i > 0 }, t.takeIf { i < r.calls.lastIndex }) }, r.path(0, r.calls.lastIndex), false, fixed = true, number = null)
    }
    fun note(line: String): String? = lines.firstOrNull { it.name == line }?.note

    fun find(text: String): List<Place> {
        val words = text.lowercase().replace("-", " ").split(" ").filter { it.length > 1 }
        if (words.isEmpty()) return emptyList()
        return stops.filter { p -> val own = (p.name + " " + p.lines.joinToString(" ")).lowercase().replace("-", " "); words.all { it in "$own autocar bus luchthaven airport shuttle zaventem" } && words.any { it in own } }.map { Place(it.name, it.detail, it.at) }.take(3)
    }

    /**
     * Reizen met één autocar van of naar de luchthaven, te voet naar de halte of met het gewone openbaar vervoer erbij.
     * [other] zoekt dat deel van de reis: van, naar, tijd, en of het de aankomst is.
     */
    suspend fun journeys(from: Point, to: Point, time: Instant, arrive: Boolean, other: suspend (Point, Point, Instant, Boolean) -> List<Journey>): List<Journey> = coroutineScope {
        lines.flatMap { l ->
            val port = l.stops[l.port]; val leaving = walk(from, port.at) <= WALK; val home = walk(to, port.at) <= WALK
            if (leaving == home) return@flatMap emptyList()
            // Het andere eind: de halte in de stad die het dichtst bij je ligt.
            val end = if (leaving) to else from
            val city = l.stops.filterIndexed { i, _ -> i != l.port }.minBy { Geo.metres(it.at, end) }
            if (Geo.metres(city.at, end) > FAR || Geo.metres(city.at, end) > Geo.metres(port.at, end) * 1.3) return@flatMap emptyList()
            val a = if (leaving) port else city; val b = if (leaving) city else port
            val runs = around(time).filter { r -> r.line === l }.mapNotNull { r -> val i = r.calls.indexOfFirst { it.first === a }; val j = r.calls.indexOfFirst { it.first === b }; if (i in 0 until j) Trip(r, i, j) else null }.sortedBy { it.leave }
            listOf(async { if (walk(city.at, end) <= WALK) onFoot(runs, from, to, time, arrive) else joined(runs, from, to, time, arrive, leaving, other) })
        }.awaitAll().flatten()
    }
    private class Trip(val run: Run, val i: Int, val j: Int) { val leave: Instant = run.calls[i].second; val there: Instant = run.calls[j].second; val a: Pier = run.calls[i].first; val b: Pier = run.calls[j].first }

    private fun onFoot(runs: List<Trip>, from: Point, to: Point, time: Instant, arrive: Boolean): List<Journey> {
        val all = runs.map { build(it, listOf(foot(from, it.a.at, "START", it.a.name, it.leave.minusSeconds(walk(from, it.a.at) * 60L + 60))), listOf(foot(it.b.at, to, it.b.name, "END", it.there))) }
        return if (arrive) all.filter { it.end <= time }.takeLast(3) else all.filter { it.start >= time }.take(3)
    }

    private suspend fun joined(runs: List<Trip>, from: Point, to: Point, time: Instant, arrive: Boolean, leaving: Boolean, other: suspend (Point, Point, Instant, Boolean) -> List<Journey>): List<Journey> {
        val found = ArrayList<Pair<Trip, Journey>>()
        fun tail(t: Trip) = listOf(foot(t.b.at, to, t.b.name, "END", t.there))
        fun head(t: Trip) = listOf(foot(from, t.a.at, "START", t.a.name, t.leave.minusSeconds(walk(from, t.a.at) * 60L + 60)))
        if (!leaving) {
            // Eerst trein of bus naar de halte, dan de autocar naar de luchthaven.
            val after = walk(runs.firstOrNull()?.b?.at ?: return emptyList(), to) * 60L
            val last = if (arrive) runs.lastOrNull { it.there.plusSeconds(after) <= time } ?: return emptyList() else null
            for (p in other(from, runs[0].a.at, last?.leave?.minusSeconds(CHANGE) ?: time, arrive)) {
                val t = (if (arrive) runs.filter { it.there.plusSeconds(after) <= time } else runs).firstOrNull { it.leave >= p.end.plusSeconds(CHANGE) } ?: continue
                found += t to build(t, p.legs.renamed(last = t.a.name), tail(t))
            }
            // Meerdere treinen naar dezelfde autocar: de laatste die je haalt volstaat.
            return found.groupBy { it.first }.values.map { g -> g.maxBy { it.second.start }.second }.filter { it.start >= time || arrive }.sortedBy { it.start }.let { if (arrive) it.takeLast(3) else it.take(3) }
        }
        val before = walk(from, runs.firstOrNull()?.a?.at ?: return emptyList()) * 60L + 60
        val first = if (arrive) null else runs.firstOrNull { it.leave.minusSeconds(before) >= time } ?: return emptyList()
        for (p in other(runs[0].b.at, to, first?.there?.plusSeconds(CHANGE) ?: time, arrive)) {
            val t = runs.lastOrNull { it.there.plusSeconds(CHANGE) <= p.start && (arrive || it.leave.minusSeconds(before) >= time) } ?: continue
            found += t to build(t, head(t), p.legs.renamed(first = t.b.name))
        }
        return found.groupBy { it.first }.values.map { g -> g.minBy { it.second.end }.second }.sortedBy { it.start }.let { if (arrive) it.takeLast(3) else it.take(3) }
    }

    private fun build(t: Trip, before: List<Leg>, after: List<Leg>): Journey {
        val r = t.run
        val ride = Leg(Ride.COACH, r.line.name, r.calls.last().first.name.substringBefore(','), r.line.name, Ride.COACH.color, halt(t.a.name, t.a.at, t.leave), halt(t.b.name, t.b.at, t.there),
            r.calls.subList(t.i + 1, t.j).map { (p, v) -> halt(p.name, p.at, v) }, r.path(t.i, t.j), false, false, 0.0, emptyList(), r.id)
        val legs = (before + ride + after).filter { !it.ride.onFoot || it.metres >= 60 }
        return Journey("${r.id}-${t.i}-${t.j}-${legs.first().from.time?.epochSecond}", legs.first().from.time ?: t.leave, legs.last().to.time ?: t.there, legs.count { !it.ride.onFoot } - 1, legs)
    }
    private fun halt(name: String, at: Point, time: Instant) = Halt(name, at, null, time, time)
    private fun foot(a: Point, b: Point, from: String, to: String, time: Instant) = Leg(Ride.WALK, "", null, null, Ride.WALK.color, halt(from, a, time), halt(to, b, time.plusSeconds(walk(a, b) * 60L)), emptyList(), listOf(a, b), false, false, Geo.metres(a, b) * DETOUR, emptyList(), null)
    /** Waar twee delen samenkomen heet het begin of einde van het ene deel naar de halte van de autocar. */
    private fun List<Leg>.renamed(first: String? = null, last: String? = null) = mapIndexed { i, l -> l.copy(if (i == 0 && first != null) l.from.copy(name = first) else l.from, if (i == lastIndex && last != null) l.to.copy(name = last) else l.to) }

    companion object {
        private const val ID = "autocar"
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
