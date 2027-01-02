package be.thebrokebelgian.famomaps

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/** Wat we over de Vlaamse stem weten. */
sealed interface Flemish {
    data object Unknown : Flemish
    /** Geen enkele spraakdienst op dit toestel heeft nu een Vlaamse stem klaar. */
    data class Missing(val engine: String?) : Flemish
    data class Ready(val voices: List<String>) : Flemish
}

/**
 * Spreekt Vlaams (nl-BE) en niets anders. Een Nederlandse stem kiezen we nooit, ook niet als noodoplossing:
 * dan zwijgt de app liever en vraagt ze om de Vlaamse stem te installeren.
 */
class Speaker(private val context: Context, private var preferred: String?) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val style = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(style).build()
    private var tts: TextToSpeech? = null
    private var ready = false
    private var closed = false
    private var waiting: String? = null

    init { open(engines(context)) }

    /** Probeert elke spraakdienst tot er één Vlaams kan. */
    private fun open(left: List<String?>) {
        if (closed) return
        if (left.isEmpty()) { state = Flemish.Missing(engines(context).firstOrNull()); return }
        val engine = left.first()
        lateinit var candidate: TextToSpeech
        candidate = TextToSpeech(context.applicationContext, { status ->
            // Kan nog tijdens de constructor komen; daarom pas op de volgende beurt verder.
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                val voices = if (status == TextToSpeech.SUCCESS) flemish(try { candidate.voices.orEmpty() } catch (_: RuntimeException) { emptySet() }) else emptyList()
                when {
                    closed -> candidate.shutdown()
                    voices.isEmpty() -> {
                        // Google haalt een ontbrekende stem zelf op zodra ernaar gevraagd wordt.
                        if (status == TextToSpeech.SUCCESS) candidate.language = BELGIAN
                        candidate.shutdown(); open(left.drop(1))
                    }
                    else -> use(candidate, voices)
                }
            }
        }, engine)
    }

    private fun use(engine: TextToSpeech, voices: List<Voice>) {
        engine.voice = voices.firstOrNull { it.name == preferred } ?: voices.first()
        engine.setAudioAttributes(style)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) { if (!engine.isSpeaking) audio.abandonAudioFocusRequest(focus) }
            @Deprecated("Vereist door de basisklasse") override fun onError(id: String?) { audio.abandonAudioFocusRequest(focus) }
        })
        tts = engine
        state = Flemish.Ready(voices.map { it.name })
        ready = true
        waiting?.let(::say); waiting = null
    }

    /** De nieuwste instructie telt: een oude mag niet nog in de wachtrij zitten. Met [after] hoort ze bij de vorige en wacht ze die af. */
    fun say(text: String, after: Boolean = false) {
        if (!ready) { waiting = if (after && waiting != null) "$waiting $text" else text; return }
        audio.requestAudioFocus(focus)
        tts?.speak(text, if (after) TextToSpeech.QUEUE_ADD else TextToSpeech.QUEUE_FLUSH, null, text.hashCode().toString())
    }
    fun choose(name: String) { preferred = name; tts?.let { t -> t.voices?.firstOrNull { it.name == name }?.let { t.voice = it } } }
    fun close() { closed = true; audio.abandonAudioFocusRequest(focus); tts?.shutdown() }

    companion object {
        val BELGIAN = Locale("nl", "BE")
        private const val GOOGLE = "com.google.android.tts"
        var state by mutableStateOf<Flemish>(Flemish.Unknown); private set

        /** Google eerst, want die heeft Vlaamse stemmen; dan wat er verder op het toestel staat. */
        private fun engines(context: Context): List<String?> {
            val found = context.packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0).map { it.serviceInfo.packageName }.distinct()
            return found.sortedByDescending { it == GOOGLE }.ifEmpty { listOf(null) }
        }

        fun belgian(l: Locale) = l.language in setOf("nl", "nld", "dut") && l.country.uppercase() in setOf("BE", "BEL")

        /** Enkel Vlaamse stemmen die echt geïnstalleerd zijn: eerst wie zonder internet werkt, dan de beste klank. */
        fun flemish(all: Collection<Voice>): List<Voice> = all.filter { belgian(it.locale) && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
            .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { -it.quality }, { it.name }))
            // Een stem die internet nodig heeft, valt onderweg stil. Die gebruiken we enkel als er geen andere is.
            .let { found -> found.filter { !it.isNetworkConnectionRequired }.ifEmpty { found } }
            .let { found -> distinct(found.map { it.name }).map { n -> found.first { it.name == n } } }

        /**
         * Google zet naast de echte stemmen een "nl-BE-language" in de lijst: dat is geen stem apart, maar de standaardkeuze die naar stem "bed" wijst.
         * Die laten we weg. De stem erachter komt vooraan, zodat wie nooit iets koos dezelfde stem blijft horen.
         */
        fun distinct(names: List<String>): List<String> = names.filter { !it.endsWith("-language", true) }.ifEmpty { return names }
            .let { real -> if (real.size == names.size) real else real.sortedBy { "-bed-" !in it } }

        /** Opent het scherm waar je stemmen downloadt. */
        fun install(context: Context): Boolean {
            val engine = (state as? Flemish.Missing)?.engine
            val tries = listOf(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).setPackage(engine), Intent("com.android.settings.TTS_SETTINGS"))
            return tries.any { i -> try { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (_: android.content.ActivityNotFoundException) { false } }
        }
    }
}
