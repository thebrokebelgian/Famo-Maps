package be.thebrokebelgian.famomaps

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.toColorInt
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.catalog.components.LiquidBottomTab
import com.kyant.backdrop.catalog.components.LiquidBottomTabs
import com.kyant.backdrop.catalog.components.LiquidButton
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng

enum class Tab(val label: String, val glyph: Glyph) { MAP("Kaart", Glyph.MAP), SAVED("Bewaard", Glyph.STAR), SETTINGS("Instellingen", Glyph.GEAR) }

fun size(bytes: Long): String = if (bytes < 1_000_000) "minder dan 1 MB" else if (bytes < 1_000_000_000) "${bytes / 1_000_000} MB" else "%.1f GB".format(Locale.forLanguageTag("nl-BE"), bytes / 1e9)

@Composable
fun FamoApp(ui: Ui) {
    val dark = isDark
    val overlay = remember { Overlay() }
    val app = LocalContext.current
    var searching by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val text = Crash.take(app)
        if (text != null) overlay.show { CrashModal(text, overlay::close) }
        // Niet onderweg: wie navigeert of plant, wil nu geen vraag over een update.
        ui.updates.daily()?.let { r -> if (overlay.content == null && Nav.state == null && ui.plan == null && !searching) overlay.show { UpdateModal(ui, r, overlay::close) } }
    }
    val content = rememberLayerBackdrop()
    val scene = rememberLayerBackdrop()
    val focus = LocalFocusManager.current
    val start = remember { ui.start.let { CameraPosition.Builder().target(LatLng(it.first, it.second)).zoom(it.third).build() } }
    LaunchedEffect(ui.heard) { if (ui.heard > 0) { ui.select(null); searching = true } }
    LaunchedEffect(ui.selected) { if (ui.selected != null) { focus.clearFocus(); searching = false } }
    // Bij het plannen van een fietsroute staan de knooppunten er vanzelf bij, om op te tikken.
    val nodes = ui.plan?.travel == Travel.BIKE || Nav.state?.route?.nodes?.isNotEmpty() == true
    val look = Look(dark, ui.base, if (nodes) ui.cycle.shown + Cycle.NODES else ui.cycle.shown, ui.ov.shown, ui.relief, ui.venues.shown, ui.depth, ui.auto.shown)
    LaunchedEffect(look) { ui.control.show(look) }

    if (ui.tracker.busy && ui.tab == Tab.MAP) WhileVisible(Unit) { while (true) { ui.tracker.tick(); delay(1000) } }
    if (ui.auto.on && ui.tab == Tab.MAP) WhileVisible(Unit) { while (true) { ui.flow.tick(); delay(1500) } }
    if (ui.bikes.on && ui.tab == Tab.MAP) WhileVisible(Unit) { while (true) { ui.bikes.tick(); delay(2000) } }

    CompositionLocalProvider(LocalOverlay provides overlay) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().layerBackdrop(content)) {
                FamoMap(ui.control, ui.tiles, start, dark)
                AnimatedVisibility(ui.tab != Tab.MAP, enter = fadeIn(tween(220)), exit = fadeOut(tween(180))) {
                    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures {} }) {
                        Box(Modifier.fillMaxSize().layerBackdrop(scene).scene(dark))
                        CompositionLocalProvider(LocalBackdrop provides scene) {
                            if (ui.tab == Tab.SETTINGS) Settings(ui) else Saved(ui)
                        }
                    }
                }
            }
            CompositionLocalProvider(LocalBackdrop provides content) {
                if (ui.tab == Tab.MAP) StatusShade()
                val nav = Nav.state
                val plan = ui.plan
                val travelling = ui.tab == Tab.MAP && (nav != null || plan != null)
                // De dienst kan ook vanuit de melding gestopt worden.
                LaunchedEffect(nav == null) { if (nav == null) { ui.control.stopGuiding(); if (ui.plan == null) ui.control.showRoutes(null) } }
                if (ui.tab == Tab.MAP) when {
                    nav?.trip != null -> TripChrome(ui, nav, nav.trip)
                    nav != null -> NavChrome(ui, nav)
                    plan != null && !searching -> PlanChrome(ui, plan) { ui.type(""); searching = true }
                    else -> MapChrome(ui, searching) { searching = it; if (!it) ui.field = null }
                }
                Column(Modifier.align(Alignment.BottomCenter)) {
                    SnackbarHost(ui.snackbar, Modifier.padding(horizontal = 6.dp).then(if (travelling) Modifier.navigationBarsPadding() else Modifier))
                    if (!searching && !travelling) Tabs(ui, content)
                }
                overlay.content?.invoke()
            }
        }
        BackHandler(ui.tab != Tab.MAP) { ui.tab = Tab.MAP }
        BackHandler(ui.tab == Tab.MAP && ui.tracker.chosen != null) { ui.tracker.choose(null, false) }
        BackHandler(ui.tab == Tab.MAP && ui.selected != null) { ui.select(null) }
        BackHandler(ui.tab == Tab.MAP && ui.plan != null) { ui.closePlan() }
        BackHandler(searching) { focus.clearFocus(); searching = false; ui.field = null }
        // Terug stopt de navigatie, niet de app, en pas na een bevestiging. Ben je er al, dan hoeft die vraag niet.
        BackHandler(ui.tab == Tab.MAP && Nav.state != null) {
            if (Nav.state?.progress?.arrived == true) ui.stopNavigation()
            else overlay.show { ConfirmModal("Navigatie stoppen?", "Je bent onderweg naar ${Nav.state?.target?.name ?: "je bestemming"}.", "Stoppen", overlay::close, "Doorgaan") { ui.stopNavigation() } }
        }
        BackHandler(overlay.content != null) { overlay.close() }
    }
}

