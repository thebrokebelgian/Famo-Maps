package be.thebrokebelgian.famomaps

import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay

private val dayName = DateTimeFormatter.ofPattern("EEE d MMM", Locale.forLanguageTag("nl-BE"))
fun day(d: LocalDate): String = when (d) { LocalDate.now() -> "Vandaag"; LocalDate.now().plusDays(1) -> "Morgen"; else -> d.format(dayName) }
fun name(h: Halt, ui: Ui): String = when (h.name) { "START" -> ui.plan?.from?.name ?: HERE; "END" -> ui.plan?.to?.name ?: Nav.state?.target?.name ?: "Bestemming"; else -> h.name }
val late: Color @Composable get() = MaterialTheme.colorScheme.error

/** "18:39 tot 08:00 (+1)" als je de volgende dag aankomt. */
private fun hours(j: Journey): String {
    val days = java.time.temporal.ChronoUnit.DAYS.between(j.start.local().toLocalDate(), j.end.local().toLocalDate())
    return "${j.start.clock()} tot ${j.end.clock()}" + if (days > 0) " (+$days)" else ""
}

/** Halte of station: daar kan je vertrektijden opvragen. */
fun isStop(p: Place) = listOf("Station", "Halte", "Tramhalte", "Bushalte").any { p.detail.startsWith(it) }

@Composable
fun TransitBar(ui: Ui, plan: Plan) {
    val overlay = LocalOverlay.current
    val c = ui.choice
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip(Glyph.CLOCK, plan.time?.local()?.let { (if (plan.arrive) "Aankomst " else "") + (if (it.toLocalDate() == LocalDate.now()) "" else day(it.toLocalDate()).lowercase() + " ") + plan.time.clock() } ?: "Vertrek nu", Modifier.weight(1f)) {
            overlay.show { TimeModal(plan.time, plan.arrive, overlay::close) { t, arrive -> overlay.close(); ui.at(t, arrive) } }
        }
        Chip(if (c.bike) Glyph.BIKE else Glyph.GEAR, if (c.skip.isNotEmpty()) "Zonder " + TransitChoice.MODES.keys.filter { it in c.skip }.joinToString(", ") { it.label.lowercase() } else if (c.bike) "Met de fiets" else "Voorkeuren", Modifier.weight(1f)) { overlay.show { PreferModal(ui, overlay::close) } }
    }
}

