package be.thebrokebelgian.famomaps

import android.app.Activity
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay

/** Zo lang duurt het nog, zoals je het op een bord leest: "nu", "4 min", "1 u 05". */
fun until(now: Instant, time: Instant): String = Duration.between(now, time).seconds.let { s -> if (s < 30) "nu" else span(((s + 30) / 60).toInt()) }

/** Begeleiding door een hele reis met het openbaar vervoer: één stap groot bovenaan, het vervolg onderaan, en alles samen op de kaart. */
@Composable
fun BoxScope.TripChrome(ui: Ui, state: NavState, trip: Trip) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val scheme = MaterialTheme.colorScheme
    val overlay = LocalOverlay.current
    val arrived = state.progress?.arrived == true
    val walking = trip.phase == Phase.WALK
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(Unit) { while (true) { now = Instant.now(); delay(5_000) } }
    LaunchedEffect(state.at, state.bearing, state.route, isDark, ui.base) { ui.control.guide(state, density) }
    LaunchedEffect(trip.journey, trip.leg, trip.phase, state.route, state.progress?.along?.div(if (walking) 4 else 40)?.toInt()) { ui.control.showTrip(trip, state.route.takeIf { walking }, state.progress?.along ?: 0.0) }
    val near = if (trip.phase == Phase.WAIT) 16.4 else null
    LaunchedEffect(trip.leg, trip.phase) { ui.control.recentre(state.route.flavour.travel, density, near) }
    DisposableEffect(Unit) {
        val window = (context as? Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (walking || arrived) TurnCard(state, if (arrived) state.target.name else name(trip.now.to, ui)) else RideCard(ui, trip, now)
        trip.trouble?.takeIf { !arrived }?.let { TroubleCard(it, state.searching) }
        if (Nav.voice && Speaker.state is Flemish.Missing) MissingVoice()
        val pill = RoundedCornerShape(26.dp)
        Column(Modifier.align(Alignment.End).width(52.dp).clip(pill).glass(26.dp).edge(pill).padding(vertical = 3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Tap(Glyph.LAYERS, "Kaartlagen") { overlay.show { LayersSheet(ui, overlay::close) } }
            Tap(if (Nav.voice) Glyph.SOUND else Glyph.MUTE, if (Nav.voice) "Stem uitzetten" else "Stem aanzetten") { ui.speak(!Nav.voice) }
            TurnButton(ui.control)
            SideButton(Glyph.LOCATE, "Centreren op mijn locatie", ui.control.centred) { ui.control.recentre(state.route.flavour.travel, density, near) }
        }
    }

    val card = RoundedCornerShape(34.dp)
    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 10.dp).clip(card).glass(34.dp, Material.MODAL).edge(card).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Steps(trip, arrived)
        if (!arrived) Next(ui, trip, now)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                Text("Aankomst", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                Text(trip.journey.end.clock() + if (arrived) "" else ", nog ${until(now, trip.journey.end)}", style = MaterialTheme.typography.titleMedium, maxLines = 1)
            }
            Tap(Glyph.BACK, "Vorige stap") { Nav.skip(-1) }
            Box(Modifier.size(52.dp).clip(CircleShape).border(1.dp, scheme.onSurface.copy(alpha = .20f), CircleShape).clickable(role = Role.Button) { ui.stopNavigation() }.semantics { contentDescription = "Navigatie stoppen" },
                contentAlignment = Alignment.Center) { Icon(Glyph.CLOSE, 22.dp, scheme.error, 2.2f) }
        }
        if (!arrived) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FormButton("Hele reis", Modifier.weight(1f)) { ui.openJourney(trip.journey); overlay.show { JourneyModal(ui, overlay::close) } }
            // De app merkt dit zelf; de knop is er voor als ze het mis heeft.
            FormButton(when (trip.phase) { Phase.WALK -> "Ik ben er"; Phase.WAIT -> "Ik zit erop"; Phase.RIDE -> "Uitgestapt" }, Modifier.weight(1f)) { Nav.skip(1) }
        }
    }
}

