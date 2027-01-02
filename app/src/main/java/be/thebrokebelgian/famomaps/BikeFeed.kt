package be.thebrokebelgian.famomaps

import org.json.JSONObject

/** Hoe vol een station met deelfietsen is, met de kleur op de kaart. */
enum class BikeLevel(val label: String, val color: Int) {
    EMPTY("Leeg", 0xD32F2F), FEW("Bijna leeg", 0xF57C00), GOOD("Genoeg fietsen", 0x2E9E4F), FULL("Vol of bijna vol", 0x1976D2), UNKNOWN("Gesloten of onbekend", 0x7A8288)
}

/** [system]: hoe het deelfietssysteem heet, zoals "Villo!". */
class BikePlace(val id: String, val name: String, val at: Point, val system: String)

/** Een station met zijn aantal fietsen en vrije plaatsen; null als het gesloten is of als we het niet weten. */
class BikeDock(val place: BikePlace, val bikes: Int?, val free: Int?, val closed: Boolean = false) {
    val level: BikeLevel get() = when {
        bikes == null -> BikeLevel.UNKNOWN
        bikes == 0 -> BikeLevel.EMPTY
        bikes <= LOW -> BikeLevel.FEW
        free != null && free <= LOW -> BikeLevel.FULL
        else -> BikeLevel.GOOD
    }
    /** Achtsten van de ring. Helemaal leeg of vol zie je enkel als het dat ook echt is. Zonder gekende vrije plaatsen is de ring één kleur. */
    val eighths: Int get() {
        if (bikes == null || free == null || bikes == 0) return 0
        return if (free == 0) 8 else Math.round(bikes * 8f / (bikes + free)).coerceIn(1, 7)
    }
    fun detail(): String = place.system + ", " + when {
        closed -> "gesloten"
        bikes == null -> "aantal fietsen nu niet gekend"
        else -> (if (bikes == 0) "geen fietsen" else if (bikes == 1) "1 fiets" else "$bikes fietsen") + (if (free == null) "" else if (free == 0) ", geen vrije plaats" else if (free == 1) ", 1 vrije plaats" else ", $free vrije plaatsen")
    }
    private companion object { const val LOW = 3 }
}

/** Leest open gegevens over deelfietsen: rechtstreeks van de uitbater (GBFS), of gebundeld door Transitous. Zonder Android, dus te testen. */
object BikeFeed {
    /** Systemen die we rechtstreeks vragen, omdat Transitous ze niet heeft of de vrije plaatsen niet doorgeeft. */
    class Source(val name: String, val root: String, private val area: Box) {
        /** Van ver zie je de stations niet, dan vragen we ook niets op. */
        fun near(view: Box, zoom: Double) = zoom >= 9 && view.south < area.north && view.north > area.south && view.west < area.east && view.east > area.west
    }
    val SOURCES = listOf(
        Source("Velo Antwerpen", "https://gbfs.smartbike.com/antwerp/1.0/nl", Box(51.12, 4.22, 51.40, 4.54)),
        Source("Villo!", "https://api.cyclocity.fr/contracts/bruxelles/gbfs/v2", Box(50.74, 4.22, 50.94, 4.52)),
        Source("vel'OH!", "https://api.cyclocity.fr/contracts/luxembourg/gbfs/v2", Box(49.52, 6.00, 49.72, 6.32)),
    )

    private fun stations(json: String): List<JSONObject> = JSONObject(json).getJSONObject("data").getJSONArray("stations").let { a -> (0 until a.length()).map(a::getJSONObject) }

    fun places(json: String, system: String): List<BikePlace> = stations(json).map { s ->
        BikePlace(s.getString("station_id"), name(s.optString("name")) ?: name(s.optString("address")) ?: "Station", Point(s.getDouble("lat"), s.getDouble("lon")), system)
    }