@Composable
private fun Chip(glyph: Glyph, text: String, modifier: Modifier, onClick: () -> Unit) {
    Row(modifier.field().clickable(role = Role.Button, onClick = onClick).heightIn(min = 44.dp).padding(horizontal = 10.dp), Arrangement.Center, Alignment.CenterVertically) {
        Icon(glyph, 18.dp); Spacer(Modifier.width(7.dp)); Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun JourneyList(ui: Ui, plan: Plan) {
    Column(Modifier.heightIn(max = 330.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (plan.earlier != null) More("Vroeger", plan.busy) { ui.moreJourneys(false) }
        plan.journeys.forEachIndexed { i, j -> JourneyRow(j, i == plan.journey) { ui.pick(i) } }
        if (plan.later != null) More("Later", plan.busy) { ui.moreJourneys(true) }
    }
}

@Composable
private fun More(text: String, busy: Boolean, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().clip(CircleShape).clickable(enabled = !busy, role = Role.Button, onClick = onClick).heightIn(min = 40.dp), contentAlignment = Alignment.Center) {
        Text(if (busy) "Zoeken" else text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun JourneyRow(j: Journey, on: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(22.dp)
    val first = j.rides.firstOrNull()
    Column(Modifier.fillMaxWidth().clip(shape).background(if (on) scheme.primary.copy(alpha = .18f) else Color.White.copy(alpha = if (isDark) .06f else .40f))
        .border(1.dp, if (on) scheme.primary.copy(alpha = .75f) else scheme.onSurface.copy(alpha = .16f), shape).selectable(on, role = Role.RadioButton, onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(hours(j), style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, fontWeight = FontWeight.SemiBold))
            val delay = first?.from?.delay ?: 0
            Text(when {
                j.cancelled -> "Rijdt niet"
                j.missed != null -> "Overstap mislukt"
                delay >= 1 -> "+$delay min"
                j.transfers == 0 -> "rechtstreeks"
                else -> "${j.transfers} overstap${if (j.transfers > 1) "pen" else ""}"
            }, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = if (j.cancelled || j.missed != null || delay >= 1) late else scheme.onSurfaceVariant, maxLines = 1)
            Text(span(j.minutes), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            // Bij veel overstappen tonen we enkel de ritten; anders wordt elk blokje te smal om te lezen.
            val shown = j.legs.filter { !it.ride.onFoot || it.minutes >= 2 }.let { all -> if (all.size > 5) all.filter { !it.ride.onFoot } else all }
            // Ritten krijgen breedte volgens duur, met een minimum; stappen en fietsen hebben altijd dezelfde breedte.
            shown.forEach { l -> LegChip(l, shown.size > 4 && !l.ride.onFoot, if (l.ride.onFoot) Modifier.width(if (l.minutes > 9) 50.dp else 44.dp) else Modifier.weight(maxOf(l.minutes.toFloat(), j.minutes * .16f, 1f))) }
        }
        j.rides.filter { it.ride == Ride.TRAIN && it.number != null }.takeIf { it.isNotEmpty() }?.let { t -> Detail("Trein " + t.joinToString(", dan ") { it.title }) }
    }
}

@Composable
private fun LegChip(l: Leg, tight: Boolean, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val back = if (l.ride.onFoot) scheme.onSurface.copy(alpha = .12f) else Color(0xFF000000 or l.color.toLong())
    val ink = if (l.ride.onFoot) scheme.onSurface else if (darkInk(l.color)) Famo.Night else Color.White
    Row(modifier.height(28.dp).clip(CircleShape).background(back).padding(horizontal = 4.dp), Arrangement.Center, Alignment.CenterVertically) {
        if (!tight) { Icon(l.ride.glyph, 15.dp, ink, 2f); Spacer(Modifier.width(3.dp)) }
        Text(if (l.ride.onFoot) "${l.minutes}" else short(l), fontSize = 12.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, color = ink, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
    }
}

/** In de balk is enkel plaats voor "IC" of "ICE"; de treinnummers staan eronder. */
private fun short(l: Leg) = if (l.ride == Ride.TRAIN) l.line.substringBefore(" ").ifBlank { l.line } else l.line

@Composable
fun LineBadge(ride: Ride, line: String, color: Int) {
    val ink = if (darkInk(color)) Famo.Night else Color.White
    Row(Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xFF000000 or color.toLong())).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Icon(ride.glyph, 15.dp, ink, 2f); Text(line, style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1)
    }
}

/** Loopt enkel zolang het scherm te zien is, zodat we op de achtergrond niets blijven opvragen. */
@Composable
fun WhileVisible(key: Any, work: suspend () -> Unit) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(key, owner) { owner.repeatOnLifecycle(Lifecycle.State.STARTED) { work() } }
}

/** De hele reis onder elkaar, met perrons en vertragingen. Ververst zichzelf elke minuut. */
@Composable
fun JourneyModal(ui: Ui, onClose: () -> Unit, onStart: (() -> Unit)? = null) {
    val j = ui.journey
    WhileVisible(Unit) { while (true) { delay(60_000); ui.refreshJourney() } }
    val close = { ui.closeJourney(); onClose() }
    if (j == null) { LaunchedEffect(Unit) { onClose() }; return }
    LiquidModal(hours(j), close, if (onStart != null) "Start" else null, { onClose(); onStart?.invoke() }, dismiss = "Sluiten") {
        Detail(listOfNotNull(span(j.minutes), if (j.transfers == 0) "rechtstreeks" else "${j.transfers} overstap${if (j.transfers > 1) "pen" else ""}",
            if (j.live) "live vertragingen" else "volgens dienstregeling").joinToString(", "))
        j.missed?.let { Warning("De overstap op ${it.line} lukt door de vertraging waarschijnlijk niet meer. Zoek een latere reis.") }
        if (j.cancelled) Warning("Een deel van deze reis rijdt niet. Zoek een andere reis.")
        Column {
            j.legs.forEachIndexed { i, l -> LegBlock(ui, l, i == 0, i == j.legs.lastIndex) }
        }
        j.rides.mapNotNull { it.company }.distinct().takeIf { it.isNotEmpty() }?.let { Detail("Met ${it.joinToString(", ")}." + if (j.id.startsWith("boot")) "" else " Gegevens via Transitous.") }
        if (Coaches.own(j.id)) j.rides.mapNotNull { ui.coaches.note(it.line) }.forEach { Detail(it + if (j.transfers > 0) " De aansluiting op de autocar is niet gewaarborgd: neem wat speling." else "") }
        if (j.id.startsWith("boot")) j.rides.forEach { Detail(Boats.note(it.line, j.start.local().toLocalDate()) + " De wandeltijd is een schatting.") }
        TimetableLinks(j.rides.filter { !it.live }.mapNotNull { it.company }.distinct())
    }
}

/** Laat "Antwerpen-Berchem" na het streepje afbreken in plaats van midden in een woord. */
fun soft(name: String): String = name.replace("-", "-\u200B")

@Composable
fun Warning(text: String) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.error.copy(alpha = .14f)).padding(horizontal = 14.dp, vertical = 10.dp)) { Text(text, style = MaterialTheme.typography.bodyMedium) }
}

