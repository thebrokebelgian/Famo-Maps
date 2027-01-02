package be.thebrokebelgian.famomaps

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException

/** Een trein zoals hij op de kaart staat. */
class Dot(val id: String, val line: String, val kind: TrainKind, val spot: Spot, val delay: Int, val chosen: Boolean)

/** Houdt bij welke treinen er rijden, zet ze elke seconde op hun plaats en volgt er eventueel één. */
class Tracker(private val context: Context, private val scope: CoroutineScope, private val control: MapControl, on: Boolean, private val perrons: Perrons, private val direct: Direct, private val say: (String) -> Unit) {
    private val feed = TrainFeed()
    private var volta: GoVolta? = null
    var on by mutableStateOf(on); private set
    var chosen by mutableStateOf<Train?>(null); private set
    var spot by mutableStateOf<Spot?>(null); private set
    /** De kaart schuift mee met de gekozen trein. */
    val chasing: Boolean get() = control.chasing
    var failed by mutableStateOf(false); private set

    private var trains = emptyList<Train>()
    private var area: Box? = null
    private var far = false
    private var fetchedAt = 0L
    private var triedAt = 0L
    private var refreshedAt = 0L
    private var fetching: Job? = null
    private var refreshing: Job? = null

    val busy: Boolean get() = on || chosen != null

    fun show(v: Boolean) { if (v == on) return; on = v; failed = false; if (!v) { trains = emptyList(); area = null; if (chosen == null) control.trains(emptyList()) } }

    /** Elke seconde, zolang de kaart zichtbaar is. */
    suspend fun tick() {
        val now = Instant.now()
        if (on) { fetchIfNeeded(now); askBoards(now); askFiles(); askNumbers(now) }
        if (busy) goVolta(now)
        refresh()
        val pick = chosen
        val v = volta
        // Van ver verschuift een trein in een seconde geen pixel; met duizenden tegelijk tekenen we dan minder vaak.
        if (control.zoom < 7 && drawnFor === trains && drawnPick == pick?.id && !control.chasing && ++skipped % 4 != 0) return
        drawnFor = trains; drawnPick = pick?.id
        val dots = withContext(Dispatchers.Default) {
            val moving = if (!on) emptyList() else v?.running(now).orEmpty().let { own -> trains.filter { t -> own.none { it.line == t.line } } + own }.filter { it.id != pick?.id }.mapNotNull { t -> t.spot(now)?.let { t to it } }
            val all = if (pick == null) moving else moving.filter { (t, s) -> t.number == null || t.number != pick.number || t.line.startsWith("GV ") != pick.line.startsWith("GV ") || pick.spot(now)?.let { Geo.metres(it.at, s.at) > 6000 } ?: true }
            Train.unique(all).map { (t, s) -> Dot(t.id, t.title, t.kind, s, t.stops[s.next].delay, false) }
        }
        if (chosen !== pick) return
        val here = pick?.spot(now)
        spot = here
        control.trains(dots + listOfNotNull(here?.let { Dot(pick.id, pick.title, pick.kind, it, pick.stops[it.next].delay, true) }))
        if (here != null) control.chase(here.at)
    }

    private fun fetchIfNeeded(now: Instant) {
        val view = control.view() ?: return
        val zoom = control.zoom
        if (zoom < 4.5) return
        // Pas als half Europa in beeld is, beperken we ons tot de internationale treinen.
        val wide = zoom < 5.4
        val time = System.currentTimeMillis()
        val old = area
        val inside = old != null && view.south >= old.south && view.north <= old.north && view.west >= old.west && view.east <= old.east
        // Na een fout wachten we wat langer; tijdens het schuiven niet bij elke tik opnieuw vragen.
        if (inside && wide == far && time - fetchedAt < (if (zoom < 7) 120_000 else 60_000) || time - triedAt < (if (failed) 20_000 else 3_000) || fetching?.isActive == true) return
        triedAt = time
        val dy = (view.north - view.south) * .25; val dx = (view.east - view.west) * .25
        val box = Box(view.south - dy, view.west - dx, view.north + dy, view.east + dx)
        fetching = scope.launch {
            try {
                val precision = if (zoom >= 11) 5 else if (zoom >= 8) 4 else if (zoom >= 6.5) 3 else 2
                val list = feed.around(box, wide, precision, now, if (zoom < 7) 150 else 120)
                val ready = list.map(::known)
                if (on) { trains = ready; area = box; far = wide; fetchedAt = System.currentTimeMillis(); failed = false }
            } catch (e: IOException) { if (!failed) say(if (Net.offline(e)) "Treinen volgen lukt niet zonder internet." else "De treinserver antwoordt niet. Ik probeer het vanzelf opnieuw."); failed = true } catch (_: JSONException) { failed = true }
        }
    }

