package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The travel Focus home's sky: the phase of the day from the stop's sunrise and sunset, the gradient colours (greyer when cloudy or
 * rainy), and where the sun sits on its arc. Pure, so the tests can check it.
 */
object TravelSky {
    enum class Phase { DAWN, DAY, DUSK, NIGHT }

    /** Dawn and dusk: this long either side of sunrise / sunset. */
    const val EDGE_MS = 45 * 60_000L

    /** The phase at [nowMs] from sunrise / sunset; without them (place unknown, polar day or night) by the clock hour. */
    fun phase(nowMs: Long, rise: Long?, set: Long?, hour: Int): Phase {
        if (rise == null || set == null) return byHour(hour)
        return when {
            abs(nowMs - rise) <= EDGE_MS -> Phase.DAWN
            abs(nowMs - set) <= EDGE_MS -> Phase.DUSK
            nowMs in rise..set -> Phase.DAY
            else -> Phase.NIGHT
        }
    }

    fun byHour(h: Int): Phase = when (h) { in 6..7 -> Phase.DAWN; in 8..16 -> Phase.DAY; in 17..18 -> Phase.DUSK; else -> Phase.NIGHT }

    /** How much the sky greys (0 clear … 0.6 rain), from the stop weather's icon. */
    fun grey(icon: String?): Double = when (icon) {
        "🌧", "🌨" -> 0.6
        "☁" -> 0.4
        "⛅" -> 0.15
        else -> 0.0
    }

    /** Top and bottom of the sky gradient. */
    fun colors(phase: Phase, grey: Double): IntArray {
        val (top, bottom) = when (phase) {
            Phase.DAWN -> 0xFF4A548E.toInt() to 0xFFFFAE70.toInt()       // blue-violet over orange
            Phase.DAY -> 0xFF2F7FD8.toInt() to 0xFF8CC4F0.toInt()        // blue
            Phase.DUSK -> 0xFFFFA96C.toInt() to 0xFF6E5C98.toInt()       // orange over purple
            Phase.NIGHT -> 0xFF0A0F1F.toInt() to 0xFF1E2848.toInt()      // dark
        }
        val to = if (phase == Phase.NIGHT) 0xFF2A2F3A.toInt() else 0xFF6B7280.toInt()
        val g = grey.coerceIn(0.0, 1.0)
        return intArrayOf(blend(top, to, g), blend(bottom, to, g))
    }

    /** Far and near hill colours. */
    fun hills(phase: Phase): IntArray = when (phase) {
        Phase.DAY -> intArrayOf(0xFF2E5A44.toInt(), 0xFF1F3F31.toInt())
        Phase.NIGHT -> intArrayOf(0xFF161E28.toInt(), 0xFF0F141B.toInt())
        else -> intArrayOf(0xFF2A4A3D.toInt(), 0xFF1D3A2F.toInt())
    }

    /** Opaque blend of two ARGB colours, [t] 0 = a, 1 = b. */
    fun blend(a: Int, b: Int, t: Double): Int {
        fun ch(c: Int, s: Int) = (c shr s) and 0xFF
        fun mix(s: Int) = (ch(a, s) + (ch(b, s) - ch(a, s)) * t).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    /** How far the sun is along its arc (0 sunrise … 1 sunset), null when it is down or unknown. */
    fun arcFrac(nowMs: Long, rise: Long?, set: Long?): Double? {
        if (rise == null || set == null || set <= rise || nowMs < rise || nowMs > set) return null
        return (nowMs - rise).toDouble() / (set - rise)
    }

    /** The point on a half circle of radius [r] centred at ([cx], [baseY]): sunrise on the left, noon on top, sunset on the right. */
    fun arcPoint(frac: Double, cx: Double, baseY: Double, r: Double): Pair<Double, Double> {
        val ang = PI * (1 - frac.coerceIn(0.0, 1.0))
        return (cx + r * cos(ang)) to (baseY - r * sin(ang))
    }
}

/** The rings on the travel Focus home (steps against 20k, week load against the full week and the floor, the long run), as numbers and words. Pure. */
object FocusRings {
    enum class Tone { GOOD, WARN, BLUE, BAD, MORE }

    data class Ring(val frac: Double, val big: String, val small: String, val sub: String, val tone: Tone, val action: Boolean = false,
                    /** A second ring around the first. */ val outer: Double? = null, val outerTone: Tone = tone, /** Where the floor is on the outer ring (0 to 1). */ val mark: Double? = null)

    /** [weekAvg]: the counts the target uses (without runs on a trip); [allAvg]: all steps, named beside it when the two differ. */
    fun steps(today: Int, weekAvg: Int?, line: Int = Steps.TRAVEL_LINE, allAvg: Int? = null): Ring = Ring(
        (today / line.toDouble()).coerceIn(0.0, 1.0), PlanCalc.kSteps(today), "of ${PlanCalc.kTarget(line)}",
        weekAvg?.let {
            if (allAvg != null && PlanCalc.kSteps(allAvg) != PlanCalc.kSteps(it)) "avg ${PlanCalc.kSteps(allAvg)} · ${PlanCalc.kSteps(it)} without runs" else "week avg ${PlanCalc.kSteps(it)}"
        } ?: "",
        when { today >= line -> Tone.GOOD; today >= 10_000 -> Tone.BLUE; else -> Tone.WARN },
    )

    /** Landing more than this share above the plan counts as "on track to exceed". */
    const val EXCEED = 0.05

    /**
     * Two rings, one meaning per colour. Outside the full week ([lands], or [plan] when that is more, so a missed workout never makes it smaller):
     * purple = on track to exceed the plan, green = on track for it (at least [due], the load planned before today, is done), amber = behind.
     * Inside the [floor]: blue = reached or on track for it, red = not reached with what is still planned. A white mark on the outer ring is the floor.
     */
    fun load(done: Double, lands: Double, floor: Double, plan: Double = 0.0, due: Double = 0.0): Ring {
        val full = maxOf(lands, plan)
        val floorOk = lands >= floor
        val behind = (due - done).roundToInt()
        val exceed = plan > 0 && behind <= 0 && lands > plan * (1 + EXCEED)
        return Ring(
            if (floor <= 0) 1.0 else (done / floor).coerceIn(0.0, 1.0), "${done.toInt()}", "of ${full.toInt()}",
            (if (done >= floor) "Floor ${floor.toInt()} ✓" else if (floorOk) "Floor ${floor.toInt()} on track" else "Floor ${floor.toInt()}: ${maxOf(1, (floor - lands).roundToInt())} short") + " · " +
                (if (exceed) "Week ${(lands - plan).roundToInt()} over plan" else if (done >= full) "Week ✓" else if (behind <= 0) "Week on track" else "Week $behind behind"),
            if (floorOk) Tone.BLUE else Tone.BAD,
            outer = if (full <= 0) 1.0 else (done / full).coerceIn(0.0, 1.0),
            outerTone = if (exceed) Tone.MORE else if (behind <= 0) Tone.GOOD else Tone.WARN,
            mark = if (full <= 0) null else (floor / full).takeIf { it > 0 && it < 1 },
        )
    }

    /**
     * The long run: the next planned one (day and duration), or how long ago the last was. Amber with "Plan it ›" when the last one is
     * 5+ days ago (or none lately) and nothing is planned within 7 days of it.
     */
    /** Full days without a long run after one [since] days ago: today isn't over, so it doesn't count. */
    fun daysWithout(since: Int): Int = (since - 1).coerceAtLeast(0)

    /** The day of the last long run: "today", "yesterday", "Sun", or "10 Dec" from a week ago on. */
    fun lastDay(since: Int, today: LocalDate): String = when {
        since <= 0 -> "today"
        since == 1 -> "yesterday"
        since < 7 -> today.minusDays(since.toLong()).dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)
        else -> today.minusDays(since.toLong()).format(java.time.format.DateTimeFormatter.ofPattern("d MMM", Locale.US))
    }

