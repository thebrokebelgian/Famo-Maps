package be.thebrokebelgian.famomaps

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flatMapMerge
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject

/** Alles wat de kaart kan ophalen. De kaart zelf kent enkel [Tiles.HOST]; waar het echt vandaan komt staat hier. */
enum class Layer(val id: String, val type: String, val days: Int, val maxZoom: Int, private vararg val areas: Box) {
    BASE("basis", "application/x-protobuf", 14, 14),
    HEIGHT("hoogte", "image/png", 3650, 13),
    EARTH("aarde", "image/jpeg", 180, 13),
    FLANDERS("vlaanderen", "image/png", 90, 19, Box(50.68, 2.53, 51.51, 5.93)),
    WALLONIA("wallonie", "image/jpeg", 90, 19, Box(49.49, 2.84, 50.82, 6.41)),
    NETHERLANDS("nederland", "image/jpeg", 90, 19, Box(51.40, 3.30, 53.60, 7.25), Box(51.20, 3.35, 51.40, 4.25), Box(51.25, 4.75, 51.40, 6.25), Box(50.74, 5.60, 51.25, 6.25)),
    FRANCE("frankrijk", "image/jpeg", 90, 19, Box(41.30, -5.20, 49.70, 9.60), Box(49.70, 1.30, 50.15, 5.00), Box(50.15, 1.50, 50.55, 4.25), Box(50.55, 1.50, 51.10, 3.25));

    /** Ruwe grenzen, zodat een luchtfoto enkel gevraagd wordt waar ze bestaat. */
    fun covers(t: TileId): Boolean = areas.isEmpty() || areas.any {
        Geo.lon(t.x + 1.0, t.z) > it.west && Geo.lon(t.x.toDouble(), t.z) < it.east && Geo.lat(t.y.toDouble(), t.z) > it.south && Geo.lat(t.y + 1.0, t.z) < it.north
    }

    companion object { fun of(id: String) = entries.firstOrNull { it.id == id } }
}

/** Bewaarde tegels in één databank. Wat je bewust downloadt blijft; de rest is een cache die zichzelf opruimt. */
class TileStore(context: Context) : SQLiteOpenHelper(context, "tegels.db", null, 1) {
    class Saved(val data: ByteArray, val time: Long)

    override fun onConfigure(db: SQLiteDatabase) { db.enableWriteAheadLogging() }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE tegel(sleutel TEXT PRIMARY KEY, inhoud BLOB NOT NULL, grootte INTEGER NOT NULL, tijd INTEGER NOT NULL, bewaard INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX cache ON tegel(bewaard, tijd)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    /** Leest in stukken: Android weigert rijen boven 2 MB, en overzichtstegels komen daar dicht bij. */
    fun get(key: String): Saved? {
        val db = readableDatabase
        val (size, time) = db.rawQuery("SELECT grootte, tijd FROM tegel WHERE sleutel = ?", arrayOf(key)).use { if (it.moveToFirst()) it.getInt(0) to it.getLong(1) else return null }
        val data = ByteArray(size)
        var at = 0
        while (at < size) db.rawQuery("SELECT substr(inhoud, ${at + 1}, $PART) FROM tegel WHERE sleutel = ?", arrayOf(key)).use {
            val part = if (it.moveToFirst()) it.getBlob(0) else null
            // Intussen gewist of vervangen: dan hebben we niets bruikbaars.
            if (part == null || part.isEmpty() || at + part.size > size) return null
            part.copyInto(data, at)
            at += part.size
        }
        return Saved(data, time)
    }
    fun put(key: String, data: ByteArray, keep: Boolean) {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val kept = keep || db.rawQuery("SELECT bewaard FROM tegel WHERE sleutel = ?", arrayOf(key)).use { it.moveToFirst() && it.getInt(0) == 1 }
            db.insertWithOnConflict("tegel", null, ContentValues().apply {
                put("sleutel", key); put("inhoud", data); put("grootte", data.size)
                put("tijd", System.currentTimeMillis()); put("bewaard", if (kept) 1 else 0)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun keep(key: String) { writableDatabase.execSQL("UPDATE tegel SET bewaard = 1 WHERE sleutel = ?", arrayOf(key)) }
    fun bytes(kept: Boolean): Long = readableDatabase.rawQuery("SELECT IFNULL(SUM(grootte), 0) FROM tegel WHERE bewaard = ?",
        arrayOf(if (kept) "1" else "0")).use { it.moveToFirst(); it.getLong(0) }

    /** Houdt de automatische cache onder de grens door de oudste tegels te wissen. */
    fun trim(max: Long) {
        var left = bytes(false) - max
        while (left > 0) {
            val before = left
            writableDatabase.rawQuery("SELECT sleutel, grootte FROM tegel WHERE bewaard = 0 ORDER BY tijd LIMIT 500", null).use {
                while (it.moveToNext() && left > 0) { writableDatabase.delete("tegel", "sleutel = ?", arrayOf(it.getString(0))); left -= it.getLong(1) }
            }
            if (left == before) return
        }
    }
    fun clear(kept: Boolean) { writableDatabase.delete("tegel", "bewaard = ?", arrayOf(if (kept) "1" else "0")); writableDatabase.execSQL("VACUUM") }

    private companion object { const val PART = 1_000_000 }
}

class Tiles(private val store: TileStore) : Interceptor {
    val heights = Heights(this)
    private val net = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 12 }).build()
    /** OpenFreeMap zet de datum van de kaart in het adres; dat adres vragen we dus eerst op. */
    @Volatile private var baseUrl: String? = null
    @Volatile private var pausedUntil = 0L

    /** Client voor de kaart: adressen op [HOST] beantwoordt hij zelf, offline als het moet. */
    val client: OkHttpClient = net.newBuilder().addInterceptor(this).build()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.url.host != HOST) return chain.proceed(request)
        val path = request.url.pathSegments
        val layer = Layer.of(path[0])
        fun tile() = TileId(path[1].toInt(), path[2].toInt(), path[3].toInt())
        val data = if (layer != null) load(layer, tile()) else if (path[0] == Shade.ID) heights.shade(tile()) else font(path[1], path[2])
        val type = layer?.type ?: if (path[0] == Shade.ID) "image/png" else "application/x-protobuf"
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(if (data.isEmpty()) 204 else 200).message("OK").header("Cache-Control", "max-age=3600")
            .body(data.toResponseBody(type.toMediaType())).build()
    }

