package be.thebrokebelgian.famomaps

import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

enum class TrainKind(val label: String, val color: Int) {
    FAST("Internationaal en snel", 0xC8323C), NIGHT("Nachttrein", 0x6A4BC8), REGIONAL("Binnenlands", 0x1E6FB8), LOCAL("Voorstad", 0x00808A);
    companion object {
        /** Null voor alles wat geen trein is. */
        fun of(mode: String): TrainKind? = when (mode) {
            "HIGHSPEED_RAIL", "LONG_DISTANCE" -> FAST; "NIGHT_RAIL" -> NIGHT; "RAIL", "REGIONAL_RAIL", "REGIONAL_FAST_RAIL" -> REGIONAL; "SUBURBAN" -> LOCAL; else -> null
        }
    }
}

data class Stop(val name: String, val at: Point, val arrival: Instant?, val departure: Instant?, val plannedArrival: Instant? = arrival, val plannedDeparture: Instant? = departure,
                val track: String? = null, val skipped: Boolean = false, /** Stationsnummer van de NMBS. */ val station: String? = null, /** Haltenummer zoals de vervoerder het gebruikt. */ val id: String? = null) {
    val delay: Int get() {
        fun late(real: Instant?, planned: Instant?) = if (real != null && planned != null) Duration.between(planned, real).toMinutes().toInt() else null
        return late(arrival, plannedArrival) ?: late(departure, plannedDeparture) ?: 0
    }
    /** Een station van de SNCF: hun nummers beginnen met 87. */
    val french: Boolean get() = name.endsWith("(FR)") || id != null && FRENCH.containsMatchIn(id)
    /** Net voorbij of er bijna: dan kan het spoor elk moment bekend raken. */
    fun soon(now: Instant): Boolean = (plannedDeparture ?: plannedArrival)?.let { it > now.minusSeconds(1800) && it < now.plusSeconds(SOON) } == true
    companion object {
        private val FRENCH = Regex("(?<!\\d)87\\d{5,6}(?!\\d)")
        /** Het meeste in Frankrijk komt pas in de laatste twee uur. */
        const val SOON = 7200L
    }
}

/** Waar een trein nu is. [next] is het nummer van de volgende halte, [speed] een schatting in km/u. */
data class Spot(val at: Point, val bearing: Double, val moving: Boolean, val next: Int, val speed: Int, /** Meter langs het traject. */ val along: Double)

/**
 * Een trein met zijn haltes en sporen. De plaats wordt berekend uit de tijden,
 * met vertraging als die gekend is: optrekken, rijden en remmen tussen twee haltes.
 */
