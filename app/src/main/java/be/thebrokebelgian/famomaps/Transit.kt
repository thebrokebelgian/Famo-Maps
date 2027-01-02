package be.thebrokebelgian.famomaps

import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

enum class Ride(val label: String, val glyph: Glyph, /** Kleur als de vervoerder er geen geeft. */ val color: Int, val stand: String) {
    WALK("Te voet", Glyph.WALK, 0x7C858C, ""), BIKE("Fiets", Glyph.BIKE, 0x8A63B8, ""),
    TRAIN("Trein", Glyph.TRAIN, 0xC2570C, "spoor"), TRAM("Tram", Glyph.TRAM, 0xB4487E, "perron"), METRO("Metro", Glyph.TRAM, 0x1E6FB8, "perron"),
    BUS("Bus", Glyph.BUS, 0xB56A00, "perron"), COACH("Autocar", Glyph.BUS, 0x6F6250, "perron"), FERRY("Veer", Glyph.FERRY, 0x3B78B5, "kade"), OTHER("Rit", Glyph.BUS, 0x55606A, "perron");

    val onFoot: Boolean get() = this == WALK || this == BIKE
    /** Hoe Transitous deze soort noemt in een vraag. */
    val modes: String? get() = when (this) {
        TRAIN -> "HIGHSPEED_RAIL,LONG_DISTANCE,NIGHT_RAIL,REGIONAL_FAST_RAIL,REGIONAL_RAIL,SUBURBAN"; TRAM -> "TRAM"; METRO -> "SUBWAY"; BUS -> "BUS"; COACH -> "COACH"; FERRY -> "FERRY"; else -> null
    }

    companion object {
        fun of(mode: String) = when (mode) {
            "WALK" -> WALK; "BIKE", "RENTAL" -> BIKE; "TRAM", "CABLE_CAR" -> TRAM; "SUBWAY", "METRO" -> METRO; "BUS" -> BUS; "COACH" -> COACH; "FERRY" -> FERRY
            "RAIL", "HIGHSPEED_RAIL", "LONG_DISTANCE", "NIGHT_RAIL", "REGIONAL_FAST_RAIL", "REGIONAL_RAIL", "SUBURBAN" -> TRAIN
            else -> OTHER
        }
    }
}

data class Halt(val name: String, val at: Point, val track: String?, val time: Instant?, val planned: Instant?, val trackChanged: Boolean = false, val skipped: Boolean = false,
                /** Stationsnummer van de NMBS, als deze halte uit hun gegevens komt. */ val station: String? = null, /** Haltenummer zoals de vervoerder het gebruikt. */ val id: String? = null) {
    val delay: Int get() = if (time != null && planned != null) Duration.between(planned, time).toMinutes().toInt() else 0
}

class Leg(val ride: Ride, val line: String, val towards: String?, val company: String?, val color: Int, val from: Halt, val to: Halt, val stops: List<Halt>,
          val path: List<Point>, val live: Boolean, val cancelled: Boolean, val metres: Double, val alerts: List<String>, val trip: String?, val number: String? = null) {
    fun copy(from: Halt = this.from, to: Halt = this.to, live: Boolean = this.live, cancelled: Boolean = this.cancelled, stops: List<Halt> = this.stops) = Leg(ride, line, towards, company, color, from, to, stops, path, live, cancelled, metres, alerts, trip, number)
    val minutes: Int get() = if (from.time != null && to.time != null) Duration.between(from.time, to.time).toMinutes().toInt() else 0
    /** Zoals je de rit noemt: bij een trein hoort het nummer erbij. */
    val title: String get() = if (ride == Ride.TRAIN) Transit.trainName(line, number) else line
}

class Journey(val id: String, val start: Instant, val end: Instant, val transfers: Int, val legs: List<Leg>) {
    fun copy(legs: List<Leg>, end: Instant = this.end) = Journey(id, start, end, transfers, legs)
    val minutes: Int get() = Duration.between(start, end).toMinutes().toInt()
    val rides: List<Leg> get() = legs.filter { !it.ride.onFoot }
    val live: Boolean get() = rides.any { it.live }
    val cancelled: Boolean get() = rides.any { it.cancelled }
    /** Een overstap die door vertraging niet meer lukt: je komt aan nadat de volgende al weg is. */
    val missed: Leg? get() = legs.zipWithNext().firstOrNull { (a, b) -> !b.ride.onFoot && a.to.time != null && b.from.time != null && a.to.time > b.from.time }?.second
    val points: List<Point> get() = legs.flatMap { it.path }
}

