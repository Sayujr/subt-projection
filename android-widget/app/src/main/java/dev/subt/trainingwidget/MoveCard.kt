package dev.subt.trainingwidget

import java.time.LocalDate
import java.time.ZoneId

/**
 * The run windows card on a day you change towns, the pure part: the town you leave until you go, the next one after the drive, and "what if
 * I leave at …" for any other time. Both towns' whole-day plans ([originFull], [destFull]) are made once; [at] cuts them to a leaving time.
 */
class MoveCard(
    val date: LocalDate, private val trip: Travel.Trip, private val homeZone: ZoneId,
    /** The drive in minutes (0: unknown, or a flight), and whether it is only an estimate. */
    val driveMin: Int, val driveAbout: Boolean,
    /** The trip was read from your intervals.icu note, so a new time can be saved there. */
    val fromNote: Boolean,
    private val originFull: Weather.DayPlan, private val destFull: Weather.DayPlan,
    val originS: RwSettings, val destS: RwSettings,
    val nowSec: Long?,
    /** A flight day: getting ready, the drive to the airport and the time there ([FlightDay]); null on a drive. */
    val flight: FlightDay.Pre? = null,
    /** Your busy times, cut from a plan. */
    private val busy: (Weather.DayPlan) -> Weather.DayPlan = { it },
) {
    class View(val split: MoveSplit.Split, val origin: Weather.DayPlan, val dest: Weather.DayPlan, val left: Boolean) {
        /** Leaving, in minutes after midnight where you leave from. */
        val departMin: Int get() = minuteIn(split.departSec, split.origin.zone)
        val arriveMin: Int get() = split.dest.fromMin
        /** The plan the card leads with: where you are. */
        val lead: Weather.DayPlan get() = if (left) dest else origin
        private fun minuteIn(t: Long, z: ZoneId) = java.time.Instant.ofEpochSecond(t).atZone(z).let { it.hour * 60 + it.minute }
    }

    /** The day as planned; its leaving time is the plan every "what if" is compared with. */
    val plan: View = cut(null) ?: throw IllegalArgumentException("not a move day")
    val planMin: Int get() = plan.departMin
    val originName: String = MoveSplit.nameOf(plan.split.origin.stop)
    val destName: String = MoveSplit.nameOf(plan.split.dest.stop)
    private val leg = trip.moveDest(date)
    private val road = leg?.kind == Travel.Kind.ROAD

    /** Both towns' clocks agree that day, so one chart can hold both. */
    val sameClock: Boolean = date.atTime(12, 0).let { n -> plan.split.origin.zone.rules.getOffset(n) == plan.split.dest.zone.rules.getOffset(n) }

    /** The line can be dragged: a drive you haven't started (a flight leaves when it leaves). */
    val movable: Boolean get() = road && sameClock && !plan.left && !trip.staying(date) && lo() < HI

    private fun cut(min: Int?): View? {
        val sp = MoveSplit.of(trip, date, homeZone, driveMin = driveMin, departAt = min, preMin = flight?.total ?: 0) ?: return null
        fun part(p: Weather.DayPlan, part: MoveSplit.Part) =
            busy(runCatching { BusyTimes.trimPlan(p, MoveSplit.cutsOf(part), BusyTimes.Buffers(0, 0), part.zone, nowSec) }.getOrDefault(p))
        return View(sp, part(originFull, sp.origin), part(destFull, sp.dest), MoveSplit.destNow(sp, nowSec))
    }

    /** The day when you leave at [min] minutes after midnight; null = as planned. */
    fun at(min: Int?): View = if (min == null || min == planMin) plan else cut(min) ?: plan

    /** The earliest leaving time that can be tried: 06:00, or the next quarter hour today. */
    fun lo(): Int {
        val now = nowSec ?: return LO
        val z = java.time.Instant.ofEpochSecond(Weather.ceil15(now)).atZone(plan.split.origin.zone)
        return if (z.toLocalDate() == date) maxOf(LO, z.hour * 60 + z.minute) else HI
    }

    /** A dragged time: to the quarter hour, inside what can be tried. */
    fun snap(min: Float): Int = (Math.round(min / STEP) * STEP).coerceIn(minOf(lo(), HI), HI)

    // ---------------------------------------------------------------- words

    /** "Town A until 17:00", "If you leave Town A at 14:00 · plan 17:00", "Town B · left Town A 17:00". */
    fun placeLine(v: View): String {
        val t = BusyTimes.hhmm(v.departMin)
        return when {
            v.left -> "$destName · left $originName $t"
            v.departMin != planMin -> "If you leave $originName at $t · plan ${BusyTimes.hhmm(planMin)}"
            leg?.depart == null -> "$originName until $t (no leaving time in your trip)"
            flight != null -> "$originName · " + FlightDay.line(v.departMin, flight, null)
            else -> "$originName until $t"
        }
    }

    class Then(val text: String, val good: Boolean)

    /** "Then Town B from about 19:00: rain until 22:00, no dry window"; null once you've left, and for a flight without a landing time. */
    fun thenLine(v: View): Then? {
        if (v.left || (!road && leg?.arrive == null)) return null
        val z = v.split.dest.zone
        val local = if (sameClock) "" else " (local)"
        val est = leg?.arrive == null && driveMin > 0
        val from = if (v.split.arriveSec > v.split.departSec) " from ${if (est) "about " else ""}${BusyTimes.hhmm(v.arriveMin)}$local" else ""
        if (!v.split.dest.open) return Then("Then $destName: you get there too late for a run", false)
        val head = "Then $destName$from: "
        if (v.dest.noData || v.dest.hours.isEmpty()) return Then(head + "forecast not loaded yet", false)
        val rain = rainText(v)
        val wins = v.dest.windows
        if (wins.isNotEmpty()) return Then(head + RwText.windowsList(wins.take(2), z) + (rain?.let { ", $it" } ?: ""), true)
        if (rain != null) return Then("$head$rain, no dry window", false)
        val a = v.split.arriveSec; val b = Weather.atMinutes(date, v.split.dest.toMin, z)
        val why = v.dest.why.filter { it.key in a until b }.values.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        return Then(head + "no window" + (why?.let { " ($it)" } ?: ""), false)
    }

    /** "rain until 22:00", "rain 16:00–22:00", "rain all evening": the first wet stretch in the next town after you arrive. */
    private fun rainText(v: View): String? {
        val z = v.split.dest.zone
        val from = v.arriveMin / 60; val to = v.split.dest.toMin / 60
        val wet = v.dest.hours.mapNotNull { h -> java.time.Instant.ofEpochSecond(h.t).atZone(z).takeIf { it.toLocalDate() == date && !TravelDry.dry(h) }?.hour }.toSet()
        val a = (from until to).firstOrNull { it in wet } ?: return null
        var b = a; while (b < to && b in wet) b++
        return when {
            a == from && b >= to -> "rain all evening"
            a == from -> "rain until ${BusyTimes.hhmm(b * 60)}"
            else -> "rain ${BusyTimes.range(a * 60, b * 60)}"
        }
    }

    /** After you've left with no window ahead: what to do with the run, by the trip's own rules (an easy run can go, the others wait a day). */
    fun nothingLeft(v: View): String? {
        val r = v.dest.run
        if (!v.left || !r.planned || r.done || v.dest.noData || RwText.remaining(v.dest, nowSec).isNotEmpty()) return null
        return if (r.type == Weather.RunType.EASY) "An easy run is fine to drop on a trip" else "Or run it tomorrow instead"
    }

    companion object {
        const val STEP = 15
        const val LO = 6 * 60
        const val HI = 22 * 60
    }
}