    fun long(since: Int?, next: LocalDate?, nextMin: Int?, today: LocalDate): Ring {
        val until = next?.let { ChronoUnit.DAYS.between(today, it).toInt() }?.takeIf { it >= 0 }
        val inTime = until != null && (if (since == null) until <= 7 else since + until <= 7)
        val amber = (since == null || since >= 5) && !inTime
        if (until != null && until <= 13) {
            val day = if (until == 0) "Today" else today.plusDays(until.toLong()).dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)
            return Ring(if (amber) 0.25 else 1.0, day, nextMin?.let { Fmt.dur(it) } ?: "",
                if (amber) "Plan it ›" else since?.let { "last ${lastDay(it, today)}" + if (it < 5) " ✓" else "" } ?: "planned",
                if (amber) Tone.WARN else Tone.BLUE, action = amber)
        }
        if (!amber && since != null) return Ring((1 - since / 7.0).coerceIn(0.15, 1.0), if (since <= 1) "✓" else "${daysWithout(since)}d", if (since <= 1) lastDay(since, today) else "since", "last ${lastDay(since, today)} ✓", Tone.GOOD)
        return Ring(0.15, since?.let { "${daysWithout(it)}d" } ?: "—", "without 90m+", "Plan it ›", Tone.WARN, action = true)
    }

    /** The next planned run of 90 min or more from [today] on: its date and minutes. */
    fun nextLong(planned: Map<LocalDate, List<Workout>>, today: LocalDate): Pair<LocalDate, Int>? =
        planned.entries.filter { !it.key.isBefore(today) }.sortedBy { it.key }.firstNotNullOfOrNull { (d, ws) ->
            ws.filter { it.status != WorkoutStatus.DONE && it.type.contains("Run", true) && it.seconds >= TravelPlan.LONG_MIN * 60 }
                .maxByOrNull { it.seconds }?.let { d to it.seconds / 60 }
        }

    /** "SubT 18 / 30 min this week". */
    fun subtText(done: Int, planned: Int) = "SubT $done / $planned min this week"
}

/** Words of the Where card and the trip timeline. Pure. */
object FocusText {
    /** "Turn at 2.9 mi (4.7 km)", "Loop 3.1 mi (5.0 km)", or null when the distance isn't known. */
    fun turn(outM: Double?, kindWord: String, reps: Int = 1): String? = outM?.takeIf { it > 0 }?.let { if (reps > 1) (if (kindWord == "loop") "$reps laps of ${RGeo.miKm(it)}" else "$reps × out & back, turn at ${RGeo.miKm(it)}") else if (kindWord == "loop") "Loop ${RGeo.miKm(it)}" else "Turn at ${RGeo.miKm(it)}" }

    /** Tag colour: shade green, water blue, lit amber, else dim. */
    fun tagTone(t: String): Int {
        val l = t.lowercase()
        return when {
            l.startsWith("shade") -> GymColors.GOOD
            listOf("creek", "river", "lake", "water", "bay", "canal", "pond", "shore", "beach").any { l.contains(it) } -> RouteColors.WATER
            l.contains("lit") -> GymColors.WARN
            else -> GymColors.DIM
        }
    }

    /** "Mar 3–5", "6–9" (the month only on the first stop and when it changes). */
    fun dates(from: LocalDate, to: LocalDate, prev: LocalDate?): String {
        val mon = if (prev == null || prev.month != from.month) from.month.getDisplayName(TextStyle.SHORT, Locale.US) + " " else ""
        return mon + if (from == to) "${from.dayOfMonth}" else "${from.dayOfMonth}–${to.dayOfMonth}"
    }

    /** Where today sits on the timeline: 0 = the first stop's dot, n − 1 = the last; between dots by the days of that stop. */
    fun progress(stops: List<Pair<LocalDate, LocalDate>>, today: LocalDate): Double {
        val n = stops.size
        if (n <= 1) return 0.0
        if (today.isBefore(stops.first().first)) return 0.0
        if (today.isAfter(stops.last().second)) return (n - 1).toDouble()
        val i = stops.indexOfLast { !it.first.isAfter(today) }.coerceAtLeast(0)
        if (i >= n - 1) return (n - 1).toDouble()
        val span = ChronoUnit.DAYS.between(stops[i].first, stops[i + 1].first).coerceAtLeast(1)
        val done = ChronoUnit.DAYS.between(stops[i].first, today)
        return (i + done.toDouble() / span).coerceIn(i.toDouble(), (i + 1).toDouble())
    }

    /** Spans [from, to) of the hours (06–18, the route's shade by start hour in %, −1 unknown) shaded at least [min] %. */
    fun shadeSpans(byHour: List<Int>, min: Int = 60): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        byHour.forEachIndexed { i, v ->
            if (v < min) return@forEachIndexed
            val h = 6 + i
            if (out.isNotEmpty() && out.last().second == h) out[out.size - 1] = out.last().first to h + 1 else out += h to h + 1
        }
        return out
    }

    /** "06:00–10:00, 16:00–17:00". */
    fun shadeText(spans: List<Pair<Int, Int>>): String = spans.joinToString(", ") { "${RGeo.hhmm(it.first * 60)}–${RGeo.hhmm(it.second * 60)}" }

    /** Whether the route's tags say it is lit ("lit", not "partly lit" or "unlit"). */
    fun lit(tags: String): Boolean = tags.split(" · ").any { it.trim().equals("lit", ignoreCase = true) }

    /**
     * The Where card's tip: "☀ Shaded until 10:00 · best start 16:30 · lit after dark", from the top route's shade by hour and the run
     * window's best start; only the parts that are known (no shade part at night); null when none is.
     */
    fun tip(byHour: List<Int>, night: Boolean, bestStartMin: Int?, lit: Boolean, start: String? = null): String? {
        val known = (6..18).mapNotNull { h -> byHour.getOrNull(h - 6)?.takeIf { it >= 0 }?.let { h to it / 100.0 } }.toMap()
        val shade = if (night || known.isEmpty()) null else RouteFinder.shadeSpan(known)?.replaceFirstChar { it.uppercase() }
        val parts = listOfNotNull(shade, start ?: bestStartMin?.let { "best start ${RGeo.hhmm(it)}" }, if (lit) "lit after dark" else null)
        return if (parts.isEmpty()) null else "☀ " + parts.joinToString(" · ")
    }

    /** "best start 10:00 for weather (☁️ 90%, UV 0.4)" from [bestLine] (RwText); without a best stretch, "run window opens 10:00". Shade is the route's; this is the weather's. */
    fun bestStart(at: String, bestLine: String?): String =
        if (bestLine == null) "run window opens $at" else "best start $at for weather" + bestLine.substringAfter(" · ", "").let { if (it.isEmpty()) "" else " ($it)" }

    /** From the old shade tip, the other pick that stays shaded ("Oak Park stays shaded until 12:00"), or null. */
    fun altTip(tip: String?): String? = tip?.substringAfter("; ", "")?.removeSuffix(".")?.ifBlank { null }

    /** Where the way to a route is measured from; null when only the town is known ([centreLine] says so). */
    fun fromWord(source: Stay.Source?, kind: Travel.Kind?): String? = when {
        source == null -> null
        source == Stay.Source.LIVE -> "from where you are"
        kind == Travel.Kind.HOTEL -> "from your hotel"
        else -> "from your stay"
    }

    /** [inNote]: the trip note has an address for this stop (you may have chosen the city centre, or it is still being looked up). */
    fun centreLine(inNote: Boolean, notFound: Boolean): String = "from the city centre" + when {
        notFound -> ": the address in your trip note wasn't found, trying again"
        !inNote -> ": your trip note has no address here yet"
        else -> ""
    }

    /** The hero's Where line: "📍 Creek Path · walk 8 min · 80% shaded at 16:30". */
    /** [parts] joined with " · ", without words that are in [shown] (the name above it) or came earlier: "From the door" is said once. */
    fun rest(shown: String?, vararg parts: String?): String {
        val seen = shown.orEmpty().split(" · ").map { it.trim().lowercase() }.toMutableSet()
        val out = ArrayList<String>()
        for ((n, p) in parts.withIndex()) for (x in p.orEmpty().split(" · ").map { it.trim() }) if (x.isNotEmpty() && seen.add(x.lowercase())) out += if (n == 0 && shown == null) x else x.lowercase()
        return out.joinToString(" · ")
    }

    fun whereLine(name: String, access: String, shadePct: Int?, startMin: Int, night: Boolean, from: String? = null): String =
        "📍 " + listOfNotNull(rest(null, name, if (from == null || access.isBlank() || access.startsWith("From ")) access else "$access $from"), shadePct?.takeIf { !night }?.let { "$it% shaded at ${RGeo.hhmm(startMin)}" }).joinToString(" · ")
}

/** The hero's today rows: one per session, its best window or status, and "to do ›" / "done ✓". Pure. */
object FocusToday {
    enum class Tone { GOOD, BLUE, DIM }

