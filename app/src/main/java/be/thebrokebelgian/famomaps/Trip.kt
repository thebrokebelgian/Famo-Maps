package be.thebrokebelgian.famomaps

import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import kotlin.math.max

/** Wat je nu doet: naar een halte of je bestemming gaan, aan de halte wachten, of meerijden. */
enum class Phase { WALK, WAIT, RIDE }

/** Waarom je reis niet meer klopt zoals ze gepland was. */
enum class Trouble(val text: String) {
    LATE("Je haalt deze rit waarschijnlijk niet meer."), MISSED("Deze rit is normaal al vertrokken."), CONNECTION("Door de vertraging lukt je overstap waarschijnlijk niet."),
    CANCELLED("Deze rit rijdt niet."), PAST("Je lijkt voorbij je halte te zijn.")
}

/** Waar je zit in een reis met het openbaar vervoer. [next] is het nummer van de volgende halte op de rit waarin je zit, [along] hoeveel meter je al meereed. */
class Trip(val journey: Journey, val leg: Int, val phase: Phase, val next: Int = 0, val along: Double = 0.0, val trouble: Trouble? = null) {
    val now: Leg get() = journey.legs[leg]
    /** De rit waarin je zit, of anders de eerstvolgende. */
    val ride: Leg? get() = journey.legs.drop(leg).firstOrNull { !it.ride.onFoot }
    /** Wat na deze rit komt. */
    val later: Leg? get() = journey.legs.drop(leg + 1).let { rest -> if (now.ride.onFoot) rest.drop(1) else rest }.firstOrNull { !it.ride.onFoot }
    /** Haltes die je nog voor de boeg hebt, de uitstaphalte meegeteld. */
    val stopsLeft: Int get() = now.halts.lastIndex - next + 1
}

val Leg.halts: List<Halt> get() = listOf(from) + stops + to
/** Zoals je het zegt: "de trein S32 18650", "tram 4", "de boot". */
fun Leg.spoken(): String = when (ride) {
    Ride.TRAIN -> "de trein $title"; Ride.BUS -> "bus $line"; Ride.TRAM -> "tram $line"; Ride.METRO -> "metro $line"; Ride.COACH -> "de autocar van ${company ?: line}"; Ride.FERRY -> "de boot"; else -> line
}
/** "10 uur 5", "10 uur". */
fun aloud(t: LocalDateTime): String = "${t.hour} uur" + if (t.minute > 0) " ${t.minute}" else ""
/** De rit als trein met haltes, om te berekenen waar hij is. */
fun Leg.line(): Train {
    var last = from.time!!
    val stops = halts.mapIndexed { i, h -> val t = (h.time ?: last).let { if (it < last) last else it }; last = t; Stop(h.name, h.at, if (i == 0) null else t, if (i == stops.size + 1) null else t) }
    return Train(trip ?: "rit", line, TrainKind.REGIONAL, towards, company, stops, if (path.size >= 2) path else listOf(from.at, to.at), live)
}
/** Het traject als route, voor de kaart en de afstanden. */
fun Leg.road(): Route = (if (path.distinct().size >= 2) path else listOf(from.at, Point(to.at.lat + 1e-6, to.at.lon))).let { p ->
    val along = (1 until p.size).sumOf { Geo.metres(p[it - 1], p[it]) }
    Route(p, FloatArray(p.size), listOf(Turn(Side.ARRIVE, along, p.size - 1)), 0, max(60, minutes * 60), if (ride == Ride.BIKE) Flavour.BIKE_BALANCED else if (ride == Ride.WALK) Flavour.FOOT_SHORT else Flavour.RIDE, emptyMap(), 0, 0)
}

/**
 * Begeleidt je door een reis: naar de halte, instappen, uitstappen, overstappen. Beslist met je positie, en met de klok als die er niet is,
 * zoals in een tunnel of een trein. Bewust zonder Android, zodat alles te testen is.
 */
