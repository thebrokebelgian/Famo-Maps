package be.thebrokebelgian.famomaps

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xml.sax.SAXException

/** Haalt het live verkeer op en bewaart het kort. Er gaat nooit een positie of route mee: de app downloadt telkens heel Vlaanderen. */
class Roads(private val context: Context) {
    private val net = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).callTimeout(40, TimeUnit.SECONDS)
        .eventListener(object : okhttp3.EventListener() {
            override fun responseBodyEnd(call: okhttp3.Call, byteCount: Long) { Log.i(TAG, "${call.request().url.encodedPath}: ${byteCount / 1024} kB") }
        }).build()
    private val one = Mutex()
    private var sites: List<Site>? = null
    private var speeds: Map<Int, Traffic.Speed> = emptyMap()
    private var speedsAt = 0L
    private var reports: List<Report>? = null
    private var reportsAt = 0L

    /** Het verkeer op elke route, of null waar we niets weten: buiten Vlaanderen, of als de bronnen niet antwoorden. */
    suspend fun on(routes: List<Route>): List<RoadState?> = one.withLock {
        val near = routes.map(Traffic::covers)
        if (near.none { it }) return@withLock routes.map { null }
        val now = System.currentTimeMillis()
        if (now - reportsAt > 120_000) attempt("meldingen") { get(Traffic.REPORTS, Traffic::reports) }?.let { reports = it; reportsAt = now }
        if (now - speedsAt > 90_000) {
            if (sites == null) sites = attempt("meetlussen", ::loops)
            if (sites != null) attempt("snelheden") { get(Traffic.SPEEDS) { Traffic.speeds(it, Instant.now()) } }?.let { speeds = it; speedsAt = now }
        }
        // Wat ouder is dan tien minuten, is geen live verkeer meer.
        val measured = if (now - speedsAt < 600_000) speeds else emptyMap(); val told = if (now - reportsAt < 600_000) reports.orEmpty() else null
        if (measured.isEmpty() && told == null) return@withLock routes.map { null }
        withContext(Dispatchers.Default) { routes.mapIndexed { i, r -> if (near[i]) Traffic.on(r, sites.orEmpty(), measured, told.orEmpty(), Instant.now()) else null } }
    }

    /** De plaats van de meetlussen verandert zelden: een week lang uit het geheugen van de telefoon. */
    private suspend fun loops(): List<Site> = withContext(Dispatchers.IO) {
        val file = File(context.cacheDir, "meetlussen.xml")
        if (!file.exists() || System.currentTimeMillis() - file.lastModified() > 7 * 86_400_000L) try {
            val part = File(context.cacheDir, "meetlussen.deel")
            get(Traffic.LOOPS) { input -> part.outputStream().use { input.copyTo(it) } }
            part.renameTo(file)
        } catch (e: IOException) { if (!file.exists()) throw e }
        try { file.inputStream().buffered().use { Traffic.sites(Traffic.loops(it)) } } catch (e: SAXException) { file.delete(); throw e }
    }

    private suspend fun <T> get(url: String, read: (InputStream) -> T): T = runInterruptible(Dispatchers.IO) {
        net.newCall(Request.Builder().url(url).header("User-Agent", Tiles.AGENT).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            read(r.body!!.byteStream().buffered())
        }
    }
    private suspend fun <T : Any> attempt(what: String, work: suspend () -> T): T? = try {
        val start = System.currentTimeMillis()
        work().also { Log.i(TAG, "$what: ${(it as? Collection<*>)?.size ?: (it as? Map<*, *>)?.size} in ${System.currentTimeMillis() - start} ms") }
    } catch (e: IOException) { Log.w(TAG, "$what: $e"); null } catch (e: SAXException) { Log.w(TAG, "$what: $e"); null }

    private companion object { const val TAG = "FamoVerkeer" }
}
