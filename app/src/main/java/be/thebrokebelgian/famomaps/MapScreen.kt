package be.thebrokebelgian.famomaps

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PointF
import android.graphics.RectF
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.toColorInt
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.floor
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.LocationComponentOptions
import org.maplibre.android.location.OnCameraTrackingChangedListener
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.CustomGeometrySource
import org.maplibre.android.style.sources.CustomGeometrySourceOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.GeometryTileProvider
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString

/** Een plek op de kaart. [id] is enkel gevuld voor bewaarde plekken. */
data class Place(val name: String, val detail: String, val at: Point, val id: Long = 0, /** De naam in het eigen schrift, als dat niet het onze is. Daarmee zoeken we de zaak op. */ val own: String? = null)

/** Hoe de kaart gedraaid staat: noorden boven, je rij- of wandelrichting boven, of zoals je ze zelf met twee vingers draaide. */
enum class Turned { NORTH, COURSE, FREE }

/** Brug tussen Compose en MapLibre: houdt bij wat de kaart toont en voert opdrachten uit. */
class MapControl(private val context: Context, private val tiles: Tiles) {
    var bearing by mutableDoubleStateOf(0.0); private set
    var zoom by mutableDoubleStateOf(0.0); private set
    /** Blijft de kaart op je positie staan? Los daarvan zegt [turned] hoe ze gedraaid is. */
    var following by mutableStateOf(false); private set
    var turned by mutableStateOf(Turned.NORTH); private set
    var onTap: (Place?) -> Unit = {}
    /** Vinger vasthouden tijdens het plannen kiest de bestemming. */
    var onHold: ((Place?) -> Unit)? = null
    private var map: MapLibreMap? = null
    private var shown: Look? = null
    private var marked: Point? = null
    private var located = false
    private var contourTiles: ContourTiles? = null

    fun attach(m: MapLibreMap, start: CameraPosition) {
        map = m
        m.cameraPosition = start
        // Standaard kan je niet meer draaien zodra je vingers ook zoomen, en dat doen ze bijna altijd.
        m.uiSettings.apply { isCompassEnabled = false; isLogoEnabled = false; isAttributionEnabled = false; isRotateGesturesEnabled = true; isDisableRotateWhenScaling = false }
        // Staat hier voor de positiestip haar eigen luisteraar toevoegt: die zou het volgen stoppen zodra je draait.
        m.addOnRotateListener(object : MapLibreMap.OnRotateListener {
            override fun onRotateBegin(detector: org.maplibre.android.gestures.RotateGestureDetector) { if (turned != Turned.FREE) { turned = Turned.FREE; if (located) steer(0) } }
            override fun onRotate(detector: org.maplibre.android.gestures.RotateGestureDetector) = Unit
            override fun onRotateEnd(detector: org.maplibre.android.gestures.RotateGestureDetector) = Unit
        })
        m.setMaxZoomPreference(19.0)
        m.addOnCameraMoveListener { bearing = m.cameraPosition.bearing; zoom = m.cameraPosition.zoom }
        // Hoogtelijnen die door een weggevallen verbinding ontbraken, opnieuw proberen zodra de kaart stilstaat.
        m.addOnCameraIdleListener {
            val source = m.style?.takeIf { it.isFullyLoaded }?.getSourceAs<CustomGeometrySource>(CONTOURS)
            if (source != null) contourTiles?.takeMissing()?.forEach { source.invalidateTile(it.z, it.x, it.y) }
        }
        m.addOnCameraMoveStartedListener { if (it == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) chasing = false }
        m.addOnMapClickListener { tap(it); true }
        m.addOnMapLongClickListener { (onHold ?: onTap)(Place("Gekozen plek", coordinates(it), it.point())); true }
        zoom = start.zoom
        shown?.let { val s = it; shown = null; show(s) }
    }
    fun detach() { map = null; located = false }

    /** In 3D kijk je schuin; twee vingers omhoog of omlaag kantelt verder. */
    private val tilt: Double get() = if (shown?.depth == true) 52.0 else 0.0

    /** Past de kaart aan. Lagen aan- of uitzetten hoeft de stijl niet te herladen. */
    fun show(look: Look) {
        val before = shown
        shown = look
        val m = map ?: return
        if (look.depth != (before?.depth ?: false) && !guiding) m.easeCamera(CameraUpdateFactory.tiltTo(tilt), 500)
        val style = m.style
        if (look.sameStyle(before) && style != null && style.isFullyLoaded) { visibility(style, look); boats(style); flow(style); return }
        m.setStyle(ovImages(Style.Builder().fromJson(MapStyle.json(look)).withImage(MapStyle.DOT, context.getDrawable(R.drawable.stip)!!), look.dark || look.base == BaseMap.SATELLITE)) { s ->
            if (look.base == BaseMap.TOPO) contours(s, look.dark)
            // Wat intussen geschakeld werd, en de hoogtelijnen die niet in de stijl zelf zitten.
            visibility(s, shown ?: look)
            flow(s)
            routes(s)
            bikes(s)
            boats(s)
            trains(s)
            pin(s)
            if (guiding) guiding = false else if (located) locate(s)
        }
    }

    private fun visibility(style: Style, look: Look) = style.layers.forEach { l ->
        MapStyle.visible(l.id, look)?.let { l.setProperties(PropertyFactory.visibility(if (it) Property.VISIBLE else Property.NONE)) }
    }

