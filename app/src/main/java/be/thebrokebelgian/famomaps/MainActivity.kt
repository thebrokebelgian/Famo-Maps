package be.thebrokebelgian.famomaps

import android.app.Application
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class MainActivity : ComponentActivity() {
    private val ui by viewModels<Ui>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Waak.start(this) { ui }
        Crash.watch(this)
        if (savedInstanceState == null) asked(intent)
        bars(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        setContent {
            val dark = ui.theme == ThemeChoice.DARK || ui.theme == ThemeChoice.SYSTEM && isSystemInDarkTheme()
            SideEffect { bars(dark) }
            FamoTheme(dark) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) { FamoApp(ui) }
            }
        }
    }

    /** Een vraag van de assistent, zoals "navigeer naar Gent". */
    private fun asked(intent: android.content.Intent?) {
        when (val what = Hearing.asked(intent?.data)) { is Point -> ui.planTo(Place("Gekozen plek", "", what)); is String -> ui.hear(what) }
        intent?.data = null
    }
    override fun onNewIntent(intent: android.content.Intent) { super.onNewIntent(intent); asked(intent) }

    override fun onResume() { super.onResume(); ui.updates.back() }

    override fun onStop() {
        super.onStop()
        ui.rememberView()
    }

    private fun bars(dark: Boolean) {
        val clear = android.graphics.Color.TRANSPARENT
        val style = if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
        enableEdgeToEdge(style, style)
    }
}

/** Toestand van de app; overleeft draaien en wisselen van thema. */
class Ui(app: Application) : AndroidViewModel(app) {
    private val store = Store(app)
    private val tools = Tools.of(app)
    private val tileStore = tools.store
    private val search = Search()
    val tiles = tools.tiles
    val control = MapControl(app, tiles)
    val snackbar = SnackbarHostState()

    // Kaartlagen met onderdelen
    var cycle by mutableStateOf(store.cycle); private set
    var ov by mutableStateOf(store.ov); private set
    var relief by mutableStateOf(store.relief); private set
    fun pickCycle(v: Pick<Cycle>) { cycle = v; store.cycle = v; bikes.show(Cycle.VELO in v.shown) }
    fun pickOv(v: Pick<Ov>) { ov = v; store.ov = v; tracker.show(Ov.TRAIN in v.shown) }
    var auto by mutableStateOf(store.auto); private set
    fun pickAuto(v: Pick<Auto>) { auto = v; store.auto = v; flow.show(v.on) }
    val flow by lazy { FlowLayer(viewModelScope, control, roads, auto.on, ::say) }
    var spots by mutableStateOf(store.spots); private set
    /** Achter het stuur leiden zaken af: daar staan ze uit, tot je ze zelf weer aanzet. */
    private var quiet by mutableStateOf(false)
    val venues: Pick<Venue> get() = if (quiet && Nav.state != null) spots.copy(on = false) else spots
    fun pickSpots(v: Pick<Venue>) { quiet = false; spots = v; store.spots = v }
    val infos = PlaceInfos()
    val updates = Updates(app, viewModelScope)
    var depth by mutableStateOf(store.depth); private set
    fun showDepth(on: Boolean) { depth = on; store.depth = on }
    fun flip(r: Relief) { relief = if (r in relief) relief - r else relief + r; store.relief = relief }

    private val perrons = Perrons()
    private val direct = Direct(perrons, Live(Live.SavedBudget(app.getSharedPreferences("live", android.content.Context.MODE_PRIVATE))))
    val tracker by lazy { Tracker(app, viewModelScope, control, Ov.TRAIN in ov.shown, perrons, direct, ::say) }
    val bikes by lazy { Bikes(viewModelScope, control, Cycle.VELO in cycle.shown, ::say) }

