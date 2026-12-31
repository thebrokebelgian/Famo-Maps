package be.thebrokebelgian.famomaps

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONObject

/** Eén halte uit de tabel: naam, aankomst en vertrek als "10:46", of null. */
data class Row(val name: String, val arrival: String?, val departure: String?)

/**
 * De treinen van GoVolta. Hun dienstregeling en sporen zitten in de app, zodat ze ook zonder internet op de kaart staan.
 * Daarbovenop komen de tijden, sporen en vertraging van die dag: uit de open data van de Nederlandse spoorwegen (via Transitous), en in België van iRail.
 */
class GoVolta(json: String) {
    private class Line(val route: String, val path: List<Point>, val places: Map<String, Point>, val trains: List<Service>)
    private class Service(val number: String, val back: Boolean, val tables: List<List<Row>>)
    private class Period(val from: LocalDate, val until: LocalDate, val days: Set<Int>)

    private val periods: List<Period>
    private val lines: List<Line>
    init {
        val o = JSONObject(json)
        periods = o.getJSONArray("perioden").let { a -> (0 until a.length()).map(a::getJSONObject) }.map { p ->
            Period(LocalDate.parse(p.getString("van")), LocalDate.parse(p.getString("tot")), p.getJSONArray("dagen").let { d -> (0 until d.length()).map(d::getInt).toSet() })
        }
        lines = o.getJSONArray("lijnen").let { a -> (0 until a.length()).map(a::getJSONObject) }.map { l ->
            val places = l.getJSONObject("haltes").let { h -> h.keys().asSequence().associateWith { k -> h.getJSONArray(k).let { Point(it.getDouble(0), it.getDouble(1)) } } }
            Line(l.getString("route"), Transit.decode(l.getString("pad"), 5), places, l.getJSONArray("treinen").let { t -> (0 until t.length()).map(t::getJSONObject) }.map { t ->
                Service(t.getString("nr"), t.getBoolean("terug"), t.getJSONArray("tijden").let { x -> (0 until x.length()).map { i -> x.getJSONArray(i).let { y ->
                    (0 until y.length()).map { k -> y.getJSONArray(k).let { r -> Row(r.getString(0), r.getString(1).ifEmpty { null }, r.getString(2).ifEmpty { null }) } } } } })
            })
        }
    }

    /** Live gegevens uit de Belgische stations: per trein, per halte. Eens gekend blijft gekend, ook als de trein daar al weg is. */
    private val seen = HashMap<String, Map<String, Perron>>()
    private val trips = HashMap<String, Train>()
    private val made = HashMap<LocalDate, List<Train>>()
    /** De rit zoals ze vandaag in de Nederlandse open data staat. */
    fun today(id: String, trip: Train) { trips[id] = trip; made.clear() }
    fun live(id: String, news: Map<String, Perron>) { if (news.isNotEmpty() && seen[id].orEmpty() + news != seen[id]) { seen[id] = seen[id].orEmpty() + news; made.clear() } }

    /** De treinen van [day], met de tijden van de website als we die hebben, en live vertraging waar gekend. */
    fun on(day: LocalDate): List<Train> = made.getOrPut(day) { plain(day).map { t -> (trips[t.id]?.let { t.merge(it) } ?: t).let { m -> seen[t.id]?.let { m.with(it) } ?: m } } }
    private fun plain(day: LocalDate): List<Train> = lines.flatMap { line ->
        line.trains.mapNotNull { s ->
            val rows = periods.indexOfFirst { day in it.from..it.until && day.dayOfWeek.value in it.days }.takeIf { it >= 0 }?.let { s.tables[it] }
            rows?.let { train(line, s, day, it) }
        }
    }
    /** Alles wat op [now] rijdt of zo dadelijk vertrekt, ook ritten die na middernacht aankomen. */
    fun running(now: Instant): List<Train> { val d = now.atZone(ZONE).toLocalDate(); return (on(d.minusDays(1)) + on(d)).filter { it.spot(now) != null } }
    /** Per trein de eerstvolgende rit die nog niet aangekomen is. */
    fun coming(now: Instant): List<Train> { val d = now.atZone(ZONE).toLocalDate()
        return lines.flatMap { it.trains }.mapNotNull { s -> (-1L..21L).firstNotNullOfOrNull { n -> on(d.plusDays(n)).firstOrNull { it.number == s.number && it.end > now } } }.sortedBy { it.start } }