    /** Laatst gekende vertraging van NMBS-treinen, in seconden. Blijft gelden tot een volgend station iets anders zegt. */
    private val late = HashMap<String, Long>()
    private fun known(t: Train) = timed(t).let { k -> if (k.number != null) k else numbers[t.id]?.let { k.copy(number = it) } ?: k }
    private fun timed(t: Train) = late[t.id]?.let(t::late) ?: news[t.id]?.let { n -> with(Direct) { n.fill(t) } } ?: t
    /** Nummer per rit, voor treinen die in de lijst enkel de naam van hun verbinding dragen. */
    private val numbers = java.util.concurrent.ConcurrentHashMap<String, String>()
    private var numbersAt = 0L
    private var numbering: Job? = null
    private var ending = false
    /** Pas als de namen op de kaart staan. Eerst uit de vertrekken in de buurt, de keer erna uit de aankomsten: zo komen ook treinen aan de beurt die bijna op hun eindpunt zijn. */
    private fun askNumbers(now: Instant) {
        val time = System.currentTimeMillis()
        if (control.zoom < 9.2 || trains.isEmpty() || time - numbersAt < 20_000 || numbering?.isActive == true) return
        val view = control.view() ?: return
        val missing = trains.filter { t -> t.number == null && t.spot(now)?.let { it.at.lat in view.south..view.north && it.at.lon in view.west..view.east } == true }
        if (missing.isEmpty()) return
        numbersAt = time
        val middle = Point((view.south + view.north) / 2, (view.west + view.east) / 2)
        // Iets ruimer dan het beeld: de volgende halte ligt er soms net buiten.
        val radius = (Geo.metres(middle, Point(view.north, view.east)) * 1.25 + 4000).coerceAtMost(70_000.0)
        val arriving = ending
        ending = !ending
        numbering = scope.launch {
            try {
                if (numbers.size > 5000) numbers.clear()
                numbers += feed.numbers(middle, radius, missing.map { it.kind }.toSet(), arriving, now, if (radius > 25_000) 800 else 400)
                trains = trains.let { all -> withContext(Dispatchers.Default) { all.map(::known) } }
            } catch (_: IOException) { numbersAt = time + 60_000 } catch (_: JSONException) { numbersAt = time + 60_000 }
        }
    }
    /** Laatste nieuws van Nederlandse en Franse vervoerders zelf, per rit. */
    private var news = emptyMap<String, TripNews>()
    private var filesAt = 0L
    private var reading: Job? = null
    /** Eén bestand bevat alle treinen van het land, dus dat halen we hoogstens om de twee minuten op en enkel als er zulke treinen zijn. */
    private fun askFiles() {
        val time = System.currentTimeMillis()
        if (trains.isEmpty() || time - filesAt < 120_000 || reading?.isActive == true) return
        filesAt = time
        reading = scope.launch {
            val rides = trains.mapNotNull { t -> Source.of(t.id, true)?.let { t.id to it } }
            val files = rides.map { it.second.first }.distinct().associateWith { direct.file(it) }
            news = withContext(Dispatchers.Default) { rides.mapNotNull { (id, where) -> files[where.first]?.find(where.second, id.take(8))?.let { id to it } }.toMap() }
            trains = trains.let { all -> withContext(Dispatchers.Default) { all.map(::known) } }
        }
    }
    private var boardsAt = 0L
    private var asking: Job? = null