/** Toont waarom de app de vorige keer stopte, om te kopiëren en door te geven. */
@Composable
private fun CrashModal(text: String, onClose: () -> Unit) {
    val context = LocalContext.current
    LiquidModal("De app is gestopt", onClose, "Kopiëren", {
        context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Famo Maps", text)); onClose()
    }, dismiss = "Sluiten") {
        Text("Dit ging er mis. Kopieer het en stuur het door, dan kan het hersteld worden.")
        Text(text.lines().take(14).joinToString("\n"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Zachte overgang achter de statusbalk, zodat klok en batterij leesbaar blijven boven de kaart. */
@Composable
private fun BoxScope.StatusShade() {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val color = MaterialTheme.colorScheme.background
    Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(top + 14.dp).background(Brush.verticalGradient(0f to color.copy(alpha = .82f), .6f to color.copy(alpha = .55f), 1f to color.copy(alpha = 0f))))
}

@Composable
private fun Tabs(ui: Ui, backdrop: com.kyant.backdrop.Backdrop) {
    val scheme = MaterialTheme.colorScheme
    val current = rememberUpdatedState(ui.tab)
    val selected = remember { { current.value.ordinal } }
    Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 18.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        LiquidBottomTabs(selected, { ui.tab = Tab.entries[it] }, backdrop, Tab.entries.size, !isDark, scheme.primary, Modifier.weight(1f)) {
            Tab.entries.forEach { t ->
                LiquidBottomTab(onClick = { ui.tab = t }) {
                    Icon(t.glyph, tint = scheme.onSurface)
                    Text(t.label, fontSize = 11.sp, color = scheme.onSurface, maxLines = 1, softWrap = false)
                }
            }
        }
        LiquidButton(onClick = { ui.tab = Tab.MAP; ui.planTo(ui.selected) }, backdrop = backdrop, surfaceColor = accent.copy(alpha = .88f),
            modifier = Modifier.size(56.dp).semantics { contentDescription = "Route plannen" }) { Icon(Glyph.ROUTE, 24.dp, onAccent, 2f) }
    }
}

@Composable
private fun BoxScope.MapChrome(ui: Ui, searching: Boolean, onSearching: (Boolean) -> Unit) {
    val context = LocalContext.current
    val overlay = LocalOverlay.current
    val control = ui.control
    /** Wat je vroeg voor Android om toestemming vroeg. */
    var wish by remember { mutableStateOf<() -> Unit>({}) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { given ->
        if (given.values.any { it }) wish() else ui.say("Zonder toestemming voor je locatie kan de kaart je niet volgen.")
    }
    fun allowed() = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SearchBar(ui, searching, onSearching)
        if (searching) Results(ui) { onSearching(false) }
        else Column(Modifier.align(Alignment.End).width(52.dp).clip(RoundedCornerShape(26.dp)).glass(26.dp).glassEdge(26.dp).padding(vertical = 3.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            SideButton(Glyph.LAYERS, "Kaartlagen", false) { overlay.show { LayersSheet(ui, overlay::close) } }
            SideButton(Glyph.CUBE, if (ui.depth) "3D-kaart uitzetten" else "3D-kaart aanzetten", ui.depth) { ui.showDepth(!ui.depth) }
            if (ui.tracker.on) SideButton(Glyph.TRAIN, "Trein zoeken", false) { overlay.show { TrainsModal(ui, overlay::close) } }
            val located = { action: () -> Unit -> if (allowed()) action() else { wish = action; permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) } }
            // Naar het noorden draaien kan ook zonder je positie te kennen.
            TurnButton(control) { if (control.turned == Turned.NORTH) located { control.turn() } else control.turn() }
            SideButton(Glyph.LOCATE, "Centreren op mijn locatie", control.following) { located { control.home() } }
        }
    }
    if (!searching) Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(start = 18.dp, end = 18.dp, bottom = 84.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Sources(ui)
        AnimatedVisibility(ui.selected != null, enter = fadeIn() + slideInVertically(tween(360, easing = Drawer)) { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 }) {
            // De laatste plek blijft staan zolang de kaart wegschuift.
            var last by remember { mutableStateOf(ui.selected) }
            ui.selected?.let { last = it }
            last?.let { key(it.name, it.at) { PlaceCard(ui, it) } }
        }
        AnimatedVisibility(ui.tracker.chosen != null, enter = fadeIn() + slideInVertically(tween(360, easing = Drawer)) { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 }) {
            var last by remember { mutableStateOf(ui.tracker.chosen) }
            ui.tracker.chosen?.let { last = it }
            last?.let { TrainCard(ui, it) }
        }
    }
}

@Composable
private fun Modifier.glassEdge(radius: androidx.compose.ui.unit.Dp) = border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .10f), RoundedCornerShape(radius))

