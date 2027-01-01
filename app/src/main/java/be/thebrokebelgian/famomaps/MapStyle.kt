package be.thebrokebelgian.famomaps

import org.json.JSONArray
import org.json.JSONObject

enum class BaseMap(val label: String) { PLAIN("Gewoon"), TOPO("Topografisch"), SATELLITE("Satelliet") }
enum class RailMode(val label: String) { INFRA("Infrastructuur"), SPEED("Snelheid"), POWER("Elektrificatie"), SIGNALS("Seinen") }

/**
 * Kleuren van de kaart. Licht volgt OSM Bright, de open stijl van MapTiler: warm wit, gele hoofdwegen, oranje snelwegen.
 * MapTiler heeft geen open donkere stijl die buiten leesbaar is; donker is daarom afgeleid uit dezelfde tinten.
 */
private class Ink(
    val ground: String, val town: String, val park: String, val wood: String, val grass: String, val water: String, val stream: String,
    val building: String, val wall: String, val casing: String, val edge: String, val minor: String, val mid: String, val big: String, val motorway: String,
    val path: String, val cycle: String, val rail: String, val text: String, val strong: String, val halo: String, val waterText: String, val contour: String
)
private val night = Ink("#23262A", "#292C30", "#27392C", "#24352A", "#2A3529", "#17304A", "#3A6E9E", "#2F3236", "#3C4045", "#17191C", "#3E3222",
    "#444950", "#645B45", "#7C6B45", "#A67C42", "#94877A", "#A98BD6", "#8B8F94", "#D2CDC5", "#F5F2EC", "#1A1C1F", "#8DBBE8", "#B59C7C")
private val day = Ink("#F8F4F0", "#F1ECE7", "#D8E8C8", "#D3E3C3", "#E3EDD6", "#BFD9F2", "#A0C8F0", "#F2EAE2", "#DFDBD7", "#CFCDCA", "#E9AC77",
    "#FFFFFF", "#FFEEAA", "#FFEEAA", "#FFCC88", "#B9A48F", "#8A63B8", "#BBBBBB", "#665544", "#333333", "#FFFFFF", "#4A86C4", "#B08D66")

/**
 * De volledige stijl als MapLibre-JSON. Alle bronnen wijzen naar [Tiles.HOST], zodat offline en online dezelfde kaart geven.
 * De basiskaart volgt het OpenMapTiles-schema. De spoorlaag zit in de app zelf (zie tools/spoor.py), met de kleuren van OpenRailwayMap.
 */
object MapStyle {
    val FONTS = listOf("Noto Sans Regular", "Noto Sans Bold", "Noto Sans Italic")
    /** Hoogtelijnen komen van de app zelf en gaan vlak onder deze laag. */
    const val ABOVE_CONTOURS = "gebouw"
    /** Eerste laag met tekst: routes gaan daaronder, zodat straatnamen leesbaar blijven. */
    const val FIRST_LABEL = "beeknaam"
    const val RAIL_PREFIX = "spoor-"
    const val CONTOUR_PREFIX = "hoogtelijn"
    private const val POI_STOPS = "poi-halte"
    /** Beeld van een stip bij een plek; de app tekent het zelf. */
    const val DOT = "stip"
    private const val RAIL = "spoor"
    const val CYCLE_PATHS = "fietspad"
    const val NODE_PREFIX = "knoop"
    /** De nummers van de fietsknooppunten; hierop kan je tikken. */
    const val NODES = "knoop-nummer"
    /** Lijnen en haltes van trein, tram en bus (zie tools/ov.py). De app tekent zelf de beelden [stopImage] en [badgeImage]. */
    const val OV_PREFIX = "net"
    fun stopImage(o: Ov) = "$OV_PREFIX-${o.name}-halte"
    fun badgeImage(o: Ov) = "$OV_PREFIX-${o.name}-nummer"
    fun ovColor(o: Ov, dark: Boolean) = when (o) {
        Ov.TRAIN -> if (dark) "#FF8100" else "#F07400"
        Ov.TRAM -> if (dark) "#E883C1" else "#BE3A8C"
        Ov.BUS -> if (dark) "#FFD21F" else "#F5B800"
    }
    fun nodeColor(dark: Boolean) = if (dark) "#4FC3C7" else "#00787E"
    private fun nodeFill(dark: Boolean) = if (dark) "#0E4A4D" else "#FFFFFF"
    /** Lagen waarop je kan tikken, belangrijkste eerst. */
    val TAPPABLE = listOf("net-TRAIN-halte", "net-TRAM-halte", "net-BUS-halte", "spoor-station", "poi", "poi-halte", "plaats-klein", "plaats-groot", "top")

