package be.thebrokebelgian.famomaps

import org.junit.Assert.*
import org.junit.Test

class VeloTest {
    private val where = VeloFeed.places("""{"ttl":60,"data":{"stations":[
        {"station_id":"001","name":"001- Centraal Station - Astrid","lat":51.21782,"lon":4.42065,"capacity":33},
        {"station_id":"021","name":"021-Vol","lat":51.2,"lon":4.4,"capacity":28},
        {"station_id":"033","name":"033 - Leeg","lat":51.2,"lon":4.4,"capacity":20},
        {"station_id":"161","name":"161 - Dicht","lat":51.2,"lon":4.4,"capacity":20},
        {"station_id":"999","name":"999- Nieuw","lat":51.2,"lon":4.4,"capacity":20}]}}""")
    private fun status(id: String, bikes: Int, free: Int, open: Any = true) = """{"station_id":"$id","num_bikes_available":$bikes,"num_docks_available":$free,"is_installed":true,"is_renting":$open,"is_returning":true,"last_reported":1}"""
    private val docks = VeloFeed.docks(where, """{"data":{"stations":[${listOf(status("001", 3, 30), status("021", 28, 0), status("033", 0, 20), status("161", 5, 5, false)).joinToString(",")}]}}""")

    @Test fun naamZonderNummer() = assertEquals(listOf("Centraal Station - Astrid", "Vol", "Leeg", "Dicht", "Nieuw"), where.map { it.name })

    @Test fun hoeVol() {
        assertEquals(listOf(VeloLevel.FEW, VeloLevel.FULL, VeloLevel.EMPTY, VeloLevel.UNKNOWN, VeloLevel.UNKNOWN), docks.map { it.level })
        assertEquals(listOf(1, 8, 0, 0, 0), docks.map { it.eighths })
        assertEquals("Velo-station, 3 fietsen, 30 vrije plaatsen", docks[0].detail())
        assertEquals("Velo-station, 28 fietsen, geen vrije plaats", docks[1].detail())
        assertEquals("Velo-station, gesloten", docks[3].detail()); assertEquals("Velo-station, aantal fietsen nu niet gekend", docks[4].detail())
        assertEquals(7, VeloDock(where[0], 35, 1).eighths); assertEquals(1, VeloDock(where[0], 1, 35).eighths)
        assertEquals(VeloLevel.GOOD, VeloDock(where[0], 12, 12).level)
        assertEquals("ook 1 in plaats van true", VeloLevel.GOOD, VeloFeed.docks(where, """{"data":{"stations":[${status("001", 9, 9, 1)}]}}""")[0].level)
    }

    @Test fun enkelInAntwerpenOphalen() {
        assertTrue(VeloFeed.near(Box(51.20, 4.38, 51.23, 4.43), 14.0)); assertFalse(VeloFeed.near(Box(51.00, 3.68, 51.10, 3.78), 13.0)); assertFalse(VeloFeed.near(Box(49.0, 2.0, 53.0, 7.0), 6.0))
    }
}