@Composable
private fun LegBlock(ui: Ui, l: Leg, first: Boolean, last: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val tint = if (l.ride.onFoot) scheme.onSurfaceVariant.copy(alpha = .6f) else Color(0xFF000000 or l.color.toLong())
    var open by remember(l.trip) { mutableStateOf(false) }
    var notes by remember(l.trip) { mutableStateOf(false) }
    // Stap je over, dan staat de halte waar je uitstapte er al.
    if (first || !l.ride.onFoot) StopLine(l.from, name(l.from, ui), tint, l.ride, top = false, bottom = true)
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Spacer(Modifier.width(TIME_WIDTH))
        Rail(tint, l.ride.onFoot, top = true, bottom = true, dot = false)
        Column(Modifier.weight(1f).padding(start = 10.dp, top = 6.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (l.ride.onFoot) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(l.ride.glyph, 18.dp, scheme.onSurfaceVariant)
                    Text("${l.minutes} min ${if (l.ride == Ride.BIKE) "fietsen" else if (l.from.name == l.to.name) "om over te stappen" else "stappen"}${if (l.metres >= 50) ", ${distance(l.metres)}" else ""}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                    if (l.metres >= 150 && Nav.state == null) Text("Navigeer", Modifier.clip(CircleShape).background(scheme.primary.copy(alpha = .16f)).clickable(role = Role.Button) { ui.guideTo(l) }.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge, color = scheme.primary)
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LineBadge(l.ride, l.title, l.color)
                    if (l.cancelled) Text("Rijdt niet", style = MaterialTheme.typography.labelLarge, color = late) else if (l.live) Text(if (l.from.delay >= 1) "+${l.from.delay} min" else "op tijd", style = MaterialTheme.typography.labelLarge, color = if (l.from.delay >= 1) late else scheme.primary)
                }
                if (l.towards != null) Text("Richting ${l.towards}", style = MaterialTheme.typography.bodyMedium)
                val count = l.stops.size
                if (count > 0) {
                    Text(if (open) "Tussenhaltes verbergen" else "$count tussenhalte${if (count > 1) "s" else ""}, ${span(l.minutes)}", Modifier.clip(CircleShape).clickable(role = Role.Button) { open = !open }.padding(vertical = 6.dp), style = MaterialTheme.typography.labelLarge, color = scheme.primary)
                    if (open) l.stops.forEach { s -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Detail(s.time?.clock() ?: ""); Text(s.name, style = MaterialTheme.typography.bodySmall, textDecoration = if (s.skipped) TextDecoration.LineThrough else null) } }
                } else Detail(span(l.minutes))
                if (l.alerts.isNotEmpty()) {
                    // Sommige vervoerders hangen elke melding aan elke lijn; daarom staan ze dicht tot je ze opent.
                    Text(if (notes) "Meldingen verbergen" else "${l.alerts.size} melding${if (l.alerts.size > 1) "en" else ""} van ${l.company ?: "de vervoerder"}", Modifier.clip(CircleShape).clickable(role = Role.Button) { notes = !notes }.padding(vertical = 4.dp), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                    if (notes) l.alerts.take(6).forEach { Detail(it) }
                }
            }
        }
    }
    if (!l.ride.onFoot || last) StopLine(l.to, name(l.to, ui), tint, l.ride, top = true, bottom = false)
    if (l.ride == Ride.TRAIN && !l.to.skipped) remember(l.to.track, ui.exits) { ui.exits.side(l.path, l.to.at, l.to.track) }?.let { ExitNote(it, Modifier.padding(start = TIME_WIDTH + 26.dp, bottom = 8.dp)) }
}

