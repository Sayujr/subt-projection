package dev.subt.trainingwidget

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/**
 * The time zone plan, the pure part: when to get bright light and when to avoid it after a flight across 3 or more time zones, day by day.
 *
 * The rules, from published jet lag guidance ([SOURCES]):
 *  - the body clock's low point is about 3 hours before you usually wake;
 *  - east: bright light in the 3 hours after the low point, none in the 3 hours before it; the clock moves about 1 hour a day;
 *  - west: the mirror image, bright light in the evening; about 2 hours a day;
 *  - more than 8 zones east: the west plan is shorter;
 *  - before the flight (optional): bed and wake up to 1 hour a day earlier (east) or later (west), 3 nights at most;
 *  - no coffee within 6 hours of bed, naps under 30 minutes between 13:00 and 16:00, lighter training for up to 3 days.
 *
 * Minutes are after midnight on the destination's clock. The body's own clock is followed from stop to stop, so a short trip's flight home
 * only asks for the part you had shifted.
 */
object BodyClock {
    const val MIN_GAP = 180
    const val EAST_PER_DAY = 60
    const val WEST_PER_DAY = 120
    const val EAST_MAX = 8 * 60
    const val DEFAULT_WAKE = 7 * 60
    const val DEFAULT_BED = 23 * 60
    const val COFFEE_BEFORE_BED = 6 * 60
    const val NAP = "Under 30 min, 13:00–16:00"
    /** Training stays light on this many days after landing. */
    const val LIGHT_DAYS = 3L
    private const val DAY = 1440
    private const val LOW_BEFORE_WAKE = 180
    private const val SPAN = 180
    private const val EVENING = 240

    val SOURCES = listOf(
        "Travel fatigue and jet lag in athletes: review and consensus statement (2021)" to "https://pmc.ncbi.nlm.nih.gov/articles/PMC8279034/",
        "How to travel the world without jet lag (2009)" to "https://pmc.ncbi.nlm.nih.gov/articles/PMC2829880/",
    )

    /** Shift your clock to the new place, or keep living on home time (short trips). */
    enum class Choice { SHIFT, HOME }

    /** What you typed. [preFrom]: the day "Start before the flight" was switched on, or null while it's off. */
    data class Settings(val wake: Int = DEFAULT_WAKE, val bed: Int = DEFAULT_BED, val preFrom: LocalDate? = null)

    /** From / to in minutes; [to] may be past 24:00. */
    data class Span(val from: Int, val to: Int) {
        val text get() = "${hm(from)}–${hm(to)}"
        fun overlap(a: Int, b: Int) = minOf(to, b) - maxOf(from, a)
    }

    /**
     * One day of the plan. [light] is null when the light time is over before you're up or before sunrise. [cut]: the light time starts at
     * sunrise instead of earlier. [dark]: part of the light time is after sunset.
     * [toBed]: the light time runs until bed. [low]: the body's low point. [gap]: minutes left (+ east, − west).
     */
    data class Day(val n: Int, val date: LocalDate, val gap: Int, val low: Int, val light: Span?, val avoid: Span, val cut: Boolean = false,
                   val dark: Boolean = false, val toBed: Boolean = false)

    /** A night before the flight: bed on [date], up the next morning, [done] minutes shifted by then. */
    data class Night(val date: LocalDate, val bed: Int, val up: Int, val done: Int)

    /** One flight and its plan. [gap] in minutes (+ the body clock has to move earlier, − later), after the nights before it. */
    data class Leg(
        val key: String, val from: String, val to: String, val toHome: Boolean, val zone: ZoneId, val fromZone: ZoneId,
        val depart: Instant, val arrive: Instant, val zones: Int, val gap: Int, val nights: List<Night>, val days: List<Day>,
        val back: LocalDate?, val askShift: Boolean, val choice: Choice?,
    ) {
        val east get() = zones > 0
        /** Whether light is used the west way (also for more than 8 zones east). */
        val later get() = gap < 0
        val arriveDay: LocalDate get() = arrive.atZone(zone).toLocalDate()
        fun daysAway(): Int? = back?.let { ChronoUnit.DAYS.between(arriveDay, it).toInt() }
        /** The days training should stay light. */
        fun lightDays(): List<LocalDate> = (0 until LIGHT_DAYS).map { arriveDay.plusDays(it) }
    }

    enum class Stage { BEFORE, LANDING, DAY }
    /** What to show now: the leg and, for [Stage.BEFORE], tonight's night; for [Stage.LANDING], the first day still to come; else today's. */
    data class Now(val leg: Leg, val stage: Stage, val night: Night?, val day: Day?)

