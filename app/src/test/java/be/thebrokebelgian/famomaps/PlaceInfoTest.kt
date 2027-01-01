package be.thebrokebelgian.famomaps

import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class PlaceInfoTest {
    // 4 januari 2027 is een maandag.
    private fun at(day: Int, time: String) = LocalDateTime.parse("2027-01-%02dT$time".format(day))
    private fun now(text: String, day: Int, time: String) = OpeningHours.read(text)!!.now(at(day, time)) { OpeningHours.feast(it, "be") }.text

    @Test fun gewoneWeek() {
        val h = "Mo-Fr 09:00-12:30,13:30-18:00; Sa 10:00-17:00; Su,PH off"
        assertEquals("Open tot 12:30", now(h, 4, "09:00")); assertEquals("Gesloten, opent om 13:30", now(h, 4, "12:30")); assertEquals("Gesloten, opent morgen om 09:00", now(h, 4, "18:00"))
        assertEquals("Gesloten, opent maandag om 09:00", now(h, 9, "17:30")); assertEquals("nieuwjaar", "Gesloten, opent morgen om 10:00", now(h, 1, "11:00"))
        assertEquals(listOf("maandag" to "09:00-12:30, 13:30-18:00", "zaterdag" to "10:00-17:00", "zondag" to "gesloten", "feestdagen" to "gesloten"), OpeningHours.read(h)!!.lines().filterIndexed { i, _ -> i in listOf(0, 5, 6, 7) })
    }

    @Test fun naMiddernacht() {
        val h = "We-Su 18:00-02:00"
        assertEquals("Open tot 02:00", now(h, 8, "23:30")); assertEquals("Open tot 02:00", now(h, 9, "01:59")); assertEquals("Gesloten, opent om 18:00", now(h, 9, "02:00"))
        assertEquals("zondagnacht loopt door in maandag", "Open tot 02:00", now(h, 4, "00:30")); assertEquals("Gesloten, opent woensdag om 18:00", now(h, 4, "12:00"))
    }

    @Test fun andereVormen() {
        assertEquals("Dag en nacht open", now("24/7", 4, "03:00")); assertEquals("Open tot 22:00", now("10:00-22:00", 10, "12:00"))
        assertEquals("extra regel na een komma", "Open tot 12:00", now("Mo-Fr 08:00-12:00, Sa 10:00-12:00", 9, "11:00"))
        assertEquals("een latere regel vervangt", "Gesloten, opent morgen om 09:00", now("Mo-Su 09:00-17:00; Tu off", 5, "10:00"))
        assertEquals("Open tot 17:00 (feestdag, kan anders zijn)", now("Mo-Su 09:00-17:00", 1, "10:00"))
        assertEquals("over het weekend", "Open tot 20:00", now("Sa-Mo 08:00-20:00", 10, "10:00"))
        for (t in listOf("Apr-Oct 10:00-18:00", "Mo-Fr 09:00-18:00; Dec 25 off", "sunrise-sunset", "Mo-Fr 18:00+", "\"op afspraak\"", "Mo[1] 10:00-12:00", "")) assertNull(t, OpeningHours.read(t))
    }

    @Test fun feestdagen() {
        for (d in listOf("2027-03-29", "2027-05-06", "2027-05-17", "2026-04-06", "2027-07-21", "2027-12-25")) assertTrue(d, OpeningHours.feast(LocalDate.parse(d), "be"))
        assertFalse(OpeningHours.feast(LocalDate.parse("2027-07-21"), "nl")); assertFalse(OpeningHours.feast(LocalDate.parse("2027-03-28"), "be"))
    }

    @Test fun namenMetSpatiesEnTekens() {
        val at = Point(51.05, 3.72)
        assertEquals("https://www.google.com/maps/search/The+Celtic+Towers/@51.050000,3.720000,18z?hl=nl", googlePage(Place("The Celtic Towers", "Bar", at)))
        for (name in listOf("100% Puur", "Café 't Hoekje & Co", "50%d %s %.6f", "B/W #1?", "Crêperie", "寿司", "%")) googlePage(Place(name, "", at)).let { assertTrue(it, it.endsWith("/@51.050000,3.720000,18z?hl=nl") && " " !in it) }
    }

    @Test fun juisteVestiging() {
        val at = Point(51.05, 3.72); val p = Place("Panos", "Bakkerij", at)
        assertEquals(listOf("https://www.google.com/maps/search/Panos%2C+Veldstraat%2C+Gent/@51.050000,3.720000,18z?hl=nl", googlePage(p)), googlePages(p, "Veldstraat, Gent")); assertEquals(1, googlePages(p, null).size)
        assertEquals(Point(51.0501, -3.7202), googleSpot("https://www.google.com/maps/place/Panos/@51.1,3.9,17z/data=!3m1!4b1!4m6!3m5!1s0x47:0x1!8m2!3d51.0501!4d-3.7202!16s%2Fg%2F1?hl=nl"))
        assertNull(googleSpot("https://www.google.com/maps/search/Panos/@51.05,3.72,18z")); assertNull(googleSpot("https://www.google.com/maps/place/Panos/@51.1,3.9,17z"))
        assertEquals("Korenmarkt, Gent", PlaceInfo.here("""{"address":{"road":"Korenmarkt","city":"Gent"}}""")); assertNull(PlaceInfo.here("""{"error":"x"}"""))
    }

    @Test fun leestPlek() {
        val json = """[{"lat":"51.06","lon":"3.72","name":"Pakhuis","extratags":{"opening_hours":"24/7"}},
            {"lat":"51.0533","lon":"3.7217","name":"Pakhuis","extratags":{"opening_hours":"Tu-Sa 12:00-14:30","contact:phone":"+32 9 223 55 55;+32 9 1","website":"www.pakhuis.be","cuisine":"french;xyz","wheelchair":"yes","outdoor_seating":"no"},
             "address":{"road":"Schuurkenstraat","house_number":"4","postcode":"9000","city":"Gent","country_code":"be"}},
            {"lat":"51.0533","lon":"3.7217","name":"Ander","extratags":{"phone":"1"}}]"""
        val i = PlaceInfo.read(json, "Pakhuis", Point(51.0532, 3.7216))!!
        assertEquals(PlaceInfo("Tu-Sa 12:00-14:30", "+32 9 223 55 55", "https://www.pakhuis.be", "Schuurkenstraat 4, 9000 Gent", listOf("Frans", "Rolstoeltoegankelijk"), "be", "Schuurkenstraat, Gent"), i)
        assertNull(PlaceInfo.read(json, "Bestaat Niet", Point(51.0532, 3.7216))); assertNull(PlaceInfo.read("[]", "Pakhuis", Point(51.0, 3.7)))
        assertTrue(PlaceInfo.read("""[{"lat":"51.0","lon":"3.7","name":"X","extratags":null}]""", "X", Point(51.0, 3.7))!!.isEmpty)
    }
}