    fun docks(places: List<BikePlace>, json: String): List<BikeDock> {
        val now = stations(json).associateBy { it.getString("station_id") }
        // Volgens de standaard true of false, maar oudere versies sturen 1 of 0.
        fun JSONObject.yes(key: String) = opt(key).let { it == null || it == true || it == 1 }
        return places.map { p ->
            val s = now[p.id]
            if (s == null) BikeDock(p, null, null)
            else if (!s.yes("is_installed") || !s.yes("is_renting")) BikeDock(p, null, null, closed = true)
            else BikeDock(p, s.getInt("num_bikes_available"), s.optInt("num_docks_available", -1).takeIf { it >= 0 })
        }
    }

    private val SMALL = setOf("de", "la", "le", "les", "du", "des", "en", "et", "van", "der", "den", "het", "aan", "op", "à", "au", "aux", "sur")
    private val ROMAN = Regex("[IVX]+")
    /** "007 - PARC / PARK" wordt "Park": zonder het nummer, in het Nederlands waar er twee talen staan, en niet in hoofdletters. Null als er niets overblijft. */
    fun name(raw: String): String? {
        val text = raw.trim().let { it.replace(Regex("^#?\\d+\\s*-\\s*"), "").ifEmpty { it } }.split(" / ").last().trim()
        if (text.isEmpty()) return null
        if (text.any { it.isLowerCase() } || text.none { it.isLetter() }) return text
        var first = true
        return Regex("\\p{L}+").replace(text) { m ->
            val w = m.value.lowercase(); val start = first; first = false
            // "XIII" blijft staan; de D van "Place D'Armes" en "N.D." ook.
            if (ROMAN.matches(m.value) && m.value.length > 1) m.value else if (!start && w in SMALL) w else w.replaceFirstChar { it.uppercase() }
        }
    }

    // Transitous
    /** Systemen waarvan de fietsen los op straat staan: de bron geeft daar elke parkeerplek als station, met duizenden in één stad. Plus wat we rechtstreeks vragen. */
    private val LOOSE = Regex("\\b(lime|dott|tier|voi|pony|bolt|bird|zeus|ryde|lastenr[aä]d\\w*|lastenfahrr[aä]d\\w*)\\b", RegexOption.IGNORE_CASE)
    private val OWN = setOf("be-villo-brussels", "lu-velOH")
    private val BETTER = mapOf("fr-velib-velos-et-bornes-disponibilite-temps-reel" to "Vélib'")

    /** Welke systemen met vaste stations er in beeld zijn, met hun naam. */
    fun systems(json: String): Map<String, String> = JSONObject(json).optJSONArray("providers").let { a -> if (a == null) emptyList() else (0 until a.length()).map(a::getJSONObject) }.filter { p ->
        val kinds = p.optJSONArray("formFactors"); val bikes = kinds != null && (0 until kinds.length()).any { kinds.optString(it) == "BICYCLE" }
        bikes && p.getString("id") !in OWN && !LOOSE.containsMatchIn(p.optString("name")) && !LOOSE.containsMatchIn(p.getString("id").substringAfter('-').replace('-', ' '))
    }.associate { it.getString("id") to (BETTER[it.getString("id")] ?: it.optString("name").ifBlank { "Deelfietsen" }) }

    fun shared(json: String, systems: Map<String, String>): List<BikeDock> = JSONObject(json).optJSONArray("stations").let { a -> if (a == null) emptyList() else (0 until a.length()).map(a::getJSONObject) }.mapNotNull { s ->
        val id = s.getString("providerId"); val system = systems[id] ?: return@mapNotNull null
        val place = BikePlace("$id ${s.getString("id")}", name(s.optString("name")) ?: "Station", Point(s.getDouble("lat"), s.getDouble("lon")), system)
        if (!s.optBoolean("isRenting", true)) BikeDock(place, null, null, closed = true)
        else BikeDock(place, s.getInt("numVehiclesAvailable"), s.optJSONObject("vehicleDocksAvailable")?.takeIf { it.length() > 0 }?.let { o -> o.keys().asSequence().sumOf { o.optInt(it) } })
    }
}
