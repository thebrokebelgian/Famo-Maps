package be.thebrokebelgian.famomaps

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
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
class Tracker(private val context: Context, private val scope: CoroutineScope, private val control: MapControl, private val store: Store, private val perrons: Perrons, private val say: (String) -> Unit) {
    private val feed = TrainFeed()
    private var volta: GoVolta? = null
    var on by mutableStateOf(store.trains); private set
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

    fun show(v: Boolean) { on = v; store.trains = v; failed = false; if (!v) { trains = emptyList(); area = null; if (chosen == null) control.trains(emptyList()) } }

    /** Elke seconde, zolang de kaart zichtbaar is. */
    suspend fun tick() {
        val now = Instant.now()
        if (on) fetchIfNeeded(now)
        if (busy) goVolta(now)
        refresh()
        val pick = chosen
        val v = volta
        val dots = withContext(Dispatchers.Default) {
            val moving = if (!on) emptyList() else (trains + v?.running(now).orEmpty()).filter { it.id != pick?.id }.mapNotNull { t -> t.spot(now)?.let { t to it } }
            val all = if (pick == null) moving else moving.filter { (t, s) -> t.number != pick.number || pick.spot(now)?.let { Geo.metres(it.at, s.at) > 6000 } ?: true }
            Train.unique(all).map { (t, s) -> Dot(t.id, t.line, t.kind, s, t.stops[s.next].delay, false) }
        }
        if (chosen !== pick) return
        val here = pick?.spot(now)
        spot = here
        control.trains(dots + listOfNotNull(here?.let { Dot(pick.id, pick.line, pick.kind, it, pick.stops[it.next].delay, true) }))
        if (here != null) control.chase(here.at)
    }

    private fun fetchIfNeeded(now: Instant) {
        val view = control.view() ?: return
        val zoom = control.zoom
        if (zoom < 4.5) return
        val wide = zoom < 7.3
        val time = System.currentTimeMillis()
        val old = area
        val inside = old != null && view.south >= old.south && view.north <= old.north && view.west >= old.west && view.east <= old.east
        // Na een fout wachten we wat langer; tijdens het schuiven niet bij elke tik opnieuw vragen.
        if (inside && wide == far && time - fetchedAt < 60_000 || time - triedAt < (if (failed) 20_000 else 3_000) || fetching?.isActive == true) return
        triedAt = time
        val dy = (view.north - view.south) * .25; val dx = (view.east - view.west) * .25
        val box = Box(view.south - dy, view.west - dx, view.north + dy, view.east + dx)
        fetching = scope.launch {
            try {
                val precision = if (zoom >= 11) 5 else if (zoom >= 8) 4 else 3
                val list = feed.around(box, wide, precision, now)
                if (on) { trains = list; area = box; far = wide; fetchedAt = System.currentTimeMillis(); failed = false }
            } catch (e: IOException) { if (!failed) say(if (Net.offline(e)) "Treinen volgen lukt niet zonder internet." else "De treinserver antwoordt niet. Ik probeer het vanzelf opnieuw."); failed = true } catch (_: JSONException) { failed = true }
        }
    }

    private suspend fun timetable(): GoVolta = volta ?: withContext(Dispatchers.IO) { GoVolta(context.assets.open("govolta.json").bufferedReader().readText()) }.also { volta = it }
    private suspend fun goVolta(now: Instant) {
        val v = timetable()
        val today = now.atZone(GoVolta.ZONE).toLocalDate()
        if (asked != today) { asked = today; scope.launch { v.refresh(context, today) } }
        val time = System.currentTimeMillis()
        if (time - livedAt > 60_000) {
            livedAt = time
            // Ook een gekozen trein die vandaag nog moet vertrekken: zijn spoor is dan al gekend.
            scope.launch { live(v, (v.running(now) + listOfNotNull(chosen?.takeIf { it.company == "GoVolta" && it.start < now.plusSeconds(86_400) })).distinctBy { it.id }) }
        }
        chosen?.takeIf { it.company == "GoVolta" }?.let { old -> v.find(old.id)?.let { if (it !== old) { chosen = it; control.showTrain(it) } } }
    }
    private var livedAt = 0L
    private suspend fun live(v: GoVolta, trains: List<Train>) = trains.forEach { v.live(it.id, perrons.goVolta(it)) }
    private var asked: LocalDate? = null

    private fun refresh() {
        val t = chosen ?: return
        if (t.company == "GoVolta" || refreshing?.isActive == true || System.currentTimeMillis() - refreshedAt < 30_000) return
        refreshedAt = System.currentTimeMillis()
        refreshing = scope.launch {
            // Lukt het niet, dan rijdt de trein verder volgens de laatste tijden die we hebben.
            try { val full = feed.trip(t.id); if (chosen?.id == t.id) { chosen = full; control.showTrain(full) } } catch (_: IOException) { } catch (_: JSONException) { }
        }
    }

    fun tap(id: String) { (trains + volta?.running(Instant.now()).orEmpty()).firstOrNull { it.id == id }?.let { choose(it, false) } }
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
        v.refresh(context, now.atZone(GoVolta.ZONE).toLocalDate())
        night.await() to v.coming(now)
    }
}