    fun groundColor(dark: Boolean) = (if (dark) night else day).ground
    fun cycleColor(dark: Boolean) = (if (dark) night else day).cycle
    fun contourColor(dark: Boolean) = (if (dark) night else day).contour
    /** Routelijn: het groen van de app, met een rand die ze loshoudt van de kaart. */
    fun routeColor(dark: Boolean) = if (dark) "#4CC884" else "#006C35"
    fun routeEdge(dark: Boolean) = if (dark) "#0C2416" else "#FFFFFF"
    fun otherRoute(dark: Boolean) = if (dark) "#6F8F7D" else "#8DB39C"
    fun doneRoute(dark: Boolean) = if (dark) "#5D6367" else "#A7ADA9"
    fun textColor(dark: Boolean) = (if (dark) night else day).text
    fun haloColor(dark: Boolean) = (if (dark) night else day).halo

    private fun url(id: String, ext: String = "") = "https://${Tiles.HOST}/$id/{z}/{x}/{y}$ext"

    fun json(look: Look): String {
        val (dark, base, rail) = look
        val satellite = base == BaseMap.SATELLITE
        val ink = if (dark || satellite) night else day
        val layers = ArrayList<JSONObject>()
        layers += layer("grond", "background", null, null) { paint("background-color" to ink.ground) }
        if (satellite) photo(layers) else land(layers, ink, base == BaseMap.TOPO, dark)
        roads(layers, ink, satellite, base == BaseMap.TOPO)
        layers += layer("$NODE_PREFIX-lijn", "line", NODE_PREFIX, "traject", null, 9.2) {
            layout("line-cap" to "round", "line-join" to "round")
            paint("line-color" to nodeColor(dark || satellite), "line-width" to zoom(1.4, 9 to .8, 11 to 1.6, 14 to 3.4, 17 to 6.0), "line-opacity" to zoom(1.0, 9 to .4, 11 to .75))
        }
        RailMode.entries.forEach { rail(layers, it, dark || satellite) }
        // De trein bovenaan: waar tram en bus hetzelfde tracé volgen, blijft hij zichtbaar.
        Ov.entries.reversed().forEach { ovLines(layers, it, dark || satellite) }
        labels(layers, ink, base == BaseMap.TOPO)
        // Stations boven straten en plekken, maar onder dorpen en steden: die moeten altijd leesbaar blijven.
        val towns = layers.filter { it.getString("id") in listOf("plaats-klein", "plaats-groot", "land") }
        layers.removeAll(towns)
        stations(layers, ink)
        Ov.entries.reversed().forEach { ovStops(layers, it, ink, dark || satellite) }
        layers += towns
        layers += layer("$NODE_PREFIX-punt", "circle", NODE_PREFIX, "knoop", null, 10.3) {
            paint("circle-color" to nodeFill(dark || satellite), "circle-radius" to zoom(1.2, 10 to 6.5, 13 to 10.5, 16 to 13.0), "circle-stroke-color" to nodeColor(dark || satellite), "circle-stroke-width" to zoom(1.0, 10 to 1.6, 14 to 2.6))
        }
        layers += layer(NODES, "symbol", NODE_PREFIX, "knoop", null, 10.3) {
            layout("text-field" to arr("get", "nr"), "text-font" to arr("Noto Sans Bold"), "text-size" to zoom(1.2, 10 to 7.5, 13 to 11.0, 16 to 14.0), "text-allow-overlap" to true, "text-ignore-placement" to true)
            paint("text-color" to if (dark || satellite) "#FFFFFF" else "#17322F")
        }
        layers.forEach { l -> visible(l.getString("id"), look)?.let { Build(l).layout("visibility" to if (it) "visible" else "none") } }
        return JSONObject()
            .put("version", 8).put("name", "Famo Maps")
            .put("glyphs", "https://${Tiles.HOST}/font/{fontstack}/{range}.pbf")
            .put("sources", sources(base == BaseMap.TOPO))
            .put("layers", JSONArray(layers)).toString()
    }

