package dev.subt.trainingwidget

import java.time.ZoneId
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Plain-language pieces of the v3 run-window screens and notifications: headline, sub lines, best-stretch line, two-run
 * lines, the notification texts, and the pure rules for "window changed" and "you missed the window". No Android calls.
 */
object RwText {
    /** The place a run window is for, as the page's top line says it: "Town A", "Where you are now", or "Home" when it has no name. */
    fun placeName(place: String): String = when {
        place.isBlank() -> "Home"
        place.startsWith("Live location") -> "Where you are now"
        else -> place.removeSuffix(" (travel)")
    }

    // ---------------------------------------------------------------- sky

    /** ☀️⛅🌥️☁️🌦️🌧️🌙 by rain, cloud and night (the chart's icon row and the scrub card). */
    fun skyEmoji(cloud: Double?, rainMm: Double, night: Boolean): String {
        val c = cloud ?: 50.0
        if (rainMm > 0.5) return "🌧️"
        if (rainMm > 0.25) return "🌦️"
        if (night) return if (c >= 60) "☁️" else "🌙"
        return if (c >= 80) "☁️" else if (c >= 50) "🌥️" else if (c >= 25) "⛅" else "☀️"
    }

    fun skyLabel(cloud: Double?, rainMm: Double, night: Boolean): String {
        val c = cloud ?: 50.0
        return when {
            rainMm > 0.5 -> "Rain"
            rainMm > 0.25 -> "Light rain"
            c >= 80 -> "Cloudy"
            c >= 50 -> "Mostly cloudy"
            c >= 25 -> "Partly cloudy"
            night -> "Clear night"
            else -> "Clear"
        }
    }

    /** The day, unmistakably: "Today", "Tomorrow · Sat 28", "Mon 30 Nov". */
    fun dayTitle(day: java.time.LocalDate, today: java.time.LocalDate, loc: Locale = Locale.getDefault()): String = when (day) {
        today -> "Today"
        today.plusDays(1) -> "Tomorrow · " + day.format(java.time.format.DateTimeFormatter.ofPattern("EEE d", loc))
        else -> day.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", loc))
    }

    fun num1(v: Double): String = if (Math.abs(v - v.roundToInt()) < 0.05) v.roundToInt().toString() else String.format(Locale.US, "%.1f", v)

    // ---------------------------------------------------------------- windows

    fun range(w: Weather.Window, zone: ZoneId) = Weather.range(w, zone)

    /** "07:00–12:00", "07:00–12:00 and 17:00–18:30", "A, B and C". */
    fun windowsList(wins: List<Weather.Window>, zone: ZoneId): String {
        val r = wins.map { range(it, zone) }
        return when (r.size) {
            0 -> ""
            1 -> r[0]
            else -> r.dropLast(1).joinToString(", ") + " and " + r.last()
        }
    }

    /** The windows still to come (or open) now; all of them for another day. */
    fun remaining(p: Weather.DayPlan, nowSec: Long?): List<Weather.Window> =
        Weather.ahead(p.windows, nowSec, p.needSec, Weather.fitSec(p.needSec, p.run.minutes))

    /**
     * Why the next window doesn't start earlier: "Before 17:30: 69°F (21°C), over your 68°F (20°C) limit · sunset 16:52 is close",
     * "Before 15:45: UV 0.9 needs 75%+ cloud". Null when it has started, or nothing about the weather holds it back.
     */
    fun beforeLine(p: Weather.DayPlan, s: RwSettings, zone: ZoneId, nowSec: Long?): String? {
        val start = remaining(p, nowSec).firstOrNull()?.start ?: return null
        val slot = start - 900L
        if (nowSec != null && slot < nowSec) return null
        val hour = Math.floorDiv(slot, 3600L) * 3600L
        val fine = p.fine.firstOrNull { it.t == slot }
        val why = (if (fine != null) p.why[slot] else p.why[hour]) ?: return null
        val head = "Before ${Weather.hhmm(start, zone)}: "
        if (!why.startsWith("too hot")) return head + why
        val h = fine ?: p.hours.firstOrNull { it.t == hour } ?: return head + why
        val eff = Weather.effTemp(h.temp, h.feels) ?: return head + why
        val cut = Weather.heatCut(s, p.date.monthValue) ?: return head + why
        val over = if (Fmt.temp(eff) == Fmt.temp(cut)) "at" else "over"
        val near = p.sun?.set?.takeIf { start - it in 1L..3600L }?.let { " · sunset ${Weather.hhmm(it, zone)} is close" } ?: ""
        return head + "${Fmt.temp(eff)}, $over your ${Fmt.temp(cut)} limit" + near
    }

