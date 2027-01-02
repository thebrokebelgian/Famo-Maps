package be.thebrokebelgian.famomaps

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Houdt de autolaag bij zolang ze aanstaat: gekleurde wegen en meldingen, elke twee minuten ververst. */
class FlowLayer(private val scope: CoroutineScope, private val control: MapControl, private val roads: Roads, on: Boolean, private val say: (String) -> Unit) {
    var on = on; private set
    private var job: Job? = null
    private var at = 0L
    private var tried = 0L
    private var box: Box? = null
    private var failed = false
    /** Duitse snelwegen die we al vroegen. */
    private var asked = emptySet<String>()

    fun show(v: Boolean) { if (v == on) return; on = v; at = 0; tried = 0; failed = false; asked = emptySet(); if (!v) { job?.cancel(); control.clearFlow() } }

    /** Om de paar seconden, zolang de kaart zichtbaar is. */
    fun tick() {
        val now = System.currentTimeMillis()
        val view = control.view() ?: return
        // Van heel ver zie je toch enkel strepen door elkaar.
        if (!on || control.zoom < 6.5 || job?.isActive == true || now - tried < (if (failed) 20_000 else 4_000)) return
        val old = box
        val inside = old != null && view.south >= old.south && view.north <= old.north && view.west >= old.west && view.east <= old.east
        tried = now
        // De kaart laadt haar tegels na ons: dan kennen we eerst nog geen snelwegen, en even later wel.
        val german = if (german(view)) control.highways() else emptySet()
        if (inside && now - at < 120_000 && asked.containsAll(german)) return
        job = scope.launch {
            val dy = (view.north - view.south) * .4; val dx = (view.east - view.west) * .4
            val wide = Box(view.south - dy, view.west - dx, view.north + dy, view.east + dx)
            val scene = roads.scene(wide, german)
            if (!on) return@launch
            if (scene == null) { if (!failed) say("Het live verkeer antwoordt niet. Ik probeer het vanzelf opnieuw."); failed = true; if (System.currentTimeMillis() - at > 600_000) control.clearFlow(); return@launch }
            failed = false; at = System.currentTimeMillis(); asked = german; box = wide
            control.flow(scene)
        }
    }
    private fun german(v: Box) = control.zoom >= 8 && v.south < Traffic.GERMANY.north && v.north > Traffic.GERMANY.south && v.west < Traffic.GERMANY.east && v.east > Traffic.GERMANY.west

    companion object {
        /** "sinds 09:42" of "tot 29 jan", wat het meest zegt. */
        fun detail(s: Traffic.Sign, now: Instant = Instant.now()): String {
            fun day(i: Instant) = i.local().let { if (it.toLocalDate() == now.local().toLocalDate()) i.clock() else day(it.toLocalDate()).lowercase() }
            return listOfNotNull("Verkeer", s.until?.let { "tot ${day(it)}" } ?: s.since?.let { "sinds ${day(it)}" }).joinToString(", ")
        }
    }
}

@Composable
fun FlowLegend() {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Traffic.Flow.entries.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { f -> Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(20.dp, 6.dp).clip(CircleShape).background(Color(0xFF000000 or f.color.toLong()))); Detail(f.label, MaterialTheme.colorScheme.onSurface) } }
            }
        }
        Detail("Gemeten in Vlaanderen en Nederland, en gemelde files op de Duitse snelwegen. Vlotte wegen zie je als je inzoomt. Een weg zonder kleur wordt niet gemeten: dat zegt niet dat het er vlot gaat.")
    }
}