/** De pijl wijst altijd naar het noorden. Een tik wisselt tussen noorden boven en je rij- of wandelrichting boven. */
@Composable
fun TurnButton(control: MapControl, onClick: () -> Unit = { control.turn() }) =
    SideButton(Glyph.NORTH, if (control.turned == Turned.NORTH) "Rijrichting boven" else "Noorden boven", control.turned == Turned.COURSE, -control.bearing.toFloat(), Glyph.LETTER_N, onClick)

@Composable
fun SideButton(glyph: Glyph, label: String, on: Boolean, angle: Float = 0f, tip: Glyph? = null, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.size(46.dp, 48.dp).clip(CircleShape).background(if (on) scheme.primary.copy(alpha = .20f) else Color.Transparent)
        .clickable(role = Role.Button, onClickLabel = label, onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        val tint = if (on) scheme.primary else scheme.onSurface
        // De letter staat aan de punt van de pijl en gaat mee rond, maar blijft zelf rechtop.
        if (tip == null) Icon(glyph, tint = tint)
        else Box(Modifier.size(34.dp).rotate(angle)) {
            Box(Modifier.align(Alignment.TopCenter).rotate(-angle)) { Icon(tip, 11.dp, tint, 3.6f) }
            Box(Modifier.align(Alignment.BottomCenter)) { Icon(glyph, 23.dp, tint) }
        }
    }
}

@Composable
private fun SearchBar(ui: Ui, searching: Boolean, onSearching: (Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    // Na het inspreken wil je de lijst zien, niet het toetsenbord.
    LaunchedEffect(searching) { if (searching && ui.query.isEmpty()) requester.requestFocus() }
    Row(Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(26.dp)).glass(26.dp).glassEdge(26.dp).padding(start = 18.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Glyph.SEARCH, 20.dp)
        // Pas een echt invoerveld na een tik: anders kan het bij het opstarten vanzelf de focus krijgen.
        if (!searching) Box(Modifier.weight(1f).fillMaxHeight().clickable(null, null, role = Role.Button, onClickLabel = "Zoeken") { onSearching(true) }, contentAlignment = Alignment.CenterStart) {
            Text("Waar naartoe?", style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
        }
        else BasicTextField(ui.query, ui::type, Modifier.weight(1f).focusRequester(requester).semantics { contentDescription = "Zoek een plaats of adres" },
            singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface), cursorBrush = SolidColor(scheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions { ui.results?.firstOrNull()?.let { ui.chosen(it); focus.clearFocus(); onSearching(false) } },
            decorationBox = { field ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (ui.query.isEmpty()) Text("Waar naartoe?", style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
                    field()
                }
            })
        val hear = rememberHearing(ui::hear)
        if (hear != null) Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button) { focus.clearFocus(); hear() }.semantics { contentDescription = "Inspreken" }, contentAlignment = Alignment.Center) { Icon(Glyph.MIC, 21.dp, scheme.primary) }
        if (searching) Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button) { ui.type(""); focus.clearFocus(); onSearching(false) }
            .semantics { contentDescription = "Zoeken sluiten" }, contentAlignment = Alignment.Center) { Icon(Glyph.CLOSE, 20.dp) }
    }
}