    /** Of een laag te zien is, of null voor een laag die altijd hetzelfde blijft. Geldt ook voor de hoogtelijnen, die [MapControl] toevoegt. */
    fun visible(id: String, look: Look): Boolean? = when {
        id == "spoor-station" -> look.rail != null
        id.startsWith(RAIL_PREFIX) -> look.rail != null && id.startsWith("$RAIL_PREFIX${look.rail.name}-")
        id.startsWith("$NODE_PREFIX-") -> Cycle.NODES in look.cycle
        id == CYCLE_PATHS -> Cycle.PATHS in look.cycle
        id.startsWith("$OV_PREFIX-") -> look.ov.any { id.startsWith("$OV_PREFIX-${it.name}-") }
        id == POI_STOPS -> look.ov.isEmpty()
        id == Shade.ID -> Relief.SHADE in look.relief
        id.startsWith(CONTOUR_PREFIX) -> Relief.LINES in look.relief
        else -> null
    }

    private fun sources(topo: Boolean) = JSONObject().apply {
        fun vector(l: Layer, min: Int) = put(l.id, JSONObject().put("type", "vector").put("tiles", JSONArray().put(url(l.id)))
            .put("minzoom", min).put("maxzoom", l.maxZoom))
        fun raster(l: Layer, min: Int) = put(l.id, JSONObject().put("type", "raster").put("tiles", JSONArray().put(url(l.id)))
            .put("tileSize", 256).put("minzoom", min).put("maxzoom", l.maxZoom))
        vector(Layer.BASE, 0)
        put(NODE_PREFIX, JSONObject().put("type", "vector").put("url", "pmtiles://asset://knopen.pmtiles"))
        put(RAIL, JSONObject().put("type", "vector").put("url", "pmtiles://asset://spoor.pmtiles"))
        put(OV_PREFIX, JSONObject().put("type", "vector").put("url", "pmtiles://asset://ov.pmtiles"))
        if (topo) put(Shade.ID, JSONObject().put("type", "raster").put("tiles", JSONArray().put(url(Shade.ID))).put("tileSize", 256).put("minzoom", 7).put("maxzoom", Shade.MAX_ZOOM))
        raster(Layer.EARTH, 0)
        raster(Layer.FRANCE, 11)
        raster(Layer.NETHERLANDS, 11)
        raster(Layer.WALLONIA, 11)
        raster(Layer.FLANDERS, 11)
    }

    private fun photo(out: MutableList<JSONObject>) {
        // Sentinel-2 overal, met daarboven de scherpe luchtfoto's die de overheden vrijgeven.
        listOf(Layer.EARTH, Layer.FRANCE, Layer.NETHERLANDS, Layer.WALLONIA, Layer.FLANDERS).forEach { l ->
            out += layer("foto-${l.id}", "raster", l.id, null) { paint("raster-fade-duration" to 150) }
        }
    }

    private fun land(out: MutableList<JSONObject>, ink: Ink, topo: Boolean, dark: Boolean) {
        fun fill(id: String, source: String, color: String, filter: JSONArray?, min: Double = 0.0) {
            out += layer(id, "fill", Layer.BASE.id, source, filter, min) { paint("fill-color" to color) }
        }
        fill("stad", "landuse", ink.town, any("class", "residential", "suburb", "neighbourhood", "commercial", "industrial", "retail"))
        fill("gras", "landcover", ink.grass, any("class", "grass", "farmland", "wetland"))
        fill("park", "park", ink.park, null, 9.0)
        fill("groen", "landuse", ink.park, any("class", "cemetery", "pitch", "playground", "stadium", "zoo"), 11.0)
        fill("bos", "landcover", ink.wood, any("class", "wood"))
        if (topo) out += layer(Shade.ID, "raster", Shade.ID, null, null, 7.0) {
            paint("raster-opacity" to if (dark) 1.0 else .62, "raster-fade-duration" to 150)
        }
        fill("water", "water", ink.water, arr("!=", arr("get", "brunnel"), "tunnel"))
        // Rivieren hebben al een vlak; hun middellijn krijgt dezelfde kleur en valt zo weg. Beken moeten wel opvallen.
        out += layer("beek", "line", Layer.BASE.id, "waterway", arr("!=", arr("get", "brunnel"), "tunnel"), 9.0) {
            layout("line-cap" to "round")
            paint("line-color" to arr("match", arr("get", "class"), arr("river", "canal"), ink.water, ink.stream), "line-width" to zoom(1.4, 9 to .5, 13 to 1.2, 16 to 3.0))
        }
        out += layer("gebouw", "fill", Layer.BASE.id, "building", null, 13.5) { paint("fill-color" to ink.building, "fill-outline-color" to ink.wall) }
    }

