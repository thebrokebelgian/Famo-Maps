package be.thebrokebelgian.famomaps

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.text.SpannableString
import android.text.Spanned
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.media.CarAudioRecord
import androidx.car.app.model.*
import androidx.car.app.model.Distance
import androidx.car.app.model.Row
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.*
import androidx.car.app.navigation.model.Lane as CarLane
import androidx.car.app.navigation.model.Trip as CarTrip
import androidx.car.app.validation.HostValidator
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import java.io.IOException
import java.time.ZonedDateTime
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Famo Maps op het scherm van de auto, via Android Auto. Hier bestaat enkel navigatie met de auto; fietsen, wandelen en openbaar vervoer blijven op de telefoon. */
class CarService : CarAppService() {
    // Enkel de schermen van Google zelf mogen verbinden. Een testbuild laat ook de testtoestellen toe.
    override fun createHostValidator(): HostValidator = if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        else HostValidator.Builder(applicationContext).addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample).build()
    override fun onCreateSession(): Session = CarSession()
}

class CarSession : Session(), DefaultLifecycleObserver {
    private lateinit var tools: Tools
    private lateinit var map: CarMap
    init { lifecycle.addObserver(this) }

    override fun onCreateScreen(intent: Intent): Screen {
        tools = Tools.of(carContext)
        map = CarMap(carContext, tools)
        val manager = carContext.getCarService(NavigationManager::class.java)
        manager.setNavigationManagerCallback(object : NavigationManagerCallback {
            override fun onStopNavigation() { if (Nav.state?.car == true) Nav.stop(carContext) }
        })
        val home = HomeScreen(carContext, tools, map)
        val screens = carContext.getCarService(ScreenManager::class.java)
        // Start of stopt de navigatie op de telefoon, dan volgt de auto.
        lifecycleScope.launch {
            Nav.flow.collect { s ->
                val driving = s?.car == true
                map.show(s)
                if (driving && screens.stackSize > 0 && screens.top !is NavScreen) { screens.popToRoot(); screens.push(NavScreen(carContext, map)) }
                if (!driving) { manager.navigationEnded(); if (screens.stackSize > 0 && screens.top is NavScreen) screens.popToRoot() }
            }
        }
        if (intent.action == CarContext.ACTION_NAVIGATE) lifecycleScope.launch { asked(intent) }
        return if (Nav.state?.car == true) { screens.push(home); NavScreen(carContext, map) } else home
    }
    override fun onNewIntent(intent: Intent) { if (intent.action == CarContext.ACTION_NAVIGATE) asked(intent) }
    private fun asked(intent: Intent) {
        val screens = carContext.getCarService(ScreenManager::class.java)
        when (val what = Hearing.asked(intent.data)) {
            is Point -> screens.push(RouteScreen(carContext, tools, map, Place("Gekozen plek", "", what)))
            is String -> screens.push(FindScreen(carContext, tools, map, what))
        }
    }
    override fun onCarConfigurationChanged(new: Configuration) = map.dress()
    override fun onDestroy(owner: LifecycleOwner) { if (::map.isInitialized) map.close() }
}

