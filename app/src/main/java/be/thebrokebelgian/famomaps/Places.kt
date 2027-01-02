package be.thebrokebelgian.famomaps

import android.content.Context
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** Nederlandse namen voor de soorten uit OpenStreetMap. */
object Kinds {
    /** Zaken: plekken met openingsuren en klanten. */
    private val firms = mapOf(
        "restaurant" to "Restaurant", "fast_food" to "Snackbar", "cafe" to "Café", "bar" to "Bar", "pub" to "Café", "beer" to "Café", "nightclub" to "Nachtclub", "ice_cream" to "IJssalon",
        "supermarket" to "Supermarkt", "grocery" to "Voedingswinkel", "convenience" to "Buurtwinkel", "bakery" to "Bakkerij", "butcher" to "Slagerij", "greengrocer" to "Groentewinkel", "deli" to "Delicatessenzaak",
        "chocolate" to "Chocolatier", "confectionery" to "Snoepwinkel", "alcohol_shop" to "Drankwinkel", "alcohol" to "Drankwinkel", "wine" to "Wijnwinkel", "beverages" to "Drankwinkel", "department_store" to "Warenhuis", "marketplace" to "Markt",
        "shop" to "Winkel", "clothing_store" to "Kledingwinkel", "clothes" to "Kledingwinkel", "shoes" to "Schoenenwinkel", "jewelry" to "Juwelier", "gift" to "Cadeauwinkel", "interior_decoration" to "Interieurwinkel", "furniture" to "Meubelwinkel",
        "optician" to "Opticien", "cosmetics" to "Cosmeticawinkel", "beauty" to "Schoonheidssalon", "mobile_phone" to "Telefoonwinkel", "electronics" to "Elektronicawinkel", "books" to "Boekhandel", "florist" to "Bloemenwinkel", "toys" to "Speelgoedwinkel",
        "sports" to "Sportwinkel", "doityourself" to "Doe-het-zelfzaak", "hardware" to "Doe-het-zelfzaak", "bicycle" to "Fietswinkel", "antiques" to "Antiekzaak", "copyshop" to "Copyshop", "car" to "Autozaak", "car_repair" to "Garage", "music" to "Muziekwinkel", "travel_agency" to "Reisbureau",
        "office" to "Kantoor", "company" to "Bedrijf", "lawyer" to "Advocaat", "estate_agent" to "Vastgoedkantoor", "architect" to "Architect", "notary" to "Notaris", "insurance" to "Verzekeringskantoor", "employment_agency" to "Uitzendkantoor", "accountant" to "Boekhouder", "it" to "IT-bedrijf", "government" to "Overheidsdienst",
        "hairdresser" to "Kapper", "laundry" to "Wasserette", "doctors" to "Dokter", "dentist" to "Tandarts", "veterinary" to "Dierenarts", "pharmacy" to "Apotheek", "hospital" to "Ziekenhuis", "bank" to "Bank", "post_office" to "Postkantoor", "fuel" to "Tankstation",
        "hotel" to "Hotel", "hostel" to "Hostel", "guest_house" to "Gastenverblijf", "lodging" to "Overnachting", "camp_site" to "Camping", "campsite" to "Camping", "museum" to "Museum", "theatre" to "Theater", "cinema" to "Bioscoop", "gallery" to "Galerie", "art_gallery" to "Galerie", "arts_centre" to "Cultuurcentrum",
        "library" to "Bibliotheek", "attraction" to "Bezienswaardigheid", "castle" to "Kasteel", "stadium" to "Stadion", "swimming_pool" to "Zwembad", "sports_centre" to "Sportcentrum", "zoo" to "Dierentuin", "theme_park" to "Pretpark", "escape_game" to "Escaperoom", "golf" to "Golfterrein")
    private val rated = firms.values.toSet()
    fun rated(detail: String) = detail.substringBefore(",") in rated
    /** Plekken waar OpenStreetMap vaak meer over weet, zoals openingsuren. Een stad, straat of halte hoort daar niet bij. */
    fun known(detail: String) = rated(detail) || detail.substringBefore(",") in listOf("School", "Universiteit", "Park", "Gebedshuis", "Fietsverhuur", "Parking", "Toilet", "Post")
    private val names = mapOf(
        "station" to "Station", "halt" to "Halte", "tram_stop" to "Tramhalte", "bus_stop" to "Bushalte", "yard" to "Rangeerstation", "junction" to "Aansluiting",
        "city" to "Stad", "town" to "Stad", "village" to "Dorp", "hamlet" to "Gehucht", "suburb" to "Wijk", "neighbourhood" to "Buurt", "quarter" to "Wijk",
        "restaurant" to "Restaurant", "fast_food" to "Snackbar", "cafe" to "Café", "bar" to "Bar", "pub" to "Café", "supermarket" to "Supermarkt", "bakery" to "Bakkerij",
        "school" to "School", "college" to "School", "university" to "Universiteit", "hospital" to "Ziekenhuis", "pharmacy" to "Apotheek", "museum" to "Museum",
        "park" to "Park", "place_of_worship" to "Gebedshuis", "bicycle" to "Fietswinkel", "bicycle_parking" to "Fietsenstalling", "bicycle_rental" to "Fietsverhuur",
        "parking" to "Parking", "fuel" to "Tankstation", "hotel" to "Hotel", "lodging" to "Overnachting", "camp_site" to "Camping", "attraction" to "Bezienswaardigheid",
        "castle" to "Kasteel", "viewpoint" to "Uitzichtpunt", "drinking_water" to "Drinkwater", "toilets" to "Toilet", "library" to "Bibliotheek", "theatre" to "Theater",
        "cinema" to "Bioscoop", "peak" to "Top", "shop" to "Winkel", "clothing_store" to "Kledingwinkel", "bank" to "Bank", "post" to "Post", "house" to "Adres",
        "residential" to "Straat", "street" to "Straat", "locality" to "Plaats", "district" to "Wijk", "county" to "Streek", "state" to "Regio", "country" to "Land")
        .plus(firms)
    /** De eerste soort die we kennen, anders gewoon "Plek". */
    fun label(vararg kinds: String?): String = kinds.firstNotNullOfOrNull { names[it] } ?: "Plek"
}