    /** Haltes en lijnnummers van het openbaar vervoer. Vorm en kleur samen zeggen wat het is: rond voor de tram, vierkant voor de bus. */
    private fun ovImages(style: Style.Builder, dark: Boolean): Style.Builder {
        val d = context.resources.displayMetrics.density
        fun image(size: Float, draw: (android.graphics.Canvas, android.graphics.Paint) -> Unit): android.graphics.Bitmap {
            val px = Math.round(size * d)
            return android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888).also { b ->
                draw(android.graphics.Canvas(b).apply { scale(d, d) }, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG))
            }
        }
        val edge = 0xFF14181C.toInt()
        Ov.LINES.forEach { o ->
            val color = MapStyle.ovColor(o, dark).toColorInt()
            style.withImage(MapStyle.stopImage(o), when (o) {
                Ov.TRAIN -> image(26f) { c, p ->
                    p.color = 0xFFFFFFFF.toInt(); c.drawCircle(13f, 13f, 12.5f, p)
                    p.color = color; c.drawCircle(13f, 13f, 10.5f, p)
                    c.translate(5.8f, 5.8f); c.scale(.6f, .6f)
                    p.color = edge; p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 2.2f; p.strokeCap = android.graphics.Paint.Cap.ROUND; p.strokeJoin = android.graphics.Paint.Join.ROUND
                    c.drawPath(androidx.core.graphics.PathParser.createPathFromPathData(Glyph.TRAIN.path), p)
                }
                Ov.TRAM -> image(12f) { c, p ->
                    p.color = color; c.drawCircle(6f, 6f, 6f, p)
                    p.color = 0xFFFFFFFF.toInt(); c.drawCircle(6f, 6f, 3.8f, p)
                }
                else -> image(12f) { c, p ->
                    p.color = edge; c.drawRoundRect(1f, 1f, 11f, 11f, 2.6f, 2.6f, p)
                    p.color = 0xFFFFFFFF.toInt(); c.drawRoundRect(3f, 3f, 9f, 9f, 1.2f, 1.2f, p)
                }
            })
            // Alleen het midden rekt uit met het nummer mee; de hoeken blijven rond.
            if (o != Ov.TRAIN) {
                val badge = image(20f) { c, p -> p.color = color; c.drawRoundRect(0f, 0f, 20f, 20f, 5f, 5f, p) }
                val middle = listOf(org.maplibre.android.maps.ImageStretches(7 * d, 13 * d))
                style.withImage(MapStyle.badgeImage(o), badge, middle, middle, org.maplibre.android.maps.ImageContent(4 * d, 3 * d, 16 * d, 17 * d))
            }
        }
        Venue.entries.forEach { s ->
            style.withImage(MapStyle.spotImage(s), image(26f) { c, p ->
                p.color = 0xFFFFFFFF.toInt(); c.drawCircle(13f, 13f, 13f, p)
                p.color = 0xFF000000.toInt() or s.color; c.drawCircle(13f, 13f, 11.5f, p)
                c.translate(5.2f, 5.2f); c.scale(.65f, .65f)
                p.color = 0xFFFFFFFF.toInt(); p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 2.2f; p.strokeCap = android.graphics.Paint.Cap.ROUND; p.strokeJoin = android.graphics.Paint.Join.ROUND
                c.drawPath(androidx.core.graphics.PathParser.createPathFromPathData(s.glyph.path), p)
            })
        }
        return style
    }

    private fun contours(style: Style, dark: Boolean) {
        val provider = ContourTiles(tiles.heights)
        contourTiles = provider
        style.addSource(CustomGeometrySource(CONTOURS, CustomGeometrySourceOptions().withMinZoom(10).withMaxZoom(14).withBuffer(16).withTolerance(.4f), provider))
        fun line(id: String, big: Boolean) = LineLayer(id, CONTOURS).withFilter(Expression.eq(Expression.get("groot"), Expression.literal(big))).withProperties(
            PropertyFactory.lineColor(MapStyle.contourColor(dark)), PropertyFactory.lineOpacity(if (big) .62f else .32f), PropertyFactory.lineWidth(if (big) 1.2f else .8f))
        style.addLayerBelow(line("hoogtelijn", false), MapStyle.ABOVE_CONTOURS)
        style.addLayerBelow(line("hoogtelijn-groot", true), MapStyle.ABOVE_CONTOURS)
        style.addLayerBelow(SymbolLayer("hoogtelijn-tekst", CONTOURS).withFilter(Expression.eq(Expression.get("groot"), Expression.literal(true))).withProperties(
            PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE), PropertyFactory.symbolSpacing(420f),
            PropertyFactory.textField(Expression.toString(Expression.get("hoogte"))), PropertyFactory.textFont(arrayOf("Noto Sans Regular")), PropertyFactory.textSize(10.5f),
            PropertyFactory.textColor(MapStyle.textColor(dark)), PropertyFactory.textHaloColor(MapStyle.haloColor(dark)), PropertyFactory.textHaloWidth(1.4f)
        ).apply { minZoom = 12.5f }, "beeknaam")
    }

    /** Markering op de gekozen plek. */
    fun mark(p: Point?) { marked = p; map?.style?.takeIf { it.isFullyLoaded }?.let(::pin) }
    private fun pin(style: Style) {
        val data = marked?.let { Feature.fromGeometry(org.maplibre.geojson.Point.fromLngLat(it.lon, it.lat)) }
        val source = style.getSourceAs<GeoJsonSource>(PIN)
        val all = FeatureCollection.fromFeatures(listOfNotNull(data))
        if (source != null) { source.setGeoJson(all); return }
        style.addSource(GeoJsonSource(PIN, all))
        context.getDrawable(R.drawable.marker)?.let { style.addImage(PIN, it) }
        style.addLayer(SymbolLayer(PIN, PIN).withProperties(PropertyFactory.iconImage(PIN), PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
            PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true)))
    }

    private fun tap(at: LatLng) {
        val m = map ?: return
        val c = m.projection.toScreenLocation(at)
        val r = 18 * context.resources.displayMetrics.density
        onNode?.let { pick ->
            if (m.style?.getLayer(MapStyle.NODES) == null) return@let
            val near = m.queryRenderedFeatures(RectF(c.x - r, c.y - r, c.x + r, c.y + r), MapStyle.NODES).filter { it.geometry() is org.maplibre.geojson.Point }.minByOrNull {
                val p = it.geometry() as org.maplibre.geojson.Point
                m.projection.toScreenLocation(LatLng(p.latitude(), p.longitude())).let { s -> PointF(s.x - c.x, s.y - c.y).length() }
            }
            val nr = near?.text("nr")
            if (nr != null) { val p = near.geometry() as org.maplibre.geojson.Point; pick(nr, Point(p.latitude(), p.longitude())); return }
        }
        // Een trein gaat voor op wat eronder ligt.
        onTrain?.let { pick ->
            if (m.style?.getLayer(TRAIN) == null) return@let
            val near = m.queryRenderedFeatures(RectF(c.x - r, c.y - r, c.x + r, c.y + r), TRAIN).filter { it.geometry() is org.maplibre.geojson.Point }.minByOrNull {
                val p = it.geometry() as org.maplibre.geojson.Point
                m.projection.toScreenLocation(LatLng(p.latitude(), p.longitude())).let { s -> PointF(s.x - c.x, s.y - c.y).length() }
            }
            near?.text("id")?.let { pick(it); return }
        }
        val layers = (MapStyle.TAPPABLE + VELO + BOAT + COACH + "$FLOW-melding").filter { m.style?.getLayer(it) != null }.toTypedArray()
        val hits = if (layers.isEmpty()) emptyList() else m.queryRenderedFeatures(RectF(c.x - r, c.y - r, c.x + r, c.y + r), *layers)
        val hit = hits.filter { it.geometry() is org.maplibre.geojson.Point && it.title() != null }.minByOrNull {
            val p = it.geometry() as org.maplibre.geojson.Point
            val s = m.projection.toScreenLocation(LatLng(p.latitude(), p.longitude()))
            // Een station met deelfietsen gaat voor op de winkel ernaast: die laag zet je enkel daarvoor aan.
            PointF(s.x - c.x, s.y - c.y).length() - if (it.text("stand") != null) 2 * r else 0f
        }
        onTap(hit?.let {
            val p = it.geometry() as org.maplibre.geojson.Point
            Place(it.title()!!, it.text("stand") ?: listOfNotNull(Kinds.label(it.text("soort"), it.text("subclass"), it.text("class")), it.text("code"), it.text("lijnen")?.let(::served)).joinToString(", "), Point(p.latitude(), p.longitude()), own = it.text(VectorTile.OWN))
        })
    }
    private fun Feature.text(key: String): String? = if (hasNonNullValueForProperty(key)) getStringProperty(key) else null
    private fun served(all: String) = (if (',' in all) "lijnen " else "lijn ") + all
    private fun Feature.title(): String? = text("nl") ?: text("naam") ?: text("name") ?: text("name:latin")

    /** Gezet zolang je een knooppuntenroute kan samenstellen. */
    var onNode: ((String, Point) -> Unit)? = null

    // Autolaag
    /** Klaar om te tekenen. Duizenden wegen omzetten duurt te lang voor de hoofddraad: dan reageert de kaart even niet. */
    class Drawn(val lines: FeatureCollection, val points: FeatureCollection)
    private var drawn: Drawn? = null
    /** Wat de kaart al kreeg, om het niet nog eens te sturen bij elke schakelaar. */
    private var sent: Pair<FeatureCollection?, FeatureCollection?> = null to null
    suspend fun flow(s: Roads.Scene?) {
        if (s == null && drawn == null) return
        drawn = if (s == null) null else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { Drawn(
            FeatureCollection.fromFeatures(s.strips.map { x -> Feature.fromGeometry(LineString.fromLngLats(x.line.map { org.maplibre.geojson.Point.fromLngLat(it.lon, it.lat) })).apply { addStringProperty("kleur", "#%06X".format(x.flow.color)); addNumberProperty("erg", x.flow.ordinal); addNumberProperty("groot", if (x.fast) 1 else 0) } }),
            FeatureCollection.fromFeatures(s.signs.map { x -> Feature.fromGeometry(org.maplibre.geojson.Point.fromLngLat(x.at.lon, x.at.lat)).apply { addStringProperty("naam", x.kind.label); addStringProperty("stand", FlowLayer.detail(x)); addStringProperty("beeld", "$FLOW-${x.kind.name}"); addNumberProperty("rang", x.kind.ordinal) } })) }
        map?.style?.takeIf { it.isFullyLoaded }?.let(::flow)
    }
    fun clearFlow() { if (drawn == null) return; drawn = null; map?.style?.takeIf { it.isFullyLoaded }?.let(::flow) }
    /** De Duitse snelwegen in beeld, zoals ze op de kaart genummerd staan. */
    fun highways(): Set<String> {
        val m = map ?: return emptySet(); val view = RectF(0f, 0f, m.width, m.height)
        val names = (m.style?.getSource(Layer.BASE.id) as? org.maplibre.android.style.sources.VectorSource)?.querySourceFeatures(arrayOf("transportation_name"), Expression.eq(Expression.get("class"), Expression.literal("motorway"))).orEmpty()
        return names.filter { f -> f.geometry().let { g -> (g as? LineString)?.coordinates()?.any { p -> m.projection.toScreenLocation(LatLng(p.latitude(), p.longitude())).let { view.contains(it.x, it.y) } } ?: true } }
            .flatMap { it.text("ref").orEmpty().split(';') }.mapNotNull { Drive.number(it) }.filter { it.startsWith("A") }.toSet()
    }
    private fun flow(style: Style) {
        val auto = shown?.auto.orEmpty(); val none = FeatureCollection.fromFeatures(emptyList<Feature>())
        val strips = drawn?.lines?.takeIf { Auto.FLOW in auto } ?: none; val signs = drawn?.points?.takeIf { Auto.NEWS in auto } ?: none
        val lines = style.getSourceAs<GeoJsonSource>(FLOW); val points = style.getSourceAs<GeoJsonSource>("$FLOW-melding")
        if (lines != null && points != null) { if (strips !== sent.first) lines.setGeoJson(strips); if (signs !== sent.second) points.setGeoJson(signs); sent = strips to signs; return }
        if (strips === none && signs === none) return
        sent = strips to signs
        style.addSource(GeoJsonSource(FLOW, strips)); style.addSource(GeoJsonSource("$FLOW-melding", signs))
        fun line(id: String, filter: Expression, from: Float) = LineLayer(id, FLOW).withFilter(filter).withProperties(
            PropertyFactory.lineColor(Expression.toColor(Expression.get("kleur"))), PropertyFactory.lineCap(Property.LINE_CAP_BUTT), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            // Elke rijrichting een eigen kant: van ver liggen ze anders op elkaar.
            PropertyFactory.lineOffset(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(7, 1f), Expression.stop(11, 1.8f), Expression.stop(14, 1f), Expression.stop(16, 0f))),
            PropertyFactory.lineWidth(Expression.interpolate(Expression.exponential(1.4f), Expression.zoom(), Expression.stop(7, 1.8f), Expression.stop(11, 3.2f), Expression.stop(14, 5f), Expression.stop(18, 11f)))).apply { minZoom = from }
        fun both(a: Expression, b: Expression) = Expression.all(a, b)
        val bad = Expression.gt(Expression.get("erg"), Expression.literal(0)); val good = Expression.eq(Expression.get("erg"), Expression.literal(0)); val big = Expression.eq(Expression.get("groot"), Expression.literal(1)); val small = Expression.eq(Expression.get("groot"), Expression.literal(0))
        // Routes gaan erboven, zodat je altijd ziet waar je naartoe moet.
        listOf(line("$FLOW-vlot", both(good, big), 9f), line("$FLOW-vlot-klein", both(good, small), 12f), line("$FLOW-traag-klein", both(bad, small), 10.5f), line("$FLOW-traag", both(bad, big), 6.5f)).forEach { style.addLayerBelow(it, MapStyle.FIRST_LABEL) }
        Hazard.entries.forEach { k -> style.addImage("$FLOW-${k.name}", drawSign(k)) }
        val layer = SymbolLayer("$FLOW-melding", "$FLOW-melding").withProperties(PropertyFactory.iconImage(Expression.get("beeld")), PropertyFactory.symbolSortKey(Expression.get("rang")), PropertyFactory.iconPadding(1f),
            PropertyFactory.iconSize(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(8, .6f), Expression.stop(13, 1f)))).apply { minZoom = 8f }
        val under = listOf(VELO, BOAT, TRAIN, PIN).firstOrNull { style.getLayer(it) != null }
        if (under != null) style.addLayerBelow(layer, under) else style.addLayer(layer)
    }
    private fun drawSign(k: Hazard): android.graphics.Bitmap {
        val d = context.resources.displayMetrics.density; val size = (26 * d).toInt()
        val (color, glyph) = when (k) { Hazard.ACCIDENT, Hazard.BLOCKED, Hazard.QUEUE -> 0xFFE02424.toInt() to Glyph.WARN; Hazard.CLOSED -> 0xFFB91C1C.toInt() to Glyph.CLOSE; Hazard.OBSTACLE -> 0xFFC2570C.toInt() to Glyph.WARN; Hazard.LANES, Hazard.WORKS -> 0xFFB45309.toInt() to Glyph.WORKS }
        return android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888).also { b ->
            val c = android.graphics.Canvas(b); val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG); val m = size / 2f
            p.color = android.graphics.Color.WHITE; c.drawCircle(m, m, m, p); p.color = color; c.drawCircle(m, m, m - 1.8f * d, p)
            val path = androidx.core.graphics.PathParser.createPathFromPathData(glyph.path); val s = 14.5f * d / 24; path.transform(android.graphics.Matrix().apply { setScale(s, s); postTranslate(m - 12 * s, m - 12.3f * s) })
            p.color = android.graphics.Color.WHITE; p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 1.6f * d; p.strokeCap = android.graphics.Paint.Cap.ROUND; p.strokeJoin = android.graphics.Paint.Join.ROUND; c.drawPath(path, p)
        }
    }

    // Deelfietsen
    private var docks = emptyList<BikeDock>()
    fun bikes(all: List<BikeDock>) {
        if (all.isEmpty() && docks.isEmpty()) return
        docks = all
        map?.style?.takeIf { it.isFullyLoaded }?.let(::bikes)
    }

    private fun bikes(style: Style) {
        // Van ver een gekleurde stip, dichterbij een ring die zo vol is als het station, met het aantal fietsen erin.
        docks.map { Triple(ring(it), it.level, it.eighths) }.distinct().forEach { (id, level, eighths) -> if (style.getImage(id) == null) style.addImage(id, drawDock(level, eighths)) }
        val all = FeatureCollection.fromFeatures(docks.map { d ->
            Feature.fromGeometry(org.maplibre.geojson.Point.fromLngLat(d.place.at.lon, d.place.at.lat)).apply {
                addStringProperty("naam", d.place.name); addStringProperty("stand", d.detail()); addStringProperty("ring", ring(d)); addStringProperty("stip", "$VELO-${d.level.name}"); addStringProperty("aantal", d.bikes?.toString() ?: "")
            }
        })
        val source = style.getSourceAs<GeoJsonSource>(VELO)
        if (source != null) { source.setGeoJson(all); return }
        if (docks.isEmpty()) return
        style.addSource(GeoJsonSource(VELO, all))
        BikeLevel.entries.forEach { style.addImage("$VELO-${it.name}", drawDock(it, null)) }
        val layer = SymbolLayer(VELO, VELO).withProperties(
            PropertyFactory.iconImage(Expression.step(Expression.zoom(), Expression.get("stip"), Expression.stop(13, Expression.get("ring")))),
            PropertyFactory.iconSize(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(9, .4f), Expression.stop(12.9f, .8f), Expression.stop(13, .8f), Expression.stop(15, 1f))),
            PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.textField(Expression.step(Expression.zoom(), Expression.literal(""), Expression.stop(13, Expression.get("aantal")))), PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
            PropertyFactory.textSize(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(13, 9.5f), Expression.stop(15, 12f))),
            PropertyFactory.textAllowOverlap(true), PropertyFactory.textIgnorePlacement(true), PropertyFactory.textColor(MapStyle.textColor(night)))
        val under = listOf(TRAIN, PIN).firstOrNull { style.getLayer(it) != null }
        if (under != null) style.addLayerBelow(layer, under) else style.addLayer(layer)
    }
    /** Aanlegplaatsen van de boten in Antwerpen; eens gezet veranderen ze niet meer. */
    var piers: List<Pier> = emptyList()
        set(v) { field = v; map?.style?.takeIf { it.isFullyLoaded }?.let(::boats) }
    /** Haltes van Flibco en de Airport Express; ze horen bij de bussen. */
    var coaches: List<Pier> = emptyList()
        set(v) { field = v; map?.style?.takeIf { it.isFullyLoaded }?.let(::boats) }
    private fun boats(style: Style) { own(style, BOAT, Ov.BOAT, piers, Glyph.FERRY, android.graphics.Color.parseColor(MapStyle.ovColor(Ov.BOAT, false))); own(style, COACH, Ov.BUS, coaches, Glyph.BUS, 0xFF000000.toInt() or Ride.COACH.color) }
    private fun own(style: Style, id: String, kind: Ov, stops: List<Pier>, glyph: Glyph, color: Int) {
        val seen = shown?.ov?.contains(kind) == true
        val old = style.getLayer(id)
        if (old != null) { old.setProperties(PropertyFactory.visibility(if (seen) Property.VISIBLE else Property.NONE)); return }
        if (stops.isEmpty() || !seen) return
        if (style.getSource(id) == null) style.addSource(GeoJsonSource(id, FeatureCollection.fromFeatures(stops.map { p ->
            Feature.fromGeometry(org.maplibre.geojson.Point.fromLngLat(p.at.lon, p.at.lat)).apply { addStringProperty("naam", p.name); addStringProperty("stand", p.detail) }
        })))
        style.addImage(id, drawStop(glyph, color))
        val layer = SymbolLayer(id, id).withProperties(PropertyFactory.iconImage(id), PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconSize(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(9, .5f), Expression.stop(13, .85f), Expression.stop(15, 1f))),
            PropertyFactory.textField(Expression.step(Expression.zoom(), Expression.literal(""), Expression.stop(11.5f, Expression.get("naam")))), PropertyFactory.textFont(arrayOf("Noto Sans Bold")), PropertyFactory.textSize(12f),
            PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP), PropertyFactory.textOffset(arrayOf(0f, 1.1f)), PropertyFactory.textOptional(true), PropertyFactory.textColor(MapStyle.textColor(night)),
            PropertyFactory.textHaloColor(if (night) "#1A1C1F" else "#FFFFFF"), PropertyFactory.textHaloWidth(1.8f))
        layer.minZoom = 8.5f
        val under = listOf(TRAIN, PIN).firstOrNull { style.getLayer(it) != null }
        if (under != null) style.addLayerBelow(layer, under) else style.addLayer(layer)
    }
    private fun drawStop(glyph: Glyph, color: Int): android.graphics.Bitmap {
        val d = context.resources.displayMetrics.density; val size = (26 * d).toInt()
        return android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888).also { b ->
            val c = android.graphics.Canvas(b); val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG); val m = size / 2f
            p.color = android.graphics.Color.WHITE; c.drawCircle(m, m, m, p)
            p.color = color; c.drawCircle(m, m, m - 1.8f * d, p)
            val path = androidx.core.graphics.PathParser.createPathFromPathData(glyph.path)
            val k = 15.5f * d / 24; path.transform(android.graphics.Matrix().apply { setScale(k, k); postTranslate(m - 12 * k, m - 12 * k) })
            p.color = android.graphics.Color.WHITE; p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 1.5f * d; p.strokeCap = android.graphics.Paint.Cap.ROUND; p.strokeJoin = android.graphics.Paint.Join.ROUND
            c.drawPath(path, p)
        }
    }
    private fun ring(d: BikeDock) = "$VELO-${d.level.name}-${d.eighths}"
    /** Ring met [eighths] achtsten gevuld, of een volle stip als dat null is. */
    private fun drawDock(level: BikeLevel, eighths: Int?): android.graphics.Bitmap {
        val d = context.resources.displayMetrics.density
        val color = 0xFF000000.toInt() or level.color
        val size = Math.round((if (eighths == null) 16 else 32) * d)
        return android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888).also { image ->
            val c = android.graphics.Canvas(image).apply { scale(d, d) }
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            if (eighths == null) {
                paint.color = 0xFFFFFFFF.toInt(); c.drawCircle(8f, 8f, 8f, paint)
                paint.color = color; c.drawCircle(8f, 8f, 6.2f, paint)
                return@also
            }
            paint.color = 0xFFFFFFFF.toInt(); c.drawCircle(16f, 16f, 16f, paint)
            if (night) { paint.color = 0xFF1B2024.toInt(); c.drawCircle(16f, 16f, 14.8f, paint) }
            paint.style = android.graphics.Paint.Style.STROKE; paint.strokeWidth = 4f
            paint.color = (if (eighths == 0) 0xFF000000.toInt() else 0x47000000) or level.color; c.drawCircle(16f, 16f, 12.4f, paint)
            paint.color = color; if (eighths > 0) c.drawArc(3.6f, 3.6f, 28.4f, 28.4f, -90f, eighths * 45f, false, paint)
        }
    }

    // Treinen
    /** Gezet zolang een tik op een trein iets mag doen. */
    var onTrain: ((String) -> Unit)? = null
    var chasing by mutableStateOf(false)
    private var dots = emptyList<Dot>()
    private var line: Train? = null
    fun showTrain(t: Train?) { line = t; map?.style?.takeIf { it.isFullyLoaded }?.let(::routes) }
    fun trains(all: List<Dot>) {
        if (all.isEmpty() && dots.isEmpty()) return
        dots = all
        map?.style?.takeIf { it.isFullyLoaded }?.let(::trains)
    }
    /** Schuift mee met een rijdende trein, tot je de kaart zelf verplaatst. */
    fun chase(p: Point) {
        val m = map ?: return
        if (chasing && System.currentTimeMillis() > jumpUntil) m.easeCamera(CameraUpdateFactory.newLatLng(LatLng(p.lat, p.lon)), 1000, false)
    }
    private var jumpUntil = 0L

    private fun trains(style: Style) {
        val all = FeatureCollection.fromFeatures(dots.map { d ->
            Feature.fromGeometry(org.maplibre.geojson.Point.fromLngLat(d.spot.at.lon, d.spot.at.lat)).apply {
                addStringProperty("id", d.id); addStringProperty("naam", d.line); addStringProperty("beeld", trainImage(d.kind, d.spot.moving))
                addNumberProperty("hoek", d.spot.bearing); addNumberProperty("maat", if (d.chosen) 1.45f else 1f)
                addStringProperty("laat", if (d.delay >= 1) "+${d.delay}" else "")
            }
        })
        val source = style.getSourceAs<GeoJsonSource>(TRAIN)
        if (source != null) { source.setGeoJson(all); return }
        style.addSource(GeoJsonSource(TRAIN, all))
        TrainKind.entries.forEach { k -> listOf(true, false).forEach { style.addImage(trainImage(k, it), drawTrain(k.color, it)) } }
        val under = PIN.takeIf { style.getLayer(it) != null }
        fun add(l: SymbolLayer) = if (under != null) style.addLayerBelow(l, under) else style.addLayer(l)
        add(SymbolLayer(TRAIN, TRAIN).withProperties(PropertyFactory.iconImage(Expression.get("beeld")), PropertyFactory.iconRotate(Expression.get("hoek")), PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            PropertyFactory.iconSize(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(5, Expression.product(Expression.literal(.32f), Expression.get("maat"))), Expression.stop(8, Expression.product(Expression.literal(.7f), Expression.get("maat"))), Expression.stop(11, Expression.get("maat")))),
            PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true)))
        add(SymbolLayer("$TRAIN-naam", TRAIN).withProperties(
            PropertyFactory.textField(Expression.format(Expression.formatEntry(Expression.get("naam")), Expression.formatEntry(" "), Expression.formatEntry(Expression.get("laat"), Expression.FormatOption.formatTextColor(if (night) 0xFFFF8A80.toInt() else 0xFFC62828.toInt())))),
            PropertyFactory.textFont(arrayOf("Noto Sans Bold")), PropertyFactory.textSize(11.5f), PropertyFactory.textAnchor(Property.TEXT_ANCHOR_LEFT), PropertyFactory.textOffset(arrayOf(1.15f, 0f)),
            PropertyFactory.textColor(MapStyle.textColor(night)), PropertyFactory.textHaloColor(MapStyle.haloColor(night)), PropertyFactory.textHaloWidth(1.6f)
        ).apply { minZoom = 9.3f })
    }
    private fun trainImage(k: TrainKind, moving: Boolean) = "trein-${k.name}" + if (moving) "" else "-stil"
    /** Bol met een neus in de rijrichting; een stilstaande trein heeft geen neus. */
    private fun drawTrain(color: Int, moving: Boolean): android.graphics.Bitmap {
        val d = context.resources.displayMetrics.density
        val size = (30 * d).toInt()
        return android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888).also { image ->
            val c = android.graphics.Canvas(image); val mid = size / 2f
            fun shape(radius: Float, nose: Float) = android.graphics.Path().apply {
                addCircle(mid, mid, radius, android.graphics.Path.Direction.CW)
                if (moving) op(android.graphics.Path().apply { moveTo(mid, mid - nose); lineTo(mid + radius * .82f, mid - radius * .5f); lineTo(mid - radius * .82f, mid - radius * .5f); close() }, android.graphics.Path.Op.UNION)
            }
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            paint.color = 0xFFFFFFFF.toInt(); c.drawPath(shape(9.2f * d, 14.4f * d), paint)
            paint.color = 0xFF000000.toInt() or color; c.drawPath(shape(7f * d, 11.4f * d), paint)
            paint.color = 0xFFFFFFFF.toInt(); c.drawCircle(mid, mid, 2.4f * d, paint)
        }
    }

    fun go(p: Point, zoom: Double = 15.0) {
        stopFollowing()
        chasing = false
        jumpUntil = System.currentTimeMillis() + 950
        map?.animateCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(LatLng(p.lat, p.lon)).zoom(zoom).build()), 900)
    }
    fun cameraMode() = component()?.cameraMode
    private val tracked: Boolean get() = if (guiding) centred else following
    private fun component() = map?.locationComponent?.takeIf { located && it.isLocationComponentActivated }
    /** Ga je vooruit, dan telt de richting waarin je beweegt. Sta je stil, dan kent gps geen richting en telt het kompas. */
    private var moving = false
    private fun mode(): Int = when (turned) {
        Turned.NORTH -> if (tracked) CameraMode.TRACKING_GPS_NORTH else CameraMode.NONE
        Turned.COURSE -> if (guiding || moving) (if (tracked) CameraMode.TRACKING_GPS else CameraMode.NONE_GPS) else if (tracked) CameraMode.TRACKING_COMPASS else CameraMode.NONE_COMPASS
        Turned.FREE -> if (tracked) CameraMode.TRACKING else CameraMode.NONE
    }
    /** Waar: wij veranderen de stand zelf. Dan is het volgen niet gestopt, ook al meldt MapLibre dat. */
    private var switching = false
    private inline fun quietly(what: () -> Unit) { val old = switching; switching = true; try { what() } finally { switching = old } }
    private fun steer(ms: Long) = quietly { component()?.let { if (ms > 0) it.setCameraMode(mode(), ms, null, null, null, null) else it.cameraMode = mode() } }
    /** Draait de kaart naar de nieuwe stand. Centreren blijft zoals het was. */
    private fun swing() {
        val here = location()
        if (tracked && here != null) {
            // Enkel vanuit "niets volgen" draait MapLibre meteen; van de ene stand naar de andere wacht het op de volgende meting.
            quietly { component()?.cameraMode = CameraMode.NONE }
            steer(500)
            return
        }
        val goal = when (turned) { Turned.NORTH -> 0.0; Turned.COURSE -> if (guiding || moving) here?.takeIf { it.hasBearing() }?.bearing?.toDouble() else null; Turned.FREE -> null }
        quietly { component()?.cameraMode = CameraMode.NONE; if (goal != null) map?.easeCamera(CameraUpdateFactory.bearingTo(goal), 400) }
        handler.postDelayed({ steer(0) }, 450)
    }

    /** De knop met de N: staat de kaart niet naar het noorden, dan wel; anders naar waar je rijdt of stapt. Centreren doet ze niet. Enkel oproepen als de app je positie mag kennen. */
    fun turn() {
        val m = map ?: return
        turned = if (turned == Turned.NORTH && kotlin.math.abs(bearing) < 1) Turned.COURSE else Turned.NORTH
        if (turned == Turned.COURSE && !located) { located = true; m.style?.takeIf { it.isFullyLoaded }?.let(::locate); watchCourse(); return }
        swing()
        watchCourse()
    }
    private val course = Runnable { watchCourse() }
    private fun watchCourse() {
        handler.removeCallbacks(course)
        if (turned != Turned.COURSE || guiding) return
        val l = location(); val now = l != null && l.hasBearing() && System.currentTimeMillis() - l.time < 10_000 && l.speed > (if (moving) .8f else 1.6f)
        if (now != moving) { moving = now; swing() }
        handler.postDelayed(course, 2000)
    }
    fun centre(): Point? = map?.cameraPosition?.target?.point()
    fun camera(): CameraPosition? = map?.cameraPosition
    fun view(): Box? = map?.projection?.visibleRegion?.latLngBounds?.let { Box(it.latitudeSouth, it.longitudeWest, it.latitudeNorth, it.longitudeEast) }

    /** Zet de kaart op je positie en laat ze meeschuiven, zonder ze te draaien. Enkel oproepen als de toestemming er is. */
    fun home() {
        following = true
        val m = map ?: return
        if (component() != null) { steer(700); zoomToPosition(40) } else { located = true; m.style?.takeIf { it.isFullyLoaded }?.let(::locate) }
    }
    /** Schuift de kaart zo dat een plek boven het paneel onderaan te zien blijft. */
    fun reveal(at: Point) {
        val m = map ?: return
        val spot = m.projection.toScreenLocation(LatLng(at.lat, at.lon))
        if (spot.y in m.height * .10f..m.height * .30f) return
        stopFollowing()
        m.easeCamera(CameraUpdateFactory.newLatLng(m.projection.fromScreenLocation(PointF(m.width / 2f, m.height / 2f + spot.y - m.height * .22f))), 400)
    }
    /** De kaart gaat ergens anders kijken: dan volgt ze je niet meer, en draait ze ook niet meer mee. */
    fun stopFollowing() { if (!following && turned != Turned.COURSE) return; following = false; if (turned == Turned.COURSE) turned = Turned.FREE; if (!guiding) component()?.cameraMode = CameraMode.NONE }

    @SuppressLint("MissingPermission")
    private fun locate(style: Style) {
        val component = map?.locationComponent ?: return
        val options = look()
        component.activateLocationComponent(LocationComponentActivationOptions.builder(context, style).locationComponentOptions(options).useDefaultLocationEngine(true).build())
        component.isLocationComponentEnabled = true
        component.renderMode = RenderMode.COMPASS
        component.addOnCameraTrackingChangedListener(tracking)
        steer(700)
        if (following) zoomToPosition(40)
    }
    /** Zoomt in zodra er een positie is. Een gps die net aanstaat, heeft daar soms wat tijd voor nodig. */
    private fun zoomToPosition(tries: Int) {
        val m = map ?: return
        if (!following || tries == 0 || m.cameraPosition.zoom >= 14) return
        handler.postDelayed({
            val found = position() != null
            if (found && following) map?.locationComponent?.zoomWhileTracking(15.5, 900)
            // MapLibre negeert het zoomen tijdens een overgang: nog enkele keren proberen, dan is het goed geweest.
            zoomToPosition(if (found) minOf(tries - 1, 3) else tries - 1)
        }, 1200)
    }
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    // Route en navigatie
    private class Shown(val chosen: Route, val others: List<Route>, val done: Double, val roads: RoadState?)
    private var routes: Shown? = null
    private var guiding = false
    var centred by mutableStateOf(true); private set

    private var trip: Journey? = null
    fun showJourney(j: Journey?) { trip = j; tripLeg = -1; routes = null; map?.style?.takeIf { it.isFullyLoaded }?.let(::routes) }

    /** De hele reis tijdens de begeleiding, met het stuk waar je nu mee bezig bent erbovenop. */
    fun showTrip(t: Trip, walk: Route?, done: Double) {
        trip = t.journey; tripLeg = t.leg
        routes = walk?.let { Shown(it, emptyList(), done, null) }
        map?.style?.takeIf { it.isFullyLoaded }?.let(::routes)
    }
    private var tripLeg = -1

    fun showRoutes(chosen: Route?, others: List<Route> = emptyList(), done: Double = 0.0, roads: RoadState? = null) {
        trip = null
        routes = chosen?.let { Shown(it, others, done, roads) }
        map?.style?.takeIf { it.isFullyLoaded }?.let(::routes)
    }
    private fun routes(style: Style) {
        val shown = routes
        val features = ArrayList<Feature>()
        fun line(points: List<Point>, kind: String) {
            if (points.size >= 2) features += Feature.fromGeometry(LineString.fromLngLats(points.map { org.maplibre.geojson.Point.fromLngLat(it.lon, it.lat) })).apply { addStringProperty("soort", kind) }
        }
        if (shown != null) {
            shown.others.forEach { line(it.points, "ander") }
            val r = shown.chosen
            if (shown.done > 1) {
                val here = r.pointAt(shown.done)
                val i = r.along.indexOfFirst { it > shown.done }.let { if (it < 0) r.points.size else it }
                line(r.points.subList(0, i) + here, "gedaan")
                line(listOf(here) + r.points.subList(i, r.points.size), "route")
            } else line(r.points, "route")
            shown.roads?.jams?.filter { it.to > shown.done + 1 }?.forEach { j ->
                line(r.part(maxOf(j.from, shown.done), j.to), "file")
                features.last().addStringProperty("kleur", if (j.speed < 35) "#E02424" else "#F59E0B")
            }
            shown.roads?.spots?.filter { it.to > shown.done && it.kind != Hazard.QUEUE }?.forEach { s -> r.pointAt(s.from).let { features += Feature.fromGeometry(org.maplibre.geojson.Point.fromLngLat(it.lon, it.lat)).apply { addStringProperty("soort", "gevaar") } } }
        }
        trip?.let { j ->
            j.legs.forEachIndexed { i, l ->
                // De eigen wandelroute staat er al, met wat je al deed in het grijs.
                if (i == tripLeg && shown != null) return@forEachIndexed
                line(l.path, if (l.ride.onFoot) "stap" else "rit")
                if (l.path.size >= 2) features.last().addStringProperty("kleur", "#%06X".format(l.color))
            }
            val ends = j.rides.flatMap { listOf(it.from.at, it.to.at) }
            ends.forEach { features += Feature.fromGeometry(org.maplibre.geojson.Point.fromLngLat(it.lon, it.lat)).apply { addStringProperty("soort", "halte") } }
        }
        if (shown == null && trip == null) line?.let { t ->
            line(t.path, "rit")
            if (t.path.size >= 2) features.last().addStringProperty("kleur", "#%06X".format(t.kind.color))
            t.stops.forEach { features += Feature.fromGeometry(org.maplibre.geojson.Point.fromLngLat(it.at.lon, it.at.lat)).apply { addStringProperty("soort", "halte") } }
        }
        val all = FeatureCollection.fromFeatures(features)
        val source = style.getSourceAs<GeoJsonSource>(ROUTE)
        if (source != null) { source.setGeoJson(all); return }
        style.addSource(GeoJsonSource(ROUTE, all))
        fun width(edge: Float) = PropertyFactory.lineWidth(Expression.interpolate(Expression.exponential(1.4f), Expression.zoom(),
            Expression.stop(8, 3f + edge), Expression.stop(14, 5.5f + edge), Expression.stop(18, 14f + edge * 1.6f)))
        fun layer(kind: String, color: String) {
            fun make(id: String, tint: String, edge: Float) = LineLayer(id, ROUTE).withFilter(Expression.eq(Expression.get("soort"), Expression.literal(kind)))
                .withProperties(PropertyFactory.lineColor(tint), width(edge), PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND))
            style.addLayerBelow(make("$ROUTE-$kind-rand", MapStyle.routeEdge(night), 3.5f), MapStyle.FIRST_LABEL)
            style.addLayerBelow(make("$ROUTE-$kind", color, 0f), MapStyle.FIRST_LABEL)
        }
        layer("ander", MapStyle.otherRoute(night)); layer("gedaan", MapStyle.doneRoute(night)); layer("route", MapStyle.routeColor(night))
        fun kind(k: String) = Expression.eq(Expression.get("soort"), Expression.literal(k))
        style.addLayerBelow(LineLayer("$ROUTE-file", ROUTE).withFilter(kind("file")).withProperties(PropertyFactory.lineColor(Expression.toColor(Expression.get("kleur"))), width(0f), PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)), MapStyle.FIRST_LABEL)
        val edge = if (night) "#F1F3F4" else "#FFFFFF"
        // Lijnen in de kleur van de vervoerder, met een lichte rand: ook donkere kleuren blijven zo leesbaar in het donker.
        style.addLayerBelow(LineLayer("ov-stap", ROUTE).withFilter(kind("stap")).withProperties(PropertyFactory.lineColor(if (night) "#C3C9CF" else "#5B646C"), PropertyFactory.lineWidth(4f),
            PropertyFactory.lineDasharray(arrayOf(.1f, 1.8f)), PropertyFactory.lineCap(Property.LINE_CAP_ROUND)), MapStyle.FIRST_LABEL)
        style.addLayerBelow(LineLayer("ov-rit-rand", ROUTE).withFilter(kind("rit")).withProperties(PropertyFactory.lineColor(edge), PropertyFactory.lineWidth(8f), PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)), MapStyle.FIRST_LABEL)
        style.addLayerBelow(LineLayer("ov-rit", ROUTE).withFilter(kind("rit")).withProperties(PropertyFactory.lineColor(Expression.toColor(Expression.get("kleur"))), PropertyFactory.lineWidth(5f), PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)), MapStyle.FIRST_LABEL)
        style.addLayerBelow(CircleLayer("ov-halte", ROUTE).withFilter(kind("halte")).withProperties(PropertyFactory.circleColor("#FFFFFF"), PropertyFactory.circleRadius(4.5f), PropertyFactory.circleStrokeColor("#1E2226"), PropertyFactory.circleStrokeWidth(2f)), MapStyle.FIRST_LABEL)
        style.addImage("gevaar", drawHazard())
        style.addLayer(SymbolLayer("$ROUTE-gevaar", ROUTE).withFilter(kind("gevaar")).withProperties(PropertyFactory.iconImage("gevaar"), PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true)))
    }
    private fun drawHazard(): android.graphics.Bitmap {
        val d = context.resources.displayMetrics.density; val size = (26 * d).toInt()
        return android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888).also { b ->
            val c = android.graphics.Canvas(b); val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG); val m = size / 2f
            p.color = android.graphics.Color.WHITE; c.drawCircle(m, m, m, p)
            p.color = 0xFFE02424.toInt(); c.drawCircle(m, m, m - 2 * d, p)
            p.color = android.graphics.Color.WHITE; p.strokeWidth = 2.6f * d; p.strokeCap = android.graphics.Paint.Cap.ROUND
            c.drawLine(m, m - 6 * d, m, m + 1.5f * d, p); c.drawCircle(m, m + 6 * d, 1.6f * d, p)
        }
    }
    private val night: Boolean get() = shown?.let { it.dark || it.base == BaseMap.SATELLITE } ?: false

    /** Hele route in beeld, naast de panelen. Marges in pixels. */
    fun fit(box: Box, left: Int, top: Int, right: Int, bottom: Int) {
        stopFollowing()
        map?.animateCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(box.north, box.east, box.south, box.west), left, top, right, bottom), 800)
    }

    /** Beeld tijdens het navigeren: rijrichting boven, je positie in het onderste deel van het scherm. */
    @SuppressLint("MissingPermission")
    fun guide(state: NavState, density: Float) {
        val m = map ?: return
        val style = m.style?.takeIf { it.isFullyLoaded } ?: return
        val at = state.at ?: return
        val component = m.locationComponent
        val how = state.route.flavour.travel
        if (!guiding || !component.isLocationComponentActivated) {
            guiding = true; located = true; following = false; turned = Turned.COURSE
            component.activateLocationComponent(LocationComponentActivationOptions.builder(context, style).locationComponentOptions(arrow()).useDefaultLocationEngine(false).build())
            component.locationEngine = null
            component.isLocationComponentEnabled = true
            component.renderMode = RenderMode.GPS
            component.addOnCameraTrackingChangedListener(tracking)
            feed(component, state)
            recentre(how, density)
        } else feed(component, state)
    }
    private fun feed(component: org.maplibre.android.location.LocationComponent, state: NavState) {
        val at = state.at ?: return
        component.forceLocationUpdate(android.location.Location("route").apply {
            latitude = at.lat; longitude = at.lon; bearing = state.bearing; speed = state.speed; accuracy = state.accuracy; time = System.currentTimeMillis()
        })
    }
    fun recentre(how: Travel, density: Float, /** Aan een halte of in een rit wil je zien waar je bent, niet wat er vlak voor je ligt. */ zoom: Double? = null) {
        val foot = how == Travel.FOOT || how == Travel.TRANSIT
        val component = map?.locationComponent?.takeIf { it.isLocationComponentActivated } ?: return
        centred = true
        component.setCameraMode(mode(), 700, zoom ?: if (how == Travel.TRANSIT) 14.2 else if (foot) 16.6 else if (how == Travel.CAR) 15.6 else 16.8, null, if (foot) 0.0 else 48.0, null)
        lower(foot, density, 4)
    }
    /** Vaste marges, voor een scherm waar panelen een stuk van de kaart bedekken: links, boven, rechts, onder, in pixels. */
    var frame: DoubleArray? = null
    fun reframe() = lower(false, 1f, 2)
    /** Verschuiven en zoomen als het scherm de vingers zelf niet doorgeeft, zoals in de auto. */
    fun pan(x: Float, y: Float) { loose(); map?.scrollBy(-x, -y) }
    fun scale(by: Double, x: Float?, y: Float?) {
        val step = kotlin.math.ln(by) / kotlin.math.ln(2.0)
        if (guiding && centred) map?.locationComponent?.takeIf { it.isLocationComponentActivated }?.zoomWhileTracking(((map?.cameraPosition?.zoom ?: 15.0) + step).coerceIn(5.0, 18.0), 300)
        else map?.easeCamera(if (x != null && y != null && x >= 0) CameraUpdateFactory.zoomBy(step, android.graphics.Point(x.toInt(), y.toInt())) else CameraUpdateFactory.zoomBy(step), 200)
    }
    private fun loose() { if (!guiding) stopFollowing(); if (guiding && centred) { centred = false; map?.locationComponent?.takeIf { it.isLocationComponentActivated }?.cameraMode = CameraMode.NONE } }
    /** Zet je positie lager op het scherm, zodat je vooral ziet wat komt. Tijdens een overgang negeert MapLibre dit; daarom enkele keren. */
    private fun lower(foot: Boolean, density: Float, tries: Int) {
        if (!guiding || !centred || tries == 0) return
        handler.postDelayed({
            if (guiding && centred) map?.locationComponent?.takeIf { it.isLocationComponentActivated }?.paddingWhileTracking(frame ?: doubleArrayOf(0.0, (if (foot) 60 else 260) * density.toDouble(), 0.0, 0.0), 400)
            lower(foot, density, tries - 1)
        }, 1000)
    }
    fun stopGuiding() {
        if (!guiding) return
        guiding = false; centred = true; turned = Turned.NORTH
        val m = map ?: return
        m.locationComponent.takeIf { it.isLocationComponentActivated }?.let { it.cameraMode = CameraMode.NONE; it.paddingWhileTracking(DoubleArray(4), 0) }
        m.style?.takeIf { it.isFullyLoaded }?.let(::locate)
        m.animateCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(m.cameraPosition.target).zoom(15.0).tilt(tilt).bearing(0.0).padding(0.0, 0.0, 0.0, 0.0).build()), 600)
    }
    /** Duidelijke pijl in rijrichting. Geen tint: die zou het hele beeldje in één kleur vullen. */
    private fun arrow() = LocationComponentOptions.builder(context).gpsDrawable(R.drawable.puck).accuracyAlpha(0f).trackingGesturesManagement(true).build()
    private fun look() = LocationComponentOptions.builder(context)
        .foregroundTintColor(0xFF1A73E8.toInt()).backgroundTintColor(0xFFFFFFFF.toInt()).bearingTintColor(0xFF1A73E8.toInt())
        .accuracyColor(0xFF1A73E8.toInt()).accuracyAlpha(.18f).trackingGesturesManagement(true).build()

    private val tracking = object : OnCameraTrackingChangedListener {
        override fun onCameraTrackingDismissed() {
            if (switching) return
            following = false; centred = false
            // Je schoof de kaart weg, maar ze blijft wel meedraaien als je dat koos.
            handler.post { if (!tracked && turned == Turned.COURSE) steer(0) }
        }
        override fun onCameraTrackingChanged(mode: Int) = Unit
    }
    @SuppressLint("MissingPermission")
    fun position(): Point? = location()?.let { Point(it.latitude, it.longitude) }
    /** De positie van de stip op de kaart, met nauwkeurigheid en tijdstip. */
    @SuppressLint("MissingPermission")
    fun location(): android.location.Location? = if (located) map?.locationComponent?.takeIf { it.isLocationComponentActivated }?.lastKnownLocation else null

    companion object {
        private const val CONTOURS = "hoogtelijnen"
        private const val PIN = "gekozen"
        private const val ROUTE = "route"
        private const val TRAIN = "rijdend"
        private const val VELO = "velo"
        private const val BOAT = "boot"
        private const val COACH = "autocar"
        private const val FLOW = "verkeer"
        /** Lagen en bronnen die de app zelf toevoegt. Ze mogen nooit heten zoals iets in MapStyle: dan weigert MapLibre ze. */
        val OWN = listOf(CONTOURS, "hoogtelijn", "hoogtelijn-groot", "hoogtelijn-tekst", PIN, ROUTE, "$ROUTE-ander", "$ROUTE-gedaan", "$ROUTE-route", "$ROUTE-route-rand", "$ROUTE-file", "$ROUTE-gevaar", "ov-stap", "ov-rit-rand", "ov-rit", "ov-halte", TRAIN, "$TRAIN-naam", VELO, BOAT, COACH, FLOW, "$FLOW-vlot", "$FLOW-vlot-klein", "$FLOW-traag-klein", "$FLOW-traag", "$FLOW-melding")
        fun coordinates(p: LatLng) = "%.5f, %.5f".format(java.util.Locale.ROOT, p.latitude, p.longitude)
        private fun LatLng.point() = Point(latitude, longitude)
    }
}

