package be.thebrokebelgian.famomaps

import android.app.ActivityManager
import android.content.Context
import btools.router.FormatJson
import btools.router.OsmNodeNamed
import btools.router.RoutingContext
import btools.router.RoutingEngine
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.floor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Routegegevens per vak van vijf op vijf graden, zoals BRouter ze aanbiedt. */
enum class Region(val west: Int, val south: Int, val label: String, val detail: String, val mb: Int) {
    FLANDERS(0, 50, "Vlaanderen, Brussel, West-Nederland", "Ook Henegouwen en Rijsel", 80),
    LIMBURG(5, 50, "Limburg, Luik, Oost-Nederland", "Ook Keulen, Ruhrgebied en Hamburg", 183),
    ARDENNES(5, 45, "Zuid-Ardennen, Luxemburg", "Ook Elzas, Straatsburg en Stuttgart", 255),
    PARIS(0, 45, "Noord- en Midden-Frankrijk", "Van Parijs tot Lyon", 129),
    BRITTANY(-5, 45, "Bretagne en Loire", "Van Brest tot Bordeaux", 65),
    BERLIN(10, 50, "Oost-Duitsland", "Berlijn, Leipzig en Dresden", 126),
    BAVARIA(10, 45, "Beieren", "Ook Tirol en Zuid-Tirol", 200),
    PROVENCE(5, 40, "Provence en Côte d'Azur", "Ook Corsica", 70),
    LANGUEDOC(0, 40, "Zuid-Frankrijk", "Van Toulouse tot Montpellier", 121),
    BASQUE(-5, 40, "Baskenland en Landes", "Ook Noord-Spanje", 92);

    val file: String get() = (if (west < 0) "W${-west}" else "E$west") + "_N$south.rd5"

    companion object {
        /** Het vak waarin een punt ligt, of null als we dat niet aanbieden. */
        fun of(p: Point): Region? = entries.firstOrNull { it.west == floor(p.lon / 5).toInt() * 5 && it.south == floor(p.lat / 5).toInt() * 5 }
    }
}

/** Een melding die we zo aan de gebruiker mogen tonen. */
class RouteError(message: String) : IOException(message)

