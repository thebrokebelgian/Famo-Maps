package be.thebrokebelgian.famomaps

import org.json.JSONObject

/** Hoe vol een Velo-station is, met de kleur op de kaart. */
enum class VeloLevel(val label: String, val color: Int) {
    EMPTY("Leeg", 0xD32F2F), FEW("Bijna leeg", 0xF57C00), GOOD("Genoeg fietsen", 0x2E9E4F), FULL("Vol of bijna vol", 0x1976D2), UNKNOWN("Gesloten of onbekend", 0x7A8288)
}

class VeloPlace(val id: String, val name: String, val at: Point)

/** Een station met zijn aantal fietsen en vrije plaatsen; null als het gesloten is of als we het niet weten. */
class VeloDock(val place: VeloPlace, val bikes: Int?, val free: Int?, val closed: Boolean = false) {
    val level: VeloLevel get() = when {
        bikes == null || free == null -> VeloLevel.UNKNOWN
        bikes == 0 -> VeloLevel.EMPTY
        bikes <= LOW -> VeloLevel.FEW
        free <= LOW -> VeloLevel.FULL
        else -> VeloLevel.GOOD
    }
    /** Achtsten van de ring. Helemaal leeg of vol zie je enkel als het dat ook echt is. */
    val eighths: Int get() {
        if (bikes == null || free == null || bikes == 0) return 0
        return if (free == 0) 8 else Math.round(bikes * 8f / (bikes + free)).coerceIn(1, 7)
    }
    fun detail(): String = "Velo-station, " + when {
        closed -> "gesloten"
        bikes == null || free == null -> "aantal fietsen nu niet gekend"
        else -> (if (bikes == 0) "geen fietsen" else if (bikes == 1) "1 fiets" else "$bikes fietsen") + ", " + (if (free == 0) "geen vrije plaats" else if (free == 1) "1 vrije plaats" else "$free vrije plaatsen")
    }
    private companion object { const val LOW = 3 }
}

/** Leest de open gegevens van Velo Antwerpen (GBFS 2.0). Zonder Android, dus te testen. */
object VeloFeed {
    const val ROOT = "https://gbfs.smartbike.com/antwerp/1.0/nl"
    private val CITY = Box(51.12, 4.22, 51.40, 4.54)
    private val NUMBER = Regex("^\\d+\\s*-\\s*")

    /** Van ver zie je de stations niet, dan vragen we ook niets op. */
    fun near(view: Box, zoom: Double) = zoom >= 9 && view.south < CITY.north && view.north > CITY.south && view.west < CITY.east && view.east > CITY.west

    private fun stations(json: String): List<JSONObject> = JSONObject(json).getJSONObject("data").getJSONArray("stations").let { a -> (0 until a.length()).map(a::getJSONObject) }

    /** De naam begint met het nummer van het station: "004- De Keyserlei". Dat nummer zegt niemand iets. */
    fun places(json: String): List<VeloPlace> = stations(json).map { s ->
        val name = s.getString("name").trim()
        VeloPlace(s.getString("station_id"), name.replace(NUMBER, "").ifEmpty { name }, Point(s.getDouble("lat"), s.getDouble("lon")))
    }

    fun docks(places: List<VeloPlace>, json: String): List<VeloDock> {
        val now = stations(json).associateBy { it.getString("station_id") }
        // Volgens de standaard true of false, maar oudere versies sturen 1 of 0.
        fun JSONObject.yes(key: String) = opt(key).let { it == null || it == true || it == 1 }
        return places.map { p ->
            val s = now[p.id]
            if (s == null) VeloDock(p, null, null)
            else if (!s.yes("is_installed") || !s.yes("is_renting")) VeloDock(p, null, null, closed = true)
            else VeloDock(p, s.getInt("num_bikes_available"), s.getInt("num_docks_available"))
        }
    }
}
