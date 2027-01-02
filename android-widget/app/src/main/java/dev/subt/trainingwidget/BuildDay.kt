package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The rest of the day around the build-in / build-out picks: rides and walks that are missing from your calendar, and how long each day is
 * with everything on it. Runs, gym and bike count towards the day's limit; walks don't. Pure; only ever proposes.
 */
object BuildDay {
    const val RIDE = 10
    const val WEEKDAY_RIDES = 4
    const val WEEKEND_RIDES = 1
    const val WALKS = 3
    const val WALK_MIN = 20
    /** The most training in a day, in minutes; 0 = off. */
    val LIMITS = listOf(150, 180, 210, 0)
    const val DEFAULT_LIMIT = 180

    enum class Part(val label: String, val color: Int) { EASY("easy, long", 0xFF4DA3F5.toInt()), SUBT("SubT, test", Report.SUBT), GYM("gym", 0xFFFF9EC7.toInt()), BIKE("bike", 0xFFFFD60A.toInt()), WALK("walk (extra)", 0xFF34D17F.toInt()) }

    fun part(i: BuildKit.Item): Part? = when {
        i.isRun -> if (BuildKit.kind(i).let { it == BuildKit.Kind.SUBT || it == BuildKit.Kind.TT }) Part.SUBT else Part.EASY
        i.type == "WeightTraining" -> Part.GYM
        i.type.contains("Ride", true) -> Part.BIKE
        i.type == "Walk" || i.type == "Hike" -> Part.WALK
        else -> null
    }
    fun parts(items: List<BuildKit.Item>, d: LocalDate): Map<Part, Int> = items.filter { it.date == d }.mapNotNull { i -> part(i)?.let { it to i.minutes } }.groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }
    /** Run, gym and bike minutes of a day. */
    fun minutes(items: List<BuildKit.Item>, d: LocalDate): Int = parts(items, d).filterKeys { it != Part.WALK }.values.sum()
    /** What a pick adds to its day's training (a walk adds nothing). */
    fun adds(p: BuildKit.Pick): Int = when (p.act) { BuildKit.Act.DOUBLE -> BuildKit.DOUBLE_MIN; BuildKit.Act.EXTEND -> BuildKit.EXTEND_MIN; BuildKit.Act.WUCD -> 2 * BuildKit.WUCD_EACH; BuildKit.Act.BIKE -> p.minutes; else -> 0 }

    private fun weekend(d: LocalDate) = d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY
    fun ridesWanted(d: LocalDate) = if (weekend(d)) WEEKEND_RIDES else WEEKDAY_RIDES
    fun rides(items: List<BuildKit.Item>, d: LocalDate): Int = items.filter { it.date == d && part(it) == Part.BIKE }.sumOf { max(1, (it.minutes / RIDE.toDouble()).roundToInt()) }
    fun monday(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** Load of [minutes] at the rate intervals.icu gives the same kind of session already planned, rounded down; else the app's own rate. */
    private fun load(items: List<BuildKit.Item>, part: Part, minutes: Int): Double {
        val l = items.filter { part(it) == part && it.minutes > 0 && it.load != null }; val own = l.sumOf { it.load!! } / max(1, l.sumOf { it.minutes })
        return if (l.isNotEmpty()) floor(own * minutes + 1e-9) else if (part == Part.BIKE) LoadImpact.rideLoad(minutes) else TravelPlan.walkLoad(minutes)
    }

    /** [full]: days that have every ride. [weeks]: Monday → the days that have a walk. */
    class Plan(val rides: List<BuildKit.Pick>, val full: Int, val days: Int, val walks: List<BuildKit.Pick>, val weeks: List<Pair<LocalDate, List<LocalDate>>>)

    /** [walked]: days you walked already. [skip]: days to leave alone (travel, a taper, a race). */
    fun plan(items: List<BuildKit.Item>, today: LocalDate, from: LocalDate, to: LocalDate, tag: BuildKit.Tag, walked: Set<LocalDate> = emptySet(), skip: (LocalDate) -> Boolean = { false }): Plan {
        val first = maxOf(from, today.plusDays(1)); val races = items.filter { it.race }.map { it.date }.toSet()
        val days = generateSequence(first) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.filter { it !in races && !skip(it) }.toList()
        val rides = days.mapNotNull { d ->
            val have = rides(items, d); val want = ridesWanted(d); if (have >= want) return@mapNotNull null
            val k = want - have; BuildKit.Pick("${tag.name}-bike-$d", BuildKit.Act.BIKE, d, null, "${BuildKit.dayLabel(d)} · bike +$k × ${RIDE}m", load(items, Part.BIKE, k * RIDE), k * RIDE, note = "$have of $want ride${if (want == 1) "" else "s"} planned")
        }
        val walks = ArrayList<BuildKit.Pick>()
        val weeks = days.map { monday(it) }.distinct().map { m ->
            val end = m.plusDays(6); val on = (items.filter { part(it) == Part.WALK && !it.date.isBefore(today) }.map { it.date } + walked).filter { it in m..end }.distinct().sorted()
            val miss = WALKS - on.size
            // Monday, Wednesday and Friday first, like the ones already planned
            if (miss > 0) for (d in days.filter { it in m..end && it !in on }.sortedBy { listOf(1, 3, 5, 2, 4, 6, 7).indexOf(it.dayOfWeek.value) }.take(miss).sorted())
                walks += BuildKit.Pick("${tag.name}-walk-$d", BuildKit.Act.WALK, d, null, "${BuildKit.dayLabel(d)} · ${WALK_MIN}m walk", load(items, Part.WALK, WALK_MIN), WALK_MIN, note = "${on.size} of $WALKS that week")
            m to on
        }
        return Plan(rides, days.size - rides.size, days.size, walks, weeks)
    }

    fun rideName(min: Int) = (if (min <= RIDE) "$RIDE'" else "$RIDE'x${min / RIDE}") + " Easy Bike @74-125BPM"
    fun rideDoc(min: Int, note: String) = (if (min <= RIDE) "" else "${min / RIDE}x\n") + "- ${RIDE}m 38-65% HR\n\n$note"
    fun note(tag: BuildKit.Tag) = "Added by Training Today (${tag.label})"
}

