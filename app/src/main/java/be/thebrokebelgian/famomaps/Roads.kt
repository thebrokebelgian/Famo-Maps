package be.thebrokebelgian.famomaps

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.util.zip.GZIPInputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xml.sax.SAXException

/** Haalt het live verkeer op en bewaart het kort. Er gaat nooit een positie of route mee: de app downloadt telkens heel Vlaanderen of Nederland, en in Duitsland alle files op een snelweg. */
class Roads(private val context: Context) {
    private val net = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).callTimeout(40, TimeUnit.SECONDS)
        .eventListener(object : okhttp3.EventListener() {
            override fun responseBodyEnd(call: okhttp3.Call, byteCount: Long) { Log.i(TAG, "${call.request().url.encodedPath}: ${byteCount / 1024} kB") }
        }).build()
    private val one = Mutex()
    private var sites: List<Site>? = null
    private var dutch: List<Site>? = null

    /** Gegevens die een tijdje geldig blijven. Lukt verversen niet, dan houden we wat we hadden, tot het tien minuten oud is. */
    private inner class Kept<T : Any>(private val what: String, private val every: Long, private val fetch: suspend () -> T) {
        private var value: T? = null; private var at = 0L
        suspend fun get(): T? {
            val now = System.currentTimeMillis()
            if (now - at > every) attempt(what, fetch)?.let { value = it; at = now }
            return value.takeIf { now - at < 600_000 }
        }
    }
    private val reports = Kept("meldingen Vlaanderen", 120_000) { get(Traffic.REPORTS) { Traffic.reports(it) } }
    private val speeds = Kept("snelheden Vlaanderen", 90_000) { get(Traffic.SPEEDS) { Traffic.speeds(it, Instant.now()) } }
    private val dutchReports = Kept("meldingen Nederland", 120_000) { get(Traffic.DUTCH_REPORTS) { Traffic.reports(GZIPInputStream(it, 1 shl 16), dutch = true) } }
    private val dutchSpeeds = Kept("snelheden Nederland", 150_000) { get(Traffic.DUTCH_SPEEDS) { Traffic.dutchSpeeds(GZIPInputStream(it, 1 shl 16), Instant.now()) } }
    private var stretches: List<Traffic.Stretch>? = null
    class Scene(val strips: List<Traffic.Strip>, val signs: List<Traffic.Sign>)
    /** Alles voor de autolaag in dit beeld. [german]: de Duitse snelwegen die erop staan. Null als geen enkele bron antwoordt. */
    suspend fun scene(view: Box, german: Set<String>): Scene? = one.withLock { coroutineScope {
        fun inside(b: Box) = view.south < b.north && view.north > b.south && view.west < b.east && view.east > b.west
        val flemish = inside(Traffic.FLANDERS); val north = inside(Box(50.75, 3.35, 53.56, 7.23))
        val lines = stretches ?: withContext(Dispatchers.IO) { attempt("wegen") { Traffic.stretches(context.assets.open("wegen.bin")) } }.orEmpty().also { stretches = it }
        val m = listOfNotNull(speeds.takeIf { flemish }, dutchSpeeds.takeIf { north }).map { async { it.get() } }; val t = listOfNotNull(reports.takeIf { flemish }, dutchReports.takeIf { north }).map { async { it.get() } }
        val q = german.take(12).map { async { jams(it).get() } }; val c = german.take(12).map { async { closed(it).get() } }
        val speed = m.awaitAll(); val news = (t + c).awaitAll(); val files = q.awaitAll()
        if ((speed + news + files).let { it.isNotEmpty() && it.all { x -> x == null } }) return@coroutineScope null
        withContext(Dispatchers.Default) { Scene(Traffic.strips(lines.filter { it.within(view) }, HashMap<Int, Traffic.Speed>().apply { speed.forEach { it?.let(::putAll) } }, files.flatMap { it.orEmpty() }), Traffic.signs(news.flatMap { it.orEmpty() }, Instant.now()).filter { view.holds(it.at) }) }
    } }
    private fun jams(road: String) = queues.getOrPut(road) { Kept("files $road", 120_000) { get(Traffic.german(road, "warning")) { Traffic.queues(it.reader().readText()) } } }
    private fun closed(road: String) = shut.getOrPut(road) { Kept("afsluitingen $road", 180_000) { get(Traffic.german(road, "closure")) { Traffic.shut(it.reader().readText()) } } }

    private val queues = HashMap<String, Kept<List<Traffic.Queue>>>()
    private val shut = HashMap<String, Kept<List<Report>>>()

    /** Het verkeer op elke route, of null waar we niets weten: waar geen open gegevens zijn, of als de bronnen niet antwoorden. */
    suspend fun on(routes: List<Route>): List<RoadState?> = one.withLock { coroutineScope {
        val flemish = routes.any { Traffic.through(it, Traffic.FLANDERS) }; val north = routes.any { r -> r.points.any(Traffic::dutch) }
        val roads = routes.filter { Traffic.through(it, Traffic.GERMANY) }.flatMap { it.highways }.distinct().take(8)
        if (!flemish && !north && roads.isEmpty()) return@coroutineScope routes.map { null }
        // Alles tegelijk ophalen: de traagste bepaalt hoe lang je wacht.
        val told = listOfNotNull(reports.takeIf { flemish }, dutchReports.takeIf { north }).map { async { it.get() } } + roads.map { r -> async { closed(r).get() } }
        val measured = ArrayList<Deferred<Map<Int, Traffic.Speed>?>>(); val places = ArrayList<Site>()
        if (flemish) { if (sites == null) sites = attempt("meetlussen", ::loops); sites?.let { places += it; measured += async { speeds.get() } } }
        if (north) { if (dutch == null) dutch = attempt("meetpunten Nederland") { withContext(Dispatchers.IO) { Traffic.dutchSites(context.assets.open("meetnl.bin")) } }; dutch?.let { places += it; measured += async { dutchSpeeds.get() } } }
        val jammed = roads.map { r -> async { jams(r).get() } }
        val t = told.awaitAll(); val m = measured.awaitAll(); val q = jammed.awaitAll()
        if (t.all { it == null } && m.all { it == null } && q.all { it == null }) return@coroutineScope routes.map { null }
        val all = HashMap<Int, Traffic.Speed>().apply { m.forEach { it?.let(::putAll) } }; val news = t.flatMap { it.orEmpty() }; val files = q.flatMap { it.orEmpty() }
        withContext(Dispatchers.Default) { routes.map { Traffic.on(it, places, all, news, Instant.now(), files) } }
    } }

    /**
     * De vlugste routes met het verkeer van nu, beste eerst. De routeserver kent geen files: staat er een op de beste route, dan vragen we
     * hem een weg zonder dat stuk en vergelijken we de totale tijd. Soms is aanschuiven toch het vlugst.
     * [shown] krijgt tussendoor wat er al is, zodat je niet op het verkeer moet wachten om een route te zien.
     */
    suspend fun plan(router: Router, from: Point, to: Point, heading: Int? = null, closed: List<Point> = emptyList(), shown: (List<Route>) -> Unit = {}): List<Pair<Route, RoadState?>> {
        var found = router.drive(from, to, heading, closed)
        shown(found)
        var all = found.zip(on(found))
        val avoid = ArrayList(closed)
        fun more(points: List<Point>) = points.filter { p -> avoid.none { Geo.metres(it, p) < 80 } }.also { avoid += it }.isNotEmpty()
        if (more(all.flatMap { (r, s) -> Jams.closures(r, s) })) try { found = router.drive(from, to, heading, avoid); all = found.zip(on(found)) } catch (_: IOException) { }
        for (round in 1..2) {
            val (r, s) = all.minBy { Jams.total(it) }
            if (s == null || s.delay() < Jams.WORTH || !more(Jams.dodge(r, s, 0.0))) break
            val other = try { router.drive(from, to, heading, avoid) } catch (_: IOException) { break }
            all = all + other.zip(on(other))
        }
        return Jams.rank(all)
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
        catch (e: org.json.JSONException) { Log.w(TAG, "$what: $e"); null } catch (e: IllegalArgumentException) { Log.w(TAG, "$what: $e"); null }

    private companion object { const val TAG = "FamoVerkeer" }
}

