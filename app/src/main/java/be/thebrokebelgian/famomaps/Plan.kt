package be.thebrokebelgian.famomaps

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

const val HERE = "Mijn locatie"
enum class PlanField { FROM, TO }

/** Een reis die je aan het plannen bent. [from] null betekent: vanaf je huidige positie. */
data class Plan(val from: Place?, val to: Place?, val travel: Travel, val routes: Map<Flavour, Route> = emptyMap(), /** Het verkeer per route, enkel met de auto. */ val roads: Map<Flavour, RoadState> = emptyMap(), val chosen: Flavour = Flavour.of(travel).firstOrNull() ?: Flavour.BIKE_BALANCED,
                val journeys: List<Journey> = emptyList(), val journey: Int = 0, val earlier: String? = null, val later: String? = null,
                /** Gekozen vertrek- of aankomsttijd; null is nu. */ val time: Instant? = null, val arrive: Boolean = false,
                /** Zelf aangetikte knooppunten; null laat de app kiezen. */ val picked: List<Int>? = null,
                val busy: Boolean = false, val error: String? = null, val start: Point? = null, val offline: Boolean = true)

object Locator {
    fun allowed(c: Context) = c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** De positie die we al kennen, of anders een verse meting. */
    @SuppressLint("MissingPermission")
    suspend fun now(c: Context, known: Point?): Point? {
        if (known != null) return known
        if (!allowed(c)) return null
        val m = c.getSystemService(LocationManager::class.java)
        last(c, 120_000)?.let { return Point(it.latitude, it.longitude) }
        // Alle bronnen tegelijk: wifi en zendmasten antwoorden meestal binnen een seconde, gps heeft binnenshuis soms minuten nodig.
        val first = withTimeoutOrNull(15_000) {
            channelFlow { sources(m).forEach { s -> launch { ask(c, m, s)?.let { send(it) } } } }.firstOrNull()
        }
        // Liever vertrekken van waar je daarnet was dan helemaal niet.
        return first ?: last(c, 1_800_000)?.let { Point(it.latitude, it.longitude) }
    }

    /** Alles wat een positie kan geven, het nauwkeurigste eerst. */
    fun sources(m: LocationManager): List<String> = (listOf(LocationManager.GPS_PROVIDER) + (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) listOf(LocationManager.FUSED_PROVIDER) else emptyList()) + LocationManager.NETWORK_PROVIDER)
        .filter { it in m.allProviders && m.isProviderEnabled(it) }

    /** De laatst gekende positie van om het even welke bron, hoogstens [age] milliseconden oud. */
    @SuppressLint("MissingPermission")
    fun last(c: Context, age: Long): android.location.Location? {
        if (!allowed(c)) return null
        val m = c.getSystemService(LocationManager::class.java)
        return sources(m).mapNotNull { m.getLastKnownLocation(it) }.filter { System.currentTimeMillis() - it.time < age }.maxByOrNull { it.time }
    }

    @SuppressLint("MissingPermission")
    private suspend fun ask(c: Context, m: LocationManager, provider: String): Point? =
            suspendCancellableCoroutine { go ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val cancel = CancellationSignal()
                    go.invokeOnCancellation { cancel.cancel() }
                    m.getCurrentLocation(provider, cancel, c.mainExecutor) { l -> if (go.isActive) go.resume(l?.let { Point(it.latitude, it.longitude) }) }
                } else {
                    val listener = object : android.location.LocationListener {
                        override fun onLocationChanged(l: android.location.Location) { if (go.isActive) go.resume(Point(l.latitude, l.longitude)) }
                        override fun onProviderDisabled(provider: String) = Unit
                        override fun onProviderEnabled(provider: String) = Unit
                        @Deprecated("Nodig voor Android 9 en ouder") override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit
                    }
                    go.invokeOnCancellation { m.removeUpdates(listener) }
                    @Suppress("DEPRECATION") m.requestSingleUpdate(provider, listener, android.os.Looper.getMainLooper())
                }
            }
}

private val clock = DateTimeFormatter.ofPattern("HH:mm")

