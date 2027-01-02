package be.thebrokebelgian.famomaps

enum class Cycle(val label: String) { NODES("Knooppunten"), PATHS("Fietspaden"), VELO("Velo Antwerpen") }
/** Bij [TRAIN] horen ook de rijdende treinen. Die en [BOAT], de boten in Antwerpen, tekent [MapControl] zelf; de rest staat in de kaartstijl. */
enum class Ov(val label: String) { TRAIN("Trein"), TRAM("Tram"), BUS("Bus"), BOAT("Veer en waterbus");
    companion object { val LINES = listOf(TRAIN, TRAM, BUS) }
}
/** De autolaag. [MapControl] tekent ze zelf, niet de kaartstijl. */
enum class Auto(val label: String) { FLOW("Files"), NEWS("Meldingen") }
/** Zaken en plekken uit OpenStreetMap, volgens hun soort in de kaarttegels. */
enum class Venue(val label: String, val color: Int, val glyph: Glyph, vararg kinds: String) {
    FOOD("Eten en drinken", 0xD9363E, Glyph.FOOD, "restaurant", "fast_food", "cafe", "bar", "beer", "ice_cream"),
    SHOPS("Winkels", 0xC96A00, Glyph.SHOP, "shop", "clothing_store", "grocery", "bakery", "butcher", "alcohol_shop", "bicycle", "music", "car"),
    FIRMS("Bedrijven", 0x52606D, Glyph.FIRM, "office", "bank", "atm", "post", "pharmacy", "dentist", "doctors", "hospital", "hairdresser", "laundry", "veterinary", "fuel"),
    FUN("Vrije tijd", 0x8E44AD, Glyph.TICKET, "museum", "theatre", "cinema", "art_gallery", "attraction", "castle", "stadium", "swimming_pool", "sports_centre", "library", "lodging", "zoo", "theme_park", "escape_game", "golf", "campsite");
    val kinds = kinds.toList()
}
enum class Relief(val label: String) { SHADE("Reliëfschaduw"), LINES("Hoogtelijnen") }

/** Een kaartlaag met onderdelen: de schakelaar van de laag zelf, en welke [parts] erbij horen als ze aanstaat. */
data class Pick<T>(val on: Boolean, val parts: Set<T>) {
    val shown: Set<T> get() = if (on) parts else emptySet()

    /** Een laag aanzetten toont altijd iets: zonder onderdelen gaan ze allemaal aan. */
    fun turn(on: Boolean, all: Collection<T>) = Pick(on, if (on && parts.isEmpty()) all.toSet() else parts)

    /** Het laatste onderdeel uitzetten zet de laag uit, maar onthoudt het voor de volgende keer. */
    fun flip(part: T): Pick<T> {
        val next = if (part in shown) shown - part else shown + part
        return if (next.isEmpty()) Pick(false, parts) else Pick(true, next)
    }
}

/** Alles wat de kaart toont. Enkel een ander thema of een andere ondergrond vraagt een nieuwe stijl; de rest is zichtbaar of niet. */
data class Look(
    val dark: Boolean, val base: BaseMap, val cycle: Set<Cycle> = setOf(Cycle.PATHS),
    val ov: Set<Ov> = emptySet(), val relief: Set<Relief> = Relief.entries.toSet(),
    val spots: Set<Venue> = emptySet(), val depth: Boolean = false, val auto: Set<Auto> = emptySet()
) {
    fun sameStyle(other: Look?) = other != null && other.dark == dark && other.base == base
}