class TripGuide(journey: Journey, private val side: (Leg) -> ExitSide? = { null }) {
    /** [say] is wat nu uitgesproken moet worden. Bij [moved] begint een ander stuk van de reis. */
    class Step(val trip: Trip, val say: String?, val moved: Boolean, val done: Boolean = false)

    var journey = journey; private set
    /** De stukken die een stap waard zijn. Een paar meter stappen op hetzelfde perron is dat niet. */
    private val order = journey.legs.indices.filter { i -> val l = journey.legs[i]; !l.ride.onFoot || l.metres >= (if (i == journey.legs.lastIndex || i == 0) 40 else 150) }.ifEmpty { listOf(0) }
    private var at = 0
    private var phase = opening()
    private var train: Train? = ride()?.line()
    private var along = 0.0
    private var next = 1
    /** Wanneer een positie voor het laatst iets zei over de rit. */
    private var seen: Instant? = null
    private var trouble: Trouble? = null
    private val spoken = HashSet<String>()

    private val leg: Leg get() = journey.legs[order[at]]
    private fun ride() = leg.takeIf { !it.ride.onFoot }
    private fun opening() = if (leg.ride.onFoot) Phase.WALK else Phase.WAIT
    private fun trip() = Trip(journey, order[at], phase, next, along, trouble)
    private val last: Boolean get() = at == order.lastIndex

    fun begin(): Step = Step(trip(), opener(), true)
    /** Je zit al in de eerste rit van deze reis, [metres] ver. */
    fun aboard(metres: Double): TripGuide = apply { phase = Phase.RIDE; along = metres; next = upcoming() }

    private fun opener(): String? = when (phase) {
        Phase.WALK -> if (last) null else "Ga naar ${leg.to.name}."
        Phase.WAIT -> "Neem ${leg.spoken()}" + (leg.towards?.let { " richting $it" } ?: "") + ", om ${aloud(leg.from.time!!.local())}" + (leg.from.track?.let { ", ${leg.ride.stand} $it" } ?: "") + "."
        Phase.RIDE -> "Je stapt uit in ${leg.to.name}, " + (if (leg.stops.isEmpty()) "de volgende halte" else "over ${leg.stops.size + 1} haltes") + ", om ${aloud(leg.to.time!!.local())}."
    }

    /** Met [arrived] heeft de wandelroute haar einde bereikt; [walk] is hoe lang je volgens die route nog onderweg bent. */
    fun update(here: Point?, accuracy: Float, speed: Float, now: Instant, arrived: Boolean = false, walk: Int? = null): Step {
        val fix = here?.takeIf { accuracy <= 400 }
        when (phase) {
            Phase.WALK -> {
                if (arrived || fix != null && accuracy <= 50 && Geo.metres(fix, leg.to.at) < (if (last) 25 else 45)) return advance()
                val catch = journey.legs.getOrNull(order[at] + 1)
                trouble = if (catch?.cancelled == true) Trouble.CANCELLED else if (walk != null && catch?.from?.time?.let { now.plusSeconds(walk.toLong()) > it.plusSeconds(60) } == true) Trouble.LATE else connection()
            }
            Phase.WAIT -> {
                val t = train!!; val leaves = leg.from.time!!
                trouble = if (leg.cancelled) Trouble.CANCELLED else connection()
                if (fix != null) {
                    val (m, off) = t.place(fix, 0.0)
                    seen = now
                    // Rijd je langs het traject weg van de halte, dan zit je erop. Wie ernaartoe wandelt of staat te wachten, niet.
                    if (now > leaves.minusSeconds(180) && off < 120 + accuracy && m > 200 + accuracy && (speed > 4 || m > 700)) { along = m; return aboard() }
                    if (now > leaves.plusSeconds(150) && Geo.metres(fix, leg.from.at) < 120 + accuracy) trouble = Trouble.MISSED
                }
                // Geen positie, zoals onder de grond: dan telt het uur.
                if ((seen == null || seen!! < now.minusSeconds(75)) && now > leaves.plusSeconds(40)) return aboard()
            }
            Phase.RIDE -> {
                val t = train!!; val end = t.mark(t.stops.lastIndex); val due = leg.to.time!!
                var off = 0.0
                if (fix != null) {
                    val (m, d) = t.place(fix, along); off = d
                    if (d < 150 + accuracy) { seen = now; if (m > along - 200) along = max(along, m) }
                }
                val blind = seen == null || seen!! < now.minusSeconds(45)
                if (blind) along = max(along, if (now >= due) end else t.spot(now)?.along ?: 0.0)
                next = upcoming()
                val left = end - along; val rest = Duration.between(now, due).seconds
                if (!blind && (left < 40 || left < 150 && (speed < 2 || rest <= 0)) || blind && rest <= -15) return advance()
                trouble = if (fix != null && accuracy <= 60 && off > 500 && left < 500 && speed > 5) Trouble.PAST else connection()
                // Eén keer, op tijd om recht te staan: na de voorlaatste halte en niet langer dan enkele minuten op voorhand.
                if (next == t.stops.lastIndex && (left < 1400 || (if (blind) rest else minOf(rest, (left / max(8f, speed)).toLong())) < 150) && spoken.add("uit ${order[at]}"))
                    return Step(trip(), "Volgende halte: ${leg.to.name}. Daar stap je uit" + when (side(leg)) { ExitSide.LEFT -> ", langs links."; ExitSide.RIGHT -> ", langs rechts."; else -> "." }, false)
            }
        }
        return Step(trip(), trouble?.takeIf { it != Trouble.PAST && spoken.add("$it ${order[at]}") }?.text, false)
    }

