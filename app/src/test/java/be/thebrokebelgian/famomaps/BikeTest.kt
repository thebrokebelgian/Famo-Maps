package be.thebrokebelgian.famomaps

import org.junit.Assert.*
import org.junit.Test

class BikeTest {
    private val where = BikeFeed.places("""{"ttl":60,"data":{"stations":[
        {"station_id":"001","name":"001- Centraal Station - Astrid","lat":51.21782,"lon":4.42065,"capacity":33},
        {"station_id":"021","name":"021-Vol","lat":51.2,"lon":4.4,"capacity":28},
        {"station_id":"033","name":"033 - Leeg","lat":51.2,"lon":4.4,"capacity":20},
        {"station_id":"161","name":"161 - Dicht","lat":51.2,"lon":4.4,"capacity":20},
        {"station_id":"999","name":"999- Nieuw","lat":51.2,"lon":4.4,"capacity":20}]}}""", "Velo Antwerpen")
    private fun status(id: String, bikes: Int, free: Int, open: Any = true) = """{"station_id":"$id","num_bikes_available":$bikes,"num_docks_available":$free,"is_installed":true,"is_renting":$open,"is_returning":true,"last_reported":1}"""
    private val docks = BikeFeed.docks(where, """{"data":{"stations":[${listOf(status("001", 3, 30), status("021", 28, 0), status("033", 0, 20), status("161", 5, 5, false)).joinToString(",")}]}}""")

    @Test fun naamZonderNummer() = assertEquals(listOf("Centraal Station - Astrid", "Vol", "Leeg", "Dicht", "Nieuw"), where.map { it.name })

    @Test fun hoeVol() {
        assertEquals(listOf(BikeLevel.FEW, BikeLevel.FULL, BikeLevel.EMPTY, BikeLevel.UNKNOWN, BikeLevel.UNKNOWN), docks.map { it.level })
        assertEquals(listOf(1, 8, 0, 0, 0), docks.map { it.eighths })
        assertEquals("Velo Antwerpen, 3 fietsen, 30 vrije plaatsen", docks[0].detail())
        assertEquals("Velo Antwerpen, 28 fietsen, geen vrije plaats", docks[1].detail())
        assertEquals("Velo Antwerpen, gesloten", docks[3].detail()); assertEquals("Velo Antwerpen, aantal fietsen nu niet gekend", docks[4].detail())
        assertEquals(7, BikeDock(where[0], 35, 1).eighths); assertEquals(1, BikeDock(where[0], 1, 35).eighths)
        assertEquals(BikeLevel.GOOD, BikeDock(where[0], 12, 12).level)
        assertEquals("ook 1 in plaats van true", BikeLevel.GOOD, BikeFeed.docks(where, """{"data":{"stations":[${status("001", 9, 9, 1)}]}}""")[0].level)
    }

    @Test fun enkelInDeBuurtOphalen() {
        val (velo, villo) = BikeFeed.SOURCES
        assertTrue(velo.near(Box(51.20, 4.38, 51.23, 4.43), 14.0)); assertFalse(velo.near(Box(51.00, 3.68, 51.10, 3.78), 13.0)); assertFalse(velo.near(Box(49.0, 2.0, 53.0, 7.0), 6.0))
        assertTrue(villo.near(Box(50.84, 4.34, 50.86, 4.37), 14.0)); assertFalse(villo.near(Box(51.20, 4.38, 51.23, 4.43), 14.0))
    }

    @Test fun leesbareNamen() {
        assertEquals(listOf("Park", "Vlaamsepoort", "Kunst-Wet", "Leopold II", "Léon XIII", "Gare Centrale 2", "Centraal Station - Astrid", "N.D. de la Treille", null),
            listOf("007 - PARC / PARK", "PORTE DE FLANDRE / VLAAMSEPOORT", "ARTS-LOI / KUNST-WET", "LEOPOLD II", "#00001-LÉON XIII", "#00002-GARE CENTRALE 2", "001- Centraal Station - Astrid", "N.D. DE LA TREILLE", "").map(BikeFeed::name))
        val p = BikeFeed.places("""{"data":{"stations":[{"station_id":"5","name":"","lat":50.8,"lon":4.3,"address":"Av. de Tervueren 218 / Tervurenlaan 218"}]}}""", "Villo!")
        assertEquals("zonder naam het adres", "Tervurenlaan 218", p[0].name)
    }

    @Test fun viaTransitous() {
        fun p(id: String, name: String, kind: String = "BICYCLE") = """{"id":"$id","name":"$name","formFactors":["$kind"]}"""
        val s = BikeFeed.systems("""{"providers":[${listOf(p("be-blue-bike", "Blue-bike"), p("fr-gbfs-lille", "Lime Lille"), p("de-DottAachen", "Dott"), p("be-villo-brussels", "Villo!"), p("fr-citiz", "Citiz", "CAR"), p("fr-velib-velos-et-bornes-disponibilite-temps-reel", "Paris"), p("fr-vlille-disponibilite-en-temps-reel-3", "V'lille")).joinToString(",")}]}""")
        assertEquals("geen auto's, geen losse fietsen, niets dubbel", mapOf("be-blue-bike" to "Blue-bike", "fr-velib-velos-et-bornes-disponibilite-temps-reel" to "Vélib'", "fr-vlille-disponibilite-en-temps-reel-3" to "V'lille"), s)
        fun st(id: String, n: Int, open: Boolean = true, docks: String = "{}", from: String = "be-blue-bike") = """{"id":"$id","providerId":"$from","name":"Geel Station","lat":51.1,"lon":4.9,"isRenting":$open,"numVehiclesAvailable":$n,"vehicleDocksAvailable":$docks}"""
        val d = BikeFeed.shared("""{"stations":[${listOf(st("1", 11), st("2", 2), st("3", 0), st("4", 5, false), st("5", 10, docks = """{"a":2,"b":1}"""), st("6", 3, from = "x")).joinToString(",")}]}""", s)
        assertEquals(listOf(BikeLevel.GOOD, BikeLevel.FEW, BikeLevel.EMPTY, BikeLevel.UNKNOWN, BikeLevel.FULL), d.map { it.level })
        assertEquals("Blue-bike, 11 fietsen", d[0].detail()); assertEquals("Blue-bike, gesloten", d[3].detail()); assertEquals("Blue-bike, 10 fietsen, 3 vrije plaatsen", d[4].detail())
        assertEquals("zonder gekende plaatsen is de ring één kleur", 0, d[0].eighths)
        assertTrue(BikeFeed.systems("{}").isEmpty())
    }
}