    var tab by mutableStateOf(Tab.MAP)
    var theme by mutableStateOf(store.theme); private set
    var base by mutableStateOf(store.base); private set
    var places by mutableStateOf(store.places); private set
    var selected by mutableStateOf<Place?>(null); private set
    var query by mutableStateOf(""); private set
    var results by mutableStateOf<List<Place>?>(null); private set
    /** Waarom zoeken mislukte, of null. */
    var searchError by mutableStateOf<String?>(null); private set
    var download by mutableStateOf<Tiles.Progress?>(null); private set
    var used by mutableStateOf(0L to 0L); private set
    val start = store.view

    // Route plannen
    val router = tools.router
    var plan by mutableStateOf<Plan?>(null); private set
    /** Welk veld van de planner een zoekresultaat krijgt; null is gewoon zoeken. */
    var field by mutableStateOf<PlanField?>(null)
    var regions by mutableStateOf(router.installed()); private set
    var fetching by mutableStateOf<Pair<Region, Float>?>(null); private set
    private var planning: Job? = null
    private var fetchJob: Job? = null

    val roads = tools.roads
    /** Waterbus en veer in Antwerpen. */
    /** Flibco en de Airport Express. */
    val coaches by lazy { Coaches(app.assets.open("autocar.json").bufferedReader().use { it.readText() }) }
    private val boats by lazy { Boats(app.assets.open("veren.json").bufferedReader().use { it.readText() }) }
    /** Perronkanten, van het toestel gelezen zodra de app start. */
    var exits by mutableStateOf(Exits(emptyList())); private set

    fun planTo(to: Place?) { tracker.choose(null, false); select(null); change(Plan(null, to, store.travel)) }
    /** Een zoekresultaat gaat naar de planner als die erom vroeg, anders naar de kaart. */
    fun chosen(p: Place) { if (field != null) setField(p) else open(p) }
    fun setField(p: Place?) {
        val now = plan ?: return
        change(if (field == PlanField.FROM) now.copy(from = p) else now.copy(to = p))
        field = null
    }
    fun swap() { plan?.let { p -> change(p.copy(from = p.to, to = p.from ?: Place(HERE, "", control.position() ?: return say("Je positie is nog niet gekend.")))) } }
    fun travel(t: Travel) { store.travel = t; plan?.let { change(it.copy(travel = t)) } }
    fun flavour(f: Flavour) { plan?.let { plan = it.copy(chosen = f); drawPlan() } }
    fun closePlan() { planning?.cancel(); plan = null; field = null; steps = emptyList(); control.onNode = null; control.onHold = null; control.showRoutes(null); control.mark(null) }
    fun retryPlan() { plan?.let(::change) }

