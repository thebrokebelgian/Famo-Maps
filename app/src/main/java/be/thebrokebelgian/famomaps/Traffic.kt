package be.thebrokebelgian.famomaps

import java.io.InputStream
import java.time.Instant
import java.time.OffsetDateTime
import javax.xml.parsers.SAXParserFactory
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

enum class Hazard(val label: String) { ACCIDENT("Ongeval"), CLOSED("Weg afgesloten"), BLOCKED("Verkeer staat stil"), QUEUE("File"), OBSTACLE("Hindernis op de weg"), LANES("Rijstrook afgesloten"), WORKS("Wegenwerken") }

/** Een melding van het Verkeerscentrum: een plek of een stuk weg. */
class Report(val kind: Hazard, val lines: List<List<Point>>, val since: Instant?, val until: Instant?)

/** Meetlussen op één plaats, over alle rijstroken. [ids] zijn de lussen, [course] de rijrichting in graden. */
class Site(val at: Point, val course: Double, val ids: IntArray)

/** Een vertraagd stuk op een route, in meter van de start. [speed] in km/u, [delay] in seconden. */
data class Jam(val from: Double, val to: Double, val speed: Int, val delay: Int)
data class Notice(val kind: Hazard, val from: Double, val to: Double)

/** Het verkeer op één route. [measured]: over hoeveel meter er live snelheden zijn. */
class RoadState(val jams: List<Jam>, val spots: List<Notice>, val measured: Double) {
    /** Vertraging vanaf [along], in seconden. In een file telt enkel wat nog komt. */
    fun delay(along: Double = 0.0): Int = jams.sumOf { j -> if (j.to <= along) 0.0 else j.delay * (j.to - maxOf(along, j.from)) / (j.to - j.from) }.toInt()
    /** Als de meldingen of de metingen er niet waren, zeggen we niets over het verkeer. */
    companion object { val NONE = RoadState(emptyList(), emptyList(), 0.0) }
}

/** Live verkeer uit open gegevens: in Vlaanderen en Nederland meldingen en gemeten snelheden, op de Duitse snelwegen de files zelf. Zonder Android, dus te testen. */
object Traffic {
    const val REPORTS = "https://www.verkeerscentrum.be/uitwisseling/datex2v3"
    const val LOOPS = "http://miv.opendata.belfla.be/miv/configuratie/xml"
    const val SPEEDS = "http://miv.opendata.belfla.be/miv/verkeersdata"
    private const val NDW = "https://opendata.ndw.nu"
    const val DUTCH_REPORTS = "$NDW/actueel_beeld.xml.gz"
    const val DUTCH_SPEEDS = "$NDW/snelheden_en_intensiteiten_meetgegevens.xml.gz"
    fun german(road: String, what: String) = "https://verkehr.autobahn.de/o/autobahn/$road/services/$what"
    val FLANDERS = Box(50.67, 2.53, 51.52, 5.93)
    /** Grove grens van Nederland, in breedte en lengte. Een rechthoek zou half Vlaanderen meenemen. */
    private val DUTCH = listOf(51.37, 3.3, 51.22, 3.45, 51.2, 3.85, 51.34, 4.23, 51.42, 4.42, 51.47, 4.8, 51.42, 5.05, 51.26, 5.22, 51.25, 5.5, 51.15, 5.75, 50.97, 5.75, 50.83, 5.63, 50.74, 5.7, 50.74, 6.05, 51.05, 5.95, 51.2, 6.1, 51.5, 6.25, 51.85, 6.0, 51.9, 6.75, 52.3, 7.08,
        52.55, 6.7, 52.7, 7.07, 53.25, 7.25, 53.6, 7.2, 53.6, 4.5, 51.9, 3.2).chunked(2).map { Point(it[0], it[1]) }
    fun dutch(p: Point): Boolean {
        var inside = false; var j = DUTCH.lastIndex
        for (i in DUTCH.indices) { val a = DUTCH[i]; val b = DUTCH[j]; if ((a.lat > p.lat) != (b.lat > p.lat) && p.lon < (b.lon - a.lon) * (p.lat - a.lat) / (b.lat - a.lat) + a.lon) inside = !inside; j = i }
        return inside
    }
    val GERMANY = Box(47.27, 5.86, 55.06, 15.05)

