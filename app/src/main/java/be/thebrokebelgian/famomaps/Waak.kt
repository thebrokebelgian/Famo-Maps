package be.thebrokebelgian.famomaps

import android.os.Handler
import android.os.Looper
import android.util.Log

/** Enkel voor de proef: zegt waar de hoofddraad mee bezig is als ze niet antwoordt. */
object Waak {
    fun start() {
        val main = Handler(Looper.getMainLooper()); var seen = System.currentTimeMillis()
        Thread {
            var next = 0L
            while (true) {
                main.post { seen = System.currentTimeMillis() }; Thread.sleep(250)
                val stuck = System.currentTimeMillis() - seen
                if (stuck > 900 && System.currentTimeMillis() > next) { next = System.currentTimeMillis() + 700
                    val st = Looper.getMainLooper().thread.stackTrace; val own = st.filter { "famomaps" in it.className || "kyant" in it.className || "maplibre" in it.className }.take(5)
                    Log.w("FamoWaak", "$stuck ms | ${st.take(4).joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName }} | ${own.joinToString(" < ") { it.fileName + ":" + it.lineNumber + " " + it.methodName }}") }
            }
        }.apply { isDaemon = true }.start()
    }
}