@Composable
private fun Results(ui: Ui, onDone: () -> Unit) {
    val focus = LocalFocusManager.current
    val shape = RoundedCornerShape(26.dp)
    val q = ui.query.trim()
    val saved = ui.places.filter { q.isEmpty() || it.name.contains(q, true) }.take(if (q.isEmpty()) 6 else 2)
    val found = ui.results.orEmpty().filter { r -> saved.none { it.name == r.name && Geo.metres(it.at, r.at) < 50 } }
    val here = remember(ui.results) { ui.control.position() ?: ui.control.centre() }
    Column(Modifier.fillMaxWidth().imePadding().clip(shape).glass(26.dp, Material.MODAL).glassEdge(26.dp).verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
        if (ui.field == PlanField.FROM && q.isEmpty()) TileRow(MaterialTheme.colorScheme.primary.copy(alpha = .18f), { Icon(Glyph.LOCATE) }, { ui.setField(null); focus.clearFocus(); onDone() }) {
            Text(HERE, style = MaterialTheme.typography.titleMedium)
        }
        (saved + found).forEach { p ->
            TileRow(MaterialTheme.colorScheme.primary.copy(alpha = .18f), { Icon(if (p.id != 0L) Glyph.STAR else Glyph.PIN) }, { ui.chosen(p); focus.clearFocus(); onDone() },
                trailing = { if (here != null) Detail(distance(Geo.metres(here, p.at))) }) {
                Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (p.detail.isNotEmpty()) Text(p.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        val hint = when {
            ui.searchError != null -> ui.searchError
            ui.results?.isEmpty() == true && saved.isEmpty() -> "Niets gevonden."
            q.length < 2 && saved.isEmpty() -> "Typ een plaats, adres of station."
            else -> null
        }
        if (hint != null) Box(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) { Detail(hint) }
    }
}

@Composable
private fun Sources(ui: Ui) {
    val overlay = LocalOverlay.current
    val text = when {
        ui.base == BaseMap.SATELLITE -> "© OpenStreetMap, luchtfoto's: zie bronnen"
        ui.tracker.on -> "© OpenStreetMap, treinen: Transitous"
        else -> "© OpenStreetMap"
    }
    Text(text, Modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surface.copy(alpha = .72f))
        .clickable(onClickLabel = "Bronnen tonen") { overlay.show { SourcesModal(overlay::close) } }.padding(horizontal = 9.dp, vertical = 3.dp),
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun PlaceCard(ui: Ui, p: Place) {
    val here = remember(p) { ui.control.position() }
    val saved = ui.places.any { it.id == p.id && p.id != 0L }
    // Even wachten: springt de kaart naar deze plek, dan eerst dat.
    LaunchedEffect(Unit) { if (Kinds.known(p.detail)) { delay(500); ui.control.reveal(p.at) } }
    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(p.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Detail(listOfNotNull(p.detail.ifEmpty { null }, here?.let { "op " + distance(Geo.metres(it, p.at)) }).joinToString(", "))
            }
            Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button) { ui.select(null) }.semantics { contentDescription = "Sluiten" }, contentAlignment = Alignment.Center) { Icon(Glyph.CLOSE, 20.dp) }
        }
        if (isStop(p)) { val overlay = LocalOverlay.current; FormButton("Vertrektijden", Modifier.fillMaxWidth()) { overlay.show { DeparturesModal(ui, p, overlay::close) } } }
        if (Kinds.known(p.detail)) PlaceDetails(ui, p)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FormButton(if (saved) "Vergeten" else "Bewaren", Modifier.weight(1f)) { ui.toggleSaved(p) }
            FormButton("Route", Modifier.weight(1f), primary = true) { ui.planTo(p) }
        }
    }
}

/** Openingsuren, adres, telefoon en website uit OpenStreetMap. */
@Composable
private fun PlaceDetails(ui: Ui, p: Place) {
    val context = LocalContext.current
    var info by remember { mutableStateOf<PlaceInfo?>(null) }
    var busy by remember { mutableStateOf(true) }
    var week by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { info = ui.infos.of(p); busy = false }
    val i = info
    if (busy) { Detail("Gegevens ophalen"); return }
    fun open(uri: String) { if (!openLink(context, uri)) ui.say("Geen app gevonden om dit te openen.") }
    if (i == null || i.isEmpty) Detail("OpenStreetMap heeft geen openingsuren of contactgegevens van deze plek.")
    // Zonder uren zoekt je browser ze op. Pas na een tik, dus Qwant ziet niet welke zaken je bekijkt.
    if (i?.hours == null) { val scope = rememberCoroutineScope(); FormButton("Openingsuren opzoeken", Modifier.fillMaxWidth()) { scope.launch { open(hoursSearch(p, withTimeoutOrNull(3000) { ui.infos.area(p) })) } } }
    if (i == null || i.isEmpty) return
    Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
        i.hours?.let { text ->
            val hours = remember(text) { OpeningHours.read(text) }
            if (hours == null) InfoRow(Glyph.CLOCK, text)
            else {
                val now = hours.now(java.time.LocalDateTime.now()) { OpeningHours.feast(it, i.country) }
                InfoRow(Glyph.CLOCK, now.text, if (now.open) MaterialTheme.colorScheme.primary else late, if (week) "Openingsuren verbergen" else "Alle openingsuren tonen") { week = !week }
                if (week) WeekLines(hours)
            }
        }
        i.address?.let { InfoRow(Glyph.PIN, it) }
        i.phone?.let { InfoRow(Glyph.PHONE, it, MaterialTheme.colorScheme.primary, "Bellen") { open("tel:" + it.filter { c -> c.isDigit() || c == '+' }) } }
        i.site?.let { InfoRow(Glyph.GLOBE, it.substringAfter("://").removePrefix("www.").removeSuffix("/"), MaterialTheme.colorScheme.primary, "Website openen") { open(it) } }
        if (i.extras.isNotEmpty()) InfoRow(Glyph.INFO, i.extras.joinToString(", "))
    }
}

