package be.thebrokebelgian.famomaps

import android.content.Context
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** Eén halte uit de tabel: naam, aankomst en vertrek als "10:46", of null. */
data class Row(val name: String, val arrival: String?, val departure: String?)

/**
 * De treinen van GoVolta staan in geen enkele open databron. De app heeft daarom hun dienstregeling en sporen ingebouwd,
 * en haalt hoogstens één keer per dag de tijden van die dag van hun openbare webpagina.
 */
class GoVolta(json: String) {
    private class Line(val route: String, val path: List<Point>, val places: Map<String, Point>, val trains: List<Service>)
    private class Service(val number: String, val back: Boolean, val tables: List<List<Row>>)
    private class Period(val from: LocalDate, val until: LocalDate, val days: Set<Int>)

    private val periods: List<Period>
    private val lines: List<Line>
    /** Tijden van de website: per dag, per treinnummer. Een dag met een lege lijst voor een trein betekent dat die niet rijdt. */
    private val fresh = HashMap<LocalDate, Map<String, List<Row>>>()
    private val asked = HashSet<LocalDate>()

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
    private val made = HashMap<LocalDate, List<Train>>()
    fun live(id: String, news: Map<String, Perron>) { if (news.isNotEmpty() && seen[id].orEmpty() + news != seen[id]) { seen[id] = seen[id].orEmpty() + news; made.clear() } }

    /** De treinen van [day], met de tijden van de website als we die hebben, en live vertraging waar gekend. */
    fun on(day: LocalDate): List<Train> = made.getOrPut(day) { plain(day).map { t -> seen[t.id]?.let { t.with(it) } ?: t } }
    private fun plain(day: LocalDate): List<Train> = lines.flatMap { line ->
        line.trains.mapNotNull { s ->
            val known = fresh[day]?.get(s.number)
            val rows = known ?: periods.indexOfFirst { day in it.from..it.until && day.dayOfWeek.value in it.days }.takeIf { it >= 0 }?.let { s.tables[it] }
            rows?.let { train(line, s, day, it, known == null) }
        }
    }
    /** Alles wat op [now] rijdt of zo dadelijk vertrekt, ook ritten die na middernacht aankomen. */
    fun running(now: Instant): List<Train> { val d = now.atZone(ZONE).toLocalDate(); return (on(d.minusDays(1)) + on(d)).filter { it.spot(now) != null } }
    /** Per trein de eerstvolgende rit die nog niet aangekomen is. */
    fun coming(now: Instant): List<Train> { val d = now.atZone(ZONE).toLocalDate()
        return lines.flatMap { it.trains }.mapNotNull { s -> (-1L..21L).firstNotNullOfOrNull { n -> on(d.plusDays(n)).firstOrNull { it.number == s.number && it.end > now } } }.sortedBy { it.start } }

    private fun train(line: Line, s: Service, day: LocalDate, rows: List<Row>, fixed: Boolean): Train? {
        var last = day.atStartOfDay(ZONE).toInstant()
        // Tijden lopen altijd op; een vroeger uur betekent dus de volgende dag.
        fun time(text: String?): Instant? = text?.let { var t = day.atTime(LocalTime.parse(it)).atZone(ZONE).toInstant(); while (t < last) t = t.plusSeconds(86_400); last = t; t }
        val stops = rows.mapNotNull { r -> line.places[r.name]?.let { Stop(r.name, it, time(r.arrival), time(r.departure)) } }
        if (stops.size < 2) return null
        return Train("govolta-${s.number}-$day", "GV ${s.number}", TrainKind.FAST, stops.last().name, "GoVolta", stops, if (s.back) line.path.asReversed().toList() else line.path, false, fixed = fixed)
    }

    fun take(day: LocalDate, html: String) { read(html, day)?.let { fresh[day] = it; made.clear() } }

    /** Haalt de tijden van [day] op, hoogstens één keer per dag en per dag bewaard. Mislukt het, dan gelden de ingebouwde tijden. */
    suspend fun refresh(context: Context, day: LocalDate) {
        if (!asked.add(day)) return
        val prefs = context.getSharedPreferences("govolta", Context.MODE_PRIVATE)
        prefs.getString("$day", null)?.let { take(day, it); return }
        try {
            val html = runInterruptible(Dispatchers.IO) {
                net.newCall(Request.Builder().url("$PAGE?dag=$day").header("User-Agent", Tiles.AGENT).build()).execute().use { r -> if (r.isSuccessful) r.body!!.string() else throw IOException("HTTP ${r.code}") }
            }
            if (read(html, day) != null) { take(day, html); prefs.edit().clear().putString("$day", html.substring(html.indexOf(START).coerceAtLeast(0))).apply() }
        } catch (_: IOException) { asked.remove(day) }
    }

    fun find(id: String): Train? = Regex("\\d{4}-\\d\\d-\\d\\d$").find(id)?.let { d -> on(LocalDate.parse(d.value)).firstOrNull { it.id == id } }

    companion object {
        /** De vertraging van een halte geldt ook voor de haltes erna, tot we beter weten. */
        fun Train.with(news: Map<String, Perron>): Train {
            var late = 0L
            val moved = stops.map { s ->
                val n = news[s.name]
                if (n != null) late = n.delay.toLong()
                s.copy(arrival = s.plannedArrival?.plusSeconds(late), departure = s.plannedDeparture?.plusSeconds(late), track = n?.name?.takeIf { it != "?" }, skipped = n?.cancelled == true)
            }
            return Train(id, line, kind, towards, company, moved, path, true, news.values.any { it.cancelled }, fixed)
        }

        const val PAGE = "https://govolta.nl/dienstregeling"
        val ZONE: ZoneId = ZoneId.of("Europe/Brussels")
        private const val START = "<div class=\"et-tt-route\""
        private val net by lazy { OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build() }
        private val MONTHS = listOf("januari", "februari", "maart", "april", "mei", "juni", "juli", "augustus", "september", "oktober", "november", "december")
        private val NUMBERS = mapOf("AMS-BER" to listOf("327", "328"), "AMS-PAR" to listOf("80", "83"))

        /**
         * Leest de tabellen voor [day]. Rijdt er die dag niets, dan toont de pagina de eerstvolgende rijdag: die tijden horen niet bij [day]
         * en de treinen krijgen een lege lijst. Null als de pagina er anders uitziet dan verwacht.
         */
        fun read(html: String, day: LocalDate): Map<String, List<Row>>? {
            val out = HashMap<String, List<Row>>()
            val date = "${day.dayOfMonth} ${MONTHS[day.monthValue - 1]} ${day.year}"
            html.split(START).drop(1).forEach { block ->
                val route = Regex("data-route=\"([^\"]+)\"").find(block)?.groupValues?.get(1)
                val shown = Regex("Tijden van [a-z]+ (\\d+ [a-z]+ \\d{4})").find(block)?.groupValues?.get(1)
                if (shown == date) Regex("Trein (\\d+)</span></div><table>(.*?)</table>", RegexOption.DOT_MATCHES_ALL).findAll(block).forEach { t ->
                    out[t.groupValues[1]] = Regex("<tr><td>([^<]+)</td><td[^>]*>([\\d:]*)</td><td[^>]*>([\\d:]*)</td></tr>").findAll(t.groupValues[2])
                        .map { Row(it.groupValues[1].replace("&#39;", "'").replace("&amp;", "&"), it.groupValues[2].ifEmpty { null }, it.groupValues[3].ifEmpty { null }) }.toList()
                } else if ("rijdt hier geen trein" in block) NUMBERS[route]?.forEach { out[it] = emptyList() }
            }
            return out.ifEmpty { null }
        }
    }
}
