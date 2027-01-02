package be.thebrokebelgian.famomaps

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.delay
import org.json.JSONException

@Composable
fun TrainLegend() {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TrainKind.entries.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { k -> Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(12.dp).clip(CircleShape).background(Color(0xFF000000 or k.color.toLong()))); Detail(k.label, MaterialTheme.colorScheme.onSurface) } }
            }
        }
        Detail("Treinen in België, Nederland, Luxemburg, Frankrijk, Duitsland en omstreken. Heel ver uitgezoomd zie je alleen internationale treinen.")
    }
}

private fun plus(delay: Int) = if (delay >= 1) " (+$delay)" else ""

/** Wat de trein nu doet, in één zin. */
fun doing(t: Train, s: Spot?, now: Instant = Instant.now()): String {
    val first = t.stops.first()
    if (s == null) return if (now < t.start) "Vertrekt ${day(t.start.local().toLocalDate()).lowercase()} om ${t.start.clock()} in ${first.name}" else "Aangekomen in ${t.stops.last().name}"
    val next = t.stops[s.next]
    if (s.moving) return "Volgende halte: ${next.name} om ${next.arrival?.clock() ?: "?"}${plus(next.delay)}"
    val here = t.stops[if (s.next == t.stops.lastIndex && now >= t.end) s.next else s.next - 1]
    return if (now >= t.end) "Aangekomen in ${here.name}" else "Staat in ${here.name}, vertrekt om ${here.departure?.clock() ?: "?"}"
}

@Composable
fun TrainCard(ui: Ui, t: Train) {
    val overlay = LocalOverlay.current
    val spot = ui.tracker.spot
    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LineBadge(Ride.TRAIN, t.title, t.kind.color)
            Text((t.towards ?: t.stops.last().name).let { "naar $it" }, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button) { ui.tracker.choose(null, false) }.semantics { contentDescription = "Sluiten" }, contentAlignment = Alignment.Center) { Icon(Glyph.CLOSE, 20.dp) }
        }
        if (t.cancelled) Warning("Deze trein rijdt vandaag niet of niet volledig.")
        Text(doing(t, spot), style = MaterialTheme.typography.bodyMedium)
        Detail(listOfNotNull(spot?.takeIf { it.moving }?.let { "ongeveer ${it.speed / 5 * 5} km/u" }, if (t.live) "met live vertraging" else if (t.fixed) "ingebouwde dienstregeling" else "volgens dienstregeling", t.company).joinToString(", "))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FormButton("Haltes", Modifier.weight(1f)) { overlay.show { StopsModal(ui, overlay::close) } }
            FormButton(if (ui.tracker.chasing) "Loslaten" else "Volgen", Modifier.weight(1f), primary = !ui.tracker.chasing, enabled = spot != null) { ui.tracker.chase(!ui.tracker.chasing) }
        }
    }
}

@Composable
fun StopsModal(ui: Ui, onClose: () -> Unit) {
    val t = ui.tracker.chosen
    if (t == null) { LaunchedEffect(Unit) { onClose() }; return }
    val spot = ui.tracker.spot
    val tint = Color(0xFF000000 or t.kind.color.toLong())
    LiquidModal("${t.title} naar ${t.towards ?: t.stops.last().name}", onClose, dismiss = "Sluiten") {
        Detail(doing(t, spot))
        StopList(ui, t, spot, tint)
        FrenchNote(t)
        if (t.stops.any { it.track != null }) Detail("Links en rechts zijn gezien in de rijrichting, volgens OpenStreetMap. Zonder gekend spoor of perron staat er niets.")
        if (t.company == "GoVolta") {
            val links = LocalUriHandler.current
            Detail(if (t.fixed) "Tijden zoals GoVolta ze op 31 december 2026 publiceerde. Ze kunnen intussen gewijzigd zijn." else "Tijden en sporen van vandaag komen uit de open data van de Nederlandse spoorwegen, via Transitous.")
            Detail(if (t.live) "In Antwerpen en Gent komen spoor en vertraging van iRail. Voor Frankrijk en Duitsland rekenen we de laatst gekende vertraging door." else "Er is nu geen live vertraging bekend voor deze trein.")
            FormButton("Nakijken op govolta.nl", Modifier.fillMaxWidth()) { links.openUri(GoVolta.PAGE) }
        } else Detail("De plaats op de kaart is berekend uit de tijden en de vertraging, niet gemeten. " + if (t.live && t.stops.any { it.station != null }) "Vertraging en spoor komen live van de NMBS, via iRail." else if (t.live && Source.of(t.id, true) != null) "Vertraging komt live van de vervoerder zelf." else "Gegevens via Transitous.")
        if (!t.live && t.company != "GoVolta") TimetableLinks(listOfNotNull(t.company))
    }
}

