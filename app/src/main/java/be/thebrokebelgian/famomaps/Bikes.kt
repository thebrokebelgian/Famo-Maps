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
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException

/** Houdt bij hoe vol de stations van deelfietsen zijn, zolang de laag aan staat en er stations in beeld kunnen zijn. */
class Bikes(private val scope: CoroutineScope, private val control: MapControl, on: Boolean, private val say: (String) -> Unit) {
    private val net = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build()
    var on by mutableStateOf(on); private set
    /** Eén melding volstaat als meerdere bronnen tegelijk zwijgen. */
    private var told = false

    /** Eén bron, met wat ze het laatst zei. */
    private abstract inner class Group(val name: String, val every: Long) {
        var docks = emptyList<BikeDock>()
        var fetchedAt = 0L
        private var triedAt = 0L
        private var failed = false
        private var job: Job? = null
        abstract fun wanted(view: Box, zoom: Double, old: Boolean): Boolean
        abstract suspend fun fetch(view: Box): List<BikeDock>

        fun stop() { job?.cancel(); triedAt = 0; failed = false }
        fun tick(view: Box, now: Long) {
            // Een oud aantal is erger dan geen aantal: dan sta je voor een leeg station.
            if (now - fetchedAt > STALE && docks.any { it.bikes != null }) { docks = docks.map { BikeDock(it.place, null, null) }; draw() }
            if (!wanted(view, control.zoom, now - fetchedAt >= every) || now - triedAt < (if (failed) 20_000 else 5_000) || job?.isActive == true) return
            triedAt = now
            job = scope.launch {
                try {
                    val fresh = fetch(view)
                    fetchedAt = System.currentTimeMillis(); failed = false; told = false
                    docks = fresh
                    if (on) draw()
                } catch (e: IOException) { failed = true; if (!told) { told = true; say(if (Net.offline(e)) "De deelfietsen volgen lukt niet zonder internet." else "$name antwoordt niet. Ik probeer het vanzelf opnieuw.") } } catch (_: JSONException) { failed = true }
            }
        }
    }
    private inner class Own(val source: BikeFeed.Source) : Group(source.name, 60_000) {
        /** Waar de stations staan verandert zelden: één keer per sessie is genoeg. */
        private var places: List<BikePlace>? = null
        override fun wanted(view: Box, zoom: Double, old: Boolean) = old && source.near(view, zoom)
        override suspend fun fetch(view: Box): List<BikeDock> {
            val at = places ?: BikeFeed.places(get("${source.root}/station_information.json"), source.name).also { places = it }
            return BikeFeed.docks(at, get("${source.root}/station_status.json"))
        }
    }
    /** Alle andere systemen met vaste stations, gebundeld door Transitous. Ruim genomen, zodat schuiven met de kaart geen nieuwe vraag geeft. */
    private inner class Shared : Group("Transitous", 120_000) {
        private var area: Box? = null
        private var systems = emptyMap<String, String>()
        override fun wanted(view: Box, zoom: Double, old: Boolean): Boolean {
            val a = area
            return zoom >= 10 && (old || a == null || view.south < a.south || view.north > a.north || view.west < a.west || view.east > a.east)
        }
        override suspend fun fetch(view: Box): List<BikeDock> {
            val a = area
            val wide = if (a != null && view.south >= a.south && view.north <= a.north && view.west >= a.west && view.east <= a.east) a
                else { val y = (view.north - view.south) * .5; val x = (view.east - view.west) * .5; Box(view.south - y, view.west - x, view.north + y, view.east + x) }
            if (wide !== a) systems = BikeFeed.systems(get(url(wide).addQueryParameter("withStations", "false").build().toString(), Search.TRANSITOUS_AGENT))
            val found = if (systems.isEmpty()) emptyList() else BikeFeed.shared(get(url(wide).addQueryParameter("withProviders", "false").addQueryParameter("providers", systems.keys.joinToString(",")).build().toString(), Search.TRANSITOUS_AGENT), systems)
            area = wide
            return found
        }
        private fun url(b: Box) = "https://api.transitous.org/api/v1/rentals".toHttpUrl().newBuilder().addQueryParameter("min", "%.3f,%.3f".format(Locale.ROOT, b.south, b.west)).addQueryParameter("max", "%.3f,%.3f".format(Locale.ROOT, b.north, b.east))
            .addQueryParameter("withVehicles", "false").addQueryParameter("withZones", "false")
    }
    private val groups: List<Group> = BikeFeed.SOURCES.map { Own(it) } + Shared()
    private fun draw() = control.bikes(groups.flatMap { it.docks })

    fun show(v: Boolean) { if (v == on) return; on = v; told = false; groups.forEach { it.stop() }; if (v) draw() else control.bikes(emptyList()) }

    /** Om de paar seconden, zolang de kaart zichtbaar is. */
    fun tick() { val view = control.view() ?: return; val now = System.currentTimeMillis(); groups.forEach { it.tick(view, now) } }

    private suspend fun get(url: String, agent: String = Tiles.AGENT): String = withContext(Dispatchers.IO) {
        net.newCall(Request.Builder().url(url).header("User-Agent", agent).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body!!.string()
        }
    }

    private companion object { const val STALE = 600_000L }
}

@Composable
fun BikeLegend() {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BikeLevel.entries.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { l -> Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(12.dp).clip(CircleShape).background(Color(0xFF000000 or l.color.toLong()))); Detail(l.label, MaterialTheme.colorScheme.onSurface) } }
                if (pair.size == 1) Box(Modifier.weight(1f))
            }
        }
        Detail("Velo Antwerpen, Villo!, Blue-bike en systemen in Luxemburg, Noord-Frankrijk, Parijs en Duitsland. Het getal is het aantal fietsen, de ring toont hoe vol het station is. Tik erop voor de vrije plaatsen, als de uitbater die doorgeeft.")
    }
}