    class Head(val text: String, val tight: Boolean, val none: Boolean)

    /**
     * Started window, run longer than what's left: "Start now and cut about 12 min (drop a rep or shorten the cool-down) to finish by 17:10".
     * Null when the whole run fits, or the window hasn't started. Getting the run in beats getting all of it in (up to [Weather.CUT_GRACE_MIN]).
     */
    fun cutLine(type: Weather.RunType, runMin: Int, needSec: Long, nowSec: Long, w: Weather.Window, zone: ZoneId): String? {
        val over = overMin(runMin, needSec, nowSec, w) ?: return null
        val by = Weather.hhmm(w.end, zone)
        return if (type == Weather.RunType.SUBT || type == Weather.RunType.TT) "Short on time: start now and cut about $over min (drop a rep or two, trim warm-up and cool-down) to fit by $by"
        else "Short on time: start now and run ${Fmt.dur(runMin - over)} instead of ${Fmt.dur(runMin)} to fit by $by"
    }

    /** Minutes the run and its buffer ([needSec]) overrun a started window by, when a cut of up to [Weather.CUT_GRACE_MIN] covers it; else null. */
    fun overMin(runMin: Int, needSec: Long, nowSec: Long, w: Weather.Window): Int? {
        if (runMin <= 0 || w.start > nowSec + 15 * 60) return null
        val over = ((maxOf(nowSec, w.start) + needSec - w.end + 59) / 60).toInt()
        if (over <= 0 || needSec - over * 60L < Weather.fitSec(needSec, runMin)) return null
        return over
    }

    /** "Run any time A–B", amber "Tight: A–B ⚠", "A–B and C–D", or "No window fits". */
    fun headline(p: Weather.DayPlan, zone: ZoneId, nowSec: Long? = null): Head {
        val wins = remaining(p, nowSec)
        if (wins.isEmpty()) return Head("No window fits", tight = false, none = true)
        return when {
            wins.all { it.narrow } -> Head("Tight: ${range(wins.first(), zone)} ⚠", tight = true, none = false)
            wins.size == 1 -> Head("Run any time ${range(wins.first(), zone)}", tight = false, none = false)
            else -> Head(windowsList(wins.take(2), zone), tight = false, none = false)
        }
    }

    /** The windows after the first one, for "then UV above 2 until 18:30 · next 19:30–21:00". */
    fun nextText(p: Weather.DayPlan, zone: ZoneId, nowSec: Long? = null): String? {
        val wins = remaining(p, nowSec)
        if (wins.size < 2) return null
        return "next " + windowsList(wins.drop(1).take(2), zone)
    }

    private fun hoursIn(dh: List<Weather.Combined>, a: Long, b: Long) = dh.filter { it.t < b && it.t + 3600 > a }

    fun windSpeedWord(maxWind: Double?): String = when {
        maxWind == null -> "wind unknown"
        maxWind < 15.0 -> "light wind"
        maxWind < 25.0 -> "breezy"
        else -> "windy"
    }

    private fun dewType(run: Weather.PlannedRun) = run.type == Weather.RunType.SUBT || run.type == Weather.RunType.TT

