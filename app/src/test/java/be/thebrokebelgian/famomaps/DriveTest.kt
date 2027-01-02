package be.thebrokebelgian.famomaps

import java.time.Instant
import kotlin.math.cos
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DriveTest {
    private val x = 111_195 * cos(Math.toRadians(51.0)); private val y = 111_195.0
    private fun at(e: Double, n: Double) = Point(51.0 + n / y, 3.7 + e / x)
    private val now = Instant.parse("2027-01-04T07:30:00Z")

    private fun encode(points: List<Point>): String {
        val out = StringBuilder(); var a = 0L; var b = 0L
        fun put(d: Long) { var v = if (d < 0) (d shl 1).inv() else d shl 1; while (v >= 32) { out.append(((v and 31 or 32) + 63).toInt().toChar()); v = v shr 5 }; out.append((v + 63).toInt().toChar()) }
        points.forEach { val lat = Math.round(it.lat * 1e6); val lon = Math.round(it.lon * 1e6); put(lat - a); put(lon - b); a = lat; b = lon }
        return out.toString()
    }
    private fun step(type: Int, from: Int, to: Int, time: Double, km: Double, highway: Boolean = false, more: String = "{}", vararg streets: String) =
        JSONObject(more).put("type", type).put("begin_shape_index", from).put("end_shape_index", to).put("time", time).put("length", km).put("highway", highway).apply { if (streets.isNotEmpty()) put("street_names", JSONArray(streets.toList())) }

    /** Eén kilometer stad naar het noorden, dan tien kilometer snelweg naar het oosten, en een kilometer naar het noorden. */
    private fun answer(): String {
        val p = listOf(at(0.0, 0.0), at(0.0, 1000.0), at(5000.0, 1000.0), at(10_000.0, 1000.0), at(10_000.0, 2000.0))
        fun sign(vararg kv: Pair<String, String>) = JSONObject().put("sign", JSONObject().apply { kv.forEach { (k, v) -> put(k, JSONArray(v.split("|").map { JSONObject().put("text", it) })) } })
        val lanes = "[{\"directions\":2},{\"directions\":66,\"valid\":64,\"active\":64}]"
        val steps = listOf(step(1, 0, 1, 90.0, 1.0, streets = arrayOf("Kortrijksesteenweg", "N43")),
            step(18, 1, 3, 300.0, 10.0, true, sign("exit_branch_elements" to "A10|E 40", "exit_toward_elements" to "Brussel|Aalst|E 17").toString(), "A10", "E 40"),
            step(20, 3, 4, 80.0, 1.0, false, sign("exit_number_elements" to "17", "exit_toward_elements" to "Wetteren").put("lanes", JSONArray(lanes)).toString()),
            step(4, 4, 4, 0.0, 0.0))
        val trip = JSONObject().put("legs", JSONArray().put(JSONObject().put("shape", encode(p)).put("maneuvers", JSONArray(steps)))).put("summary", JSONObject().put("time", 470.0).put("length", 12.0))
        return JSONObject().put("trip", trip).put("alternates", JSONArray().put(JSONObject().put("trip", trip))).toString()
    }

    @Test fun leestAutoroute() {
        val all = Drive.parse(answer())
        assertEquals(listOf(Flavour.CAR_BEST, Flavour.CAR_SECOND), all.map { it.flavour })
        val r = all[0]
        assertEquals(12_000.0, r.length, 30.0); assertEquals(470, r.seconds); assertEquals("E40", r.via)
        assertEquals(listOf("Neem rechts de oprit, E40 richting Brussel en Aalst", "Neem afrit 17, richting Wetteren"), r.turns.dropLast(1).map { it.text() })
        assertEquals(listOf(Lane(Side.STRAIGHT, false), Lane(Side.RIGHT, true)), r.turns[1].lanes)
        assertEquals(470, r.secondsFrom(0.0)); assertEquals(80, r.secondsFrom(11_000.0), 1); assertEquals(230, r.secondsFrom(6000.0), 2)
        assertSame(r, r.named(mapOf(1 to "x")))
    }
    private fun assertEquals(a: Int, b: Int, d: Int) = assertEquals(a.toDouble(), b.toDouble(), d.toDouble())

    @Test fun vraag() {
        val o = JSONObject(Drive.question(at(0.0, 0.0), at(0.0, 900.0), 90, listOf(at(0.0, 400.0))))
        assertEquals("auto", o.getString("costing")); assertEquals(90, o.getJSONArray("locations").getJSONObject(0).getInt("heading")); assertEquals(1, o.getJSONArray("exclude_locations").length())
        assertFalse(JSONObject(Drive.question(at(0.0, 0.0), at(0.0, 900.0), null, emptyList())).has("exclude_locations"))
    }

    @Test fun vermijden() {
        fun auto(hard: Boolean, vararg a: Avoid) = JSONObject(Drive.question(at(0.0, 0.0), at(0.0, 900.0), null, emptyList(), skip = a.toSet(), hard = hard)).optJSONObject("costing_options")?.getJSONObject("auto")
        assertNull(auto(true)); assertNull("zones kent de server niet", auto(true, Avoid.LEZ))
        val o = auto(true, Avoid.TOLLS, Avoid.FERRIES)!!
        assertEquals(0, o.getInt("use_tolls")); assertEquals(0, o.getInt("use_ferry")); assertTrue(o.getBoolean("exclude_tolls")); assertFalse(o.has("use_highways"))
        assertFalse(auto(false, Avoid.HIGHWAYS)!!.has("exclude_highways"))
    }

    @Test fun lageEmissiezone() {
        fun ring(w: Double, s: Double, e: Double, n: Double) = listOf(at(w, s), at(e, s), at(e, n), at(w, n)).joinToString(",", "[", "]") { "${it.lat},${it.lon}" }
        // Zone A ligt op de stadsweg naar de snelweg, met een gat; zone B ligt enkel over de snelweg.
        val zones = Zones.read("""[["A",[${ring(-200.0, 300.0, 200.0, 800.0)},${ring(-50.0, 350.0, -20.0, 400.0)}]],["B",[${ring(3000.0, 900.0, 5000.0, 1100.0)}]]]""")
        assertEquals(listOf("A"), zones.at(at(0.0, 500.0)).map { it.name }); assertTrue(zones.at(at(-30.0, 370.0)).isEmpty()); assertTrue(zones.at(at(0.0, 900.0)).isEmpty())
        val square = ring(0.0, 0.0, 9.0, 9.0)
        assertEquals(listOf("Milieuzone Utrecht", "Umweltzone Berlin", ""), Zones.read("""[["Milieuzone Delft",[$square]],["Milieuzone Utrecht",[$square]],["Milieuzone Amsterdam brom- en snorfietsen",[$square]],["LKW-Fahrverbot Stuttgart",[$square]],["Umweltzone Berlin",[$square]],["",[$square]]]""").all.map { it.name })
        val r = Drive.parse(answer())[0]; val v = zones.visits(r)
        assertEquals(listOf("A"), v.map { it.zone.name }); assertEquals(300.0, v[0].from, 30.0); assertEquals(800.0, v[0].to, 30.0)
        val shut = Zones.block(r, v[0]); assertEquals(2, shut.size); assertTrue(shut.all { it in zones.all[0] })
    }

    @Test fun zegtAfrittenOpTijd() {
        val g = Guide(Drive.parse(answer())[0]); val said = ArrayList<String>(); var t = 0L
        fun go(p: Point, v: Float) { t += 1000; g.update(p, 5f, v, t).say?.let(said::add) }
        for (m in 0..1000 step 14) go(at(0.0, m.toDouble()), 14f)
        for (m in 0..10_000 step 33) go(at(m.toDouble(), 1000.0), 33f)
        for (m in 0..990 step 12) go(at(10_000.0, 1000.0 + m), 12f)
        assertEquals(listOf("Over 1 kilometer neem rechts de oprit, E40 richting Brussel en Aalst.", "Over 300 meter neem rechts de oprit, E40 richting Brussel en Aalst.", "Neem rechts de oprit, E40 richting Brussel en Aalst.", "Volg de weg 10 kilometer.", "Over 2 kilometer neem afrit 17, richting Wetteren.",
            "Over 700 meter neem afrit 17, richting Wetteren.", "Neem afrit 17, richting Wetteren.", "Volg de weg 1 kilometer."), said.filter { "Je" !in it && "je" !in it })
        assertEquals("Je bent er.", said.last())
    }

    @Test fun lambert() {
        // Berekend met PROJ.
        for ((a, b) in listOf((29477.252 to 195661.55) to PROJ[0], (68490.75 to 163944.58) to PROJ[1], (152000.0 to 211000.0) to PROJ[2], (250000.0 to 160000.0) to PROJ[3]))
            assertTrue("${Traffic.lambert(a.first, a.second)}", Geo.metres(Traffic.lambert(a.first, a.second), b) < 1.0)
    }

    private fun loop(id: Int, road: String, km: Double, lane: String, p: Point) = "<meetpunt unieke_id=\"$id\"><beschrijvende_id>H1L$lane</beschrijvende_id><Ident_8>$road</Ident_8><lve_nr>1</lve_nr><Kmp_Rsys>${"$km".replace('.', ',')}</Kmp_Rsys><Rijstrook>$lane</Rijstrook>" +
        "<lengtegraad_EPSG_4326>${"%.6f".format(java.util.Locale.ROOT, p.lon).replace('.', ',')}</lengtegraad_EPSG_4326><breedtegraad_EPSG_4326>${"%.6f".format(java.util.Locale.ROOT, p.lat).replace('.', ',')}</breedtegraad_EPSG_4326></meetpunt>"
    private fun speed(id: Int, cars: Int, v: Int, load: Int = 10, defect: Int = 0, time: String = "2027-01-04T08:29:00+01:00") = "<meetpunt beschrijvende_id=\"x\" unieke_id=\"$id\"><tijd_waarneming>$time</tijd_waarneming><beschikbaar>1</beschikbaar><defect>$defect</defect><geldig>0</geldig>" +
        "<meetdata klasse_id=\"1\"><verkeersintensiteit>3</verkeersintensiteit><voertuigsnelheid_rekenkundig>90</voertuigsnelheid_rekenkundig></meetdata><meetdata klasse_id=\"2\"><verkeersintensiteit>$cars</verkeersintensiteit><voertuigsnelheid_rekenkundig>$v</voertuigsnelheid_rekenkundig><voertuigsnelheid_harmonisch>252</voertuigsnelheid_harmonisch></meetdata>" +
        "<rekendata><bezettingsgraad>$load</bezettingsgraad></rekendata></meetpunt>"
    private val loops = (0..9).joinToString("", "<mivconfig>", "</mivconfig>") { k ->
        // Kilometerpalen lopen op naar het westen: wie naar het oosten rijdt, zit dus op rijbaan 2.
        val e = 500.0 + k * 1000; val km = 50.0 - k
        loop(k, "A0100002", km, "R10", at(e, 998.0)) + loop(100 + k, "A0100002", km, "R11", at(e, 1001.0)) + loop(200 + k, "A0100001", km, "R10", at(e, 1020.0)) + loop(300 + k, "A0100002", km, "P10", at(e, 995.0))
    }

    @Test fun rijrichtingVanLussen() {
        val sites = Traffic.sites(Traffic.loops(loops.byteInputStream()))
        assertEquals(20, sites.size)
        sites.forEach { s -> assertEquals(if (s.ids[0] >= 200) 270.0 else 90.0, s.course, 2.0) }
        assertEquals(listOf(4, 104), sites.first { 4 in it.ids }.ids.sorted())
    }

    @Test fun fileOpJeRijbaan() {
        val r = Drive.parse(answer())[0]
        val sites = Traffic.sites(Traffic.loops(loops.byteInputStream()))
        // Drie kilometer file naar het oosten; in de andere richting staat alles stil en dat mag niet meetellen.
        val data = (0..9).joinToString("", "<miv>", "</miv>") { k -> (if (k in 4..6) speed(k, 20, 25) + speed(100 + k, 0, 252, 80) else speed(k, 15, 118) + speed(100 + k, 10, 110)) + speed(200 + k, 30, 8) }
        val speeds = Traffic.speeds(data.byteInputStream(), now)
        assertEquals(4.0, speeds.getValue(104).speed, .01)
        val s = Traffic.on(r, sites, speeds, emptyList(), now)
        assertEquals(1, s.jams.size)
        assertEquals(5000.0, s.jams[0].from, 60.0); assertEquals(8000.0, s.jams[0].to, 60.0); assertEquals(24, s.jams[0].speed)
        assertEquals(360, s.delay(), 25); assertEquals(s.delay() / 2, s.delay(6500.0), 8); assertEquals(0, s.delay(9000.0))
        assertEquals(10_000.0, s.measured, 60.0)
    }

    @Test fun kapotOfOudTeltNiet() {
        val all = "<miv>" + speed(1, 20, 20, defect = 1) + speed(2, 20, 20, time = "2027-01-04T05:00:00+01:00") + speed(3, 20, 20) + "</miv>"
        assertEquals(setOf(3), Traffic.speeds(all.byteInputStream(), now).keys)
    }

    private fun record(type: String, place: String, more: String = "", end: String = "") = "<ns4:situation><ns2:situationRecord xsi:type=\"ns2:$type\" id=\"a\" version=\"1\"><ns2:validity><c:validityStatus>active</c:validityStatus><c:validityTimeSpecification><c:overallStartTime>2027-01-04T08:00:00+01:00</c:overallStartTime>$end</c:validityTimeSpecification></ns2:validity>$more<l>$place</l></ns2:situationRecord></ns4:situation>"
    private fun point(p: Point) = "<p:pointCoordinates><p:latitude>${p.lat}</p:latitude><p:longitude>${p.lon}</p:longitude></p:pointCoordinates>"
    private fun line(vararg p: Point) = "<p:gmlLineString srsName=\"x\"><p:posList>${p.joinToString(" ") { "${it.lat} ${it.lon}" }}</p:posList></p:gmlLineString>"

    @Test fun meldingen() {
        val shut = "<ns2:roadOrCarriagewayOrLaneManagementType>roadClosed</ns2:roadOrCarriagewayOrLaneManagementType>"
        val xml = "<d2>" + record("Accident", point(at(3000.0, 995.0))) + record("Accident", point(at(6000.0, 1020.0))) +
            record("RoadOrCarriagewayOrLaneManagement", line(at(7000.0, 999.0), at(7500.0, 999.0), at(8000.0, 999.0)), shut) +
            record("RoadOrCarriagewayOrLaneManagement", line(at(9000.0, 1003.0), at(8600.0, 1003.0)), shut) +
            record("MaintenanceWorks", line(at(2000.0, 999.0), at(2500.0, 999.0)), end = "<c:overallEndTime>2027-01-04T08:10:00+01:00</c:overallEndTime>") + "</d2>"
        val all = Traffic.reports(xml.byteInputStream())
        assertEquals(listOf(Hazard.ACCIDENT, Hazard.ACCIDENT, Hazard.CLOSED, Hazard.CLOSED, Hazard.WORKS), all.map { it.kind })
        val spots = Traffic.on(Drive.parse(answer())[0], emptyList(), emptyMap(), all, now).spots
        // Het ongeval en de afsluiting op de andere rijbaan vallen weg, en de werken zijn al voorbij.
        assertEquals(listOf(Hazard.ACCIDENT, Hazard.CLOSED), spots.map { it.kind })
        assertEquals(4000.0, spots[0].from, 30.0); assertEquals(8000.0, spots[1].from, 30.0); assertEquals(9000.0, spots[1].to, 30.0)
    }

    private companion object {
        val PROJ = listOf(Point(51.058556, 2.649511), Point(50.780279, 3.212960), Point(51.208957, 4.397377), Point(50.741929, 5.785613))
    }
}
