package be.thebrokebelgian.famomaps

import android.content.Context

/** Wat de telefoon en het scherm in de auto samen gebruiken: één kaartgeheugen, één rekenmotor, één keer het verkeer. */
class Tools private constructor(app: Context) {
    val store = TileStore(app)
    val tiles = Tiles(store)
    val router = Router(app, tiles)
    val roads = Roads(app)

    companion object {
        private var made: Tools? = null
        @Synchronized fun of(c: Context): Tools = made ?: Tools(c.applicationContext).also { made = it }
    }
}
