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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Wat het scherm tijdens het navigeren toont. [at] is de positie op de route, of de echte positie als je ernaast zit. */
data class NavState(val route: Route, val target: Place, val progress: Progress? = null, val at: Point? = null, val bearing: Float = 0f, val speed: Float = 0f, val accuracy: Float = 0f, val rerouting: Boolean = false,
                    /** Het verkeer op de route, enkel met de auto. */ val roads: RoadState? = null, val offer: Offer? = null)

/** Een route die door files nu vlugger is. [gain] in seconden. */
class Offer(val route: Route, val roads: RoadState?, val gain: Int)

/** Gedeeld tussen het scherm en de dienst die blijft lopen als het scherm uit is. */
object Nav {
    var state by mutableStateOf<NavState?>(null)
    var voice by mutableStateOf(true)
    internal var router: Router? = null
    internal var feed: Roads? = null

    fun start(context: Context, route: Route, target: Place, router: Router, feed: Roads? = null, roads: RoadState? = null) {
        this.router = router; this.feed = feed
        state = NavState(route, target, roads = roads)
        context.startForegroundService(Intent(context, NavService::class.java))
    }
    fun take() { state?.let { s -> s.offer?.let { state = s.copy(route = it.route, roads = it.roads, offer = null, progress = null) } } }
    fun decline() { state = state?.copy(offer = null) }
    fun stop(context: Context) { state = null; context.stopService(Intent(context, NavService::class.java)) }
}