    fun hm(min: Int): String = ((min % DAY + DAY) % DAY).let { "%02d:%02d".format(java.util.Locale.US, it / 60, it % 60) }

    /** "3 h", "3h30": time zones are whole hours nearly everywhere. */
    fun hours(min: Int): String = abs(min).let { if (it % 60 == 0) "${it / 60} h" else "${it / 60}h%02d".format(java.util.Locale.US, it % 60) }

    /** The way round the body clock goes for a difference of [raw] minutes (destination minus body): up to 8 h east as it is, else later. */
    fun gapOf(raw: Int): Int {
        var g = Math.floorMod(raw, DAY)
        if (g > EAST_MAX) g -= DAY
        return g
    }

    fun perDay(gap: Int) = if (gap > 0) EAST_PER_DAY else WEST_PER_DAY
    fun daysFor(gap: Int): Int = (abs(gap) + perDay(gap) - 1) / perDay(gap)

    /** One day with [gap] minutes left. [sun]: sunrise and sunset in minutes, when the place is known. */
    fun day(n: Int, date: LocalDate, gap: Int, s: Settings, sun: Pair<Int, Int>?): Day {
        val low = s.wake - LOW_BEFORE_WAKE + gap
        if (gap > 0) {
            val up = maxOf(low, s.wake)
            val rise = sun?.first?.let { (it + 4) / 5 * 5 } ?: 0
            val from = maxOf(up, rise)
            val to = minOf(low + SPAN, sun?.second ?: DAY)
            return Day(n, date, gap, low, if (to - from >= 15) Span(from, to) else null, Span(low - SPAN, low), cut = rise > up && to - from >= 15)
        }
        // evening light, up to the low point or bedtime
        val bed = if (s.bed < DAY / 2) s.bed + DAY else s.bed
        val lowAbs = low + DAY
        val to = minOf(bed, lowAbs)
        val from = to - if (to == bed) EVENING else SPAN
        return Day(n, date, gap, lowAbs, Span(from, to), Span(lowAbs, lowAbs + SPAN), dark = sun != null && to > sun.second, toBed = to == bed)
    }

    private class Move(val stop: Travel.Stop?, val fromName: String, val fromZone: ZoneId, val zone: ZoneId, val depart: Instant, val arrive: Instant)

    private fun offset(z: ZoneId, at: Instant) = z.rules.getOffset(at).totalSeconds / 60

    private fun at(d: LocalDate, min: Int, z: ZoneId): Instant = d.atStartOfDay().plusMinutes(min.toLong()).atZone(z).toInstant()

    private fun name(s: Travel.Stop?) = s?.let { Travel.splitCity(it.city).first } ?: "home"

    /** The moves between time zones, in order. A stop whose zone isn't known yet is skipped. */
    private fun moves(trip: Travel.Trip, homeZone: ZoneId, homeOn: LocalDate?): List<Move> {
        val out = ArrayList<Move>()
        var zone = homeZone; var from = "home"
        val home = homeOn?.takeIf { !it.isBefore(trip.start) }
        for (s in trip.stops.sortedBy { it.from }) {
            if (home != null && s.from.isAfter(home)) break
            val z = s.zone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: continue
            // "I'm home" tapped on the day of the flight home: that flight still counts, any other stop from that day on doesn't
            if (home == s.from && offset(z, at(home, 0, homeZone)) != offset(homeZone, at(home, 0, homeZone))) break
            // the same times as the run windows on a move day ([MoveSplit]); an arrival before the departure is the next morning
            val dep = at(s.from, Travel.minuteOf(s.depart) ?: MoveSplit.DEFAULT_DEPART, zone)
            val arr = Travel.minuteOf(s.arrive)?.let { m -> at(s.from, m, z).let { if (it.isBefore(dep)) at(s.from.plusDays(1), m, z) else it } } ?: dep
            if (offset(z, arr) != offset(zone, arr)) out += Move(s, from, zone, z, dep, arr)
            zone = z; from = name(s)
        }
        if (home != null) at(home, 0, homeZone).let { t -> if (offset(homeZone, t) != offset(zone, t)) out += Move(null, from, zone, homeZone, t, t) }
        return out
    }