    /** Of de route ergens door dit gebied komt. De omtrek van de hele route zegt te weinig: Oostende naar Luik raakt Nederland niet. */
    fun through(r: Route, b: Box): Boolean = r.box.let { it.south < b.north && it.north > b.south && it.west < b.east && it.east > b.west } && r.points.any { it.lat in b.south..b.north && it.lon in b.west..b.east }

    /** Loopt door de XML. Namen komen zonder voorvoegsel binnen. */
    private abstract class Reader : DefaultHandler() {
        protected val text = StringBuilder()
        abstract fun open(name: String, a: Attributes)
        abstract fun close(name: String, value: String)
        override fun startElement(uri: String?, local: String?, q: String, a: Attributes) { text.setLength(0); open(q.substringAfter(':'), a) }
        override fun characters(c: CharArray, start: Int, length: Int) { text.append(c, start, length) }
        override fun endElement(uri: String?, local: String?, q: String) { close(q.substringAfter(':'), text.toString().trim()); text.setLength(0) }
    }
    private fun read(input: InputStream, r: Reader) = SAXParserFactory.newInstance().newSAXParser().parse(input, r)

    // Meldingen

    /** [dutch]: Nederland zet er ook verwachte files bij, soms maanden vooruit. Dat is geen live verkeer. */
    fun reports(input: InputStream, now: Instant = Instant.now(), dutch: Boolean = false): List<Report> {
        val out = ArrayList<Report>()
        read(input, object : Reader() {
            var type = ""; var manage = ""; var flow = ""; var since: Instant? = null; var until: Instant? = null; var active = true
            var lat: Double? = null; var sure = true; var start: Instant? = null; val windows = ArrayList<Pair<Instant?, Instant?>>()
            val lines = ArrayList<List<Point>>()
            override fun open(name: String, a: Attributes) {
                if (name != "situationRecord") return
                type = (0 until a.length).firstOrNull { a.getQName(it).substringAfter(':') == "type" }?.let { a.getValue(it).substringAfter(':') }.orEmpty()
                manage = ""; flow = ""; since = null; until = null; active = true; lat = null; lines.clear(); sure = true; start = null; windows.clear()
            }
            override fun close(name: String, value: String) {
                when (name) {
                    "overallStartTime" -> since = time(value)
                    "overallEndTime" -> until = time(value)
                    "probabilityOfOccurrence" -> sure = value == "certain"
                    "startOfPeriod" -> start = time(value)
                    "endOfPeriod" -> windows += start to time(value)
                    "validityStatus" -> active = value != "suspended"
                    "roadOrCarriagewayOrLaneManagementType" -> manage = value
                    "trafficFlowCharacteristics", "abnormalTrafficType" -> flow += " $value"
                    "latitude" -> lat = value.toDoubleOrNull()
                    "longitude" -> { val y = lat; val x = value.toDoubleOrNull(); if (x != null && y != null) lines += listOf(place(x, y)) }
                    "posList" -> value.split(Regex("\\s+")).mapNotNull { it.toDoubleOrNull() }.chunked(2).filter { it.size == 2 }.map { if (it[0] > 1000) lambert(it[0], it[1]) else Point(it[0], it[1]) }.takeIf { it.isNotEmpty() }?.let { lines += it }
                    "situationRecord" -> {
                        val kind = when {
                            type == "Accident" -> Hazard.ACCIDENT
                            type == "AbnormalTraffic" -> if ("trafficBlocked" in flow || "stationary" in flow) Hazard.BLOCKED else Hazard.QUEUE
                            "Obstruction" in type || type == "AnimalPresenceObstruction" -> Hazard.OBSTACLE
                            type == "RoadOrCarriagewayOrLaneManagement" -> when (manage) { "roadClosed", "carriagewayClosures" -> Hazard.CLOSED; "laneClosures" -> Hazard.LANES; "newRoadworksLayout", "narrowLanes", "contraflow" -> Hazard.WORKS; else -> null }
                            type.endsWith("Works") -> Hazard.WORKS
                            else -> null
                        }
                        // Werk dat enkel op sommige nachten gebeurt, telt enkel op die nachten.
                        if (windows.isNotEmpty() && windows.none { (a, b) -> (a == null || a <= now) && (b == null || b > now) }) active = false
                        if (dutch && type == "AbnormalTraffic" && !sure) active = false
                        if (kind != null && active && lines.isNotEmpty()) out += Report(kind, lines.toList(), since, until)
                    }
                }
            }
        })
        return out
    }
    private fun time(s: String): Instant? = try { OffsetDateTime.parse(s).toInstant() } catch (_: java.time.DateTimeException) { null }
    /** Het Verkeerscentrum geeft Lambert 72 in meter, ook al heten de velden lengte en breedte. */
    private fun place(x: Double, y: Double) = if (x > 1000) lambert(x, y) else Point(y, x)