/** Tekening uit de app als pictogram voor de auto. */
private fun CarContext.icon(g: Glyph, tint: Boolean = true): CarIcon {
    val size = 96
    val b = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
    val path = androidx.core.graphics.PathParser.createPathFromPathData(g.path)
    path.transform(android.graphics.Matrix().apply { setScale(size / 24f, size / 24f) })
    android.graphics.Canvas(b).drawPath(path, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE; style = android.graphics.Paint.Style.STROKE; strokeWidth = size / 11f; strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND
    })
    return CarIcon.Builder(IconCompat.createWithBitmap(b)).apply { if (tint) setTint(CarColor.DEFAULT) }.build()
}
private fun CarContext.action(g: Glyph, run: () -> Unit) = Action.Builder().setIcon(icon(g)).setOnClickListener(run).build()
private fun action(text: String, run: () -> Unit) = Action.Builder().setTitle(text).setOnClickListener(run).build()
/** Hoeveel rijen deze auto toelaat; zonder antwoord het kleinste aantal dat altijd mag. */
private fun CarContext.room(kind: Int): Int = if (carAppApiLevel >= 2) try { getCarService(ConstraintManager::class.java).getContentLimit(kind) } catch (_: RuntimeException) { 6 } else 6
private fun span(text: String, s: CarSpan) = SpannableString(text).apply { setSpan(s, 0, 1, Spanned.SPAN_INCLUSIVE_INCLUSIVE) }
private fun metres(m: Double): Distance = if (m < 975) Distance.create(if (m < 100) Math.round(m / 10) * 10.0 else Math.round(m / 50) * 50.0, Distance.UNIT_METERS)
    else if (m < 10_000) Distance.create(Math.round(m / 100) / 10.0, Distance.UNIT_KILOMETERS_P1) else Distance.create(Math.round(m / 1000).toDouble(), Distance.UNIT_KILOMETERS)

/** Begin: je bewaarde plekken, zoeken en inspreken, met de kaart ernaast. */
class HomeScreen(car: CarContext, private val tools: Tools, private val map: CarMap) : Screen(car) {
    init { lifecycle.addObserver(object : DefaultLifecycleObserver { override fun onStart(owner: LifecycleOwner) { map.offer(emptyList(), 0); invalidate() } }) }

    override fun onGetTemplate(): Template {
        if (!Locator.allowed(carContext)) return MessageTemplate.Builder("Famo Maps heeft je exacte locatie nodig om te navigeren. Sta dat toe op je telefoon.").setHeaderAction(Action.APP_ICON)
            .addAction(action("Toestaan") { carContext.requestPermissions(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) { _, _ -> map.dress(); invalidate() } }).build()
        val here = Locator.last(carContext, 1_800_000)?.let { Point(it.latitude, it.longitude) }
        val list = ItemList.Builder().setNoItemsMessage("Plekken die je op je telefoon bewaart, verschijnen hier.")
        Store(carContext).places.sortedBy { p -> here?.let { Geo.metres(it, p.at) } ?: 0.0 }.take(carContext.room(ConstraintManager.CONTENT_LIMIT_TYPE_PLACE_LIST)).forEach { p -> list.addItem(row(p, here) { screenManager.push(RouteScreen(carContext, tools, map, p)) }) }
        return PlaceListNavigationTemplate.Builder().setTitle("Famo Maps").setHeaderAction(Action.APP_ICON).setItemList(list.build())
            .setActionStrip(ActionStrip.Builder().addAction(Action.Builder().setIcon(carContext.icon(Glyph.SEARCH)).setTitle("Zoeken").setOnClickListener { screenManager.push(FindScreen(carContext, tools, map, null)) }.build())
                .addAction(carContext.action(Glyph.MIC) { screenManager.push(ListenScreen(carContext, tools, map)) }).build()).build()
    }
}
private fun row(p: Place, here: Point?, run: () -> Unit): Row = Row.Builder().setTitle(p.name).apply {
    val where = p.detail
    if (here != null) addText(SpannableString(if (where.isEmpty()) " " else "  · $where").apply { setSpan(DistanceSpan.create(metres(Geo.metres(here, p.at))), 0, 1, Spanned.SPAN_INCLUSIVE_INCLUSIVE) }) else if (where.isNotEmpty()) addText(where)
}.setBrowsable(true).setOnClickListener(run).build()

/** Zoeken met het toetsenbord van de auto. [said] is wat je al insprak. */
class FindScreen(car: CarContext, private val tools: Tools, private val map: CarMap, private val said: String?) : Screen(car) {
    private val search = Search()
    private val here = Locator.last(car, 1_800_000)?.let { Point(it.latitude, it.longitude) }
    private var found: List<Place>? = null
    private var problem: String? = null
    private var job: Job? = null
    private var asked = ""
    init { if (said != null) look(said, false) }