fun distance(metres: Double): String = when {
    metres < 1000 -> "${(metres / 10).toInt() * 10}\u00A0m"
    metres < 10_000 -> "%.1f\u00A0km".format(Locale.forLanguageTag("nl-BE"), metres / 1000)
    else -> "${Math.round(metres / 1000)}\u00A0km"
}

/** Plaatsen, adressen en haltes zoeken via Transitous. */
class Search {
    private val net = OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build()

    suspend fun find(text: String, near: Point?): List<Place> = merge(parse(get(url(text, near), TRANSITOUS_AGENT)))

    private fun url(text: String, near: Point?) = "https://api.transitous.org/api/v1/geocode".toHttpUrl().newBuilder().addQueryParameter("text", text).addQueryParameter("language", "nl").apply {
        // Afgerond op een honderdste graad: genoeg om dichtbij eerst te tonen, zonder je exacte plek door te geven.
        if (near != null) { addQueryParameter("place", "%.2f,%.2f".format(Locale.ROOT, near.lat, near.lon)); addQueryParameter("placeBias", "5") }
    }.build()

    private suspend fun get(url: HttpUrl, agent: String = Tiles.AGENT): String = withContext(Dispatchers.IO) {
        net.newCall(Request.Builder().url(url).header("User-Agent", agent).build()).execute().use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
            it.body!!.string()
        }
    }

    companion object {
        /** Transitous vraagt naam, versie en een contactadres: https://transitous.org/api/ */
        const val TRANSITOUS_AGENT = "FamoMaps/${BuildConfig.VERSION_NAME} (+https://github.com/thebrokebelgian/Famo-Maps)"

        private fun JSONObject.text(key: String) = if (isNull(key)) null else optString(key).ifBlank { null }
        private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)

        fun parse(json: String): List<Place> = JSONArray(json).objects().mapNotNull { r ->
            val street = listOfNotNull(r.text("street"), r.text("houseNumber")).joinToString(" ").ifBlank { null }
            val name = (if (r.text("type") == "ADDRESS" && r.text("houseNumber") != null) street else null) ?: r.text("name") ?: street ?: return@mapNotNull null
            val areas = r.optJSONArray("areas")?.objects().orEmpty()
            val town = (areas.lastOrNull { it.optBoolean("default") } ?: areas.filter { it.optInt("adminLevel") in 7..8 }.lastOrNull())?.text("name")
            val kind = when (r.text("type")) { "STOP" -> if (r.optJSONArray("modes")?.toString()?.contains("RAIL") == true) "Station" else "Halte"; "ADDRESS" -> null; else -> r.text("category")?.let { Kinds.label(it.replace(Regex("_\\d+$"), "")) }?.takeIf { it != "Plek" } }
            val country = r.text("country")?.takeIf { it != "BE" }?.let { Locale("", it).getDisplayCountry(Locale.forLanguageTag("nl-BE")) }
            Place(Latin.of(name), listOfNotNull(kind, street?.takeIf { it != name }?.let(Latin::of), listOfNotNull(r.text("zip"), town?.let(Latin::of)).joinToString(" ").takeIf { it.isNotBlank() && it != name }, country)
                .distinct().joinToString(", "), Point(r.getDouble("lat"), r.getDouble("lon")), own = name.takeIf(Latin::foreign))
        }

        /** Dezelfde plek uit twee bronnen tonen we één keer. */
        fun merge(places: List<Place>): List<Place> = places.fold(emptyList<Place>()) { all, p ->
            if (all.any { it.name.equals(p.name, true) && Geo.metres(it.at, p.at) < 600 }) all else all + p
        }.take(10)
    }
}