    // Meetlussen

    class Loop(val id: Int, val road: String, val km: Double, val lane: String, val at: Point)

    fun loops(input: InputStream): List<Loop> {
        val out = ArrayList<Loop>()
        read(input, object : Reader() {
            var id: Int? = null
            val v = HashMap<String, String>()
            override fun open(name: String, a: Attributes) { if (name == "meetpunt") { id = a.getValue("unieke_id")?.toIntOrNull(); v.clear() } }
            override fun close(name: String, value: String) {
                if (name != "meetpunt") { v[name.lowercase()] = value; return }
                fun number(key: String) = v[key]?.replace(',', '.')?.toDoubleOrNull()
                val lon = number("lengtegraad_epsg_4326"); val lat = number("breedtegraad_epsg_4326"); val x = number("x_coord_epsg_31370"); val y = number("y_coord_epsg_31370")
                val at = if (lon != null && lat != null && lat > 49) Point(lat, lon) else if (x != null && y != null && x > 1000) lambert(x, y) else return
                out += Loop(id ?: v["unieke_id"]?.toIntOrNull() ?: return, v["ident_8"] ?: return, number("kmp_rsys") ?: return, v["rijstrook"].orEmpty(), at)
            }
        })
        return out
    }

    /**
     * Voegt de lussen per plaats samen en bepaalt de rijrichting. Het laatste cijfer van het wegnummer is 1 waar de kilometerpalen oplopen
     * en 2 waar ze aflopen; de ligging van de naburige lussen geeft dan de richting.
     */
    fun sites(loops: List<Loop>): List<Site> = loops.filter { it.road.length == 8 && it.road.last() in "12" && (it.lane.isEmpty() || it.lane.startsWith("R")) }.groupBy { it.road.dropLast(1) }.values.flatMap { road ->
        val marks = road.sortedBy { it.km }
        road.groupBy { it.road to Math.round(it.km * 20) }.values.mapNotNull { group ->
            val g = group.first()
            fun next(list: List<Loop>) = list.firstOrNull { o -> val m = abs(o.km - g.km) * 1000; m in 150.0..6000.0 && Geo.metres(o.at, g.at).let { it > m * .5 && it < m * 1.2 + 60 } }
            val i = marks.indexOf(g)
            val before = next(marks.subList(0, i).asReversed()); val after = next(marks.subList(i, marks.size))
            if (before == null && after == null) return@mapNotNull null
            val up = Geo.bearing(before?.at ?: g.at, after?.at ?: g.at)
            Site(g.at, if (g.road.last() == '1') up else (up + 180) % 360, group.map { it.id }.toIntArray())
        }
    }

    /** Per lus de gemiddelde snelheid in km/u en hoeveel voertuigen er deze minuut over reden. */
    class Speed(val speed: Double, val count: Int)