class Train(val id: String, val line: String, val kind: TrainKind, val towards: String?, val company: String?, val stops: List<Stop>, val path: List<Point>,
            val live: Boolean, val cancelled: Boolean = false, /** Uit een vast ingebouwde dienstregeling. */ val fixed: Boolean = false,
            val number: String? = Transit.trainNumber(line)) {
    /** Naam van de verbinding met het treinnummer erbij. */
    val title: String get() = Transit.trainName(line, number)
    private val along = DoubleArray(path.size).also { a -> for (i in 1 until path.size) a[i] = a[i - 1] + Geo.metres(path[i - 1], path[i]) }
    private val marks = marks()
    val start: Instant get() = stops.first().departure ?: stops.first().arrival!!
    val end: Instant get() = stops.last().arrival ?: stops.last().departure!!
    fun copy(stops: List<Stop> = this.stops, live: Boolean = this.live, cancelled: Boolean = this.cancelled, number: String? = this.number) = Train(id, line, kind, towards, company, stops, path, live, cancelled, fixed, number)
    /** Dezelfde trein, [seconds] later dan gepland. */
    fun late(seconds: Long) = copy(stops.map { it.copy(arrival = it.plannedArrival?.plusSeconds(seconds), departure = it.plannedDeparture?.plusSeconds(seconds)) }, true)

    /** Null als de trein nog niet klaarstaat of al aangekomen is. */
    fun spot(now: Instant): Spot? {
        if (now < start.minusSeconds(600) || now > end.plusSeconds(60) || path.size < 2) return null
        val i = stops.indexOfLast { (it.arrival ?: it.departure!!) <= now }
        if (i < 0) return still(0, 1)
        if (i == stops.lastIndex) return still(i, i)
        val leaves = stops[i].departure ?: stops[i].arrival!!
        if (now < leaves) return still(i, i + 1)
        val total = Duration.between(leaves, stops[i + 1].arrival ?: stops[i + 1].departure!!).toMillis() / 1000.0
        val gone = Duration.between(leaves, now).toMillis() / 1000.0
        val (way, speed) = run(gone, total, marks[i + 1] - marks[i])
        val m = marks[i] + way
        return Spot(pointAt(m), bearingAt(m), true, i + 1, (speed * 3.6).toInt(), m)
    }
    private fun still(i: Int, next: Int) = Spot(pointAt(marks[i]), bearingAt(marks[i]), false, next, 0, marks[i])

    /** Plaats van elke halte op de lijn, telkens voorbij de vorige. */
    private fun marks(): DoubleArray {
        val out = DoubleArray(stops.size)
        if (path.size < 2) return out
        var from = 0
        for (k in 1 until stops.size) {
            if (k == stops.lastIndex) { out[k] = along.last(); break }
            var best = Double.MAX_VALUE
            for (i in from until path.size - 1) best = minOf(best, nearest(i, stops[k].at).second)
            // De eerste keer dat de lijn er zo goed als het dichtst bij komt: zo klopt het ook als een trein kopmaakt en terugkeert.
            var i = from
            while (nearest(i, stops[k].at).second > best + 20) i++
            while (i < path.size - 2 && nearest(i + 1, stops[k].at).second < nearest(i, stops[k].at).second) i++
            out[k] = maxOf(out[k - 1], along[i] + nearest(i, stops[k].at).first * (along[i + 1] - along[i]))
            from = i
        }
        return out
    }
    /** Dichtste plaats op stuk [i] (0 tot 1) en de afstand in meter. */
    private fun nearest(i: Int, p: Point): Pair<Double, Double> {
        val ky = 111_195.0; val kx = ky * cos(Math.toRadians(p.lat))
        val ax = (path[i].lon - p.lon) * kx; val ay = (path[i].lat - p.lat) * ky
        val dx = (path[i + 1].lon - p.lon) * kx - ax; val dy = (path[i + 1].lat - p.lat) * ky - ay
        val len = dx * dx + dy * dy
        val f = if (len > 0) (-(ax * dx + ay * dy) / len).coerceIn(0.0, 1.0) else 0.0
        return f to hypot(ax + f * dx, ay + f * dy)
    }
    fun mark(stop: Int): Double = marks[stop]
    /** Plaats langs het traject en afstand ernaast, allebei in meter. Komt de lijn er twee keer langs, dan telt de plek het dichtst bij [near]. */
    fun place(p: Point, near: Double): Pair<Double, Double> {
        var best = near to Double.MAX_VALUE; var score = Double.MAX_VALUE
        for (i in 0 until path.size - 1) {
            val (f, d) = nearest(i, p)
            val m = along[i] + f * (along[i + 1] - along[i])
            val cost = d + kotlin.math.abs(m - near) * .02
            if (cost < score) { score = cost; best = m to d }
        }
        return best
    }
    fun at(metres: Double): Point = pointAt(metres)
    fun heading(metres: Double): Double = bearingAt(metres)

    private fun pointAt(metres: Double): Point {
        val m = metres.coerceIn(0.0, along.last())
        val i = along.binarySearch(m).let { if (it < 0) -it - 2 else it }.coerceIn(0, path.size - 2)
        val span = along[i + 1] - along[i]
        val f = if (span > 0) (m - along[i]) / span else 0.0
        return Point(path[i].lat + f * (path[i + 1].lat - path[i].lat), path[i].lon + f * (path[i + 1].lon - path[i].lon))
    }
    private fun bearingAt(metres: Double): Double {
        val a = metres.coerceIn(0.0, maxOf(0.0, along.last() - 60))
        return Geo.bearing(pointAt(a), pointAt(a + 60))
    }

    companion object {
        private const val PULL = .4 // m/s²: gewone trein

        /** Afgelegde weg (m) en snelheid (m/s) na [gone] van de [total] seconden, over [way] meter. */
        fun run(gone: Double, total: Double, way: Double): Pair<Double, Double> {
            if (total <= 0 || way <= 0 || gone >= total) return way.coerceAtLeast(0.0) to 0.0
            val room = PULL * PULL * total * total - 4 * PULL * way
            // Te weinig tijd voor rustig optrekken: dan maar zo snel als nodig is.
            val a = if (room > 0) PULL else 4 * way / (total * total)
            val top = if (room > 0) (PULL * total - sqrt(room)) / 2 else a * total / 2
            val ramp = top / a
            val left = total - gone
            return when {
                gone < ramp -> a * gone * gone / 2 to a * gone
                left < ramp -> way - a * left * left / 2 to a * left
                else -> a * ramp * ramp / 2 + top * (gone - ramp) to top
            }
        }

        /** Dezelfde trein staat soms bij twee vervoerders. Enkel als het nummer gelijk is, de bron verschilt en ze op dezelfde plaats rijden. */
        fun unique(list: List<Pair<Train, Spot>>): List<Pair<Train, Spot>> {
            val kept = ArrayList<Pair<Train, Spot>>()
            val byNumber = HashMap<String, MutableList<Pair<Train, Spot>>>()
            for (x in list.sortedByDescending { it.first.live }) {
                // GV 80 en IC 80 zijn twee verschillende treinen.
                val n = x.first.number?.takeIf { it.length >= 2 }?.trimStart('0')?.let { if (x.first.line.startsWith("GV ")) "GV$it" else it }
                val same = n?.let { byNumber.getOrPut(it) { ArrayList() } }
                if (same != null && same.any { source(it.first.id) != source(x.first.id) && Geo.metres(it.second.at, x.second.at) < 6000 }) continue
                same?.add(x); kept += x
            }
            return kept
        }
        private fun source(id: String) = Regex("^\\d+_\\d+:\\d+_([a-z]{2}-[^_]+)").find(id)?.groupValues?.get(1) ?: id
    }
}