/** Eén bladzijde met reizen; met de cursors vraag je vroegere of latere. */
class Journeys(val list: List<Journey>, val earlier: String?, val later: String?)

data class Departure(val ride: Ride, val line: String, val towards: String, val color: Int, val halt: Halt, val live: Boolean, val cancelled: Boolean, val number: String? = null, val trip: String? = null,
                     val company: String? = null) {
    val title: String get() = if (ride == Ride.TRAIN) Transit.trainName(line, number) else line
}

/** Voorkeuren voor het openbaar vervoer. [slack] is extra overstaptijd in minuten. */
data class TransitChoice(val bike: Boolean = false, /** Waar je niet mee wil reizen. */ val skip: Set<Ride> = emptySet(), val slack: Int = 0) {
    companion object {
        /** Wat je kan uitsluiten, met hoe Transitous het noemt als we een reis vragen. */
        val MODES = linkedMapOf(Ride.TRAIN to "RAIL", Ride.BUS to "BUS", Ride.COACH to "COACH", Ride.TRAM to "TRAM", Ride.METRO to "SUBWAY", Ride.FERRY to "FERRY")
    }
}

/** Reisplanner van Transitous: dienstregelingen en vertragingen van heel Europa, gratis en zonder winstoogmerk. */
class Transit {
    private val net = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).callTimeout(45, TimeUnit.SECONDS).build()

    suspend fun plan(from: Point, to: Point, time: Instant?, arrive: Boolean, choice: TransitChoice, cursor: String? = null): Journeys =
        get(planUrl(from, to, time, arrive, choice, cursor)).let { withContext(Dispatchers.Default) { page(it) } }
            // Noemt een vervoerder zijn autocar een bus, dan valt die hier alsnog weg.
            .let { p -> if (choice.skip.isEmpty()) p else Journeys(p.list.filter { j -> j.rides.none { excluded(it, choice.skip) } }, p.earlier, p.later) }

    /** Dezelfde reis met de laatste vertragingen. */
    suspend fun refresh(j: Journey): Journey = journey(JSONObject(get("$ROOT/refresh-itinerary".toHttpUrl().newBuilder().addQueryParameter("itineraryId", j.id).addQueryParameter("language", "nl").build())))

    /** De eerste [count] vertrekken, met [ride] enkel van die soort. Met [stop] enkel wat aan die halte zelf vertrekt. Zonder alles in de buurt, zoals de trams en bussen voor een station. */
    suspend fun departures(at: Point, stop: String? = null, ride: Ride? = null, count: Int = 40): List<Departure> = departures(get("$ROOT/stoptimes".toHttpUrl().newBuilder()
        .addQueryParameter("center", at.text()).addQueryParameter("radius", "220").addQueryParameter("n", "${if (stop == null) count else count * 3}").addQueryParameter("language", "nl")
        .apply { ride?.modes?.let { addQueryParameter("mode", it) } }.build())).let { all -> (if (stop == null) all else only(all, stop, at)).filter { ride == null || it.ride == ride } }

    private suspend fun get(url: HttpUrl): String = try { Net.patient(listOf(800, 2500)) { fetch(url) } } catch (e: RouteError) { throw e } catch (e: IOException) {
        throw RouteError(if (Net.offline(e)) "Voor openbaar vervoer heb je internet nodig." else "De reisplanner antwoordt niet. Probeer het straks opnieuw.")
    }
    private suspend fun fetch(url: HttpUrl): String = runInterruptible(Dispatchers.IO) {
            net.newCall(Request.Builder().url(url).header("User-Agent", Search.TRANSITOUS_AGENT).build()).execute().use { r ->
                val text = r.body!!.string()
                if (r.code == 404 || r.code == 400) throw RouteError("Voor deze plek vind ik geen openbaar vervoer.")
                if (!r.isSuccessful) throw BusyError("HTTP ${r.code}")
                text
            }
    }

    companion object {
        private const val ROOT = "https://api.transitous.org/api/v6"
        private fun Point.text() = "%.6f,%.6f".format(Locale.ROOT, lat, lon)
        private val COACHES = Regex("flix|blabla|eurolines|regiojet", RegexOption.IGNORE_CASE)
        fun excluded(l: Leg, skip: Set<Ride>): Boolean = (if (l.ride == Ride.BUS && COACHES.containsMatchIn(l.company.orEmpty())) Ride.COACH else l.ride) in skip

        fun planUrl(from: Point, to: Point, time: Instant?, arrive: Boolean, choice: TransitChoice, cursor: String?): HttpUrl = "$ROOT/plan".toHttpUrl().newBuilder().apply {
            addQueryParameter("fromPlace", from.text()); addQueryParameter("toPlace", to.text())
            addQueryParameter("language", "nl")
            addQueryParameter("maxPreTransitTime", "1500"); addQueryParameter("maxPostTransitTime", "1500")
            if (choice.bike) addQueryParameter("preTransitModes", "BIKE")
            if (choice.skip.isNotEmpty()) addQueryParameter("transitModes", (TransitChoice.MODES.filterKeys { it !in choice.skip }.values + listOf("FUNICULAR", "AERIAL_LIFT", "OTHER")).joinToString(","))
            if (choice.slack > 0) addQueryParameter("additionalTransferTime", "${choice.slack}")
            // Transitous leest fracties van seconden verkeerd en zoekt dan dagen te vroeg.
            if (time != null) addQueryParameter("time", time.truncatedTo(ChronoUnit.SECONDS).toString())
            if (arrive) addQueryParameter("arriveBy", "true")
            if (cursor != null) addQueryParameter("pageCursor", cursor)
        }.build()

        fun page(json: String): Journeys = JSONObject(json).let { o ->
            Journeys(o.optJSONArray("itineraries").objects().map(::journey), o.text("previousPageCursor"), o.text("nextPageCursor"))
        }

        fun journey(o: JSONObject) = Journey(o.optString("id"), Instant.parse(o.getString("startTime")), Instant.parse(o.getString("endTime")), o.optInt("transfers"),
            o.getJSONArray("legs").objects().map(::leg).filter { !(it.ride == Ride.WALK && it.minutes < 1 && it.metres < 60) })

        private fun leg(o: JSONObject): Leg {
            val ride = Ride.of(o.getString("mode"))
            val shape = o.optJSONObject("legGeometry")
            val path = shape?.let { decode(it.getString("points"), it.optInt("precision", 6)) }.orEmpty()
            val from = halt(o.getJSONObject("from"), true); val to = halt(o.getJSONObject("to"), false)
            return Leg(ride, line(o, ride), o.text("headsign")?.let(Latin::of), company(o), color(o, ride),
                from.copy(time = from.time ?: Instant.parse(o.getString("startTime"))), to.copy(time = to.time ?: Instant.parse(o.getString("endTime"))),
                o.optJSONArray("intermediateStops").objects().map { halt(it, true) }, path.ifEmpty { listOf(from.at, to.at) }.let { if (ride == Ride.TRAIN) Rails.fix(it) else it }, o.optBoolean("realTime"), o.optBoolean("cancelled"), o.optDouble("distance", 0.0),
                o.optJSONArray("alerts").objects().mapNotNull { it.text("headerText") }.distinct(), o.text("tripId"), number(o))
        }

        private fun halt(o: JSONObject, leaving: Boolean): Halt {
            val a = if (leaving) "departure" else "arrival"; val b = if (leaving) "arrival" else "departure"
            fun at(key: String) = o.text(key)?.let(Instant::parse)
            fun planned(key: String) = at("scheduled" + key.replaceFirstChar { it.uppercase() })
            val track = o.text("track"); val before = o.text("scheduledTrack")
            // Het perron staat bij De Lijn ook al in de naam; één keer volstaat.
            val name = o.optString("name").let { n -> if (track != null) n.removeSuffix(" perron $track") else n }.let(Latin::of)
            return Halt(name, Point(o.getDouble("lat"), o.getDouble("lon")), track, at(a) ?: at(b), planned(a) ?: planned(b), track != null && before != null && track != before, o.optBoolean("cancelled"),
                nmbs(o.text("stopId")), stopNumber(o.text("stopId")))
        }

        private fun line(o: JSONObject, ride: Ride) = if (ride.onFoot) "" else (o.text("displayName") ?: o.text("routeShortName") ?: o.text("tripShortName") ?: ride.label)
        /** Zonder het voorvoegsel dat Transitous per bron toevoegt, zoals "be-delijn_". */
        fun stopNumber(stopId: String?): String? = stopId?.replace(Regex("^[a-z]{2}-[^_]+_"), "")
        /** Stationsnummer als de halte uit de gegevens van de NMBS komt. */
        fun nmbs(stopId: String?): String? = stopId?.takeIf { it.startsWith("be-sncb_") }?.let { Regex("8\\d{6}").find(it)?.value }
        /** De vervoerder; zijn website onthouden we voor wie de uren wil nakijken. */
        fun company(o: JSONObject): String? = o.text("agencyName")?.also { Sites.remember(it, o.text("agencyUrl")) }
        private fun number(o: JSONObject) = trainNumber(o.text("displayName"), o.text("tripShortName"))
        /** Lijnnamen zoals "S 5" en "RE 7": dat cijfer is geen treinnummer. */
        private val LINES = setOf("S", "R", "RE", "RB", "RS", "IRE")
        /**
         * Het nummer van de trein zelf. De vervoerder geeft het meestal apart, als [short]; anders staat het soms achter de naam, zoals in "IC 1903" of "RE1 (26842)".
         * "S32" en "RB61" zijn namen van een verbinding: zonder ander gegeven kennen we het nummer dan niet.
         */
        fun trainNumber(display: String?, short: String? = null): String? {
            fun clean(s: String) = s.trim().trimStart('0').ifEmpty { null }
            short?.trim()?.substringAfterLast(' ')?.takeIf { n -> n.any(Char::isDigit) }?.let(::clean)?.let { return it }
            val name = display?.trim() ?: return null
            Regex("\\((\\d+)\\)$").find(name)?.let { return clean(it.groupValues[1]) }
            val digits = Regex("[ _](\\d+)$").find(name)?.groupValues?.get(1) ?: return null
            return if (digits.length <= 2 && name.substringBefore(' ') in LINES) null else clean(digits)
        }
        /** Naam van de verbinding met het treinnummer erachter: "IC 1903", "S32 18650", "RE1 26842". */
        fun trainName(line: String, number: String?): String {
            val name = line.replace(Regex("\\s*\\(\\d+\\)$"), "")
            return if (number == null || name.split(' ', '_').any { it.trimStart('0') == number }) name else "$name $number"
        }
        private fun color(o: JSONObject, ride: Ride): Int = o.text("routeColor")?.removePrefix("#")?.toIntOrNull(16)
            // Wit en bijna wit zijn als lijn op de kaart onzichtbaar.
            ?.takeIf { (it shr 16 and 255) + (it shr 8 and 255) + (it and 255) in 40..690 } ?: ride.color

        /** Het spoor van trein [number] die hier rond [time] staat, als alle bronnen die hem kennen hetzelfde spoor geven. */
        fun trackOf(all: List<Departure>, number: String, time: Instant): String? = all.filter { d -> d.halt.track != null && (d.number == number || d.line.endsWith(" $number")) && (d.halt.planned ?: d.halt.time)?.let { Duration.between(it, time).abs().seconds <= 240 } == true }
            .map { it.halt.track!! }.distinct().singleOrNull()

        /** Met [merge] staat een trein die uit twee bronnen komt er maar één keer in. */
        fun departures(json: String, merge: Boolean = true): List<Departure> = JSONObject(json).optJSONArray("stopTimes").objects().filter { it.optString("pickupDropoffType") != "NOT_ALLOWED" }.map { o ->
            val ride = Ride.of(o.getString("mode"))
            Departure(ride, line(o, ride), o.text("headsign")?.let(Latin::of) ?: "", color(o, ride), halt(o.getJSONObject("place"), true), o.optBoolean("realTime"), o.optBoolean("cancelled") || o.optBoolean("tripCancelled"), number(o), o.text("tripId"), company(o))
        }.filter { it.halt.time != null }.sortedBy { it.halt.time }.let { if (merge) unique(it) else it }

        /**
         * Dezelfde trein komt soms uit twee bronnen, bijvoorbeeld de Duitse en de Nederlandse, elk met een eigen naam voor het eindpunt.
         * We houden de rij met live tijden, aangevuld met wat enkel de andere weet.
         */
        fun unique(all: List<Departure>): List<Departure> = all.fold(ArrayList<Departure>()) { out, d ->
            val i = out.indexOfFirst { same(it, d) }
            if (i < 0) out += d
            else {
                val (best, other) = out[i].let { if (d.live && !it.live || d.live == it.live && it.halt.track == null && d.halt.track != null) d to it else it to d }
                out[i] = best.copy(halt = if (best.halt.track == null && other.halt.track != null) best.halt.copy(track = other.halt.track) else best.halt, cancelled = best.cancelled || other.cancelled, number = best.number ?: other.number, trip = best.trip ?: other.trip)
            }
            out
        }
        private fun same(a: Departure, b: Departure): Boolean {
            if (a.ride != b.ride || a.trip != null && a.trip == b.trip) return a.ride == b.ride
            val x = a.halt.planned ?: a.halt.time; val y = b.halt.planned ?: b.halt.time
            if (x == null || y == null || Duration.between(x, y).abs().seconds > 60) return false
            // Bussen in twee richtingen heten hetzelfde en vertrekken soms op dezelfde minuut: daar telt de bestemming volledig.
            if (a.ride != Ride.TRAIN) return a.line == b.line && a.towards == b.towards && a.halt.at == b.halt.at
            fun kind(d: Departure) = d.line.substringBefore(" ")
            // "RB61" is een lijn, geen treinnummer: beide richtingen heten zo.
            if (a.number != null && a.number == b.number && !kind(a).endsWith(a.number) && !kind(b).endsWith(a.number)) return true
            return kind(a) == kind(b) && (a.towards.isEmpty() || b.towards.isEmpty() || words(a.towards).any { it in words(b.towards) })
        }
        private val VAGUE = setOf("station", "hbf", "bhf", "centraal", "central", "gare", "noord", "zuid", "nord", "sud", "ost", "west", "bahnhof", "saint", "sint", "bad", "den", "de", "la", "le", "ns")
        private fun words(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").split(Regex("[^a-z]+")).filter { it.length > 1 && it !in VAGUE }

        /** Vertrekken aan halte [stop]. Kennen we de naam niet, dan aan de halte die het dichtst bij [at] ligt. */
        fun only(all: List<Departure>, stop: String, at: Point): List<Departure> = all.filter { sameStop(it.halt.name, stop) }.ifEmpty {
            val near = all.minByOrNull { Geo.metres(it.halt.at, at) } ?: return emptyList()
            all.filter { sameStop(it.halt.name, near.halt.name) }
        }
        /** Op de kaart heet een halte "Melkmarkt", bij De Lijn "Antwerpen Melkmarkt". De ene naam moet dus helemaal in de andere zitten. */
        fun sameStop(a: String, b: String): Boolean {
            fun words(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace(Regex("\\s+perron \\w+$"), "").replace(Regex("\\bst\\b\\.?"), "sint").split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
            val x = words(a); val y = words(b)
            if (x.isEmpty() || y.isEmpty()) return false
            // "Sint-Pieters-Station" en "Sint-Pietersstation" zijn dezelfde.
            val p = x.joinToString(""); val q = y.joinToString("")
            return x.containsAll(y) || y.containsAll(x) || minOf(p.length, q.length) >= 8 && (p.endsWith(q) || q.endsWith(p))
        }

        fun decode(s: String, precision: Int): List<Point> = Polyline.decode(s, precision)

        private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).ifBlank { null }
        private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map(::getJSONObject)
    }
}

private val hourMinute = DateTimeFormatter.ofPattern("HH:mm")
fun Instant.clock(): String = atZone(ZoneId.systemDefault()).format(hourMinute)
fun Instant.local(): LocalDateTime = atZone(ZoneId.systemDefault()).toLocalDateTime()
/** "1 u 04" of "56 min". */
fun span(minutes: Int): String = if (minutes < 60) "$minutes min" else "${minutes / 60} u ${"%02d".format(minutes % 60)}"
/** Leesbare tekstkleur op een lijnkleur. */
fun darkInk(color: Int): Boolean = ((color shr 16 and 255) * .299 + (color shr 8 and 255) * .587 + (color and 255) * .114) > 150
