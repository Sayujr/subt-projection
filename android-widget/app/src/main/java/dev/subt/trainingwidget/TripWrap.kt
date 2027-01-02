package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The trip wrap-up: one card when you answer "Home again?": what was planned for the trip's days against what was done, and when your plan
 * has Fitness back. Every number is intervals.icu's (the day's load, the planned workouts and whether they are paired with an activity),
 * except "Without the trip", an estimate that says so: the usual load of the 4 weeks before for the trip's days, then the same plan.
 * Kept on this phone until "Got it", and worked out again after every update.
 */
object TripWrap {
    const val PLAIN = 0; const val GOOD = 1; const val WARN = 2

    class Row(val label: String, val value: String, val tone: Int = PLAIN)

    /** [missed]: planned runs whose day passed without a run. [start], [end]: the days it covers, for working it out again. */
    class Card(val days: Int, val rows: List<Row>, val missed: List<String> = emptyList(), val start: LocalDate? = null, val end: LocalDate? = null) {
        val estimate get() = rows.any { it.label.startsWith(WITHOUT) }
        fun toJson(): String = JSONObject().put("d", days).put("m", JSONArray(missed)).putOpt("s", start?.toString()).putOpt("e", end?.toString()).put("r", JSONArray().apply { rows.forEach { put(JSONObject().put("l", it.label).put("v", it.value).put("t", it.tone)) } }).toString()
        companion object {
            fun fromJson(s: String?): Card? = runCatching {
                val o = JSONObject(s ?: return null); val a = o.getJSONArray("r")
                Card(o.getInt("d"), (0 until a.length()).map { a.getJSONObject(it).let { r -> Row(r.getString("l"), r.getString("v"), r.optInt("t")) } },
                    o.optJSONArray("m")?.let { m -> (0 until m.length()).map { m.getString(it) } }.orEmpty(),
                    o.optString("s").ifBlank { null }?.let { LocalDate.parse(it) }, o.optString("e").ifBlank { null }?.let { LocalDate.parse(it) })
            }.getOrNull()
        }
    }

    const val WITHOUT = "Without the trip"
    /** A shorter run (a warm-up by itself) doesn't stand in for a planned one. */
    private const val MIN_RUN = 600

    /**
     * Fitness on [on] had there been no trip: from [was] on the evening before [start], each of its days at the average daily load of the 28
     * days before, then the plan as it is ([planned] = its Fitness on [on]). Null when those weeks aren't known.
     */
    fun without(start: LocalDate, end: LocalDate, days: List<Day>, was: Double, now: Double, on: LocalDate, planned: Double): Double? {
        val from = start.minusDays(28).toString()
        val before = days.filter { it.date >= from && it.date < start.toString() }.takeIf { it.size >= 21 } ?: return null
        val usual = before.sumOf { it.load ?: 0.0 } / before.size
        var c = was; var d = start
        while (!d.isAfter(end)) { c += (usual - c) * LoadModel.K_FITNESS; d = d.plusDays(1) }
        // the same loads from here on: the gap only fades
        return planned + (c - now) * Math.pow(1 - LoadModel.K_FITNESS, java.time.temporal.ChronoUnit.DAYS.between(end, on).toDouble())
    }

    /** The planned runs that were done: paired in intervals.icu, or with a run that day that belongs to no other plan. Pure. */
    internal fun done(runs: List<JSONObject>, activities: List<JSONObject>): Set<JSONObject> {
        fun pair(o: JSONObject) = if (o.isNull("paired_activity_id")) "" else o.optString("paired_activity_id")
        val out = HashSet(runs.filter { pair(it).isNotBlank() })
        val used = runs.map { pair(it) }.filter { it.isNotBlank() }.toSet()
        val free = activities.filter { it.optString("type").contains("Run", true) && it.optInt("moving_time") >= MIN_RUN && it.optString("id") !in used }
        for ((d, open) in runs.filter { it !in out }.groupBy { day(it) }) {
            val spare = free.count { day(it) == d }
            out += open.sortedByDescending { it.optInt("icu_training_load") }.take(spare)
        }
        return out
    }

    private fun f1(v: Double) = String.format(Locale.US, "%.1f", v)
    private val DM = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private fun day(o: JSONObject) = o.optString("start_date_local").take(10)