/** Rijdende treinen van Transitous. */
class TrainFeed {
    private val net = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).callTimeout(40, TimeUnit.SECONDS).build()

    /** [far]: van ver enkel de internationale treinen, anders wordt het antwoord te groot. */
    suspend fun around(box: Box, far: Boolean, precision: Int, now: Instant, seconds: Long = 120): List<Train> = get(areaUrl(box, far, precision, now, seconds)).let { withContext(Dispatchers.Default) { read(it, precision) } }
    suspend fun trip(id: String): Train = get("$ROOT/trip".toHttpUrl().newBuilder().addQueryParameter("tripId", id).addQueryParameter("language", "nl").build()).let { withContext(Dispatchers.Default) { trip(it, id) } }

    /** Zoekt de rit van een GoVolta-trein op in de open data, aan een klein station waar weinig anders vertrekt. */
    suspend fun goVolta(t: Train): Train? {
        val stop = t.stops.firstOrNull { it.name == "Lage Zwaluwe" || it.name == "Baarn" } ?: return null
        val url = "$ROOT/stoptimes".toHttpUrl().newBuilder().addQueryParameter("center", "%.5f,%.5f".format(Locale.ROOT, stop.at.lat, stop.at.lon)).addQueryParameter("radius", "900").addQueryParameter("n", "40")
            .addQueryParameter("time", stop.plannedDeparture!!.minusSeconds(1800).toString()).addQueryParameter("language", "nl").build()
        val list = JSONObject(get(url)).optJSONArray("stopTimes") ?: return null
        val id = (0 until list.length()).map(list::getJSONObject).firstOrNull { it.optString("displayName") == t.line && it.getJSONObject("place").time("scheduledDeparture")?.let { d -> Duration.between(stop.plannedDeparture, d).abs().toHours() < 2 } == true }
        return trip(id?.getString("tripId") ?: return null)
    }

    /**
     * Zoekt sporen op voor haltes waar de eigen gegevens van de trein er geen geven. Dezelfde trein staat daar vaak nog eens op het bord,
     * uit de gegevens van een andere vervoerder die het spoor wel kent. Het nummer en het uur moeten kloppen.
     */
    suspend fun tracks(t: Train, now: Instant, ahead: Long = FAR): Map<Int, String> {
        val number = t.number ?: return emptyMap()
        val out = HashMap<Int, String>()
        for ((i, s) in t.stops.withIndex()) {
            val time = s.plannedDeparture ?: s.plannedArrival ?: continue
            if (s.track != null || time < now.minusSeconds(1800) || time > now.plusSeconds(ahead)) continue
            val last = s.plannedDeparture == null
            val url = "$ROOT/stoptimes".toHttpUrl().newBuilder().addQueryParameter("center", "%.5f,%.5f".format(Locale.ROOT, s.at.lat, s.at.lon)).addQueryParameter("radius", "350").addQueryParameter("n", "40")
                .addQueryParameter("time", time.plusSeconds(if (last) 300 else -300).truncatedTo(ChronoUnit.SECONDS).toString()).addQueryParameter("mode", Ride.TRAIN.modes!!).addQueryParameter("language", "nl")
                .apply { if (last) { addQueryParameter("arriveBy", "true"); addQueryParameter("direction", "EARLIER") } }.build()
            try {
                val board = withContext(Dispatchers.Default) { Transit.departures(get(url), merge = false) }
                android.util.Log.i("FamoSpoor", "${s.name}: ${board.size} op het bord, ${board.filter { it.number == number }.map { "${it.line} ${it.halt.planned} ${it.halt.track}" }}")
                Transit.trackOf(board, number, time)?.let { out[i] = it }
            } catch (e: IOException) { android.util.Log.w("FamoSpoor", "${s.name}: $e") } catch (e: JSONException) { android.util.Log.w("FamoSpoor", "${s.name}: $e") }
        }
        return out
    }

    /** Zoekt een rijdende trein op naam of nummer, in de Benelux en omstreken en bij alle internationale treinen. */
    suspend fun find(text: String, now: Instant): List<Train> {
        val wanted = text.filter { it.isLetterOrDigit() }.uppercase()
        if (wanted.isEmpty()) return emptyList()
        fun fits(t: Train) = wanted in t.title.filter { it.isLetterOrDigit() }.uppercase()
        val all = around(BENELUX, false, 3, now)
        var near = all.filter(::fits)
        // Het lijstje van rijdende treinen noemt van S-treinen en van de meeste Nederlandse treinen enkel de verbinding. Hun nummer moeten we apart vragen.
        if (near.isEmpty() && wanted.count(Char::isDigit) >= 3) {
            val missing = all.filter { it.number == null }
            val known = listOf(Point(50.85, 4.4) to 110_000.0, Point(52.2, 5.3) to 130_000.0).flatMap { (p, r) -> try { numbers(p, r, missing.map { it.kind }.toSet(), false, now, 1500).entries } catch (_: IOException) { emptySet() } }.associate { it.key to it.value }
            near = missing.mapNotNull { t -> known[t.id]?.let { t.copy(number = it) } }.filter(::fits)
        }
        // Pas verder zoeken, in heel Frankrijk en Duitsland, als het dichtbij niets oplevert.
        val more = if (near.isEmpty()) around(COUNTRIES, false, 2, now, 60).filter(::fits) else around(EUROPE, true, 3, now).filter { t -> fits(t) && near.none { it.id == t.id } }
        return withContext(Dispatchers.Default) { (near + more).mapNotNull { t -> t.spot(now)?.let { t to it } }.let(Train::unique).map { it.first }.sortedBy { it.line.length } }
    }
    suspend fun sleepers(now: Instant): List<Train> = around(EUROPE, true, 3, now).filter { it.kind == TrainKind.NIGHT && it.line.startsWith("ES ") }

    /** Treinnummers per rit, van treinen die de volgende uren in deze omgeving stoppen. Met [ending] ook wie hier zijn eindpunt heeft. */
    suspend fun numbers(at: Point, radius: Double, kinds: Set<TrainKind>, ending: Boolean, now: Instant, count: Int): Map<String, String> {
        val modes = kinds.flatMap { k -> when (k) { TrainKind.LOCAL -> listOf("SUBURBAN"); TrainKind.REGIONAL -> listOf("REGIONAL_RAIL", "REGIONAL_FAST_RAIL"); TrainKind.FAST -> listOf("HIGHSPEED_RAIL", "LONG_DISTANCE"); TrainKind.NIGHT -> listOf("NIGHT_RAIL") } }
        if (modes.isEmpty()) return emptyMap()
        val url = "$ROOT/stoptimes".toHttpUrl().newBuilder().addQueryParameter("center", "%.3f,%.3f".format(Locale.ROOT, at.lat, at.lon)).addQueryParameter("radius", "${radius.toInt()}").addQueryParameter("n", "$count")
            .addQueryParameter("time", now.truncatedTo(ChronoUnit.SECONDS).toString()).addQueryParameter("mode", modes.joinToString(",")).addQueryParameter("language", "nl")
            .apply { if (ending) { addQueryParameter("arriveBy", "true"); addQueryParameter("direction", "LATER") } }.build()
        return get(url).let { json -> withContext(Dispatchers.Default) { numbers(json) } }
    }

    private suspend fun get(url: HttpUrl): String = runInterruptible(Dispatchers.IO) {
        net.newCall(Request.Builder().url(url).header("User-Agent", Search.TRANSITOUS_AGENT).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body!!.string()
        }
    }

    companion object {
        const val FAR = 16 * 3600L
        private const val ROOT = "https://api.transitous.org/api/v6"
        val BENELUX = Box(49.3, 2.3, 53.6, 7.4)
        /** Frankrijk, Duitsland, Nederland, België en Luxemburg. */
        val COUNTRIES = Box(42.3, -4.8, 55.1, 15.1)
        val EUROPE = Box(43.5, -2.0, 56.0, 17.5)

        fun areaUrl(box: Box, far: Boolean, precision: Int, now: Instant, seconds: Long = 120): HttpUrl = "$ROOT/map/trips".toHttpUrl().newBuilder().apply {
            fun pair(lat: Double, lon: Double) = "%.4f,%.4f".format(Locale.ROOT, lat, lon)
            val t = now.truncatedTo(ChronoUnit.SECONDS)
            // Van zoom 9 af stuurt de server ook alle bussen mee; met 8 krijgen we elke trein en verder enkel autocars.
            addQueryParameter("zoom", if (far) "6" else "8"); addQueryParameter("precision", "$precision")
            addQueryParameter("min", pair(box.south, box.east)); addQueryParameter("max", pair(box.north, box.west))
            addQueryParameter("startTime", t.toString()); addQueryParameter("endTime", t.plusSeconds(seconds).toString()); addQueryParameter("language", "nl")
        }.build()

        fun numbers(json: String): Map<String, String> = (JSONObject(json).optJSONArray("stopTimes") ?: JSONArray()).let { a -> (0 until a.length()).map(a::getJSONObject) }
            .mapNotNull { o -> Transit.trainNumber(o.text("displayName"), o.text("tripShortName"))?.let { o.getString("tripId") to it } }.toMap()

        /** Elk antwoord is een stuk tussen twee haltes; stukken van dezelfde rit horen samen. */
        fun read(json: String, precision: Int): List<Train> {
            val all = JSONArray(json)
            return (0 until all.length()).map(all::getJSONObject).filter { TrainKind.of(it.getString("mode")) != null }
                .groupBy { it.getJSONArray("trips").getJSONObject(0).getString("tripId") }.mapNotNull { (id, parts) ->
                    val seg = parts.sortedBy { it.getString("departure") }
                    val first = seg.first()
                    val stops = ArrayList<Stop>()
                    seg.forEachIndexed { i, s ->
                        val from = s.getJSONObject("from"); val to = s.getJSONObject("to")
                        val before = seg.getOrNull(i - 1)
                        stops += stop(from, before?.time("arrival"), s.time("departure"), before?.time("scheduledArrival"), s.time("scheduledDeparture"))
                        if (i == seg.lastIndex) stops += stop(to, s.time("arrival"), null, s.time("scheduledArrival"), null)
                    }
                    // Van ver is de lijn zo grof dat een kort stuk soms maar één punt overhoudt: dan van halte naar halte.
                    val path = seg.flatMap { Transit.decode(it.getString("polyline"), precision) }.takeIf { p -> p.distinct().size >= 2 } ?: stops.map { it.at }
                    if (path.distinct().size < 2) null
                    else Train(id, first.getJSONArray("trips").getJSONObject(0).text("displayName") ?: "Trein", TrainKind.of(first.getString("mode"))!!, null, null, stops, if (precision >= 4) Rails.fix(path) else path, seg.any { it.optBoolean("realTime") })
                }
        }

        fun trip(json: String, id: String): Train {
            val legs = JSONObject(json).getJSONArray("legs").let { a -> (0 until a.length()).map(a::getJSONObject) }
            val stops = ArrayList<Stop>()
            legs.forEachIndexed { i, l ->
                if (i == 0) stops += stop(l.getJSONObject("from"))
                l.optJSONArray("intermediateStops")?.let { a -> for (k in 0 until a.length()) stops += stop(a.getJSONObject(k)) }
                stops += stop(l.getJSONObject("to"))
            }
            val path = legs.flatMap { l -> l.getJSONObject("legGeometry").let { Transit.decode(it.getString("points"), it.optInt("precision", 6)) } }
            val l = legs.first()
            val timed = stops.filter { it.arrival != null || it.departure != null }
            if (timed.size < 2 || path.size < 2) throw JSONException("Rit zonder haltes")
            return Train(id, l.text("displayName") ?: l.text("routeShortName") ?: "Trein", TrainKind.of(l.getString("mode")) ?: TrainKind.REGIONAL, legs.last().text("headsign")?.let(Latin::of) ?: timed.last().name, Transit.company(l),
                timed, if (TrainKind.of(l.getString("mode")) != null) Rails.fix(path) else path, legs.any { it.optBoolean("realTime") }, l.optBoolean("cancelled"),
                // Ook bussen en trams gaan hierlangs, en die hebben geen treinnummer.
                number = if (TrainKind.of(l.getString("mode")) == null) null else Transit.trainNumber(l.text("displayName"), l.text("tripShortName")))
        }

        private fun stop(o: JSONObject, a: Instant? = o.time("arrival"), d: Instant? = o.time("departure"), pa: Instant? = o.time("scheduledArrival"), pd: Instant? = o.time("scheduledDeparture")) =
            Stop(Latin.of(o.optString("name")), Point(o.getDouble("lat"), o.getDouble("lon")), a, d, pa ?: a, pd ?: d, o.text("track"), o.optBoolean("cancelled"), Transit.nmbs(o.text("stopId")), Transit.stopNumber(o.text("stopId")))
        private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).ifBlank { null }
        private fun JSONObject.time(key: String): Instant? = text(key)?.let(Instant::parse)
    }
}
