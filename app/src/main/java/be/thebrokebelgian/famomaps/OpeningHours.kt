package be.thebrokebelgian.famomaps

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Openingsuren zoals OpenStreetMap ze schrijft: "Mo-Fr 09:00-12:00,13:00-18:00; Sa 10:00-17:00; Su,PH off".
 * Wat zeldzamer is (seizoenen, weken, zonsondergang) lezen we niet: dan is er geen [OpeningHours] en tonen we de tekst zelf.
 */
class OpeningHours private constructor(private val week: Array<List<IntRange>>, private val holiday: List<IntRange>?) {
    /** Minuten sinds middernacht; na 1440 loopt het door in de volgende dag. */
    private fun on(day: LocalDate, feast: (LocalDate) -> Boolean) = if (holiday != null && feast(day)) holiday else week[day.dayOfWeek.value - 1]
    private val always = week.all { d -> d.any { it.first == 0 && it.last >= 1440 } }

    class Now(val open: Boolean, val text: String)

    fun now(time: LocalDateTime, feast: (LocalDate) -> Boolean = { false }): Now {
        if (always) return Now(true, "Dag en nacht open")
        val day = time.toLocalDate()
        val minute = time.hour * 60 + time.minute
        // Op een feestdag zonder eigen uren weten we het niet zeker.
        val doubt = if (holiday == null && feast(day)) " (feestdag, kan anders zijn)" else ""
        val late = on(day.minusDays(1), feast).firstOrNull { minute + 1440 in it.first until it.last }
        val here = on(day, feast).firstOrNull { minute in it.first until it.last }
        (late?.let { it.last - 1440 } ?: here?.last)?.let { return Now(true, "Open tot ${clock(it)}$doubt") }
        for (ahead in 0..7) {
            val next = on(day.plusDays(ahead.toLong()), feast).filter { ahead > 0 || it.first > minute }.minByOrNull { it.first } ?: continue
            val name = when (ahead) { 0 -> ""; 1 -> "morgen "; else -> DAYS[day.plusDays(ahead.toLong()).dayOfWeek.value - 1] + " " }
            return Now(false, "Gesloten, opent ${name}om ${clock(next.first)}$doubt")
        }
        return Now(false, "Gesloten$doubt")
    }

    /** De hele week, een regel per dag. */
    fun lines(): List<Pair<String, String>> = week.mapIndexed { i, d -> DAYS[i] to write(d) } + listOfNotNull(holiday?.let { "feestdagen" to write(it) })
    private fun write(d: List<IntRange>) = if (d.isEmpty()) "gesloten" else d.sortedBy { it.first }.joinToString(", ") { if (it.first == 0 && it.last == 1440) "dag en nacht" else "${clock(it.first)}-${clock(it.last)}" }

    companion object {
        private val DAYS = listOf("maandag", "dinsdag", "woensdag", "donderdag", "vrijdag", "zaterdag", "zondag")
        private val CODES = listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su", "PH")
        private const val DAY = "(?:Mo|Tu|We|Th|Fr|Sa|Su|PH)"
        private const val TIME = "\\d{1,2}:\\d{2}\\s*-\\s*\\d{1,2}:\\d{2}"
        private val RULE = Regex("^\\s*(?:($DAY(?:\\s*-\\s*$DAY)?(?:\\s*,\\s*$DAY(?:\\s*-\\s*$DAY)?)*)\\s*:?\\s*)?($TIME(?:\\s*,\\s*$TIME)*|off|closed)\\s*(?:,|$)")
        private val SPAN = Regex("(\\d{1,2}):(\\d{2})\\s*-\\s*(\\d{1,2}):(\\d{2})")
        private fun clock(m: Int) = "%02d:%02d".format(m / 60 % 24, m % 60)

        fun read(text: String): OpeningHours? {
            if (text.trim() == "24/7") return OpeningHours(Array(7) { listOf(0..1440) }, null)
            val week = Array(7) { emptyList<IntRange>() }
            var holiday: List<IntRange>? = null
            for (part in text.split(";").filter { it.isNotBlank() }) {
                var rest = part
                var first = true
                while (rest.isNotBlank()) {
                    val m = RULE.find(rest) ?: return null
                    val spans = SPAN.findAll(m.groupValues[2]).toList().map { s ->
                        val (a, b, c, d) = s.destructured
                        val from = a.toInt() * 60 + b.toInt()
                        val to = c.toInt() * 60 + d.toInt()
                        if (from >= 1440 || b.toInt() > 59 || d.toInt() > 59 || to > 2880) return null
                        from..(if (to <= from) to + 1440 else to)
                    }
                    val days = m.groupValues[1].let { if (it.isEmpty()) (0..6).toList() else days(it) ?: return null }
                    // Na een puntkomma vervangt een regel wat er voor die dagen stond; na een komma komt hij erbij.
                    for (d in days) if (d == 7) holiday = (if (first) emptyList() else holiday.orEmpty()) + spans else week[d] = (if (first) emptyList() else week[d]) + spans
                    rest = rest.substring(m.range.last + 1)
                    first = false
                }
            }
            return if (week.all { it.isEmpty() } && holiday == null) null else OpeningHours(week, holiday)
        }

        private fun days(text: String): List<Int>? = text.split(",").flatMap { piece ->
            val ends = piece.split("-").map { CODES.indexOf(it.trim()) }
            if (ends.size == 1) ends else { if (7 in ends) return null; generateSequence(ends[0]) { (it + 1) % 7 }.take((ends[1] - ends[0] + 7) % 7 + 1).toList() }
        }

        /** Wettelijke feestdagen. Buiten België enkel die waarop het ook in de buurlanden feest is. */
        fun feast(day: LocalDate, country: String?): Boolean {
            val a = day.year % 19; val b = day.year / 100; val c = day.year % 100
            val h = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30
            val l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7
            val m = (a + 11 * h + 22 * l) / 451
            val easter = LocalDate.of(day.year, (h + l - 7 * m + 114) / 31, (h + l - 7 * m + 114) % 31 + 1)
            val date = day.monthValue * 100 + day.dayOfMonth
            return date == 101 || date == 1225 || listOf(1L, 39L, 50L).any { easter.plusDays(it) == day } || country == "be" && date in listOf(501, 721, 815, 1101, 1111)
        }
    }
}