    private fun change(next: Plan) {
        planning?.cancel()
        control.onHold = { p -> plan?.let { change(it.copy(to = p)) } }
        val fresh = next.copy(routes = emptyMap(), roads = emptyMap(), error = null, busy = next.to != null, chosen = Flavour.of(next.travel).firstOrNull() ?: Flavour.BIKE_BALANCED, journeys = emptyList(), journey = 0, earlier = null, later = null)
        plan = fresh
        control.showRoutes(null)
        control.mark(fresh.to?.at)
        control.onNode = if (fresh.travel == Travel.BIKE) ::pickNode else null
        val picked = fresh.picked?.takeIf { fresh.travel == Travel.BIKE }
        if (fresh.to == null && picked == null) return
        if (picked != null) plan = fresh.copy(busy = true, chosen = Flavour.BIKE_NODES)
        planning = viewModelScope.launch {
            val from = fresh.from?.at ?: Locator.now(getApplication(), control.position())
            if (from == null) { plan = plan?.copy(busy = false, error = "Ik ken je positie niet. Zet je locatie aan of kies een vertrekpunt."); return@launch }
            if (picked != null) { ownNodes(from, picked, fresh.to); return@launch }
            val to = fresh.to!!
            plan = plan?.copy(start = from, offline = router.offline(from, to.at))
            if (fresh.travel == Travel.TRANSIT) { journeys(from, to.at, null); return@launch }
            if (fresh.travel == Travel.CAR) { drive(from, to.at); return@launch }
            var problem: String? = null
            for (f in Flavour.of(fresh.travel)) {
                try {
                    val route = router.route(from, to.at, f)
                    // Dezelfde weg onder een andere naam helpt niemand.
                    if (plan!!.routes.values.none { abs(it.length - route.length) < 15 && it.points.size == route.points.size }) {
                        plan = plan?.let { it.copy(routes = it.routes + (f to route), chosen = if (it.routes.isEmpty()) f else it.chosen) }
                        drawPlan()
                    }
                } catch (e: IOException) { problem = e.message; if (plan?.routes?.isEmpty() != false) break }
            }
            plan = plan?.copy(busy = false, error = problem.takeIf { plan?.routes?.isEmpty() == true })
        }
    }
    /** Eerst de routes zelf, dan het verkeer erbij. De snelste met files meegerekend komt bovenaan. */
    private suspend fun drive(from: Point, to: Point) {
        val keys = Flavour.of(Travel.CAR)
        plan = plan?.copy(offline = true)
        try {
            val ranked = roads.plan(router, from, to) { first -> plan = plan?.copy(routes = keys.zip(first).toMap()); drawPlan() }
            val picked = plan?.let { it.routes[it.chosen] }.takeIf { plan?.chosen != Flavour.CAR_BEST }
            plan = plan?.copy(routes = keys.zip(ranked.map { it.first }).toMap(), roads = keys.zip(ranked.map { it.second }).mapNotNull { (k, s) -> s?.let { k to it } }.toMap(),
                chosen = ranked.indexOfFirst { it.first === picked }.let { if (it < 0) Flavour.CAR_BEST else keys[it] }, busy = false)
            drawPlan()
        } catch (e: IOException) { plan = plan?.copy(busy = false, error = e.message.takeIf { plan?.routes?.isEmpty() == true }) }
    }

    // Fietsknooppunten

    /** Een tik op een knooppunt: het eerste begint een eigen route, elk volgende verlengt ze langs het netwerk. */
    private fun pickNode(number: String, at: Point) {
        val p = plan ?: return
        viewModelScope.launch {
            val net = try { router.nodes() } catch (_: IOException) { return@launch say("De knooppunten konden niet geladen worden.") }
            val tapped = net.at(at, number) ?: return@launch
            val sofar = p.picked.orEmpty()
            if (sofar.lastOrNull() == tapped) return@launch
            val more = if (sofar.isEmpty()) listOf(tapped) else withContext(Dispatchers.Default) { net.between(sofar.last(), tapped) }?.drop(1) ?: return@launch say("Knooppunt $number hangt niet aan je route vast.")
            // Bestemming die je eerder koos, blijft het einde; anders eindigt de rit aan het laatste knooppunt.
            if (plan === p || plan?.picked == p.picked) { steps = steps + sofar.size; change(plan!!.copy(picked = sofar + more)) }
        }
    }
    /** Hoe lang de route was voor elke tik, om stap voor stap terug te kunnen. */
    private var steps = emptyList<Int>()
    fun unpick() { val p = plan ?: return; val n = steps.lastOrNull() ?: 0; steps = steps.dropLast(1); change(p.copy(picked = p.picked?.take(n)?.ifEmpty { null })) }
    fun automatic() { steps = emptyList(); plan?.let { change(it.copy(picked = null)) } }

    private suspend fun ownNodes(from: Point, picked: List<Int>, to: Place?) {
        try {
            val net = router.nodes()
            val via = picked.map { net.number(it) to net.place(it) }
            val end = to?.at ?: via.last().second
            plan = plan?.copy(start = from, offline = router.offline(from, end))
            val route = router.through(from, via, end, Flavour.BIKE_NODES)
            plan = plan?.copy(routes = mapOf(Flavour.BIKE_NODES to route), chosen = Flavour.BIKE_NODES, busy = false)
            drawPlan()
        } catch (e: IOException) { plan = plan?.copy(busy = false, error = e.message) }
    }

    // Openbaar vervoer
    val transit = Transit()
    var choice by mutableStateOf(store.transit); private set
    /** De reis waarvan de details openstaan. */
    var journey by mutableStateOf<Journey?>(null); private set