    fun speeds(input: InputStream, now: Instant): Map<Int, Speed> {
        val out = HashMap<Int, Speed>()
        read(input, object : Reader() {
            var id: Int? = null; var ok = true; var count = 0; var sum = 0.0; var n = 0; var load = 0; var motor = false
            override fun open(name: String, a: Attributes) {
                if (name == "meetpunt") { id = a.getValue("unieke_id")?.toIntOrNull(); ok = true; count = 0; sum = 0.0; load = 0 }
                // Klasse 1 zijn motoren: die rijden door de file.
                if (name == "meetdata") { n = 0; motor = a.getValue("klasse_id") == "1" }
            }
            override fun close(name: String, value: String) {
                when (name) {
                    "defect" -> if (value == "1") ok = false
                    "beschikbaar" -> if (value == "0") ok = false
                    "tijd_waarneming" -> time(value)?.let { if (abs(now.epochSecond - it.epochSecond) > OLD) ok = false }
                    "verkeersintensiteit" -> n = value.toIntOrNull()?.takeIf { it in 0..200 } ?: 0
                    // Boven 250 zijn het codes, zoals "geen voertuig".
                    "voertuigsnelheid_rekenkundig" -> value.toIntOrNull()?.takeIf { it in 1..220 && !motor }?.let { count += n; sum += n * it.toDouble() }
                    "bezettingsgraad" -> load = value.toIntOrNull()?.takeIf { it in 0..100 } ?: 0
                    "meetpunt" -> id?.takeIf { ok }?.let {
                        if (count > 0) out[it] = Speed(sum / count, count)
                        // Niemand rijdt erover terwijl er wel iets op de lus staat: stilstaand verkeer.
                        else if (load >= 60) out[it] = Speed(4.0, 1)
                    }
                }
            }
        })
        return out
    }
    /** Ouder dan een kwartier is geen live verkeer meer. De feed geeft zijn tijd zonder zomeruur, daarom een uur speling in de zomer. */
    private const val OLD = 4500L

    // Nederland

    /** Meetpunten uit meetnl.bin (zie tools/meetnl.py). Hun nummer is de CRC32 van de naam. */
    fun dutchSites(input: InputStream): List<Site> = java.io.DataInputStream(input.buffered()).use { d ->
        val magic = ByteArray(4); d.readFully(magic); require(String(magic) == "MNL1") { "Onbekend bestand" }
        List(d.readInt()) { val id = d.readInt(); val lat = d.readInt(); val lon = d.readInt(); Site(Point(lat / 1e5, lon / 1e5), d.readUnsignedShort().toDouble(), intArrayOf(id)) }
    }

    /**
     * Snelheid per meetpunt. Het bestand is uitgepakt 70 MB, en we hebben er enkele getallen uit nodig: een gewone XML-lezer doet daar op een telefoon
     * veel te lang over. Daarom lopen we er zelf door, van teken tot teken. [input] is al uitgepakt.
     */
    fun dutchSpeeds(input: InputStream, now: Instant): Map<Int, Speed> {
        val out = HashMap<Int, Speed>(8192)
        val block = ByteArray(1 shl 16); val word = ByteArray(400)
        var n = 0; var inTag = false; var want = 0
        var site = 0; var has = false; var used = 0; var count = 0; var sum = 0.0
        fun close() { if (has && count > 0) out[site] = Speed(sum / count, count); has = false; count = 0; sum = 0.0 }
        fun text() = String(word, 0, n, Charsets.ISO_8859_1)
        fun String.value(key: String) = substringAfter("$key=\"", "").substringBefore('"')
        while (true) {
            val size = input.read(block); if (size < 0) break
            for (k in 0 until size) {
                val c = block[k]
                if (c == '<'.code.toByte()) {
                    if (want == 1) text().toDoubleOrNull()?.takeIf { it in 1.0..220.0 && used > 0 }?.let { count += used; sum += used * it }
                    // Ouder dan een kwartier is geen live verkeer meer.
                    if (want == 2) time(text())?.let { if (abs(now.epochSecond - it.epochSecond) > 900) return emptyMap() }
                    want = 0; n = 0; inTag = true
                } else if (c == '>'.code.toByte() && inTag) {
                    inTag = false
                    if (word[0] != '/'.code.toByte() && n > 4) {
                        var a = 0; while (a < n && word[a] != ':'.code.toByte() && word[a] != ' '.code.toByte()) a++
                        if (a < n && word[a] == ':'.code.toByte()) a++ else a = 0
                        when (word[a].toInt().toChar()) {
                            'm' -> if (n > a + 25) { val t = text(); if (t.startsWith("measurementSiteReference", a)) { close(); site = java.util.zip.CRC32().apply { update(t.value("id").toByteArray()) }.value.toInt(); has = true } }
                            'a' -> if (n > a + 20) { val t = text(); if (t.startsWith("averageVehicleSpeed", a)) used = t.value("numberOfInputValuesUsed").toDoubleOrNull()?.toInt() ?: 0 }
                            's' -> if (n - a == 5 && word[a + 1] == 'p'.code.toByte()) want = 1
                            'p' -> if (n - a == 15 && text().endsWith("publicationTime")) want = 2
                        }
                    }
                    n = 0
                } else if (n < word.size) word[n++] = c
            }
        }
        close()
        return out
    }