@Composable
fun BoxScope.PlanChrome(ui: Ui, plan: Plan, onSearch: () -> Unit) {
    val context = LocalContext.current
    val density = LocalDensity.current
    var top by remember { mutableIntStateOf(0) }
    var bottom by remember { mutableIntStateOf(0) }
    val route = plan.routes[plan.chosen]
    // Zonder toestemming kunnen we niet vanaf hier vertrekken; vragen zodra dat nodig is.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { if (it.values.any { ok -> ok }) ui.retryPlan() }
    LaunchedEffect(plan.from, plan.to) {
        if (plan.from == null && plan.to != null && !Locator.allowed(context)) permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }
    val go = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { if (Locator.allowed(context)) ui.startNavigation() else ui.say("Navigeren kan enkel met je exacte locatie.") }
    val ride = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { if (Locator.allowed(context)) ui.journeyOrNull()?.let(ui::startJourney) else ui.say("Begeleiden kan enkel met je exacte locatie.") }
    val side = with(density) { 44.dp.roundToPx() }
    val trip = plan.journeys.getOrNull(plan.journey)
    LaunchedEffect(trip, top, bottom) {
        if (trip != null && top > 0 && bottom > 0) trip.points.takeIf { it.isNotEmpty() }?.let { p ->
            ui.control.fit(Box(p.minOf { it.lat }, p.minOf { it.lon }, p.maxOf { it.lat }, p.maxOf { it.lon }), side, top + side, side, bottom + side)
        }
    }
    LaunchedEffect(plan.routes.size, plan.chosen, top, bottom) {
        if (plan.routes.isNotEmpty() && top > 0 && bottom > 0) {
            val boxes = plan.routes.values.map { it.box }
            ui.control.fit(Box(boxes.minOf { it.south }, boxes.minOf { it.west }, boxes.maxOf { it.north }, boxes.maxOf { it.east }), side, top + side, side, bottom + side)
        }
    }

    val shape = RoundedCornerShape(32.dp)
    Row(Modifier.align(Alignment.TopCenter).onSizeChanged { top = it.height }.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp).clip(shape).glass(32.dp).edge(shape).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            EndField(Glyph.LOCATE, "Van", plan.from?.name ?: HERE) { ui.field = PlanField.FROM; onSearch() }
            EndField(Glyph.PIN, "Naar", plan.to?.name) { ui.field = PlanField.TO; onSearch() }
        }
        Tap(Glyph.SWAP, "Van en naar omwisselen", ui::swap)
    }

    Column(Modifier.align(Alignment.BottomCenter).onSizeChanged { bottom = it.height }.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)
        .clip(RoundedCornerShape(34.dp)).glass(34.dp, Material.MODAL).edge(RoundedCornerShape(34.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Travel.entries.forEach { t ->
                val on = plan.travel == t
                Column(Modifier.weight(1f).field().then(if (on) Modifier.background(accent) else Modifier).selectable(on, role = Role.RadioButton) { ui.travel(t) }.heightIn(min = 54.dp).padding(vertical = 6.dp),
                    Arrangement.Center, Alignment.CenterHorizontally) {
                    val ink = if (on) onAccent else MaterialTheme.colorScheme.onSurface
                    Icon(t.glyph, 22.dp, ink); Text(t.label, style = MaterialTheme.typography.labelMedium, color = ink, maxLines = 1)
                }
            }
        }
        if (plan.travel == Travel.TRANSIT) TransitBar(ui, plan)
        if (plan.travel == Travel.CAR) AvoidBar(ui)
        when {
            plan.to == null && plan.picked == null -> Text(if (plan.travel == Travel.BIKE) "Kies waar je naartoe wil, hou je vinger op de kaart, of tik op knooppunten." else "Kies waar je naartoe wil, of hou je vinger op de kaart.", Modifier.padding(horizontal = 6.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            plan.error != null -> Text(plan.error, Modifier.padding(horizontal = 6.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error)
            plan.travel == Travel.TRANSIT && plan.journeys.isNotEmpty() -> JourneyList(ui, plan)
            plan.routes.isEmpty() -> Row(Modifier.padding(horizontal = 6.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp); Text(if (plan.travel == Travel.TRANSIT) "Reis zoeken" else "Route berekenen")
            }
            else -> plan.routes.forEach { (f, r) -> RouteRow(f, r, plan.roads[f], plan.chosen == f) { ui.flavour(f) } }
        }
        if (plan.travel == Travel.CAR && route != null) RoadNotes(route, ui.avoid)
        if (plan.travel == Travel.CAR && route != null) TrafficNotes(route, plan.roads[plan.chosen], plan.busy)
        if (plan.chosen == Flavour.BIKE_NODES && route != null) NodeStrip(ui, plan, route)
        if (route != null) {
            if (route.climbs) Profile(route, Modifier.fillMaxWidth().height(56.dp))
            Ways(route)
        }
        if (plan.travel != Travel.TRANSIT && (route != null || plan.error != null)) {
            val here = plan.start
            if (!plan.offline && here != null) Region.of(here)?.takeIf { it !in ui.regions }?.let { region ->
                val busy = ui.fetching
                Row(Modifier.fillMaxWidth().field().clickable(enabled = busy == null) { ui.fetch(region) }.padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Glyph.DOWN, 20.dp)
                    Detail(if (busy != null) "Offline routes downloaden: ${(busy.second * 100).toInt()} %" else if (route == null) "Tik om de offline routes voor deze streek te bewaren (${region.mb} MB). Dan werkt plannen altijd." else "Online berekend. Tik om routes voor deze streek offline te bewaren (${region.mb} MB).")
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FormButton("Sluiten", Modifier.weight(1f)) { ui.closePlan() }
            val needed = listOfNotNull(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.POST_NOTIFICATIONS.takeIf { Build.VERSION.SDK_INT >= 33 })
            if (plan.travel == Travel.TRANSIT) {
                val overlay = LocalOverlay.current
                fun start() { if (needed.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) ui.journeyOrNull()?.let(ui::startJourney) else ride.launch((needed + Manifest.permission.ACCESS_COARSE_LOCATION).toTypedArray()) }
                FormButton("Bekijk", Modifier.weight(1f), enabled = trip != null) { trip?.let { ui.openJourney(it); overlay.show { JourneyModal(ui, overlay::close) { start() } } } }
                FormButton("Start", Modifier.weight(1f), primary = true, enabled = trip != null && !trip.cancelled) { start() }
            } else if (plan.error != null) FormButton("Opnieuw", Modifier.weight(1f), primary = true) { ui.retryPlan() }
            else FormButton("Start", Modifier.weight(1f), primary = true, enabled = route != null) {
                if (needed.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) ui.startNavigation() else go.launch((needed + Manifest.permission.ACCESS_COARSE_LOCATION).toTypedArray())
            }
        }
    }
}

@Composable
fun Modifier.edge(shape: RoundedCornerShape) = border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .10f), shape)

@Composable
private fun EndField(glyph: Glyph, label: String, value: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().field().clickable(role = Role.Button, onClickLabel = "$label kiezen", onClick = onClick).heightIn(min = 46.dp).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(glyph, 18.dp)
        Text(value ?: label, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (value != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun Tap(glyph: Glyph, label: String, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) { Icon(glyph) }
}

/** De nummers die je volgt, en de knoppen om zelf een route samen te stellen. */
@Composable
private fun NodeStrip(ui: Ui, plan: Plan, route: Route) {
    val color = if (isDark) Color(0xFF4FC3C7) else Color(0xFF00787E)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        route.nodes.forEach { NodeBadge(it.number, color) }
    }
    if (plan.picked == null) Detail("Tik op knooppunten op de kaart om zelf een route samen te stellen.")
    else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FormButton("Stap terug", Modifier.weight(1f)) { ui.unpick() }
        FormButton(if (plan.to == null) "Wissen" else "Automatisch", Modifier.weight(1f)) { ui.automatic() }
    }
}

@Composable
fun NodeBadge(number: String, color: Color = if (isDark) Color(0xFF4FC3C7) else Color(0xFF00787E)) {
    Box(Modifier.defaultMinSize(34.dp, 34.dp).clip(CircleShape).background(if (isDark) Color(0xFF0E4A4D) else Color.White).border(2.dp, color, CircleShape).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
        Text(number, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold), color = if (isDark) Color.White else Color(0xFF17322F), maxLines = 1)
    }
}