    private fun look(text: String, wait: Boolean) {
        if (text.trim() == asked) return
        asked = text.trim(); job?.cancel(); problem = null
        if (asked.length < 2) { found = null; invalidate(); return }
        job = lifecycleScope.launch {
            if (wait) delay(400)
            found = null; invalidate()
            try { found = search.find(asked, here) } catch (e: IOException) { found = emptyList(); problem = if (Net.offline(e)) "Zoeken lukt niet zonder internet." else "De zoekserver antwoordt niet. Probeer het zo dadelijk opnieuw." }
            invalidate()
        }
    }
    override fun onGetTemplate(): Template {
        val b = SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(text: String) = look(text, true)
            override fun onSearchSubmitted(text: String) = look(text, false)
        }).setHeaderAction(Action.BACK).setSearchHint("Waar naartoe?").setShowKeyboardByDefault(said == null)
            .setActionStrip(ActionStrip.Builder().addAction(carContext.action(Glyph.MIC) { screenManager.pop(); screenManager.push(ListenScreen(carContext, tools, map)) }).build())
        if (said != null) b.setInitialSearchText(said)
        val all = found
        if (asked.length >= 2 && all == null) return b.setLoading(true).build()
        val list = ItemList.Builder().setNoItemsMessage(problem ?: if (asked.length < 2) "Typ een plaats, adres of zaak." else "Niets gevonden.")
        all.orEmpty().take(carContext.room(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)).forEach { p -> list.addItem(row(p, here) { screenManager.push(RouteScreen(carContext, tools, map, p)) }) }
        return b.setItemList(list.build()).build()
    }
}

/** Luistert naar je bestemming, met de microfoon van de auto als dat kan. */
class ListenScreen(car: CarContext, private val tools: Tools, private val map: CarMap) : Screen(car) {
    private var text = "Zeg waar je naartoe wil"
    private var failed = false
    private var ear: Ear? = null
    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { if (ear == null && !failed) ask() }
            override fun onStop(owner: LifecycleOwner) { ear?.close(); ear = null }
        })
    }
    private fun ask() {
        if (carContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { listen(); return }
        text = "Sta op je telefoon toe dat Famo Maps de microfoon gebruikt."
        carContext.requestPermissions(listOf(Manifest.permission.RECORD_AUDIO)) { ok, _ -> if (ok.isNotEmpty()) { text = "Zeg waar je naartoe wil"; listen() } else fail("De app mag de microfoon niet gebruiken.") }
    }
    private fun fail(why: String) { failed = true; text = why; invalidate() }
    private fun listen() {
        failed = false
        ear?.close()
        ear = Ear(carContext, if (carContext.carAppApiLevel >= 5) try { CarMic(carContext) } catch (_: RuntimeException) { null } else null, { text = "\"$it\""; invalidate() }) { heard, problem ->
            ear = null
            if (heard == null) fail(problem ?: "Ik heb je niet verstaan.") else { screenManager.pop(); screenManager.push(FindScreen(carContext, tools, map, heard)) }
        }.also { it.start() }
        invalidate()
    }
    override fun onGetTemplate(): Template = MessageTemplate.Builder(text).setTitle("Inspreken").setHeaderAction(Action.BACK).apply {
        if (failed) addAction(action("Opnieuw") { text = "Zeg waar je naartoe wil"; ask(); invalidate() }) else setIcon(carContext.icon(Glyph.MIC))
    }.build()
}
/** De microfoon van de auto. */
@android.annotation.SuppressLint("MissingPermission")
private class CarMic(car: CarContext) : Ear.Mic {
    private val record = CarAudioRecord.create(car)
    override fun start() = record.startRecording()
    override fun read(buffer: ByteArray) = record.read(buffer, 0, buffer.size)
    override fun stop() = record.stopRecording()
}