/** Wachten op een rit, of meerijden. */
@Composable
private fun RideCard(ui: Ui, trip: Trip, now: Instant) {
    val scheme = MaterialTheme.colorScheme
    val l = trip.now
    val tint = Color(0xFF000000 or l.color.toLong())
    val shape = RoundedCornerShape(30.dp)
    val waiting = trip.phase == Phase.WAIT
    Column(Modifier.fillMaxWidth().clip(shape).glass(30.dp, Material.MODAL).edge(shape).padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(64.dp).clip(RoundedCornerShape(22.dp)).background(tint), contentAlignment = Alignment.Center) { Icon(l.ride.glyph, 36.dp, if (darkInk(l.color)) Famo.Night else Color.White, 2.2f) }
            Column(Modifier.weight(1f)) {
                if (waiting) Big(until(now, l.from.time!!).let { if (it == "nu") "Vertrekt nu" else "Over $it" }, l.towards?.let { "Richting $it" } ?: name(l.to, ui))
                else Big(if (trip.stopsLeft <= 1) "Volgende halte" else "Nog ${trip.stopsLeft} haltes", "Uitstappen in ${name(l.to, ui)}")
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LineBadge(l.ride, l.title, l.color)
            val h = if (waiting) l.from else l.to
            Text(h.time!!.clock() + if (h.delay >= 1) " (+${h.delay})" else "", style = MaterialTheme.typography.titleMedium, color = if (h.delay >= 1) late else scheme.onSurface, maxLines = 1)
            Spacer(Modifier.weight(1f))
            if (h.track != null) Text("${l.ride.stand} ${h.track}", Modifier.clip(RoundedCornerShape(10.dp)).background(if (h.trackChanged) scheme.error.copy(alpha = .18f) else scheme.onSurface.copy(alpha = .10f)).padding(horizontal = 10.dp, vertical = 5.dp),
                style = MaterialTheme.typography.titleMedium, color = if (h.trackChanged) late else scheme.onSurface, maxLines = 1)
        }
        if (waiting) Detail("Aan ${name(l.from, ui)}", scheme.onSurface)
        else {
            val next = l.halts[trip.next.coerceIn(0, l.halts.lastIndex)]
            if (trip.stopsLeft > 1) Detail("Nu naar ${next.name}" + (next.time?.let { ", om ${it.clock()}" } ?: ""), scheme.onSurface)
            if (l.ride == Ride.TRAIN) remember(l.to.track, ui.exits) { ui.exits.side(l.path, l.to.at, l.to.track) }?.let { ExitNote(it) }
        }
    }
}

@Composable
private fun TroubleCard(trouble: Trouble, searching: Boolean) {
    val shape = RoundedCornerShape(26.dp)
    Column(Modifier.fillMaxWidth().clip(shape).glass(26.dp, Material.MODAL).edge(shape).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Glyph.WARN, 24.dp, MaterialTheme.colorScheme.error, 2.1f); Text(trouble.text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        }
        FormButton(if (searching) "Zoeken" else "Andere reis zoeken", Modifier.fillMaxWidth(), primary = true, enabled = !searching) { Nav.again() }
    }
}

/** Alle stukken van de reis naast elkaar; waar je nu mee bezig bent, staat in kleur. */
@Composable
private fun Steps(trip: Trip, arrived: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val legs = trip.journey.legs.withIndex().filter { (i, l) -> i == trip.leg || !l.ride.onFoot || l.minutes >= 2 }
    Row(Modifier.fillMaxWidth().semantics { contentDescription = "Stap ${legs.indexOfFirst { it.index == trip.leg } + 1} van ${legs.size}" }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        legs.forEach { (i, l) ->
            val done = i < trip.leg || arrived; val on = i == trip.leg && !arrived
            val color = if (l.ride.onFoot) accent else Color(0xFF000000 or l.color.toLong())
            val ink = if (!on) scheme.onSurfaceVariant.copy(alpha = if (done) .5f else 1f) else if (l.ride.onFoot) onAccent else if (darkInk(l.color)) Famo.Night else Color.White
            Row(Modifier.weight(if (on) 1.7f else 1f).height(32.dp).clip(CircleShape).background(if (on) color else scheme.onSurface.copy(alpha = if (done) .05f else .11f)).padding(horizontal = 4.dp), Arrangement.Center, Alignment.CenterVertically) {
                Icon(l.ride.glyph, 17.dp, ink, 2f)
                if (on || legs.size <= 3) { Spacer(Modifier.width(4.dp)); Text(if (l.ride.onFoot) "${l.minutes} min" else l.line.substringBefore(" ").ifBlank { l.line }, style = MaterialTheme.typography.labelMedium, color = ink, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip) }
            }
        }
    }
}

/** Wat hierna komt. */
@Composable
private fun Next(ui: Ui, trip: Trip, now: Instant) {
    val l = (if (trip.phase == Phase.WALK) trip.ride else trip.later)
    Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (l == null) {
            val walk = trip.journey.legs.drop(trip.leg + 1).firstOrNull { it.ride.onFoot }
            Detail(if (walk != null) "Daarna ${walk.minutes} min stappen naar ${ui.name(walk.to)}." else "Dit is het laatste stuk van je reis.", MaterialTheme.colorScheme.onSurface)
            return@Column
        }
        Text("Daarna", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LineBadge(l.ride, l.title, l.color)
            Text(l.from.time!!.clock(), style = MaterialTheme.typography.titleMedium, color = if (l.from.delay >= 1) late else MaterialTheme.colorScheme.onSurface, maxLines = 1)
            Text(listOfNotNull(l.from.track?.let { "${l.ride.stand} $it" }, until(now, l.from.time).let { if (it == "nu") it else "over $it" }).joinToString(", "), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
    }
}
private fun Ui.name(h: Halt) = name(h, this)