/** A new leaving time in the trip note: only that day's line changes, everything else stays letter for letter. Pure. */
object MoveNote {
    class Edit(val text: String, val oldLine: String, val newLine: String)

    private val DEPART = Regex("\\b(departs?)\\s+\\d{1,2}:\\d{2}\\b", RegexOption.IGNORE_CASE)
    private val ARRIVE = Regex("\\s*\\b(arrives?)\\s+(\\d{1,2}):(\\d{2})\\b", RegexOption.IGNORE_CASE)

    /**
     * [note] with the drive to [city] on [date] leaving at [min]. A landing or arrival time on the line moves by as much ([planMin] → [min]).
     * Null when the line isn't found once, or when anything else would read differently afterwards.
     */
    fun leaveAt(note: String, date: LocalDate, city: String, planMin: Int, min: Int): Edit? {
        val lines = note.split("\n")
        val hits = lines.indices.filter { i ->
            Travel.parse(lines[i]).stops.singleOrNull()?.let { it.from == date && it.kind == Travel.Kind.ROAD && it.city.equals(city, ignoreCase = true) } == true
        }
        val i = hits.singleOrNull() ?: return null
        val old = lines[i]
        val cutAt = old.indexOf(" @ ").let { if (it < 0) old.length else it }
        val tail = old.substring(cutAt)
        var head = old.substring(0, cutAt)
        val t = BusyTimes.hhmm(min)
        head = if (DEPART.containsMatchIn(head)) DEPART.replaceFirst(head, "$1 $t") else {
            val end = head.trimEnd()
            end + " depart $t" + head.substring(end.length)
        }
        ARRIVE.find(head)?.let { m ->
            val a = m.groupValues[2].toInt() * 60 + m.groupValues[3].toInt() + (min - planMin)
            head = head.replaceRange(m.range, if (a in (min + 1) until 24 * 60) " ${m.groupValues[1]} ${BusyTimes.hhmm(a)}" else "")
        }
        val new = head + tail
        val text = lines.toMutableList().also { it[i] = new }.joinToString("\n")
        // nothing else may read differently
        val a = Travel.parse(note); val b = Travel.parse(text)
        fun plain(l: List<Travel.Stop>) = l.map { if (it.from == date && it.kind == Travel.Kind.ROAD && it.city.equals(city, ignoreCase = true)) it.copy(depart = null, arrive = null) else it }
        val now = Travel.parse(new).stops.singleOrNull() ?: return null
        return if (plain(a.stops) == plain(b.stops) && a.errors == b.errors && now.depart == t) Edit(text, old, new) else null
    }
}