    private fun roads(out: MutableList<JSONObject>, ink: Ink, satellite: Boolean, topo: Boolean) {
        class Road(val id: String, val classes: List<String>, val color: String, val min: Double, vararg val width: Pair<Int, Double>)
        val roads = listOf(
            Road("dienst", listOf("service", "track"), ink.minor, 13.0, 13 to .6, 15 to 2.0, 18 to 9.0),
            Road("straat", listOf("minor"), ink.minor, 12.0, 12 to .5, 14 to 2.4, 16 to 7.0, 18 to 18.0),
            Road("weg", listOf("tertiary", "secondary"), ink.mid, 9.0, 9 to .6, 12 to 1.8, 14 to 4.0, 16 to 10.0, 18 to 24.0),
            Road("hoofdweg", listOf("primary", "trunk"), ink.big, 7.0, 7 to .7, 11 to 2.0, 14 to 5.0, 16 to 12.0, 18 to 28.0),
            Road("snelweg", listOf("motorway"), ink.motorway, 5.0, 5 to .7, 9 to 2.0, 12 to 3.6, 14 to 6.0, 16 to 14.0, 18 to 30.0)
        )
        val see = if (satellite) .38 else 1.0
        // Op een luchtfoto volstaat een dunne, lichte lijn: de weg zelf zie je al.
        if (!satellite) roads.forEach { r ->
            val extra = r.width.map { it.first to it.second + if (it.first < 12) .8 else 1.6 }.toTypedArray()
            out += layer("${r.id}-rand", "line", Layer.BASE.id, "transportation", any("class", r.classes), r.min) {
                layout("line-cap" to "round", "line-join" to "round")
                paint("line-color" to if (r.id in listOf("dienst", "straat")) ink.casing else ink.edge, "line-width" to zoom(1.4, *extra))
            }
        }
        // Paden: fietspaden vol, voetpaden gestippeld.
        val cycle = arr("all", any("class", "path"), arr("any", any("subclass", "cycleway"), arr("==", arr("get", "bicycle"), "designated")))
        val foot = arr("all", any("class", "path"), arr("!", arr("in", arr("get", "subclass"), arr("literal", arr("cycleway")))))
        out += layer("pad", "line", Layer.BASE.id, "transportation", foot, if (topo) 11.0 else 13.5) {
            layout("line-join" to "round")
            paint("line-color" to ink.path, "line-width" to zoom(1.3, 11 to .7, 14 to 1.2, 18 to 3.5), "line-dasharray" to arr(3, 2))
        }
        roads.forEach { r ->
            out += layer(r.id, "line", Layer.BASE.id, "transportation", any("class", r.classes), r.min) {
                layout("line-cap" to "round", "line-join" to "round")
                val width = r.width.map { it.first to if (satellite) it.second * .45 else it.second }.toTypedArray()
                paint("line-color" to if (satellite) "#FFFFFF" else r.color, "line-width" to zoom(1.4, *width), "line-opacity" to see)
            }
        }
        out += layer(CYCLE_PATHS, "line", Layer.BASE.id, "transportation", cycle, 12.0) {
            layout("line-cap" to "round", "line-join" to "round")
            paint("line-color" to ink.cycle, "line-width" to zoom(1.3, 12 to .7, 14 to 1.4, 18 to 5.0))
        }
        out += layer("trein", "line", Layer.BASE.id, "transportation", any("class", "rail"), 8.0) {
            paint("line-color" to ink.rail, "line-width" to zoom(1.4, 8 to .6, 14 to 1.6, 18 to 4.0))
        }
        out += layer("tram", "line", Layer.BASE.id, "transportation", any("class", "transit"), 13.0) {
            paint("line-color" to ink.rail, "line-width" to zoom(1.4, 13 to .5, 18 to 2.4), "line-opacity" to .7)
        }
        out += layer("grens", "line", Layer.BASE.id, "boundary", arr("all", arr("<=", arr("get", "admin_level"), 2), arr("!=", arr("get", "maritime"), 1))) {
            paint("line-color" to ink.contour, "line-width" to zoom(1.2, 3 to .6, 10 to 2.0), "line-dasharray" to arr(4, 2))
        }
    }

