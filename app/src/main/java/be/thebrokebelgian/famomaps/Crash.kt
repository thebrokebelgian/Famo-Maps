package be.thebrokebelgian.famomaps

import android.content.Context
import android.os.Build
import java.io.File
import java.io.IOException

/** Bewaart op het toestel waarom de app stopte, en toont het bij de volgende start. Er wordt niets verstuurd. */
object Crash {
    private fun file(context: Context) = File(context.filesDir, "crash.txt")

    fun watch(context: Context) {
        val next = Thread.getDefaultUncaughtExceptionHandler()
        val place = file(context.applicationContext)
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try { place.writeText("Famo Maps ${BuildConfig.VERSION_NAME}, Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}\n${e.stackTraceToString().take(6000)}") } catch (_: IOException) { }
            next?.uncaughtException(thread, e)
        }
    }

    /** Het verslag van de vorige keer, één keer. */
    fun take(context: Context): String? = try { file(context).takeIf { it.exists() }?.let { f -> f.readText().also { f.delete() } } } catch (_: IOException) { null }
}