    /** [sub] goes under the name (the session's time and load when the middle shows its window). */
    data class Row(val name: String, val sub: String?, val mid: String?, val tone: Tone, val right: String, val done: Boolean, val tappable: Boolean)

    fun isRun(w: Workout) = w.type.contains("Run", true)

    /** The sessions the hero lists: runs, gym and rides; all of today's when there are none of those. */
    fun shown(todays: List<Workout>, isGym: (Workout) -> Boolean): List<Workout> =
        todays.filter { isRun(it) || isGym(it) || it.type.contains("Ride", true) }.ifEmpty { todays }

    /**
     * The first run still to do carries "[win] best" (green), the second [second] (blue); other sessions show their time and load. Right:
     * "done ✓", or "to do ›" ("to do" when there is nothing to open).
     */
    fun rows(ws: List<Workout>, win: String?, second: String?, meta: (Workout) -> String, tappable: (Workout) -> Boolean): List<Row> {
        var pendingRuns = 0
        return ws.map { w ->
            val done = w.status == WorkoutStatus.DONE
            val m = meta(w).ifBlank { null }
            var mid: String? = null
            var tone = Tone.DIM
            if (!done && isRun(w)) {
                val n = pendingRuns++
                if (n == 0 && win != null) { mid = "$win best"; tone = Tone.GOOD }
                if (n == 1 && second != null) { mid = second; tone = Tone.BLUE }
            }
            val t = tappable(w)
            Row(w.name, if (mid != null) m else null, mid ?: m, tone, if (done) "done ✓" else if (t) "to do ›" else "to do", done, t)
        }
    }

    /** The latest done run, gym session or ride before [today] (null: none in [items]). */
    fun last(items: List<Workout>, today: String, isGym: (Workout) -> Boolean): Workout? =
        items.filter { it.status == WorkoutStatus.DONE && it.date < today && (isRun(it) || isGym(it) || it.type.contains("Ride", true)) }
            .maxByOrNull { it.date + "T" + (it.startLocal?.takeIf { s -> s.startsWith(it.date) }?.drop(11) ?: "") }

    /** "Yesterday", else "Thu 24". */
    fun dayWord(date: LocalDate, today: LocalDate) = if (date == today.minusDays(1)) "Yesterday" else Gym.dayLabel(date)

    /** "Nothing planned today · 16:30–18:00 best". */
    fun nothing(win: String?) = "Nothing planned today" + (win?.let { " · $it best" } ?: "")
}

/** The hero on a move day: the same data as the move-day card and widget F, as words. Pure. */
object MoveHero {
    /** "6h", "1h40". */
    fun hours(min: Int) = if (min >= 60 && min % 60 == 0) "${min / 60}h" else Fmt.dur(min)

    /** "🚗 drive ~6h · 10:00–16:00 · Town B ☀ 66°F (19°C)" (✈ flight; the parts that are known). */
    fun travelLine(flight: Boolean, depart: String?, arrive: String?, destCity: String, wx: String?): String {
        val dm = Travel.minuteOf(depart); val am = Travel.minuteOf(arrive)
        val len = if (dm != null && am != null && am > dm) "~" + hours(am - dm) else null
        val how = (if (flight) "✈ flight" else "🚗 drive") + (len?.let { " $it" } ?: "")
        val times = listOfNotNull(depart, arrive).joinToString("–").ifBlank { null }
        return listOfNotNull(how, times, wx?.let { "$destCity $it" }).joinToString(" · ")
    }

    /** The widgets' run label: the name, with its duration when the name has no number. */
    fun runLabel(name: String, minutes: Int): String = if (Regex("\\d").containsMatchIn(name)) name else "$name · ${Fmt.dur(minutes)}"

    /** The first window (start, end in minutes of the day) that starts before [leaveMin], cut at it. */
    fun before(wins: List<Pair<Int, Int>>, leaveMin: Int): Pair<Int, Int>? =
        wins.firstOrNull { it.first < leaveMin }?.let { it.first to minOf(it.second, leaveMin) }

    /** The panel's first line, and whether it is green. */
    fun leave(done: Boolean, rest: Boolean, run: String, before: Pair<Int, Int>?): Pair<String, Boolean> = when {
        done -> "✓ $run done — now the steps" to true
        rest -> "Rest day: travel easy, keep moving" to true
        before != null -> "Run before you leave ${RGeo.hhmm(before.first)}–${RGeo.hhmm(before.second)}" to true
        else -> "No window before you leave" to false
    }

    /** "🏃 60m Easy · Creek Path · run in 8 min". */
    fun runLine(run: String, pick: String?, access: String?) =
        "🏃 " + listOfNotNull(run, FocusText.rest(null, pick, access).ifEmpty { null }).joinToString(" · ")

    /** "Backup: Town B 17:00–20:00 Creek Path (shaded 80% at 17:00) · treadmill any time", or just the treadmill. */
    fun backup(destCity: String, range: String?, pick: String?, shade17: Int?): String {
        val at = listOfNotNull(range, pick?.let { p -> p + (shade17?.let { " (shaded $it% at 17:00)" } ?: "") })
        return if (at.isEmpty()) "Backup: treadmill any time" else "Backup: $destCity ${at.joinToString(" ")} · treadmill any time"
    }

    /** "Move a lot: 6.1k / 20k · ~1.6k/hour · walk at each stop", or "… ✓ 20k — a real move day". */
    fun steps(st: Int, target: Int, nowMin: Int): String =
        if (st >= target) "Move a lot: ${PlanCalc.kSteps(st)} ✓ ${PlanCalc.kTarget(target)} — a real move day"
        else listOfNotNull("Move a lot: ${PlanCalc.kSteps(st)} / ${PlanCalc.kTarget(target)}",
            PlanCalc.stepsPerHour(st, target, nowMin)?.let { "~${PlanCalc.kSteps(it)}/hour" }, "walk at each stop").joinToString(" · ")
}

/** The Focus home's views: the hero (sky, the stop, today's sessions or the move day, mini rings, the trip drop-down) and the rings card. */
object TravelHome {
    private const val BLUE = 0xFF4EA1FF.toInt()
    private const val PANEL_TEXT = 0xFFE9EDF3.toInt()

    /** The This week card, so the hero's mini rings can scroll to it. */
    const val WEEK_TAG = "focus_week"

    /** Whether the trip timeline under the pill is open (kept while the app runs). */
    @Volatile var tripOpen = false

    fun toneColor(t: FocusRings.Tone) = when (t) { FocusRings.Tone.GOOD -> GymColors.GOOD; FocusRings.Tone.WARN -> GymColors.WARN; FocusRings.Tone.BLUE -> RouteColors.WATER; FocusRings.Tone.BAD -> GymColors.BAD; FocusRings.Tone.MORE -> 0xFFB58CFF.toInt() }

    const val LOAD_NOTE = "Floor: half of this week's normal planned load (from before travel changed it), enough to hold Fitness while away. " +
        "Normal: that full plan. Projection: done so far plus what's still planned this week. Loads from intervals.icu."
    const val LONG_NOTE = "While travelling, a run of 90 min or more every 5–7 days keeps the base. Easy, capped at 2h20."

    // ---------------------------------------------------------------- hero

