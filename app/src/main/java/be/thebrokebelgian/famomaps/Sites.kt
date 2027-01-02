package be.thebrokebelgian.famomaps

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/** Waar je de officiële dienstregeling van een vervoerder vindt, voor ritten waar we geen live gegevens van hebben. */
object Sites {
    /** [official]: een pagina van de vervoerder zelf. Anders een zoekopdracht, want een adres verzinnen doen we niet. */
    data class Link(val company: String, val url: String, val official: Boolean) {
        val host: String get() = url.substringAfter("://").substringBefore('/').removePrefix("www.")
        val text: String get() = if (official) "$company op $host" else "$company opzoeken"
    }

    /** De pagina met de uren zelf. Voor de rest geeft de bron enkel de voorpagina, of een onbruikbaar adres zoals example.com. */
    private val PAGES = mapOf(
        "DeWaterbus" to "https://dewaterbus.be/pages/dienstregeling",
        "Agentschap MDK" to "https://www.vlaanderen.be/veerdiensten-op-vlaamse-waterwegen",
        "Waterbus" to "https://www.waterbus.nl/",
        "Flibco" to "https://www.flibco.com/nl/timetable",
        "Airport Express" to "https://airportexpress.be/uren-airportexpress-luchthavenvervoer-antwerpen-zaventem/",
        "TESO" to "https://www.teso.nl/afvaarttijden/",
        "Westerschelde Ferry" to "https://westerscheldeferry.nl/dienstregeling/",
        "GoVolta" to GoVolta.PAGE,
        "De Lijn" to "https://www.delijn.be/nl/content/jouw-dienstregeling-raadplegen/",
        "NMBS/SNCB" to "https://www.belgiantrain.be/nl/travel-info/prepare-for-your-journey/leaflets",
        "MIVB" to "https://www.stib-mivb.be/horaires-dienstregeling.html?l=nl",
        "LETEC" to "https://www.letec.be",
    ).mapKeys { it.key.lowercase() }
    private val NAMES = mapOf("LETEC" to "TEC", "NMBS/SNCB" to "NMBS", "Agentschap MDK" to "Sint-Annaveer")

    private val given = ConcurrentHashMap<String, String>()
    /** Onthoudt de website die de bron bij een vervoerder geeft. */
    fun remember(company: String?, url: String?) { if (company != null) clean(url)?.let { given[company.lowercase()] = it } }

    /** Enkel een echt webadres, zonder de versienummers die sommige bronnen eraan plakken. */
    internal fun clean(url: String?): String? {
        val u = url?.trim()?.takeIf { Regex("https?://[\\w.-]+\\.[a-z]{2,}(/\\S*)?(\\?\\S*)?", RegexOption.IGNORE_CASE).matches(it) } ?: return null
        val host = u.substringAfter("://").substringBefore('/').substringBefore('?').lowercase()
        if (Regex("(^|\\.)(example\\.(com|org|net)|localhost|invalid|test)$").containsMatchIn(host)) return null
        return u.replace(Regex("\\?gtfsversion=\\S*$"), "")
    }

    fun of(company: String): Link {
        val name = NAMES[company] ?: company
        val url = PAGES[company.lowercase()] ?: given[company.lowercase()]
        return if (url != null) Link(name, url, true) else Link(name, "https://www.qwant.com/?q=" + URLEncoder.encode("$company dienstregeling", "UTF-8") + "&t=web", false)
    }

    /** Vervoerders waarvan niets op dit bord live is. Rijdt er één rit live, dan kennen we hun vertraging en is de rest gewoon nog te ver weg. */
    fun still(board: List<Departure>): List<String> = board.filter { it.company != null }.groupBy { it.company!! }.filterValues { all -> all.none { it.live } }.keys.toList()
}

/** Links naar de officiële dienstregeling van [companies], met waarom ze er staan. */
@Composable
fun TimetableLinks(companies: List<String>) {
    val links = companies.map(Sites::of).distinctBy { it.url }.take(4)
    if (links.isEmpty()) return
    val context = LocalContext.current
    Column {
        Detail("Deze uren zijn niet live. Officiële dienstregeling:")
        links.forEach { l ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = "Openen in je browser", role = Role.Button) { openLink(context, l.url) }.heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(l.text, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Icon(Glyph.NEXT, 16.dp, MaterialTheme.colorScheme.primary)
            }
        }
    }
}
