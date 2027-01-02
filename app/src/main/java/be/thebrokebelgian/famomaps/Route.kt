package be.thebrokebelgian.famomaps

import kotlin.math.abs
import org.json.JSONObject

enum class Travel(val label: String, val glyph: Glyph) { BIKE("Fiets", Glyph.BIKE), FOOT("Te voet", Glyph.WALK), CAR("Auto", Glyph.CAR), TRANSIT("OV", Glyph.TRAIN) }

/** Hoe een route gekozen wordt. [profile] is de naam van het BRouter-profiel. */
enum class Flavour(val travel: Travel, val label: String, val profile: String) {
    BIKE_BALANCED(Travel.BIKE, "Aanbevolen", "trekking"),
    BIKE_CALM(Travel.BIKE, "Rustig", "safety"),
    BIKE_PAVED(Travel.BIKE, "Vlot, verhard", "fastbike"),
    BIKE_NODES(Travel.BIKE, "Knooppunten", "knoop"),
    FOOT_PATHS(Travel.FOOT, "Wandelpaden", "hiking-mountain"),
    FOOT_SHORT(Travel.FOOT, "Kortste", "shortest"),
    /** De auto rijdt met Valhalla, niet met BRouter: het eerste is de snelste, de andere zijn keuzes die weinig trager zijn. */
    CAR_BEST(Travel.CAR, "Snelste", ""), CAR_SECOND(Travel.CAR, "Andere weg", ""), CAR_THIRD(Travel.CAR, "Nog een andere weg", ""),
    /** Een rit met het openbaar vervoer, tijdens de begeleiding. */
    RIDE(Travel.TRANSIT, "Rit", "");
    companion object { fun of(t: Travel) = entries.filter { it.travel == t } }
}

enum class Side(val words: String) {
    LEFT("links"), SLIGHT_LEFT("licht links"), SHARP_LEFT("scherp links"), KEEP_LEFT("hou links aan"),
    RIGHT("rechts"), SLIGHT_RIGHT("licht rechts"), SHARP_RIGHT("scherp rechts"), KEEP_RIGHT("hou rechts aan"),
    AROUND("keer om"), ROUNDABOUT("rondpunt"), ARRIVE("aankomst"),
    // Enkel voor de auto
    EXIT("neem de afrit"), EXIT_LEFT("neem links de afrit"), RAMP_RIGHT("neem rechts de oprit"), RAMP_LEFT("neem links de oprit"), STRAIGHT("rij rechtdoor"), FERRY("neem de veerboot");

    companion object {
        /** Nummers uit BRouter. Rechtdoor en wat we niet kennen levert geen instructie op. */
        fun of(code: Int): Side? = when (code) {
            2 -> LEFT; 3 -> SLIGHT_LEFT; 4 -> SHARP_LEFT; 5 -> RIGHT; 6 -> SLIGHT_RIGHT; 7 -> SHARP_RIGHT; 8 -> KEEP_LEFT; 9 -> KEEP_RIGHT
            10, 11, 15 -> AROUND; 13, 14 -> ROUNDABOUT
            else -> null
        }
    }
}

/** Eén afslag, op [at] meter van de start. */
data class Turn(val side: Side, val at: Double, val index: Int, val exit: Int = 0, val street: String? = null,
                /** Plaatsen op het bord. */ val toward: String? = null, /** Nummer van de afrit. */ val number: String? = null, val lanes: List<Lane> = emptyList()) {
    /** "Links, Kraanlei" of "Op het rondpunt de 2e afslag, Kouter". */
    fun text(): String {
        val what = if (side == Side.ROUNDABOUT) if (exit > 0) "op het rondpunt de ${exit}e afslag" else "over het rondpunt" else side.words.replace("de afrit", if (number != null) "afrit $number" else "de afrit")
        return what.replaceFirstChar { it.uppercase() } + (if (street != null) ", $street" else "") + if (toward != null) (if (street != null) " richting " else ", richting ") + toward else ""
    }
}

enum class WayKind(val bike: String, val foot: String) {
    PATH("Fietspad", "Pad"), CALM("Autoluw", "Autoluw"), STREET("Woonstraat", "Straat"), TRAFFIC("Verkeersweg", "Verkeersweg"), FERRY("Veer", "Veer")
}