/** Aan welke kant van de trein de deuren opengaan. */
@Composable
fun ExitNote(side: ExitSide, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (side != ExitSide.BOTH) Icon(if (side == ExitSide.LEFT) Glyph.LEFT else Glyph.RIGHT, 18.dp, MaterialTheme.colorScheme.primary)
        Text(if (side == ExitSide.BOTH) "Uitstappen kan aan beide kanten" else "${side.words.replaceFirstChar { it.uppercase() }} uitstappen, in de rijrichting", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

private val TIME_WIDTH = 50.dp

@Composable
private fun StopLine(h: Halt, name: String, tint: Color, ride: Ride, top: Boolean, bottom: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).heightIn(min = 34.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(TIME_WIDTH)) {
            Text(h.time?.clock() ?: "", style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp), color = if (h.delay >= 1) late else scheme.onSurface)
            if (h.delay >= 1) Text(h.planned!!.clock(), style = MaterialTheme.typography.labelSmall.copy(textDecoration = TextDecoration.LineThrough), color = scheme.onSurfaceVariant)
        }
        Rail(tint, ride.onFoot, top, bottom, dot = true)
        Text(soft(name), Modifier.weight(1f).padding(start = 10.dp, top = 4.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, lineHeight = 20.sp), textDecoration = if (h.skipped) TextDecoration.LineThrough else null)
        if (h.track != null && !ride.onFoot) Text("${ride.stand} ${h.track}", Modifier.clip(RoundedCornerShape(9.dp)).background(if (h.trackChanged) scheme.error.copy(alpha = .18f) else scheme.onSurface.copy(alpha = .10f)).padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium, color = if (h.trackChanged) late else scheme.onSurface, maxLines = 1)
    }
}

/** Verticale lijn van de tijdlijn, gestippeld voor stappen en fietsen. */
@Composable
fun Rail(tint: Color, dotted: Boolean, top: Boolean, bottom: Boolean, dot: Boolean) {
    val ink = MaterialTheme.colorScheme.onSurface
    val fill = if (isDark) Color(0xFF1E2226) else Color.White
    Box(Modifier.width(16.dp).fillMaxHeight().drawBehind {
        val x = size.width / 2; val mid = size.height / 2
        val effect = if (dotted) PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 5.dp.toPx())) else null
        val width = (if (dotted) 3 else 5).dp.toPx()
        if (top) drawLine(tint, Offset(x, 0f), Offset(x, if (dot) mid else size.height), width, pathEffect = effect)
        if (bottom) drawLine(tint, Offset(x, if (dot) mid else 0f), Offset(x, size.height), width, pathEffect = effect)
        if (dot) { drawCircle(ink, 6.dp.toPx(), Offset(x, mid)); drawCircle(fill, 3.6.dp.toPx(), Offset(x, mid)) }
    })
}