    private fun rail(out: MutableList<JSONObject>, mode: RailMode, dark: Boolean) {
        val halo = if (dark) "#1A1C1F" else "#FFFFFF"
        val yard = if (dark) "#C9B27A" else "#4A4A4A"
        val kind = arr("get", "soort")
        val old = arr("==", kind, "oud")
        val siding = arr("any", arr("==", kind, "zij"), arr("has", "dienst"))
        val main = arr("all", arr("!", old), arr("!", siding))
        // Kleuren van OpenRailwayMap; zijspoor is daar zwart, wat op een donkere kaart onzichtbaar zou zijn.
        val infra = arr("match", kind, "snel", "#FF0C00", "hoofd", "#FF8100", "zijlijn", if (dark) "#D6C81E" else "#C4B600",
            "industrie", if (dark) "#C98A5A" else "#87491D", "toerisme", if (dark) "#A893C4" else "#5B4D70", "tram", "#D877B8", "subway", if (dark) "#7C7AFF" else "#0300C3",
            "light_rail", "#00BD14", "monorail", "#00BD8B", "funicular", "#D87777", "narrow_gauge", "#A9C400", yard)
        val speed = arr("case", arr("!", arr("has", "kmu")), "#8A9A92", arr("interpolate", arr("linear"), arr("get", "kmu"),
            20, "#3E5BDB", 60, "#41A5FF", 90, "#1AD4D0", 120, "#09DC6B", 160, "#73E600", 200, "#D9E335", 250, "#FEAF34", 300, "#F25A17", 350, "#A51B02"))
        val volt = arr("coalesce", arr("get", "volt"), 0)
        val direct = arr("==", arr("coalesce", arr("get", "hz"), 0), 0)
        val power = arr("case",
            arr("==", volt, 0), if (dark) "#8A9A92" else "#2B2B2B",
            arr("all", direct, arr("==", volt, 3000)), if (dark) "#5B7CFF" else "#0000FF",
            arr("all", direct, arr("==", volt, 1500)), "#0098CB",
            arr("all", direct, arr("==", volt, 750)), "#F930FF",
            arr("all", direct, arr("<", volt, 750)), "#FF79B8",
            arr("==", volt, 15000), "#00CB66", arr("==", volt, 25000), "#FF2020",
            "#F1F100")
        val color: Any = when (mode) { RailMode.INFRA -> infra; RailMode.SPEED -> speed; RailMode.POWER -> power; RailMode.SIGNALS -> if (dark) "#9DB3A8" else "#5F7369" }
        val id = "$RAIL_PREFIX${mode.name}"
        fun line(suffix: String, filter: JSONArray, min: Double, build: Build.() -> Unit) {
            out += layer("$id-$suffix", "line", RAIL, "spoor", filter, min) {
                layout("line-join" to "round"); build()
            }
        }
        line("rand", main, 5.0) { paint("line-color" to halo, "line-width" to zoom(1.4, 5 to 1.2, 7 to 1.8, 12 to 3.4, 16 to 6.0, 18 to 9.0), "line-opacity" to .8) }
        line("oud", old, 10.0) { paint("line-color" to if (dark) "#A08C80" else "#70584D", "line-width" to zoom(1.4, 10 to .8, 16 to 2.5), "line-dasharray" to arr(2.5, 2.5)) }
        line("zij", siding, 10.5) { paint("line-color" to color, "line-width" to zoom(1.4, 11 to .5, 14 to 1.2, 18 to 4.0)) }
        line("lijn", main, 5.0) { paint("line-color" to color, "line-width" to zoom(1.4, 5 to .6, 7 to 1.0, 12 to 2.0, 16 to 3.6, 18 to 6.0)) }
        if (mode == RailMode.SPEED) out += layer("$id-tekst", "symbol", RAIL, "spoor", arr("all", main, arr("has", "kmu")), 12.0) {
            layout("symbol-placement" to "line", "text-field" to arr("to-string", arr("get", "kmu")), "text-font" to arr("Noto Sans Bold"), "text-size" to 11,
                "symbol-spacing" to 220)
            paint("text-color" to if (dark) "#F1F3F4" else "#1E2226", "text-halo-color" to halo, "text-halo-width" to 1.6)
        }
        if (mode == RailMode.INFRA) out += layer("$id-nummer", "symbol", RAIL, "spoor", arr("all", main, arr("has", "lijn")), 10.0) {
            layout("symbol-placement" to "line", "text-field" to arr("get", "lijn"), "text-font" to arr("Noto Sans Bold"), "text-size" to 11,
                "symbol-spacing" to 380)
            paint("text-color" to if (dark) "#FFC78F" else "#8A3F00", "text-halo-color" to halo, "text-halo-width" to 1.8)
        }
        if (mode == RailMode.SIGNALS) {
            out += layer("$id-sein", "circle", RAIL, "sein", null, 13.0) {
                paint("circle-color" to "#FFC107", "circle-stroke-color" to "#0E1F18", "circle-stroke-width" to 1.2, "circle-radius" to zoom(1.4, 13 to 2.2, 18 to 6.0))
            }
            out += layer("$id-naam", "symbol", RAIL, "sein", null, 15.0) {
                layout("text-field" to arr("coalesce", arr("get", "naam"), ""), "text-font" to arr("Noto Sans Regular"), "text-size" to 11,
                    "text-anchor" to "left", "text-offset" to arr(.7, 0))
                paint("text-color" to if (dark) "#F1F3F4" else "#1E2226", "text-halo-color" to halo, "text-halo-width" to 1.4)
            }
        }
    }

