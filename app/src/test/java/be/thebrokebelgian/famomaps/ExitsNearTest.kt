package be.thebrokebelgian.famomaps

import org.junit.Assert.*
import org.junit.Test

class ExitsNearTest {
    private val stop = Point(51.0, 4.0)
    /** Naar het noorden, tot aan de halte. */
    private val north = listOf(Point(50.99, 4.0), Point(50.995, 4.0), stop)
    private fun side(json: String, track: String = "1", path: List<Point> = north) = Exits.read(json).side(path, stop, track)

    @Test fun richtingTelt() {
        val one = """[[51.0,4.0,{"1":[0,"L"],"2":[90,"R"]}]]"""
        assertEquals(ExitSide.LEFT, side(one)); assertEquals(ExitSide.LEFT, side(one, "1a")); assertEquals(ExitSide.RIGHT, side(one, path = listOf(Point(51.01, 4.0), Point(51.005, 4.0), stop)))
        assertNull("haaks op het spoor", side(one, "2")); assertNull(side(one, "9")); assertNull(side("[]")); assertNull(Exits.read(one).side(north, stop, null))
    }
    @Test fun tweeStationsNaastElkaar() {
        assertEquals("zelfde kant, andere referentie", ExitSide.LEFT, side("""[[51.0,4.0,{"1":[0,"L"]}],[51.001,4.0,{"1":[180,"R"]}]]"""))
        assertNull("tegenspraak", side("""[[51.0,4.0,{"1":[0,"L"]}],[51.001,4.0,{"1":[0,"R"]}]]"""))
        assertEquals("ver genoeg om de dichtste te geloven", ExitSide.LEFT, side("""[[51.0,4.0,{"1":[0,"L"]}],[51.004,4.0,{"1":[0,"R"]}]]"""))
    }
}
