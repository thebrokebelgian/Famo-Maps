package be.thebrokebelgian.famomaps

import org.json.JSONArray
import org.json.JSONObject

/** Een stuk van een autoroute met zijn eigen vlotte rijtijd. */
class Pace(val from: Double, val to: Double, val seconds: Double, val highway: Boolean) {
    /** Meter per seconde. */
    val speed: Double get() = if (seconds > 0) (to - from) / seconds else 0.0
}

/** Eén rijstrook voor een afslag. [side] is waar ze heen wijst, [good] of je er moet zijn. */
data class Lane(val side: Side, val good: Boolean)

/** Autoroutes van Valhalla, op de openbare server van FOSSGIS. Zonder Android, dus te testen. */
object Drive {
    const val URL = "https://valhalla1.openstreetmap.de/route"

    /** [avoid]: plekken op afgesloten wegen. [others]: hoeveel andere routes erbij mogen. Met [hard] liever geen route dan één over een weg die je wil vermijden; niet elke server staat dat toe. */
    fun question(from: Point, to: Point, heading: Int?, avoid: List<Point>, others: Int = 2, skip: Set<Avoid> = emptySet(), hard: Boolean = false): String {
        fun place(p: Point) = JSONObject().put("lat", p.lat).put("lon", p.lon)
        return JSONObject().put("locations", JSONArray().put(place(from).apply { if (heading != null) put("heading", heading).put("heading_tolerance", 60) }).put(place(to)))
            .put("costing", "auto").put("units", "kilometers").put("language", "nl-NL").put("turn_lanes", true).put("alternates", others)
            .apply {
                val auto = JSONObject()
                mapOf(Avoid.HIGHWAYS to ("use_highways" to "exclude_highways"), Avoid.TOLLS to ("use_tolls" to "exclude_tolls"), Avoid.FERRIES to ("use_ferry" to "exclude_ferries"))
                    .forEach { (what, keys) -> if (what in skip) { auto.put(keys.first, 0); if (hard) auto.put(keys.second, true) } }
                if (auto.length() > 0) put("costing_options", JSONObject().put("auto", auto))
            }
            .apply { if (avoid.isNotEmpty()) put("exclude_locations", JSONArray(avoid.map(::place))) }.toString()
    }

    /** De beste route eerst, zoals de server ze geeft. */
    fun parse(json: String): List<Route> {
        val o = JSONObject(json)
        val more = o.optJSONArray("alternates")
        val trips = listOf(o.getJSONObject("trip")) + (0 until (more?.length() ?: 0)).mapNotNull { more!!.getJSONObject(it).optJSONObject("trip") }
        return trips.zip(Flavour.of(Travel.CAR)).map { (t, f) -> route(t, f) }
    }

    private fun route(trip: JSONObject, flavour: Flavour): Route {
        val leg = trip.getJSONArray("legs").getJSONObject(0)
        val points = Polyline.decode(leg.getString("shape"), 6)
        require(points.size >= 2) { "Lege route" }
        val along = DoubleArray(points.size)
        for (i in 1 until points.size) along[i] = along[i - 1] + Geo.metres(points[i - 1], points[i])
        val steps = leg.getJSONArray("maneuvers").let { a -> (0 until a.length()).map(a::getJSONObject) }
        fun JSONObject.spot(key: String) = optInt(key).coerceIn(0, points.size - 1)
        val turns = steps.mapNotNull { m -> turn(m, m.spot("begin_shape_index"), along) } + Turn(Side.ARRIVE, along.last(), points.size - 1)
        val paces = steps.map { m -> Pace(along[m.spot("begin_shape_index")], along[m.spot("end_shape_index")], m.optDouble("time", 0.0), m.optBoolean("highway")) }.filter { it.to > it.from }
        // Waar de route vooral langs loopt: daaraan herken je ze.
        val roads = LinkedHashMap<String, Double>()
        steps.forEach { m -> road(m.optJSONArray("street_names"))?.let { r -> roads[r] = (roads[r] ?: 0.0) + m.optDouble("length", 0.0) } }
        val total = trip.getJSONObject("summary").optDouble("length", 0.0)
        val via = roads.filterValues { it > total * .12 }.entries.sortedByDescending { it.value }.take(2).map { it.key }.let { top -> roads.keys.filter { it in top } }
        return Route(points, FloatArray(points.size), turns, 0, trip.getJSONObject("summary").optDouble("time", 0.0).toInt(), flavour, emptyMap(), 0, 0)
            .paced(paces, via.joinToString(" en ").ifEmpty { null })
            .along(steps.flatMap { m -> m.optJSONArray("street_names").let { a -> (0 until (a?.length() ?: 0)).mapNotNull { number(a!!.getString(it)) } } }.filter { it.startsWith("A") }.toSet())
            .using(trip.getJSONObject("summary").let { s -> setOfNotNull(Avoid.HIGHWAYS.takeIf { s.optBoolean("has_highway") }, Avoid.TOLLS.takeIf { s.optBoolean("has_toll") }, Avoid.FERRIES.takeIf { s.optBoolean("has_ferry") }) })
    }

