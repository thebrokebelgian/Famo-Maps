package be.thebrokebelgian.famomaps

import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject

/** [changed]: de trein staat vandaag op een ander spoor dan gewoonlijk. */
data class Perron(val name: String, val changed: Boolean, /** Seconden. */ val delay: Int = 0, val cancelled: Boolean = false)

/** Spoor ("?" als het niet gekend is) en vertraging op treinnummer, en van IC's ook op geplande tijd in seconden. */
class Board(val numbers: Map<String, Perron>, private val times: Map<Long, List<Perron>>, /** GoVolta-treinen, ook zonder gekend spoor. */ val goVolta: Map<String, Perron> = emptyMap(),
            /** S-treinen heten op de kaart enkel naar hun lijn; samen met de geplande tijd is dat toch één trein. */ private val lines: Map<Pair<String, Long>, List<Perron>> = emptyMap(),
            /** Geplande tijd per treinnummer, in seconden. */ private val clock: Map<String, Long> = emptyMap()) {
    /** Voor een trein uit andere gegevens dan die van de NMBS: hetzelfde nummer op dezelfde tijd, want een Duitse 313 en een Belgische 313 zijn niet dezelfde. */
    fun exact(number: String, time: Instant): Perron? = numbers[number]?.takeIf { p -> clock[number]?.let { kotlin.math.abs(it - time.epochSecond) <= 240 } == true }
    fun onLine(line: String, time: Instant): Perron? = lines[line to time.epochSecond]?.singleOrNull()

    /**
     * Treinen van en naar Rijsel heten in de dienstregeling IC 197xx, maar rijden vast aan een binnenlandse IC en staan bij iRail onder dat nummer.
     * Alleen als er op die minuut precies één IC is, weten we zeker welke. Anders liever geen spoor dan een fout spoor.
     */
    fun find(number: String, time: Instant): Perron? = numbers[number] ?: if (number.length == 5 && number.startsWith("197")) times[time.epochSecond]?.singleOrNull() else null
}

/**
 * Sporen van NMBS-treinen, live via iRail. De dienstregeling die Transitous krijgt, bevat ze niet.
 * Lukt het niet, dan blijft alles zoals het was: een reis zonder spoor is beter dan geen reis.
 */
class Perrons {
    private val net = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()
    private val quick = net.newBuilder().callTimeout(6, TimeUnit.SECONDS).build()
    private class Kept(val at: Long, val board: Board)
    private val kept = HashMap<String, Kept>()
    private val one = Mutex()
    private var asked = 0L

    /** Wat iRail weet over een GoVolta-trein in de Belgische stations: per halte het spoor en de vertraging. */
    suspend fun goVolta(t: Train): Map<String, Perron> {
        val out = HashMap<String, Perron>()
        for (s in t.stops) {
            val station = GOVOLTA_STOPS[s.name] ?: continue
            board(station, slot(s.plannedDeparture ?: continue), false).goVolta[t.number]?.let { out[s.name] = it }
        }
        return out
    }

    private var places: List<Pair<String, Point>>? = null
    private var placesAt = 0L
    /** Het Belgische station op deze plek, voor treinen uit buitenlandse gegevens. Null buiten België. */
    private suspend fun stationAt(p: Point): String? {
        if (p.lat !in 49.4..51.55 || p.lon !in 2.5..6.45) return null
        val all = one.withLock { places ?: if (System.currentTimeMillis() - placesAt < 120_000) null else { placesAt = System.currentTimeMillis(); try { get("https://api.irail.be/v1/stations?format=json&lang=nl".toHttpUrl())?.let(::stations)?.also { places = it } } catch (_: IOException) { null } catch (_: JSONException) { null } } }
        return all?.map { it.first to Geo.metres(it.second, p) }?.filter { it.second < 600 }?.minByOrNull { it.second }?.first
    }