    /**
     * Every flight of the trip that needs a plan. [homeOn]: the day you said you were home. [sun]: sunrise and sunset (minutes after midnight)
     * of a day at a leg's destination (null stop = home). [choices]: your answers by leg key.
     */
    fun legs(trip: Travel.Trip, homeZone: ZoneId, homeOn: LocalDate?, s: Settings, choices: Map<String, Choice>,
             sun: (Travel.Stop?, LocalDate, ZoneId) -> Pair<Int, Int>? = { _, _, _ -> null }): List<Leg> {
        val ms = moves(trip, homeZone, homeOn)
        val out = ArrayList<Leg>()
        // the zone the body is on, as minutes from UTC
        var body = ms.firstOrNull()?.let { offset(homeZone, it.arrive) } ?: return emptyList()
        var busyTo: LocalDate? = null      // the last plan's last day: nights before the next flight start after it
        for ((i, m) in ms.withIndex()) {
            val target = offset(m.zone, m.arrive)
            val full = gapOf(target - body)
            val arr = m.arrive.atZone(m.zone)
            val leaveDay = ms.getOrNull(i + 1)?.let { it.depart.atZone(m.zone).toLocalDate() }
            val homeOffset = offset(homeZone, m.arrive)
            val toHome = target == homeOffset
            val key = arr.toLocalDate().toString()
            val choice = choices[key]
            var gap = full
            if (abs(full) >= MIN_GAP) {
                val zones = Math.floorMod(target - offset(m.fromZone, m.arrive) + DAY / 2, DAY) - DAY / 2
                val nights = nights(m, full, s, busyTo).takeIf { m.stop != null && choice != Choice.HOME }.orEmpty()
                gap = full - (nights.lastOrNull()?.done ?: 0) * if (full > 0) 1 else -1
                // the first day whose light time is still ahead when you land
                var d0 = arr.toLocalDate()
                if (gap != 0) {
                    val first = day(1, d0, gap, s, sun(m.stop, d0, m.zone))
                    val end = first.light?.to ?: (first.low + SPAN)
                    if (arr.hour * 60 + arr.minute > end - 30) d0 = d0.plusDays(1)
                }
                val days = (0 until daysFor(gap)).map { k ->
                    val left = if (gap > 0) gap - k * EAST_PER_DAY else gap + k * WEST_PER_DAY
                    val d = d0.plusDays(k.toLong())
                    day(k + 1, d, left, s, sun(m.stop, d, m.zone))
                }
                // back on (nearly) home time: the next big move, or the trip's last day
                val back = if (toHome) null else ms.drop(i + 1).firstOrNull { abs(gapOf(offset(it.zone, it.arrive) - target)) >= MIN_GAP }
                    ?.let { it.depart.atZone(m.zone).toLocalDate() } ?: trip.end
                val away = back?.let { ChronoUnit.DAYS.between(arr.toLocalDate(), it).toInt() }
                val ask = away != null && away <= daysFor(full) + daysFor(gapOf(homeOffset - target))
                out += Leg(key, m.fromName, name(m.stop), toHome, m.zone, m.fromZone, m.depart, m.arrive, zones, gap, nights, days, back, ask, choice)
                if (choice == Choice.HOME) continue          // the body stays where it was
                busyTo = days.lastOrNull()?.date ?: arr.toLocalDate()
                val done = if (leaveDay == null) days.size else days.count { it.date.isBefore(leaveDay) }
                val left = if (gap > 0) maxOf(0, gap - done * EAST_PER_DAY) else minOf(0, gap + done * WEST_PER_DAY)
                body = target - left
            } else if (full != 0) {
                // too small for a plan: the body follows on its own at the same speed
                val stay = leaveDay?.let { ChronoUnit.DAYS.between(arr.toLocalDate(), it).toInt() } ?: Int.MAX_VALUE
                body = if (stay >= daysFor(full)) target else body + stay * perDay(full) * if (full > 0) 1 else -1
            }
        }
        return out
    }

    /** Up to 3 nights before the flight (none before the setting was switched on, or while the last plan still runs). */
    private fun nights(m: Move, full: Int, s: Settings, busyTo: LocalDate?): List<Night> {
        val on = s.preFrom ?: return emptyList()
        val fly = m.depart.atZone(m.fromZone).toLocalDate()
        val count = minOf(3, (abs(full) + 59) / 60)
        val dates = (count downTo 1).map { fly.minusDays(it.toLong()) }.filter { !it.isBefore(on) && (busyTo == null || it.isAfter(busyTo)) }
        return dates.mapIndexed { i, d ->
            val by = minOf(60 * (i + 1), abs(full))
            val sign = if (full > 0) -1 else 1
            Night(d, s.bed + sign * by, s.wake + sign * by, by)
        }
    }