    private fun stations(out: MutableList<JSONObject>, ink: Ink) {
        out += layer("spoor-station", "symbol", RAIL, "station", null, 9.5) {
            layout("text-field" to arr("coalesce", arr("get", "nl"), arr("get", "naam")), "text-font" to arr("case", arr("==", arr("get", "soort"), "station"), arr("literal", arr("Noto Sans Bold")), arr("literal", arr("Noto Sans Regular"))),
                "text-size" to zoom(1.2, 8 to 10.0, 14 to 13.0), "symbol-sort-key" to arr("match", arr("get", "soort"), "station", 0, "halt", 1, 2), "text-max-width" to 8, "text-padding" to 6)
            paint("text-color" to ink.strong, "text-halo-color" to ink.halo, "text-halo-width" to 1.8)
        }
    }

    private fun ovLines(out: MutableList<JSONObject>, o: Ov, dark: Boolean) {
        val color = ovColor(o, dark)
        val mine = arr("==", arr("get", "soort"), o.name)
        val from = when (o) { Ov.TRAIN -> 6.0; Ov.TRAM -> 10.0; Ov.BUS -> 11.0 }
        val width = when (o) {
            Ov.TRAIN -> arrayOf(6 to .9, 9 to 1.8, 12 to 3.2, 15 to 5.0, 18 to 9.0)
            Ov.TRAM -> arrayOf(10 to 1.0, 12 to 2.0, 15 to 3.6, 18 to 7.0)
            Ov.BUS -> arrayOf(11 to .7, 13 to 1.8, 15 to 3.0, 18 to 6.0)
        }
        fun line(suffix: String, tint: String, wide: Array<Pair<Int, Double>>, more: Build.() -> Unit = {}) {
            out += layer("$OV_PREFIX-${o.name}-$suffix", "line", OV_PREFIX, "lijn", mine, from) {
                layout("line-cap" to "round", "line-join" to "round"); paint("line-color" to tint, "line-width" to zoom(1.4, *wide)); more()
            }
        }
        // Geel op een lichte kaart heeft een donkere rand nodig, de andere kleuren juist een lichte.
        line("rand", if (dark) "#14181C" else if (o == Ov.BUS) "#3A2E00" else "#FFFFFF", width.map { it.first to it.second + if (it.first < 12) .6 else 2.0 }.toTypedArray()) { paint("line-opacity" to .85) }
        line("lijn", color, width)
        // Wit streepje op het spoor, zoals op een papieren kaart.
        if (o == Ov.TRAIN) out += layer("$OV_PREFIX-${o.name}-streep", "line", OV_PREFIX, "lijn", mine, 11.0) {
            paint("line-color" to "#FFFFFF", "line-width" to zoom(1.4, 11 to .7, 15 to 1.3, 18 to 2.4), "line-dasharray" to arr(5, 5))
        }
        else out += layer(badgeImage(o), "symbol", OV_PREFIX, "lijn", arr("all", mine, arr("has", "nr")), if (o == Ov.TRAM) 11.5 else 12.8) {
            layout("symbol-placement" to "line", "symbol-spacing" to if (o == Ov.TRAM) 260 else 340, "text-field" to arr("get", "nr"), "text-font" to arr("Noto Sans Bold"), "text-size" to 11,
                "text-rotation-alignment" to "viewport", "icon-rotation-alignment" to "viewport", "text-pitch-alignment" to "viewport", "text-max-angle" to 90,
                "icon-image" to badgeImage(o), "icon-text-fit" to "both", "text-padding" to 8, "symbol-sort-key" to arr("length", arr("get", "nr")))
            paint("text-color" to if (o == Ov.TRAM && !dark) "#FFFFFF" else "#14181C")
        }
    }