    /** Vult sporen in België aan voor een buitenlandse trein, zoals Eurostar of ICE. Enkel haltes waar de trein nog moet komen of net was: verder terug kent iRail niets meer. */
    suspend fun abroad(t: Train, now: Instant = Instant.now()): Train {
        val number = t.number ?: return t
        var found = false
        val stops = t.stops.map { s ->
            val time = s.plannedDeparture ?: s.plannedArrival
            if (s.station != null || s.track != null || time == null || time < now.minusSeconds(3600) || time > now.plusSeconds(12 * 3600)) return@map s
            val p = stationAt(s.at)?.let { board(it, slot(time), s.plannedDeparture == null).exact(number, time) } ?: return@map s
            found = true
            s.copy(track = p.name.takeIf { it != "?" }, arrival = s.arrival?.let { a -> maxOf(a, (s.plannedArrival ?: a).plusSeconds(p.delay.toLong())) }, departure = s.departure?.let { d -> maxOf(d, (s.plannedDeparture ?: d).plusSeconds(p.delay.toLong())) })
        }
        return if (found) t.copy(stops, true) else t
    }

    /** De halte met spoor en live tijd, of null als iRail de trein niet kent. */
    suspend fun fill(h: Halt, number: String, arriving: Boolean): Halt? {
        val time = h.planned ?: h.time ?: return null
        val p = if (h.station != null) board(h.station, slot(time), arriving).find(number, time) ?: return null else board(stationAt(h.at) ?: return null, slot(time), arriving).exact(number, time) ?: return null
        val known = p.name != "?"
        return h.copy(track = if (known) p.name else h.track, trackChanged = if (known) p.changed else h.trackChanged, time = time.plusSeconds(p.delay.toLong()), planned = time, skipped = p.cancelled)
    }

    /** Welke treinen nu naar [station] rijden, met hun vertraging. */
    suspend fun arriving(station: String, now: Instant): Board = board(station, Instant.ofEpochSecond((now.epochSecond - 900) / 300 * 300), true)

    /** Zo lang slaan we de ritten van iRail over nadat ze niet antwoordden. De borden van de stations werken dan meestal nog wel. */
    private var ridesAgain = 0L

    /** Een hele NMBS-rit met vertraging en spoor per halte; null als iRail ze niet kent. */
    suspend fun ride(t: Train): Train? {
        if (t.number == null || t.stops.none { it.station != null }) return null
        return (if (System.currentTimeMillis() < ridesAgain) null else whole(t)) ?: pieces(t, Instant.now())
    }

    /** Dezelfde rit, halte per halte samengesteld uit de borden van de stations. */
    private suspend fun pieces(t: Train, now: Instant): Train? {
        val seen = HashMap<Int, Perron>()
        for (i in coming(t, now) { true }) arrival(t, i)?.let { seen[i] = it }
        return fromBoards(t, seen)
    }
    /** Haltes waarvan het bord nog iets kan zeggen, de eerstvolgende eerst en hoogstens [STOPS]: elk bord is een vraag aan iRail. */
    private fun coming(t: Train, now: Instant, wanted: (Stop) -> Boolean) = t.stops.indices.filter { i -> val s = t.stops[i]; s.station != null && wanted(s) && (s.plannedArrival ?: s.plannedDeparture)?.let { it > now.minusSeconds(1800) && it < now.plusSeconds(12 * 3600) } == true }.take(STOPS)

    private suspend fun whole(t: Train): Train? {
        val url = "https://api.irail.be/v1/vehicle".toHttpUrl().newBuilder().addQueryParameter("id", "BE.NMBS.${t.line.substringBefore(' ')}${t.number}")
            .addQueryParameter("date", t.start.atZone(brussels).format(DateTimeFormatter.ofPattern("ddMMyy"))).addQueryParameter("lang", "nl").addQueryParameter("format", "json").build()
        val text = try { one.withLock { get(url, quick) } ?: return null } catch (_: IOException) { ridesAgain = System.currentTimeMillis() + 120_000; return null }
        val found = try { ride(t, text) } catch (_: JSONException) { null } ?: return null
        if (!overnight(t.start, Instant.now())) return found
        // Na middernacht staan spoor en vertraging niet meer in de rit van gisteren. Het bord van de volgende halte kent de vertraging nog.
        val next = t.stops.indexOfFirst { s -> (s.plannedDeparture ?: s.plannedArrival)?.let { it > Instant.now().minusSeconds(600) } == true && s.station != null }
        val push = (arrival(t, next) ?: return found).delay.toLong()
        return if (push <= 0) found else found.copy(found.stops.mapIndexed { i, s -> if (i < next) s else s.copy(arrival = s.plannedArrival?.plusSeconds(push), departure = s.plannedDeparture?.plusSeconds(push)) })
    }
    private suspend fun arrival(t: Train, i: Int): Perron? {
        val s = t.stops.getOrNull(i) ?: return null
        val time = s.plannedArrival ?: s.plannedDeparture ?: return null
        return board(s.station ?: return null, slot(time), s.plannedArrival != null).exact(t.number ?: return null, time)
    }

