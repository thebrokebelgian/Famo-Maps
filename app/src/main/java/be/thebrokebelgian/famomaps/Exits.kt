package be.thebrokebelgian.famomaps

import android.content.Context
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

enum class ExitSide(val words: String) { LEFT("links"), RIGHT("rechts"), BOTH("beide kanten") }

/** Aan welke kant het perron ligt als een trein aankomt. Gebouwd uit OpenStreetMap, voor België en de landen errond, Zwitserland, Oostenrijk, Tsjechië en Italië. */
class Exits(private val stations: List<Station>) {
    class Station(val at: Point, /** Per spoor een richting in graden en de kant van het perron als je die richting uit rijdt. */ val tracks: Map<String, Pair<Int, ExitSide>>)

    /** [path] is het traject van de trein. Null zodra er twijfel is: liever niets dan de verkeerde deur. */
    fun side(path: List<Point>, stop: Point, track: String?): ExitSide? {
        // "4a" en "10 D-F" zijn stukken van spoor 4 en 10.
        val name = track?.trim()?.uppercase()?.let { Regex("^\\d{1,3}").find(it)?.value ?: it } ?: return null
        // Grote stations staan soms twee keer op de kaart, zoals Berlin Hbf boven en onder de grond. Het dichtste met dit spoor telt.
        // Ligt er vlakbij nog een met hetzelfde spoornummer en een andere kant, zoals de RER onder Paris-Nord, dan weten we het niet.
        val near = stations.map { it to Geo.metres(it.at, stop) }.filter { (s, d) -> d < 500 && name in s.tracks }.sortedBy { it.second }
        if (near.isEmpty()) return null
        val heading = arriving(path, stop)
        val found = near.filter { it.second < near[0].second + 200 }.map { (s, _) -> s.tracks.getValue(name).let { (course, side) -> door(heading, course, side) } }
        return found[0]?.takeIf { f -> found.all { it == null || it == f } }
    }
    private fun door(heading: Double?, course: Int, side: ExitSide): ExitSide? {
        if (side == ExitSide.BOTH) return side
        val angle = Traffic.turn(heading ?: return null, course.toDouble())
        return if (angle < 55) side else if (angle > 125) (if (side == ExitSide.LEFT) ExitSide.RIGHT else ExitSide.LEFT) else null
    }

    /** Rijrichting over de laatste honderden meters voor [stop]. */
    private fun arriving(path: List<Point>, stop: Point): Double? {
        val end = path.indices.minByOrNull { Geo.metres(path[it], stop) } ?: return null
        if (Geo.metres(path[end], stop) > 600) return null
        var far = end; var gone = 0.0
        while (far > 0 && gone < 220) { gone += Geo.metres(path[far], path[far - 1]); far-- }
        return if (gone < 60) null else Geo.bearing(path[far], path[end])
    }

    companion object {
        fun read(json: String) = Exits(JSONArray(json).let { a -> (0 until a.length()).map(a::getJSONArray) }.map { row ->
            val t: JSONObject = row.getJSONObject(2)
            Station(Point(row.getDouble(0), row.getDouble(1)), t.keys().asSequence().associateWith { k -> t.getJSONArray(k).let { it.getInt(0) to when (it.getString(1)) { "L" -> ExitSide.LEFT; "R" -> ExitSide.RIGHT; else -> ExitSide.BOTH } } })
        })
        fun load(context: Context): Exits = try { read(context.assets.open("uitstap.json").bufferedReader().use { it.readText() }) } catch (_: IOException) { Exits(emptyList()) }
    }
}