    private fun ovStops(out: MutableList<JSONObject>, o: Ov, ink: Ink, dark: Boolean) {
        val kinds = when (o) { Ov.TRAIN -> listOf("station", "halt"); Ov.TRAM -> listOf("tram_stop"); Ov.BUS -> listOf("bus_stop") }
        val from = when (o) { Ov.TRAIN -> 8.5; Ov.TRAM -> 12.0; Ov.BUS -> 13.2 }
        val named = when (o) { Ov.TRAIN -> 9.5; Ov.TRAM -> 13.0; Ov.BUS -> 14.6 }
        val name = arr("coalesce", arr("get", "nl"), arr("get", "naam"))
        out += layer(stopImage(o), "symbol", OV_PREFIX, "halte", any("soort", kinds), from) {
            layout("icon-image" to stopImage(o), "icon-size" to if (o == Ov.TRAIN) zoom(1.2, 8 to .45, 11 to .75, 14 to 1.0) else zoom(1.2, 12 to .6, 15 to 1.0), "icon-allow-overlap" to (o != Ov.TRAIN),
                // Haltes liggen dicht op elkaar: ze mogen de lijnnummers niet verdringen.
                "icon-ignore-placement" to (o != Ov.TRAIN),
                "text-field" to arr("step", arr("zoom"), "", named, name), "text-font" to arr(if (o == Ov.TRAIN) "Noto Sans Bold" else "Noto Sans Regular"), "text-size" to zoom(1.2, 9 to 10.5, 14 to if (o == Ov.TRAIN) 13.5 else 11.5),
                "text-anchor" to "top", "text-offset" to arr(0, if (o == Ov.TRAIN) 1.05 else .6), "text-optional" to true, "text-max-width" to 8, "text-padding" to 4,
                // Eerst de stations en de drukste haltes een naam geven.
                "symbol-sort-key" to if (o == Ov.TRAIN) arr("match", arr("get", "soort"), "station", 0, 1) else arr("-", 0, arr("coalesce", arr("get", "druk"), 0)))
            paint("text-color" to ink.strong, "text-halo-color" to ink.halo, "text-halo-width" to 1.8)
        }
    }