    private fun font(stack: String, range: String): ByteArray = cached("font/$stack/$range", 365, false) {
        "https://tiles.openfreemap.org/fonts".toHttpUrl().newBuilder().addPathSegment(stack).addPathSegment(range).build().toString()
    }

    /** Leeg betekent: hier bestaat geen tegel. Een [IOException] betekent: nu niet te krijgen. */
    fun load(layer: Layer, t: TileId, keep: Boolean = false): ByteArray = if (!layer.covers(t)) ByteArray(0) else cached("${layer.id}/${t.z}/${t.x}/${t.y}", layer.days, keep) { url(layer, t) }.let { d ->
        // Bewaard blijft de tegel zoals hij is; de namen zetten we pas om als iemand hem leest.
        if (layer != Layer.BASE || keep || d.isEmpty()) d else try { VectorTile.latin(d) } catch (_: IOException) { d } catch (_: RuntimeException) { d }
    }

    /** Fonts voor offline gebruik: Latijn en Latijn uitgebreid volstaan voor onze landen. */
    fun keepFonts() = MapStyle.FONTS.forEach { f -> FONT_RANGES.forEach { r ->
        cached("font/$f/$r", 365, true) { "https://tiles.openfreemap.org/fonts".toHttpUrl().newBuilder().addPathSegment(f).addPathSegment(r).build().toString() }
    } }

    private fun cached(key: String, days: Int, keep: Boolean, url: () -> String): ByteArray {
        val old = store.get(key)
        if (old != null && System.currentTimeMillis() - old.time < TimeUnit.DAYS.toMillis(days.toLong())) {
            if (keep) store.keep(key)
            return old.data
        }
        // Net gebleken dat er geen verbinding is: niet elke tegel opnieuw laten wachten.
        if (System.currentTimeMillis() < pausedUntil) return old?.data ?: throw InterruptedIOException("Geen verbinding")
        return try { fetchTwice(url()).also { store.put(key, it, keep) } }
            // MapLibre probeert enkel een onderbroken verzoek later opnieuw; elke andere fout zou de tegel voorgoed leeg laten.
            catch (e: IOException) { old?.data ?: throw InterruptedIOException(e.message).apply { initCause(e) } }
    }

    /** Een hergebruikte verbinding kan intussen verbroken zijn: dan helpt één nieuwe poging. */
    private fun fetchTwice(url: String): ByteArray = try { fetch(url) } catch (_: IOException) {
        try { fetch(url) } catch (e: IOException) {
            if (e is UnknownHostException || e is SocketException) pausedUntil = System.currentTimeMillis() + 5000
            throw e
        }
    }

