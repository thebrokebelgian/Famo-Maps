package be.thebrokebelgian.famomaps

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Wat het scherm tijdens het navigeren toont. [at] is de positie op de route, of de echte positie als je ernaast zit. */
data class NavState(val route: Route, val target: Place, val progress: Progress? = null, val at: Point? = null, val bearing: Float = 0f, val speed: Float = 0f, val accuracy: Float = 0f, val rerouting: Boolean = false,
                    /** Het verkeer op de route, enkel met de auto. */ val roads: RoadState? = null, val offer: Offer? = null,
                    /** Pas als een meting echt nauwkeurig is. Ervoor toont de app al waar je ongeveer bent. */ val sure: Boolean = false,
                    /** De reis met het openbaar vervoer waar [route] een stuk van is. */ val trip: Trip? = null, /** Zoekt een andere reis. */ val searching: Boolean = false) {
    val car: Boolean get() = route.flavour.travel == Travel.CAR
}

/** Een route die door files nu vlugger is. [gain] in seconden. Zeg je niets, dan rijdt de app ze vanzelf vanaf [takes], in milliseconden sinds het toestel aanstaat. */
class Offer(val route: Route, val roads: RoadState?, val gain: Int, val takes: Long) { companion object { const val WAIT = 15_000L } }

/** Wat de begeleiding van een reis van buiten nodig heeft. */
interface TripHelp {
    /** Dezelfde reis met de laatste vertragingen, of null als dat nu niet lukt. */
    suspend fun renew(j: Journey): Journey?
    suspend fun again(from: Point, time: Instant, to: Point): Journey?
    fun side(l: Leg): ExitSide?
}

/** Gedeeld tussen het scherm, de auto en de dienst die blijft lopen als het scherm uit is. */
object Nav {
    private val shown = mutableStateOf<NavState?>(null)
    /** Voor wie geen Compose gebruikt, zoals het scherm in de auto. */
    val flow = MutableStateFlow<NavState?>(null)
    var state: NavState?
        get() = shown.value
        set(v) { shown.value = v; flow.value = v }
    var voice by mutableStateOf(true)
    internal var router: Router? = null
    internal var feed: Roads? = null
    internal var own = false
    internal var seed: Location? = null
    internal var help: TripHelp? = null
    internal var service: NavService? = null

    /** [own]: de route vertrekt van waar je bent. [seed]: de positie die de kaart al kent, om niet op een nieuwe te moeten wachten. */
    fun start(context: Context, route: Route, target: Place, router: Router, feed: Roads? = null, roads: RoadState? = null, own: Boolean = true, seed: Location? = null) {
        this.router = router; this.feed = feed; this.own = own; this.seed = seed; help = null
        state = NavState(route, target, roads = roads)
        launch(context)
    }
    fun start(context: Context, journey: Journey, target: Place, router: Router, help: TripHelp, own: Boolean, seed: Location?) {
        this.router = router; feed = null; this.own = own; this.seed = seed; this.help = help
        val first = TripGuide(journey).begin().trip
        state = NavState(first.now.road(), target, trip = first)
        launch(context)
    }
    private fun launch(context: Context) = try { context.startForegroundService(Intent(context, NavService::class.java)); Unit } catch (e: IllegalStateException) { state = null; throw e }
    /** Neemt de voorgestelde route, als je er nog op kan: intussen kan je de splitsing al voorbij zijn. */
    fun take(): Boolean {
        val s = state ?: return false; val o = s.offer ?: return false
        val fits = s.at == null || Traffic.Track(o.route).find(s.at, 60.0) != null
        state = if (fits) s.copy(route = o.route, roads = o.roads, offer = null, progress = null) else s.copy(offer = null)
        return fits
    }
    fun decline() { service?.declined(); state = state?.copy(offer = null) }
    fun skip(by: Int) { service?.skip(by) }
    /** Een nieuwe reis van waar je nu bent, of van waar je straks uitstapt. */
    fun again() { service?.again() }
    fun stop(context: Context) { state = null; context.stopService(Intent(context, NavService::class.java)) }
}