    private fun train(line: Line, s: Service, day: LocalDate, rows: List<Row>): Train? {
        var last = day.atStartOfDay(ZONE).toInstant()
        // Tijden lopen altijd op; een vroeger uur betekent dus de volgende dag.
        fun time(text: String?): Instant? = text?.let { var t = day.atTime(LocalTime.parse(it)).atZone(ZONE).toInstant(); while (t < last) t = t.plusSeconds(86_400); last = t; t }
        val stops = rows.mapNotNull { r -> line.places[r.name]?.let { Stop(r.name, it, time(r.arrival), time(r.departure)) } }
        if (stops.size < 2) return null
        return Train("govolta-${s.number}-$day", "GV ${s.number}", TrainKind.FAST, stops.last().name, "GoVolta", stops, if (s.back) line.path.asReversed().toList() else line.path, false, fixed = true)
    }

    fun find(id: String): Train? = Regex("\\d{4}-\\d\\d-\\d\\d$").find(id)?.let { d -> on(LocalDate.parse(d.value)).firstOrNull { it.id == id } }

    companion object {
        /**
         * Tijden en sporen van de dag zelf voor de Nederlandse haltes; die herken je aan hun spoor. Buiten Nederland loopt de open data achter op wat GoVolta zelf publiceert:
         * daar gelden de ingebouwde tijden, plus de vertraging van de halte ervoor.
         */
        fun Train.merge(trip: Train): Train {
            var late = 0L
            val moved = stops.map { s ->
                val n = trip.stops.firstOrNull { it.track != null && Geo.metres(it.at, s.at) < 1200 }
                if (n != null) { late = seconds(n.plannedDeparture ?: n.plannedArrival, n.departure ?: n.arrival); s.copy(arrival = n.arrival, departure = n.departure, plannedArrival = n.plannedArrival, plannedDeparture = n.plannedDeparture, track = n.track, skipped = n.skipped) }
                else s.copy(arrival = s.plannedArrival?.plusSeconds(late), departure = s.plannedDeparture?.plusSeconds(late))
            }
            // Wijkt de dienstregeling van de dag zo sterk af dat de volgorde niet meer klopt, dan houden we het bij de ingebouwde.
            if (moved.zipWithNext().any { (a, b) -> (a.departure ?: a.arrival!!) > (b.arrival ?: b.departure!!) }) return this
            return Train(id, line, kind, towards, company, moved, path, trip.live, trip.cancelled, false, number)
        }
        private fun seconds(a: Instant?, b: Instant?) = if (a != null && b != null) b.epochSecond - a.epochSecond else 0

        /** Wat iRail zegt over de Belgische haltes. Die vertraging geldt ook erna, behalve in Nederland als we daar zelf live tijden hebben (haltes met een spoor). */
        fun Train.with(news: Map<String, Perron>): Train {
            var late: Long? = null
            val moved = stops.map { s ->
                val n = news[s.name]
                if (n != null) late = n.delay.toLong()
                val l = late
                if (n == null && (l == null || live && s.track != null)) s
                else s.copy(arrival = s.plannedArrival?.plusSeconds(l ?: 0), departure = s.plannedDeparture?.plusSeconds(l ?: 0), track = n?.name?.takeIf { it != "?" } ?: s.track, skipped = n?.cancelled ?: s.skipped)
            }
            return Train(id, line, kind, towards, company, moved, path, true, cancelled || news.values.any { it.cancelled }, fixed, number)
        }

        const val PAGE = "https://govolta.nl/dienstregeling"
        val ZONE: ZoneId = ZoneId.of("Europe/Brussels")
    }
}
