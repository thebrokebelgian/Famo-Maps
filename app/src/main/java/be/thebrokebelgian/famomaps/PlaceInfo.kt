package be.thebrokebelgian.famomaps

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Wat OpenStreetMap over een plek weet. [hours] is de tekst zoals ze daar staat. */
data class PlaceInfo(val hours: String?, val phone: String?, val site: String?, val address: String?, val extras: List<String>, val country: String?, /** Straat en gemeente, zonder huisnummer. */ val area: String? = null) {
    val isEmpty: Boolean get() = hours == null && phone == null && site == null && address == null && extras.isEmpty()

    companion object {
        private val CUISINES = mapOf("pizza" to "Pizza", "italian" to "Italiaans", "burger" to "Burgers", "friture" to "Frituur", "chinese" to "Chinees", "japanese" to "Japans", "sushi" to "Sushi", "thai" to "Thais", "indian" to "Indisch", "greek" to "Grieks",
            "turkish" to "Turks", "kebab" to "Kebab", "french" to "Frans", "belgian" to "Belgisch", "regional" to "Streekkeuken", "vietnamese" to "Vietnamees", "mexican" to "Mexicaans", "spanish" to "Spaans", "tapas" to "Tapas", "lebanese" to "Libanees",
            "sandwich" to "Broodjes", "coffee_shop" to "Koffie", "ice_cream" to "IJs", "asian" to "Aziatisch", "seafood" to "Vis", "steak_house" to "Steak", "grill" to "Grill", "moroccan" to "Marokkaans", "ethiopian" to "Ethiopisch", "pancake" to "Pannenkoeken")

        /** Zoekt in het antwoord van Nominatim de plek die zo heet en het dichtst bij [at] ligt. */
        fun read(json: String, name: String, at: Point): PlaceInfo? {
            val all = JSONArray(json).let { a -> (0 until a.length()).map(a::getJSONObject) }
            val o = all.map { it to Geo.metres(at, Point(it.getDouble("lat"), it.getDouble("lon"))) }
                .filter { (o, d) -> d < 200 && o.text("name")?.let { Transit.sameStop(it, name) } == true }.minByOrNull { it.second }?.first ?: return null
            val t = o.optJSONObject("extratags") ?: JSONObject()
            fun tag(vararg keys: String) = keys.firstNotNullOfOrNull { t.text(it) }
            val a = o.optJSONObject("address") ?: JSONObject()
            val street = a.text("road")?.let { r -> listOfNotNull(r, a.text("house_number")).joinToString(" ") }
            val town = listOf("city", "town", "village", "municipality").firstNotNullOfOrNull { a.text(it) }
            val extras = t.text("cuisine")?.split(";")?.mapNotNull { CUISINES[it.trim()] }.orEmpty().take(3) + listOfNotNull(
                "Terras".takeIf { t.text("outdoor_seating") !in listOf(null, "no") }, "Afhalen".takeIf { t.text("takeaway") in listOf("yes", "only") }, "Levert aan huis".takeIf { t.text("delivery") == "yes" },
                "Vegetarisch".takeIf { t.text("diet:vegetarian") in listOf("yes", "only") }, "Rolstoeltoegankelijk".takeIf { t.text("wheelchair") == "yes" }, "Beperkt rolstoeltoegankelijk".takeIf { t.text("wheelchair") == "limited" })
            return PlaceInfo(tag("opening_hours"), tag("phone", "contact:phone", "contact:mobile")?.substringBefore(";")?.trim(),
                tag("website", "contact:website", "url")?.substringBefore(";")?.trim()?.let { if ("://" in it) it else "https://$it" }?.takeIf { it.startsWith("http") },
                listOfNotNull(street, listOfNotNull(a.text("postcode"), town).joinToString(" ").ifBlank { null }).joinToString(", ").ifBlank { null }?.let(Latin::of), extras, a.text("country_code"), area(a))
        }
        private fun area(a: JSONObject): String? = listOfNotNull(a.text("road") ?: a.text("pedestrian"), listOf("city", "town", "village", "municipality").firstNotNullOfOrNull { a.text(it) }).joinToString(", ").ifBlank { null }
        /** Straat en gemeente uit het antwoord op "wat ligt hier". */
        fun here(json: String): String? = JSONObject(json).optJSONObject("address")?.let(::area)
        private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).ifBlank { null }
    }
}