    /**
     * SubT / TT: "Best for SubT 08:00–10:00 · dew 36°F (2°C), 45°F (7°C), light wind". Easy / long: "Best 08:00–11:30 · ☁️ 90%, UV 0.4".
     * Null without a best stretch.
     */
    fun bestLine(best: Weather.Window?, run: Weather.PlannedRun, dh: List<Weather.Combined>, zone: ZoneId): String? {
        if (best == null) return null
        val hs = hoursIn(dh, best.start, best.end)
        if (!dewType(run)) {
            val cloud = hs.mapNotNull { it.cloud }.takeIf { it.isNotEmpty() }?.average()
            val uv = hs.maxOfOrNull { it.uv } ?: best.maxUv
            val bits = listOfNotNull(cloud?.let { "☁️ ${it.roundToInt()}%" }, "UV ${num1(uv)}")
            return "Best ${range(best, zone)} · " + bits.joinToString(", ")
        }
        val dew = hs.mapNotNull { it.dew }.takeIf { it.isNotEmpty() }?.average()
        val temp = hs.mapNotNull { it.temp }.takeIf { it.isNotEmpty() }?.average()
        val wind = hs.mapNotNull { it.wind }.maxOrNull()
        val bits = ArrayList<String>()
        if (dew != null) bits += "dew ${Fmt.temp(dew)}"
        if (temp != null) bits += Fmt.temp(temp)
        bits += windSpeedWord(wind)
        return "Best for ${run.type.label} ${range(best, zone)} · " + bits.joinToString(", ")
    }

    /** The short tag for titles and widgets: "best for SubT 08:00–10:00" or "best 08:00–11:30"; null without a best stretch. */
    fun bestTag(best: Weather.Window?, run: Weather.PlannedRun, dh: List<Weather.Combined>, zone: ZoneId): String? {
        val line = bestLine(best, run, dh, zone)?.substringBefore(" · ") ?: return null
        return line.replaceFirstChar { it.lowercase() }
    }

    /** The summary box's "pick" line. */
    fun pickLine(wins: List<Weather.Window>, best: Weather.Window?, run: Weather.PlannedRun, dh: List<Weather.Combined>, passed: Boolean, zone: ZoneId): String {
        if (passed) return "Today's ${if (wins.size == 1) "window has" else "windows have"} passed (${windowsList(wins, zone)})."
        val head = when {
            wins.all { it.narrow } -> "Tight: only ${windowsList(wins, zone)}."
            wins.size == 1 -> "You can run any time ${range(wins[0], zone)}."
            else -> "Windows: ${windowsList(wins, zone)}."
        }
        return head + (bestLine(best, run, dh, zone)?.let { " $it." } ?: "")
    }

    /** The card's sub line: "60m Easy · ☁️ mostly cloudy · UV ≤ 1.6 · feels 37–43°F (3–6°C) 🧤 · 6/6 agree". */
    fun subLine(p: Weather.DayPlan, s: RwSettings, zone: ZoneId): String {
        val parts = ArrayList<String>()
        parts += if (p.run.planned) p.run.name else "No run planned"
        val w = p.window
        if (w != null) {
            val hs = hoursIn(p.hours, w.start, w.end)
            val cloud = hs.mapNotNull { it.cloud }.takeIf { it.isNotEmpty() }?.average()
            parts += RwText.skyEmoji(cloud, 0.0, false) + " " + skyLabel(cloud, 0.0, false).lowercase(Locale.US)
            parts += "UV ≤ " + num1(hs.maxOfOrNull { it.uv } ?: w.maxUv)
            val feels = hs.mapNotNull { it.feels ?: it.temp }
            val temps = hs.mapNotNull { it.temp }
            if (feels.isNotEmpty() && feels.min() < s.cold) parts += "feels ${Fmt.tempRange(feels.min(), feels.max())} 🧤"
            else if (temps.isNotEmpty()) parts += Fmt.tempRange(temps.min(), temps.max())
            if (w.total >= 2) parts += "${w.agree}/${w.total} agree"
        }
        return parts.joinToString(" · ")
    }

    // ---------------------------------------------------------------- two runs

    class SecondLine(val first: String, val prefix: String, val hi: String, val rest: String, val bad: Boolean)