    /**
     * The hero: the pill (✈ Day N of M · kind ▾, opens the trip timeline inside the hero), the city you are in now, its weather (on a move
     * day also the drive and the destination's weather), sunrise / sunset, mini rings (tap: This week) and Focus ✓; at the bottom a dark
     * panel with today's sessions, Where, Today's plan › and Heatmap ›, or the move day. Tap the sky: Trip & changes.
     */
    fun hero(a: Activity, col: LinearLayout, info: TravelPhases.Info, stop: Travel.Stop?, previewing: Boolean,
             c: TravelPlan.Ctx?, lands: Double?, onChange: () -> Unit) {
        val ui = GymUi(a)
        val now = System.currentTimeMillis()
        val today = LocalDate.now()
        val trip = runCatching { TravelStore.trip(a) }.getOrNull()
        // a move day of the real trip: the town you're in, and the next one until you leave; never in the preview of another stop
        val town = if (previewing) null else runCatching { TravelStore.town(a) }.onFailure { DebugLog.error("travel focus: town now", it) }.getOrNull()
        val leg = town?.leg
        val move = if (leg != null && !town.left) leg.to else null
        val origin = if (move != null) leg?.from else null
        val staying = trip?.staying(today) == true
        if (leg != null) runCatching { TravelStore.followTown(a, onChange) }.onFailure { DebugLog.error("travel focus: town switch", it) }
        val zone = runCatching { ZoneId.of(stop?.zone ?: ZoneId.systemDefault().id) }.getOrDefault(ZoneId.systemDefault())
        val la = stop?.lat; val lo = stop?.lon
        val rs = if (la != null && lo != null) runCatching { SolarPos.riseSet(today.atStartOfDay(zone).toInstant().toEpochMilli(), la, lo) }.getOrNull() else null
        // the stop's weather, compact, as a map app shows it next to a place (also in the preview)
        fun weatherAt(s: Travel.Stop?): StopWeather.Now? = runCatching {
            val sl = s?.lat; val so = s?.lon
            if (sl != null && so != null) StopWeather.cached(a, sl, so).also { if (it == null) StopWeather.fetchAsync(a, sl, so, onChange) } else null
        }.onFailure { DebugLog.error("travel focus: stop weather", it) }.getOrNull()
        val wx = weatherAt(stop?.let { st -> runCatching { TravelStore.placed(a, st, today) }.getOrDefault(st) })   // at your exact stay when set
        val phase = TravelSky.phase(now, rs?.first, rs?.second, Instant.ofEpochMilli(now).atZone(zone).hour)
        val h = HeroView(a, phase, TravelSky.grey(wx?.icon), TravelSky.arcFrac(now, rs?.first, rs?.second))
        h.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14))

        val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        val left = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }

        // the pill: ✈ Day N of M · kind ▾ (opens the trip timeline below it)
        val tripBox = trip?.let { t -> runCatching { tripBox(a, t) }.onFailure { DebugLog.error("travel focus: trip timeline", it) }.getOrNull() }
        val pillBase = "✈ " + listOfNotNull(
            if (previewing) "PREVIEW" else null,
            info.takeIf { it.day > 0 && it.length > 0 }?.let { "Day ${it.day} of ${it.length}" },
            if (move != null) "move day" else stop?.kind?.let { "${it.icon} ${it.label}" },
        ).joinToString(" · ").ifEmpty { "Travel" }
        fun pillText() = pillBase + if (tripBox == null) "" else if (tripOpen) " ▴" else " ▾"
        val pill = TextView(a).apply {
            text = pillText(); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setTextColor(0xFFFFB06A.toInt()); maxLines = 1
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = GradientDrawable().apply { cornerRadius = ui.dp(14).toFloat(); setColor(0xD90B0E13.toInt()) }
            setPadding(ui.dp(11), ui.dp(5), ui.dp(11), ui.dp(5))
            contentDescription = "Trip timeline"
        }
        pill.setOnClickListener {
            if (tripBox == null) a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_TRIP))
            else { tripOpen = !tripOpen; tripBox.visibility = if (tripOpen) View.VISIBLE else View.GONE; pill.text = pillText() }
        }
        left.addView(pill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val (city, region) = stop?.let { Travel.splitCity(it.city) } ?: ((if (move != null) "Home" else "On the road") to null)
        val title = if (stop == null && move == null) "📍 $city" else city
        heroText(a, left, title, 30f, 0xFFFFFFFF.toInt(), bold = true, top = ui.dp(8)).apply {
            maxLines = 2
            setAutoSizeTextTypeUniformWithConfiguration(18, 30, 1, TypedValue.COMPLEX_UNIT_SP)
        }
        if (wx != null) heroText(a, left, StopWeather.line(wx), 14.5f, 0xFFFFFFFF.toInt(), bold = true, top = ui.dp(2))
        if (move != null) {
            val dwx = if (move === stop) wx else weatherAt(move)
            val short = dwx?.let { n -> n.icon + (n.tempC?.let { " " + PlanCalc.temp(it) } ?: "") }
            heroText(a, left, MoveHero.travelLine(move.kind == Travel.Kind.FLIGHT, move.depart, move.arrive, Travel.splitCity(move.city).first, short),
                13.5f, 0xFFFFFFFF.toInt(), top = ui.dp(2))
        }
        val fmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        val sun = listOfNotNull(
            rs?.let { "sunrise " + Instant.ofEpochMilli(it.first).atZone(zone).format(fmt) + " · sunset " + Instant.ofEpochMilli(it.second).atZone(zone).format(fmt) },
            TravelStore.zoneLabel(stop), region,
            stop?.takeIf { move == null }?.let { s -> "until ${s.to.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)} ${s.to.dayOfMonth}" },
        )
        heroText(a, left, sun.joinToString(" · "), 12.5f, 0xE6FFFFFF.toInt(), top = ui.dp(3))
        if (stop != null && !stop.located) heroText(a, left, "place not found: run windows stay at home", 12.5f, GymColors.WARN, top = ui.dp(2))
        top.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        // top right: mini rings (tap: This week)
        val right = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END; setPadding(ui.dp(6), 0, 0, 0) }
        runCatching { miniRings(a, right, c, lands, today) }.onFailure { DebugLog.error("travel focus: mini rings", it) }
        if (right.childCount > 0) top.addView(right, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        h.addView(top)

        // the trip timeline, dropped down from the pill
        if (tripBox != null) {
            tripBox.visibility = if (tripOpen) View.VISIBLE else View.GONE
            h.addView(tripBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(10) })
        }
        h.addView(View(a), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(HeroView.SPACER_DP)))

        // the dark panel: today, or the move day
        val panel = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; isClickable = true
            background = GradientDrawable().apply { cornerRadius = ui.dp(14).toFloat(); setColor(0xF0121620.toInt()) }
            setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
        }
        if (town != null) runCatching { townLine(a, panel, town, staying, onChange) }.onFailure { DebugLog.error("travel focus: town line", it) }
        runCatching {
            if (move != null) movePanel(a, panel, move, origin, onChange)
            else { todayPanel(a, panel, onChange); if (leg != null) moveSteps(a, panel) }
        }
            .onFailure { DebugLog.error("travel focus: hero panel", it); panel.visibility = View.GONE }
        h.bar = panel
        h.addView(panel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        h.setOnClickListener { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_TRIP)) }
        col.addView(h, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(10) })
    }

    private fun heroText(a: Activity, parent: LinearLayout, t: String, sp: Float, color: Int, bold: Boolean = false, top: Int = 0) = TextView(a).apply {
        text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setShadowLayer(6f, 0f, 1f, 0x80000000.toInt())
        setPadding(0, top, 0, 0)
        parent.addView(this)
    }

    private fun panelText(a: Activity, panel: LinearLayout, t: CharSequence, sp: Float, color: Int, bold: Boolean = false, topDp: Int = 0): TextView = TextView(a).apply {
        text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(0, (topDp * resources.displayMetrics.density).roundToInt(), 0, 0)
        panel.addView(this)
    }

    /** Steps, week load and the long run as small rings with tiny labels; tap: scroll to This week. False when none is known. */
    private fun miniRings(a: Activity, parent: LinearLayout, c: TravelPlan.Ctx?, lands: Double?, today: LocalDate): Boolean {
        val ui = GymUi(a)
        val items = ArrayList<Pair<FocusRings.Ring, String>>()
        StepsStore.view(a)?.let { v -> items += NonRunUi.ring(a, v) to "steps" }
        if (c != null && lands != null) {
            items += FocusRings.load(c.weekDone, lands, c.floor, c.weekPlan, c.duePlan) to "load"
            val nx = FocusRings.nextLong(c.planned, today)
            items += FocusRings.long(c.daysSinceLong, nx?.first, nx?.second, today) to "long"
        }
        if (items.isEmpty()) return false
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            contentDescription = "This week: " + items.joinToString(", ") { "${it.second} ${it.first.big}" }
            setOnClickListener { scrollToWeek(this) }
        }
        for ((r, label) in items) {
            val cl = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(ui.dp(3), 0, ui.dp(3), 0) }
            cl.addView(RingView(a, r.frac, toneColor(r.tone), r.big, "", mini = true, outer = r.outer?.let { it to toneColor(r.outerTone) }, mark = r.mark), LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)))
            cl.addView(TextView(a).apply {
                text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f); setTextColor(0xE6FFFFFF.toInt()); gravity = Gravity.CENTER
                setShadowLayer(4f, 0f, 1f, 0x99000000.toInt())
            })
            row.addView(cl)
        }
        parent.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.END })
        return true
    }

    /** Scrolls the page holding [from] to the This week card. */
    private fun scrollToWeek(from: View) {
        var p: android.view.ViewParent? = from.parent
        while (p != null && p !is ScrollView) p = p.parent
        val sv = p as? ScrollView ?: return
        val target = sv.findViewWithTag<View>(WEEK_TAG) ?: return
        var y = 0
        var v: View = target
        while (v !== sv) { y += v.top; v = v.parent as? View ?: return }
        sv.smoothScrollTo(0, (y - (8 * from.resources.displayMetrics.density).roundToInt()).coerceAtLeast(0))
    }

    /** The trip inside the hero: "TRIP · tap a stop for its routes", Plan ahead ›, the stops on a line with today marked. */
    private fun tripBox(a: Activity, trip: Travel.Trip): LinearLayout? {
        val stops = trip.stops.sortedBy { it.from }
        if (stops.isEmpty()) return null
        val ui = GymUi(a)
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; isClickable = true
            background = GradientDrawable().apply { cornerRadius = ui.dp(14).toFloat(); setColor(0xE61E1A16.toInt()) }
            setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
        }
        val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(a).apply { text = "TRIP · tap a stop for its routes"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); letterSpacing = 0.04f; setTextColor(GymColors.DIM) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(a).apply {
            text = "Plan ahead ›"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setTextColor(GymColors.LINK); setPadding(ui.dp(8), ui.dp(2), 0, ui.dp(2))
            setOnClickListener { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_PLAN)) }
        })
        box.addView(head)
        val today = LocalDate.now()
        val prevStop = if (PreviewStore.active(a)) runCatching { PreviewStore.stop(a) }.getOrNull() else null
        val pi = prevStop?.let { p -> stops.indexOfFirst { it.from == p.from && it.city == p.city } }?.takeIf { it >= 0 }
        val prog = pi?.toDouble() ?: FocusText.progress(stops.map { it.from to it.to }, today)
        val labels = stops.mapIndexed { i, s -> Travel.splitCity(s.city).first to FocusText.dates(s.from, s.to, stops.getOrNull(i - 1)?.to) }
        ui.addView(box, TimelineView(a, labels, prog) { i ->
            val s = stops[i]
            RouteUi.open(a, if (s.located) RouteStore.stopKey(s) else null)
        }, ui.dp(64), 12)
        return box
    }

    // ---------------------------------------------------------------- the panel

    /** Opens a session: its detail when done, its details sheet when planned, else (a run) today's run window. */
    private fun openSession(a: Activity, w: Workout, onChange: () -> Unit) {
        when {
            w.activityId != null -> GymRoute.open(a, w)
            DayRemove.removable(w) -> SessionSheet.show(a, w) { onChange() }
            FocusToday.isRun(w) -> RunWindowActivity.open(a, LocalDate.now())
        }
    }

    private fun sessionRow(a: Activity, panel: LinearLayout, r: FocusToday.Row, icon: CharSequence, topDp: Int, tap: () -> Unit) {
        val ui = GymUi(a)
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(topDp), 0, 0); setOnClickListener { tap() } }
        val l = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        l.addView(TextView(a).apply {
            text = android.text.SpannableStringBuilder(icon).append(r.name); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f); setTextColor(PANEL_TEXT); maxLines = 2
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        r.sub?.let { s -> l.addView(TextView(a).apply { text = s; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); setTextColor(GymColors.DIM) }) }
        row.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.mid?.let { m ->
            row.addView(TextView(a).apply {
                text = m; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); gravity = Gravity.END; setPadding(ui.dp(8), 0, 0, 0)
                setTextColor(when (r.tone) { FocusToday.Tone.GOOD -> GymColors.GOOD; FocusToday.Tone.BLUE -> RouteColors.WATER; FocusToday.Tone.DIM -> GymColors.DIM })
                if (r.tone == FocusToday.Tone.GOOD) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
        }
        if (r.right.isNotEmpty()) row.addView(TextView(a).apply {
            text = r.right; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setPadding(ui.dp(12), 0, 0, 0)
            setTextColor(if (r.done) GymColors.GOOD else GymColors.DIM)
        })
        panel.addView(row)
    }

    /** Today: one row per session (its best window or status, to do › / done ✓), the Where line, Today's plan › and Heatmap ›. */
    private fun todayPanel(a: Activity, panel: LinearLayout, onChange: () -> Unit) {
        val today = LocalDate.now()
        val zone = ZoneId.systemDefault()
        val todays = Prefs.snapshot(a)?.workouts.orEmpty()
        val shown = FocusToday.shown(todays) { GymPlan.isGym(it) }
        val plan = runCatching { RunWindows.plans(a, today, 1, travelHours = true).getOrNull(0) }.getOrNull()
        val win = plan?.window?.let { Weather.range(it, zone) }
        val second = plan?.takeIf { it.second != null }?.secondWindow?.let { Weather.range(it, zone) }
        val rows = FocusToday.rows(shown, win, second, { WidgetRenderer.meta(it) + ExpDistUi.suffix(a, it) }) { it.activityId != null || DayRemove.removable(it) }
        if (rows.isEmpty()) panelText(a, panel, FocusToday.nothing(win), 15.5f, GymColors.DIM, bold = true).setOnClickListener { RunWindowActivity.open(a, today) }
        rows.forEachIndexed { i, r ->
            val w = shown[i]
            sessionRow(a, panel, r, if (GymPlan.isGym(w)) "🏋 " else "", if (i == 0) 0 else 8) { openSession(a, w, onChange) }
        }
        // "📍 Creek Path · walk 8 min · 80% shaded at 16:30": the top route near the stay for today's run
        if (shown.any { FocusToday.isRun(it) && it.status != WorkoutStatus.DONE })
            runCatching { RouteUi.heroWhere(a, onChange) }.onFailure { DebugLog.error("travel focus: where line", it) }.getOrNull()?.let { w ->
                panelText(a, panel, w.text, 13f, 0xFFC9D0DC.toInt(), topDp = 10).setOnClickListener { RouteUi.open(a, w.key) }
                w.warn?.let { l -> panelText(a, panel, l, 12.5f, GymColors.WARN, topDp = 2).setOnClickListener { RouteUi.open(a, w.key) } }
            }
        pastWorkouts(a, panel, today, onChange)
        links(a, panel, null)
    }

    /** Under a thin line: the last workout before today (tap: its page) and "Earlier workouts ›" (the Week list, newest first). */
    private fun pastWorkouts(a: Activity, panel: LinearLayout, today: LocalDate, onChange: () -> Unit) {
        val ui = GymUi(a)
        val s = Prefs.snapshot(a)
        fun earlier() = a.startActivity(Intent(a, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "WEEK").putExtra(MainActivity.EXTRA_SCROLL, MainActivity.SCROLL_LIST)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        // early in the week the last one can be in the week before: the runs kept for the charts have it
        val w = FocusToday.last(s?.week.orEmpty(), today.toString()) { GymPlan.isGym(it) } ?: FocusToday.last(s?.runs.orEmpty().map { Workout(it.name, "Run", it.seconds, 0, it.distanceM ?: 0.0, WorkoutStatus.DONE, it.date) }, today.toString()) { false }
        panel.addView(View(a).apply { setBackgroundColor(0xFF2C3040.toInt()) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(1)).apply { topMargin = ui.dp(12); bottomMargin = ui.dp(2) })
        if (w != null) {
            val r = FocusToday.rows(listOf(w), null, null, { WidgetRenderer.meta(it) }) { it.activityId != null }.single()
            val day = runCatching { FocusToday.dayWord(LocalDate.parse(w.date), today) }.getOrDefault(w.date)
            val lead = android.text.SpannableStringBuilder("$day  ")
            lead.setSpan(android.text.style.ForegroundColorSpan(GymColors.DIM), 0, lead.length, 33)
            lead.setSpan(android.text.style.RelativeSizeSpan(0.82f), 0, lead.length, 33)
            sessionRow(a, panel, r.copy(right = if (w.activityId != null) "✓ ›" else "✓"), lead, 8) { if (w.activityId != null) openSession(a, w, onChange) else earlier() }
        }
        panelText(a, panel, "Earlier workouts ›", 13.5f, GymColors.LINK, topDp = 10).setOnClickListener { earlier() }
    }

    /**
     * A move day: run before you leave (green), the run with its route at the origin, the backup at the destination and the treadmill
     * (amber), move a lot with a steps bar; other sessions; links. The same data as the move-day card and widget F.
     */
    /** Move a lot: steps against 20k, per hour to 21:00, a bar. */
    private fun moveSteps(a: Activity, panel: LinearLayout) {
        if (StepsStore.view(a) == null) return
        val st = StepsStore.targetToday(a) ?: 0   // travel: non-running steps unless "Count running steps today"
        val met = st >= Steps.TRAVEL_LINE
        val nowMin = LocalTime.now().let { it.hour * 60 + it.minute }
        panelText(a, panel, MoveHero.steps(st, Steps.TRAVEL_LINE, nowMin), 13.5f, if (met) GymColors.GOOD else RouteColors.WATER, topDp = 10)
        GymUi(a).addView(panel, TravelUi.ProgressView(a, st / Steps.TRAVEL_LINE.toDouble(), if (met) GymColors.GOOD else RouteColors.WATER), GymUi(a).dp(7), 6)
    }

    /**
     * On a move day, the panel's first lines: "Leaving at 12:00 for Town B" with "See Town B now ›", or "You left Town A at 12:00" with
     * "Still in Town A? ›". An open screen switches by itself at that time.
     */
    private fun townLine(a: Activity, panel: LinearLayout, t: Travel.Town, staying: Boolean, onChange: () -> Unit) {
        val (line, link) = TownSwitch.words(t, staying) ?: return
        val ui = GymUi(a)
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        ui.text(box, line, 15f, GymColors.TEXT, bold = true)
        if (link != null) ui.text(box, link, 14f, GymColors.LINK).apply {
            setPadding(0, ui.dp(6), ui.dp(16), ui.dp(12))
            setOnClickListener { if (t.left) TravelStore.stillHere(a) else TravelStore.leaveNow(a); onChange() }
        } else box.setPadding(0, 0, 0, ui.dp(10))
        val wait = if (t.left || staying) null else TownSwitch.next(a)?.let { it - System.currentTimeMillis() }?.takeIf { it in 0L..24 * 3600_000L }
        if (wait != null) box.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            private val tick = Runnable { onChange() }
            override fun onViewAttachedToWindow(v: View) { v.postDelayed(tick, wait + 1_000L) }
            override fun onViewDetachedFromWindow(v: View) { v.removeCallbacks(tick) }
        })
        panel.addView(box)
    }

    private fun movePanel(a: Activity, panel: LinearLayout, dest: Travel.Stop, origin: Travel.Stop?, onChange: () -> Unit) {
        val today = LocalDate.now()
        val zone = ZoneId.systemDefault()
        val nowSec = System.currentTimeMillis() / 1000
        val nowMin = LocalTime.now().let { it.hour * 60 + it.minute }
        fun dm(sec: Long) = Instant.ofEpochSecond(sec).atZone(zone).toLocalTime().let { it.hour * 60 + it.minute }
        val week = runCatching { RunWindows.weekRuns(a) }.getOrDefault(emptyList())
        val run = Weather.runOf(week, today.toString())
        val mode = PlanCalc.mode(run.planned, run.done, nowMin)
        val p0 = if (RunWindows.hasLocation(a)) runCatching { RunWindows.plans(a, today, 1).getOrNull(0)?.takeIf { !it.noData } }.getOrNull() else null
        val ahead = p0?.let { RwText.remaining(it, nowSec) }.orEmpty().map { dm(it.start) to dm(it.end) }
        val leaveMin = Travel.minuteOf(dest.depart) ?: Travel.minuteOf(dest.arrive) ?: 12 * 60
        val runText = MoveHero.runLabel(run.name, run.minutes)
        val (head, ok) = MoveHero.leave(mode == PlanCalc.Mode.DONE, mode == PlanCalc.Mode.REST, runText, MoveHero.before(ahead, leaveMin))
        panelText(a, panel, head, 16.5f, if (ok) GymColors.GOOD else GymColors.WARN, bold = true)
        // which place each window is for: "Town A 07:00–09:00 · Town B 17:00–20:00 (local)"
        runCatching { RunWindows.moveLine(a, today) }.getOrNull()?.let { panelText(a, panel, it, 13f, GymColors.DIM, topDp = 4) }
        RunWindows.flightLine(a, today)?.let { panelText(a, panel, it, 13f, 0xFFC9CED8.toInt(), topDp = 4) }

        // the run, with the top route at the origin
        val todays = Prefs.snapshot(a)?.workouts.orEmpty()
        val runW = todays.filter { FocusToday.isRun(it) }.let { rs -> rs.firstOrNull { it.status != WorkoutStatus.DONE } ?: rs.firstOrNull() }
        val oKey = origin?.takeIf { it.located }?.let { RouteStore.stopKey(it) }
        if (run.planned || runW != null) {
            val oSum = oKey?.let { RouteStore.summary(a, it) }
            if (origin != null && oKey != null && oSum == null) RouteUi.refreshAsync(a, RouteInputs.forStop(origin, today), onChange)
            val oPick = oSum?.let { s -> s.picks.firstOrNull { it.name == RouteStore.savedPick(a, s.key) } ?: s.picks.firstOrNull() }
            val done = runW?.status == WorkoutStatus.DONE || run.done
            val tappable = runW != null && (runW.activityId != null || DayRemove.removable(runW))
            val r = FocusToday.Row(MoveHero.runLine(runW?.name ?: run.name, oPick?.name, oPick?.access), runW?.let { WidgetRenderer.meta(it).ifBlank { null } }, null,
                FocusToday.Tone.DIM, if (done) "done ✓" else if (tappable) "to do ›" else "to do", done, tappable)
            sessionRow(a, panel, r, "", 6) { if (runW != null && tappable) openSession(a, runW, onChange) else RouteUi.open(a, oKey) }
        }

        // the backup at the destination after you arrive (its cached forecast and top route), and the treadmill
        val destCity = Travel.splitCity(dest.city).first
        val dKey = if (dest.located) RouteStore.stopKey(dest) else null
        if (mode != PlanCalc.Mode.DONE) {
            val dl = dest.lat; val dn = dest.lon
            val range = if (dl != null && dn != null) runCatching {
                val arr = (Travel.minuteOf(dest.arrive) ?: leaveMin).coerceAtLeast(nowMin)
                val fromSec = Weather.atMinutes(today, arr, zone)
                RunWindows.planAt(a, today, dl, dn, fromSec)?.let { p -> (Weather.ahead(p.windows, fromSec, p.needSec, Weather.fitSec(p.needSec, p.run.minutes)) + Weather.ahead(p.night, fromSec, p.needSec, Weather.fitSec(p.needSec, p.run.minutes))).minByOrNull { it.start } }
            }.getOrNull()?.let { Weather.range(it, zone) } else null
            val dSum = dKey?.let { RouteStore.summary(a, it) }
            if (dKey != null && dSum == null) RouteUi.refreshAsync(a, RouteInputs.forStop(dest, today), onChange)
            val dPick = dSum?.let { s -> s.picks.firstOrNull { it.name == RouteStore.savedPick(a, s.key) } ?: s.picks.firstOrNull() }
            val shade17 = dPick?.byHour?.getOrNull(17 - 6)?.takeIf { it >= 0 }
            panelText(a, panel, MoveHero.backup(destCity, range, dPick?.name, shade17), 13.5f, GymColors.WARN, topDp = 6).setOnClickListener { RouteUi.open(a, dKey) }
        }

        moveSteps(a, panel)

        // other sessions today (gym, a second run): the same rows as a normal day
        val others = FocusToday.shown(todays) { GymPlan.isGym(it) }.filter { it !== runW && (FocusToday.isRun(it) || GymPlan.isGym(it) || it.type.contains("Ride", true)) }
        FocusToday.rows(others, null, null, { WidgetRenderer.meta(it) }) { it.activityId != null || DayRemove.removable(it) }.forEachIndexed { i, r ->
            val w = others[i]
            sessionRow(a, panel, r, if (GymPlan.isGym(w)) "🏋 " else "", 8) { openSession(a, w, onChange) }
        }
        pastWorkouts(a, panel, LocalDate.now(), onChange)
        links(a, panel) { RouteUi.open(a, dKey) }
    }

    /** "Today's plan ›" (opens today's saved plan here, or Plan ahead), "Pick route ›" on a move day, and "Heatmap ›" at the stop. */
    private fun links(a: Activity, panel: LinearLayout, pickRoute: (() -> Unit)?) {
        val ui = GymUi(a)
        val today = LocalDate.now()
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(10), 0, 0) }
        fun link(t: String, onClick: () -> Unit) = TextView(a).apply {
            text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setTextColor(GymColors.LINK); setPadding(0, ui.dp(4), ui.dp(16), ui.dp(4))
            setOnClickListener { onClick() }
        }
        val saved = TravelWrites.savedPlan(a).firstOrNull { it.date == today }?.takeIf { it.picks.isNotEmpty() || it.walkMin > 0 }
        val planBox = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        if (saved != null) for (sec in TravelPlan.Sec.entries) {
            val sl = saved.slots[sec] ?: continue
            val what = sl.pick?.title ?: if (sl.use == TravelPlan.Use.WALK) "${if (sl.hike) "Hike" else "Walk"} ${Fmt.dur(sl.walkMin)}" else continue
            ui.row(planBox, "${sec.label} ${sec.range}", what, PANEL_TEXT)
        }
        row.addView(link("Today's plan ›") {
            if (saved == null) a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_PLAN))
            else planBox.visibility = if (planBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        })
        if (pickRoute != null) row.addView(link("Pick route ›") { pickRoute() })
        row.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        // Strava's running heatmap at the stop (opens in the browser; the stop's place is approximate)
        val stop = runCatching { TravelStore.uiStop(a) }.getOrNull()   // display: the preview's stop while previewing
        val home = if (stop?.located == true) null else runCatching { RwStore.load(a) }.getOrNull()
        val la = stop?.lat ?: home?.lat; val lo = stop?.lon ?: home?.lon
        if (la != null && lo != null && PlanHistory.isOn(a, "w_heat"))
            row.addView(link("Heatmap ›") { runCatching { a.startActivity(WidgetRenderer.browserIntent(a, PlanCalc.heatmapUrl(la, lo))) } }.apply { setPadding(0, ui.dp(4), 0, ui.dp(4)) })
        panel.addView(row)
        if (saved != null) panel.addView(planBox)
    }

    // ---------------------------------------------------------------- rings

    fun rings(a: Activity, col: LinearLayout, c: TravelPlan.Ctx?, lands: Double?, onChange: () -> Unit) {
        val ui = GymUi(a)
        val today = LocalDate.now()
        val v = StepsStore.view(a)
        if (c == null && v == null) return
        val card = ui.card(col)
        card.tag = WEEK_TAG
        ui.label(card, "This week", "Week load — outer ring: the full week. Purple = on track to exceed the plan (by more than 5%), green = on track for the full plan, amber = behind it. Inner ring: the floor. Blue = on track for it, red = you won't reach it with what is still planned. The white mark on the outer ring is where the floor is. $LOAD_NOTE\n\nLong run — $LONG_NOTE\n\nSteps — travel target 20,000 a day, non-running steps only (unless you switch on \"Count running steps today\"); the week average is over the days with a count.\n\nTap a ring for more.")
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(10), 0, 0) }
        fun column(r: FocusRings.Ring, label: String, onTap: () -> Unit) {
            val cl = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(ui.dp(2), 0, ui.dp(2), 0); setOnClickListener { onTap() } }
            cl.addView(RingView(a, r.frac, toneColor(r.tone), r.big, r.small, outer = r.outer?.let { it to toneColor(r.outerTone) }, mark = r.mark), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(88)))
            cl.addView(TextView(a).apply { text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setTextColor(GymColors.TEXT); gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setPadding(0, ui.dp(6), 0, 0) })
            if (r.sub.isNotEmpty()) cl.addView(TextView(a).apply {
                text = r.sub; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); gravity = Gravity.CENTER; maxLines = 3
                setTextColor(if (r.action) GymColors.LINK else if (r.tone == FocusRings.Tone.BAD) GymColors.BAD else if (r.tone == FocusRings.Tone.WARN || r.outerTone == FocusRings.Tone.WARN) GymColors.WARN else GymColors.DIM)
            })
            row.addView(cl, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        if (v != null) column(NonRunUi.ring(a, v), "Steps") { openSteps(a) }
        if (c != null && lands != null) {
            column(FocusRings.load(c.weekDone, lands, c.floor, c.weekPlan, c.duePlan), "Week load") { loadDetail(a, c, lands) }
            val nx = FocusRings.nextLong(c.planned, today)
            val lr = FocusRings.long(c.daysSinceLong, nx?.first, nx?.second, today)
            column(lr, "Long run") { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_PLAN)) }
            card.addView(row)
            if (lr.action) {
                val since = c.daysSinceLong
                ui.text(card, (if (since == null) "No run of 90 min+ lately" else "No run of 90 min+ for ${FocusRings.daysWithout(since)} full days, last ${FocusRings.lastDay(since, today)}") +
                    " · fit an easy 1h30 (at most 2h20) into a free part of a day.", 12.5f, GymColors.WARN, top = 8)
            }
            // SubT minutes: a slim bar
            val sr = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(12), 0, 0) }
            val subtCol = if (c.subtPlanned == 0 || c.subtDone >= c.subtPlanned) GymColors.GOOD else GymColors.TEXT
            sr.addView(TextView(a).apply { text = FocusRings.subtText(c.subtDone, c.subtPlanned); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setTextColor(subtCol) })
            card.addView(sr)
            ui.addView(card, TravelUi.ProgressView(a, if (c.subtPlanned == 0) 1.0 else c.subtDone / c.subtPlanned.toDouble(), if (subtCol == GymColors.GOOD) GymColors.GOOD else BLUE), ui.dp(6), 6)
            ui.text(card, TravelPlan.whereText(c), 12f, GymColors.DIM, top = 8)
            Prefs.snapshot(a)?.let { FitnessBack.of(a, it) }?.let { ui.text(card, FitnessBack.line(it), 12f, GymColors.DIM, top = 4) }
        } else card.addView(row)
        // travel days: "Count running steps today" (the step targets count non-running steps otherwise)
        if (v != null) runCatching { NonRunUi.toggleRow(a, card, onChange, 12) }.onFailure { DebugLog.error("count running steps switch", it) }
    }

    private fun openSteps(a: Activity) = a.startActivity(android.content.Intent(a, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "STREAKS")
        .putExtra(MainActivity.EXTRA_SCROLL, MainActivity.SCROLL_STEPS).addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))

    /** The week-load detail the old card showed: where you are, the bar (done, projected, floor, normal), the projection and the note. */
    private fun loadDetail(a: Activity, c: TravelPlan.Ctx, lands: Double) {
        val ui = GymUi(a)
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0) }
        ui.text(box, TravelPlan.whereText(c), 15f, GymColors.TEXT)
        ui.addView(box, TravelUi.LoadBar(a, c.weekDone, lands, c.floor, c.normalOf(c.thisMonday)), ui.dp(30), 6)
        val col2 = if (lands >= c.floor) GymColors.GOOD else GymColors.WARN
        ui.text(box, "Projected ${lands.toInt()}" + if (lands >= c.floor) " · above the floor ✓" else " · ${(c.floor - lands).roundToInt()} under the floor", 13f, col2, top = 4)
        ui.text(box, LOAD_NOTE, 12.5f, GymColors.DIM, top = 10)
        AlertDialog.Builder(a).setTitle("This week's load").setView(box).setPositiveButton("OK", null).show()
    }
}

