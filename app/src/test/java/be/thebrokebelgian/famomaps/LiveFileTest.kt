package be.thebrokebelgian.famomaps

import be.thebrokebelgian.famomaps.Direct.Companion.fill
import java.io.IOException
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

/** Stukjes uit de echte live bestanden van 1 januari 2027. */
class LiveFileTest {
    private fun file(s: Source, n: String) = LiveFile.read(s, LiveFileTest::class.java.getResource("/$n")!!.readBytes())
    private fun at(s: Long) = Instant.ofEpochSecond(s)

    @Test fun nederlandseBus() {
        val f = file(Source.DUTCH_CITY, "nl-bus.pb")
        assertEquals(2, f.size); assertTrue(f.made > 1798800000)
        val n = f.find("389367847", "20270101")!!
        assertNull("andere dag", f.find("389367847", "20270102"))
        // Gepland 1798809057 - 684.
        assertEquals(684, n.at("3185247", at(1798808373), false)!!.delay)
        assertEquals("halte verderop: laatst gekende vertraging", 554, n.at("999", at(1798809134 - 554 + 600), false)!!.delay)
        assertNull("voor het eerste nieuws weten we niets", n.at("999", at(1798800000), false))
        assertTrue(f.find("408156964", "20261231")!!.let { it.cancelled && it.at("3981316", at(1798729971), false)!!.skipped })
    }

    @Test fun nederlandseTrein() {
        val n = file(Source.DUTCH_TRAINS, "nl-trein.pb").find("399188129", "20270101")!!
        assertEquals(120, n.at("3670843", at(1798833780 - 120), false)!!.delay); assertEquals(0, n.at("3670843", at(1798833600), true)!!.delay)
        assertEquals(120, n.at("2992938", at(1798833960 - 120), true)!!.delay)
    }

    @Test fun anderSpoorIsNietAfgeschaft() {
        fun e(t: Long) = TripNews.Event(t, 0)
        val n = TripNews(false, listOf(TripNews.Call("5", e(1000), e(1060), true), TripNews.Call("7", e(1000), e(1060), false), TripNews.Call("9", e(2000), null, true)))
        assertFalse(n.at("5", at(1060), false)!!.skipped); assertTrue(n.at("9", at(2000), true)!!.skipped)
    }

    @Test fun sncfOpTreinnummerEnUur() {
        val f = file(Source.SNCF, "sncf.pb")
        assertEquals(Source.SNCF to "9243", Source.of("20270101_12:24_fr-horaires-sncf_FR:ServiceJourney::SN9243FERRE_12784953", true))
        val n = f.find("9243", "20270101")!!
        assertEquals(4800, n.at("FR::LMU:x:", at(1798803780 - 4800), false)!!.delay); assertEquals(5400, n.at(null, at(1798813200 - 5400), true)!!.delay)
        assertTrue(f.find("3644", "20270101")!!.cancelled)
        // Een hele rit: nooit terug in de tijd.
        val t = Train("x", "TGV 9243", TrainKind.FAST, null, null, listOf(Stop("A", Point(45.0, 5.0), null, at(1798803780 - 4800)), Stop("B", Point(44.0, 4.0), at(1798807800 - 5400), at(1798807920 - 5400)), Stop("C", Point(43.0, 3.0), at(1798813200 - 5400), null)), listOf(Point(45.0, 5.0), Point(43.0, 3.0)), false)
        val live = n.fill(t)!!
        assertEquals(listOf(80, 90, 90), live.stops.map { it.delay }); assertTrue(live.live)
    }

    @Test fun rijselKentEnkelTijden() {
        assertEquals(Source.LILLE to "5497725", Source.of("20270101_13:36_fr-ilevia-localisation-des-arrets-bus-metro-et-tram-gtfs_5497725", false))
        assertEquals(125, file(Source.LILLE, "rijsel.pb").find("5497725", "20270101")!!.at("RLO002", at(1798808905 - 125), false)!!.delay)
    }

    @Test fun deLijnEnTec() {
        val f = file(Source.DE_LIJN, "delijn.pb")
        val id = "gt:delijn:2007_290_59_2--GTRA27A_2112-1112GBR1121_9301_e2ef5f268db0dfd942ea18b843129ac46da4097623779c9d133860c2baf16567"
        assertEquals(Source.DE_LIJN to id, Source.of("20270101_14:00_be-delijn_$id", false))
        val n = f.find(id, "20270101")!!
        assertEquals(69, n.at("gs:delijn:204911", at(1798810329 - 69), false)!!.delay)
        // De Lijn meldt alleen gemeten haltes; de andere staan er als "geen gegevens" in.
        assertEquals("halte verderop", 69, n.at("gs:delijn:200314", at(1798810329 + 1200), false)!!.delay)
        assertTrue(f.find("gt:delijn:1004_52_452_3ANTRAM-32_1128-0209HBK1281_1901_7bd3c4f71acd26bf3a267283024d27e5a02fc0646503043737076132b4bc725c", "20270101")!!.cancelled)
        assertEquals(180, file(Source.TEC, "tec.pb").find("gt:tec:57585665-H_2026-H26_P7-Dimanche-13", "20270101")!!.at("gs:tec:H1ms276a", at(1798800843 - 180), false)!!.delay)
        assertEquals("gs:delijn:104521", Transit.stopNumber("be-delijn_gs:delijn:104521")); assertEquals("gs:tec:a_b", Transit.stopNumber("be-tec_gs:tec:a_b")); assertEquals("3970", Transit.stopNumber("nl-OpenOV_3970"))
    }

    @Test fun daglimiet() {
        val b = Live.Budget()
        assertEquals(90, (1..200).count { b.take(Source.DE_LIJN) }); assertTrue("andere bron telt apart", b.take(Source.TEC)); assertTrue((1..500).all { b.take(Source.SNCF) })
        b.empty(Source.TEC); assertFalse(b.take(Source.TEC))
    }

    @Test fun juisteBron() {
        assertEquals(Source.DUTCH_TRAINS to "404883340", Source.of("20270101_13:40_nl-OpenOV_404883340", true)); assertEquals(Source.DUTCH_CITY, Source.of("20270101_13:40_nl-OpenOV_404883340", false)?.first)
        assertNull(Source.of("20270101_13:40_de-DELFI_3532946291", true)); assertNull(Source.of(null, true)); assertNull(Source.of("onzin", false))
        // Een afgebroken download mag de app niet doen crashen.
        val whole = LiveFileTest::class.java.getResource("/nl-bus.pb")!!.readBytes()
        for (n in listOf(3, 500, whole.size - 5)) try { LiveFile.read(Source.DUTCH_CITY, whole.copyOf(n)) } catch (_: IOException) { }
    }
}
