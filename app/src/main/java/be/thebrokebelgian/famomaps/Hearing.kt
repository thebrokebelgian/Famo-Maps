package be.thebrokebelgian.famomaps

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.io.IOException
import kotlin.concurrent.thread

/** Zeggen in plaats van typen. Het herkennen zelf doet de spraakdienst van de telefoon, meestal die van Google. */
object Hearing {
    fun intent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "nl-BE").putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)

    /** "Navigeer naar het station van Gent." wordt "station van Gent": de zoekserver kent enkel plaatsen. */
    fun clean(said: String): String {
        val text = said.trim().trimEnd('.', '?', '!')
        val short = Regex("^(ok |oké )?(navigeer|rijd|rij|ga|breng me|breng mij|neem me mee|zoek|route|ik wil|ik moet|toon)( me| mij)?( (nu|graag|even))?( (naar|tot|richting))?( (de|het|een))? ", RegexOption.IGNORE_CASE).replace(text, "").trim()
        return short.ifEmpty { text }.replaceFirstChar { it.uppercase() }
    }

    /** Wat er in een "geo:"-adres gevraagd wordt: een plaats, of een zoektekst. */
    fun asked(uri: Uri?): Any? {
        if (uri?.scheme != "geo") return null
        val raw = uri.schemeSpecificPart.orEmpty()
        fun spot(s: String) = Regex("^\\s*(-?\\d+(?:\\.\\d+)?)\\s*,\\s*(-?\\d+(?:\\.\\d+)?)").find(s)?.let { Point(it.groupValues[1].toDouble(), it.groupValues[2].toDouble()) }?.takeIf { it.lat != 0.0 || it.lon != 0.0 }
        val q = Regex("[?&]q=([^&]*)").find(raw)?.groupValues?.get(1)?.replace('+', ' ')?.trim().orEmpty()
        return spot(q) ?: q.ifEmpty { null } ?: spot(raw)
    }
}

/** Opent het spraakvenster van de telefoon. Null als het toestel geen spraakherkenning heeft. */
@Composable
fun rememberHearing(onHeard: (String) -> Unit): (() -> Unit)? {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { onHeard(Hearing.clean(it)) }
    }
    val able = remember { Hearing.intent().resolveActivity(context.packageManager) != null }
    return if (able) { { try { launcher.launch(Hearing.intent()) } catch (_: ActivityNotFoundException) { } } } else null
}

/** Luistert zonder venster, voor in de auto. [car] levert het geluid van de microfoon van de auto; zonder luistert de telefoon zelf. */
class Ear(private val context: Context, private val car: Mic?, private val onPart: (String) -> Unit, private val onEnd: (text: String?, problem: String?) -> Unit) {
    /** Microfoon die ruwe klank geeft, 16 kHz mono. */
    interface Mic { fun start(); /** -1 als het gedaan is. */ fun read(buffer: ByteArray): Int; fun stop() }

    private var engine: SpeechRecognizer? = null
    private var pipe: Array<ParcelFileDescriptor>? = null
    @Volatile private var open = false
    private var heard = false
    private var done = false

    fun start() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) { finish(null, "Je telefoon heeft geen spraakherkenning."); return }
        listen(Build.VERSION.SDK_INT >= 33 && car != null)
    }

    private fun listen(useCar: Boolean) {
        val intent = Hearing.intent().putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        if (useCar && Build.VERSION.SDK_INT >= 33) try {
            car!!.start()
            val p = ParcelFileDescriptor.createPipe(); pipe = p; open = true
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, p[0]).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16_000)
            thread(name = "automicrofoon") {
                val buffer = ByteArray(1024)
                try { ParcelFileDescriptor.AutoCloseOutputStream(p[1]).use { out -> while (open) { val n = car.read(buffer); if (n < 0) break; out.write(buffer, 0, n) } } } catch (_: IOException) { } catch (_: IllegalStateException) { }
            }
        } catch (_: RuntimeException) { shut(); listen(false); return } catch (_: IOException) { shut(); listen(false); return }
        engine = SpeechRecognizer.createSpeechRecognizer(context).apply {
            setRecognitionListener(object : RecognitionListener {
                private fun best(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }
                override fun onPartialResults(b: Bundle?) { best(b)?.let { heard = true; onPart(it) } }
                override fun onResults(b: Bundle?) = finish(best(b)?.let(Hearing::clean), null)
                override fun onError(code: Int) {
                    // Niet elke spraakdienst aanvaardt het geluid van de auto. Dan luistert de telefoon zelf.
                    if (useCar && !heard && !done && code != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) { engine?.destroy(); engine = null; shut(); listen(false); return }
                    finish(null, when (code) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Ik heb je niet verstaan."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "De app mag de microfoon niet gebruiken."
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Spraakherkenning lukt nu niet zonder internet."
                        else -> "Luisteren lukt nu niet."
                    })
                }
                override fun onReadyForSpeech(b: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(v: Float) = Unit
                override fun onBufferReceived(b: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onEvent(t: Int, b: Bundle?) = Unit
            })
            startListening(intent)
        }
    }
    private fun shut() { if (open) { open = false; try { car?.stop() } catch (_: RuntimeException) { } }; try { pipe?.get(0)?.close() } catch (_: IOException) { }; pipe = null }
    private fun finish(text: String?, problem: String?) { if (done) return; close(); onEnd(text, problem) }
    fun close() { done = true; engine?.destroy(); engine = null; shut() }
}