/** Kiezen tussen routes met files erop. Zonder Android, dus te testen. */
object Jams {
    /** Vanaf zoveel seconden vertraging loont het om een andere weg te zoeken. */
    const val WORTH = 120
    /** Zoveel seconden moet een andere route onderweg winnen: voor minder verander je niet van weg. */
    const val GAIN = 120

    fun total(x: Pair<Route, RoadState?>): Int = x.first.seconds + (x.second?.delay() ?: 0)
    fun closures(r: Route, s: RoadState?, along: Double = 0.0): List<Point> = s?.spots.orEmpty().filter { it.kind == Hazard.CLOSED && it.to > along }.map { r.pointAt((it.from + it.to) / 2) }

    /** Plekken op de files na [along], om ze te laten mijden. Vlak bij je start en je bestemming niet: daar moet je hoe dan ook zijn. */
    fun dodge(r: Route, s: RoadState, along: Double): List<Point> = s.jams.filter { it.delay >= 60 && it.to > along + NEAR }.sortedByDescending { it.delay }.take(4).flatMap { j ->
        val from = maxOf(j.from, along + NEAR); val to = minOf(j.to, r.length - NEAR)
        if (to < from) emptyList() else { val n = ((to - from) / 700).toInt().coerceIn(0, 5); (0..n).map { r.pointAt(if (n == 0) (from + to) / 2 else from + (to - from) * it / n) } }
    }
    private const val NEAR = 300.0

    /** Beste eerst, en dezelfde weg maar één keer. */
    fun rank(all: List<Pair<Route, RoadState?>>): List<Pair<Route, RoadState?>> = all.sortedBy(::total).fold(ArrayList<Pair<Route, RoadState?>>()) { out, x ->
        if (out.none { same(it.first, x.first) }) out += x; out
    }.take(3)
    private fun same(a: Route, b: Route) = kotlin.math.abs(a.length - b.length) < 150 && listOf(.25, .5, .75).all { f -> Geo.metres(a.pointAt(a.length * f), b.pointAt(b.length * f)) < 200 }
}