/** Routes naar een plek, met het live verkeer erbij. */
class RouteScreen(car: CarContext, private val tools: Tools, private val map: CarMap, private val to: Place) : Screen(car) {
    private var routes: List<Route> = emptyList()
    private var live: List<RoadState?> = emptyList()
    private var chosen = 0
    private var problem: String? = null
    init {
        plan()
        lifecycle.addObserver(object : DefaultLifecycleObserver { override fun onStart(owner: LifecycleOwner) { map.offer(routes, chosen, live) } })
    }
    private fun plan() {
        problem = null; routes = emptyList()
        lifecycleScope.launch {
            try {
                val from = Locator.now(carContext, null) ?: throw RouteError("Je positie is nog niet gekend. Probeer het zo dadelijk opnieuw.")
                var all = tools.router.drive(from, to.at)
                var roads = tools.roads.on(all)
                val shut = all.zip(roads).flatMap { (r, s) -> s?.spots.orEmpty().filter { it.kind == Hazard.CLOSED }.map { r.pointAt((it.from + it.to) / 2) } }
                if (shut.isNotEmpty()) try { all = tools.router.drive(from, to.at, null, shut); roads = tools.roads.on(all) } catch (_: IOException) { }
                val ranked = all.zip(roads).sortedBy { (r, s) -> r.seconds + (s?.delay() ?: 0) }.take(3)
                routes = ranked.map { it.first }; live = ranked.map { it.second }; chosen = 0
                map.offer(routes, 0, live)
            } catch (e: IOException) { problem = e.message ?: "Geen route gevonden." }
            invalidate()
        }
    }
    override fun onGetTemplate(): Template {
        problem?.let { return MessageTemplate.Builder(it).setTitle(to.name).setHeaderAction(Action.BACK).addAction(action("Opnieuw") { plan(); invalidate() }).build() }
        val b = RoutePreviewNavigationTemplate.Builder().setTitle(to.name).setHeaderAction(Action.BACK)
        if (routes.isEmpty()) return b.setLoading(true).build()
        val list = ItemList.Builder().setSelectedIndex(chosen).setOnSelectedListener { chosen = it; map.offer(routes, it, live) }
        routes.forEachIndexed { i, r ->
            val late = live[i]?.delay() ?: 0
            list.addItem(Row.Builder().setTitle(span("  ", DurationSpan.create((r.seconds + late).toLong())))
                .addText(listOfNotNull(r.via?.let { "Via $it" }, distance(r.length), if (late >= 60) "${minutes(late)} file" else null).joinToString(", "))
                .apply { r.uses.filter { it != Avoid.HIGHWAYS }.takeIf { it.isNotEmpty() }?.let { all -> addText("Met " + all.joinToString(" en ") { it.one }) } }.build())
        }
        return b.setItemList(list.build()).setNavigateAction(action("Start") { go() }).build()
    }
    private fun go() {
        val r = routes.getOrNull(chosen) ?: return
        Nav.voice = Store(carContext).speak
        // Het starten zelf opent het navigatiescherm, zie CarSession.
        try { map.offer(emptyList(), 0); Nav.start(carContext, r, to, tools.router, tools.roads, live.getOrNull(chosen), true, Locator.last(carContext, 120_000)) }
        catch (_: IllegalStateException) { CarToast.makeText(carContext, "Open Famo Maps één keer op je telefoon en probeer opnieuw.", CarToast.LENGTH_LONG).show() }
    }
}

