package be.thebrokebelgian.famomaps

import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Live bestanden (GTFS-Realtime) die vervoerders zonder sleutel publiceren. [age]: hoe lang we een bestand hergebruiken, in seconden. */
enum class Source(val url: String, val age: Int, /** Hoogste aantal keer per dag dat we het bestand vragen; null is onbeperkt. */ val daily: Int? = null) {
    DUTCH_TRAINS("https://gtfs.openov.nl/gtfs-rt/trainUpdates.pb", 60),
    /** Bus, tram en metro van alle Nederlandse vervoerders samen: ruim 1 MB, dus niet te vaak. */
    DUTCH_CITY("https://gtfs.openov.nl/gtfs-rt/tripUpdates.pb", 90),
    SNCF("https://proxy.transport.data.gouv.fr/resource/sncf-gtfs-rt-trip-updates", 60),
    LILLE("https://proxy.transport.data.gouv.fr/resource/ilevia-lille-gtfs-rt", 45),
    /** Belgian Mobility laat zonder sleutel een honderdtal vragen per dag toe. Daar blijven we onder; daarna neemt Transitous over. */
    DE_LIJN("https://api-management-opendata-production.azure-api.net/api/gtfs/feed/delijn/rt/trip-update?format=protobuf", 120, 90),
    TEC("https://api-management-opendata-production.azure-api.net/api/gtfs/feed/tec/rt/trip-update?format=protobuf", 120, 90);

    companion object {
        /** Welk bestand over een rit van Transitous gaat, en hoe die rit daarin heet. Null als de vervoerder niets open publiceert. */
        fun of(trip: String?, train: Boolean): Pair<Source, String>? {
            val rest = trip?.let { Regex("^\\d{8}_\\d+:\\d+_(.+)$").find(it)?.groupValues?.get(1) } ?: return null
            return when {
                rest.startsWith("nl-OpenOV_") -> (if (train) DUTCH_TRAINS else DUTCH_CITY) to rest.substringAfterLast('_')
                // SNCF gebruikt in elk bestand andere ritnummers; het treinnummer is overal hetzelfde.
                rest.startsWith("fr-horaires-sncf_") -> Regex("SN(\\d+)F").find(rest)?.let { SNCF to it.groupValues[1] }
                rest.startsWith("be-delijn_") -> DE_LIJN to rest.removePrefix("be-delijn_")
                rest.startsWith("be-tec_") -> TEC to rest.removePrefix("be-tec_")
                rest.startsWith("fr-ilevia-") -> LILLE to rest.substringAfterLast('_')
                else -> null
            }
        }
    }
}

/** Nieuws over één rit. */
class TripNews(val cancelled: Boolean, private val calls: List<Call>) {
    class Event(val time: Long?, val delay: Int?) { val planned: Long? get() = if (time != null && delay != null) time - delay else null }
    class Call(val stop: String, val arrival: Event?, val departure: Event?, val skipped: Boolean)
    /** Seconden vertraging, en of de rit deze halte overslaat. */
    class Found(val delay: Int, val skipped: Boolean)

    /**
     * Wat we weten over de halte [stop] met gepland uur [planned]. Staat de halte er zelf niet in, dan telt de vertraging van de laatste halte ervoor:
     * bussen melden vaak enkel waar ze al geweest zijn.
     */
    fun at(stop: String?, planned: Instant, arriving: Boolean): Found? {
        if (cancelled) return Found(0, true)
        val plan = planned.epochSecond
        fun event(c: Call) = if (arriving) c.arrival ?: c.departure else c.departure ?: c.arrival
        fun delay(e: Event) = e.delay ?: e.time?.let { (it - plan).toInt() }?.takeIf { it in -1800..4 * 3600 }
        val own = calls.firstOrNull { it.stop == stop } ?: calls.firstOrNull { c -> event(c)?.planned?.let { kotlin.math.abs(it - plan) <= 60 } == true }
        if (own != null) {
            // Een trein op een ander spoor staat er twee keer in: de oude plek als overgeslagen, de nieuwe op hetzelfde uur.
            if (own.skipped) return calls.firstOrNull { c -> !c.skipped && event(c)?.planned?.let { kotlin.math.abs(it - plan) <= 180 } == true }?.let { Found(delay(event(it)!!) ?: 0, false) } ?: Found(0, true)
            event(own)?.let { e -> delay(e)?.let { return Found(it, false) } }
        }
        return calls.lastOrNull { c -> !c.skipped && event(c)?.let { it.delay != null && it.planned?.let { p -> p <= plan } == true } == true }?.let { Found(event(it)!!.delay!!, false) }
    }
}

/** Eén ingelezen bestand. Ritten worden pas ontleed als iemand ernaar vraagt. */
class LiveFile(private val data: ByteArray, private val name: (String) -> String?) {
    private class Trip(val date: String, val from: Int, val to: Int)
    private val trips = HashMap<String, MutableList<Trip>>()
    var made = 0L; private set
    val size: Int get() = trips.size

    init {
        each(0, data.size) { field, v, from, to ->
            if (field == 1) each(from, to) { f, t, _, _ -> if (f == 3) made = t }
            if (field == 2) each(from, to) { f, _, a, b -> if (f == 3) {
                var id = ""; var date = ""
                each(a, b) { g, _, c, d -> if (g == 1) each(c, d) { h, _, x, y -> if (h == 1) id = text(x, y) else if (h == 3) date = text(x, y) } }
                name(id)?.let { trips.getOrPut(it) { ArrayList(1) } += Trip(date, a, b) }
            } }
        }
    }