    private fun labels(out: MutableList<JSONObject>, ink: Ink, topo: Boolean) {
        // Straten in de taal ter plaatse, landen en grote steden in het Nederlands waar dat bestaat.
        val local = arr("coalesce", arr("get", "name"), arr("get", "name:latin"), "")
        val dutch = arr("coalesce", arr("get", "name:nl"), arr("get", "name:latin"), arr("get", "name"), "")
        fun text(id: String, source: String, filter: JSONArray?, min: Double, field: Any, font: String, size: Any, color: String, max: Double = 24.0, more: Build.() -> Unit = {}) {
            out += layer(id, "symbol", Layer.BASE.id, source, filter, min) {
                if (max < 24) put("maxzoom", max)
                layout("text-field" to field, "text-font" to arr(font), "text-size" to size)
                paint("text-color" to color, "text-halo-color" to ink.halo, "text-halo-width" to 1.5)
                more()
            }
        }
        text("beeknaam", "waterway", null, 13.0, local, "Noto Sans Italic", 11.5, ink.waterText) { layout("symbol-placement" to "line", "symbol-spacing" to 350) }
        text("waternaam", "water_name", null, 9.0, local, "Noto Sans Italic", 12, ink.waterText) {
            layout("text-max-width" to 7)
        }
        text("straatnaam", "transportation_name", arr("!", any("class", "rail", "motorway")), 13.0, local, "Noto Sans Regular", zoom(1.2, 13 to 10.5, 18 to 15.0), ink.text) {
            layout("symbol-placement" to "line", "symbol-spacing" to 300)
        }
        if (topo) text("top", "mountain_peak", arr("any", arr("has", "name"), arr("has", "ele")), 10.0,
            arr("case", arr("!", arr("has", "ele")), local, arr("!", arr("has", "name")), arr("concat", arr("to-string", arr("get", "ele")), " m"),
                arr("concat", local, "\n", arr("to-string", arr("get", "ele")), " m")), "Noto Sans Bold", 11, ink.strong)
        text("huisnummer", "housenumber", null, 17.0, arr("get", "housenumber"), "Noto Sans Regular", 10.5, ink.text)
        // Eerst de bekendste plekken; pas dichterbij de rest. Stip en naam verdwijnen samen als er geen plaats is.
        val rank = arr("coalesce", arr("get", "rank"), 99)
        // Haltes apart: staat de OV-laag aan, dan tekent die ze al.
        val stop = any("class", "bus", "railway")
        for ((id, which) in listOf("poi" to arr("!", stop), POI_STOPS to stop)) text(id, "poi", arr("all", which, arr("<=", rank, arr("step", arr("zoom"), 3, 15.5, 8, 16.5, 25, 17.5, 999))), 14.0, local, "Noto Sans Regular", 11.5, ink.strong) {
            layout("icon-image" to DOT, "text-anchor" to "top", "text-offset" to arr(0, .55), "text-max-width" to 8, "text-padding" to 6, "symbol-sort-key" to rank)
        }
        text("plaats-klein", "place", any("class", "village", "hamlet", "suburb", "quarter", "neighbourhood", "isolated_dwelling"), 10.5, local, "Noto Sans Regular",
            zoom(1.2, 10 to 11.0, 15 to 15.0), ink.text, 16.5) { layout("text-max-width" to 8) }
        text("plaats-groot", "place", any("class", "city", "town"), 5.0, dutch, "Noto Sans Bold", zoom(1.2, 5 to 11.0, 9 to 14.0, 13 to 19.0), ink.strong, 15.0) {
            layout("text-max-width" to 8, "symbol-sort-key" to arr("coalesce", arr("get", "rank"), 50))
        }
        text("land", "place", any("class", "country"), 2.0, dutch, "Noto Sans Bold", zoom(1.2, 2 to 11.0, 6 to 17.0), ink.text, 7.0)
    }

    // Kleine bouwstenen voor de JSON.
    internal class Build(val json: JSONObject) {
        private fun merge(key: String, values: Array<out Pair<String, Any>>) {
            val o = json.optJSONObject(key) ?: JSONObject().also { json.put(key, it) }
            values.forEach { (k, v) -> o.put(k, v) }
        }
        fun paint(vararg v: Pair<String, Any>) = merge("paint", v)
        fun layout(vararg v: Pair<String, Any>) = merge("layout", v)
        fun put(k: String, v: Any) { json.put(k, v) }
    }
    private fun layer(id: String, type: String, source: String?, sourceLayer: String?, filter: JSONArray? = null, min: Double = 0.0, build: Build.() -> Unit): JSONObject {
        val o = JSONObject().put("id", id).put("type", type)
        if (source != null) o.put("source", source)
        if (sourceLayer != null) o.put("source-layer", sourceLayer)
        if (filter != null) o.put("filter", filter)
        if (min > 0) o.put("minzoom", min)
        Build(o).build()
        return o
    }
    private fun arr(vararg v: Any): JSONArray = JSONArray().apply { v.forEach { put(it) } }
    private fun any(key: String, vararg v: String) = any(key, v.toList())
    private fun any(key: String, v: List<String>) = arr("in", arr("get", key), arr("literal", JSONArray(v)))
    private fun zoom(base: Double, vararg stops: Pair<Int, Double>): JSONArray =
        arr("interpolate", arr("exponential", base), arr("zoom")).apply { stops.forEach { (z, v) -> put(z); put(v) } }
}
