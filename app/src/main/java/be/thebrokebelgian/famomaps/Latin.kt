package be.thebrokebelgian.famomaps

import java.lang.Character.UnicodeScript
import java.text.BreakIterator
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Namen in Latijns schrift. Thais zetten we zelf om zoals de Thaise overheid het op borden doet, zonder tonen.
 * Andere schriften gaan door [engine], de regels die in Android zitten.
 */
object Latin {
    /** Zet een tekst om; het tweede is het schrift. Null als het toestel dit niet kan. */
    @Volatile var engine: ((String, UnicodeScript) -> String?)? = null
    private val known = ConcurrentHashMap<String, String>()
    private val own = setOf(UnicodeScript.LATIN, UnicodeScript.COMMON, UnicodeScript.INHERITED)

    private fun script(text: String): UnicodeScript? = text.codePoints().toArray().firstOrNull { Character.isLetter(it) && UnicodeScript.of(it) !in own }?.let(UnicodeScript::of)
    fun foreign(text: String): Boolean = text.any { it.code > 0x36F } && script(text) != null

    fun of(text: String): String {
        if (!foreign(text)) return text
        known[text]?.let { return it }
        var out = if (script(text) == UnicodeScript.THAI) Thai.latin(text) else text
        script(out)?.let { s -> out = engine?.invoke(out, s) ?: return text }
        // Apostrofs en haakjes voor klanken die wij niet kennen, maken een naam enkel moeilijker.
        out = out.replace(Regex("[ʹʺʻʼʽʾʿˈ\u02CA\u02CB’‘]"), "").replace(Regex("\\s+"), " ").trim()
        if (out.isEmpty()) return text
        // Thais, Chinees, Arabisch en zo hebben geen hoofdletters; een naam in ons schrift wel.
        out = out.split(" ").joinToString(" ") { w -> if (w.none(Char::isUpperCase)) w.replaceFirstChar { it.titlecase(Locale.ROOT) } else w }
        if (known.size > 20_000) known.clear()
        known[text] = out
        return out
    }
}

/** Thais naar Latijns schrift, volgens het Koninklijk Thais Systeem (RTGS). Zonder woordenboek, dus een zeldzaam woord kan licht afwijken. */
object Thai {
    private val first = buildMap {
        fun put(all: String, to: String) = all.forEach { put(it, to) }
        put("ก", "k"); put("ขฃคฅฆ", "kh"); put("ง", "ng"); put("จฉชฌ", "ch"); put("ซศษส", "s"); put("ญย", "y"); put("ฎด", "d"); put("ฏต", "t"); put("ฐฑฒถทธ", "th")
        put("ณน", "n"); put("บ", "b"); put("ป", "p"); put("ผพภ", "ph"); put("ฝฟ", "f"); put("ม", "m"); put("ร", "r"); put("ลฬ", "l"); put("ว", "w"); put("หฮ", "h"); put("อ", "")
    }
    private val last = buildMap {
        fun put(all: String, to: String) = all.forEach { put(it, to) }
        put("กขคฆ", "k"); put("ง", "ng"); put("จชซฌฎฏฐฑฒดตถทธศษส", "t"); put("ญณนรลฬ", "n"); put("บปพฟภ", "p"); put("ม", "m"); put("ย", "i"); put("ว", "o")
    }
    private const val C = "[ก-ฮ]"
    /** Twee medeklinkers die samen één klank beginnen. */
    private const val PAIR = "(?:[กขคตปผพ]ร|[กขคปผพ]ล|[กขค]ว|[ทสศซจ]ร|ห[งญนมยรลว]|อย)"
    private const val ONE = "($PAIR|$C)"
    /** Een slotmedeklinker hoort bij deze lettergreep als er geen klinker op volgt. */
    private const val END = "(?:($C)(?![ะัาำิีึืุู็]|รร))"
    private class Rule(pattern: String, val vowel: String) { val form = Regex(pattern) }
    private val rules = listOf(
        Rule("เ${ONE}ียว", "iao"), Rule("เ${ONE}ียะ?$END?", "ia"), Rule("เ${ONE}ือะ?$END?", "uea"), Rule("เ${ONE}าะ", "o"), Rule("เ${ONE}อะ", "oe"), Rule("เ${ONE}า", "ao"), Rule("เ${ONE}อ$END?", "oe"),
        Rule("เ${ONE}ิ$END?", "oe"), Rule("เ${ONE}ย(?![ะัาำิีึืุู])", "oei"), Rule("เ${ONE}ะ", "e"), Rule("เ${ONE}็?$END?", "e"),
        Rule("แ${ONE}ะ", "ae"), Rule("แ${ONE}็?$END?", "ae"), Rule("โ${ONE}ะ", "o"), Rule("โ$ONE$END?", "o"), Rule("ไ${ONE}ย?(?![ะัาำิีึืุู])", "ai"), Rule("[ไใ]$ONE", "ai"),
        Rule("${ONE}ัวะ?", "ua"), Rule("${ONE}ัย", "ai"), Rule("${ONE}ั$END", "a"), Rule("${ONE}ะ", "a"), Rule("${ONE}ำ", "am"), Rule("${ONE}า$END?", "a"),
        Rule("${ONE}[ิี]$END?", "i"), Rule("${ONE}ือ", "ue"), Rule("${ONE}[ึื]$END?", "ue"), Rule("${ONE}[ุู]$END?", "u"),
        Rule("${ONE}รร$END", "a"), Rule("${ONE}รร", "an"), Rule("${ONE}็?อ(?![ะัาำิีึืุู])$END?", "o"), Rule("($C)ว$END", "ua"))
    private val closed = Regex("($PAIR|$C)$END")