/** Maakt de hoogtelijnen van één kaarttegel uit de hoogtetegel en zijn buren. */
private class ContourTiles(private val heights: Heights) : GeometryTileProvider {
    private val missing = java.util.concurrent.ConcurrentHashMap.newKeySet<TileId>()
    fun takeMissing(): List<TileId> = missing.toList().also { missing.removeAll(it.toSet()) }

    override fun getFeaturesForBounds(bounds: LatLngBounds, zoomLevel: Int): FeatureCollection {
        val zoom = zoomLevel
        val middle = bounds.center
        val tile = TileId(zoom, floor(Geo.tileX(middle.longitude, zoom)).toInt(), floor(Geo.tileY(middle.latitude, zoom)).toInt())
        val cut = heights.cut(tile)
        if (cut == null) { missing += tile; return FeatureCollection.fromFeatures(emptyList<Feature>()) }
        val source = cut.source
        val n = cut.part + 4
        val interval = Contours.interval(zoom)
        val smooth = Contours.smooth(cut.points, n)
        val m = n - 2
        val window = FloatArray(m * m) { smooth[(it / m + 1) * n + it % m + 1] }
        val features = Contours.trace(window, m, interval).map { line ->
            val points = (0 until line.points.size / 2).map { i ->
                org.maplibre.geojson.Point.fromLngLat(Geo.lon(source.x + (cut.x + line.points[2 * i] - .5) / SIZE, source.z), Geo.lat(source.y + (cut.y + line.points[2 * i + 1] - .5) / SIZE, source.z))
            }
            Feature.fromGeometry(LineString.fromLngLats(points)).apply {
                addNumberProperty("hoogte", line.height)
                addBooleanProperty("groot", line.height % (interval * 5) == 0)
            }
        }
        return FeatureCollection.fromFeatures(features)
    }
    private companion object { const val SIZE = 256 }
}

/** De kaart zelf. Ze tekent in een TextureView: enkel dan kan het glas erboven haar breken. */
@Composable
fun FamoMap(control: MapControl, tiles: Tiles, start: CameraPosition, dark: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val view = remember {
        MapLibre.getInstance(context.applicationContext)
        // Altijd "verbonden": of er internet is, zoekt Tiles zelf uit. Anders zou MapLibre offline niets meer vragen.
        MapLibre.setConnected(true)
        HttpRequestUtil.setOkHttpClient(tiles.client)
        MapView(context, MapLibreMapOptions.createFromAttributes(context).textureMode(true).attributionEnabled(false).logoEnabled(false).compassEnabled(false)
            .foregroundLoadColor(MapStyle.groundColor(dark).toColorInt())).apply { onCreate(null) }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, view) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                Lifecycle.Event.ON_STOP -> view.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        view.getMapAsync { control.attach(it, start) }
        onDispose {
            lifecycle.removeObserver(observer)
            control.detach()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onPause()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) view.onStop()
            view.onDestroy()
        }
    }
    AndroidView({ view }, modifier.fillMaxSize())
}