class NavService : Service(), LocationListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var guide: Guide? = null
    private var speaker: Speaker? = null
    private val prefs by lazy { Store(this) }
    private var lock: PowerManager.WakeLock? = null
    private var rerouting: Job? = null
    private var lastReroute = 0L
    private var shown = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val state = Nav.state
        if (intent?.action == STOP || state == null) { Nav.state = null; stopSelf(); return START_NOT_STICKY }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Navigatie", NotificationManager.IMPORTANCE_LOW).apply { description = "De volgende afslag tijdens het navigeren" })
        val note = notification("Route naar ${state.target.name}", "Wachten op gps")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) else startForeground(ID, note)
        guide = Guide(state.route)
        if (speaker == null) speaker = Speaker(this, prefs.voice)
        if (lock == null) lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "famomaps:navigatie").apply { acquire(12 * 3600_000L) }
        listen()
        watch()
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun listen() {
        val manager = getSystemService(LocationManager::class.java)
        manager.removeUpdates(this)
        val provider = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).firstOrNull { manager.allProviders.contains(it) && manager.isProviderEnabled(it) }
        try { if (provider != null) manager.requestLocationUpdates(provider, 1000L, 0f, this, Looper.getMainLooper()) else speaker?.say("Zet je locatie aan om te navigeren.") }
        catch (_: SecurityException) { Nav.state = null; stopSelf() }
    }

    override fun onLocationChanged(location: Location) {
        val state = Nav.state ?: return
        // Koos je zelf een vlottere route, dan begint de begeleiding opnieuw.
        val g = guide?.takeIf { it.route === state.route } ?: if (guide == null) return else Guide(state.route).also { guide = it; watch() }
        val here = Point(location.latitude, location.longitude)
        // Een heel onnauwkeurige meting vertelt niet aan welke kant van het kruispunt je staat.
        if (location.hasAccuracy() && location.accuracy > 100) return
        val speed = if (location.hasSpeed()) location.speed else 0f
        val step = g.update(here, if (location.hasAccuracy()) location.accuracy else 20f, speed, SystemClock.elapsedRealtime())
        val p = step.progress
        val on = p.onRoute
        Nav.state = state.copy(progress = p, at = if (on) g.route.pointAt(p.along) else here,
            bearing = if (on) g.route.bearingAt(p.along).toFloat() else if (location.hasBearing()) location.bearing else state.bearing, speed = speed, accuracy = location.accuracy)
        step.say?.let { if (Nav.voice) speaker?.say(it) }
        tell(p)
        if (step.lost) reroute(here, state, if (location.hasBearing() && speed > 1) location.bearing.toInt() else null)
        if (p.arrived) scope.launch { delay(45_000); if (Nav.state?.progress?.arrived == true) { Nav.state = null; stopSelf() } }
    }

    private fun reroute(from: Point, state: NavState, heading: Int?) {
        val now = SystemClock.elapsedRealtime()
        if (rerouting?.isActive == true || now - lastReroute < 12_000) return
        val router = Nav.router ?: return
        lastReroute = now
        rerouting = scope.launch {
            Nav.state = Nav.state?.copy(rerouting = true)
            try {
                val rest = ahead(state.route, state.progress?.along ?: 0.0, from)
                val route = if (rest.isEmpty()) router.route(from, state.target.at, if (state.route.nodes.isEmpty()) state.route.flavour else Flavour.BIKE_BALANCED, heading)
                    else router.through(from, rest, state.target.at, state.route.flavour, heading)
                val s = Nav.state ?: return@launch
                guide = Guide(route)
                Nav.state = s.copy(route = route, progress = null, rerouting = false, roads = null, offer = null)
                watch()
                if (Nav.voice) speaker?.say("Nieuwe route.")
                // Straatnamen mogen iets later komen: de eerste afslag gaat voor.
                val named = router.named(route)
                if (Nav.state?.route === route) { Nav.state = Nav.state?.copy(route = named); guide = Guide(named).also { fresh -> Nav.state?.at?.let { fresh.quiet(it) } } }
            } catch (_: IOException) { Nav.state = Nav.state?.copy(rerouting = false) }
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
                    Nav.state = s.copy(roads = live, offer = null)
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
        if (text.isNotEmpty() && Nav.voice) speaker?.say(text.joinToString(" "))
    }
    private suspend fun faster(s: NavState, live: RoadState, feed: Roads) {
        val along = s.progress?.along ?: return; val here = s.at ?: return; val router = Nav.router ?: return
        val shut = live.spots.filter { it.kind == Hazard.CLOSED && it.to > along }
        val late = live.delay(along)
        val now = SystemClock.elapsedRealtime()
        if (late < 300 && shut.isEmpty() || now - compared < 300_000 && compared > 0) return
        compared = now
        try {
            val all = router.drive(here, s.target.at, s.bearing.toInt().mod(360), shut.map { s.route.pointAt((it.from + it.to) / 2) })
            val (route, roads) = all.zip(feed.on(all)).minBy { (r, t) -> r.seconds + (t?.delay() ?: 0) }
            val gain = s.route.secondsFrom(along) + late - route.seconds - (roads?.delay() ?: 0)
            val cur = Nav.state?.takeIf { it.route === s.route } ?: return
            if (gain < 180 && shut.isEmpty()) return
            Nav.state = cur.copy(offer = Offer(route, roads, gain))
            if (Nav.voice) speaker?.say(if (shut.isNotEmpty()) "De weg voor je is afgesloten. Op het scherm staat een andere route." else "Er is een route die ${(gain + 30) / 60} minuten vlugger is. Ze staat op het scherm.")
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

    override fun onProviderDisabled(provider: String) { speaker?.say("Je locatie staat uit.") }
    override fun onProviderEnabled(provider: String) = Unit
    @Deprecated("Nodig voor Android 9 en ouder") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    override fun onDestroy() {
        getSystemService(LocationManager::class.java).removeUpdates(this)
        scope.cancel(); speaker?.close(); lock?.takeIf { it.isHeld }?.release()
        Nav.state = null
        super.onDestroy()
    }

    private companion object { const val STOP = "stop"; const val CHANNEL = "navigatie"; const val ID = 1 }
}

fun minutes(seconds: Int): String = (seconds + 30).div(60).coerceAtLeast(1).let { if (it < 60) "$it min" else "${it / 60} u ${"%02d".format(it % 60)}" }