@Composable
private fun WeekLines(hours: OpeningHours) = Column(Modifier.padding(start = 32.dp, bottom = 6.dp)) {
    hours.lines().forEach { (day, times) -> Row { Text(day.replaceFirstChar { it.uppercase() }, Modifier.width(104.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant); Text(times, style = MaterialTheme.typography.bodyMedium) } }
}

@Composable
private fun InfoRow(glyph: Glyph, text: String, color: Color = MaterialTheme.colorScheme.onSurface, action: String? = null, onClick: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).then(if (action != null) Modifier.clickable(onClickLabel = action, role = Role.Button, onClick = onClick) else Modifier).padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(glyph, 20.dp, MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun LayersSheet(ui: Ui, onClose: () -> Unit) {
    val line = MaterialTheme.colorScheme.onSurface.copy(alpha = .10f)
    val night = isDark || ui.base == BaseMap.SATELLITE
    fun tint(code: String) = Color(code.toColorInt())
    // De kaart blijft bedienbaar: wie daar een plek kiest, wil het paneel niet meer.
    val before = remember { ui.selected }
    LaunchedEffect(ui.selected) { if (ui.selected != null && ui.selected != before) onClose() }
    LiquidSheet("Kaartlagen", onClose) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BaseMap.entries.forEach { b -> BaseTile(b, ui.base == b, Modifier.weight(1f)) { ui.choose(b) } }
        }
        if (ui.base == BaseMap.TOPO) Parts(Relief.entries, ui.relief, { it.label }, { accent }, ui::flip)
        HorizontalDivider(color = line)
        ToggleRow("Fietslaag", ui.cycle.on, "Knooppunten, fietspaden en deelfietsen", framed = false, leading = { LayerIcon(Glyph.BIKE, tint(MapStyle.nodeColor(night))) }) { ui.pickCycle(ui.cycle.turn(it, Cycle.entries)) }
        if (ui.cycle.on) {
            // Twee per rij: met drie naast elkaar passen de namen niet.
            Cycle.entries.chunked(2).forEach { row ->
                Parts(row, ui.cycle.shown, { it.label }, { when (it) { Cycle.NODES -> tint(MapStyle.nodeColor(night)); Cycle.PATHS -> tint(MapStyle.cycleColor(night)); Cycle.VELO -> Color(0xFF000000 or BikeLevel.EMPTY.color.toLong()) } }) { ui.pickCycle(ui.cycle.flip(it)) }
            }
            if (Cycle.VELO in ui.cycle.shown) BikeLegend()
        }
        ToggleRow("Auto", ui.auto.on, "Files en meldingen, live", framed = false, leading = { LayerIcon(Glyph.CAR, Color(0xFF000000 or Traffic.Flow.JAM.color.toLong())) }) { ui.pickAuto(ui.auto.turn(it, Auto.entries)) }
        if (ui.auto.on) {
            Parts(Auto.entries, ui.auto.shown, { it.label }, { if (it == Auto.FLOW) Color(0xFF000000 or Traffic.Flow.JAM.color.toLong()) else Color(0xFFB45309) }) { ui.pickAuto(ui.auto.flip(it)) }
            if (Auto.FLOW in ui.auto.shown) FlowLegend()
        }
        ToggleRow("Openbaar vervoer", ui.ov.on, "Lijnen, haltes en rijdende treinen", framed = false, leading = { LayerIcon(Glyph.TRAM, tint(MapStyle.ovColor(Ov.TRAM, night))) }) { ui.pickOv(ui.ov.turn(it, Ov.LINES + Ov.BOAT)) }
        if (ui.ov.on) {
            Ov.entries.chunked(2).forEach { row -> Parts(row, ui.ov.shown, { it.label }, { tint(MapStyle.ovColor(it, night)) }) { ui.pickOv(ui.ov.flip(it)) } }
            if (Ov.TRAIN in ui.ov.shown) TrainLegend()
        }
        ToggleRow("Zaken en plekken", ui.venues.on, "Zoom in tot je straten ziet", framed = false, leading = { LayerIcon(Glyph.SHOP, Color(0xFF000000 or Venue.SHOPS.color.toLong())) }) { ui.pickSpots(ui.venues.turn(it, Venue.entries)) }
        if (ui.venues.on) Venue.entries.chunked(2).forEach { row -> Parts(row, ui.venues.shown, { it.label }, { Color(0xFF000000 or it.color.toLong()) }) { ui.pickSpots(ui.venues.flip(it)) } }
    }
}