    /** ① and ② lines for a two-run day; null on a one-run day. */
    fun twoRunLines(p: Weather.DayPlan, zone: ZoneId): SecondLine? {
        val sec = p.second ?: return null
        val main = p.window
        val single = p.windows.size == 1 && !(main?.narrow ?: true)
        val first = "① ${p.run.name} · " + if (single) "go any time, e.g. morning" else if (main != null) "${range(main, zone)}" else "no window"
        val prefix = "② ${sec.minutes}′ double · "
        val sw = p.secondWindow
        if (sw != null) {
            val within = main != null && sw.start >= main.start && sw.end <= main.end
            if (within) return SecondLine(first, prefix, "after 16:00 → ${range(sw, zone)} ✓", " still in the window", false)
            val dark = p.sun?.let { sw.end > it.set } == true
            val hs = hoursIn(p.hours, sw.start, sw.end)
            val cloud = hs.mapNotNull { it.cloud }.takeIf { it.isNotEmpty() }?.average()
            val bits = ArrayList<String>()
            if (dark) bits += "dark OK"
            bits += if (sw.wet) "rain" else "dry"
            if (cloud != null) bits += "☁️ ${cloud.roundToInt()}%"
            return SecondLine(first, prefix, range(sw, zone), " · " + bits.joinToString(", "), false)
        }
        val sixteen = Weather.atMinutes(p.date, 16 * 60, zone)
        val reasons = p.why.filter { it.key >= sixteen }.values.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        return SecondLine(first, prefix, "no run window after 16:00", if (reasons != null) " ($reasons)" else "", true)
    }

    /** "45′ easy ride · 55–65% FTP · ≈ same load (≈24)". */
    fun bikeLine(b: Weather.BikeSwap): String = "${b.minutes}′ easy ride · 55–65% FTP · ≈ same load as the ${b.runMinutes}′ run (≈ ${b.load})"

    /** The text added to the ride event in intervals.icu. */
    fun bikeDescription(b: Weather.BikeSwap): String =
        "- ${b.minutes}m 55-65%\n\nAdded by Training Today (indoor ride instead of ${b.runName}: no run window after 16:00)"

    // ---------------------------------------------------------------- notification texts

    class Note(val title: String, val body: String)

    /** Evening-before ("Tomorrow you can run A–B") and morning ("Today: A–B · best for SubT C–D") texts. */
    fun dayNote(p: Weather.DayPlan, s: RwSettings, zone: ZoneId, today: Boolean, nowSec: Long? = null): Note {
        val day = if (today) "Today" else "Tomorrow"
        val wins = remaining(p, if (today) nowSec else null)
        val tail = ArrayList<String>()
        p.second?.let { sec ->
            val sw = p.secondWindow
            when {
                sw != null -> tail += "② ${sec.minutes}′ double ${Weather.hhmm(sw.start, zone)}–${Weather.hhmm(sw.end, zone)}"
                p.bikeSwap != null -> tail += "② no run window after 16:00: ${p.bikeSwap.minutes}′ indoor ride instead?"
                else -> Unit
            }
        }
        if (wins.isEmpty()) {
            return Note("$day: no run window fits", listOfNotNull(p.summary.suggestion.takeIf { it.isNotBlank() }) .plus(tail).joinToString("\n"))
        }
        val bestPart = bestTag(p.best, p.run, p.hours, zone)?.let { " · $it" }.orEmpty()
        if (wins.all { it.narrow }) {
            val next = if (wins.size > 1) "Next: ${windowsList(wins.drop(1).take(2), zone)} · options ›" else "Can't make it? Options ›"
            return Note("Tight ${day.lowercase(Locale.US)}: only ${range(wins.first(), zone)}", (listOf(next) + tail).joinToString("\n"))
        }
        val title = if (today) "Today: ${windowsList(wins.take(2), zone)}$bestPart"
        else "Tomorrow you can run ${windowsList(wins.take(2), zone)}"
        val body = (listOf(subLine(p, s, zone)) + (if (!today && bestPart.isNotEmpty()) listOf(bestPart.removePrefix(" · ").replaceFirstChar { it.uppercase() }) else emptyList()) + tail).joinToString("\n")
        return Note(title, body)
    }

    // ---------------------------------------------------------------- window changes (pure rules)

    /** A window as (start, end) in epoch seconds. */
    fun spans(wins: List<Weather.Window>): List<Pair<Long, Long>> = wins.map { it.start to it.end }

    fun encode(sp: List<Pair<Long, Long>>): String = sp.joinToString(",") { "${it.first}-${it.second}" }

    fun decode(s: String?): List<Pair<Long, Long>>? {
        if (s == null) return null
        if (s.isEmpty()) return emptyList()
        return runCatching { s.split(",").map { p -> p.split("-").let { it[0].toLong() to it[1].toLong() } } }.getOrNull()
    }

    private const val CHANGE_SEC = 1800L

    private fun rangeOf(a: Long, b: Long, zone: ZoneId) = "${Weather.hhmm(a, zone)}–${Weather.hhmm(b, zone)}"