/** The hero card: a gradient sky by time of day and weather, layered hills, the sun on its arc (a moon at night). Drawn on Canvas. */
class HeroView(ctx: Context, phase: TravelSky.Phase, grey: Double, private val sunFrac: Double?) : LinearLayout(ctx) {
    companion object { const val SPACER_DP = 88 }

    private val d = resources.displayMetrics.density
    private val sky = TravelSky.colors(phase, grey)
    private val hillCol = TravelSky.hills(phase)
    private val night = phase == TravelSky.Phase.NIGHT
    var bar: View? = null

    private val skyPaint = Paint()
    private val far = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = hillCol[0] }
    private val near = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = hillCol[1] }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.3f * d; color = if (night) 0x40FFFFFF else 0xB3FFFFFF.toInt() }
    private val sunGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFE07A }
    private val sunP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFE07A.toInt() }
    private val moon = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE8E6D8.toInt() }
    private val star = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99FFFFFF.toInt() }
    private val farPath = Path(); private val nearPath = Path()
    private var horizon = 0f

    init {
        orientation = VERTICAL
        setWillNotDraw(false)
        background = GradientDrawable().apply { cornerRadius = 18 * d; setColor(hillCol[1]) }
        clipToOutline = true
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val w = width.toFloat(); val h = height.toFloat()
        val barTop = bar?.takeIf { it.visibility == View.VISIBLE }?.top?.toFloat() ?: (h - 14 * d)
        val y0 = barTop - 50 * d
        if (y0 == horizon && !changed) return
        horizon = y0
        skyPaint.shader = LinearGradient(0f, 0f, 0f, y0 + 40 * d, sky[0], sky[1], Shader.TileMode.CLAMP)
        farPath.reset()
        farPath.moveTo(0f, y0 + 30 * d); farPath.lineTo(0.22f * w, y0 + 8 * d); farPath.lineTo(0.45f * w, y0 + 34 * d)
        farPath.lineTo(0.66f * w, y0); farPath.lineTo(w, y0 + 24 * d); farPath.lineTo(w, h); farPath.lineTo(0f, h); farPath.close()
        nearPath.reset()
        nearPath.moveTo(0f, y0 + 46 * d); nearPath.lineTo(0.3f * w, y0 + 32 * d); nearPath.lineTo(0.62f * w, y0 + 48 * d)
        nearPath.lineTo(w, y0 + 36 * d); nearPath.lineTo(w, h); nearPath.lineTo(0f, h); nearPath.close()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        c.drawRect(0f, 0f, w, h, skyPaint)
        val r = min(0.16f * w, 60 * d)
        val cx = 0.78f * w; val baseY = horizon + 18 * d
        if (night) {
            for ((fx, fy) in listOf(0.58f to 0.30f, 0.66f to 0.18f, 0.74f to 0.38f, 0.86f to 0.22f, 0.93f to 0.42f, 0.52f to 0.46f))
                c.drawCircle(fx * w, horizon * fy + 40 * d, 1.3f * d, star)
            c.drawCircle(cx + r * 0.45f, baseY - r * 0.85f, 7 * d, moon)
        }
        c.drawArc(RectF(cx - r, baseY - r, cx + r, baseY + r), 180f, 180f, false, arc)
        sunFrac?.let { f ->
            val (x, y) = TravelSky.arcPoint(f, cx.toDouble(), baseY.toDouble(), r.toDouble())
            c.drawCircle(x.toFloat(), y.toFloat(), 16 * d, sunGlow)
            c.drawCircle(x.toFloat(), y.toFloat(), 9 * d, sunP)
        }
        c.drawPath(farPath, far)
        c.drawPath(nearPath, near)
    }
}