@Composable
private fun LayerIcon(glyph: Glyph, color: Color) =
    Box(Modifier.size(40.dp).clip(RoundedCornerShape(14.dp)).background(color), contentAlignment = Alignment.Center) { Icon(glyph, tint = on(color)) }

/** Donkere of witte tekst, naargelang de kleur eronder. */
private fun on(color: Color) = if (color.luminance() > .22f) Famo.Night else Color.White

/** Onderdelen van een laag, elk apart aan of uit, in de kleur waarin ze op de kaart staan. */
@Composable
private fun <T> Parts(all: List<T>, shown: Set<T>, label: (T) -> String, color: @Composable (T) -> Color, onTap: (T) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        all.forEach { part ->
            val active = part in shown
            val tint = color(part)
            Row(Modifier.weight(1f).field().then(if (active) Modifier.background(tint) else Modifier).toggleable(active, role = Role.Checkbox) { onTap(part) }.heightIn(min = 46.dp).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                Box(Modifier.size(14.dp, 5.dp).clip(CircleShape).background(if (active) on(tint) else tint))
                Text(label(part), style = MaterialTheme.typography.labelLarge, color = if (active) on(tint) else MaterialTheme.colorScheme.onSurface, maxLines = 1)
            }
        }
    }
}

/** Klein voorbeeld van een kaartsoort, getekend in de kleuren van die kaart. */
@Composable
private fun BaseTile(base: BaseMap, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val dark = isDark
    val shape = RoundedCornerShape(20.dp)
    Column(modifier.clip(shape).background(if (on) scheme.primary.copy(alpha = .20f) else Color.White.copy(alpha = if (dark) .06f else .40f))
        .border(if (on) 2.dp else 1.dp, if (on) accent else scheme.onSurface.copy(alpha = .20f), shape).selectable(on, role = Role.RadioButton, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.fillMaxWidth().height(54.dp).clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))) {
            val w = size.width; val h = size.height
            fun curve(vararg p: Float) = Path().apply { moveTo(p[0] * w, p[1] * h); cubicTo(p[2] * w, p[3] * h, p[4] * w, p[5] * h, p[6] * w, p[7] * h) }
            val photo = base == BaseMap.SATELLITE
            drawRect(if (photo) Color(0xFF3E5B34) else if (dark) Color(0xFF292C30) else Color(0xFFF8F4F0))
            drawCircle(if (photo) Color(0xFF2B4526) else if (dark) Color(0xFF27392C) else Color(0xFFD8E8C8), h * .62f, Offset(w * .12f, h * .1f))
            if (photo) {
                drawRect(Color(0xFF7A7A4A), Offset(w * .58f, h * .05f), androidx.compose.ui.geometry.Size(w * .5f, h * .36f))
                drawRect(Color(0xFF5D7440), Offset(w * .5f, h * .62f), androidx.compose.ui.geometry.Size(w * .3f, h * .5f))
            }
            drawPath(curve(-.1f, .95f, .3f, .55f, .5f, 1f, 1.1f, .5f), if (photo) Color(0xFF274B58) else if (dark) Color(0xFF1F4A70) else Color(0xFFBFD9F2), style = Stroke(h * .16f))
            if (base == BaseMap.TOPO) {
                val c = if (dark) Color(0xFFB59C7C) else Color(0xFF8A7350)
                drawCircle(Brush.linearGradient(listOf(Color.White.copy(alpha = .25f), Color.Transparent, Color.Black.copy(alpha = if (dark) .6f else .4f)),
                    Offset(w * .66f - h * .6f, -h * .26f), Offset(w * .66f + h * .6f, h * .94f)), h * .84f, Offset(w * .66f, h * .34f))
                for (i in 1..5) drawCircle(c.copy(alpha = .7f), h * (.14f + i * .15f), Offset(w * .66f, h * .34f), style = Stroke(1.dp.toPx()))
            } else {
                val road = if (photo) Color.White.copy(alpha = .55f) else if (dark) Color(0xFFA67C42) else Color(0xFFFFCC88)
                drawPath(curve(.2f, -.1f, .35f, .4f, .5f, .5f, 1.1f, .22f), road, style = Stroke(3.dp.toPx()))
                drawPath(curve(.78f, -.1f, .7f, .4f, .86f, .6f, .72f, 1.1f), road, style = Stroke(2.dp.toPx()))
            }
        }
        Text(base.label, Modifier.padding(vertical = 7.dp), style = MaterialTheme.typography.labelMedium, color = scheme.onSurface, maxLines = 1)
    }
}

@Composable
private fun pagePadding(): PaddingValues {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    return PaddingValues(start = 20.dp, end = 20.dp, top = top + 16.dp, bottom = bottom + 96.dp)
}