    private fun spanList(sp: List<Pair<Long, Long>>, zone: ZoneId): String {
        val r = sp.map { rangeOf(it.first, it.second, zone) }
        return if (r.size <= 1) r.joinToString("") else r.dropLast(1).joinToString(", ") + " and " + r.last()
    }

    /**
     * Notify only when the window itself changes: it shrinks or grows by 30 minutes or more at either end, splits or merges,
     * closes altogether, or a new one opens. Returns the notification, or null when nothing material changed.
     */
    fun windowChange(old: List<Pair<Long, Long>>, new: List<Pair<Long, Long>>, zone: ZoneId): Note? {
        if (old.isEmpty() && new.isEmpty()) return null
        if (new.isEmpty()) return Note("Run window closed", "No run window fits any more (was ${spanList(old, zone)}).")
        if (old.isEmpty()) return Note("New run window: ${spanList(new, zone)}", "A window opened up.")
        val moved = old.size != new.size || old.indices.any { i ->
            Math.abs(old[i].first - new[i].first) >= CHANGE_SEC || Math.abs(old[i].second - new[i].second) >= CHANGE_SEC
        }
        if (!moved) return null
        val why = when {
            new.size > old.size -> "the window has split"
            new.size < old.size -> "a window has gone"
            new.first().second < old.first().second -> "it now ends earlier"
            new.first().second > old.first().second -> "it now lasts longer"
            new.first().first > old.first().first -> "it now starts later"
            else -> "it now starts earlier"
        }
        return Note("Window changed: now ${spanList(new, zone)}", "$why (was ${spanList(old, zone)})")
    }

    /** True while [nowSec] is inside an open window: no alerts then. */
    fun insideOpen(wins: List<Pair<Long, Long>>, nowSec: Long): Boolean = wins.any { it.first <= nowSec && nowSec < it.second }

    /**
     * The window that has just closed with the run still not done (closed within the last [graceSec]); null while you're
     * inside another open window, when the run is done, or when nothing closed.
     */
    fun justClosed(wins: List<Pair<Long, Long>>, nowSec: Long, planned: Boolean, done: Boolean, graceSec: Long = 3 * 3600L): Pair<Long, Long>? {
        if (!planned || done) return null
        if (insideOpen(wins, nowSec)) return null
        return wins.filter { it.second <= nowSec && nowSec - it.second <= graceSec }.maxByOrNull { it.second }
    }

    /** You can still run until this time even with no window left: "missed" waits till then. */
    const val MISSED_CUTOFF_MIN = 21 * 60

    /**
     * Whether to send "You missed today's window" now: with another window still to come today, within 3 h of the close
     * (as before); with no window left today, only from 21:00, so a late run (or one still syncing) isn't called missed.
     */
    fun missedDue(closed: Pair<Long, Long>, wins: List<Pair<Long, Long>>, nowSec: Long, nowMin: Int): Boolean {
        val laterToday = wins.any { it.second > nowSec }
        return if (laterToday) nowSec - closed.second <= 3 * 3600L else nowMin >= MISSED_CUTOFF_MIN
    }

    /** From 19:00, with no window left today and the run still to do: one nudge instead of "missed". */
    const val LATE_NUDGE_MIN = 19 * 60

    fun lateNudgeDue(wins: List<Pair<Long, Long>>, nowSec: Long, nowMin: Int): Boolean =
        nowMin in LATE_NUDGE_MIN until MISSED_CUTOFF_MIN && wins.none { it.second > nowSec }

    /** "Hope you're out running" · "SubT 1h03 · still counts till 21:00" (+ the gym line when given). */
    fun lateNudge(runName: String, runMin: Int, gymLine: String?, nowMin: Int = LATE_NUDGE_MIN): Note {
        val by = MISSED_CUTOFF_MIN - runMin
        val when_ = if (by >= nowMin) "still counts if you start by ${GymHours.hhmm(by)}" else "even a shorter run still counts today"
        return Note("Hope you're out running 🏃", listOfNotNull("$runName · ${Fmt.dur(runMin)} · $when_", gymLine).joinToString("\n"))
    }

