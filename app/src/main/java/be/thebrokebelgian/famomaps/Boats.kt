package be.thebrokebelgian.famomaps

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/** Een aanlegplaats in Antwerpen. [lines] zijn de boten die er stoppen. */
class Pier(val name: String, val at: Point, val lines: List<String>) { val detail: String get() = "Halte, " + lines.joinToString(" en ") }

/**
 * DeWaterbus en het Sint-Annaveer in Antwerpen. Hun dienstregeling zit in de app (zie tools/veren.py), want de reisplanner kent ze niet.
 * Live vertraging is er niet. Zonder Android, dus te testen.
 */
class Boats(json: String) {
    private class Period(val from: LocalDate, val until: LocalDate, val week: List<List<String>>, val weekend: List<List<String>>)
    /** Eén afvaart: haltes met hun uur. */
    private class Sailing(val id: String, val line: String, val company: String, val calls: List<Pair<Pier, Instant>>)

    private val bus: List<Pier>
    private val ferry: List<Pier>
    private val tables: Map<String, List<List<List<String>>>>
    private val periods: List<Period>
    private val crossing: Long
    private val river: List<Point>
    private val made = HashMap<LocalDate, List<Sailing>>()
    val piers: List<Pier> get() = bus + ferry

    init {
        val o = JSONObject(json)
        fun JSONArray.texts() = (0 until length()).map(::getString)
        fun JSONArray.lists() = (0 until length()).map(::getJSONArray)
        val w = o.getJSONObject("waterbus"); val v = o.getJSONObject("veer")
        bus = w.getJSONArray("haltes").lists().map { Pier(it.getString(0), Point(it.getDouble(1), it.getDouble(2)), listOf(BUS)) }
        ferry = v.getJSONArray("haltes").lists().map { Pier(it.getString(0), Point(it.getDouble(1), it.getDouble(2)), listOf(FERRY)) }
        tables = listOf("week", "zaterdag", "zondag").associateWith { k -> w.getJSONArray(k).lists().map { way -> way.lists().map { it.texts() } } }
        periods = v.getJSONArray("perioden").let { a -> (0 until a.length()).map(a::getJSONObject) }.map { p ->
            Period(LocalDate.parse(p.getString("van")), LocalDate.parse(p.getString("tot")), p.getJSONArray("week").lists().map { it.texts() }, p.getJSONArray("weekend").lists().map { it.texts() })
        }
        crossing = v.getLong("duur")
        river = o.getJSONArray("schelde").lists().map { Point(it.getDouble(0), it.getDouble(1)) }
    }

    private fun on(day: LocalDate): List<Sailing> = made.getOrPut(day) {
        if (made.size > 6) made.clear()
        val feast = OpeningHours.feast(day, "be"); val n = day.dayOfWeek.value
        fun at(t: String): Instant = day.atTime(LocalTime.parse(t)).atZone(ZONE).toInstant()
        val table = tables.getValue(if (feast || n == 7) "zondag" else if (n == 6) "zaterdag" else "week")
        val buses = table.flatMapIndexed { way, rows -> val stops = if (way == 0) bus else bus.reversed()
            rows.mapIndexed { i, r -> Sailing("$ID-w-$day-$way-$i", BUS, "DeWaterbus", r.withIndex().filter { it.value.isNotEmpty() }.map { stops[it.index] to at(it.value) }) } }
        val p = periods.firstOrNull { day in it.from..it.until }
        val ferries = (if (feast || n >= 6) p?.weekend else p?.week).orEmpty().flatMapIndexed { way, times -> val stops = if (way == 0) ferry else ferry.reversed()
            times.mapIndexed { i, t -> Sailing("$ID-v-$day-$way-$i", FERRY, "Agentschap MDK", listOf(stops[0] to at(t), stops[1] to at(t).plusSeconds(crossing * 60))) } }
        buses + ferries
    }
    private fun days(t: Instant) = t.atZone(ZONE).toLocalDate().let { d -> listOf(d, d.plusDays(1)) }

    /** De volgende afvaarten vlak bij [at], hoogstens [count]. */
    fun departures(at: Point, now: Instant, count: Int): List<Departure> {
        if (piers.none { Geo.metres(it.at, at) < NEAR }) return emptyList()
        return days(now).flatMap(::on).flatMap { s -> s.calls.dropLast(1).filter { (p, t) -> t >= now.minusSeconds(30) && Geo.metres(p.at, at) < NEAR }.map { (p, t) ->
            Departure(Ride.FERRY, s.line, s.calls.last().first.name, Ride.FERRY.color, Halt(p.name, p.at, null, t, t), false, false, null, s.id) } }.sortedBy { it.halt.time }.take(count)
    }

    fun owns(trip: String?): Boolean = trip?.startsWith(ID) == true
    /** Een hele afvaart met al haar haltes. */
    fun trip(id: String): Train? = sailing(id)?.let { s ->
        Train(s.id, s.line, TrainKind.REGIONAL, s.calls.last().first.name, s.company, s.calls.mapIndexed { i, (p, t) -> Stop(p.name, p.at, t.takeIf { i > 0 }, t.takeIf { i < s.calls.lastIndex }) }, s.calls.map { it.first.at }, false, fixed = true, number = null)
    }
    private fun sailing(id: String) = Regex("\\d{4}-\\d\\d-\\d\\d").find(id)?.let { d -> on(LocalDate.parse(d.value)).firstOrNull { it.id == id } }