@Composable
private fun Saved(ui: Ui) {
    val here = ui.control.position() ?: ui.control.centre()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Bewaard", style = MaterialTheme.typography.headlineMedium) }
        item {
            if (ui.places.isEmpty()) GlassCard { Text("Nog niets bewaard. Tik op de kaart op een plek, of hou je vinger ergens op, en kies Bewaren.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            else GlassGroup(ui.places.sortedBy { it.name.lowercase() }) { p ->
                TileRow(MaterialTheme.colorScheme.primary.copy(alpha = .18f), { Icon(Glyph.STAR) }, { ui.open(p) }, trailing = {
                    if (here != null) Detail(distance(Geo.metres(here, p.at)))
                    Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button) { ui.toggleSaved(p) }.semantics { contentDescription = "${p.name} verwijderen" },
                        contentAlignment = Alignment.Center) { Icon(Glyph.TRASH, 20.dp, MaterialTheme.colorScheme.onSurfaceVariant) }
                }) {
                    Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (p.detail.isNotEmpty()) Detail(p.detail)
                }
            }
        }
    }
}

@Composable
private fun Settings(ui: Ui) {
    val overlay = LocalOverlay.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pagePadding()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Instellingen", style = MaterialTheme.typography.headlineMedium)
        SectionTitle("Weergave")
        GlassCard {
            Choice(listOf("Donker", "Licht", "Systeem"), when (ui.theme) { ThemeChoice.DARK -> "Donker"; ThemeChoice.LIGHT -> "Licht"; ThemeChoice.SYSTEM -> "Systeem" }) {
                ui.choose(when (it) { "Donker" -> ThemeChoice.DARK; "Licht" -> ThemeChoice.LIGHT; else -> ThemeChoice.SYSTEM })
            }
        }
        SectionTitle("Stem")
        VoiceCard(ui)
        SectionTitle("Offline routes")
        Detail("Met deze gegevens berekent je telefoon fiets- en wandelroutes zelf, ook zonder internet. Zonder download gebeurt dat online.")
        RegionsCard(ui)
        SectionTitle("Offline kaart", if (ui.used.first > 0) size(ui.used.first) else "")
        GlassCard {
            val box = remember(ui.tab) { ui.control.view() }
            val count = box?.let(Tiles::tiles) ?: 0
            val bytes = OVERVIEW_BYTES + count * AVERAGE_BYTES
            Detail("Bewaart de gewone en de topografische kaart van wat nu in beeld is. Zoom op de kaart uit voor een groter gebied. Wat je al bekeek, blijft vanzelf ook zonder internet zichtbaar.")
            val progress = ui.download
            if (progress != null) {
                ProgressBar(progress.done / progress.total.toFloat())
                Text("${progress.done} van ${progress.total} stukken", style = MaterialTheme.typography.bodyMedium)
                FormButton("Stoppen", Modifier.fillMaxWidth()) { ui.stopDownload() }
            } else {
                val fits = count in 1..MAX_TILES
                FormButton(if (fits) "Dit gebied downloaden" else "Zoom eerst verder in", Modifier.fillMaxWidth(), primary = true, enabled = fits) { box?.let(ui::startDownload) }
                if (fits) Detail("$count stukken, ongeveer ${size(bytes)}. Hou de app open tijdens het downloaden.")
                if (ui.used.first > 0) FormButton("Gedownloade gebieden wissen", Modifier.fillMaxWidth()) {
                    overlay.show { ConfirmModal("Gebieden wissen?", "Je kan ze later opnieuw downloaden.", "Wissen", overlay::close) { ui.clearOffline() } }
                }
            }
        }
        SectionTitle("Updates")
        UpdateCard(ui)
        SectionTitle("Over")
        GlassCard {
            Text("Famo Maps ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
            Detail("Je locatie en bewaarde plekken blijven op dit toestel. Zoeken stuurt je zoektekst en een afgeronde positie naar Transitous. Bij openbaar vervoer krijgt Transitous ook je vertrek en aankomst, en iRail de NMBS-stations uit je reis of rond de treinen die je bekijkt. Voor De Lijn, TEC, Nederland, SNCF en Rijsel haalt de app telkens het volledige live bestand op, zodat die niet zien welke rit je bekijkt. Met de treinlaag aan ziet Transitous ook welk stuk kaart je bekijkt. Tik je een zaak aan, dan krijgt Nominatim van OpenStreetMap haar naam en plek voor de openingsuren. Voor updates kijkt de app twee keer per dag op GitHub; die ziet enkel je IP-adres en je versie. Zijn er geen uren bekend, dan kan je ze laten opzoeken: je browser opent dan Qwant met de naam en straat van die zaak. Routes buiten je gedownloade streken worden berekend door brouter.de, dat dan vertrek en aankomst ziet. Autoroutes berekent de Valhalla-server van FOSSGIS. Spreek je een bestemming in, dan verwerkt de spraakdienst van je telefoon dat, meestal die van Google. Het live verkeer haalt de app op voor heel Vlaanderen of Nederland, en in Duitsland per snelweg, dus daar ziet niemand je route.")
            FormButton("Bronnen en licenties", Modifier.fillMaxWidth()) { overlay.show { SourcesModal(overlay::close) } }
        }
    }
}