    /** "You missed today's window (A–B)" with the next option today and tomorrow's first window. */
    fun missedNote(closed: Pair<Long, Long>, wins: List<Pair<Long, Long>>, tomorrow: List<Pair<Long, Long>>, nowSec: Long, zone: ZoneId): Note {
        val later = wins.filter { it.first > nowSec || it.second > nowSec }
        val bits = ArrayList<String>()
        if (later.isNotEmpty()) bits += "Next option: " + later.first().let { rangeOf(max(it.first, nowSec), it.second, zone) }
        if (tomorrow.isNotEmpty()) bits += (if (later.isEmpty()) "Tomorrow " else "or tomorrow ") + rangeOf(tomorrow.first().first, tomorrow.first().second, zone)
        if (bits.isEmpty()) bits += "No more windows today. Options ›"
        return Note("You missed today's window (${rangeOf(closed.first, closed.second, zone)})", bits.joinToString(" · "))
    }

    // ---------------------------------------------------------------- fallbacks when the run is missed

    /** "Night run 20:00–21:30 · 48°F (9°C), dry", or null without a night window. */
    fun nightLine(w: Weather.Window?, zone: ZoneId): String? {
        if (w == null) return null
        val temps = listOfNotNull(w.minTemp, w.maxTemp)
        val temp = temps.takeIf { it.isNotEmpty() }?.average()?.let { Fmt.temp(it) }
        return "Night run ${range(w, zone)} · " + listOfNotNull(temp, if (w.wet) "rain" else "dry").joinToString(", ")
    }

    /** "Treadmill at Gym A · open till 22:30 · leave home by 21:10" (+ " · then gym after"); null when the gym is closed or too late. */
    fun treadmillLine(gymTitle: String?, closeMin: Int, leaveByMin: Int, nowMin: Int, gymDay: Boolean): String? {
        if (gymTitle == null || nowMin > leaveByMin) return null
        return "Treadmill at $gymTitle · open till ${GymHours.hhmm(closeMin)} · leave home by ${GymHours.hhmm(leaveByMin)}" + if (gymDay) " · then gym after" else ""
    }

    /** Travel: the home gym isn't there, so the treadmill line is generic. */
    const val TRAVEL_TREADMILL = "Treadmill or hotel gym · any time"
    /** Travel: the gym line of the late nudge. */
    val TRAVEL_GYM = "Gym: hotel gym or ${GymHours.SESSION_MIN} min of holds"

    /** Travel: the fallback lines for a missed run, in order: night run, then the treadmill (any time). */
    fun travelFallbackLines(night: Weather.Window?, zone: ZoneId): List<String> = listOfNotNull(nightLine(night, zone), TRAVEL_TREADMILL)

    /** The fallback lines for a missed run, in order: night run, then treadmill. Empty when neither is possible. */
    fun fallbackLines(night: Weather.Window?, zone: ZoneId, gymTitle: String?, closeMin: Int, leaveByMin: Int, nowMin: Int, gymDay: Boolean): List<String> =
        listOfNotNull(nightLine(night, zone), treadmillLine(gymTitle, closeMin, leaveByMin, nowMin, gymDay))

    /** The heads-up fires when this much (1h30) or less is left in the window you are in. */
    const val HEADS_UP_SEC = 90 * 60L

    /** The window you're in with [leftSec] (default 1h30) or less to go (and more than 5 minutes), or null. */
    fun leftIn(wins: List<Pair<Long, Long>>, nowSec: Long, leftSec: Long = HEADS_UP_SEC): Pair<Long, Long>? =
        wins.firstOrNull { it.first <= nowSec && it.second - nowSec in 300L..leftSec }

    /** The heads-up decision: the window you're in with 1h30 or less to go, only for a planned run that isn't done yet. */
    fun headsUp(wins: List<Pair<Long, Long>>, nowSec: Long, planned: Boolean, done: Boolean): Pair<Long, Long>? =
        if (!planned || done) null else leftIn(wins, nowSec)

    /** "1h30" when about that much is left, else "N min". */
    fun leftLabel(leftSec: Long): String = if (leftSec >= HEADS_UP_SEC - 300L) "1h30" else "${max(1L, (leftSec + 30) / 60)} min"

    /** The latest time to leave for the run so it still ends inside the window: end − run − ready time. */
    fun startBy(windowEnd: Long, runMin: Int, readyMin: Int): Long = windowEnd - (runMin + readyMin) * 60L

