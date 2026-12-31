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

/** Sporen op treinnummer, en van IC's ook op geplande tijd (seconden). */
class Board(val numbers: Map<String, Perron>, private val times: Map<Long, List<Perron>>, /** GoVolta-treinen, ook zonder gekend spoor. */ val goVolta: Map<String, Perron> = emptyMap()) {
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

    suspend fun fill(j: Journey): Journey = j.copy(legs = j.legs.map { l ->
        if (l.ride != Ride.TRAIN || l.number == null) l else l.copy(from = fill(l.from, l.number, false), to = fill(l.to, l.number, true))
    })

    suspend fun fill(list: List<Departure>): List<Departure> = list.map { if (it.ride == Ride.TRAIN && it.number != null) it.copy(halt = fill(it.halt, it.number, false)) else it }

    /** Wat iRail weet over een GoVolta-trein in de Belgische stations: per halte het spoor en de vertraging. */
    suspend fun goVolta(t: Train): Map<String, Perron> {
        val out = HashMap<String, Perron>()
        for (s in t.stops) {
            val station = GOVOLTA_STOPS[s.name] ?: continue
            board(station, s.plannedDeparture ?: continue, false).goVolta[t.number]?.let { out[s.name] = it }
        }
        return out
    }

    private suspend fun fill(h: Halt, number: String, arriving: Boolean): Halt {
        if (h.track != null || h.station == null) return h
        val time = h.planned ?: h.time ?: return h
        val p = board(h.station, time, arriving).find(number, time) ?: return h
        return h.copy(track = p.name, trackChanged = p.changed)
    }

    /** Eén bord per station en per half uur, een minuut lang bewaard. Vragen gaan één voor één, om iRail niet te belasten. */
    private suspend fun board(station: String, time: Instant, arriving: Boolean): Board = one.withLock {
        val slot = Instant.ofEpochSecond(time.epochSecond / 1800 * 1800)
        val url = url(station, slot, arriving)
        val now = System.currentTimeMillis()
        kept.values.removeAll { now - it.at > 60_000 }
        kept[url.toString()]?.let { return it.board }
        delay(350 - (now - asked).coerceIn(0, 350))
        asked = System.currentTimeMillis()
        val board = try {
            runInterruptible(Dispatchers.IO) {
                net.newCall(Request.Builder().url(url).header("User-Agent", AGENT).build()).execute().use { if (it.isSuccessful) read(it.body!!.string()) else NONE }
            }
        } catch (_: IOException) { NONE } catch (_: JSONException) { NONE }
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
            (0 until list.length()).map(list::getJSONObject).forEach { d ->
                val vehicle = d.optJSONObject("vehicleinfo")
                val info = d.optJSONObject("platforminfo")
                // Een IC zonder spoor telt mee, zodat find() niet ten onrechte denkt dat er maar één is.
                val perron = Perron((info?.optString("name")?.ifBlank { null } ?: d.optString("platform")).ifBlank { "?" }, info?.optString("normal") == "0", d.optString("delay").toIntOrNull() ?: 0, d.optString("canceled").let { it.isNotEmpty() && it != "0" })
                // GoVolta apart houden: GV 80 en IC 80 zijn twee verschillende treinen.
                val own = Regex("\\bGV ?(\\d+)$").find(vehicle?.optString("shortname")?.ifBlank { null } ?: d.optString("vehicle"))
                if (own != null) volta[own.groupValues[1]] = perron
                else Regex("\\d+$").find(vehicle?.optString("number")?.ifBlank { null } ?: d.optString("vehicle"))?.value?.let { if (perron.name != "?") numbers[it] = perron }
                if (vehicle?.optString("type") == "IC") times.getOrPut(d.optLong("time")) { ArrayList() } += perron
            }
            return Board(numbers, times.filterValues { v -> v.none { it.name == "?" } }, volta)
        }
    }
}