    // Op de kaart

    /** Het stuk weg bij een meetpunt (zie tools/wegen.py). [fast]: een snelweg of autoweg. [free]: hoe snel je er mag, in km/u. */
    class Stretch(val ids: IntArray, val fast: Boolean, val free: Int, val line: List<Point>) { fun within(b: Box) = b.holds(line.first()) || b.holds(line.last()) }

    fun stretches(input: InputStream): List<Stretch> = java.io.DataInputStream(input.buffered(1 shl 16)).use { d ->
        val magic = ByteArray(4); d.readFully(magic); require(String(magic) == "WEG1") { "Onbekend bestand" }
        List(d.readInt()) {
            val n = d.readUnsignedByte(); val rank = d.readUnsignedByte(); val free = d.readUnsignedByte(); val size = d.readUnsignedByte(); val ids = IntArray(n) { d.readInt() }
            var y = d.readInt(); var x = d.readInt()
            Stretch(ids, rank <= 1, free, ArrayList<Point>(size).apply { add(Point(y / 1e5, x / 1e5)); repeat(size - 1) { y += d.readShort(); x += d.readShort(); add(Point(y / 1e5, x / 1e5)) } })
        }
    }

    /** Hoe vlot het gaat. In een straat met lichten is de helft van de toegelaten snelheid gewoon; op een snelweg is dat file. */
    enum class Flow(val label: String, val color: Int) { FREE("Vlot", 0x2E9E5B), SLOW("Vertraagd", 0xF59E0B), JAM("File", 0xE02424), STILL("Bijna stil", 0x7F1D1D);
        companion object { fun of(speed: Double, free: Int, fast: Boolean): Flow { val s = speed / free; return if (fast) { if (s >= .75) FREE else if (s >= .5) SLOW else if (s >= .2) JAM else STILL } else if (s >= .45) FREE else if (s >= .3) SLOW else if (s >= .12) JAM else STILL } }
    }
    class Strip(val line: List<Point>, val flow: Flow, val speed: Int, val fast: Boolean)
    fun strips(all: List<Stretch>, speeds: Map<Int, Speed>, queues: List<Queue> = emptyList()): List<Strip> = all.mapNotNull { s ->
        val seen = s.ids.toList().mapNotNull(speeds::get); val n = seen.sumOf { it.count }; if (n == 0) return@mapNotNull null
        val v = seen.sumOf { it.speed * it.count } / n
        Strip(s.line, Flow.of(v, s.free, s.fast), Math.round(v).toInt(), s.fast)
    } + queues.map { q -> val v = q.speed ?: 30; Strip(q.line, if (v < 20) Flow.STILL else Flow.JAM, v, true) }