    /** De eerste halte die nog komt. Aan een halte geldt ze pas als voorbij wanneer je er echt weg bent. */
    private fun upcoming(): Int = train!!.let { t -> (1..t.stops.lastIndex).firstOrNull { t.mark(it) > along - 30 } ?: t.stops.lastIndex }
    private fun connection(): Trouble? = journey.legs.drop(order[at]).zipWithNext().firstOrNull { (a, b) -> !b.ride.onFoot && a.to.time != null && b.from.time != null && a.to.time > b.from.time }?.let { Trouble.CONNECTION }
        ?: Trouble.CANCELLED.takeIf { journey.legs.drop(order[at] + 1).any { it.cancelled } }

    private fun aboard(): Step { phase = Phase.RIDE; trouble = null; next = upcoming(); return Step(trip(), opener(), true) }
    private fun advance(): Step {
        if (last) return Step(trip(), "Je bent er.", false, true)
        open(at + 1)
        return Step(trip(), opener(), true)
    }
    private fun open(step: Int) { at = step; phase = opening(); train = ride()?.line(); along = 0.0; next = 1; seen = null; trouble = null }

    /** Zelf een stap verder of terug, als de app het mis heeft. */
    fun skip(by: Int): Step {
        if (by > 0) return if (phase == Phase.WAIT) aboard() else advance()
        if (phase == Phase.RIDE) { phase = Phase.WAIT; along = 0.0; next = 1; trouble = null } else if (at > 0) { open(at - 1); if (phase == Phase.WAIT) { phase = Phase.RIDE; next = 1 } }
        return Step(trip(), opener(), true)
    }

    /** Dezelfde reis met verse tijden en sporen. Zegt het als je naar een ander spoor moet. */
    fun renew(fresh: Journey): Step {
        if (fresh.legs.size != journey.legs.size) return Step(trip(), null, false)
        val old = trip().ride; val moving = phase == Phase.RIDE
        journey = fresh
        train = ride()?.line()
        val new = trip().ride
        val say = if (!moving && old?.from?.track != null && new?.from?.track != null && old.from.track != new.from.track) "Let op, ander ${new.ride.stand}: ${new.spoken()} vertrekt van ${new.ride.stand} ${new.from.track}." else null
        return Step(trip(), say, false)
    }
}