    /** True when starting now (at [nowSec]) still fits the run and the ready time before the window ends. */
    fun fits(windowEnd: Long, nowSec: Long, runMin: Int, readyMin: Int): Boolean = runMin <= 0 || startBy(windowEnd, runMin, readyMin) >= nowSec

    /** "67 min left (ends 14:00) · start by 12:55 for your 60 min". */
    fun startByLine(w: Pair<Long, Long>, nowSec: Long, runMin: Int, readyMin: Int, zone: ZoneId): String =
        "${leftLabel(w.second - nowSec)} left (ends ${Weather.hhmm(w.second, zone)}) · start by ${Weather.hhmm(startBy(w.second, runMin, readyMin), zone)} for your $runMin min"

    /** "next 15:00–20:00", "tomorrow 07:00–15:00" or "no more windows today": what comes after [w]. */
    fun nextAfter(w: Pair<Long, Long>, today: List<Pair<Long, Long>>, tomorrow: List<Pair<Long, Long>>, zone: ZoneId): String {
        today.firstOrNull { it.first >= w.second }?.let { return "next " + rangeOf(it.first, it.second, zone) }
        tomorrow.firstOrNull()?.let { return "tomorrow " + rangeOf(it.first, it.second, zone) }
        return "no more windows today"
    }

    /**
     * The heads-up with a start-by time. With room: "67 min left (ends 14:00) · start by 12:55 for your 60 min". When the run can't
     * fit any more: "Too tight now · next 15:00–20:00". [runMin] 0 (unknown) keeps the plain text.
     */
    fun headsUpNote(w: Pair<Long, Long>, nowSec: Long, runName: String, zone: ZoneId, runMin: Int, readyMin: Int,
                    today: List<Pair<Long, Long>> = emptyList(), tomorrow: List<Pair<Long, Long>> = emptyList()): Note {
        val name = runName.ifBlank { "Your run" }
        if (runMin <= 0) return headsUpNote(w, nowSec, runName, zone)
        if (fits(w.second, nowSec, runMin, readyMin)) return Note(startByLine(w, nowSec, runMin, readyMin, zone), "$name still to do")
        return Note("Too tight now · " + nextAfter(w, today, tomorrow, zone),
            "${leftLabel(w.second - nowSec)} left (ends ${Weather.hhmm(w.second, zone)}), not enough for $runMin min plus $readyMin min to get ready. Options ›")
    }

    /** Send the heads-up for a window: when it is new, or when it was "too tight" last time and a shift now makes the run possible. */
    fun headsUpSend(seen: Boolean, wasTight: Boolean, fitsNow: Boolean): Boolean = !seen || (wasTight && fitsNow)

    /** "1h30 left in today's window (ends 14:30)" / "Easy 60 still to do". */
    fun headsUpNote(w: Pair<Long, Long>, nowSec: Long, runName: String, zone: ZoneId): Note =
        Note("${leftLabel(w.second - nowSec)} left in today's window (ends ${Weather.hhmm(w.second, zone)})", "${runName.ifBlank { "Your run" }} still to do")

    /** The key remembered once a heads-up went out: the day and the window. */
    fun headsUpKey(date: java.time.LocalDate, w: Pair<Long, Long>) = "$date|${w.first}|${w.second}"

    /**
     * True when [stored] (the last [headsUpKey]) is for the same day and a window that overlaps [w]: a window that merely moved
     * a little between two forecasts is still the same window, so no second notice.
     */
    fun headsUpSeen(stored: String?, date: java.time.LocalDate, w: Pair<Long, Long>): Boolean {
        val p = stored?.split("|") ?: return false
        if (p.size != 3 || p[0] != date.toString()) return false
        val a = p[1].toLongOrNull() ?: return false
        val b = p[2].toLongOrNull() ?: return false
        return w.first < b && w.second > a
    }

    /** When to look again: 1h30 before the next window closes (or when it opens, for a shorter one), 10 s past; null when none is ahead. */
    fun nextHeadsUpAt(wins: List<Pair<Long, Long>>, nowSec: Long): Long? =
        wins.map { max(it.first, it.second - HEADS_UP_SEC) + 10 }.filter { it > nowSec + 30 }.minOrNull()
}