class Router(private val context: Context, private val tiles: Tiles) {
    private val base = File(context.filesDir, "brouter")
    private val segments = File(base, "segments4")
    private val profiles = File(base, "profiles2")
    private val net = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS).build()
    private val quick = net.newBuilder().callTimeout(25, TimeUnit.SECONDS).build()
    /** De rekenmotor gebruikt veel geheugen: één route tegelijk. */
    private val turn = Mutex()

    fun installed(): Set<Region> = Region.entries.filter { File(segments, it.file).exists() }.toSet()
    fun offline(vararg p: Point): Boolean = installed().let { have -> p.all { Region.of(it) in have } }

    /** Berekent op het toestel als de gegevens er zijn, anders online. [heading] vermijdt meteen omkeren bij een nieuwe route onderweg. */
    suspend fun route(from: Point, to: Point, flavour: Flavour, heading: Int? = null, /** Onderweg telt elke seconde: dan maar één route vragen en niet lang aandringen. */ quick: Boolean = false): Route {
        if (flavour.travel == Travel.CAR) return drive(from, to, heading, quick = quick).first()
        if (flavour != Flavour.BIKE_NODES) return through(from, emptyList(), to, flavour, heading)
        val net = nodes()
        val chain = withContext(Dispatchers.Default) { net.chain(from, to) } ?: throw RouteError("Tussen deze plekken ligt geen knooppuntennetwerk.")
        return through(from, chain.map { net.number(it) to net.place(it) }, to, flavour, heading)
    }

    private val wheel = Mutex()
    private var asked = 0L

    private var areas: Zones? = null
    private suspend fun zones(): Zones = areas ?: withContext(Dispatchers.IO) { try { Zones.read(context.assets.open("lez.json").bufferedReader().use { it.readText() }) } catch (_: IOException) { Zones(emptyList()) } }.also { areas = it }

    /**
     * Autoroutes, de snelste zonder files eerst. [avoid]: plekken waar de weg dicht is. Wat je in de app koos om te vermijden, telt altijd mee.
     * Lukt dat niet, dan komt er toch een route, met erbij waarover ze gaat.
     */
    suspend fun drive(from: Point, to: Point, heading: Int? = null, avoid: List<Point> = emptyList(), quick: Boolean = false): List<Route> = wheel.withLock {
        if (Geo.metres(from, to) < 20) throw RouteError("Je bent er al.")
        val skip = Store(context).avoid
        val hard = (skip - Avoid.LEZ).isNotEmpty()
        suspend fun routes(shut: List<Point>): List<Route> = (if (hard) try { ask(Drive.question(from, to, heading, shut, if (quick) 0 else 2, skip, true), quick) } catch (_: RouteError) { null } else null) ?: ask(Drive.question(from, to, heading, shut, if (quick) 0 else 2, skip), quick)
        val zones = zones()
        suspend fun visits(all: List<Route>) = withContext(Dispatchers.Default) { all.map { r -> zones.visits(r).also { v -> r.using(r.uses + setOfNotNull(Avoid.LEZ.takeIf { v.isNotEmpty() }), v.map { it.zone.name }.distinct()) } } }
        var all = routes(avoid.take(45))
        var seen = visits(all)
        if (Avoid.LEZ !in skip) return@withLock all
        // Vertrek je in een zone of moet je er zijn, dan valt die niet te vermijden.
        val own = withContext(Dispatchers.Default) { zones.at(from) + zones.at(to) }
        fun crossing(v: List<Zones.Visit>) = v.filter { it.zone !in own }
        val shut = ArrayList(avoid.take(24))
        repeat(4) {
            val clean = all.filterIndexed { i, _ -> crossing(seen[i]).isEmpty() }
            if (clean.isNotEmpty()) return@withLock clean
            if (shut.size >= 48) return@withLock all
            // De server kent onze zones niet: we sluiten de wegen waarlangs hij erdoor wilde, en vragen het opnieuw.
            val more = all.indices.flatMap { i -> crossing(seen[i]).flatMap { Zones.block(all[i], it) } }.filter { p -> shut.none { Geo.metres(it, p) < 60 } }
            shut += more.take(48 - shut.size)
            val next = try { routes(shut) } catch (_: RouteError) { return@withLock all }
            all = next; seen = visits(next)
        }
        all.filterIndexed { i, _ -> crossing(seen[i]).isEmpty() }.ifEmpty { all }
    }

    private suspend fun ask(question: String, hurry: Boolean = false): List<Route> {
        val request = Request.Builder().url(Drive.URL).header("User-Agent", Tiles.AGENT).post(question.toRequestBody("application/json".toMediaType())).build()
        try {
            val json = withTimeoutOrNull(if (hurry) 10_000 else 45_000) { Net.patient(if (hurry) listOf(700) else listOf(1500, 4000)) {
                delay((1100 - (System.currentTimeMillis() - asked)).coerceIn(0, 1100)); asked = System.currentTimeMillis()
                runInterruptible(Dispatchers.IO) { quick.newCall(request).execute().use { r ->
                    val text = r.body!!.string()
                    if (r.code == 400) android.util.Log.w("FamoRoute", text.take(200))
                    if (r.isSuccessful) text else if (r.code == 400) throw RouteError("Geen route met de auto gevonden tussen deze twee punten.") else throw BusyError("HTTP ${r.code}")
                } }
            } } ?: throw BusyError("Geen antwoord binnen 45 seconden")
            return withContext(Dispatchers.Default) { try { Drive.parse(json) } catch (e: org.json.JSONException) { throw explain(null) } catch (e: IllegalArgumentException) { throw explain(null) } }
        } catch (e: RouteError) { throw e } catch (e: IOException) {
            android.util.Log.w("FamoRoute", e.toString())
            throw RouteError(if (Net.offline(e)) "Voor autoroutes heb je internet nodig." else "De routeserver heeft het te druk. Probeer het zo dadelijk opnieuw.")
        }
    }

    private var graph: NodeNet? = null
    suspend fun nodes(): NodeNet = graph ?: withContext(Dispatchers.IO) { NodeNet.read(context.assets.open("knopen.bin")) }.also { graph = it }

    /** Een route langs vaste knooppunten [via], als nummer en plaats. */
    suspend fun through(from: Point, via: List<Pair<String, Point>>, to: Point, flavour: Flavour, heading: Int? = null): Route = turn.withLock {
        if (via.isEmpty() && Geo.metres(from, to) < 20) throw RouteError("Je bent er al.")
        val route = along(from, via, to, flavour, heading)
        val spurs = NodeNet.spurs(route, via)
        if (spurs.isEmpty()) return@withLock route
        // Het knooppunt ligt net naast het kruispunt en de route rijdt er even heen en terug. Zonder die plek komt ze er meestal toch langs.
        val calm = try { along(from, via.filterIndexed { i, _ -> i !in spurs }, to, flavour, heading).let { it.with(NodeNet.marks(it, via)) } } catch (_: IOException) { return@withLock route }
        if (calm.nodes.size >= route.nodes.size && NodeNet.spurs(calm, via).size < spurs.size) calm else route
    }

    private suspend fun along(from: Point, via: List<Pair<String, Point>>, to: Point, flavour: Flavour, heading: Int?): Route {
        // Twee keer dezelfde plek na elkaar kan de motor niet aan.
        val stops = ArrayList<Point>().apply { add(from); via.forEach { if (Geo.metres(last(), it.second) >= 15) add(it.second) }; if (Geo.metres(last(), to) >= 15 || size < 2) add(to) }
        val json = if (offline(*stops.toTypedArray())) try { local(stops, flavour, heading) } catch (e: RouteError) {
            // De weg kan door een vak lopen dat niet gedownload is; online lukt het dan misschien wel.
            try { online(stops, flavour) } catch (_: IOException) { throw e }
        } else online(stops, flavour)
        return withContext(Dispatchers.Default) { try { Route.parse(json, flavour).let { if (via.isEmpty()) it else it.with(NodeNet.marks(it, via)) } } catch (e: org.json.JSONException) { throw explain(null) } catch (e: IllegalArgumentException) { throw explain(null) } }
    }

    /** Voegt straatnamen toe. De tegels die daarvoor nodig zijn, blijven meteen bewaard voor onderweg. */
    suspend fun named(route: Route): Route = if (route.flavour.travel == Travel.CAR) route else withContext(Dispatchers.IO) { route.named(StreetNames { tiles.load(Layer.BASE, it) }.of(route)) }

    private suspend fun local(stops: List<Point>, flavour: Flavour, heading: Int?): String = runInterruptible(Dispatchers.Default) {
        unpack()
        val setup = RoutingContext().apply {
            localFunction = File(profiles, "${flavour.profile}.brf").path
            memoryclass = (context.getSystemService(ActivityManager::class.java).memoryClass / 2).coerceIn(64, 256)
            turnInstructionMode = 3
            if (heading != null) { startDirection = heading; forceUseStartDirection = true }
        }
        fun node(label: String, p: Point) = OsmNodeNamed().apply { name = label; ilon = Math.round((p.lon + 180) * 1e6).toInt(); ilat = Math.round((p.lat + 90) * 1e6).toInt() }
        // De motor past deze lijst zelf aan: ze moet dus wijzigbaar zijn.
        val engine = RoutingEngine(null, null, segments, stops.mapIndexed { i, p -> node(if (i == 0) "from" else if (i == stops.lastIndex) "to" else "via$i", p) }.toMutableList(), setup)
        engine.quite = true
        try { engine.doRun(60_000) } catch (e: OutOfMemoryError) { throw RouteError("Deze route is te lang om op je toestel te berekenen.") }
        // Bij een fout geeft de motor een lege route terug, geen null.
        engine.errorMessage?.let { android.util.Log.w("FamoRoute", it); throw explain(it) }
        val track = engine.foundTrack?.takeIf { it.distance > 0 } ?: throw explain(null)
        FormatJson(setup).format(track)
    }

    private suspend fun online(stops: List<Point>, flavour: Flavour): String {
        val url = "https://brouter.de/brouter".toHttpUrl().newBuilder()
            .addQueryParameter("lonlats", stops.joinToString("|") { "%.6f,%.6f".format(java.util.Locale.ROOT, it.lon, it.lat) })
            .addQueryParameter("profile", if (flavour == Flavour.BIKE_NODES) "trekking" else flavour.profile).addQueryParameter("alternativeidx", "0")
            .apply { if (flavour == Flavour.BIKE_NODES) addQueryParameter("profile:stick_to_cycleroutes", "1") }
            .addQueryParameter("format", "geojson").addQueryParameter("timode", "3").build()
        val request = Request.Builder().url(url).header("User-Agent", Tiles.AGENT).build()
        return try {
            // Alles samen hoogstens 45 seconden.
            withTimeoutOrNull(45_000) { Net.patient {
                runInterruptible(Dispatchers.IO) {
                    quick.newCall(request).execute().use { r ->
                        val text = r.body!!.string()
                        if (text.trimStart().startsWith("{")) text else if (Net.busy(r.code, text)) throw BusyError(text) else throw explain(text)
                    }
                }
            } } ?: throw BusyError("Geen antwoord binnen 45 seconden")
        } catch (e: RouteError) { throw e } catch (e: IOException) {
            android.util.Log.w("FamoRoute", e.toString())
            val tip = if (Region.of(stops.first()) == null) "" else " Met de offline routes voor deze streek heb je de server niet nodig."
            throw RouteError(if (Net.offline(e)) "Je telefoon raakt nu niet op het internet.$tip" else "De routeserver heeft het te druk.${tip.ifEmpty { " Probeer het zo dadelijk opnieuw." }}")
        }
    }

    private fun explain(message: String?): RouteError = RouteError(when {
        message == null -> "Geen route gevonden."
        "not mapped" in message -> "Bij ${if ("from" in message) "het vertrekpunt" else "de bestemming"} ligt geen weg die je kan nemen."
        "not found" in message -> "Voor een deel van deze route ontbreken de offline gegevens."
        "timeout" in message -> "Deze route is te lang om op je toestel te berekenen."
        else -> "Geen route gevonden tussen deze twee punten."
    })

    /** Zet de profielen klaar; bij een nieuwe versie van de app opnieuw. */
    private fun unpack() {
        val stamp = File(profiles, "versie")
        if (stamp.exists() && stamp.readText() == "${BuildConfig.VERSION_CODE}") return
        profiles.mkdirs()
        context.assets.list("brouter")!!.forEach { n -> context.assets.open("brouter/$n").use { i -> File(profiles, n).outputStream().use { i.copyTo(it) } } }
        // Eigen bestand in plaats van een losse instelling: de motor onthoudt profielen per bestand en zou de instelling anders ook voor gewone routes gebruiken.
        val plain = File(profiles, "trekking.brf").readText()
        val sticky = plain.replace(Regex("(assign\\s+stick_to_cycleroutes\\s*=\\s*)false"), "$1true")
        check(sticky != plain) { "trekking.brf ziet er anders uit dan verwacht" }
        File(profiles, "knoop.brf").writeText(sticky)
        stamp.writeText("${BuildConfig.VERSION_CODE}")
    }

    /** Downloadt een streek en meldt de voortgang van 0 tot 1. Gaat na een onderbreking verder waar het gebleven was. */
    fun download(region: Region): Flow<Float> = flow {
        segments.mkdirs()
        val done = File(segments, region.file); val part = File(segments, region.file + ".deel")
        val have = part.length()
        val request = Request.Builder().url("https://brouter.de/brouter/segments4/${region.file}").header("User-Agent", Tiles.AGENT).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        net.newCall(request).execute().use { r ->
            if (!r.isSuccessful) { if (r.code == 416) part.delete(); throw IOException("HTTP ${r.code}") }
            val resume = r.code == 206
            val total = r.body!!.contentLength() + if (resume) have else 0
            if (total > 0 && segments.usableSpace < total - (if (resume) have else 0) + 50_000_000) throw RouteError("Er is niet genoeg vrije ruimte.")
            var got = if (resume) have else 0L
            var told = -1
            java.io.FileOutputStream(part, resume).use { out ->
                val buffer = ByteArray(128 * 1024)
                val input = r.body!!.byteStream()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n); got += n
                    val step = if (total > 0) (got * 200 / total).toInt() else 0
                    if (step != told) { told = step; emit(step / 200f) }
                }
            }
            if (total > 0 && got < total) throw IOException("Onvolledig")
        }
        if (!part.renameTo(done)) throw IOException("Opslaan mislukt")
    }.flowOn(Dispatchers.IO)

    fun remove(region: Region) { File(segments, region.file).delete(); File(segments, region.file + ".deel").delete() }
}