@Composable
private fun TimeModal(now: Instant?, arrive: Boolean, onClose: () -> Unit, onPick: (Instant?, Boolean) -> Unit) {
    var time by remember { mutableStateOf((now?.local() ?: LocalDateTime.now()).let { it.withMinute(it.minute / 5 * 5).withSecond(0).withNano(0) }) }
    var kind by remember { mutableStateOf(if (now == null) "Nu" else if (arrive) "Aankomst" else "Vertrek") }
    fun set(t: LocalDateTime) { if (!t.toLocalDate().isBefore(LocalDate.now())) { time = t; if (kind == "Nu") kind = "Vertrek" } }
    LiquidModal("Wanneer?", onClose, "Zoeken", { onPick(if (kind == "Nu") null else time.atZone(ZoneId.systemDefault()).toInstant(), kind == "Aankomst") }) {
        Choice(listOf("Nu", "Vertrek", "Aankomst"), kind) { kind = it }
        Stepper(day(time.toLocalDate()), "dag", { set(time.minusDays(1)) }, { set(time.plusDays(1)) })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Stepper("%02d u".format(time.hour), "uur", { set(time.minusHours(1)) }, { set(time.plusHours(1)) }, Modifier.weight(1f))
            Stepper("%02d min".format(time.minute), "vijf minuten", { set(time.minusMinutes(5)) }, { set(time.plusMinutes(5)) }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun Stepper(text: String, unit: String, onLess: () -> Unit, onMore: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().field(), verticalAlignment = Alignment.CenterVertically) {
        Tap(Glyph.BACK, "Een $unit vroeger", onLess)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, maxLines = 1)
        Tap(Glyph.NEXT, "Een $unit later", onMore)
    }
}

@Composable
private fun PreferModal(ui: Ui, onClose: () -> Unit) {
    // Pas zoeken als het venster dichtgaat, niet bij elke tik.
    var c by remember { mutableStateOf(ui.choice) }
    val done = { onClose(); ui.prefer(c) }
    LiquidModal("Voorkeuren", done, dismiss = "Klaar") {
        ToggleRow("Met de fiets naar de halte", c.bike, "Je laat hem daar staan", framed = false) { c = c.copy(bike = it) }
        Text("Uitsluiten", style = MaterialTheme.typography.bodyLarge)
        TransitChoice.MODES.keys.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { r ->
                    val off = r in c.skip
                    // Alles uitsluiten laat niets over om mee te reizen: het laatste blijft.
                    val last = !off && c.skip.size == TransitChoice.MODES.size - 1
                    Row(Modifier.weight(1f).field().then(if (off) Modifier.background(MaterialTheme.colorScheme.error.copy(alpha = .16f)) else Modifier)
                        .toggleable(off, enabled = !last, role = Role.Checkbox) { c = c.copy(skip = if (off) c.skip - r else c.skip + r) }.heightIn(min = 48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(if (off) Glyph.CLOSE else r.glyph, 20.dp, if (off) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        Text(r.label, style = MaterialTheme.typography.labelLarge.copy(textDecoration = if (off) TextDecoration.LineThrough else null), maxLines = 1)
                    }
                }
            }
        }
        Detail("Autocar is Flixbus, BlaBlaCar Bus, Flibco, de Airport Express en dergelijke.")
        Text("Extra tijd om over te stappen", style = MaterialTheme.typography.bodyLarge)
        Choice(listOf("Geen", "5 min", "10 min"), when (c.slack) { 0 -> "Geen"; 5 -> "5 min"; else -> "10 min" }) { c = c.copy(slack = when (it) { "Geen" -> 0; "5 min" -> 5; else -> 10 }) }
    }
}

/** Vertrektijden aan een halte of station, elke halve minuut ververst. */
@Composable
fun DeparturesModal(ui: Ui, place: Place, onClose: () -> Unit) {
    val station = place.detail.startsWith("Station")
    // Aan een station wil je eerst de treinen zien; de bussen ervoor zitten achter "Alles".
    var only by remember { mutableStateOf(if (station) Ride.TRAIN else null) }
    var count by remember(only) { mutableStateOf(PAGE) }
    var list by remember(only) { mutableStateOf<List<Departure>?>(null) }
    var problem by remember(only) { mutableStateOf<String?>(null) }
    var kinds by remember { mutableStateOf(if (station) listOf(Ride.TRAIN) else emptyList()) }
    /** Hoeveel er gevraagd werd voor wat er nu staat; minder dan [count] is nog aan het laden. */
    var loaded by remember(only) { mutableStateOf(0) }
    WhileVisible(Triple(place, only, count)) {
        while (true) {
            try {
                val found = ui.departures(place, only, count)
                if (station && only == Ride.TRAIN && found.isEmpty()) only = null
                list = found; loaded = count; problem = null
                if (only == null) kinds = (kinds + found.map { it.ride }).distinct().sorted()
            } catch (e: IOException) { if (list == null) problem = e.message else loaded = count }
            delay(30_000)
        }
    }
    /** De rit die je aantikte; het bord blijft er klaar voor staan. */
    var trip by remember { mutableStateOf<Departure?>(null) }
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    trip?.let { d -> key(d.trip) { TripModal(ui, d, place.at, { trip = null }) { onClose(); ui.showTrip(it, density) } }; return }
    LiquidModal(place.name, onClose, dismiss = "Sluiten") {
        val all = list
        if (kinds.size > 1 || station) Choice((kinds.map { it.label } + "Alles").take(4), only?.label ?: "Alles") { t -> only = kinds.firstOrNull { it.label == t } }
        when {
            problem != null -> Text(problem!!, color = late)
            all == null -> Busy("Vertrektijden ophalen")
            all.isEmpty() -> {
                val coach = remember(place) { ui.coaches.at(place) }
                // Flibco geeft zijn uren per seizoen vrij. Daarna weten we het niet: dat is iets anders dan dat er niets rijdt.
                Text(if (coach.isEmpty()) "Hier vertrekt de komende uren niets." else "De uren voor deze dagen ken ik niet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                TimetableLinks(coach)
            }
            else -> {
                all.filter { it.trip?.startsWith("boot") == true }.map { it.line }.distinct().forEach { Detail(Boats.note(it, LocalDate.now())) }
                all.filter { it.trip?.let(Coaches::own) == true }.map { it.line }.distinct().forEach { l -> ui.coaches.note(l)?.let { Detail(it) } }
                // Bovenaan: onder een bord van veertig rijen zou je ze nooit zien.
                TimetableLinks(remember(all) { Sites.still(all) })
                var last = LocalDate.now()
                all.forEach { d ->
                    val on = d.halt.time!!.local().toLocalDate()
                    if (on > last) { last = on; Text(day(on).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleMedium) }
                    DepartureRow(d) { trip = d }
                }
                if (loaded < count) Busy("Latere vertrekken ophalen")
                else if (count < MOST && all.size >= count / 2) FormButton(if (only == Ride.TRAIN) "Latere treinen tonen" else "Latere vertrekken tonen", Modifier.fillMaxWidth()) { count += PAGE }
            }
        }
    }
}
private const val PAGE = 40
private const val MOST = 240

@Composable
private fun Busy(text: String) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp); Text(text) }