/** Alle haltes onder elkaar, met tijd, spoor en uitstapkant. Met [here] staat de halte waar je bent vet, anders de volgende van de trein. */
@Composable
private fun StopList(ui: Ui, t: Train, spot: Spot?, tint: Color, ride: Ride = Ride.TRAIN, here: Point? = null) {
    val scheme = MaterialTheme.colorScheme
    val at = remember(t.id, here) { here?.let { p -> t.stops.indices.minByOrNull { Geo.metres(t.stops[it].at, p) } } }
    Column {
        t.stops.forEachIndexed { i, s ->
            // Voorbij: de volgende halte ligt verder, of de trein is er al vertrokken.
            val gone = if (spot != null) i < spot.next && (spot.moving || i < spot.next - 1) else Instant.now() > t.end
            val ink = if (gone) scheme.onSurfaceVariant.copy(alpha = .65f) else scheme.onSurface
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.width(56.dp).padding(vertical = 4.dp)) {
                    val times = listOfNotNull(s.arrival?.clock(), s.departure?.clock()).distinct()
                    times.forEach { Text(it, style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp, lineHeight = 18.sp), color = if (s.delay >= 1 && !gone) late else ink) }
                }
                Rail(if (gone) tint.copy(alpha = .4f) else tint, false, i > 0, i < t.stops.lastIndex, dot = true)
                Text(soft(s.name), Modifier.weight(1f).padding(start = 10.dp), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = if (if (here != null) i == at else spot != null && i == spot.next) FontWeight.SemiBold else FontWeight.Normal), color = ink,
                    textDecoration = if (s.skipped) TextDecoration.LineThrough else null)
                val exit = if (i == 0 || ride != Ride.TRAIN) null else remember(s.track, ui.exits) { ui.exits.side(t.path, s.at, s.track) }
                Column(Modifier.padding(start = 8.dp), horizontalAlignment = Alignment.End) {
                    Detail(listOfNotNull("+${s.delay}".takeIf { s.delay >= 1 }, s.track?.let { "${ride.stand} $it" } ?: "spoor ?".takeIf { ride == Ride.TRAIN && !gone }).joinToString(", "))
                    if (exit != null) Text(if (exit == ExitSide.BOTH) "beide kanten" else "${exit.words} uitstappen", style = MaterialTheme.typography.labelMedium, color = if (gone) scheme.onSurfaceVariant.copy(alpha = .65f) else scheme.primary)
                }
            }
        }
    }
}

/** Waarom een Frans spoor ontbreekt, zolang de trein er nog moet komen. */
@Composable
private fun FrenchNote(t: Train) {
    val now = Instant.now()
    if (t.stops.any { it.french && it.track == null && (it.departure ?: it.arrival)?.isAfter(now) == true }) Detail("De SNCF maakt sporen pas laat bekend, meestal in het laatste anderhalf uur, en niet voor elk station. Dit scherm vult ze vanzelf aan.")
}

