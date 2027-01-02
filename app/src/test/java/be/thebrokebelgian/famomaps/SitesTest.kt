package be.thebrokebelgian.famomaps

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class SitesTest {
    private fun stops(vararg s: String) = "{\"stopTimes\":[${s.joinToString(",")}]}"
    private fun row(company: String, url: String, live: Boolean, minute: Int, mode: String = "FERRY") = """{"mode":"$mode","displayName":"$minute","headsign":"Kade","agencyName":"$company","agencyUrl":"$url","realTime":$live,"tripId":"t$company$minute",
        "place":{"name":"Steiger","lat":51.9,"lon":4.48,"departure":"2027-01-02T10:%02d:00Z","scheduledDeparture":"2027-01-02T10:%02d:00Z"}}""".format(minute, minute)

    @Test fun linkEnkelVoorWieNietLiveIs() {
        val all = Transit.departures(stops(row("Waterbus", "http://www.example.com", false, 1), row("RET", "http://www.ret.nl", true, 2, "BUS"), row("RET", "http://www.ret.nl", false, 50, "BUS"), row("WaterShuttle", "https://watershuttle.nl/", false, 5)))
        assertEquals("één live rit volstaat: dan is de rest gewoon te ver weg", listOf("Waterbus", "WaterShuttle"), Sites.still(all))
        assertEquals("https://www.waterbus.nl/", Sites.of("Waterbus").url)
        assertEquals("WaterShuttle op watershuttle.nl", Sites.of("WaterShuttle").text)
    }

    @Test fun waterbusEnVeerInAntwerpen() {
        assertEquals("DeWaterbus op dewaterbus.be", Sites.of("DeWaterbus").text)
        assertEquals("Sint-Annaveer op vlaanderen.be", Sites.of("Agentschap MDK").text)
        val boats = Boats(java.io.File("src/main/assets/veren.json").readText())
        val board = boats.departures(Point(51.2228, 4.3972), Instant.parse("2027-01-04T09:00:00Z"), 20)
        assertTrue(board.isNotEmpty()); assertTrue("nooit live, dus altijd een link", Sites.still(board).isNotEmpty() && Sites.still(board).all { Sites.of(it).official })
    }

    @Test fun enkelEchteAdressen() {
        assertEquals("https://www.delijn.be", Sites.clean("https://www.delijn.be?gtfsversion=20261230_20270228_003000"))
        assertEquals("https://www.stib-mivb.be/index.htm?l=fr", Sites.clean("https://www.stib-mivb.be/index.htm?l=fr"))
        listOf(null, "", "http://www.example.com", "javascript:alert(1)", "tel:112", "intent://x.be", "http://localhost/a").forEach { assertNull("$it", Sites.clean(it)) }
        val none = Sites.of("Wermelskirchen"); assertFalse(none.official); assertEquals("Wermelskirchen opzoeken", none.text); assertTrue(none.url.startsWith("https://www.qwant.com/?q=Wermelskirchen+dienstregeling"))
    }
}