/** Genoeg voor ongeveer heel België in één keer. */
private const val MAX_TILES = 45_000
private const val AVERAGE_BYTES = 22_000L
/** Overzichtstegels en lettertypes, nodig voor elk gebied. */
private const val OVERVIEW_BYTES = 6_000_000L

@Composable
private fun SourcesModal(onClose: () -> Unit) {
    val uri = LocalUriHandler.current
    LiquidModal("Bronnen", onClose, dismiss = "Sluiten") {
        listOf(
            Triple("OpenStreetMap", "Kaartgegevens, fietsknooppunten, lijnen en haltes, © de bijdragers, ODbL", "https://www.openstreetmap.org/copyright"),
            Triple("Nominatim", "Openingsuren en contactgegevens van zaken uit OpenStreetMap, ODbL", "https://operations.osmfoundation.org/policies/nominatim/"),
            Triple("OpenFreeMap en OpenMapTiles", "Kaarttegels", "https://openfreemap.org"),
            Triple("MapTiler en OSM Bright", "Kleuren van de kaart, CC BY 4.0", "https://github.com/openmaptiles/osm-bright-gl-style"),
            Triple("BRouter", "Fiets- en wandelroutes, MIT", "https://brouter.de"),
            Triple("Valhalla en FOSSGIS", "Autoroutes, MIT", "https://valhalla.openstreetmap.de"),
            Triple("Vlaams Verkeerscentrum en Agentschap Wegen en Verkeer", "Live meldingen en gemeten snelheden, open data", "https://www.verkeerscentrum.be"),
            Triple("NDW en Rijkswaterstaat", "Live meldingen en gemeten snelheden in Nederland, open data", "https://opendata.ndw.nu"),
            Triple("Autobahn GmbH", "Live files op de Duitse snelwegen", "https://www.autobahn.de"),
            Triple("Terrain Tiles", "Hoogtegegevens: Mapzen, SRTM, EU-DEM en andere", "https://github.com/tilezen/joerd/blob/master/docs/attribution.md"),
            Triple("Digitaal Vlaanderen", "Luchtfoto's Vlaanderen en Brussel", "https://www.vlaanderen.be/digitaal-vlaanderen"),
            Triple("Service public de Wallonie", "Luchtfoto's Wallonië", "https://geoportail.wallonie.be"),
            Triple("PDOK", "Luchtfoto's Nederland, CC BY 4.0", "https://www.pdok.nl"),
            Triple("IGN Géoplateforme", "Luchtfoto's Frankrijk", "https://geoservices.ign.fr"),
            Triple("Sentinel-2 cloudless", "EOX, bevat gewijzigde Copernicus Sentinel-gegevens 2020, CC BY-NC-SA 4.0", "https://s2maps.eu"),
            Triple("GoVolta", "Ingebouwde dienstregeling, voor als er geen internet is", GoVolta.PAGE),
            Triple("OpenOV en ilévia, SNCF via transport.data.gouv.fr", "Live vertraging in Nederland en Frankrijk (SNCF: ODbL)", "https://transport.data.gouv.fr/datasets/horaires-sncf"),
            Triple("Belgian Mobility", "Live vertraging van De Lijn en TEC", "https://data.belgianmobility.io"),
            Triple("Flibco en De Decker-Van Riet", "Dienstregeling van Flibco (open gegevens via transportdata.be) en van de Airport Express Antwerpen-Zaventem", "https://transportdata.be/dataset/planning-travel-flibco-time-table"),
            Triple("DeWaterbus en Agentschap MDK", "Dienstregeling van de waterbus en het Sint-Annaveer", "https://dewaterbus.be/pages/dienstregeling"),
            Triple("Velo Antwerpen", "Live aantal fietsen en vrije plaatsen, CC BY 4.0", "https://www.velo-antwerpen.be/nl"),
            Triple("JCDecaux", "Live aantal fietsen en vrije plaatsen van Villo! en vel'OH!, Licence Ouverte. De andere deelfietsen komen via Transitous", "https://developer.jcdecaux.com"),
            Triple("iRail", "Sporen en live vertraging van NMBS-treinen", "https://irail.be"),
            Triple("Transitous", "Openbaar vervoer, en zoeken naar plaatsen en haltes. Alle vervoerders staan op deze pagina", "https://transitous.org/sources/"),
            Triple("MapLibre Native", "Kaartweergave, BSD", "https://maplibre.org"),
            Triple("AndroidLiquidGlass", "Glaseffect door Kyant, Apache 2.0", "https://github.com/Kyant0/AndroidLiquidGlass")
        ).forEach { (name, what, link) ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { uri.openUri(link) }.padding(vertical = 4.dp)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                Detail(what)
            }
        }
    }
}