    /**
     * Transitous mist de meeste vertragingen van de NMBS; iRail kent ze wel, maar enkel per station.
     * Daarom vragen we de aankomstborden van de stations waar de meeste treinen in beeld naartoe rijden, hoogstens [BOARDS] per anderhalve minuut.
     */
    private fun askBoards(now: Instant) {
        val time = System.currentTimeMillis()
        if (far || trains.isEmpty() || time - boardsAt < 90_000 || asking?.isActive == true) return
        val view = control.view() ?: return
        boardsAt = time
        val near = trains.mapNotNull { t -> t.spot(now)?.takeIf { it.at.lat in view.south..view.north && it.at.lon in view.west..view.east }?.let { s -> t.stops[s.next].station } }
        val stations = near.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(BOARDS).map { it.key }
        asking = scope.launch {
            for (station in stations) {
                val board = perrons.arriving(station, now)
                trains.forEach { t -> t.stops.firstOrNull { it.station == station && it.plannedArrival != null }?.let { stop ->
                    val seen = t.number?.let { board.find(it, stop.plannedArrival!!) } ?: if (t.line.startsWith("S")) board.onLine(t.line, stop.plannedArrival!!) else null
                    if (seen != null) late[t.id] = seen.delay.toLong()
                } }
                trains = trains.map(::known)
            }
            if (late.size > 3000) late.clear()
        }
    }

    private suspend fun timetable(): GoVolta = volta ?: withContext(Dispatchers.IO) { GoVolta(context.assets.open("govolta.json").bufferedReader().readText()) }.also { volta = it }
    private suspend fun goVolta(now: Instant) {
        val v = timetable()
        val time = System.currentTimeMillis()
        if (time - livedAt > 60_000) {
            livedAt = time
            // Ook een gekozen trein die vandaag nog moet vertrekken: zijn spoor is dan al gekend.
            scope.launch { live(v, (v.running(now) + listOfNotNull(chosen?.takeIf { it.company == "GoVolta" && it.start < now.plusSeconds(86_400) })).distinctBy { it.id }) }
        }
        chosen?.takeIf { it.company == "GoVolta" }?.let { old -> v.find(old.id)?.let { if (it !== old) { chosen = it; control.showTrain(it) } } }
    }
    private var livedAt = 0L
    private var skipped = 0
    private var drawnFor: List<Train>? = null
    private var drawnPick: String? = null
    /** Hun ritnummer in de open data; opnieuw zoeken hoeft hoogstens om de tien minuten. */
    private val rides = HashMap<String, String>()
    private val missed = HashMap<String, Long>()
    private suspend fun live(v: GoVolta, trains: List<Train>) = trains.forEach { t ->
        try {
            val known = rides[t.id]
            val trip = (if (known != null) feed.trip(known) else if (System.currentTimeMillis() - (missed[t.id] ?: 0) > 600_000) feed.goVolta(t).also { if (it == null) missed[t.id] = System.currentTimeMillis() } else null)?.let { direct.ride(it) ?: it }
            if (trip != null) { rides[t.id] = trip.id; v.today(t.id, trip) }
        } catch (_: IOException) { } catch (_: JSONException) { }
        v.live(t.id, perrons.goVolta(t))
    }

    /** [at]: wanneer we alle haltes vroegen. [looked]: wanneer we voor het laatst iets vroegen. */
    private class Found(val at: Long, val tracks: Map<Int, String>, val looked: Long = at)
    private val sporen = HashMap<String, Found>()
    private fun known(t: Train, f: Found?): Train = if (f == null || f.tracks.isEmpty()) t else t.copy(t.stops.mapIndexed { i, s -> if (s.track == null && i in f.tracks) s.copy(track = f.tracks[i]) else s })
    /** Vult ontbrekende sporen aan uit de borden van de stations: alles om het kwartier, en vaker de haltes waar het spoor elk moment bekend kan raken. */
    suspend fun tracks(t: Train): Train {
        if (t.stops.none { it.track == null }) return t
        val old = sporen[t.id]
        val clock = System.currentTimeMillis(); val now = Instant.now()
        val all = old == null || clock - old.at >= (if (old.tracks.isEmpty()) 50_000 else 900_000)
        val seen = known(t, old)
        if (!all && (clock - old!!.looked < 120_000 || seen.stops.none { it.track == null && it.soon(now) })) return seen
        val open = if (all) t else seen
        val own = perrons.missing(open, now)
        // Wat we ooit vonden houden we: in Frankrijk verdwijnt het spoor bij de bron zodra de trein voorbij is.
        val fresh = Found(if (all) clock else old!!.at, old?.tracks.orEmpty() + own + feed.tracks(known(open, Found(0, own)), now, if (all) TrainFeed.FAR else Stop.SOON), clock)
        android.util.Log.i("FamoSpoor", "${t.line}: ${t.stops.count { it.track == null }} haltes zonder spoor, ${fresh.tracks.size} gevonden")
        if (sporen.size > 50) sporen.clear()
        sporen[t.id] = fresh
        return known(t, fresh)
    }

