package be.thebrokebelgian.famomaps

import android.icu.text.Transliterator
import androidx.annotation.RequiresApi
import java.lang.Character.UnicodeScript

/** De omzetregels van Android voor andere schriften. Chinese tekens krijgen hun Chinese uitspraak, ook in Japan: meer weet Android er niet van. */
@RequiresApi(29)
object Script {
    private const val CLEAN = "Any-Latin; NFD; [:Nonspacing Mark:] Remove; NFC"
    private val made = HashMap<UnicodeScript, Transliterator?>()
    @Synchronized fun latin(text: String, script: UnicodeScript): String? = made.getOrPut(script) {
        val first = when (script) { UnicodeScript.CYRILLIC -> "Russian-Latin/BGN; "; UnicodeScript.GREEK -> "Greek-Latin/UNGEGN; "; else -> "" }
        listOf(first + CLEAN, CLEAN).firstNotNullOfOrNull { try { Transliterator.getInstance(it) } catch (_: RuntimeException) { null } }
    }?.transliterate(text)
}