/** One ring: a track, the filled part in [color], a big value and a small line in the middle. */
class RingView(ctx: Context, private val frac: Double, private val color: Int, private val big: String, private val small: String,
               private val mini: Boolean = false, /** A second ring around it: how full, its colour. */ private val outer: Pair<Double, Int>? = null, private val mark: Double? = null) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val sw = if (outer != null) (if (mini) 3 * d else 6 * d) else if (mini) 4 * d else 8 * d
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = sw; color = if (mini) 0xCC1A1F2A.toInt() else GymColors.TRACK }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = sw; strokeCap = Paint.Cap.ROUND; this.color = this@RingView.color }
    private val bigP = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = GymColors.TEXT; textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD) }
    private val smallP = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = GymColors.DIM; textAlign = Paint.Align.CENTER }
    private val oval = RectF()

    init { contentDescription = "$big $small" }

    override fun onDraw(c: Canvas) {
        val size = min(width, height).toFloat()
        val cx = width / 2f; val cy = height / 2f
        val out = size / 2 - (if (mini) 3 * d else 6 * d)
        val rad = if (outer == null) out else out - sw - (if (mini) 1.2f * d else 2.5f * d)
        oval.set(cx - rad, cy - rad, cx + rad, cy + rad)
        if (mini) c.drawCircle(cx, cy, rad, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = 0x990B0E13.toInt() })
        if (outer != null) {
            val o = RectF(cx - out, cy - out, cx + out, cy + out)
            if (mini) c.drawCircle(cx, cy, out, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = 0x990B0E13.toInt() })
            c.drawOval(o, track)
            val s = (outer.first.coerceIn(0.0, 1.0) * 360).toFloat()
            if (s > 0) c.drawArc(o, -90f, s, false, Paint(fill).apply { this.color = outer.second })
            if (mark != null) {
                val ang = 2 * PI * mark - PI / 2
                val r0 = out - sw * 0.9f; val r1 = out + sw * 0.9f
                c.drawLine(cx + (r0 * cos(ang)).toFloat(), cy + (r0 * sin(ang)).toFloat(), cx + (r1 * cos(ang)).toFloat(), cy + (r1 * sin(ang)).toFloat(),
                    Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = 0xFFFFFFFF.toInt(); strokeWidth = if (mini) 1.6f * d else 2.5f * d })
            }
        }
        c.drawOval(oval, track)
        val sweep = (frac.coerceIn(0.0, 1.0) * 360).toFloat()
        if (sweep > 0) c.drawArc(oval, -90f, sweep, false, fill)
        val inner = rad * 2 - (if (mini) (if (outer != null) 5 * d else 8 * d) else if (outer != null) 14 * d else 20 * d)
        bigP.textSize = if (mini) 11 * d else if (outer != null) 17 * d else 19 * d
        while (bigP.measureText(big) > inner && bigP.textSize > (if (mini) 7 * d else 11 * d)) bigP.textSize -= 0.5f * d
        smallP.textSize = 10.5f * d
        while (smallP.measureText(small) > inner && smallP.textSize > 8 * d) smallP.textSize -= 0.5f * d
        c.drawText(big, cx, cy + (if (small.isEmpty()) bigP.textSize / 3 else 0f), bigP)
        if (small.isNotEmpty()) c.drawText(small, cx, cy + smallP.textSize + 3 * d, smallP)
    }
}