/** One bar a day, hours up: what is on your calendar already, with a dashed line at the most you want in a day. */
internal class BuildDaysView(ctx: Context, private val days: List<Pair<LocalDate, Map<BuildDay.Part, Int>>>, private val limit: Int) : RepChart(ctx) {
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (196 * d).roundToInt())
    private val left get() = 30 * d
    private val cw get() = (width - left) / max(1, days.size)
    fun xAt(i: Int) = left + (i + 0.5f) * cw
    fun indexAt(x: Float) = ((x - left) / cw).toInt().coerceIn(0, days.size - 1)
    override fun onDraw(c: Canvas) {
        val top = 12 * d; val foot = height - 34 * d; val hi = max(max(limit, 120), days.maxOfOrNull { it.second.values.sum() } ?: 0) * 1.04f
        fun y(m: Float) = foot - (foot - top) * m / hi
        var h = 60; while (h < hi) { c.drawText("${h / 60}h", 0f, y(h.toFloat()) + 4 * d, txt(sp = 11f)); line(Rep.LINE, 1f); c.drawLine(left, y(h.toFloat()), width.toFloat(), y(h.toFloat()), p); h += 60 }
        val g = min(3 * d, cw * 0.14f); val num = txt(sp = 11f, a = Paint.Align.CENTER)
        for ((i, q) in days.withIndex()) { var at = 0f; val a = left + i * cw + g; val b = left + (i + 1) * cw - g
            for (k in BuildDay.Part.entries) { val m = q.second[k] ?: continue; if (m <= 0) continue; val y1 = y(at); at += m; val y0 = min(y(at) + 1.5f * d, y1 - 1.5f * d)
                if (k == BuildDay.Part.WALK) { line(k.color, 1.4f); c.drawRoundRect(a + 0.7f * d, y0, b - 0.7f * d, y1 - 0.7f * d, 2 * d, 2 * d, p) } else c.drawRoundRect(a, y0, b, y1, 1.5f * d, 1.5f * d, fill(k.color)) }
            val sun = q.first.dayOfWeek.value; c.drawText("MTWTFSS"[sun - 1].toString(), xAt(i), foot + 14 * d, num); c.drawText("${q.first.dayOfMonth}", xAt(i), foot + 28 * d, num) }
        if (limit > 0) { line(Color.WHITE, 1.5f, true); c.drawLine(left, y(limit.toFloat()), width.toFloat(), y(limit.toFloat()), p) }
    }
}