    /** Een melding als punt op de kaart, in het midden van haar lijn. */
    class Sign(val at: Point, val kind: Hazard, val since: Instant?, val until: Instant?)
    fun signs(all: List<Report>, now: Instant): List<Sign> = all.filter { (it.since == null || it.since <= now) && (it.until == null || it.until > now) && it.kind !in listOf(Hazard.QUEUE, Hazard.BLOCKED) }
        .map { r -> val l = r.lines.maxBy { it.size }; Sign(l[l.size / 2], r.kind, r.since, r.until) }
        // Dezelfde werf komt vaak in stukken en voor beide richtingen.
        .groupBy { Triple(it.kind, Math.round(it.at.lat * 200), Math.round(it.at.lon * 130)) }.values.map { it.first() }

    // Duitsland

    /** Een file zoals de Autobahn GmbH ze geeft: waar, hoe snel en hoeveel tijd ze kost. */
    class Queue(val line: List<Point>, val speed: Int?, val delay: Int)

    private val PAIR = Regex("\\[\\s*(-?\\d+(?:\\.\\d+)?),\\s*(-?\\d+(?:\\.\\d+)?)\\s*]")
    private fun items(json: String, key: String) = org.json.JSONObject(json).optJSONArray(key).let { a -> (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) } }.filter { !it.optBoolean("future") }
    private fun org.json.JSONObject.line() = PAIR.findAll(opt("geometry")?.toString().orEmpty()).map { Point(it.groupValues[2].toDouble(), it.groupValues[1].toDouble()) }.toList()
    private fun org.json.JSONObject.number(key: String) = if (isNull(key)) null else optString(key).toDoubleOrNull()?.toInt()

    fun queues(json: String): List<Queue> = items(json, "warning").mapNotNull { o -> val m = o.number("delayTimeValue")?.takeIf { it in 1..600 } ?: return@mapNotNull null; o.line().takeIf { it.size >= 2 }?.let { Queue(it, o.number("averageSpeed")?.takeIf { v -> v in 1..130 }, m * 60) } }
    /** Enkel de rijbaan zelf: een dichte op- of afrit hoeft je route niet om te gooien. */
    fun shut(json: String): List<Report> = items(json, "closure").filter { it.optString("display_type") == "CLOSURE" && it.optString("isBlocked") == "true" }.mapNotNull { o -> o.line().takeIf { it.size >= 2 }?.let { Report(Hazard.CLOSED, listOf(it), null, null) } }

    // Op een route leggen

    /** Zoekt punten op een route snel terug: alle stukken in vakjes van ongeveer 300 meter. */
    class Track(val route: Route) {
        private val cells = HashMap<Long, MutableList<Int>>()
        private fun cell(lat: Double, lon: Double) = Math.floor(lat * 350).toLong() * 1_000_000 + Math.floor(lon * 220).toLong()
        init {
            val p = route.points
            for (i in 0 until p.size - 1) {
                val n = (Geo.metres(p[i], p[i + 1]) / 150).toInt() + 1
                (0..n).map { k -> cell(p[i].lat + (p[i + 1].lat - p[i].lat) * k / n, p[i].lon + (p[i + 1].lon - p[i].lon) * k / n) }.distinct().forEach { cells.getOrPut(it) { ArrayList() } += i }
            }
        }
        /** Dichtste punt op de route: meters van de start en afstand ernaast, rechts positief. Met [course] enkel stukken die dezelfde kant op gaan. */
        fun find(at: Point, within: Double, course: Double? = null): Pair<Double, Double>? {
            val ky = 111_195.0; val kx = ky * cos(Math.toRadians(at.lat)); val p = route.points
            var best: Pair<Double, Double>? = null
            for (a in -1..1) for (b in -1..1) for (i in cells[cell(at.lat + a / 350.0, at.lon + b / 220.0)].orEmpty()) {
                val ax = (p[i].lon - at.lon) * kx; val ay = (p[i].lat - at.lat) * ky
                val dx = (p[i + 1].lon - p[i].lon) * kx; val dy = (p[i + 1].lat - p[i].lat) * ky
                val len = dx * dx + dy * dy
                if (len == 0.0 || course != null && turn(Geo.bearing(p[i], p[i + 1]), course) > 55) continue
                val f = (-(ax * dx + ay * dy) / len).coerceIn(0.0, 1.0)
                val x = ax + f * dx; val y = ay + f * dy
                val d = hypot(x, y)
                if (d <= within && (best == null || d < abs(best.second))) best = route.along[i] + f * (route.along[i + 1] - route.along[i]) to if (dx * y - dy * x > 0) d else -d
            }
            return best
        }
    }
    /** Hoek tussen twee richtingen, 0 tot 180 graden. */
    fun turn(a: Double, b: Double): Double = abs((a - b + 540) % 360 - 180)

    /** Legt metingen en meldingen op [route]. */
    fun on(route: Route, sites: List<Site>, speeds: Map<Int, Speed>, reports: List<Report>, now: Instant, queues: List<Queue> = emptyList()): RoadState {
        val track = Track(route)
        val near = route.box.let { Box(it.south - .01, it.west - .01, it.north + .01, it.east + .01) }
        class Now(val at: Double, val speed: Double)
        val seen = sites.mapNotNull { s ->
            if (s.at.lat !in near.south..near.north || s.at.lon !in near.west..near.east) return@mapNotNull null
            val all = s.ids.toList().mapNotNull(speeds::get)
            val n = all.sumOf { it.count }
            if (n == 0) return@mapNotNull null
            track.find(s.at, 45.0, s.course)?.let { Now(it.first, all.sumOf { v -> v.speed * v.count } / n) }
        }.sortedBy { it.at }
        val jams = ArrayList<Jam>()
        var measured = 0.0
        seen.forEachIndexed { i, s ->
            // Een meting geldt tot halfweg de volgende, maar hoogstens anderhalve kilometer ver.
                        val at = route.paces.indexOfFirst { s.at >= it.from && s.at <= it.to }
            val pace = route.paces.getOrNull(at) ?: return@forEachIndexed
            // Een file op de snelweg loopt niet door in de straat na de afrit.
            val last = route.paces.subList(at, route.paces.size).takeWhile { it.highway == pace.highway }.last().to
            val first = route.paces.subList(0, at + 1).takeLastWhile { it.highway == pace.highway }.first().from
            val to = minOf(last, s.at + REACH, if (i < seen.lastIndex) (seen[i + 1].at + s.at) / 2 else last)
            val from = maxOf(first, s.at - REACH, if (i > 0) (seen[i - 1].at + s.at) / 2 else first)
            if (to - from < 1) return@forEachIndexed
            val usual = minOf(pace.speed * 3.6, 115.0)
            // Op een trage weg, zoals een oprit naast de snelweg, zegt de meting niets over jou.
            if (usual < 55) return@forEachIndexed
            measured += to - from
            val v = s.speed.coerceAtLeast(5.0)
            if (v > usual * .75) return@forEachIndexed
            val delay = ((to - from) / v - (to - from) / usual) * 3.6
            val jam = jams.lastOrNull()
            if (jam != null && from - jam.to < 50) jams[jams.lastIndex] = Jam(jam.from, to, Math.round((jam.speed * (jam.to - jam.from) + v * (to - from)) / (to - jam.from)).toInt(), jam.delay + delay.toInt())
            else jams += Jam(from, to, Math.round(v).toInt(), delay.toInt())
        }
        val spots = reports.filter { (it.since == null || it.since <= now) && (it.until == null || it.until > now) }.flatMap { r -> r.lines.mapNotNull { line -> spot(track, r.kind, line) } }
            .groupBy { it.kind }.values.flatMap { same ->
                // Eén ongeval of werf komt vaak in enkele stukken na elkaar.
                same.sortedBy { it.from }.fold(ArrayList<Notice>()) { out, s -> val l = out.lastOrNull(); if (l != null && s.from - l.to < 1000) out[out.lastIndex] = l.copy(to = maxOf(l.to, s.to)) else out += s; out }
            }.sortedBy { it.from }
        for (q in queues) {
            val at = spot(track, Hazard.QUEUE, q.line) ?: continue
            if (at.to - at.from < 50 || jams.any { it.from < at.to && it.to > at.from }) continue
            // Ligt maar een stuk van de file op jouw weg, dan telt ook maar dat stuk van de vertraging.
            val whole = (1 until q.line.size).sumOf { Geo.metres(q.line[it - 1], q.line[it]) }
            val delay = (q.delay * ((at.to - at.from) / whole.coerceAtLeast(1.0)).coerceAtMost(1.0)).toInt()
            jams += Jam(at.from, at.to, q.speed ?: ((at.to - at.from) / (delay + (at.to - at.from) / 28) * 3.6).toInt().coerceIn(5, 80), delay)
        }
        return RoadState(jams.filter { it.delay >= 20 }.sortedBy { it.from }, spots, measured)
    }

    private fun spot(track: Track, kind: Hazard, line: List<Point>): Notice? {
        // Bij één punt kennen we de richting niet. Ligt het links naast je rijbaan, dan is het de andere kant van de snelweg.
        if (line.size == 1) return if (kind in setOf(Hazard.CLOSED, Hazard.LANES, Hazard.WORKS)) null else track.find(line[0], 30.0)?.takeIf { it.second > -7 }?.let { Notice(kind, it.first, it.first) }
        val hits = line.mapIndexedNotNull { i, p ->
            val a = line[maxOf(0, i - 1)]; val b = line[minOf(line.lastIndex, i + 1)]
            if (a == b) null else track.find(p, 30.0, Geo.bearing(a, b))
        }.filter { it.second > -12 }
        if (hits.size < 2 || hits.size < line.size / 2.0) return null
        val from = hits.minOf { it.first }; val to = hits.maxOf { it.first }
        return if (hits.last().first > hits.first().first) Notice(kind, from, to) else null
    }
    private const val REACH = 1500.0

    // Belgische Lambert 72 naar breedte en lengte

    private const val A = 6378388.0
    private val E = sqrt(2 / 297.0 - 1 / (297.0 * 297.0))
    private fun m(lat: Double) = cos(lat) / sqrt(1 - (E * sin(lat)).pow(2))
    private fun t(lat: Double) = tan(Math.PI / 4 - lat / 2) / ((1 - E * sin(lat)) / (1 + E * sin(lat))).pow(E / 2)
    private val P1 = Math.toRadians(51.16666723333333)
    private val P2 = Math.toRadians(49.8333339)
    private val N = (ln(m(P1)) - ln(m(P2))) / (ln(t(P1)) - ln(t(P2)))
    private val F = m(P1) / (N * t(P1).pow(N))

    fun lambert(x: Double, y: Double): Point {
        val dx = x - 150000.013; val dy = 5400088.438 - y
        val rho = hypot(dx, dy)
        val tt = (rho / (A * F)).pow(1 / N)
        val lon = atan(dx / dy) / N + Math.toRadians(4.367486666666666)
        var lat = Math.PI / 2 - 2 * atan(tt)
        repeat(6) { lat = Math.PI / 2 - 2 * atan(tt * ((1 - E * sin(lat)) / (1 + E * sin(lat))).pow(E / 2)) }
        // Van het oude Belgische datum naar dat van gps.
        val nu = A / sqrt(1 - (E * sin(lat)).pow(2))
        val gx = nu * cos(lat) * cos(lon); val gy = nu * cos(lat) * sin(lon); val gz = nu * (1 - E * E) * sin(lat)
        val sec = Math.PI / 648000
        val rx = .3366 * sec; val ry = -.457 * sec; val rz = 1.8422 * sec; val s = 1 - 1.2747e-6
        val wx = s * (gx - rz * gy + ry * gz) - 106.8686; val wy = s * (rz * gx + gy - rx * gz) + 52.2978; val wz = s * (-ry * gx + rx * gy + gz) - 103.7239
        val a = 6378137.0; val e2 = .00669437999014; val p = hypot(wx, wy)
        var out = atan(wz / (p * (1 - e2)))
        repeat(6) { val v = a / sqrt(1 - e2 * sin(out).pow(2)); out = atan((wz + e2 * v * sin(out)) / p) }
        return Point(Math.toDegrees(out), Math.toDegrees(asin(wy / p)))
    }
}
