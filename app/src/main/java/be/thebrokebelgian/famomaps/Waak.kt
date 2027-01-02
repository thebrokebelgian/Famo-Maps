package be.thebrokebelgian.famomaps

import android.app.Activity
import android.content.*
import android.os.*
import android.util.Log
import android.view.MotionEvent
import kotlin.math.*

/** Enkel voor de proef: vingers en navigatie nabootsen, en zeggen hoe de kaart staat. */
object Waak {
    private fun fingers(a: Activity, steps: Int, at: (Float) -> List<Pair<Float, Float>>) {
        val v = a.window.decorView; val h = Handler(Looper.getMainLooper()); val t0 = SystemClock.uptimeMillis()
        fun send(action: Int, f: Float, n: Int) { val p = at(f).take(n)
            val e = MotionEvent.obtain(t0, SystemClock.uptimeMillis(), action, n, Array(n) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }, Array(n) { MotionEvent.PointerCoords().apply { x = p[it].first; y = p[it].second; pressure = 1f; size = .1f } }, 0, 0, 1f, 1f, 0, 0, 0x1002, 0)
            v.dispatchTouchEvent(e); e.recycle() }
        val n = at(0f).size
        h.post { send(MotionEvent.ACTION_DOWN, 0f, 1); if (n > 1) send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 0f, 2) }
        for (i in 1..steps) h.postDelayed({ send(MotionEvent.ACTION_MOVE, i / steps.toFloat(), n) }, i * 30L)
        h.postDelayed({ if (n > 1) send(MotionEvent.ACTION_POINTER_UP or (1 shl 8), 1f, 2); send(MotionEvent.ACTION_UP, 1f, 1) }, (steps + 1) * 30L)
    }
    fun start(a: Activity, ui: () -> Ui) {
        a.registerReceiver(object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) {
            val w = a.window.decorView.width.toFloat(); val hgt = a.window.decorView.height.toFloat(); val x = w * .45f; val y = hgt * .55f
            when (i.getStringExtra("doe")) {
                "draai" -> fingers(a, 30) { f -> val g = Math.toRadians(f * 70.0); val r = w * .25f * (1 + f * .15f); listOf(x + r * cos(g).toFloat() to y + r * sin(g).toFloat(), x - r * cos(g).toFloat() to y - r * sin(g).toFloat()) }
                "schuif" -> fingers(a, 20) { f -> listOf(x + w * .3f * f to y + hgt * .1f * f) }
                "nav" -> { val p = (0..400).map { Point(51.2050 + it * .0002, 4.4400 + it * .0003) }
                    val r = Route(p, FloatArray(p.size), listOf(Turn(Side.RIGHT, 1200.0, 30, street = "Proefstraat"), Turn(Side.ARRIVE, 12000.0, 400)), 0, 1200, Flavour.CAR_BEST, emptyMap(), 0, 0)
                    Nav.state = NavState(r, Place("Doel", "", p.last()), Guide(r).start(), p[3], bearing = 43f, sure = true) }
                "stop" -> Nav.state = null
            }
            Handler(Looper.getMainLooper()).postDelayed({ val k = ui().control; val cam = k.camera(); val me = k.position()
                Log.w("FamoWaak", "%-8s gedraaid=%s volgt=%s centraal=%s richting=%.0f afstand=%s m modus=%s".format(i.getStringExtra("naam") ?: i.getStringExtra("doe"), k.turned, k.following, k.centred, cam?.bearing ?: -1.0, if (me != null && cam?.target != null) Geo.metres(me, Point(cam.target!!.latitude, cam.target!!.longitude)).toInt() else "?", k.cameraMode())) }, 3200)
        } }, IntentFilter("famo.proef"), Context.RECEIVER_EXPORTED)
    }
}
