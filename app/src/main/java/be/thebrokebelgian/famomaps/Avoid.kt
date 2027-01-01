package be.thebrokebelgian.famomaps

import org.json.JSONArray

/** Wat je met de auto liever vermijdt. */
enum class Avoid(val label: String, val detail: String, /** In een zin: "zonder ...". */ val one: String) {
    HIGHWAYS("Snelwegen", "Vaak een stuk trager", "snelweg"),
    TOLLS("Tolwegen", "Zoals in Frankrijk, en de Liefkenshoektunnel", "tolweg"),
    FERRIES("Veerponten", "Ook gratis veren over een rivier", "veerpont"),
    LEZ("Lage-emissiezones", "België, Nederland, Duitsland, Frankrijk", "lage-emissiezone")
}

/** Een lage-emissiezone. [rings] zijn randen; een gat in de zone is ook een rand. */
class Zone(val name: String, private val rings: List<List<Point>>) {
    private val box = Box(rings.minOf { r -> r.minOf { it.lat } }, rings.minOf { r -> r.minOf { it.lon } }, rings.maxOf { r -> r.maxOf { it.lat } }, rings.maxOf { r -> r.maxOf { it.lon } })
    fun near(b: Box) = box.south < b.north && box.north > b.south && box.west < b.east && box.east > b.west

    operator fun contains(p: Point): Boolean {
        if (p.lat !in box.south..box.north || p.lon !in box.west..box.east) return false
        var inside = false
        for (r in rings) for (i in r.indices) {
            val a = r[i]; val b = r[if (i == 0) r.lastIndex else i - 1]
            if ((a.lat > p.lat) != (b.lat > p.lat) && p.lon < (b.lon - a.lon) * (p.lat - a.lat) / (b.lat - a.lat) + a.lon) inside = !inside
        }
        return inside
    }
}

class Zones(val all: List<Zone>) {
    /** Een stuk van een route binnen een zone, in meter van de start. */
    class Visit(val zone: Zone, val from: Double, val to: Double)

    fun at(p: Point): List<Zone> = all.filter { p in it }

    /** Waar [route] door een zone rijdt. Een snelweg telt niet: die ligt haast overal buiten de zone, ook al loopt de rand op de kaart er soms overheen. */
    fun visits(route: Route): List<Visit> {
        val near = all.filter { it.near(route.box) }
        if (near.isEmpty()) return emptyList()
        val out = ArrayList<Visit>()
        for (z in near) {
            var start = -1.0; var m = 0.0; var pace = 0
            fun end(at: Double) { if (start >= 0 && at - start >= SHORT) out += Visit(z, start, at); start = -1.0 }
            while (m < route.length) {
                while (pace < route.paces.lastIndex && route.paces[pace].to < m) pace++
                val fast = route.paces.getOrNull(pace)?.highway == true
                if (!fast && route.pointAt(m) in z) { if (start < 0) start = m } else end(m)
                m += STEP
            }
            end(route.length)
        }
        return out.sortedBy { it.from }
    }

    companion object {
        private const val STEP = 25.0
        /** Korter is geen doortocht maar een onnauwkeurige rand. */
        private const val SHORT = 100.0

        fun read(json: String) = Zones(JSONArray(json).let { a -> (0 until a.length()).map(a::getJSONArray) }.map { z ->
            val rings = z.getJSONArray(1)
            Zone(z.getString(0), (0 until rings.length()).map { k -> rings.getJSONArray(k).let { r -> (0 until r.length() / 2).map { Point(r.getDouble(2 * it), r.getDouble(2 * it + 1)) } } }.filter { it.size >= 3 })
        }.filter { forCars(it.name) })
        /** Nederlandse zones die ook voor personenauto's gelden (milieuzones.nl; Eindhoven sinds 1 januari 2027). De rest daar is voor vrachtwagens, bestelwagens of brommers. */
        private val DUTCH = setOf("Amsterdam", "Arnhem", "Den Haag", "Utrecht", "Eindhoven")
        private fun forCars(name: String) = if (name.startsWith("Milieuzone ")) name.removePrefix("Milieuzone ") in DUTCH else !name.startsWith("LKW")
        /** Punten op een doortocht om de volgende keer te mijden: vlak na de rand en daarna om de paar honderd meter. */
        fun block(route: Route, v: Visit): List<Point> = generateSequence(v.from + 30) { it + 400 }.takeWhile { it < v.to - 15 }.take(12).map(route::pointAt).toList().ifEmpty { listOf(route.pointAt((v.from + v.to) / 2)) }
    }
}