/** Een meting. [rank]: 2 voor gps, 1 voor wat Android uit alles samen maakt, 0 voor wifi en zendmasten. */
class Fix(val rank: Int, val accuracy: Float, val time: Long) {
    /** Of deze meting [last] mag vervangen. Ze komen door elkaar binnen: zonder keuze zou je positie heen en weer springen. */
    fun beats(last: Fix?): Boolean = last == null || time - last.time > 4000 || rank >= last.rank && accuracy < maxOf(Guide.ROUGH, last.accuracy * 2) || accuracy < last.accuracy / 2
}

class NavService : Service(), LocationListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var guide: Guide? = null
    private var tripper: TripGuide? = null
    private var speaker: Speaker? = null
    private val prefs by lazy { Store(this) }
    private var lock: PowerManager.WakeLock? = null
    private var rerouting: Job? = null
    private var shown = ""
    private var last: Fix? = null
    private var here: Location? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val state = Nav.state
        if (intent?.action == STOP || state == null) { Nav.state = null; stopSelf(); return START_NOT_STICKY }
        Nav.service = this
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Navigatie", NotificationManager.IMPORTANCE_LOW).apply { description = "De volgende afslag tijdens het navigeren" })
        val note = notification("Route naar ${state.target.name}", "Navigatie start")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) else startForeground(ID, note)
        if (speaker == null) speaker = Speaker(this, prefs.voice)
        if (lock == null) lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "famomaps:navigatie").apply { acquire(12 * 3600_000L) }
        rerouting?.cancel(); spare?.cancel(); spare = null; ticking?.cancel(); last = null; here = null
        if (state.trip != null) {
            tripper = TripGuide(state.trip.journey) { l -> Nav.help?.side(l) }
            follow()
            act(tripper!!.begin())
        } else { tripper = null; guide = Guide(state.route, Nav.own); name(state.route) }
        begin(state)
        listen()
        watch()
        return START_NOT_STICKY
    }

    /** Toont en zegt meteen iets, met de positie die de kaart of Android al kende. Gps heeft binnenshuis soms minuten nodig. */
    private fun begin(state: NavState) {
        val known = listOfNotNull(Nav.seed, Locator.last(this, 120_000)).filter { System.currentTimeMillis() - it.time < 120_000 }.maxByOrNull { it.time }
        Nav.seed = null
        // Zonder positie: de route vertrekt van waar je bij het plannen was, dus daar beginnen we.
        val first = known ?: if (!Nav.own || state.trip != null && state.trip.phase != Phase.WALK) null else Location("route").apply { state.route.points[0].let { latitude = it.lat; longitude = it.lon }; accuracy = 150f; time = System.currentTimeMillis() }
        // Gaat de eerste keer niet door de keuring: elke echte meting mag ze vervangen.
        if (first != null) use(Location(first).apply { removeSpeed(); removeBearing() })
    }

    @SuppressLint("MissingPermission")
    private fun listen() {
        val manager = getSystemService(LocationManager::class.java)
        manager.removeUpdates(this)
        val sources = Locator.sources(manager)
        try { if (sources.isEmpty()) speaker?.say("Zet je locatie aan om te navigeren.") else sources.forEach { manager.requestLocationUpdates(it, 1000L, 0f, this, Looper.getMainLooper()) } }
        catch (_: SecurityException) { Nav.state = null; stopSelf() }
    }

    override fun onLocationChanged(location: Location) {
        val fix = Fix(when (location.provider) { LocationManager.GPS_PROVIDER -> 2; LocationManager.NETWORK_PROVIDER -> 0; else -> 1 }, if (location.hasAccuracy()) location.accuracy else 20f, location.elapsedRealtimeNanos / 1_000_000)
        if (!fix.beats(last)) return
        last = fix
        use(location)
    }

    private fun use(location: Location) {
        val state = Nav.state ?: return
        here = location
        if (state.trip != null && state.trip.phase != Phase.WALK) { ride(); return }
        // Koos je zelf een vlottere route, dan begint de begeleiding opnieuw.
        val g = guide?.takeIf { it.route === state.route } ?: if (guide == null) return else Guide(state.route, true).also { guide = it; watch() }
        val at = location.point()
        val speed = if (location.hasSpeed()) location.speed else 0f
        val accuracy = if (location.hasAccuracy()) location.accuracy else 20f
        val heading = if (location.hasBearing() && speed > 1) location.bearing else null
        val step = g.update(at, accuracy, speed, SystemClock.elapsedRealtime(), heading)
        val p = step.progress
        val on = p.onRoute
        Nav.state = state.copy(progress = p, at = if (on) g.route.pointAt(p.along) else at, sure = accuracy <= Guide.ROUGH,
            bearing = if (on) g.route.bearingAt(p.along).toFloat() else if (location.hasBearing()) location.bearing else state.bearing, speed = speed, accuracy = accuracy)
        step.say?.let(::say)
        tell(p)
        if (step.lost) reroute(at, state, speed, heading) else if (step.doubt) prepare(at, state, speed, heading) else { spare?.cancel(); spare = null }
        if (state.trip != null) tripper?.let { act(it.update(at, accuracy, speed, Instant.now(), p.arrived, if (on) p.seconds else null)) }
        else if (p.arrived) finish()
    }
    private fun finish() { scope.launch { delay(45_000); if (Nav.state?.progress?.arrived == true) { Nav.state = null; stopSelf() } } }
    private var said = 0L
    /** Twee zinnen kort na elkaar horen bij elkaar: dan wacht de tweede tot de eerste uit is. */
    private fun say(text: String) {
        if (!Nav.voice) return
        val now = SystemClock.elapsedRealtime()
        speaker?.say(text, now - said < 3500)
        said = now
    }
    private fun Location.point() = Point(latitude, longitude)

    // Herberekenen

    private class Spare(val from: Point, val route: Deferred<Route>) { fun cancel() = route.cancel() }
    /** Een route die al berekend wordt terwijl nog niet vaststaat dat je fout zit. Zit je fout, dan is ze er meteen. */
    private var spare: Spare? = null
    private var asked = 0L
    private var origin: Point? = null
    private var running: Spare? = null

    private fun prepare(from: Point, state: NavState, speed: Float, heading: Float?) {
        val now = SystemClock.elapsedRealtime()
        // Vaak is het vals alarm, en de routeserver is gratis: niet vaker dan nodig vragen.
        if (spare != null || rerouting?.isActive == true || now - asked < 8_000) return
        asked = now
        spare = Spare(from, compute(from, state, speed, heading))
    }
    private fun compute(from: Point, state: NavState, speed: Float, heading: Float?): Deferred<Route> = scope.async {
        val router = Nav.router ?: throw RouteError("Geen route.")
        // Tegen dat de route er is, ben je al een eind verder.
        val start = if (heading != null && speed > 3) Geo.ahead(from, heading.toDouble(), minOf(speed * 1.5, 40.0)) else from
        val turn = heading?.takeIf { speed > 1.5 }?.toInt()
        val goal = goal(state)
        val rest = ahead(state.route, state.progress?.along ?: 0.0, from)
        val shut = if (state.car) Jams.closures(state.route, state.roads, state.progress?.along ?: 0.0) else emptyList()
        if (shut.isNotEmpty()) router.drive(start, goal, turn, shut, quick = true).first()
        else if (rest.isEmpty()) router.route(start, goal, if (state.route.nodes.isEmpty()) state.route.flavour else Flavour.BIKE_BALANCED, turn, quick = true)
        else router.through(start, rest, goal, state.route.flavour, turn)
    }
    private fun goal(state: NavState): Point = state.trip?.now?.to?.at ?: state.target.at

    private fun reroute(from: Point, state: NavState, speed: Float, heading: Float?) {
        val now = SystemClock.elapsedRealtime()
        if (rerouting?.isActive == true) {
            // Een berekening vanaf een plek waar je intussen ver vandaan bent, levert niets bruikbaars meer op.
            if (origin?.let { Geo.metres(it, from) > 250 } != true) return
            rerouting?.cancel(); running?.cancel(); asked = 0
        }
        // Sta je nog op dezelfde plek, dan levert opnieuw rekenen dezelfde route op.
        if (spare == null && now - asked < (if (origin?.let { Geo.metres(it, from) < 30 } == true) 30_000 else 4_000)) return
        val ready = spare?.takeIf { Geo.metres(it.from, from) < 120 } ?: run { spare?.cancel(); asked = now; Spare(from, compute(from, state, speed, heading)) }
        spare = null; origin = from; running = ready
        rerouting = scope.launch {
            Nav.state = Nav.state?.copy(rerouting = true)
            try {
                val route = ready.route.await()
                val s = Nav.state ?: return@launch
                if (s.route !== state.route) { Nav.state = s.copy(rerouting = false); return@launch }
                guide = Guide(route, true, if (s.trip == null || last(s.trip)) "Je bent er." else null, resumed = true)
                Nav.state = s.copy(route = route, progress = null, rerouting = false, roads = null, offer = null)
                // Die snelle route kent de files niet; meteen nakijken of er een betere is.
                compared = 0; watch()
                say("Nieuwe route.")
                // Meteen tonen waar je op de nieuwe route zit, niet pas bij de volgende meting.
                here?.let { l -> guide!!.update(l.point(), if (l.hasAccuracy()) l.accuracy else 20f, 0f, SystemClock.elapsedRealtime()).let { step -> Nav.state = Nav.state?.copy(progress = step.progress); step.say?.let(::say) } }
                // Straatnamen mogen iets later komen: de eerste afslag gaat voor.
                name(route)
            } catch (_: IOException) { Nav.state = Nav.state?.copy(rerouting = false) }
        }
    }
    /** Zoekt de straatnamen bij een route terwijl je al rijdt. */
    private fun name(route: Route) {
        if (route.flavour.travel == Travel.CAR || route.flavour == Flavour.RIDE) return
        scope.launch {
            val named = try { Nav.router?.named(route) ?: return@launch } catch (_: IOException) { return@launch }
            val s = Nav.state ?: return@launch
            if (s.route === route) { guide = guide?.takeIf { it.route === route }?.named(named) ?: Guide(named, true); Nav.state = s.copy(route = named) }
        }
    }

    // Openbaar vervoer

    private var ticking: Job? = null
    private fun last(t: Trip) = t.leg == t.journey.legs.lastIndex
    /** Ook zonder positie loopt de reis door, op de klok. Elke minuut komen de laatste vertragingen erbij. */
    private fun follow() {
        ticking = scope.launch {
            var round = 0
            while (true) {
                delay(5_000)
                val s = Nav.state?.takeIf { it.trip != null } ?: return@launch
                if (s.trip!!.phase != Phase.WALK) ride()
                if (++round % 10 == 1) launch {
                    val guide = tripper ?: return@launch
                    val old = guide.journey
                    val fresh = try { Nav.help?.renew(old) } catch (_: IOException) { null } ?: return@launch
                    if (tripper === guide && guide.journey === old) act(guide.renew(fresh))
                }
            }
        }
    }
    private fun ride() {
        val guide = tripper ?: return
        // Een oude meting zegt niets meer: in een tunnel blijft Android de laatste herhalen.
        val l = here?.takeIf { System.currentTimeMillis() - it.time < 20_000 }
        act(guide.update(l?.point(), l?.accuracy ?: 999f, if (l?.hasSpeed() == true) l.speed else 0f, Instant.now()))
    }

    private fun act(step: TripGuide.Step) {
        val s = Nav.state ?: return
        val t = step.trip
        if (step.done) {
            // Aan het einde van een wandeling heeft de wandelroute het al gezegd.
            if (s.progress?.arrived != true) step.say?.let(::say)
            ticking?.cancel(); tripper = null; guide = null
            Nav.state = s.copy(trip = t, progress = (s.progress ?: Guide(s.route).start()).copy(arrived = true, left = 0.0, toNext = 0.0, seconds = 0))
            getSystemService(NotificationManager::class.java).notify(ID, notification("Je bent er", s.target.name))
            finish(); return
        }
        step.say?.let(::say)
        if (step.moved) { enter(t); return }
        if (t.phase == Phase.WALK) { Nav.state = s.copy(trip = t); return }
        val line = s.route
        val riding = t.phase == Phase.RIDE
        val along = if (riding) t.along.coerceIn(0.0, line.length) else 0.0
        val due = t.now.let { if (riding) it.to.time else it.from.time }!!
        val seconds = Duration.between(Instant.now(), due).seconds.toInt().coerceAtLeast(0)
        val spot = here?.takeIf { System.currentTimeMillis() - it.time < 20_000 && it.accuracy <= 400 }?.point()
        Nav.state = s.copy(trip = t, progress = Progress(along, 0.0, line.turns.last(), line.length - along, null, line.length - along, seconds, false, true),
            at = if (riding) line.pointAt(along) else spot ?: t.now.from.at, bearing = if (riding) line.bearingAt(along, 60.0).toFloat() else 0f, speed = here?.speed ?: 0f, accuracy = here?.accuracy ?: 50f, sure = true)
        val title = if (riding) "Uitstappen in ${t.now.to.name}" else "${t.now.title} naar ${t.now.towards ?: t.now.to.name}"
        val text = if (riding) (if (t.stopsLeft == 1) "Volgende halte" else "Nog ${t.stopsLeft} haltes") + ", om ${t.now.to.time!!.clock()}" else "Vertrekt om ${t.now.from.time!!.clock()}" + (t.now.from.track?.let { ", ${t.now.ride.stand} $it" } ?: "")
        if (title + text != shown) { shown = title + text; getSystemService(NotificationManager::class.java).notify(ID, notification(title, text)) }
    }

    /** Begint een volgend stuk van de reis. */
    private fun enter(t: Trip) {
        val s = Nav.state ?: return
        rerouting?.cancel(); spare?.cancel(); spare = null; origin = null
        val line = t.now.road()
        guide = if (t.phase == Phase.WALK) Guide(line, true, if (last(t)) "Je bent er." else null) else null
        Nav.state = s.copy(route = line, trip = t, progress = guide?.start(), rerouting = false)
        if (t.phase != Phase.WALK) { ride(); return }
        here?.let { l -> Nav.state = Nav.state?.copy(at = l.point()) }
        // De reisplanner geeft enkel een lijn; onze eigen route kent ook de afslagen en vertrekt van waar je echt bent.
        rerouting = scope.launch {
            val from = here?.takeIf { it.accuracy <= 200 }?.point()?.takeIf { Geo.metres(it, t.now.from.at) < 3000 } ?: t.now.from.at
            val route = try { Nav.router?.route(from, t.now.to.at, line.flavour, quick = true) ?: return@launch } catch (_: IOException) { return@launch }
            val now = Nav.state ?: return@launch
            if (now.route !== line) return@launch
            guide = Guide(route, true, if (last(t)) "Je bent er." else null)
            Nav.state = now.copy(route = route, progress = guide!!.start())
            name(route)
        }
    }

    fun skip(by: Int) { tripper?.let { act(it.skip(by)) } }

    fun again() {
        val s = Nav.state?.takeIf { !it.searching } ?: return
        val t = s.trip ?: return
        val help = Nav.help ?: return
        val aboard = t.phase == Phase.RIDE && t.trouble != Trouble.PAST
        Nav.state = s.copy(searching = true)
        scope.launch {
            val from = if (aboard) t.now.to.at else here?.point() ?: t.now.from.at
            val time = if (aboard) t.now.to.time!!.plusSeconds(60) else Instant.now()
            val found = try { help.again(from, time, s.target.at) } catch (_: IOException) { null }
            val now = Nav.state ?: return@launch
            if (found == null) { Nav.state = now.copy(searching = false); say("Ik vind nu geen andere reis."); return@launch }
            val whole = if (aboard) Journey(found.id, t.now.from.time!!, found.end, found.transfers + 1, listOf(t.now) + found.legs) else found
            val guide = TripGuide(whole) { l -> help.side(l) }
            if (aboard) guide.aboard(t.along)
            tripper = guide
            Nav.state = now.copy(searching = false)
            say("Nieuwe reis.")
            act(guide.begin())
        }
    }

    private var watching: Job? = null
    private var compared = 0L
    private val warned = HashSet<String>()

    /** Ververst elke twee minuten het verkeer op de rest van de route, waarschuwt, en zoekt bij veel vertraging een vlottere weg. */
    private fun watch() {
        watching?.cancel()
        val feed = Nav.feed ?: return
        watching = scope.launch {
            while (true) {
                val before = Nav.state ?: return@launch
                val live = feed.on(listOf(before.route)).first()
                val s = Nav.state ?: return@launch
                if (s.route === before.route) {
                    Nav.state = s.copy(roads = live)
                    if (live != null && s.progress?.onRoute == true) { warn(live, s.progress); faster(s, live, feed) }
                }
                delay(120_000)
            }
        }
    }
    private fun warn(live: RoadState, p: Progress) {
        // Vlak voor een afslag gaat de afslag voor; de waarschuwing komt dan in de volgende ronde.
        if (p.toNext < 500) return
        val jam = live.jams.firstOrNull { it.to > p.along && it.from - p.along < 15_000 && it.delay >= 120 && "file ${(it.from / 2500).toInt()}" !in warned }
        val spot = live.spots.firstOrNull { it.kind in setOf(Hazard.ACCIDENT, Hazard.OBSTACLE, Hazard.BLOCKED) && it.from - p.along in 300.0..15_000.0 && "${it.kind} ${(it.from / 2500).toInt()}" !in warned }
        val text = listOfNotNull(
            spot?.let { warned += "${it.kind} ${(it.from / 2500).toInt()}"; "Over ${Guide.metres(it.from - p.along)} ${it.kind.label.lowercase()}." },
            jam?.let { warned += "file ${(it.from / 2500).toInt()}"; val m = (it.delay + 30) / 60; (if (it.from - p.along > 400) "Over ${Guide.metres(it.from - p.along)} file" else "File") + ", $m minuten vertraging." })
        if (text.isNotEmpty()) say(text.joinToString(" "))
    }
    private var refused = 0
    private var refusedAt = 0L
    fun declined() { refused = Nav.state?.offer?.gain ?: 0; refusedAt = SystemClock.elapsedRealtime(); taking?.cancel() }
    private var taking: Job? = null

    /** Zoekt een weg rond de files die nog komen. Wint die genoeg, dan neemt de app hem, tenzij je "Blijven" tikt. */
    private suspend fun faster(s: NavState, live: RoadState, feed: Roads) {
        val along = s.progress?.along ?: return; val here = s.at ?: return; val router = Nav.router ?: return
        val shut = Jams.closures(s.route, live, along)
        val late = live.delay(along)
        val now = SystemClock.elapsedRealtime()
        if (s.offer != null || late < Jams.WORTH && shut.isEmpty() || now - compared < 230_000 && compared > 0) return
        compared = now
        try {
            val dodge = Jams.dodge(s.route, live, along)
            // Eerst de weg rond de files vragen: de gewone beste route is meestal die waar je al op zit.
            val (route, roads) = (if (shut.isEmpty() && dodge.isEmpty()) emptyList() else try { router.drive(here, s.target.at, s.bearing.toInt().mod(360), shut + dodge).let { all -> all.zip(feed.on(all)) } } catch (_: IOException) { emptyList() })
                .ifEmpty { feed.plan(router, here, s.target.at, s.bearing.toInt().mod(360), shut) }.minBy { Jams.total(it) }
            val cur = Nav.state?.takeIf { it.route === s.route } ?: return
            val gain = s.route.secondsFrom(cur.progress?.along ?: along) + (cur.roads ?: live).delay(cur.progress?.along ?: along) - Jams.total(route to roads)
            if (gain < Jams.GAIN && shut.isEmpty()) return
            // Zei je daarnet nee, dan enkel opnieuw als het intussen veel meer scheelt.
            if (shut.isEmpty() && refusedAt > 0 && now - refusedAt < 900_000 && gain < refused + 240) return
            val offer = Offer(route, roads, gain, SystemClock.elapsedRealtime() + Offer.WAIT)
            Nav.state = cur.copy(offer = offer)
            val way = route.via?.let { " via $it" }.orEmpty()
            say(if (shut.isNotEmpty()) "De weg voor je is afgesloten. Ik neem een andere route$way." else "${if (late >= Jams.WORTH) "Er staat file. " else ""}Een andere route$way is ${(gain + 30) / 60} minuten vlugger. Ik neem ze, tenzij je op Blijven tikt.")
            taking?.cancel()
            taking = scope.launch {
                delay(Offer.WAIT)
                if (Nav.state?.offer === offer) { if (Nav.take()) compared = SystemClock.elapsedRealtime() else compared = 0 }
            }
        } catch (_: IOException) { }
    }

    /** Knooppunten die nog komen. Ben je al dichter bij het volgende, dan sturen we je niet terug naar het vorige. */
    private fun ahead(r: Route, along: Double, here: Point): List<Pair<String, Point>> {
        val left = r.nodes.filter { it.at > along + 20 }
        val skip = left.size >= 2 && Geo.metres(here, left[1].place) < Geo.metres(here, left[0].place)
        return left.drop(if (skip) 1 else 0).map { it.number to it.place }
    }

    private fun tell(p: Progress) {
        val title = if (p.arrived) "Je bent er" else if (!p.onRoute) "Ga naar de route" else "${distance(p.toNext)}: ${p.next.text().replaceFirstChar { it.lowercase() }}"
        val node = Nav.state?.route?.nodes?.firstOrNull { it.at > p.along }
        val text = "Nog ${distance(p.left)}, ${minutes(p.seconds + (Nav.state?.roads?.delay(p.along) ?: 0))}" + if (node != null) ", knooppunt ${node.number} over ${distance(node.at - p.along)}" else ""
        if (title + text == shown) return
        shown = title + text
        getSystemService(NotificationManager::class.java).notify(ID, notification(title, text))
    }

    private fun notification(title: String, text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, NavService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_nav).setContentTitle(title).setContentText(text).setContentIntent(open).setOngoing(true)
            .setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_NAVIGATION).setVisibility(Notification.VISIBILITY_PUBLIC).setColor(0xFF0279B8.toInt())
            .addAction(Notification.Action.Builder(null, "Stoppen", stop).build()).build()
    }

    override fun onProviderDisabled(provider: String) { if (Locator.sources(getSystemService(LocationManager::class.java)).isEmpty()) speaker?.say("Je locatie staat uit.") }
    override fun onProviderEnabled(provider: String) = Unit
    @Deprecated("Nodig voor Android 9 en ouder") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    override fun onDestroy() {
        getSystemService(LocationManager::class.java).removeUpdates(this)
        taking?.cancel(); scope.cancel(); speaker?.close(); lock?.takeIf { it.isHeld }?.release()
        Nav.state = null
        if (Nav.service === this) Nav.service = null
        super.onDestroy()
    }

    private companion object { const val STOP = "stop"; const val CHANNEL = "navigatie"; const val ID = 1 }
}

fun minutes(seconds: Int): String = (seconds + 30).div(60).coerceAtLeast(1).let { if (it < 60) "$it min" else "${it / 60} u ${"%02d".format(it % 60)}" }
