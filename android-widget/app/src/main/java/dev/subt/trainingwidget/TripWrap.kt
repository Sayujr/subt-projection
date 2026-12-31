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
 * has Fitness back. Every number is intervals.icu's (the day's load, the planned workouts and whether they are paired with an activity).
 * Kept on this phone until "Got it".
 */
object TripWrap {
    const val PLAIN = 0; const val GOOD = 1; const val WARN = 2

    class Row(val label: String, val value: String, val tone: Int = PLAIN)

    class Card(val days: Int, val rows: List<Row>) {
        fun toJson(): String = JSONObject().put("d", days).put("r", JSONArray().apply { rows.forEach { put(JSONObject().put("l", it.label).put("v", it.value).put("t", it.tone)) } }).toString()
        companion object {
            fun fromJson(s: String?): Card? = runCatching {
                val o = JSONObject(s ?: return null); val a = o.getJSONArray("r")
                Card(o.getInt("d"), (0 until a.length()).map { a.getJSONObject(it).let { r -> Row(r.getString("l"), r.getString("v"), r.optInt("t")) } })
            }.getOrNull()
        }
    }

    private fun f1(v: Double) = String.format(Locale.US, "%.1f", v)
    private fun day(o: JSONObject) = o.optString("start_date_local").take(10)

    /**
     * [events]: the planned calendar (WORKOUT events); [activities]: what was recorded; [steps]: non-running steps per day; [moved]: runs you
     * moved in the app on those days. Null when nothing is known for the days [start]..[end].
     */
    fun of(start: LocalDate, end: LocalDate, days: List<Day>, events: List<JSONObject>, activities: List<JSONObject>,
           steps: Map<LocalDate, Int>, moved: Int, back: FitnessBack.Back?): Card? {
        if (end.isBefore(start)) return null
        val a = start.toString(); val b = end.toString()
        val rows = ArrayList<Row>()
        val mine = days.filter { it.date in a..b }
        val planned = events.filter { it.optString("category") == "WORKOUT" && day(it) in a..b }
        val done = mine.sumOf { it.load ?: 0.0 }.roundToInt()
        val plan = planned.sumOf { if (it.isNull("icu_training_load")) 0 else it.optInt("icu_training_load") }
        if (mine.isNotEmpty()) rows += Row("Load", if (plan > 0) "$done of $plan planned" else "$done")
        val runs = planned.filter { it.optString("type").contains("Run", true) }
        fun paired(o: JSONObject) = !o.isNull("paired_activity_id") && o.optString("paired_activity_id").isNotBlank()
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
        if (back != null) rows += if (back.on != null) Row("Back to ${f1(back.was)} on your plan", back.on.format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)), GOOD)
            else Row("Back to ${f1(back.was)}", "not within your plan (it reaches ${f1(back.best)})", WARN)
        if (rows.isEmpty()) return null
        return Card((java.time.temporal.ChronoUnit.DAYS.between(start, end) + 1).toInt(), rows)
    }

    /** Works the card out from what this phone has and keeps it; called when you answer "Home again?". Never throws. */
    fun make(ctx: Context, trip: Travel.Trip, today: LocalDate = LocalDate.now()) {
        runCatching {
            val s = Prefs.snapshot(ctx) ?: return
            val raw = RefreshRawStore.load(ctx)
            val start = trip.start; val end = minOf(trip.end, today)
            val moved = FixLog.all(ctx).filter { it.why == FixLog.Why.MOVED && !it.undone && it.date >= start.toString() && it.date <= end.toString() }.map { it.target }.distinct().size
            val card = of(start, end, s.days, raw?.events.orEmpty(), raw?.activities.orEmpty(), StepsStore.nonRunning(ctx), moved, FitnessBack.of(s, start, trip.end))
            TravelStore.setWrap(ctx, card?.toJson())
        }.onFailure { DebugLog.error("trip wrap-up", it) }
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
        ui.text(c, "Plan the way back ›", 14f, GymColors.LINK, top = 12).setOnClickListener { PlannerActivity.open(a) }
        ui.text(c, "Got it", 14f, GymColors.LINK, top = 12).setOnClickListener { TravelStore.setWrap(a, null); onChange() }
    }
}
