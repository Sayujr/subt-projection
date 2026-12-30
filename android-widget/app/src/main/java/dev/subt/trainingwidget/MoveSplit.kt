package dev.subt.trainingwidget

import java.time.LocalDate
import java.time.ZoneId

/**
 * Run windows on a move day, the pure part: before you leave they are at the origin (its place, forecast and time zone), after you arrive
 * at the destination (its place and forecast, in the destination's local time). Leaving is the line's "depart HH:MM", else 12:00, in the
 * origin's time. Arriving is "arrive HH:MM" in the destination's time; without it, the moment you leave, seen on the destination's clock.
 * A flight day keeps time for the airport ([FlightDay]). A drive without an arrival time takes as long as the map says (see [of]).
 */
object MoveSplit {
    const val DEFAULT_DEPART = 12 * 60

    /** One side of the day: [stop] null = home. [fromMin] / [toMin] are minutes after midnight in [zone], where windows may be. */
    data class Part(val stop: Travel.Stop?, val zone: ZoneId, val fromMin: Int, val toMin: Int) {
        val open: Boolean get() = toMin > fromMin
    }

    data class Split(val date: LocalDate, val origin: Part, val dest: Part, val departSec: Long, val arriveSec: Long)

    /** Home's zone: the phone's ([system]) while at home, else the one remembered at home ([stored]), else the phone's. */
    fun homeZone(stored: String?, atHome: Boolean, system: ZoneId): ZoneId =
        if (atHome) system else stored?.let { z -> runCatching { ZoneId.of(z) }.getOrNull() } ?: system

    fun zoneOf(s: Travel.Stop?, fallback: ZoneId): ZoneId =
        s?.zone?.let { z -> runCatching { ZoneId.of(z) }.getOrNull() } ?: fallback

    /**
     * The split for [date] when it is a move day of [trip], else null. [homeZone] is the zone of home (and of a stop without one).
     * [dayFrom] / [dayTo]: the running hours of a travel day. [driveMin]: how long a drive without an arrival time takes. [departAt]: leave
     * then instead (minutes, where you leave from); a noted arrival moves with it. [preMin]: on a flight day the run is done this long before
     * the flight ([FlightDay.Pre.total]), so the windows where you leave from end then.
     */
    fun of(trip: Travel.Trip, date: LocalDate, homeZone: ZoneId, dayFrom: Int = TravelStore.TRAVEL_FROM, dayTo: Int = TravelStore.TRAVEL_TO,
           driveMin: Int = 0, departAt: Int? = null, preMin: Int = 0): Split? {
        if (!trip.isMoveDay(date)) return null
        val dest = trip.moveDest(date) ?: return null
        val origin = trip.originOn(date)
        val oz = zoneOf(origin, homeZone)
        val dz = zoneOf(dest, homeZone)
        val planned = Travel.minuteOf(dest.depart) ?: DEFAULT_DEPART
        val departMin = departAt ?: planned
        val departSec = Weather.atMinutes(date, departMin, oz)
        val plannedSec = Weather.atMinutes(date, planned, oz)
        val noted = Travel.minuteOf(dest.arrive)?.let { Weather.atMinutes(date, it, dz) }?.takeIf { it >= plannedSec }
        val arriveSec = when {
            noted != null -> departSec + (noted - plannedSec)
            dest.kind == Travel.Kind.ROAD -> departSec + driveMin.coerceAtLeast(0) * 60L
            else -> departSec
        }
        val arriveLocal = java.time.Instant.ofEpochSecond(arriveSec).atZone(dz)
        val arriveMin = when {
            arriveLocal.toLocalDate().isAfter(date) -> 24 * 60
            arriveLocal.toLocalDate().isBefore(date) -> 0
            else -> arriveLocal.hour * 60 + arriveLocal.minute
        }
        return Split(date,
            Part(origin, oz, dayFrom, minOf(dayTo, (departMin - if (dest.kind == Travel.Kind.FLIGHT) preMin.coerceAtLeast(0) else 0).coerceAtLeast(0))),
            Part(dest, dz, maxOf(dayFrom, arriveMin), dayTo),
            departSec, arriveSec)
    }

    /** Which side today's plan is for at [nowSec]: the destination once you've left, else the origin. */
    fun destNow(sp: Split, nowSec: Long?): Boolean = nowSec != null && nowSec >= sp.departSec

    /** The minutes of the day outside a part's hours, as busy stretches (so the windows are cut to the part). */
    fun cutsOf(p: Part): List<BusyBlock> {
        if (!p.open) return listOf(BusyBlock(0, 24 * 60))
        val out = ArrayList<BusyBlock>()
        if (p.fromMin > 0) out += BusyBlock(0, p.fromMin)
        if (p.toMin < 24 * 60) out += BusyBlock(p.toMin, 24 * 60)
        return out
    }

    /**
     * "Town A 07:00–09:00 · Town B 17:00–20:00 (local)": each side's windows (at most two) in its own time. A side with none
     * reads "no window"; the destination is marked "(local)" when its clock differs from the origin's.
     */
    fun label(originName: String, originWins: List<Pair<Long, Long>>, originZone: ZoneId,
              destName: String, destWins: List<Pair<Long, Long>>, destZone: ZoneId, date: LocalDate): String {
        fun side(name: String, ws: List<Pair<Long, Long>>, z: ZoneId): String =
            name + " " + if (ws.isEmpty()) "no window" else ws.take(2).joinToString(", ") { Weather.hhmm(it.first, z) + "–" + Weather.hhmm(it.second, z) }
        val noon = date.atTime(12, 0)
        val differ = originZone.rules.getOffset(noon) != destZone.rules.getOffset(noon)
        return side(originName, originWins, originZone) + " · " + side(destName, destWins, destZone) + if (differ) " (local)" else ""
    }

    /** The place's short name: the stop's city, or "Home". */
    fun nameOf(s: Travel.Stop?): String = s?.let { Travel.splitCity(it.city).first } ?: "Home"
}
