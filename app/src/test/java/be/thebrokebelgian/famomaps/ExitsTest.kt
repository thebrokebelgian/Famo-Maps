package be.thebrokebelgian.famomaps

import org.junit.Assert.*
import org.junit.Test

class ExitsTest {
    private val exits = Exits.read("""[[51.0,3.7,{"5":[90,"R"],"6":[270,"R"],"21":[180,"B"]}]]""")
    private val stop = Point(51.0, 3.7)
    private val east = listOf(Point(51.0, 3.68), Point(51.0, 3.69), Point(51.0, 3.7), Point(51.0, 3.72))

    @Test fun kantHangtAfVanDeRijrichting() {
        assertEquals(ExitSide.RIGHT, exits.side(east, stop, "5"))
        assertEquals(ExitSide.LEFT, exits.side(east.reversed(), stop, "5"))
        assertEquals(ExitSide.LEFT, exits.side(east, stop, "6"))
        assertEquals(ExitSide.BOTH, exits.side(east, stop, "21"))
        assertEquals(ExitSide.RIGHT, exits.side(east, stop, "5a")); assertEquals(ExitSide.RIGHT, exits.side(east, stop, "5 A-C"))
    }
    @Test fun zwijgtBijTwijfel() {
        assertNull(exits.side(east, stop, null)); assertNull(exits.side(east, stop, "9"))
        // Dwars op het spoor, of een station dat we niet kennen.
        assertNull(exits.side(listOf(Point(50.99, 3.7), stop), stop, "5"))
        assertNull(exits.side(east, Point(51.02, 3.7), "5"))
        assertNull(exits.side(listOf(stop), stop, "5"))
    }
}