    private suspend fun journeys(from: Point, to: Point, cursor: String?) {
        val asked = plan ?: return
        try {
            // Ook de autocars naar de luchthaven kent hij niet. Ze zoeken tegelijk, want daar kan nog een trein bij horen.
            val coach = if (cursor != null || Ride.COACH in choice.skip) null else viewModelScope.async<List<Journey>> { try { coaches.journeys(from, to, asked.time ?: java.time.Instant.now(), asked.arrive) { a, b, t, last -> transit.plan(a, b, t, last, choice).list.filter { !it.cancelled } } } catch (_: IOException) { emptyList() } }
            // De boten kent de reisplanner niet; die leggen we ernaast, als ze niet veel later aankomen dan de rest.
            val water = if (cursor != null || Ride.FERRY in choice.skip) emptyList() else boats.journeys(from, to, asked.time ?: java.time.Instant.now(), asked.arrive)
            val page = try { transit.plan(from, to, asked.time, asked.arrive, choice, cursor) } catch (e: IOException) { if (water.isEmpty() && coach?.await().isNullOrEmpty()) throw e else Journeys(emptyList(), null, null) }.let { p ->
                val last = p.list.maxOfOrNull { it.end }; val quick = p.list.minOfOrNull { it.minutes }
                Journeys(p.list + water.filter { w -> last == null || w.end <= last.plusSeconds(900) && w.minutes <= quick!! + 30 } + coach?.await().orEmpty().filter { Coaches.worth(it, p.list) }, p.earlier, p.later)
            }
            val before = cursor != null && cursor == asked.earlier
            plan = plan?.let { p ->
                val all = (if (before) page.list + p.journeys else p.journeys + page.list).distinctBy { j -> j.start to j.rides.map { it.trip } }.sortedBy { if (p.arrive) it.end else it.start }
                p.copy(busy = false, journeys = all, journey = if (cursor == null) (if (p.arrive) all.lastIndex.coerceAtLeast(0) else 0) else all.indexOfFirst { j -> page.list.any { it === j } }.coerceAtLeast(0),
                    earlier = if (cursor == null || before) page.earlier else p.earlier, later = if (cursor == null || !before) page.later else p.later,
                    error = if (all.isEmpty()) "Geen reis gevonden rond dit uur. " + (if (choice.skip.isEmpty()) "Probeer een ander moment." else "Je sluit vervoersmiddelen uit; kijk bij de voorkeuren.") else null)
            }
            drawPlan()
        } catch (e: IOException) { plan = plan?.copy(busy = false, error = if (plan?.journeys?.isEmpty() == true) e.message else null); if (cursor != null) say(e.message ?: "Dat lukt nu niet.") }
    }
    fun moreJourneys(later: Boolean) {
        val p = plan ?: return
        val from = p.start ?: return
        val to = p.to ?: return
        val cursor = (if (later) p.later else p.earlier) ?: return
        if (p.busy) return
        plan = p.copy(busy = true)
        planning = viewModelScope.launch { journeys(from, to.at, cursor) }
    }
    fun pick(i: Int) { plan = plan?.copy(journey = i); drawPlan() }
    fun at(time: java.time.Instant?, arrive: Boolean) { plan?.let { change(it.copy(time = time, arrive = arrive && time != null)) } }
    fun prefer(c: TransitChoice) { if (c == choice) return; choice = c; store.transit = c; plan?.takeIf { it.travel == Travel.TRANSIT }?.let(::change) }
    var avoid by mutableStateOf(store.avoid); private set
    fun avoid(v: Set<Avoid>) { if (v == avoid) return; avoid = v; store.avoid = v; plan?.takeIf { it.travel == Travel.CAR }?.let(::change) }
    fun openJourney(j: Journey) {
        journey = j
        viewModelScope.launch { direct.fill(j).let { full -> if (journey === j) swap(j, full) } }
    }
    private fun swap(old: Journey, new: Journey) { journey = new; plan = plan?.let { p -> p.copy(journeys = p.journeys.map { if (it === old) new else it }) } }
    fun closeJourney() { journey = null }
    /** Laatste vertragingen ophalen; lukt het niet, dan blijft staan wat we hadden. */
    suspend fun refreshJourney(): Boolean {
        val old = journey ?: return false
        if (boats.owns(old.id)) return true
        // De autocar zelf is niet live, maar de trein of bus ervoor wel.
        if (Coaches.own(old.id)) { val new = direct.fill(old); if (journey === old) swap(old, new); return true }
        return try {
            val new = direct.fill(transit.refresh(old))
            if (journey === old) swap(old, new)
            true
        } catch (_: IOException) { false } catch (_: org.json.JSONException) { false }
    }
    /** Met de fiets of te voet naar een halte uit je reis, met gesproken aanwijzingen. */
    fun guideTo(leg: Leg) {
        val target = Place(leg.to.name.let { if (it == "END") plan?.to?.name ?: "je bestemming" else it }, "", leg.to.at)
        viewModelScope.launch {
            val from = Locator.now(getApplication(), control.position()) ?: return@launch say("Ik ken je positie niet. Staat je locatie aan?")
            try {
                val route = router.route(from, target.at, if (leg.ride == Ride.BIKE) Flavour.BIKE_BALANCED else Flavour.FOOT_SHORT)
                val seed = control.location()
                Nav.voice = store.speak
                closeJourney(); closePlan(); control.mark(target.at); tab = Tab.MAP
                Nav.start(getApplication(), route, target, router, seed = seed)
            } catch (e: IOException) { say(e.message ?: "Geen route gevonden.") }
        }
    }
    suspend fun departures(p: Place, ride: Ride?, count: Int): List<Departure> {
        val stop = p.name.takeIf { !p.detail.startsWith("Station") }
        val water = if (ride == null || ride == Ride.FERRY) boats.departures(p.at, java.time.Instant.now(), count) else emptyList()
        // Aan een halte van een gewone bus hoort de autocar om de hoek niet thuis, aan een station wel.
        val coach = if ((ride == null || ride == Ride.COACH) && (coaches.stop(p) || p.detail.startsWith("Station"))) withContext(Dispatchers.Default) { coaches.departures(p.at, java.time.Instant.now(), count) } else emptyList()
        if (coaches.stop(p)) return coach
        // Aan een steiger van DeWaterbus of het veer toont het bord enkel de boten.
        if (p.detail.endsWith(Boats.BUS) || p.detail.endsWith(Boats.FERRY)) return water
        val list = try { transit.departures(p.at, stop, ride, count) } catch (e: RouteError) { if (ride == null) { if (water.isEmpty()) throw e else emptyList() } else transit.departures(p.at, stop, null, count * 3).filter { it.ride == ride } }
        return (direct.fill(list) + water + coach).sortedBy { it.halt.time }
    }