/** The trip as dots on a line with names and dates; the line is coloured up to today. Tap a stop: [onStop] with its index. */
class TimelineView(ctx: Context, private val stops: List<Pair<String, String>>, private val progress: Double, private val onStop: (Int) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3A4152.toInt(); strokeWidth = 3 * d; strokeCap = Paint.Cap.ROUND }
    private val done = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.ORANGE; strokeWidth = 3 * d; strokeCap = Paint.Cap.ROUND }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF5A6070.toInt() }
    private val dotOn = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.ORANGE }
    private val name = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.TEXT; textSize = 12.5f * d; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val date = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.DIM; textSize = 11.5f * d }

    init { contentDescription = "Trip: " + stops.joinToString(", ") { "${it.first} ${it.second}" } }

    private fun x(i: Int): Float {
        val pad = 12 * d
        return if (stops.size <= 1) pad else pad + (width - 2 * pad) * i / (stops.size - 1)
    }

    override fun onDraw(c: Canvas) {
        val y = 10 * d
        val n = stops.size
        if (n > 1) {
            c.drawLine(x(0), y, x(n - 1), y, line)
            val i = progress.toInt().coerceIn(0, n - 1)
            val px = if (i >= n - 1) x(n - 1) else x(i) + (x(i + 1) - x(i)) * (progress - i).toFloat()
            c.drawLine(x(0), y, px, y, done)
        }
        val colW = if (n <= 1) width.toFloat() else (width - 24 * d) / (n - 1) + 4 * d
        val cur = progress.roundToInt()
        for ((i, s) in stops.withIndex()) {
            val cx = x(i)
            c.drawCircle(cx, y, if (i == cur) 8 * d else 6.5f * d, if (i <= progress + 1e-6) dotOn else dot)
            fun draw(t: String, p: Paint, ty: Float) {
                val cnt = p.breakText(t, true, colW, null)
                val shown = if (cnt < t.length) t.take((cnt - 1).coerceAtLeast(1)) + "…" else t
                val tw = p.measureText(shown)
                val tx = (cx - tw / 2).coerceIn(0f, width - tw)
                c.drawText(shown, tx, ty, p)
            }
            draw(s.first, name, y + 26 * d)
            draw(s.second, date, y + 42 * d)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_DOWN) return true
        if (e.action == MotionEvent.ACTION_UP && stops.isNotEmpty()) {
            val i = stops.indices.minByOrNull { abs(x(it) - e.x) } ?: return true
            performClick()
            onStop(i)
            return true
        }
        return super.onTouchEvent(e)
    }

    override fun performClick(): Boolean { super.performClick(); return true }
}