/**
 * Vraagt de gegevens van een plek op bij Nominatim, enkel als je ze aantikt.
 * Hun regels: hoogstens één vraag per seconde, met de naam van de app erbij. https://operations.osmfoundation.org/policies/nominatim/
 */
class PlaceInfos {
    private val net = OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build()
    private val known = LinkedHashMap<String, PlaceInfo?>()
    private val turn = Mutex()
    private var last = 0L

    /** In welke straat en gemeente een plek ligt, ook als Nominatim de zaak zelf niet kent. */
    suspend fun area(p: Place): String? = of(p)?.area ?: turn.withLock {
        val key = "%.5f,%.5f".format(Locale.ROOT, p.at.lat, p.at.lon)
        streets[key]?.let { return@withLock it }
        val url = "https://nominatim.openstreetmap.org/reverse".toHttpUrl().newBuilder().addQueryParameter("lat", "%.6f".format(Locale.ROOT, p.at.lat)).addQueryParameter("lon", "%.6f".format(Locale.ROOT, p.at.lon))
            .addQueryParameter("format", "jsonv2").addQueryParameter("zoom", "17").addQueryParameter("accept-language", "nl").build()
        try { PlaceInfo.here(ask(url))?.also { if (streets.size > 200) streets.clear(); streets[key] = it } } catch (_: IOException) { null } catch (_: JSONException) { null }
    }
    private val streets = HashMap<String, String>()
    /** Enkel binnen [turn]: zo blijft het bij één vraag per seconde. */
    private suspend fun ask(url: okhttp3.HttpUrl): String {
        delay((last + 1100 - System.currentTimeMillis()).coerceIn(0, 1100))
        last = System.currentTimeMillis()
        return withContext(Dispatchers.IO) { net.newCall(Request.Builder().url(url).header("User-Agent", Search.TRANSITOUS_AGENT).build()).execute().use { if (!it.isSuccessful) throw IOException("HTTP ${it.code}"); it.body!!.string() } }
    }

    suspend fun of(p: Place): PlaceInfo? {
        val key = p.name + "@" + "%.5f,%.5f".format(Locale.ROOT, p.at.lat, p.at.lon)
        return turn.withLock {
            if (key in known) return@withLock known[key]
            val d = .002
            val url = "https://nominatim.openstreetmap.org/search".toHttpUrl().newBuilder().addQueryParameter("q", p.own ?: p.name).addQueryParameter("format", "jsonv2")
                .addQueryParameter("viewbox", "%.5f,%.5f,%.5f,%.5f".format(Locale.ROOT, p.at.lon - d * 1.5, p.at.lat - d, p.at.lon + d * 1.5, p.at.lat + d)).addQueryParameter("bounded", "1")
                .addQueryParameter("extratags", "1").addQueryParameter("addressdetails", "1").addQueryParameter("accept-language", "nl").addQueryParameter("limit", "8").build()
            try {
                PlaceInfo.read(ask(url), p.own ?: p.name, p.at).also { if (known.size > 200) known.clear(); known[key] = it }
            } catch (_: IOException) { null } catch (_: JSONException) { null }
        }
    }
}

/** Zoekt de openingsuren van een zaak in Qwant. De straat erbij helpt om de juiste vestiging van een keten te vinden. */
fun hoursSearch(p: Place, area: String?): String = "https://www.qwant.com/?q=" + java.net.URLEncoder.encode(listOfNotNull(p.own ?: p.name, area, "openingsuren").joinToString(" "), "UTF-8") + "&t=web"

fun openLink(context: Context, uri: String): Boolean =
    try { context.startActivity(Intent(if (uri.startsWith("tel:")) Intent.ACTION_DIAL else Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (_: ActivityNotFoundException) { false }
