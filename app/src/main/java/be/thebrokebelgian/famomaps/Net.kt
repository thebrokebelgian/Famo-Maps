package be.thebrokebelgian.famomaps

import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import kotlinx.coroutines.delay

/** De server antwoordt, maar kan het verzoek nu niet aan. */
class BusyError(message: String) : IOException(message)

object Net {
    /** Enkel als het toestel zelf niet op het net raakt. Een trage of drukke server is iets anders, en dat zeggen we dan ook. */
    fun offline(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(8).any { it is UnknownHostException || it is ConnectException || it is NoRouteToHostException }

    /** Weigert de server omdat hij het te druk heeft? brouter.de meldt dat met code 400 en "operation killed by thread-priority-watchdog". */
    fun busy(code: Int, text: String): Boolean = code == 429 || code >= 500 || "watchdog" in text || "operation killed" in text

    /** Probeert opnieuw na een weigering of een haperende verbinding, met telkens wat meer tijd ertussen. Een duidelijk antwoord, zoals "geen route", geldt meteen. */
    suspend fun <T> patient(waits: List<Long> = listOf(800, 2000, 4500), work: suspend () -> T): T {
        for (wait in waits) try { return work() } catch (e: RouteError) { throw e } catch (e: IOException) { delay(wait) }
        return work()
    }
}