    /** Sporen die in de rit zelf ontbreken, uit het bord van elk station. Na middernacht is dat zo bij elke trein die gisteren vertrok. */
    suspend fun missing(t: Train, now: Instant): Map<Int, String> {
        val out = HashMap<Int, String>()
        for (i in coming(t, now) { it.track == null }) arrival(t, i)?.name?.takeIf { it != "?" }?.let { out[i] = it }
        return out
    }

    private suspend fun get(url: HttpUrl, client: OkHttpClient = net): String? {
        delay(350 - (System.currentTimeMillis() - asked).coerceIn(0, 350))
        asked = System.currentTimeMillis()
        return runInterruptible(Dispatchers.IO) { client.newCall(Request.Builder().url(url).header("User-Agent", AGENT).build()).execute().use { if (it.code >= 500) throw IOException("HTTP ${it.code}"); if (it.isSuccessful) it.body!!.string() else null } }
    }
    private fun slot(time: Instant) = Instant.ofEpochSecond(time.epochSecond / 1800 * 1800)

    /** Eén bord per station en per half uur, een minuut lang bewaard. Vragen gaan één voor één, om iRail niet te belasten. */
    private suspend fun board(station: String, from: Instant, arriving: Boolean): Board = one.withLock {
        val url = url(station, from, arriving)
        val now = System.currentTimeMillis()
        kept.values.removeAll { now - it.at > 60_000 }
        kept[url.toString()]?.let { return it.board }
        val board = try { get(url)?.let(::read) ?: NONE } catch (_: IOException) { NONE } catch (_: JSONException) { NONE }
        kept[url.toString()] = Kept(now, board)
        board
    }

