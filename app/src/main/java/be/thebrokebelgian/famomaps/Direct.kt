package be.thebrokebelgian.famomaps

import java.time.Instant

/**
 * Vertraging rechtstreeks van de vervoerder: NMBS via iRail, De Lijn, TEC, Nederland, SNCF en Rijsel uit hun eigen open bestanden.
 * Transitous levert de dienstregeling, en de vertraging als de vervoerder zelf niets open aanbiedt of niet antwoordt.
 */
class Direct(private val perrons: Perrons, private val live: Live = Live()) {
    suspend fun fill(j: Journey): Journey {
        val seen = j.legs.map { if (it.ride.onFoot) it else fill(it) }
        // Kom je later aan, dan schuift ook het stappen erna op. Zo zien we of je de volgende overstap nog haalt.
        var push = 0L
        val legs = seen.mapIndexed { i, l ->
            if (l.ride.onFoot) l.copy(l.from.later(push), l.to.later(push)) else { push = seconds(j.legs[i].to.time, l.to.time); l }
        }
        return j.copy(legs, j.end.plusSeconds(push))
    }
    private suspend fun fill(l: Leg): Leg {
        val train = l.ride == Ride.TRAIN
        if (train && l.number != null) {
            val from = perrons.fill(l.from, l.number, false); val to = perrons.fill(l.to, l.number, true)
            if (from != null || to != null || l.from.station != null || l.to.station != null) return l.copy(from ?: l.from, to ?: l.to, l.live || from != null || to != null, l.cancelled || from?.skipped == true || to?.skipped == true)
        }
        val n = live.news(l.trip, train) ?: return l
        val from = n.fill(l.from, false); val to = n.fill(l.to, true)
        return l.copy(from ?: l.from, to ?: l.to, l.live || from != null || to != null, l.cancelled || n.cancelled || from?.skipped == true || to?.skipped == true, l.stops.map { n.fill(it, false) ?: it })
    }

    suspend fun fill(list: List<Departure>): List<Departure> = list.map { d ->
        // Over meer dan drie uur valt er nog niets live te zeggen, en elk bord is een vraag aan iRail.
        if (d.halt.time?.isAfter(Instant.now().plusSeconds(3 * 3600)) == true) return@map d
        val train = d.ride == Ride.TRAIN
        val h = (if (train && d.number != null) perrons.fill(d.halt, d.number, false) else null) ?: if (d.halt.station != null) null else live.news(d.trip, train)?.fill(d.halt, false)
        if (h == null) d else d.copy(halt = h, live = true, cancelled = d.cancelled || h.skipped)
    }.sortedBy { it.halt.time }.let(Transit::unique)

    /** Een hele rit met de tijden van de vervoerder zelf, of null als die er niets over zegt. */
    suspend fun ride(t: Train): Train? = perrons.ride(t) ?: live.news(t.id, true)?.fill(t)
    suspend fun abroad(t: Train): Train = perrons.abroad(t)
    /** Een tram of bus, met de tijden van de vervoerder zelf als die ze geeft. */
    suspend fun local(t: Train): Train = live.news(t.id, false)?.fill(t) ?: t
    suspend fun file(source: Source): LiveFile? = live.file(source)

    private fun seconds(a: Instant?, b: Instant?) = if (a != null && b != null) b.epochSecond - a.epochSecond else 0
    private fun Halt.later(s: Long) = if (s == 0L) this else copy(time = time?.plusSeconds(s))

    companion object {
        fun TripNews.fill(h: Halt, arriving: Boolean): Halt? {
            val plan = h.planned ?: h.time ?: return null
            val f = at(h.id, plan, arriving) ?: return null
            return h.copy(time = plan.plusSeconds(f.delay.toLong()), planned = plan, skipped = f.skipped)
        }
        fun TripNews.fill(t: Train): Train? {
            var known = false
            var last = Instant.MIN
            val stops = t.stops.map { s ->
                val a = s.plannedArrival?.let { at(s.id, it, true) }; val d = s.plannedDeparture?.let { at(s.id, it, false) }
                if (a == null && d == null) return@map s
                known = true
                // Nooit vroeger dan de halte ervoor: afzonderlijke metingen spreken elkaar soms enkele seconden tegen.
                val arrival = (s.plannedArrival?.plusSeconds((a ?: d)!!.delay.toLong()))?.let { maxOf(it, last) }?.also { last = it }
                val departure = (s.plannedDeparture?.plusSeconds((d ?: a)!!.delay.toLong()))?.let { maxOf(it, last) }?.also { last = it }
                s.copy(arrival = arrival, departure = departure, skipped = (a ?: d)!!.skipped && (d ?: a)!!.skipped)
            }
            return if (known) t.copy(stops, true, t.cancelled || cancelled) else null
        }
    }
}