    private fun turn(m: JSONObject, index: Int, along: DoubleArray): Turn? {
        val side = when (m.optInt("type")) {
            9 -> Side.SLIGHT_RIGHT; 10 -> Side.RIGHT; 11 -> Side.SHARP_RIGHT; 12, 13 -> Side.AROUND; 14 -> Side.SHARP_LEFT; 15 -> Side.LEFT; 16 -> Side.SLIGHT_LEFT
            18 -> Side.RAMP_RIGHT; 19 -> Side.RAMP_LEFT; 20 -> Side.EXIT; 21 -> Side.EXIT_LEFT; 17, 22 -> Side.STRAIGHT; 23 -> Side.KEEP_RIGHT; 24 -> Side.KEEP_LEFT
            26 -> Side.ROUNDABOUT; 28 -> Side.FERRY
            else -> return null
        }
        val sign = m.optJSONObject("sign")
        fun sign(key: String) = sign?.optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull { a.getJSONObject(it).optString("text").trim().ifEmpty { null } } }.orEmpty()
        val branch = sign("exit_branch_elements").mapNotNull(::number).let { all -> all.firstOrNull { it.startsWith("E") } ?: all.firstOrNull() }
        val toward = sign("exit_toward_elements").filter { number(it) == null }.distinct().take(2).joinToString(" en ").ifEmpty { null }
        return Turn(side, along[index], index, m.optInt("roundabout_exit_count"), if (sign == null || branch == null && toward == null) road(m.optJSONArray("street_names")) else branch,
            toward, sign("exit_number_elements").firstOrNull(), lanes(m.optJSONArray("lanes")))
    }

    private val NUMBER = Regex("^([AENRB]) ?(\\d{1,3}[a-z]?)$")
    /** "E 40" wordt "E40"; null als het geen wegnummer is. */
    fun number(text: String): String? = NUMBER.find(text.trim())?.let { it.groupValues[1] + it.groupValues[2] }
    /** De naam zoals je ze zegt: een Europees nummer voor een snelweg, anders de straatnaam, anders het nummer. */
    private fun road(names: JSONArray?): String? {
        val all = (0 until (names?.length() ?: 0)).map { Latin.of(names!!.getString(it).trim()) }.filter { it.isNotEmpty() }
        val numbers = all.mapNotNull(::number)
        return numbers.firstOrNull { it.startsWith("E") } ?: all.firstOrNull { number(it) == null } ?: numbers.firstOrNull()
    }

    /** Enkel als er iets te kiezen valt: staan alle stroken goed, dan zegt het beeld niets. */
    private fun lanes(a: JSONArray?): List<Lane> {
        val all = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }.mapNotNull { l ->
            val active = l.optInt("active"); val good = active or l.optInt("valid")
            arrow(if (active != 0) active else if (good != 0) good else l.optInt("directions"))?.let { Lane(it, good != 0) }
        }
        return if (all.size in 2..8 && all.any { it.good } && all.any { !it.good }) all else emptyList()
    }
    private fun arrow(mask: Int): Side? = listOf(2 to Side.STRAIGHT, 64 to Side.RIGHT, 32 to Side.SLIGHT_RIGHT, 128 to Side.SHARP_RIGHT, 8 to Side.LEFT, 16 to Side.SLIGHT_LEFT, 4 to Side.SHARP_LEFT, 1024 to Side.SLIGHT_RIGHT, 512 to Side.SLIGHT_LEFT, 256 to Side.AROUND, 1 to Side.STRAIGHT)
        .firstOrNull { mask and it.first != 0 }?.second
}

/** Gecodeerde lijn, zoals Google ze bedacht: telkens het verschil met het vorige punt. */
object Polyline {
    fun decode(s: String, precision: Int): List<Point> {
        val out = ArrayList<Point>()
        val scale = Math.pow(10.0, precision.toDouble())
        var i = 0; var lat = 0L; var lon = 0L
        fun next(): Long { var r = 0L; var shift = 0; while (true) { val b = s[i++].code - 63; r = r or ((b and 31).toLong() shl shift); shift += 5; if (b < 32) break }; return if (r and 1L != 0L) (r shr 1).inv() else r shr 1 }
        while (i < s.length) { lat += next(); lon += next(); out += Point(lat / scale, lon / scale) }
        return out
    }
}