/** De hele rit achter een rij van het vertrekbord. */
@Composable
fun TripModal(ui: Ui, d: Departure, here: Point, onBack: () -> Unit, onMap: (Train) -> Unit) {
    var t by remember { mutableStateOf<Train?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    WhileVisible(Unit) { while (true) { try { val fresh = ui.trip(d); if (t == null) t = fresh; t = if (d.ride == Ride.TRAIN) ui.tracks(fresh) else fresh; problem = null } catch (e: IOException) { if (t == null) problem = e.message }; delay(60_000) } }
    val train = t
    androidx.activity.compose.BackHandler(onBack = onBack)
    LiquidModal("${d.title} naar ${d.towards.ifEmpty { train?.stops?.last()?.name ?: "?" }}", onBack, if (d.ride == Ride.TRAIN) "Op de kaart" else null, { train?.let(onMap) }, enabled = train != null, dismiss = "Terug") {
        when {
            train != null -> {
                if (train.cancelled || d.cancelled) Warning("Deze rit gaat niet of niet volledig door.")
                Detail(doing(train, train.spot(Instant.now())))
                StopList(ui, train, train.spot(Instant.now()), Color(0xFF000000 or d.color.toLong()), d.ride, here)
                if (d.ride == Ride.TRAIN) FrenchNote(train)
                if (Coaches.own(train.id)) ui.coaches.note(d.line)?.let { Detail(it) }
                if (train.id.startsWith("boot")) Detail(Boats.note(d.line, java.time.LocalDate.now()))
                if (d.ride == Ride.TRAIN && train.stops.any { it.track != null }) Detail("Links en rechts zijn gezien in de rijrichting, volgens OpenStreetMap.")
                if (!train.live && !d.live) TimetableLinks(listOfNotNull(train.company ?: d.company))
            }
            problem != null -> Text(problem!!, color = late)
            else -> Busy("Haltes ophalen")
        }
    }
}

/** Trein zoeken op nummer, met European Sleeper en GoVolta meteen bij de hand. */
@Composable
fun TrainsModal(ui: Ui, onClose: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Train>?>(null) }
    var special by remember { mutableStateOf<Pair<List<Train>?, List<Train>>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val focus = LocalFocusManager.current
    val scheme = MaterialTheme.colorScheme
    LaunchedEffect(Unit) { special = ui.tracker.special() }
    LaunchedEffect(text) {
        found = null; problem = null
        if (text.count { it.isLetterOrDigit() } < 2) return@LaunchedEffect
        delay(600)
        try { found = ui.tracker.find(text) } catch (e: IOException) { problem = e.message } catch (_: JSONException) { problem = "De treinen konden niet gelezen worden." }
    }
    val pick = { t: Train -> focus.clearFocus(); onClose(); ui.select(null); ui.tracker.choose(t, true) }
    LiquidModal("Trein zoeken", onClose, dismiss = "Sluiten") {
        Row(Modifier.fillMaxWidth().field().heightIn(min = 50.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Glyph.SEARCH, 20.dp)
            BasicTextField(text, { text = it }, Modifier.weight(1f).semantics { contentDescription = "Treinnummer" }, singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface), cursorBrush = SolidColor(scheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions { focus.clearFocus() },
                decorationBox = { field -> Box { if (text.isEmpty()) Text("Nummer, zoals IC 1819", style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant); field() } })
        }
        val list = found
        when {
            text.count { it.isLetterOrDigit() } >= 2 -> when {
                problem != null -> Text(problem!!, color = scheme.error)
                list == null -> Busy("Zoeken")
                list.isEmpty() -> Detail("Geen rijdende trein gevonden. Je vindt hier alleen treinen die nu onderweg zijn.")
                else -> { list.take(25).forEach { TrainRow(it, pick) }; if (list.size > 25) Detail("En nog ${list.size - 25}. Typ meer cijfers.") }
            }
            else -> {
                val s = special
                Text("European Sleeper", style = MaterialTheme.typography.titleMedium)
                when {
                    s == null -> Busy("Kijken wat er rijdt")
                    s.first == null -> Detail("Lukt niet zonder internet.")
                    s.first!!.isEmpty() -> Detail("Nu niet onderweg. Ze rijden vooral 's avonds en 's nachts.")
                    else -> s.first!!.forEach { TrainRow(it, pick) }
                }
                Text("GoVolta", style = MaterialTheme.typography.titleMedium)
                if (s != null) if (s.second.isEmpty()) Detail("Geen dienstregeling gekend voor de komende weken. Kijk op govolta.nl.") else s.second.forEach { TrainRow(it, pick) }
            }
        }
    }
}

@Composable
private fun Busy(text: String) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.5.dp); Text(text) }

@Composable
private fun TrainRow(t: Train, onPick: (Train) -> Unit) {
    val now = Instant.now()
    val s = t.spot(now)
    Row(Modifier.fillMaxWidth().field().clickable(role = Role.Button) { onPick(t) }.heightIn(min = 54.dp).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        LineBadge(Ride.TRAIN, t.title, t.kind.color)
        Column(Modifier.weight(1f)) {
            // Uit de kaartlijst kennen we enkel het huidige stuk; de bestemming volgt zodra je de trein kiest.
            Text(if (t.towards != null) "naar ${t.towards}" else "bij ${t.stops[s?.next ?: 0].name}", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (s == null) Detail("${day(t.start.local().toLocalDate())} om ${t.start.clock()}, ${t.stops.first().name}") else if (t.towards != null) Detail(doing(t, s, now))
        }
        val late = s?.let { t.stops[it.next].delay } ?: 0
        if (late >= 1) Text("+$late", style = MaterialTheme.typography.labelLarge, color = scheme().error)
    }
}
@Composable private fun scheme() = MaterialTheme.colorScheme