    /**
     * [events]: the planned calendar (WORKOUT events); [activities]: what was recorded; [steps]: non-running steps per day; [moved]: runs you
     * moved in the app on those days; [ahead]: intervals.icu's Fitness by day to come. Null when nothing is known for the days [start]..[end].
     */
    fun of(start: LocalDate, end: LocalDate, days: List<Day>, events: List<JSONObject>, activities: List<JSONObject>,
           steps: Map<LocalDate, Int>, moved: Int, back: FitnessBack.Back?,
           ahead: Map<String, Double> = emptyMap(), today: LocalDate = end.plusDays(1)): Card? {
        if (end.isBefore(start)) return null
        val a = start.toString(); val b = end.toString()
        val rows = ArrayList<Row>()
        val mine = days.filter { it.date in a..b }
        val planned = events.filter { it.optString("category") == "WORKOUT" && day(it) in a..b }
        val done = mine.sumOf { it.load ?: 0.0 }.roundToInt()
        val plan = planned.sumOf { if (it.isNull("icu_training_load")) 0 else it.optInt("icu_training_load") }
        if (mine.isNotEmpty()) rows += Row("Load", if (plan > 0) "$done of $plan planned" else "$done")
        val runs = planned.filter { it.optString("type").contains("Run", true) }
        val did = done(runs, activities)
        fun paired(o: JSONObject) = o in did
        val subt = runs.filter { SubtWorkouts.isSubtWorkout(it.optString("name")) }
        val subtPlan = subt.sumOf { TravelPlan.subtMinutes(it.optString("name")) }
        if (subtPlan > 0) rows += Row("SubT minutes", "${subt.filter { paired(it) }.sumOf { TravelPlan.subtMinutes(it.optString("name")) }} of $subtPlan")
        if (runs.isNotEmpty()) rows += Row("Planned runs", listOfNotNull("${runs.count { paired(it) }} done", runs.count { !paired(it) }.takeIf { it > 0 }?.let { "$it not done" },
            moved.takeIf { it > 0 }?.let { "$it moved" }).joinToString(" · "))
        activities.filter { it.optString("type").contains("Run", true) && day(it) in a..b }.maxOfOrNull { it.optInt("moving_time") }?.takeIf { it > 0 }
            ?.let { rows += Row("Longest run", Fmt.durSec(it)) }
        steps.filterKeys { !it.isBefore(start) && !it.isAfter(end) }.values.takeIf { it.isNotEmpty() }?.let { rows += Row("Steps a day", Steps.fmt(it.average().roundToInt()) + " non-running") }
        val was = days.firstOrNull { it.date == start.minusDays(1).toString() }?.ctl
        val now = mine.maxByOrNull { it.date }?.ctl
        if (was != null && now != null) rows += Row("Fitness", "${f1(was)} → ${f1(now)}", if ((now * 10).roundToInt() < (was * 10).roundToInt()) WARN else PLAIN)
        if (back != null) {
            rows += if (back.on != null) Row("Back to your pre-trip ${f1(back.was)}", back.on.format(DM), GOOD)
                else Row("Back to your pre-trip ${f1(back.was)}", "not within your plan (it reaches ${f1(back.best)})", WARN)
            val on = back.on ?: back.until
            val planned = ahead[on.toString()]
            if (was != null && now != null && planned != null) without(start, end, days, was, now, on, planned)?.let {
                rows += Row(if (back.on != null) "$WITHOUT, that day" else "$WITHOUT, ${on.format(DM)}", "about ${f1(it)}") }
        } else if (was != null) {
            // back already: the first day after the dip that reached it
            fun r1(v: Double) = (v * 10).roundToInt()
            days.filter { it.date >= a && it.date <= today.toString() }.sortedBy { it.date }.dropWhile { r1(it.ctl) >= r1(was) }.firstOrNull { r1(it.ctl) >= r1(was) }
                ?.let { rows += Row("Back to your pre-trip ${f1(was)}", "since ${LocalDate.parse(it.date).format(DM)}", GOOD) }
        }
        if (rows.isEmpty()) return null
        val missed = runs.filter { !paired(it) && day(it) < today.toString() }.sortedBy { day(it) }.takeLast(3)
            .map { "${LocalDate.parse(day(it)).format(DM)}: no run found for ${short(it.optString("name"))}, so it isn't counted." }
        return Card((java.time.temporal.ChronoUnit.DAYS.between(start, end) + 1).toInt(), rows, missed, start, end)
    }