/** Instellingen en bewaarde plekken, enkel op dit toestel. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("famo", Context.MODE_PRIVATE)

    private inline fun <reified T : Enum<T>> read(key: String, default: T): T = prefs.getString(key, null)?.let { v -> enumValues<T>().firstOrNull { it.name == v } } ?: default
    var theme: ThemeChoice
        get() = read("thema", ThemeChoice.SYSTEM)
        set(v) = prefs.edit().putString("thema", v.name).apply()
    var base: BaseMap
        get() = read("kaart", BaseMap.PLAIN)
        set(v) = prefs.edit().putString("kaart", v.name).apply()

    /** Gekozen Vlaamse stem; null is de beste die er is. */
    var voice: String?
        get() = prefs.getString("stem", null)
        set(v) = prefs.edit().putString("stem", v).apply()
    var speak: Boolean
        get() = prefs.getBoolean("spreken", true)
        set(v) = prefs.edit().putBoolean("spreken", v).apply()
    fun forgetGoogle() = prefs.edit().remove("zaaktab").remove("google-open").remove("reviews").apply()
    var testVersions: Boolean
        get() = prefs.getBoolean("testversies", false)
        set(v) = prefs.edit().putBoolean("testversies", v).apply()
    var updateLooked: Long
        get() = prefs.getLong("update-gekeken", 0)
        set(v) = prefs.edit().putLong("update-gekeken", v).apply()
    /** De versie waarbij je "Later" koos: die meldt de app niet opnieuw, ze blijft wel bij Instellingen staan. */
    var updateSkipped: String?
        get() = prefs.getString("update-later", null)
        set(v) = prefs.edit().putString("update-later", v).apply()
    var travel: Travel
        get() = read("vervoer", Travel.BIKE)
        set(v) = prefs.edit().putString("vervoer", v.name).apply()

    private inline fun <reified T : Enum<T>> parts(key: String): Set<T>? = prefs.getString(key, null)?.split(",")?.mapNotNull { v -> enumValues<T>().firstOrNull { it.name == v } }?.toSet()
    private fun <T : Enum<T>> text(parts: Set<T>) = parts.joinToString(",") { it.name }

    /** Voor versie 0.6 stonden fietspaden en knooppunten elk apart; die keuze blijft gelden. */
    var cycle: Pick<Cycle>
        get() = setOfNotNull(Cycle.PATHS.takeIf { prefs.getBoolean("fietspaden", true) }, Cycle.NODES.takeIf { prefs.getBoolean("knooppunten", false) })
            .let { old -> Pick(prefs.getBoolean("fietslaag", old.isNotEmpty()), parts<Cycle>("fietsdelen") ?: old) }
            // In versie 0.7.0 was Velo een eigen laag.
            .let { if (!prefs.getBoolean("velo", false)) it else Pick(true, it.shown + Cycle.VELO) }
        set(v) = prefs.edit().putBoolean("fietslaag", v.on).putString("fietsdelen", text(v.parts)).remove("velo").apply()
    var ov: Pick<Ov>
        get() = Pick(prefs.getBoolean("ovlaag", false), (parts<Ov>("ovdelen") ?: Ov.LINES.toSet())
            // Tot versie 1.0 stonden de rijdende treinen apart.
            .let { if ("LIVE" in prefs.getString("ovdelen", "")!!.split(",")) it + Ov.TRAIN else it }).let { ov ->
            // Tot versie 0.9 hoorden de rijdende treinen bij een eigen spoorlaag.
            val trains = if (prefs.contains("spoorlaag")) prefs.getBoolean("spoorlaag", false) && "TRAINS" in prefs.getString("spoordelen", "")!! else prefs.getBoolean("treinen", false)
            (if (trains) Pick(true, ov.shown + Ov.TRAIN) else ov)
                // De boten kwamen er in versie 0.15 bij; wie de laag al gebruikte, ziet ze meteen.
                .let { if (prefs.getBoolean("veren", false)) it else Pick(it.on, it.parts.ifEmpty { Ov.LINES.toSet() } + Ov.BOAT) }
        }
        set(v) = prefs.edit().putBoolean("ovlaag", v.on).putString("ovdelen", text(v.parts)).putBoolean("veren", true).remove("spoorlaag").remove("spoordelen").remove("treinen").apply()
    var auto: Pick<Auto>
        get() = Pick(prefs.getBoolean("autolaag", false), parts<Auto>("autodelen") ?: Auto.entries.toSet())
        set(v) = prefs.edit().putBoolean("autolaag", v.on).putString("autodelen", text(v.parts)).apply()
    var spots: Pick<Venue>
        get() = Pick(prefs.getBoolean("zaken", false), parts<Venue>("zaakdelen") ?: Venue.entries.toSet())
        set(v) = prefs.edit().putBoolean("zaken", v.on).putString("zaakdelen", text(v.parts)).apply()
    var depth: Boolean
        get() = prefs.getBoolean("driedee", false)
        set(v) = prefs.edit().putBoolean("driedee", v).apply()
    var avoid: Set<Avoid>
        get() = parts<Avoid>("vermijden") ?: emptySet()
        set(v) = prefs.edit().putString("vermijden", text(v)).apply()
    var relief: Set<Relief>
        get() = parts<Relief>("relief") ?: Relief.entries.toSet()
        set(v) = prefs.edit().putString("relief", text(v)).apply()
    var transit: TransitChoice
        // Tot versie 0.14 kon je enkel autocars uitsluiten.
        get() = TransitChoice(prefs.getBoolean("ov-fiets", false), parts<Ride>("ov-zonder") ?: if (prefs.getBoolean("ov-autocar", true)) emptySet() else setOf(Ride.COACH), prefs.getInt("ov-speling", 0))
        set(v) = prefs.edit().putBoolean("ov-fiets", v.bike).putString("ov-zonder", text(v.skip)).remove("ov-autocar").putInt("ov-speling", v.slack).apply()

    /** Laatste beeld van de kaart: breedte, lengte en zoom. Eerste keer: heel België. */
    var view: Triple<Double, Double, Double>
        get() = prefs.getString("beeld", null)?.split(";")?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 3 }?.let { Triple(it[0], it[1], it[2]) } ?: Triple(50.75, 4.45, 7.2)
        set(v) = prefs.edit().putString("beeld", "${v.first};${v.second};${v.third}").apply()

    var places: List<Place>
        get() = decode(prefs.getString("plekken", null) ?: "[]")
        set(v) = prefs.edit().putString("plekken", encode(v)).apply()

    companion object {
        fun encode(places: List<Place>): String = JSONArray(places.map {
            JSONObject().put("id", it.id).put("naam", it.name).put("detail", it.detail).put("lat", it.at.lat).put("lon", it.at.lon).put("eigen", it.own ?: JSONObject.NULL)
        }).toString()
        fun decode(json: String): List<Place> = JSONArray(json).let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.map { o -> val name = o.getString("naam"); Place(Latin.of(name), o.getString("detail"), Point(o.getDouble("lat"), o.getDouble("lon")), o.getLong("id"), if (o.isNull("eigen")) name.takeIf(Latin::foreign) else o.getString("eigen")) }
        }
    }
}
