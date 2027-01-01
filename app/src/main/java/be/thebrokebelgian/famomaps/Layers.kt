package be.thebrokebelgian.famomaps

enum class Cycle(val label: String) { NODES("Knooppunten"), PATHS("Fietspaden"), VELO("Velo Antwerpen") }
enum class Rail(val label: String) { TRACKS("Infrastructuur"), TRAINS("Rijdende treinen") }
enum class Ov(val label: String) { TRAIN("Trein"), TRAM("Tram"), BUS("Bus") }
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
    val dark: Boolean, val base: BaseMap, val rail: Boolean = false, val cycle: Set<Cycle> = setOf(Cycle.PATHS),
    val ov: Set<Ov> = emptySet(), val relief: Set<Relief> = Relief.entries.toSet()
) {
    fun sameStyle(other: Look?) = other != null && other.dark == dark && other.base == base
}
