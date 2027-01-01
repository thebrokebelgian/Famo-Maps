package be.thebrokebelgian.famomaps

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException

/** Houdt bij hoe vol de stations van Velo Antwerpen zijn, zolang de laag aan staat en Antwerpen in beeld is. */
class Velo(private val scope: CoroutineScope, private val control: MapControl, private val store: Store, private val say: (String) -> Unit) {
    private val net = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build()
    var on by mutableStateOf(store.velo); private set
    /** Waar de stations staan verandert zelden: één keer per sessie is genoeg. */
    private var places: List<VeloPlace>? = null
    private var docks = emptyList<VeloDock>()
    private var fetchedAt = 0L
    private var triedAt = 0L
    private var failed = false
    private var job: Job? = null

    fun show(v: Boolean) { on = v; store.velo = v; failed = false; triedAt = 0; if (v) control.velo(docks) else { job?.cancel(); control.velo(emptyList()) } }

    /** Om de paar seconden, zolang de kaart zichtbaar is. */
    fun tick() {
        val now = System.currentTimeMillis()
        // Een oud aantal is erger dan geen aantal: dan sta je voor een leeg station.
        if (docks.any { it.bikes != null } && now - fetchedAt > STALE) { docks = docks.map { VeloDock(it.place, null, null) }; control.velo(docks) }
        val view = control.view() ?: return
        if (!VeloFeed.near(view, control.zoom) || now - fetchedAt < FRESH || now - triedAt < (if (failed) 20_000 else 5_000) || job?.isActive == true) return
        triedAt = now
        job = scope.launch {
            try {
                val at = places ?: VeloFeed.places(get("station_information")).also { places = it }
                val fresh = VeloFeed.docks(at, get("station_status"))
                fetchedAt = System.currentTimeMillis(); failed = false
                docks = fresh
                if (on) control.velo(fresh)
            } catch (e: IOException) { if (!failed) say(if (Net.offline(e)) "De Velo-stations volgen lukt niet zonder internet." else "Velo Antwerpen antwoordt niet. Ik probeer het vanzelf opnieuw."); failed = true } catch (_: JSONException) { failed = true }
        }
    }

    private suspend fun get(what: String): String = withContext(Dispatchers.IO) {
        net.newCall(Request.Builder().url("${VeloFeed.ROOT}/$what.json").header("User-Agent", Tiles.AGENT).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Velo antwoordt met ${r.code}")
            r.body!!.string()
        }
    }

    private companion object { const val FRESH = 60_000L; const val STALE = 600_000L }
}

@Composable
fun VeloLegend() {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        VeloLevel.entries.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { l -> Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(12.dp).clip(CircleShape).background(Color(0xFF000000 or l.color.toLong()))); Detail(l.label, MaterialTheme.colorScheme.onSurface) } }
                if (pair.size == 1) Box(Modifier.weight(1f))
            }
        }
        Detail("Het getal is het aantal fietsen, de ring toont hoe vol het station is. Tik erop voor de vrije plaatsen. Enkel in Antwerpen, elke minuut ververst.")
    }
}
