package be.thebrokebelgian.famomaps

import android.app.Presentation
import android.content.Context
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.view.WindowManager
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.module.http.HttpRequestUtil

/** De kaart op het scherm van de auto. Android Auto geeft enkel een vlak om op te tekenen; een virtueel scherm zet er dezelfde kaart op als op de telefoon. */
class CarMap(private val car: CarContext, private val tools: Tools) : SurfaceCallback {
    private var display: VirtualDisplay? = null
    private var window: Presentation? = null
    private var view: MapView? = null
    var control: MapControl? = null; private set
    private var size = 0 to 0
    /** Waar de panelen van Android Auto de kaart niet bedekken. */
    private var clear = Rect()
    private var nav: NavState? = null
    private var plan: Pair<List<Route>, Int>? = null
    private var roads: List<RoadState?> = emptyList()

    init { car.getCarService(AppManager::class.java).setSurfaceCallback(this) }

    override fun onSurfaceAvailable(container: SurfaceContainer) {
        val surface = container.surface ?: return
        drop()
        size = container.width to container.height
        if (clear.isEmpty) clear = Rect(0, 0, container.width, container.height)
        MapLibre.getInstance(car.applicationContext)
        MapLibre.setConnected(true)
        HttpRequestUtil.setOkHttpClient(tools.tiles.client)
        val made = car.getSystemService(DisplayManager::class.java).createVirtualDisplay("Famo Maps", container.width, container.height, container.dpi, surface, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY) ?: return
        display = made
        window = object : Presentation(car, made.display) {
            override fun onCreate(state: Bundle?) {
                super.onCreate(state)
                window?.setFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
                val map = MapView(context, MapLibreMapOptions.createFromAttributes(context).textureMode(true).attributionEnabled(false).logoEnabled(false).compassEnabled(false))
                setContentView(map)
                attach(context, map)
            }
        }.apply { show() }
    }

    private fun attach(context: Context, map: MapView) {
        view = map
        map.onCreate(null); map.onStart(); map.onResume()
        val made = MapControl(context, tools.tiles)
        control = made
        map.getMapAsync { m ->
            if (control !== made) return@getMapAsync
            val at = Locator.last(car, 1_800_000)?.let { Triple(it.latitude, it.longitude, 15.0) } ?: Store(car).view
            made.attach(m, CameraPosition.Builder().target(LatLng(at.first, at.second)).zoom(at.third).build())
            dress()
        }
    }
    private fun drop() {
        control?.detach(); control = null
        view?.apply { onPause(); onStop(); onDestroy() }; view = null
        window?.dismiss(); window = null
        display?.release(); display = null
    }
    override fun onSurfaceDestroyed(container: SurfaceContainer) = drop()
    fun close() { drop() }

    override fun onVisibleAreaChanged(area: Rect) { clear = Rect(area); frame(); draw() }
    override fun onStableAreaChanged(area: Rect) = Unit
    override fun onScroll(x: Float, y: Float) { control?.pan(x, y) }
    override fun onFling(x: Float, y: Float) { control?.pan(-x / 4, -y / 4) }
    override fun onScale(x: Float, y: Float, factor: Float) { control?.scale(if (factor > 0) factor.toDouble() else 1.0, x, y) }

    /** Enkel de gewone kaart: lagen, zaken en haltes leiden achter het stuur af. */
    fun dress() {
        control?.show(Look(car.isDarkMode, BaseMap.PLAIN, emptySet(), emptySet(), emptySet()))
        frame()
        if (nav == null && Locator.allowed(car)) control?.follow(Follow.NORTH)
        draw()
    }
    /** Je positie komt in het vrije deel van het scherm, wat lager dan het midden: wat komt is belangrijker dan wat voorbij is. */
    private fun frame() {
        val (w, h) = size
        control?.frame = doubleArrayOf(clear.left.toDouble(), clear.top + clear.height() * .42, (w - clear.right).coerceAtLeast(0).toDouble(), (h - clear.bottom).coerceAtLeast(0).toDouble())
        if (nav != null) control?.reframe()
    }

    fun show(state: NavState?) {
        val before = nav
        nav = state?.takeIf { it.car }
        if (nav == null && before != null) { control?.stopGuiding(); control?.showRoutes(null); control?.mark(null); control?.follow(Follow.NORTH) }
        draw()
    }
    /** Routes om uit te kiezen, met de gekozen route in beeld. */
    fun offer(routes: List<Route>, chosen: Int, live: List<RoadState?> = emptyList()) { plan = if (routes.isEmpty()) null else routes to chosen; roads = live; if (routes.isEmpty() && nav == null) { control?.showRoutes(null); control?.mark(null); control?.follow(Follow.NORTH) }; draw() }

    private fun draw() {
        val c = control ?: return
        val n = nav
        if (n != null) {
            c.guide(n, car.resources.displayMetrics.density)
            c.showRoutes(n.route, emptyList(), n.progress?.along ?: 0.0, n.roads)
            c.mark(n.target.at)
            return
        }
        val (all, chosen) = plan ?: return
        val r = all.getOrNull(chosen) ?: return
        c.showRoutes(r, all - r, roads = roads.getOrNull(chosen))
        c.mark(r.points.last())
        val edge = 32; val (w, h) = size
        c.fit(Box(all.minOf { it.box.south }, all.minOf { it.box.west }, all.maxOf { it.box.north }, all.maxOf { it.box.east }), clear.left + edge, clear.top + edge, w - clear.right + edge, h - clear.bottom + edge)
    }
    fun recentre() { if (nav != null) control?.recentre(Travel.CAR, car.resources.displayMetrics.density) else control?.follow(Follow.NORTH) }
    fun zoom(by: Double) { control?.scale(by, null, null) }
}
