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
            /** S-treinen heten op de kaart enkel naar hun lijn; samen met de geplande tijd is dat toch één trein. */ private val lines: Map<Pair<String, Long>, List<Perron>> = emptyMap()) {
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
    private class Kept(val at: Long, val board: Board)
    private val kept = HashMap<String, Kept>()
    private val one = Mutex()
    private var asked = 0L

    suspend fun fill(j: Journey): Journey {
        val seen = j.legs.map { l -> if (l.ride != Ride.TRAIN || l.number == null) l else {
            val from = fill(l.from, l.number, false); val to = fill(l.to, l.number, true)
            l.copy(from ?: l.from, to ?: l.to, l.live || from != null || to != null, l.cancelled || from?.skipped == true || to?.skipped == true)
        } }
        // Kom je later aan, dan schuift ook het stappen erna op. Zo zien we of je de volgende overstap nog haalt.
        var push = 0L
        val legs = seen.mapIndexed { i, l ->
            if (l.ride.onFoot) l.copy(l.from.later(push), l.to.later(push)) else { push = seconds(j.legs[i].to.time, l.to.time); l }
        }
        return j.copy(legs, j.end.plusSeconds(push))
    }
    private fun seconds(a: Instant?, b: Instant?) = if (a != null && b != null) b.epochSecond - a.epochSecond else 0
    private fun Halt.later(s: Long) = if (s == 0L) this else copy(time = time?.plusSeconds(s))

    suspend fun fill(list: List<Departure>): List<Departure> = list.map { if (it.ride == Ride.TRAIN && it.number != null) fill(it.halt, it.number, false)?.let { h -> it.copy(halt = h, live = true, cancelled = it.cancelled || h.skipped) } ?: it else it }

    /** Wat iRail weet over een GoVolta-trein in de Belgische stations: per halte het spoor en de vertraging. */
    suspend fun goVolta(t: Train): Map<String, Perron> {
        val out = HashMap<String, Perron>()
        for (s in t.stops) {
            val station = GOVOLTA_STOPS[s.name] ?: continue
            board(station, slot(s.plannedDeparture ?: continue), false).goVolta[t.number]?.let { out[s.name] = it }
        }
        return out
    }

    /** De halte met spoor en live tijd, of null als iRail de trein niet kent. */
    private suspend fun fill(h: Halt, number: String, arriving: Boolean): Halt? {
        val time = h.planned ?: h.time ?: return null
        val p = board(h.station ?: return null, slot(time), arriving).find(number, time) ?: return null
        val known = p.name != "?"
        return h.copy(track = if (known) p.name else h.track, trackChanged = if (known) p.changed else h.trackChanged, time = time.plusSeconds(p.delay.toLong()), planned = time, skipped = p.cancelled)
    }

    /** Welke treinen nu naar [station] rijden, met hun vertraging. */
    suspend fun arriving(station: String, now: Instant): Board = board(station, Instant.ofEpochSecond((now.epochSecond - 900) / 300 * 300), true)

    /** Een hele NMBS-rit met vertraging en spoor per halte; null als iRail ze niet kent. */
    suspend fun ride(t: Train): Train? {
        if (t.number == null || t.stops.none { it.station != null }) return null
        val url = "https://api.irail.be/v1/vehicle".toHttpUrl().newBuilder().addQueryParameter("id", "BE.NMBS.${t.line.substringBefore(' ')}${t.number}")
            .addQueryParameter("date", t.start.atZone(brussels).format(DateTimeFormatter.ofPattern("ddMMyy"))).addQueryParameter("lang", "nl").addQueryParameter("format", "json").build()
        return try { ride(t, one.withLock { get(url) } ?: return null) } catch (_: IOException) { null } catch (_: JSONException) { null }
    }

    private suspend fun get(url: HttpUrl): String? {
        delay(350 - (System.currentTimeMillis() - asked).coerceIn(0, 350))
        asked = System.currentTimeMillis()
        return runInterruptible(Dispatchers.IO) { net.newCall(Request.Builder().url(url).header("User-Agent", AGENT).build()).execute().use { if (it.isSuccessful) it.body!!.string() else null } }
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

        private val NONE = Board(emptyMap(), emptyMap())

        fun read(json: String): Board {
            val o = JSONObject(json)
            val list = o.optJSONObject("departures")?.optJSONArray("departure") ?: o.optJSONObject("arrivals")?.optJSONArray("arrival") ?: return NONE
            val numbers = HashMap<String, Perron>()
            val times = HashMap<Long, MutableList<Perron>>()
            val volta = HashMap<String, Perron>()
            val lines = HashMap<Pair<String, Long>, MutableList<Perron>>()
            (0 until list.length()).map(list::getJSONObject).forEach { d ->
                val vehicle = d.optJSONObject("vehicleinfo")
                val info = d.optJSONObject("platforminfo")
                // Een IC zonder spoor telt mee, zodat find() niet ten onrechte denkt dat er maar één is.
                val perron = Perron((info?.optString("name")?.ifBlank { null } ?: d.optString("platform")).ifBlank { "?" }, info?.optString("normal") == "0", d.optString("delay").toIntOrNull() ?: 0, d.optString("canceled").let { it.isNotEmpty() && it != "0" })
                // GoVolta apart houden: GV 80 en IC 80 zijn twee verschillende treinen.
                val own = Regex("\\bGV ?(\\d+)$").find(vehicle?.optString("shortname")?.ifBlank { null } ?: d.optString("vehicle"))
                if (own != null) volta[own.groupValues[1]] = perron
                else Regex("\\d+$").find(vehicle?.optString("number")?.ifBlank { null } ?: d.optString("vehicle"))?.value?.let { numbers[it] = perron }
                vehicle?.optString("type")?.takeIf { it.startsWith("S") }?.let { lines.getOrPut(it to d.optLong("time")) { ArrayList() } += perron }
                if (vehicle?.optString("type") == "IC") times.getOrPut(d.optLong("time")) { ArrayList() } += perron
            }
            return Board(numbers, times.filterValues { v -> v.none { it.name == "?" } }, volta, lines)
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