    /** What applies at [now], or null. A leg you answered "stay on home time" for shows nothing. */
    fun now(legs: List<Leg>, now: Instant): Now? {
        for (l in legs.asReversed()) {
            if (l.choice == Choice.HOME) { if (now.isBefore(l.depart)) continue else return null }
            val there = now.atZone(l.zone).toLocalDate()
            if (!now.isBefore(l.arrive)) {
                val d = l.days.firstOrNull { !it.date.isBefore(there) } ?: return null
                return Now(l, if (d.date == there) Stage.DAY else Stage.LANDING, null, d)
            }
            if (!now.isBefore(l.depart)) return l.days.firstOrNull()?.let { Now(l, Stage.LANDING, null, it) }
            // a night belongs to the day before it, until 04:00
            val here = now.atZone(l.fromZone).minusHours(4).toLocalDate()
            l.nights.firstOrNull { it.date == here }?.let { return Now(l, Stage.BEFORE, it, null) }
        }
        return null
    }

    /** The short trip still to answer: from the first night before it (else the day before the flight) until its plan would be over. */
    fun question(legs: List<Leg>, now: Instant): Leg? = legs.firstOrNull { l ->
        l.askShift && l.choice == null && run {
            val from = l.nights.firstOrNull()?.date ?: l.depart.atZone(l.fromZone).toLocalDate().minusDays(1)
            val last = l.days.lastOrNull()?.date ?: l.arriveDay
            !now.atZone(l.fromZone).toLocalDate().isBefore(from) && !now.atZone(l.zone).toLocalDate().isAfter(last)
        }
    }

    /** The leg being lived on home time now, for its one line with Change. */
    fun onHomeTime(legs: List<Leg>, now: Instant): Leg? = legs.lastOrNull { l ->
        l.choice == Choice.HOME && !now.atZone(l.fromZone).toLocalDate().isBefore(l.depart.atZone(l.fromZone).toLocalDate().minusDays(3)) &&
            !now.atZone(l.zone).toLocalDate().isAfter(l.back ?: l.arriveDay)
    }

    // ---------------------------------------------------------------- words

    fun title(l: Leg, d: Day): String = when {
        d.light == null -> "Get light as soon as you're up"
        l.later -> if (d.toBed) "Keep it bright until bed" else "Bright light ${d.light.text}"
        else -> "Get outside ${d.light.text}"
    }

    fun behind(l: Leg, d: Day): String = "Your body is ${hours(d.gap)} ${if (d.gap > 0) "behind" else "ahead of"} ${if (l.toHome) "home time" else l.to}"

    /** "Outside 07:00–09:00, from sunrise", for the All days page. */
    fun dayLine(l: Leg, d: Day): String = when {
        d.light == null -> "Light as soon as you're up"
        l.later -> "Bright ${d.light.text}"
        else -> "Outside ${d.light.text}" + if (d.cut) ", from sunrise" else ""
    }

    fun legLine(l: Leg): String = "${l.from.replaceFirstChar { it.uppercase() }} → ${l.to} · ${hours(l.zones)} ${if (l.east) "east" else "west"}"

    fun speed(l: Leg): String = if (l.days.isEmpty()) "You should land already on local time" else
        "Clock moves about ${hours(perDay(l.gap))} a day · about ${l.days.size} day${if (l.days.size == 1) "" else "s"}"

    fun coffeeBy(s: Settings): Int = s.bed - COFFEE_BEFORE_BED + if (s.bed < DAY / 2) DAY else 0

    fun coffee(s: Settings, nowMin: Int?): String = coffeeBy(s).let { by ->
        if (nowMin != null && nowMin >= by) "None now: it's after ${hm(by)}" else (if (nowMin != null) "Fine now. " else "") + "None after ${hm(by)}"
    }

    /** Whether the run window [a]..[b] (minutes today) falls in the light time: the line and whether it's good, or null when there's nothing to say. */
    fun runLine(d: Day, a: Int, b: Int): Pair<String, Boolean>? {
        val l = d.light ?: return null
        return if (l.overlap(a, b) >= 30) "✓ Your run window is in the light time" to true else "Your run window (${hm(a)}–${hm(b)}) is outside the light time" to false
    }

    /** The two reminders of a plan day: when, the title and the text. Before [day]'s light time and 30 min before the last coffee. */
    fun reminders(l: Leg, d: Day, s: Settings): List<Triple<ZonedDateTime, String, String>> {
        fun t(min: Int) = d.date.atStartOfDay().plusMinutes(min.toLong()).atZone(l.zone)
        val out = ArrayList<Triple<ZonedDateTime, String, String>>()
        d.light?.let { out += Triple(t(it.from), title(l, d), "Day ${d.n} of ${l.days.size} · ${behind(l, d)}") }
        coffeeBy(s).let { out += Triple(t(it - 30), "Last coffee by ${hm(it)}", "None in the 6 hours before bed at ${hm(s.bed)}") }
        return out.filter { !QuietHours.isQuiet(it.first.toLocalTime()) }
    }
}