    /** Een volledige rit met alle haltes, ook als ze nog moet vertrekken. */
    suspend fun full(id: String, train: Boolean): Train = try { feed.trip(id).let { if (train) direct.ride(it) ?: direct.abroad(it) else direct.local(it) } } catch (_: JSONException) { throw RouteError("Van deze rit kennen we de haltes niet.") }
        catch (e: RouteError) { throw e } catch (e: IOException) { throw RouteError(if (Net.offline(e)) "Zonder internet kan ik de haltes niet ophalen." else "De treinserver antwoordt niet. Probeer het zo dadelijk opnieuw.") }

    private fun refresh() {
        val t = chosen ?: return
        if (t.company == "GoVolta" || refreshing?.isActive == true || System.currentTimeMillis() - refreshedAt < 30_000) return
        refreshedAt = System.currentTimeMillis()
        refreshing = scope.launch {
            // Lukt het niet, dan rijdt de trein verder volgens de laatste tijden die we hebben.
            try { val full = feed.trip(t.id).let { direct.ride(it) ?: direct.abroad(known(it)) }; if (chosen?.id == t.id) { chosen = known(full, sporen[t.id]); control.showTrain(full); tracks(full).let { if (chosen?.id == t.id) chosen = it } } } catch (_: IOException) { } catch (_: JSONException) { }
        }
    }

    fun tap(id: String) { (volta?.running(Instant.now()).orEmpty() + trains).firstOrNull { it.id == id }?.let { choose(it, false) } }
    /** Kiest een trein. Met [go] springt de kaart ernaartoe en volgt ze hem. */
    fun choose(t: Train?, go: Boolean) {
        chosen = t; refreshedAt = 0; livedAt = 0; refreshing?.cancel()
        val s = t?.spot(Instant.now())
        spot = s
        control.showTrain(t)
        if (t == null) { control.chasing = false; if (!on) control.trains(emptyList()) }
        else if (go) { control.go(s?.at ?: t.stops.first().at, 11.5); control.chasing = s != null }
    }
    fun chase(v: Boolean) { control.chasing = v; if (v) spot?.let { control.stopFollowing(); control.chase(it.at) } }

    private companion object { const val BOARDS = 6 }

    suspend fun find(text: String): List<Train> {
        val now = Instant.now()
        val wanted = text.filter { it.isLetterOrDigit() }.uppercase()
        val own = timetable().coming(now).filter { wanted in it.line.replace(" ", "") || wanted in "GOVOLTA" }
        return own + try { feed.find(text, now) } catch (e: IOException) { if (own.isEmpty()) throw RouteError(if (Net.offline(e)) "Treinen zoeken lukt niet zonder internet." else "De treinserver antwoordt niet. Probeer het zo dadelijk opnieuw.") else emptyList() }
    }
    /** Wat je zonder zoeken te zien krijgt: European Sleeper als die onderweg is, en de volgende treinen van GoVolta. */
    suspend fun special(): Pair<List<Train>?, List<Train>> = coroutineScope {
        val now = Instant.now()
        val night = async { try { feed.sleepers(now) } catch (_: IOException) { null } catch (_: JSONException) { null } }
        val v = timetable()
        night.await() to v.coming(now)
    }
}