    fun find(text: String): List<Place> {
        val words = text.lowercase().replace("-", " ").split(" ").filter { it.length > 1 }
        if (words.isEmpty()) return emptyList()
        return piers.filter { p -> val all = (p.name + " " + p.lines.joinToString(" ") + " antwerpen veer boot steen").lowercase().replace("-", " "); words.all { it in all } && words.any { it in (p.name + " " + p.lines.joinToString(" ")).lowercase().replace("-", " ") } }
            .map { Place(it.name, it.detail, it.at) }.take(4)
    }

    /**
     * Reizen met één boot, met stappen ervoor en erna. De wandeltijd is geschat uit de afstand, want er is geen wegennet bij.
     * Enkel als de boot echt iets oplevert: wie vlugger te voet is, krijgt hem niet te zien.
     */
    fun journeys(from: Point, to: Point, time: Instant, arrive: Boolean): List<Journey> {
        fun near(p: Point) = piers.filter { !across(p, it.at) }.map { it to walk(p, it.at) }.filter { it.second <= WALK }.toMap()
        val start = near(from); val end = near(to)
        if (start.isEmpty() || end.isEmpty()) return emptyList()
        // Te voet over de Schelde kan enkel door de Sint-Annatunnel. Het veer mag dan wat trager zijn: niet iedereen wil die roltrappen op.
        val straight = if (across(from, to)) minOf(walk(from, TUNNEL[0]) + walk(TUNNEL[1], to), walk(from, TUNNEL[1]) + walk(TUNNEL[0], to)) + 9 + 15 else walk(from, to)
        val window = if (arrive) time.minusSeconds(3 * 3600)..time else time..time.plusSeconds(3 * 3600)
        val all = (days(window.start) + days(window.endInclusive)).distinct().flatMap(::on).mapNotNull { s ->
            var best: Journey? = null
            for (i in s.calls.indices) for (j in i + 1 until s.calls.size) {
                val (a, t) = s.calls[i]; val (b, u) = s.calls[j]
                val before = start[a] ?: continue; val after = end[b] ?: continue
                val leave = t.minusSeconds(before * 60L + 60); val there = u.plusSeconds(after * 60L)
                if (leave < window.start || there > window.endInclusive || Duration.between(leave, there).toMinutes() >= straight) continue
                if (best == null || there < best.end || there == best.end && leave > best.start) best = journey(s, i, j, from, to, leave, there, before, after)
            }
            best
        }
        // Wat later vertrekt en vroeger aankomt, maakt een andere reis overbodig.
        return all.filter { x -> all.none { it !== x && it.start >= x.start && it.end <= x.end && (it.start > x.start || it.end < x.end) } }.distinctBy { it.start to it.end }.sortedBy { it.start }.let { if (arrive) it.takeLast(5) else it.take(5) }
    }

    /** Liggen [a] en [b] op een andere oever? Dan kruist de lijn ertussen de Schelde een oneven aantal keer. */
    private fun across(a: Point, b: Point): Boolean {
        fun side(p: Point, q: Point, r: Point) = (q.lon - p.lon) * (r.lat - p.lat) - (q.lat - p.lat) * (r.lon - p.lon) > 0
        return river.zipWithNext().count { (p, q) -> side(a, b, p) != side(a, b, q) && side(p, q, a) != side(p, q, b) } % 2 == 1
    }
    private fun journey(s: Sailing, i: Int, j: Int, from: Point, to: Point, leave: Instant, there: Instant, before: Int, after: Int): Journey {
        val (a, t) = s.calls[i]; val (b, u) = s.calls[j]
        fun halt(name: String, at: Point, time: Instant) = Halt(name, at, null, time, time)
        fun walking(x: Halt, y: Halt) = Leg(Ride.WALK, "", null, null, Ride.WALK.color, x, y, emptyList(), listOf(x.at, y.at), false, false, Geo.metres(x.at, y.at) * DETOUR, emptyList(), null)
        val board = halt(a.name, a.at, t); val off = halt(b.name, b.at, u)
        return Journey("${s.id}-$i-$j", leave, there, 0, listOf(walking(halt("START", from, leave), halt(a.name, a.at, leave.plusSeconds(before * 60L))),
            Leg(Ride.FERRY, s.line, s.calls.last().first.name, s.company, Ride.FERRY.color, board, off, s.calls.subList(i + 1, j).map { (p, v) -> halt(p.name, p.at, v) }, s.calls.subList(i, j + 1).map { it.first.at }, false, false, 0.0, emptyList(), s.id),
            walking(halt(b.name, b.at, u), halt("END", to, there))).filter { !it.ride.onFoot || it.metres >= 60 })
    }

    companion object {
        const val BUS = "DeWaterbus"
        const val FERRY = "Sint-Annaveer"
        private const val ID = "boot"
        private const val NEAR = 260.0
        private const val DETOUR = 1.3
        /** Hoe lang je hoogstens naar een steiger stapt, in minuten. */
        private const val WALK = 30
        /** De ingangen van de Sint-Annatunnel, rechter- en linkeroever. */
        private val TUNNEL = listOf(Point(51.2183, 4.3972), Point(51.2211, 4.3893))
        private val ZONE: ZoneId = ZoneId.of("Europe/Brussels")
        private fun walk(a: Point, b: Point) = Math.ceil(Geo.metres(a, b) * DETOUR / 78).toInt()
        /** Wat je moet weten over de uren van [line]. */
        fun note(line: String, day: LocalDate): String = if (line == FERRY) "Gratis, voor voetgangers en fietsers. Uren van het Agentschap MDK; bij drukte vaart het veer doorlopend." + (if (day <= LocalDate.of(2027, 3, 31)) " Tot eind maart 2027 meert het aan bij de Cruiseterminal, vlak bij het Steenplein." else "")
            else "Uren van DeWaterbus, geldig vanaf 1 november 2026. Je hebt een ticket nodig. Er zijn geen live gegevens."
    }
}