    /** De hele rit achter een rij op het vertrekbord, met sporen en vertraging. */
    suspend fun trip(d: Departure): Train = if (boats.owns(d.trip)) boats.trip(d.trip!!) ?: throw RouteError("Van deze afvaart kennen we de haltes niet.") else if (coaches.owns(d.trip)) coaches.trip(d.trip!!) ?: throw RouteError("Van deze rit kennen we de haltes niet.") else tracker.full(d.trip ?: throw RouteError("Van deze rit kennen we de haltes niet."), d.ride == Ride.TRAIN)
    suspend fun tracks(t: Train): Train = tracker.tracks(t)
    /** Toont een trein met zijn volledige traject op de kaart. */
    fun showTrip(t: Train, density: Float) {
        tab = Tab.MAP; select(null); tracker.choose(t, false)
        val side = (48 * density).toInt()
        control.fit(Box(t.path.minOf { it.lat }, t.path.minOf { it.lon }, t.path.maxOf { it.lat }, t.path.maxOf { it.lon }), side, (130 * density).toInt(), side, (310 * density).toInt())
    }

    private fun drawPlan() { plan?.let { p -> if (p.travel == Travel.TRANSIT) control.showJourney(p.journeys.getOrNull(p.journey)) else control.showRoutes(p.routes[p.chosen], p.routes.filterKeys { it != p.chosen }.values.toList(), roads = p.roads[p.chosen]) } }