class Route(val points: List<Point>, val heights: FloatArray, val turns: List<Turn>, val ascent: Int, seconds: Int, val flavour: Flavour,
            /** Meters per soort weg. */ val ways: Map<WayKind, Int>, val busy: Int, val unpaved: Int) {
    /** Afstand van de start tot elk punt. */
    val along: DoubleArray = DoubleArray(points.size).also { a -> for (i in 1 until points.size) a[i] = a[i - 1] + Geo.metres(points[i - 1], points[i]) }
    val length: Double get() = along.last()
    /** Fietsknooppunten onderweg, alleen bij een knooppuntenroute. */
    var nodes: List<NodeMark> = emptyList(); private set
    fun with(marks: List<NodeMark>) = apply { nodes = marks }
    /** Rijtijd per stuk en waarlangs de route gaat, alleen bij de auto. */
    var paces: List<Pace> = emptyList(); private set
    var via: String? = null; private set
    fun paced(p: List<Pace>, road: String?) = apply { paces = p; via = road }
    /** Snelwegen met een A-nummer op de route, om in Duitsland per weg de files op te vragen. */
    var highways: Set<String> = emptySet(); private set
    fun along(roads: Set<String>) = apply { highways = roads }
    /** Waarover de autoroute gaat, en door welke lage-emissiezones. */
    var uses: Set<Avoid> = emptySet(); private set
    var zones: List<String> = emptyList(); private set
    fun using(what: Set<Avoid>, through: List<String> = zones) = apply { uses = what; zones = through }
    /** Rijtijd van [along] tot het einde, zonder files. Een snelweg gaat vlugger dan de straten erna. */
    fun secondsFrom(along: Double): Int = if (length <= 0) 0 else if (paces.isEmpty()) (seconds * (length - along).coerceAtLeast(0.0) / length).toInt()
        else paces.sumOf { p -> if (p.to <= along) 0.0 else p.seconds * (p.to - maxOf(along, p.from)) / (p.to - p.from) }.toInt()
    // BRouter rekent met een vlotte fietser zonder stops, ruim 21 km/u in de stad. Met 1,2 komen we op een gewoon tempo.
    val seconds: Int = if (flavour.travel == Travel.BIKE) (seconds * 1.2).toInt() else seconds

    val box: Box get() = Box(points.minOf { it.lat }, points.minOf { it.lon }, points.maxOf { it.lat }, points.maxOf { it.lon })
    val climbs: Boolean get() = ascent >= 40 || heights.isNotEmpty() && heights.max() - heights.min() >= 40

    fun named(names: Map<Int, String>) = if (flavour.travel == Travel.CAR) this else Route(points, heights, turns.mapIndexed { i, t ->
        // Wie links aanhoudt in dezelfde straat, hoeft die naam niet opnieuw te horen.
        val before = turns.take(i).lastOrNull { names[it.index] != null }?.let { names[it.index] }
        t.copy(street = names[t.index]?.takeUnless { it == before && t.side in listOf(Side.KEEP_LEFT, Side.KEEP_RIGHT) })
    }, ascent, 0, flavour, ways, busy, unpaved, seconds).with(nodes)
    private constructor(points: List<Point>, heights: FloatArray, turns: List<Turn>, ascent: Int, zero: Int, flavour: Flavour, ways: Map<WayKind, Int>, busy: Int, unpaved: Int, total: Int)
        : this(points, heights, turns, ascent, if (flavour.travel == Travel.BIKE) Math.round(total / 1.2).toInt() + zero else total + zero, flavour, ways, busy, unpaved)

    /** Het stuk van de lijn tussen [from] en [to] meter van de start. */
    fun part(from: Double, to: Double): List<Point> = listOf(pointAt(from)) + points.indices.filter { along[it] > from && along[it] < to }.map(points::get) + pointAt(to)

    /** Punt op [metres] van de start. */
    fun pointAt(metres: Double): Point {
        val m = metres.coerceIn(0.0, length)
        var i = along.binarySearch(m).let { if (it < 0) -it - 2 else it }.coerceIn(0, maxOf(0, points.size - 2))
        while (i < points.size - 2 && along[i + 1] <= m) i++
        if (points.size < 2) return points.first()
        val span = along[i + 1] - along[i]
        val f = if (span > 0) (m - along[i]) / span else 0.0
        return Point(points[i].lat + f * (points[i + 1].lat - points[i].lat), points[i].lon + f * (points[i + 1].lon - points[i].lon))
    }
    /** Rijrichting op [metres], in graden vanaf het noorden. Kijkt een eindje vooruit, zodat kleine knikjes de kaart niet laten draaien. */
    fun bearingAt(metres: Double, ahead: Double = 12.0): Double {
        val a = minOf(metres, length - 1.0)
        return Geo.bearing(pointAt(a), pointAt(a + ahead))
    }

    companion object {
        /** Leest het GeoJSON-antwoord van BRouter, van het toestel of van de server: beide geven hetzelfde. */
        fun parse(json: String, flavour: Flavour): Route {
            val feature = JSONObject(json).getJSONArray("features").getJSONObject(0)
            val p = feature.getJSONObject("properties")
            val c = feature.getJSONObject("geometry").getJSONArray("coordinates")
            val points = ArrayList<Point>(c.length())
            val heights = FloatArray(c.length())
            var known = 0f
            for (i in 0 until c.length()) {
                val v = c.getJSONArray(i)
                points += Point(v.getDouble(1), v.getDouble(0))
                if (v.length() > 2) known = v.getDouble(2).toFloat()
                heights[i] = known
            }
            require(points.size >= 2) { "Lege route" }
            val along = DoubleArray(points.size)
            for (i in 1 until points.size) along[i] = along[i - 1] + Geo.metres(points[i - 1], points[i])
            val hints = p.optJSONArray("voicehints")
            val turns = (0 until (hints?.length() ?: 0)).mapNotNull { i ->
                val h = hints!!.getJSONArray(i)
                val index = h.getInt(0).coerceIn(0, points.size - 1)
                Side.of(h.getInt(1))?.let { Turn(it, along[index], index, abs(h.getInt(2))) }
            } + Turn(Side.ARRIVE, along.last(), points.size - 1)

            val ways = LinkedHashMap<WayKind, Int>()
            var busy = 0
            var unpaved = 0
            val rows = p.optJSONArray("messages")
            if (rows != null && rows.length() > 1) {
                val head = rows.getJSONArray(0).let { r -> (0 until r.length()).map(r::getString) }
                val distance = head.indexOf("Distance"); val tags = head.indexOf("WayTags")
                for (i in 1 until rows.length()) {
                    val r = rows.getJSONArray(i)
                    val m = r.getString(distance).toIntOrNull() ?: continue
                    val t = r.getString(tags).split(" ").mapNotNull { kv -> kv.split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
                    val kind = kind(t)
                    ways[kind] = (ways[kind] ?: 0) + m
                    if (busy(t)) busy += m
                    if (unpaved(t)) unpaved += m
                }
            }
            return Route(points, heights, turns, p.optString("filtered ascend", "0").toIntOrNull() ?: 0, p.optString("total-time", "0").toDoubleOrNull()?.toInt() ?: 0,
                flavour, WayKind.entries.mapNotNull { k -> ways[k]?.let { k to it } }.toMap(), busy, unpaved)
        }

        fun kind(t: Map<String, String>): WayKind {
            val h = t["highway"].orEmpty().removeSuffix("_link")
            return when {
                t["route"] == "ferry" -> WayKind.FERRY
                h in setOf("cycleway", "path", "track", "footway", "steps", "bridleway") -> WayKind.PATH
                h in setOf("living_street", "pedestrian", "service") || t["cyclestreet"] == "yes" || t["bicycle_road"] == "yes" -> WayKind.CALM
                h in setOf("tertiary", "secondary", "primary", "trunk", "motorway") -> WayKind.TRAFFIC
                else -> WayKind.STREET
            }
        }
        /** Drukke weg zonder eigen fietspad ernaast. */
        fun busy(t: Map<String, String>) = t["highway"].orEmpty().removeSuffix("_link") in setOf("primary", "secondary", "trunk") &&
            listOf("cycleway", "cycleway:right", "cycleway:left", "cycleway:both").none { t[it] in setOf("track", "separate") }
        fun unpaved(t: Map<String, String>): Boolean {
            val s = t["surface"]
            if (s != null) return s in setOf("unpaved", "ground", "dirt", "grass", "gravel", "fine_gravel", "compacted", "sand", "earth", "mud", "pebblestone", "woodchips", "grass_paver")
            return t["highway"] == "track" && t["tracktype"] != "grade1"
        }
    }
}