@Composable
private fun DepartureRow(d: Departure, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).then(if (d.trip != null) Modifier.clickable(onClickLabel = "Alle haltes tonen", role = Role.Button, onClick = onClick) else Modifier.semantics(mergeDescendants = true) {}).padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.width(46.dp)) {
            Text(d.halt.time!!.clock(), style = MaterialTheme.typography.titleMedium, color = if (d.halt.delay >= 1 || d.cancelled) late else scheme.onSurface, textDecoration = if (d.cancelled) TextDecoration.LineThrough else null)
            Text(if (d.cancelled) "rijdt niet" else if (d.halt.delay >= 1) "+${d.halt.delay} min" else if (d.live) "op tijd" else "gepland", style = MaterialTheme.typography.labelSmall, color = if (d.halt.delay >= 1 || d.cancelled) late else if (d.live) scheme.primary else scheme.onSurfaceVariant)
        }
        LineBadge(d.ride, if (d.ride == Ride.TRAIN) d.line.substringBefore(" ") else if (d.line == Boats.FERRY) "Veer" else d.line, d.color)
        Column(Modifier.weight(1f)) {
            Text(d.towards, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (d.ride == Ride.TRAIN && d.number != null) Detail("Trein ${d.number}")
        }
        if (d.halt.track != null) Detail("${d.ride.stand} ${d.halt.track}")
        if (d.trip != null) Icon(Glyph.NEXT, 16.dp, scheme.onSurfaceVariant)
    }
}
