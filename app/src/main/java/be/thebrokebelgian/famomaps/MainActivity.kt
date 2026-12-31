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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val ui by viewModels<Ui>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bars(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        setContent {
            val dark = ui.theme == ThemeChoice.DARK || ui.theme == ThemeChoice.SYSTEM && isSystemInDarkTheme()
            SideEffect { bars(dark || ui.tab == Tab.MAP && ui.base == BaseMap.SATELLITE) }
            FamoTheme(dark) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) { FamoApp(ui) }
            }
        }
    }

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
    private val tileStore = TileStore(app)
    private val search = Search()
    val tiles = Tiles(tileStore)
    val control = MapControl(app, tiles)
    val snackbar = SnackbarHostState()

    var tab by mutableStateOf(Tab.MAP)
    var theme by mutableStateOf(store.theme); private set
    var base by mutableStateOf(store.base); private set
    var rail by mutableStateOf(store.rail); private set
    var railMode by mutableStateOf(store.railMode); private set
    var places by mutableStateOf(store.places); private set
    var selected by mutableStateOf<Place?>(null); private set
    var query by mutableStateOf(""); private set
    var results by mutableStateOf<List<Place>?>(null); private set
    var searchError by mutableStateOf(false); private set
    var download by mutableStateOf<Tiles.Progress?>(null); private set
    var used by mutableStateOf(0L to 0L); private set
    val start = store.view

    private var searching: Job? = null
    private var downloading: Job? = null

    init {
        control.onTap = { select(it) }
        viewModelScope.launch(Dispatchers.IO) { tileStore.trim(Tiles.CACHE_BYTES) }
        measure()
    }

    fun choose(t: ThemeChoice) { theme = t; store.theme = t }
    fun choose(b: BaseMap) { base = b; store.base = b }
    fun choose(m: RailMode) { railMode = m; store.railMode = m }
    fun showRail(on: Boolean) { rail = on; store.rail = on }

    fun select(p: Place?) {
        // Een plek die al bewaard is, tonen we als bewaard.
        selected = p?.let { new -> places.firstOrNull { it.id == new.id && new.id != 0L || Geo.metres(it.at, new.at) < 5 && it.name == new.name } ?: new }
        control.mark(p?.at)
    }
    fun open(p: Place) { tab = Tab.MAP; select(p); control.go(p.at) }
    fun toggleSaved(p: Place) {
        val known = places.any { it.id == p.id && p.id != 0L }
        val next = if (known) p.copy(id = 0) else p.copy(id = System.currentTimeMillis())
        places = if (known) places.filter { it.id != p.id } else places + next
        store.places = places
        if (selected != null) selected = next
    }

    fun type(text: String) {
        query = text
        searching?.cancel()
        searchError = false
        if (text.trim().length < 2) { results = null; return }
        searching = viewModelScope.launch {
            delay(350)
            try { results = search.find(text.trim(), control.position() ?: control.centre(), rail) }
            catch (_: IOException) { results = null; searchError = true }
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