/** Navigeren: de volgende afslag, de rijstroken en de aankomst. */
class NavScreen(car: CarContext, private val map: CarMap) : Screen(car) {
    private val manager = car.getCarService(NavigationManager::class.java)
    private var shown: Any? = null
    private var offered: Offer? = null
    private val icons = HashMap<Glyph, CarIcon>()

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                lifecycleScope.launch {
                    Nav.flow.collect { s ->
                        if (s?.car != true) return@collect
                        manager.navigationStarted()
                        // Het scherm enkel verversen als er iets te zien verandert, niet bij elke meting.
                        val p = s.progress
                        val key = listOf(s.route, p?.next?.index, p?.let { metres(it.toNext).toString() }, p?.left?.div(100)?.toInt(), p?.seconds?.div(30), p?.onRoute, p?.arrived, s.rerouting, Nav.voice, s.roads)
                        if (key != shown) { shown = key; invalidate(); if (p != null && p.onRoute && !p.arrived && !s.rerouting) trip(s, p) }
                        if (s.offer !== offered) { offered = s.offer; s.offer?.let(::ask) }
                    }
                }
            }
        })
    }

    private fun icon(g: Glyph) = icons.getOrPut(g) { carContext.icon(g, false) }
    private fun left(s: NavState, p: Progress) = p.seconds + (s.roads?.delay(p.along) ?: 0)
    private fun estimate(metres: Double, seconds: Int) = TravelEstimate.Builder(metres(metres), DateTimeWithZone.create(ZonedDateTime.now().plusSeconds(seconds.toLong()))).setRemainingTimeSeconds(seconds.toLong().coerceAtLeast(0)).build()
    private fun step(t: Turn, full: Boolean): Step = Step.Builder(t.text()).apply {
        setManeuver(Maneuver.Builder(kind(t.side)).apply { if (t.side == Side.ROUNDABOUT) setRoundaboutExitNumber(t.exit.coerceAtLeast(1)) }.setIcon(icon(glyph(t.side))).build())
        t.street?.let(::setRoad)
        if (full && t.lanes.isNotEmpty()) { t.lanes.forEach { l -> addLane(CarLane.Builder().addDirection(LaneDirection.create(shape(l.side), l.good)).build()) }; setLanesImage(lanes(t.lanes)) }
    }.build()
    private fun trip(s: NavState, p: Progress) {
        val seconds = left(s, p)
        val share = if (p.left > 0) (p.toNext / p.left * seconds).toInt() else 0
        try { manager.updateTrip(CarTrip.Builder().addStep(step(p.next, false), estimate(p.toNext, share)).addDestination(Destination.Builder().setName(s.target.name.ifEmpty { "Bestemming" }).build(), estimate(p.left, seconds)).build()) } catch (_: IllegalStateException) { }
    }

    /** Een vlottere route: kort een vraag op het scherm. Oudere auto's kennen dat niet; daar kies je op de telefoon. */
    private fun ask(o: Offer) {
        if (carContext.carAppApiLevel < 5) return
        val title = (if (o.gain >= 60) "${minutes(o.gain)} vlugger" else "Andere route") + (o.route.via?.let { " via $it" } ?: "")
        carContext.getCarService(AppManager::class.java).showAlert(Alert.Builder(7, CarText.create(title), 20_000).setIcon(carContext.icon(Glyph.ROUTE)).addAction(action("Deze nemen") { Nav.take() }).addAction(action("Blijven") { Nav.decline() }).build())
    }

    override fun onGetTemplate(): Template {
        val s = Nav.state
        val strip = ActionStrip.Builder().addAction(action("Stoppen") { Nav.stop(carContext) })
            .addAction(carContext.action(if (Nav.voice) Glyph.SOUND else Glyph.MUTE) { Nav.voice = !Nav.voice; Store(carContext).speak = Nav.voice; invalidate() }).build()
        val b = NavigationTemplate.Builder().setActionStrip(strip)
        if (carContext.carAppApiLevel >= 2) b.setMapActionStrip(ActionStrip.Builder().addAction(Action.Builder(Action.PAN).setIcon(carContext.icon(Glyph.MAP)).build()).addAction(carContext.action(Glyph.LOCATE) { map.recentre() })
            .addAction(carContext.action(Glyph.PLUS) { map.zoom(2.0) }).addAction(carContext.action(Glyph.MINUS) { map.zoom(.5) }).build())
        val p = s?.progress
        when {
            s == null -> Unit
            p?.arrived == true -> b.setNavigationInfo(MessageInfo.Builder("Je bent er").setText(s.target.name).setImage(icon(Glyph.FLAG)).build())
            p == null || s.rerouting -> b.setNavigationInfo(RoutingInfo.Builder().setLoading(true).build())
            !p.onRoute -> b.setNavigationInfo(MessageInfo.Builder("Ga naar de route").setText("${distance(p.offset)} van je vandaan").build())
            else -> b.setNavigationInfo(RoutingInfo.Builder().setCurrentStep(step(p.next, p.toNext < 1200), metres(p.toNext)).apply { p.after?.takeIf { it.at - p.next.at < 400 }?.let { setNextStep(step(it, false)) } }.build())
        }
        if (s != null && p != null && !p.arrived) b.setDestinationTravelEstimate(estimate(p.left, left(s, p)))
        return b.build()
    }

    /** Alle stroken naast elkaar; waar je moet zijn in het wit, de rest gedempt. */
    private fun lanes(all: List<Lane>): CarIcon {
        val size = 88
        val b = android.graphics.Bitmap.createBitmap(size * all.size, size, android.graphics.Bitmap.Config.ARGB_8888); val c = android.graphics.Canvas(b)
        all.forEachIndexed { i, l ->
            val path = androidx.core.graphics.PathParser.createPathFromPathData(glyph(l.side).path)
            path.transform(android.graphics.Matrix().apply { setScale(size / 24f, size / 24f); postTranslate(size * i.toFloat(), 0f) })
            c.drawPath(path, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = if (l.good) 0xFFFFFFFF.toInt() else 0x66FFFFFF; style = android.graphics.Paint.Style.STROKE; strokeWidth = size / 10f; strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND })
        }
        return CarIcon.Builder(IconCompat.createWithBitmap(b)).build()
    }

    companion object {
        fun kind(s: Side): Int = when (s) {
            Side.LEFT -> Maneuver.TYPE_TURN_NORMAL_LEFT; Side.SLIGHT_LEFT -> Maneuver.TYPE_TURN_SLIGHT_LEFT; Side.SHARP_LEFT -> Maneuver.TYPE_TURN_SHARP_LEFT; Side.KEEP_LEFT -> Maneuver.TYPE_KEEP_LEFT
            Side.RIGHT -> Maneuver.TYPE_TURN_NORMAL_RIGHT; Side.SLIGHT_RIGHT -> Maneuver.TYPE_TURN_SLIGHT_RIGHT; Side.SHARP_RIGHT -> Maneuver.TYPE_TURN_SHARP_RIGHT; Side.KEEP_RIGHT -> Maneuver.TYPE_KEEP_RIGHT
            Side.AROUND -> Maneuver.TYPE_U_TURN_LEFT; Side.ROUNDABOUT -> Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW; Side.ARRIVE -> Maneuver.TYPE_DESTINATION
            Side.EXIT -> Maneuver.TYPE_OFF_RAMP_SLIGHT_RIGHT; Side.EXIT_LEFT -> Maneuver.TYPE_OFF_RAMP_SLIGHT_LEFT; Side.RAMP_RIGHT -> Maneuver.TYPE_ON_RAMP_SLIGHT_RIGHT; Side.RAMP_LEFT -> Maneuver.TYPE_ON_RAMP_SLIGHT_LEFT
            Side.STRAIGHT -> Maneuver.TYPE_STRAIGHT; Side.FERRY -> Maneuver.TYPE_FERRY_BOAT
        }
        fun shape(s: Side): Int = when (s) {
            Side.LEFT -> LaneDirection.SHAPE_NORMAL_LEFT; Side.RIGHT -> LaneDirection.SHAPE_NORMAL_RIGHT; Side.SLIGHT_LEFT, Side.KEEP_LEFT, Side.EXIT_LEFT, Side.RAMP_LEFT -> LaneDirection.SHAPE_SLIGHT_LEFT
            Side.SLIGHT_RIGHT, Side.KEEP_RIGHT, Side.EXIT, Side.RAMP_RIGHT -> LaneDirection.SHAPE_SLIGHT_RIGHT; Side.SHARP_LEFT -> LaneDirection.SHAPE_SHARP_LEFT; Side.SHARP_RIGHT -> LaneDirection.SHAPE_SHARP_RIGHT
            Side.AROUND -> LaneDirection.SHAPE_U_TURN_LEFT; else -> LaneDirection.SHAPE_STRAIGHT
        }
    }
}