    companion object {
        private const val AGENT = "FamoMaps/${BuildConfig.VERSION_NAME} (Android; open source)"
        private val GOVOLTA_STOPS = mapOf("Antwerpen-Centraal" to "8821006", "Gent-Sint-Pieters" to "8892007")
        private val brussels = ZoneId.of("Europe/Brussels")

        fun url(station: String, time: Instant, arriving: Boolean): HttpUrl = time.atZone(brussels).let { t ->
            "https://api.irail.be/v1/liveboard".toHttpUrl().newBuilder().addQueryParameter("id", "BE.NMBS.00$station")
                .addQueryParameter("date", t.format(DateTimeFormatter.ofPattern("ddMMyy"))).addQueryParameter("time", t.format(DateTimeFormatter.ofPattern("HHmm")))
                .addQueryParameter("arrdep", if (arriving) "arrival" else "departure").addQueryParameter("lang", "nl").addQueryParameter("format", "json").build()
        }

        private const val STOPS = 14

        /** Legt sporen en vertraging uit losse borden over de rit, per nummer van de halte. Null als geen enkel bord de trein kent. */
        fun fromBoards(t: Train, seen: Map<Int, Perron>): Train? {
            if (seen.isEmpty()) return null
            var last = Instant.MIN
            return t.copy(t.stops.mapIndexed { i, s ->
                val p = seen[i] ?: return@mapIndexed s
                fun at(time: Instant?) = time?.plusSeconds(p.delay.toLong())?.let { maxOf(it, last) }?.also { last = it }
                s.copy(arrival = at(s.plannedArrival), departure = at(s.plannedDeparture), track = p.name.takeIf { it != "?" } ?: s.track, skipped = p.cancelled)
            }, true, t.cancelled || seen.values.any { it.cancelled })
        }

        /** Vertrok de trein voor middernacht, en is het nu de dag erna? */
        fun overnight(start: Instant, now: Instant) = start.atZone(brussels).toLocalDate() < now.atZone(brussels).toLocalDate()

        private val NONE = Board(emptyMap(), emptyMap())

        /** Enkel Belgische stations: hun nummer begint met 88. */
        fun stations(json: String): List<Pair<String, Point>> = JSONObject(json).getJSONArray("station").let { a -> (0 until a.length()).map(a::getJSONObject) }.mapNotNull { o ->
            val id = o.optString("id").takeLast(7); val x = o.optString("locationX").toDoubleOrNull(); val y = o.optString("locationY").toDoubleOrNull()
            if (id.startsWith("88") && x != null && y != null) id to Point(y, x) else null
        }

        fun read(json: String): Board {
            val o = JSONObject(json)
            val list = o.optJSONObject("departures")?.optJSONArray("departure") ?: o.optJSONObject("arrivals")?.optJSONArray("arrival") ?: return NONE
            val numbers = HashMap<String, Perron>()
            val times = HashMap<Long, MutableList<Perron>>()
            val volta = HashMap<String, Perron>()
            val lines = HashMap<Pair<String, Long>, MutableList<Perron>>()
            val clock = HashMap<String, Long>()
            (0 until list.length()).map(list::getJSONObject).forEach { d ->
                val vehicle = d.optJSONObject("vehicleinfo")
                val info = d.optJSONObject("platforminfo")
                // Een IC zonder spoor telt mee, zodat find() niet ten onrechte denkt dat er maar één is.
                val perron = Perron((info?.optString("name")?.ifBlank { null } ?: d.optString("platform")).ifBlank { "?" }, info?.optString("normal") == "0", d.optString("delay").toIntOrNull() ?: 0, d.optString("canceled").let { it.isNotEmpty() && it != "0" })
                // GoVolta apart houden: GV 80 en IC 80 zijn twee verschillende treinen.
                val own = Regex("\\bGV ?(\\d+)$").find(vehicle?.optString("shortname")?.ifBlank { null } ?: d.optString("vehicle"))
                if (own != null) volta[own.groupValues[1]] = perron
                else Regex("\\d+$").find(vehicle?.optString("number")?.ifBlank { null } ?: d.optString("vehicle"))?.value?.let { numbers[it] = perron; clock[it] = d.optLong("time") }
                vehicle?.optString("type")?.takeIf { it.startsWith("S") }?.let { lines.getOrPut(it to d.optLong("time")) { ArrayList() } += perron }
                if (vehicle?.optString("type") == "IC") times.getOrPut(d.optLong("time")) { ArrayList() } += perron
            }
            return Board(numbers, times.filterValues { v -> v.none { it.name == "?" } }, volta, lines, clock)
        }

        /** Legt de live tijden van iRail over de haltes van [t]. */
        fun ride(t: Train, json: String): Train? {
            val list = JSONObject(json).optJSONObject("stops")?.optJSONArray("stop") ?: return null
            val news = (0 until list.length()).map(list::getJSONObject).associateBy { o -> o.optJSONObject("stationinfo")?.optString("id").orEmpty().takeLast(7) }
            var known = 0
            val stops = t.stops.map { s ->
                val n = s.station?.let(news::get) ?: return@map s
                known++
                fun late(key: String) = n.optString(key).toLongOrNull() ?: 0
                fun yes(key: String) = n.optString(key).let { it.isNotEmpty() && it != "0" }
                val arrival = s.plannedArrival?.plusSeconds(late("arrivalDelay"))
                val departure = s.plannedDeparture?.plusSeconds(late("departureDelay"))?.let { if (arrival != null && it < arrival) arrival else it }
                s.copy(arrival = arrival, departure = departure, track = n.optString("platform").takeIf { it.isNotBlank() && it != "?" } ?: s.track,
                    skipped = (s.plannedArrival == null || yes("arrivalCanceled")) && (s.plannedDeparture == null || yes("departureCanceled")))
            }
            return if (known < 2) null else t.copy(stops = stops, live = true, cancelled = t.cancelled || stops.any { it.skipped })
        }
    }
}