@Composable
private fun RouteRow(f: Flavour, r: Route, roads: RoadState?, on: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(22.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(if (on) scheme.primary.copy(alpha = .18f) else Color.White.copy(alpha = if (isDark) .06f else .40f))
        .border(1.dp, if (on) scheme.primary.copy(alpha = .75f) else scheme.onSurface.copy(alpha = .16f), shape).selectable(on, role = Role.RadioButton, onClick = onClick).padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(if (f.travel == Travel.CAR && r.via != null) "Via ${r.via}" else f.label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val late = roads?.delay() ?: 0
            if (f.travel == Travel.CAR) Text(listOfNotNull(f.label.takeIf { f == Flavour.CAR_BEST && r.via != null }, distance(r.length), if (late >= 60) "${minutes(late)} file" else null).joinToString(", "),
                style = MaterialTheme.typography.bodySmall, color = if (late >= 60) scheme.error else scheme.onSurfaceVariant)
            else {
            val percent = (r.unpaved * 100 / r.length).toInt()
            Detail(listOfNotNull(distance(r.length), "${r.ascent} m stijgen".takeIf { r.ascent >= 15 },
                if (f.travel == Travel.BIKE) if (r.busy >= 50) "${distance(r.busy.toDouble())} langs drukke weg" else "geen drukke wegen" else null,
                "$percent % onverhard".takeIf { percent >= 5 }).joinToString(", "))
            }
        }
        Text(minutes(r.seconds + (roads?.delay() ?: 0)), style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun AvoidBar(ui: Ui) {
    val overlay = LocalOverlay.current
    Row(Modifier.fillMaxWidth().field().clickable(role = Role.Button) { overlay.show { AvoidModal(ui, overlay::close) } }.heightIn(min = 44.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Glyph.GEAR, 18.dp)
        Text(if (ui.avoid.isEmpty()) "Wegen vermijden" else "Zonder " + Avoid.entries.filter { it in ui.avoid }.joinToString(", ") { it.label.lowercase() }, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(Glyph.NEXT, 16.dp, MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AvoidModal(ui: Ui, onClose: () -> Unit) {
    // Pas rekenen als het venster dichtgaat, niet bij elke tik.
    var v by remember { mutableStateOf(ui.avoid) }
    val done = { onClose(); ui.avoid(v) }
    LiquidModal("Vermijden", done, dismiss = "Klaar") {
        Avoid.entries.forEach { a -> ToggleRow(a.label, a in v, a.detail, framed = false) { on -> v = if (on) v + a else v - a } }
        Detail("De app weet niet of jouw auto een zone in mag. De grenzen komen uit OpenStreetMap.")
    }
}

/** Waar de gekozen route toch over gaat. Wat je wilde vermijden en niet kan, staat er als waarschuwing bij. */
@Composable
private fun RoadNotes(route: Route, avoid: Set<Avoid>) {
    val zones = route.zones.map { it.ifEmpty { "een lage-emissiezone" } }
    Avoid.entries.filter { it in route.uses && (it in avoid || it != Avoid.HIGHWAYS) }.forEach { a ->
        val text = if (a == Avoid.LEZ) "Door ${zones.joinToString(", ")}" else "Met ${a.one}"
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(if (a in avoid) Glyph.WARN else Glyph.INFO, 18.dp, if (a in avoid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            Detail(text + if (a in avoid) ". Hier vond de app geen route zonder." else "", MaterialTheme.colorScheme.onSurface)
        }
    }
}

/** Wat er op de gekozen route aan de hand is, en wat we niet weten. */
@Composable
private fun TrafficNotes(route: Route, roads: RoadState?, busy: Boolean) {
    if (busy) { Detail("Live verkeer ophalen"); return }
    if (roads == null) { Detail("Geen live verkeer voor deze route. De rijtijd is zonder files."); return }
    val lines = (roads.jams.filter { it.delay >= 60 }.map { it.from to "File over ${distance(it.to - it.from)}, ${minutes(it.delay)} vertraging, ${it.speed} km/u" } +
        roads.spots.filter { it.kind != Hazard.QUEUE }.map { it.from to "${it.kind.label} na ${distance(it.from)}" }).sortedBy { it.first }
    lines.take(4).forEach { (_, text) ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { Icon(Glyph.WARN, 18.dp, MaterialTheme.colorScheme.error); Detail(text, MaterialTheme.colorScheme.onSurface) }
    }
    Detail(if (roads.measured < 1000) if (roads.jams.isEmpty()) "Geen gemeten snelheden op deze route. Enkel gemelde files en ongevallen tellen mee." else "De gemelde files zijn meegerekend." else if (lines.isEmpty()) "Vlot verkeer op de ${distance(roads.measured)} met live metingen." else if (roads.measured < route.length * .7) "Files zijn meegerekend. Live gemeten over ${distance(roads.measured)} van de route." else "Files zijn meegerekend, live gemeten over bijna heel de route.")
}

@Composable
private fun Ways(route: Route) {
    val dark = isDark
    val colors = mapOf(WayKind.PATH to (if (dark) Color(0xFF38BDF8) else Color(0xFF38A9E0)), WayKind.CALM to (if (dark) Color(0xFF0A80BF) else Color(0xFF02578A)),
        WayKind.STREET to Color(0xFF9AA2A9), WayKind.TRAFFIC to Color(0xFFE09A4F), WayKind.FERRY to Color(0xFF8468D0))
    val shown = route.ways.filterValues { it >= 30 }
    if (shown.isEmpty()) return
    val total = shown.values.sum().toFloat()
    Row(Modifier.fillMaxWidth().height(8.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        shown.forEach { (k, m) -> Box(Modifier.weight((m / total).coerceAtLeast(.02f)).fillMaxHeight().clip(CircleShape).background(colors.getValue(k))) }
    }
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        shown.forEach { (k, m) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(9.dp).clip(CircleShape).background(colors.getValue(k)))
                Text("${if (route.flavour.travel == Travel.BIKE) k.bike else k.foot} ${distance(m.toDouble())}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Hoogteprofiel; met [done] ook waar je nu zit. */
@Composable
fun Profile(route: Route, modifier: Modifier = Modifier, done: Double? = null) {
    val line = accent
    val past = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .7f)
    val dot = MaterialTheme.colorScheme.onSurface
    val low = route.heights.min(); val high = route.heights.max()
    Canvas(modifier.semantics { contentDescription = "Hoogteprofiel, van ${low.toInt()} tot ${high.toInt()} meter" }) {
        val span = maxOf(high - low, 40f)
        fun x(m: Double) = (m / route.length).toFloat() * size.width
        fun y(h: Float) = size.height - 3.dp.toPx() - (h - low) / span * (size.height - 10.dp.toPx())
        val steps = 140
        val heights = FloatArray(steps + 1)
        var i = 0
        for (k in 0..steps) { val m = route.length * k / steps; while (i < route.points.size - 2 && route.along[i + 1] < m) i++; heights[k] = route.heights[i] }
        val path = Path(); val before = Path()
        for (k in 0..steps) {
            val m = route.length * k / steps
            // Lichte middeling: hoogtegegevens springen per halve meter.
            val h = (maxOf(0, k - 1)..minOf(steps, k + 1)).map { heights[it] }.average().toFloat()
            if (k == 0) { path.moveTo(x(m), y(h)); before.moveTo(x(m), y(h)) } else { path.lineTo(x(m), y(h)); if (done != null && m <= done) before.lineTo(x(m), y(h)) }
        }
        val area = Path().apply { addPath(path); lineTo(size.width, size.height); lineTo(0f, size.height); close() }
        drawPath(area, line.copy(alpha = .20f))
        val stroke = Stroke(2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawPath(path, line, style = stroke)
        if (done != null) {
            drawPath(before, past, style = stroke)
            val h = heights[(done / route.length * steps).toInt().coerceIn(0, steps)]
            drawLine(dot.copy(alpha = .4f), Offset(x(done), y(h)), Offset(x(done), size.height), 1.dp.toPx())
            drawCircle(Color.White, 6.dp.toPx(), Offset(x(done), y(h))); drawCircle(Color(0xFF1A73E8), 4.dp.toPx(), Offset(x(done), y(h)))
        }
    }
}

fun glyph(s: Side): Glyph = when (s) {
    Side.LEFT -> Glyph.LEFT; Side.RIGHT -> Glyph.RIGHT; Side.SLIGHT_LEFT, Side.KEEP_LEFT -> Glyph.SLIGHT_LEFT; Side.SLIGHT_RIGHT, Side.KEEP_RIGHT -> Glyph.SLIGHT_RIGHT
    Side.SHARP_LEFT -> Glyph.SHARP_LEFT; Side.SHARP_RIGHT -> Glyph.SHARP_RIGHT; Side.AROUND -> Glyph.AROUND; Side.ROUNDABOUT -> Glyph.ROUNDABOUT; Side.ARRIVE -> Glyph.FLAG
    Side.EXIT, Side.RAMP_RIGHT -> Glyph.SLIGHT_RIGHT; Side.EXIT_LEFT, Side.RAMP_LEFT -> Glyph.SLIGHT_LEFT; Side.STRAIGHT -> Glyph.STRAIGHT; Side.FERRY -> Glyph.FERRY
}

@Composable
fun BoxScope.NavChrome(ui: Ui, state: NavState) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val scheme = MaterialTheme.colorScheme
    val p = state.progress
    val foot = state.route.flavour.travel == Travel.FOOT
    val car = state.route.flavour.travel == Travel.CAR
    LaunchedEffect(state.at, state.bearing, state.route, isDark, ui.base) { ui.control.guide(state, density) }
    LaunchedEffect(state.route, state.roads, p?.along?.div(if (car) 15 else 4)?.toInt()) { ui.control.showRoutes(state.route, emptyList(), p?.along ?: 0.0, state.roads) }
    // Het scherm blijft aan zolang je de kaart volgt; zelf uitzetten kan altijd, de stem gaat door.
    DisposableEffect(Unit) {
        val window = (context as? Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TurnCard(state)
        if (car && p != null) { Ahead(state, p); state.offer?.let { OfferCard(it) } }
        val coming = if (p != null && p.onRoute && !p.arrived) state.route.nodes.filter { it.at > p.along } else emptyList()
        val sheet = LocalOverlay.current
        if (coming.isNotEmpty()) Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).glass(26.dp, Material.MODAL).edge(RoundedCornerShape(26.dp))
            .clickable(role = Role.Button, onClickLabel = "Alle knooppunten tonen") { sheet.show { NodesModal(sheet::close) } }.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NodeBadge(coming[0].number)
            Text("over ${distance(coming[0].at - p!!.along)}", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
            coming.drop(1).take(3).forEach { NodeBadge(it.number) }
        }
        if (Nav.voice && Speaker.state is Flemish.Missing) MissingVoice()
        val pill = RoundedCornerShape(26.dp)
        Column(Modifier.align(Alignment.End).width(52.dp).clip(pill).glass(26.dp).edge(pill).padding(vertical = 3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val overlay = LocalOverlay.current
            Tap(Glyph.LAYERS, "Kaartlagen") { overlay.show { LayersSheet(ui, overlay::close) } }
            Tap(Glyph.CUBE, if (ui.depth) "3D-kaart uitzetten" else "3D-kaart aanzetten") { ui.showDepth(!ui.depth) }
            Tap(if (Nav.voice) Glyph.SOUND else Glyph.MUTE, if (Nav.voice) "Stem uitzetten" else "Stem aanzetten") { ui.speak(!Nav.voice) }
            TurnButton(ui.control)
            SideButton(Glyph.LOCATE, "Centreren op mijn locatie", ui.control.centred) { ui.control.recentre(state.route.flavour.travel, density) }
        }
    }

    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!foot) Column(Modifier.size(68.dp).clip(CircleShape).glass(34.dp).border(1.dp, scheme.onSurface.copy(alpha = .10f), CircleShape), Arrangement.Center, Alignment.CenterHorizontally) {
            Text("${Math.round(state.speed * 3.6f)}", style = MaterialTheme.typography.headlineMedium.copy(fontSize = 24.sp, lineHeight = 26.sp)); Text("km/u", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        }
        val card = RoundedCornerShape(34.dp)
        Column(Modifier.fillMaxWidth().clip(card).glass(34.dp, Material.MODAL).edge(card).padding(start = 22.dp, end = 12.dp, top = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val seconds = (p?.seconds ?: state.route.seconds) + (state.roads?.delay(p?.along ?: 0.0) ?: 0)
                Stat("Aankomst", LocalTime.now().plusSeconds(seconds.toLong()).format(clock), Modifier.weight(1f))
                Stat("Nog", minutes(seconds), Modifier.weight(1f))
                Stat("Afstand", distance(p?.left ?: state.route.length), Modifier.weight(1f))
                Box(Modifier.size(56.dp).clip(CircleShape).border(1.dp, scheme.onSurface.copy(alpha = .20f), CircleShape).clickable(role = Role.Button) { ui.stopNavigation() }.semantics { contentDescription = "Navigatie stoppen" },
                    contentAlignment = Alignment.Center) { Icon(Glyph.CLOSE, 24.dp, scheme.error, 2.2f) }
            }
            if (state.route.climbs) Profile(state.route, Modifier.fillMaxWidth().padding(end = 10.dp).height(if (foot) 64.dp else 44.dp), p?.along ?: 0.0)
        }
    }
}

/** De volgende afslag, groot bovenaan. */
@Composable
fun TurnCard(state: NavState, /** Waar dit stuk eindigt: je bestemming, of de halte als er nog een rit volgt. */ goal: String = state.target.name) {
    val scheme = MaterialTheme.colorScheme
    val p = state.progress
    val foot = state.route.flavour.travel == Travel.FOOT
    val car = state.car
    /** Verder weg dan dit toont het scherm nog geen afslag, enkel dat je de weg volgt. */
    val away = if (foot) 250 else if (car) 2000 else 600
    val shape = RoundedCornerShape(30.dp)
    Column(Modifier.fillMaxWidth().clip(shape).glass(30.dp, Material.MODAL).edge(shape).padding(horizontal = 16.dp, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(64.dp).clip(RoundedCornerShape(22.dp)).background(accent), contentAlignment = Alignment.Center) {
                Icon(if (p == null) Glyph.LOCATE else if (p.arrived) Glyph.FLAG else if (!p.onRoute) Glyph.ROUTE else if (p.toNext > away) Glyph.STRAIGHT else glyph(p.next.side), 38.dp, onAccent, 2.3f)
            }
            Column(Modifier.weight(1f)) {
                val far = p != null && p.onRoute && !p.arrived && p.toNext > away
                when {
                    state.rerouting -> Big("Nieuwe route", "Even geduld")
                    p == null -> Big("Positie zoeken", "Naar $goal")
                    p.arrived -> Big("Je bent er", goal)
                    !p.onRoute -> Big("Ga naar de route", "${distance(p.offset)} van je vandaan")
                    far -> Big(distance(p.toNext), if (foot) "Volg het pad" else "Volg de weg")
                    p.next.side == Side.ARRIVE -> Big(distance(p.toNext), goal)
                    else -> Big(distance(p.toNext), p.next.text())
                }
            }
        }
        val then = when {
            p == null || !p.onRoute || p.arrived || state.rerouting -> null
            p.toNext > away -> p.next
            p.after != null && p.after.at - p.next.at < if (car) 400 else 150 -> p.after
            else -> null
        }
        val lanes = p?.takeIf { it.onRoute && !it.arrived && it.toNext < 1200 && !state.rerouting }?.next?.lanes.orEmpty()
        if (lanes.isNotEmpty()) Row(Modifier.padding(top = 12.dp).semantics { contentDescription = "Rijstroken: neem ${lanes.withIndex().filter { it.value.good }.joinToString(" of ") { "${it.index + 1}" }} van ${lanes.size}, geteld van links" }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            lanes.forEach { l -> Box(Modifier.size(38.dp, 40.dp).clip(RoundedCornerShape(10.dp)).background(if (l.good) accent else scheme.onSurface.copy(alpha = .08f)), contentAlignment = Alignment.Center) { Icon(glyph(l.side), 22.dp, if (l.good) onAccent else scheme.onSurfaceVariant.copy(alpha = .6f)) } }
        }
        if (!state.sure && p != null && !p.arrived) Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Glyph.LOCATE, 16.dp, scheme.onSurfaceVariant); Detail("Je positie is nog bij benadering")
        }
        if (then != null) {
            HorizontalDivider(Modifier.padding(top = 12.dp, bottom = 10.dp), color = scheme.onSurface.copy(alpha = .12f))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(glyph(then.side), 20.dp, scheme.onSurfaceVariant)
                Text("Daarna ${if (then.side == Side.ARRIVE) "ben je er" else then.text().replaceFirstChar { it.lowercase() }}", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Alle knooppunten van de route, in de volgorde waarin je ze tegenkomt. Loopt mee terwijl je rijdt. */
@Composable
fun NodesModal(onClose: () -> Unit) {
    val state = Nav.state
    val nodes = state?.route?.nodes.orEmpty()
    // Gestopt, of een nieuwe route zonder knooppunten.
    if (nodes.isEmpty()) { LaunchedEffect(Unit) { onClose() }; return }
    val along = state?.progress?.along ?: 0.0
    val next = nodes.indexOfFirst { it.at > along }
    val scheme = MaterialTheme.colorScheme
    LiquidModal("Knooppunten", onClose, dismiss = "Sluiten") {
        Detail(if (next < 0) "Je bent ze alle ${nodes.size} voorbij." else "Nog ${nodes.size - next} van de ${nodes.size}. Eronder staat hoe ver het nog is.")
        nodes.withIndex().chunked(NODES_PER_ROW).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { (i, n) ->
                    val done = next < 0 || i < next
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(if (i == next) scheme.primary.copy(alpha = .18f) else Color.Transparent).padding(vertical = 7.dp).alpha(if (done) .45f else 1f)
                        .semantics(mergeDescendants = true) { contentDescription = "Knooppunt ${n.number}, " + if (done) "voorbij" else "over ${distance(n.at - along)}" }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        NodeBadge(n.number)
                        Text(if (done) "voorbij" else distance(n.at - along), style = MaterialTheme.typography.labelSmall, color = if (i == next) scheme.onSurface else scheme.onSurfaceVariant, maxLines = 1, softWrap = false)
                    }
                }
                repeat(NODES_PER_ROW - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
private const val NODES_PER_ROW = 5

/** De eerstvolgende file of melding op je weg. */
@Composable
private fun Ahead(state: NavState, p: Progress) {
    val roads = state.roads ?: return
    val jam = roads.jams.firstOrNull { it.to > p.along && it.delay >= 60 }
    val spot = roads.spots.firstOrNull { it.to >= p.along && it.kind in setOf(Hazard.ACCIDENT, Hazard.CLOSED, Hazard.BLOCKED, Hazard.OBSTACLE) }
    fun where(m: Double) = (m - p.along).let { if (it < 100) "hier" else "over ${distance(it)}" }
    val text = when {
        spot != null && (jam == null || spot.from <= jam.from + 500) -> "${spot.kind.label} ${where(spot.from)}" + if (jam != null) ", ${minutes(jam.delay)} file" else ""
        jam != null -> "File ${where(jam.from)}, ${minutes(jam.delay)} vertraging"
        else -> return
    }
    val shape = RoundedCornerShape(26.dp)
    Row(Modifier.fillMaxWidth().clip(shape).glass(26.dp, Material.MODAL).edge(shape).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Glyph.WARN, 24.dp, MaterialTheme.colorScheme.error, 2.1f)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 2)
    }
}

@Composable
private fun OfferCard(offer: Offer) {
    val shape = RoundedCornerShape(26.dp)
    Column(Modifier.fillMaxWidth().clip(shape).glass(26.dp, Material.MODAL).edge(shape).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        var left by remember(offer) { mutableStateOf(Offer.WAIT) }
        LaunchedEffect(offer) { while (left > 0) { left = (offer.takes - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0); kotlinx.coroutines.delay(250) } }
        Text((if (offer.gain >= 60) "${minutes(offer.gain)} vlugger" else "Andere route") + (offer.route.via?.let { " via $it" } ?: ""), style = MaterialTheme.typography.titleMedium)
        Detail("Ik neem ze vanzelf over ${(left + 999) / 1000} s.")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FormButton("Blijven", Modifier.weight(1f)) { Nav.decline() }
            FormButton("Nu nemen", Modifier.weight(1f), primary = true) { Nav.take() }
        }
    }
}

@Composable
fun Big(title: String, text: String) {
    Text(title, style = MaterialTheme.typography.displaySmall.copy(fontSize = if (title.length > 9) 24.sp else 34.sp, lineHeight = 38.sp, letterSpacing = (-.8).sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(text, style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium), maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp), maxLines = 1, softWrap = false)
    }
}

@Composable
fun MissingVoice() {
    val context = LocalContext.current
    val shape = RoundedCornerShape(22.dp)
    Row(Modifier.fillMaxWidth().clip(shape).glass(22.dp, Material.MODAL).edge(shape).clickable { Speaker.install(context) }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Glyph.MUTE, 20.dp, MaterialTheme.colorScheme.error)
        Detail("Er staat nog geen Vlaamse stem op je telefoon. Tik om ze te installeren.", MaterialTheme.colorScheme.onSurface)
    }
}

/** Vlaamse stem kiezen en beluisteren. */
@Composable
fun VoiceCard(ui: Ui) {
    val context = LocalContext.current
    var speaker by remember { mutableStateOf<Speaker?>(null) }
    var round by remember { mutableIntStateOf(0) }
    DisposableEffect(round) { val s = Speaker(context, ui.voice); speaker = s; onDispose { s.close() } }
    fun sample() = speaker?.say("Over 200 meter links, Koning Albertlaan, en dan op het rondpunt de tweede afslag.")
    GlassCard {
        ToggleRow("Gesproken aanwijzingen", Nav.voice, framed = false, onChange = ui::speak)
        when (val state = Speaker.state) {
            is Flemish.Ready -> {
                val current = ui.voice?.takeIf { it in state.voices } ?: state.voices.first()
                // Elke rij vult de volle breedte; vier stemmen staan mooier als twee keer twee.
                if (state.voices.size > 1) state.voices.take(6).withIndex().chunked(if (state.voices.size in listOf(2, 4)) 2 else 3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { (i, name) ->
                            val on = name == current
                            Box(Modifier.weight(1f).field().then(if (on) Modifier.background(accent) else Modifier).selectable(on, role = Role.RadioButton) { ui.chooseVoice(name); speaker?.choose(name); sample() }.heightIn(min = 46.dp), contentAlignment = Alignment.Center) {
                                Text("Stem ${i + 1}", style = MaterialTheme.typography.labelLarge, color = if (on) onAccent else MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                }
                FormButton("Beluister", Modifier.fillMaxWidth()) { sample() }
            }
            is Flemish.Missing -> {
                Detail("Er staat nog geen Vlaamse stem op je telefoon. Kies bij Nederlands voor \"België\". Een Hollandse stem gebruikt de app nooit.")
                FormButton("Vlaamse stem installeren", Modifier.fillMaxWidth(), primary = true) { if (!Speaker.install(context)) ui.say("Open de instellingen van je telefoon en zoek op tekst naar spraak.") }
                FormButton("Opnieuw zoeken", Modifier.fillMaxWidth()) { round++ }
            }
            Flemish.Unknown -> Detail("Vlaamse stem zoeken")
        }
    }
}

/** Routegegevens per streek. */
@Composable
fun RegionsCard(ui: Ui) {
    val overlay = LocalOverlay.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        GlassGroup(Region.entries.toList()) { r ->
            val have = r in ui.regions
            val busy = ui.fetching?.takeIf { it.first == r }
            Row(Modifier.fillMaxWidth().clickable(enabled = have || ui.fetching == null || busy != null) {
                when {
                    busy != null -> ui.stopFetch()
                    have -> overlay.show { ConfirmModal("Routes wissen?", "${r.label}: plannen kan dan enkel nog met internet.", "Wissen", overlay::close) { ui.drop(r) } }
                    else -> ui.fetch(r)
                }
            }.padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(r.label, style = MaterialTheme.typography.titleMedium)
                    if (busy != null) ProgressBar(busy.second) else Detail(r.detail)
                }
                if (have) Icon(Glyph.TRASH, 20.dp, MaterialTheme.colorScheme.onSurfaceVariant)
                else { Detail(if (busy != null) "${(busy.second * 100).toInt()} %" else "${r.mb} MB"); Icon(if (busy != null) Glyph.CLOSE else Glyph.DOWN, 20.dp) }
            }
        }
    }
}