    fun startNavigation() {
        val p = plan ?: return
        val route = p.routes[p.chosen] ?: return
        val to = p.to ?: route.nodes.lastOrNull()?.let { Place("Knooppunt ${it.number}", "", it.place) } ?: return
        Nav.voice = store.speak
        quiet = route.flavour.travel == Travel.CAR
        val seed = control.location()
        closePlan()
        control.mark(to.at)
        // Meteen vertrekken. Straatnamen en een nauwkeurigere positie komen er onderweg bij.
        Nav.start(getApplication(), route, to, router, if (route.flavour.travel == Travel.CAR) roads else null, p.roads[p.chosen], p.from == null, seed)
    }

    /** De gekozen reis, met de verse tijden als je de details al opende. */
    fun journeyOrNull(): Journey? = plan?.let { p -> p.journeys.getOrNull(p.journey) }
    /** Begeleidt een hele reis met het openbaar vervoer, stap voor stap. */
    fun startJourney(j: Journey) {
        val to = plan?.to ?: return
        Nav.voice = store.speak
        val seed = control.location(); val choice = choice; val own = plan?.from == null
        closeJourney(); closePlan(); tab = Tab.MAP
        control.mark(to.at)
        Nav.start(getApplication(), j, to, router, object : TripHelp {
            override suspend fun renew(j: Journey): Journey? = if (boats.owns(j.id) || j.id.isEmpty()) null else if (Coaches.own(j.id)) direct.fill(j) else try { j.fresh(direct.fill(transit.refresh(j))) } catch (_: org.json.JSONException) { null }
            override suspend fun again(from: Point, time: java.time.Instant, to: Point): Journey? = transit.plan(from, to, time, false, choice).list.firstOrNull { !it.cancelled }?.let { direct.fill(it) }
            override fun side(l: Leg): ExitSide? = exits.side(l.path, l.to.at, l.to.track)
        }, own, seed)
    }
    /** Na "Nieuwe reis" begint de reis met de rit waar je al in zit; die kent de reisplanner onder dat nummer niet. Dan verversen we enkel de rest. */
    private fun Journey.fresh(new: Journey): Journey = if (new.legs.size == legs.size - 1) Journey(id, start, new.end, transfers, legs.take(1) + new.legs) else new

    fun stopNavigation() { Nav.stop(getApplication()); control.showRoutes(null); control.mark(null); control.stopGuiding() }
    fun speak(on: Boolean) { Nav.voice = on; store.speak = on }
    var voice by mutableStateOf(store.voice); private set
    fun chooseVoice(name: String) { voice = name; store.voice = name }

    fun fetch(region: Region) {
        if (fetchJob?.isActive == true) return
        fetchJob = viewModelScope.launch {
            try {
                fetching = region to 0f
                router.download(region).collect { fetching = region to it }
                say("${region.label}: routes werken nu ook offline.")
            } catch (e: IOException) { say(if (e is RouteError) e.message!! else "Downloaden onderbroken. Tik opnieuw om verder te gaan waar het gebleven was.") }
            finally { fetching = null; regions = router.installed(); plan?.let { p -> p.start?.let { a -> p.to?.let { b -> plan = p.copy(offline = router.offline(a, b.at)) } } } }
            // Wie downloadde omdat de server niet meewerkte, wil nu gewoon zijn route.
            plan?.takeIf { it.error != null && it.offline }?.let(::change)
        }
    }
    fun stopFetch() { fetchJob?.cancel() }
    fun drop(region: Region) { router.remove(region); regions = router.installed() }

    private var searching: Job? = null
    private var downloading: Job? = null