    /** "6'x6" of a longer rep workout name; any other name as it is. */
    private fun short(n: String) = Regex("""\d+['m]?\s?x\s?\d+""").find(n)?.value?.takeIf { SubtWorkouts.isSubtWorkout(n) } ?: n.take(40)

    /** Works the card out from what this phone has and keeps it; called when you answer "Home again?". Never throws. */
    fun make(ctx: Context, trip: Travel.Trip, today: LocalDate = LocalDate.now()) {
        runCatching { work(ctx, trip.start, minOf(trip.end, today), trip.end, today)?.let { TravelStore.setWrap(ctx, it.toJson()) } }.onFailure { DebugLog.error("trip wrap-up", it) }
    }

    /** After an update: the card that waits for "Got it" gets the numbers as they are now (a run synced late, a day that turned out missed). */
    fun refresh(ctx: Context, today: LocalDate = LocalDate.now()) {
        runCatching {
            val old = Card.fromJson(TravelStore.wrap(ctx)) ?: return
            val start = old.start ?: TravelStore.trip(ctx)?.takeIf { it.stops.isNotEmpty() }?.start ?: return
            val end = old.end ?: start.plusDays(old.days - 1L)
            if (start.isBefore(today.minusDays(KEEP))) return   // the lists kept on this phone no longer cover the trip
            work(ctx, start, end, TravelStore.trip(ctx)?.takeIf { it.stops.isNotEmpty() && it.start == start }?.end ?: end, today)?.let { TravelStore.setWrap(ctx, it.toJson()) }
        }.onFailure { DebugLog.error("trip wrap-up", it) }
    }
    private const val KEEP = 54L

    private fun work(ctx: Context, start: LocalDate, end: LocalDate, tripEnd: LocalDate, today: LocalDate): Card? {
        val s = Prefs.snapshot(ctx) ?: return null
        val raw = RefreshRawStore.load(ctx) ?: return null
        val moved = FixLog.all(ctx).filter { it.why == FixLog.Why.MOVED && !it.undone && it.date >= start.toString() && it.date <= end.toString() }.map { it.target }.distinct().size
        return of(start, end, s.days, raw.events, raw.activities, StepsStore.nonRunning(ctx), moved, FitnessBack.of(s, start, tripEnd), s.proj.associate { it.date to it.ctl }, today)
    }

    fun card(a: Activity, ui: GymUi, col: LinearLayout, onChange: () -> Unit) {
        val w = Card.fromJson(TravelStore.wrap(a)) ?: return
        val c = ui.card(col)
        ui.label(c, "Trip · ${w.days} days")
        ui.text(c, "What the trip cost, and when it's back", 17f, GymColors.TEXT, bold = true, top = 2)
        for (r in w.rows) {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, 0) }
            row.addView(TextView(a).apply { text = r.label; textSize = 14.5f; setTextColor(GymColors.TEXT) }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(TextView(a).apply {
                text = r.value; textSize = 14.5f; gravity = Gravity.END; setPadding(ui.dp(10), 0, 0, 0)
                setTextColor(when (r.tone) { GOOD -> GymColors.GOOD; WARN -> GymColors.WARN; else -> GymColors.DIM })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f))
            c.addView(row)
        }
        if (w.estimate) ui.text(c, "Without the trip is an estimate: your usual load, then the same plan.", 12.5f, GymColors.DIM, top = 8)
        if (w.missed.isNotEmpty()) ui.text(c, android.text.SpannableStringBuilder(w.missed.joinToString("\n")).apply {
            setSpan(android.text.style.ForegroundColorSpan(GymColors.WARN), 0, length, 0)
            append(if (w.missed.size == 1) " If you ran it, sync it and this card updates." else "\nIf you ran one, sync it and this card updates.")
        }, 12.5f, GymColors.DIM, top = 8)
        ui.text(c, "Plan the way back ›", 14f, GymColors.LINK, top = 12).setOnClickListener { PlannerActivity.open(a) }
        ui.text(c, "Got it", 14f, GymColors.LINK, top = 12).setOnClickListener { TravelStore.setWrap(a, null); onChange() }
    }
}