    private fun fetch(url: String): ByteArray =
        net.newCall(Request.Builder().url(url).header("User-Agent", AGENT).build()).execute().use { r ->
            when {
                r.code == 204 || r.code == 404 -> ByteArray(0)
                r.isSuccessful -> r.body!!.bytes()
                else -> throw IOException("HTTP ${r.code}")
            }
        }

    private fun base(): String = baseUrl ?: synchronized(this) {
        baseUrl ?: JSONObject(String(cached("basis.json", 1, true) { "https://tiles.openfreemap.org/planet" }))
            .getJSONArray("tiles").getString(0).also { baseUrl = it }
    }

    private fun url(layer: Layer, t: TileId): String {
        val zxy = "${t.z}/${t.x}/${t.y}"
        fun wmts(root: String, name: String, style: String, format: String, set: String) =
            "$root?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=$name&STYLE=$style&FORMAT=$format&TILEMATRIXSET=$set" +
                "&TILEMATRIX=${t.z}&TILEROW=${t.y}&TILECOL=${t.x}"
        return when (layer) {
            Layer.BASE -> base().replace("{z}", "${t.z}").replace("{x}", "${t.x}").replace("{y}", "${t.y}")
            Layer.HEIGHT -> "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/$zxy.png"
            Layer.EARTH -> "https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless-2020_3857/default/g/${t.z}/${t.y}/${t.x}.jpg"
            Layer.FLANDERS -> wmts("https://geo.api.vlaanderen.be/OMWRGBMRVL/wmts", "omwrgbmrvl", "", "image/png", "GoogleMapsVL")
            Layer.WALLONIA -> "https://geoservices.wallonie.be/arcgis/services/IMAGERIE/ORTHO_LAST/MapServer/WMSServer?SERVICE=WMS&VERSION=1.3.0" +
                "&REQUEST=GetMap&LAYERS=0&STYLES=&CRS=EPSG:3857&BBOX=${Geo.mercatorBox(t)}&WIDTH=256&HEIGHT=256&FORMAT=image/jpeg"
            Layer.NETHERLANDS -> "https://service.pdok.nl/hwh/luchtfotorgb/wmts/v1_0/Actueel_orthoHR/EPSG:3857/$zxy.jpeg"
            Layer.FRANCE -> wmts("https://data.geopf.fr/wmts", "ORTHOIMAGERY.ORTHOPHOTOS", "normal", "image/jpeg", "PM")
        }
    }

    class Progress(val done: Int, val total: Int, val failed: Int)

    /** Haalt kaart en hoogte van een gebied op. Wat er al is, wordt niet opnieuw gedownload: hervatten kan dus altijd. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun download(box: Box): Flow<Progress> {
        val jobs = OFFLINE.asSequence().flatMap { (layer, zooms) -> zooms.asSequence().flatMap { z -> Geo.tiles(area(layer, box, z), z).map { layer to it } } }
        return flow {
            keepFonts()
            val total = tiles(box)
            var done = 0
            var failed = 0
            emit(Progress(0, total, 0))
            jobs.asFlow().flatMapMerge(8) { (layer, t) ->
                flow { emit(try { load(layer, t, keep = true); true } catch (_: IOException) { false }) }
            }.buffer().collect { ok ->
                currentCoroutineContext().ensureActive()
                done++
                if (!ok) failed++
                if (done % 10 == 0 || done == total) emit(Progress(done, total, failed))
                // Zonder verbinding heeft doorgaan geen zin.
                if (failed > 200 && failed == done) throw IOException("Geen verbinding")
            }
        }.flowOn(Dispatchers.IO)
    }

    companion object {
        const val HOST = "famo.tegels"
        const val AGENT = "FamoMaps/${BuildConfig.VERSION_NAME} (Android; open source)"
        const val CACHE_BYTES = 600L * 1024 * 1024
        private val FONT_RANGES = listOf("0-255.pbf", "256-511.pbf", "8192-8447.pbf")
        /** Luchtfoto's zijn te zwaar en niet bedoeld om in bulk op te halen; die blijven beperkt tot de cache. Spoor, knooppunten en openbaar vervoer zitten al in de app. */
        private val OFFLINE = listOf(Layer.BASE to 0..14, Layer.HEIGHT to 8..12)
        /** Hoogtelijnen lopen door in de buurtegels, dus daarvan nemen we één rij extra mee. */
        private fun area(layer: Layer, box: Box, z: Int): Box = if (layer != Layer.HEIGHT) box else (360.0 / (1 shl z)).let { Box(box.south - it, box.west - it, box.north + it, box.east + it) }
        fun tiles(box: Box): Int = OFFLINE.sumOf { (layer, zooms) -> zooms.sumOf { Geo.count(area(layer, box, it), it..it) } }
    }
}