    init {
        // Android kent de regels sinds versie 10; op oudere toestellen blijft enkel Thais omgezet.
        if (android.os.Build.VERSION.SDK_INT >= 29) Latin.engine = Script::latin
        control.onTap = { select(it) }
        control.onTrain = { id -> if (plan == null && Nav.state == null) { select(null); tracker.tap(id) } }
        viewModelScope.launch(Dispatchers.IO) { tileStore.trim(Tiles.CACHE_BYTES) }
        // Tot versie 1.0 toonde een venster de pagina van Google. De cookies die dat achterliet, ruimen we op.
        viewModelScope.launch(Dispatchers.IO) { store.forgetGoogle(); listOf("app_webview", "cache/WebView").forEach { java.io.File(app.dataDir, it).deleteRecursively() } }
        viewModelScope.launch(Dispatchers.Default) { Rails.load(app) }
        viewModelScope.launch { exits = withContext(Dispatchers.IO) { Exits.load(app) } }
        viewModelScope.launch { control.piers = withContext(Dispatchers.IO) { boats.piers }; control.coaches = withContext(Dispatchers.IO) { coaches.stops } }
        measure()
    }

    fun choose(t: ThemeChoice) { theme = t; store.theme = t }
    fun choose(b: BaseMap) { base = b; store.base = b }

    fun select(p: Place?) {
        // Een plek die al bewaard is, tonen we als bewaard.
        selected = p?.let { new -> places.firstOrNull { it.id == new.id && new.id != 0L || Geo.metres(it.at, new.at) < 5 && it.name == new.name } ?: new }
        control.mark(p?.at)
        if (p != null) tracker.choose(null, false)
    }
    fun open(p: Place) { tab = Tab.MAP; select(p); control.go(p.at) }
    fun toggleSaved(p: Place) {
        val known = places.any { it.id == p.id && p.id != 0L }
        val next = if (known) p.copy(id = 0) else p.copy(id = System.currentTimeMillis())
        places = if (known) places.filter { it.id != p.id } else places + next
        store.places = places
        if (selected != null) selected = next
    }

    /** Gaat omhoog telkens er iets ingesproken is: dan hoort het zoekveld open te staan. */
    var heard by mutableStateOf(0); private set
    fun hear(text: String) { tab = Tab.MAP; heard++; type(text) }

    fun type(text: String) {
        query = text
        searching?.cancel()
        searchError = null
        if (text.trim().length < 2) { results = null; return }
        searching = viewModelScope.launch {
            delay(350)
            val own = boats.find(text.trim()) + coaches.find(text.trim())
            try { results = own + search.find(text.trim(), control.position() ?: control.centre()) }
            catch (e: IOException) { results = own.ifEmpty { null }; searchError = if (Net.offline(e)) "Zoeken lukt niet zonder internet. Je bewaarde plekken vind je hier wel." else "De zoekserver antwoordt niet. Probeer het zo dadelijk opnieuw." }
        }
    }

    fun startDownload(box: Box) {
        if (downloading?.isActive == true) return
        downloading = viewModelScope.launch {
            var last: Tiles.Progress? = null
            try {
                tiles.download(box).collect { last = it; download = it }
                say(if ((last?.failed ?: 0) == 0) "Gebied bewaard voor offline gebruik." else "${last?.failed} stukken ontbreken nog. Download opnieuw om ze aan te vullen.")
            } catch (_: IOException) { say("Downloaden lukt niet. Is er internet?") }
            finally { download = null; measure() }
        }
    }
    fun stopDownload() { downloading?.cancel() }
    fun clearOffline() { viewModelScope.launch { withContext(Dispatchers.IO) { tileStore.clear(true) }; measure() } }
    fun measure() { viewModelScope.launch { used = withContext(Dispatchers.IO) { tileStore.bytes(true) to tileStore.bytes(false) } } }

    fun rememberView() { control.camera()?.let { c -> c.target?.let { store.view = Triple(it.latitude, it.longitude, c.zoom) } } }
    fun say(text: String) { viewModelScope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(text) } }
}