    /** [day] als 20270101; dezelfde rit kan er voor vandaag en morgen in staan. */
    fun find(id: String, day: String): TripNews? = trips[id]?.firstOrNull { it.date == day || it.date.isEmpty() }?.let(::read)

    private fun read(t: Trip): TripNews {
        var cancelled = false
        val calls = ArrayList<TripNews.Call>()
        each(t.from, t.to) { f, _, a, b ->
            if (f == 1) each(a, b) { g, v, _, _ -> if (g == 4) cancelled = v == 3L }
            if (f == 2) {
                var stop = ""; var arrival: TripNews.Event? = null; var departure: TripNews.Event? = null; var kind = 0L
                each(a, b) { g, v, c, d -> when (g) { 2 -> arrival = event(c, d); 3 -> departure = event(c, d); 4 -> stop = text(c, d); 5 -> kind = v } }
                // 2 betekent "geen gegevens"; zo'n halte mag de vertraging van een vorige niet wissen.
                if (kind != 2L) calls += TripNews.Call(stop, arrival, departure, kind == 1L)
            }
        }
        return TripNews(cancelled, calls)
    }
    private fun event(from: Int, to: Int): TripNews.Event? {
        var delay: Int? = null; var time: Long? = null
        each(from, to) { f, v, _, _ -> if (f == 1) delay = v.toInt() else if (f == 2) time = v }
        return if (delay == null && time == null) null else TripNews.Event(time, delay)
    }
    private fun text(from: Int, to: Int) = String(data, from, to - from, Charsets.UTF_8)

    /** Loopt door de velden van een protobuf-bericht: nummer, waarde bij getallen, begin en einde bij tekst en berichten. */
    private fun each(from: Int, to: Int, work: (field: Int, value: Long, from: Int, to: Int) -> Unit) {
        var i = from
        fun varint(): Long { var r = 0L; var shift = 0; while (true) { if (i >= to || shift > 63) throw IOException("Afgebroken bestand"); val b = data[i++].toInt(); r = r or ((b and 127).toLong() shl shift); if (b >= 0) return r; shift += 7 } }
        while (i < to) {
            val key = varint().toInt()
            when (key and 7) {
                0 -> { val v = varint(); work(key ushr 3, v, i, i) }
                1 -> i += 8
                2 -> { val n = varint(); if (n < 0 || n > to - i) throw IOException("Afgebroken bestand"); val a = i; i += n.toInt(); work(key ushr 3, 0, a, i) }
                5 -> i += 4
                else -> throw IOException("Onbekend formaat")
            }
        }
    }

    companion object {
        fun read(source: Source, data: ByteArray) = LiveFile(data) { id -> if (source == Source.SNCF) Regex("^OCESN(\\d+)F").find(id)?.groupValues?.get(1) else id }
    }
}

/** Haalt de live bestanden op, elk hoogstens één keer per [Source.age]. Mislukt dat, dan blijft gewoon staan wat Transitous gaf. */
class Live(private val budget: Budget = Budget()) {
    /** Telt per dag hoe vaak we een bron met een daglimiet gevraagd hebben. */
    open class Budget {
        private val used = HashMap<String, Int>()
        protected open fun get(key: String) = used[key] ?: 0
        protected open fun put(key: String, n: Int) { used[key] = n }
        private fun key(s: Source) = "${s.name} ${java.time.LocalDate.now(GoVolta.ZONE)}"
        fun take(s: Source): Boolean { val max = s.daily ?: return true; val n = get(key(s)); if (n >= max) return false; put(key(s), n + 1); return true }
        /** De server zegt zelf dat het genoeg is voor vandaag. */
        fun empty(s: Source) { s.daily?.let { put(key(s), it) } }
    }
    class SavedBudget(private val prefs: android.content.SharedPreferences) : Budget() {
        override fun get(key: String) = prefs.getInt(key, 0)
        override fun put(key: String, n: Int) { prefs.edit().apply { prefs.all.keys.filter { it.substringAfter(' ') != key.substringAfter(' ') }.forEach(::remove) }.putInt(key, n).apply() }
    }

    private val net = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).callTimeout(25, TimeUnit.SECONDS).build()
    private class Kept(val at: Long, val file: LiveFile?)
    private val kept = HashMap<Source, Kept>()
    private val turns = Source.entries.associateWith { Mutex() }

    suspend fun file(source: Source): LiveFile? = turns.getValue(source).withLock {
        val now = System.currentTimeMillis()
        kept[source]?.takeIf { now - it.at < source.age * 1000L }?.let { return it.file }
        if (!budget.take(source)) return null
        val file = try {
            val data = runInterruptible(Dispatchers.IO) { net.newCall(Request.Builder().url(source.url).header("User-Agent", Tiles.AGENT).build()).execute().use { 
                if (it.code in listOf(401, 403, 429)) budget.empty(source)
                if (it.isSuccessful) it.body!!.bytes() else throw IOException("HTTP ${it.code}") } }
            withContext(Dispatchers.Default) { LiveFile.read(source, data) }.takeIf { it.fresh() }
        } catch (_: IOException) { null }
        kept[source] = Kept(now, file)
        file
    }
    /** Een bestand dat al een kwartier niet vernieuwd is, zegt niets meer over nu. */
    private fun LiveFile.fresh() = made == 0L || System.currentTimeMillis() / 1000 - made < 900

    suspend fun news(trip: String?, train: Boolean): TripNews? = Source.of(trip, train)?.let { (source, id) -> file(source)?.find(id, trip!!.take(8)) }
}