    fun latin(text: String): String {
        val out = StringBuilder()
        // Het woordenboek van Android zegt waar woorden beginnen; Thais schrijft geen spaties.
        val words = BreakIterator.getWordInstance(Locale("th", "TH")).apply { setText(text) }
        var a = words.first(); var b = words.next()
        while (b != BreakIterator.DONE) {
            val w = text.substring(a, b)
            if (w.any { it in 'ก'..'๛' }) { if (out.isNotEmpty() && out.last().isLetterOrDigit()) out.append(' '); out.append(word(w)) }
            else { if (out.isNotEmpty() && w.first().isLetterOrDigit() && out.last().isLetter() && text[a - 1] in 'ก'..'๛') out.append(' '); out.append(w) }
            a = b; b = words.next()
        }
        return out.toString()
    }

    fun word(text: String): String {
        // Een letter met het stilteteken erop spreek je niet uit, en tonen schrijven we niet.
        val s = text.replace(Regex("$C[ิุ]?์"), "").replace(Regex("[่้๊๋ํฯฺ๎]"), "").replace("ฤ", "รึ").replace("ํา", "ำ")
        val out = StringBuilder(); var i = 0
        while (i < s.length) {
            val hit = rules.firstNotNullOfOrNull { r -> r.form.matchAt(s, i)?.let { it to r.vowel } }
            if (hit != null) { val (m, v) = hit; out.append(start(m.groupValues[1])).append(join(v, m.groupValues.getOrNull(2).orEmpty())); i = m.range.last + 1; continue }
            if (s[i] in first) {
                val run = s.drop(i).takeWhile { it in first }.length
                // Staat de laatste letter voor een klinker, dan hoort die bij de volgende lettergreep.
                val free = if (s.getOrNull(i + run)?.let { it in "ะัาำิีึืุู็" } == true) run - 1 else run
                val pair = Regex(PAIR).matchAt(s, i) != null
                val m = if (free == 2 || free == 3 && pair || free >= 4 && free % 2 == 0) closed.matchAt(s, i) else null
                if (m != null && (!pair || free != 2)) { out.append(start(m.groupValues[1])).append(join("o", m.groupValues[2])); i = m.range.last + 1 }
                else if (free == 2) { out.append(first[s[i]]).append("o").append(last[s[i + 1]].orEmpty()); i += 2 }
                else { out.append(first[s[i]]).append("a"); i++ }
                continue
            }
            when (val c = s[i]) { in '๐'..'๙' -> out.append('0' + (c - '๐')); 'ๆ' -> Unit; else -> if (c !in 'ก'..'๛') out.append(c) }
            i++
        }
        return out.toString()
    }
    private fun start(c: String): String = if (c.length == 1) first[c[0]].orEmpty() else when {
        c[0] == 'ห' || c[0] == 'อ' -> first[c[1]].orEmpty()
        c[0] in "ทสศซ" && c[1] == 'ร' -> "s"
        c == "จร" -> "ch"
        else -> first[c[0]].orEmpty() + first[c[1]].orEmpty()
    }
    private fun join(v: String, end: String): String = if (end.isEmpty()) v else v + last[end[0]].orEmpty()
}
