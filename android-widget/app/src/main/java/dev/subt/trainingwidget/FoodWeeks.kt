package dev.subt.trainingwidget

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Calories day by day and week by week, from the days closed in Cadence. Targets, met / not met, balance, trend and goal status are Cadence's
 * own; here they are only added up. Cadence doesn't send targets for days to come, so nothing is said about what is left to eat.
 */
object FoodWeeks {
    /** One day of a week; [kcal] is null until the day is closed and sent. */
    data class Day(val date: LocalDate, val kcal: Double?, val target: Double?, val met: Boolean?, val estimate: Boolean = false)
    data class Week(val from: LocalDate, val days: List<Day>, val today: LocalDate) {
        val closed get() = days.filter { it.kcal != null }
        /** Closed days that also have a target: the only ones that can be compared. */
        val both get() = closed.filter { it.target != null }
        val eaten get() = both.sumOf { it.kcal!! }
        val target get() = both.sumOf { it.target!! }
        val met get() = closed.count { it.met == true }
        /** Days before today not sent yet. */
        val missing get() = days.filter { it.kcal == null && it.date.isBefore(today) }
    }

    fun week(figures: Map<LocalDate, JSONObject>, date: LocalDate, today: LocalDate): Week {
        val from = Goals.monday(date)
        return Week(from, (0L..6L).map { k ->
            val d = from.plusDays(k); val f = figures[d]
            Day(d, FoodData.total(f, "kcal"), FoodData.num(FoodData.obj(f, "energy"), "target_kcal"), f?.let { FoodData.met(it, "kcal") }, f?.optString("estimate") == "guess")
        }, today)
    }

    /** [balance]: Cadence's calories against maintenance; [change]: its weight trend over the week, kg. */
    data class Row(val from: LocalDate, val closed: Int, val balance: Double?, val change: Double?, val guess: Boolean)

    fun rows(figures: Map<LocalDate, JSONObject>, w: Goals.Weight, today: LocalDate, max: Int = 6): List<Row> {
        val bars = Goals.Calc(Goals.Inputs(today, weight = w)).bars().associateBy { Goals.monday(it.from) }
        val this0 = Goals.monday(today)
        val first = listOfNotNull(figures.keys.minOrNull(), w.start).minOrNull()?.let { Goals.monday(it) } ?: return emptyList()
        return (max - 1 downTo 0).map { this0.minusWeeks(it.toLong()) }.filter { !it.isBefore(first) }.map { m ->
            val days = (0L..6L).mapNotNull { k -> figures[m.plusDays(k)]?.let { FoodData.obj(it, "energy") } }
            val own = days.mapNotNull { FoodData.num(it, "balance_kcal") }
            // Cadence's own week figure as of the last closed day, else its days added up
            val bal = days.lastOrNull()?.let { FoodData.num(it, "week_balance_kcal") } ?: own.takeIf { it.isNotEmpty() }?.sum()
            val b = bars[m]
            Row(m, days.size, bal, b?.let { it.b - it.a }, b?.guess ?: false)
        }
    }

    /** [perWeek]: kg a week over the last full weeks (up to four); [weeksLate]: against the goal's date at that pace, null when it isn't moving that way. */
    data class Pace(val perWeek: Double, val weeks: Int, val arrives: LocalDate?, val weeksLate: Int?, val guess: Boolean)

    fun pace(w: Goals.Weight, today: LocalDate): Pace? {
        val goal = w.goalKg ?: return null; val by = w.by ?: return null
        val full = Goals.Calc(Goals.Inputs(today, weight = w)).bars().filter { Goals.monday(it.from).plusDays(6).isBefore(today) }.takeLast(4)
        if (full.isEmpty()) return null
        val days = ChronoUnit.DAYS.between(full.first().from, full.last().to) + 1
        if (days < 13) return null
        val per = (full.last().b - full.first().a) / (days / 7.0)
        val left = goal - full.last().b
        if (left * w.dir <= 0) return Pace(per, full.size, today, 0, full.last().guess)
        val toward = per * w.dir
        if (toward < 0.05) return Pace(per, full.size, null, null, full.last().guess)
        val at = full.last().to.plusDays(ceil(abs(left) / toward * 7).toLong().coerceAtMost(3650))
        return Pace(per, full.size, at, ceil(ChronoUnit.DAYS.between(by, at) / 7.0).toInt(), full.last().guess)
    }

    fun signedKg(v: Double) = (if (v < -0.049) "−" else if (v > 0.049) "+" else "") + String.format(Locale.US, "%.1f", abs(v)) + " kg"

    // ---------------------------------------------------------------- alerts (pure)

    enum class Weigh(val label: String) { FROM3("From day 3"), DAILY("Every morning"), TWICE("Mon and Thu"), WEEK("After 7 days") }

    /** Never while travelling (see [FoodAlerts.run]). From day 3: every morning, and every other day once a week has gone by. */
    fun weighDue(m: Weigh, today: LocalDate, last: LocalDate?): Boolean {
        if (last != null && !last.isBefore(today)) return false
        val n = last?.let { ChronoUnit.DAYS.between(it, today) }
        return when (m) {
            Weigh.DAILY -> true
            Weigh.TWICE -> today.dayOfWeek.value == 1 || today.dayOfWeek.value == 4
            Weigh.WEEK -> n == null || n >= 7
            Weigh.FROM3 -> n == null || n in 3..7 || (n > 7 && n % 2 == 1L)
        }
    }

    /** Cadence's best guess of the weight on the morning of [asOf], give or take [pm]. */
    data class Guess(val asOf: LocalDate, val kg: Double, val pm: Double?)
    private fun date(o: JSONObject?, k: String) = FoodData.str(o, k)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    fun guessOf(goal: JSONObject?): Guess? = goal?.takeIf { it.optBoolean("trend_estimated") }?.let { g ->
        FoodData.num(g, "trend_kg")?.let { v -> date(g, "as_of")?.let { Guess(it, v, FoodData.num(g, "trend_pm_kg")) } } }

    /** Title and text. The guess is only named while it is fresh (three days). */
    fun weighText(today: LocalDate, last: LocalDate?, guess: Guess? = null): Pair<String, String> {
        val g = guess?.takeIf { ChronoUnit.DAYS.between(it.asOf, today) in 0..3 }
        val n = last?.let { ChronoUnit.DAYS.between(it, today) }
        if (g != null) return "Your weight is a best guess" to "${Goals.kg(g.kg)}" + (g.pm?.let { ", give or take ${String.format(Locale.US, "%.1f", it)}" } ?: "") + ". Step on the scale before your run and find out."
        return "Weigh in this morning?" to when (n) {
            null -> "No weigh-in has come from Cadence yet."
            1L -> "Last one yesterday."
            else -> "Last one ${Goals.dm(last)}, $n days ago." + (if (guess != null) " Close your days in Cadence too, so the best guess is up to date." else "") + " Step on the scale before your run."
        }
    }

    /** The newest weigh-in, and Cadence's guess from before it: only out of goal blocks that didn't know the weigh-in yet. */
    data class Scale(val date: LocalDate, val kg: Double, val guess: Guess?)
    fun scale(figures: Map<LocalDate, JSONObject>, goal: JSONObject?): Scale? {
        val ins = figures.mapNotNull { (d, f) -> FoodData.num(FoodData.obj(f, "body"), "weight_kg")?.let { d to it } } +
            (goal?.optJSONArray("weigh_ins")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty().mapNotNull { o -> FoodData.num(o, "kg")?.let { v -> date(o, "date")?.to(v) } })
        val (d, kg) = ins.maxByOrNull { it.first } ?: return null
        val g = figures.values.mapNotNull { FoodData.obj(it, "goal") }.filter { o -> date(o, "last_weigh_in")?.isBefore(d) ?: true }
            .mapNotNull { guessOf(it)?.to(FoodData.str(it, "trend_at") ?: "") }.filter { !it.first.asOf.isAfter(d) }.maxWithOrNull(compareBy({ it.first.asOf }, { it.second }))?.first
        return Scale(d, kg, g)
    }
    fun scaleText(s: Scale): Pair<String, String> {
        val g = s.guess ?: return "Scale says ${Goals.kg(s.kg)}" to "Your weight is measured again, no longer a guess."
        val off = s.kg - g.kg
        val at = if (ChronoUnit.DAYS.between(g.asOf, s.date) > 3) "The guess on ${Goals.dm(g.asOf)} was" else "The guess was"
        val how = when { g.pm != null && abs(off) <= g.pm + 1e-9 -> "It held up."; off < 0 -> "You are ${Goals.kg(-off)} lighter than it said."; else -> "You are ${Goals.kg(off)} heavier than it said." }
        return "Scale says ${Goals.kg(s.kg)}" to "$at ${Goals.kg(g.kg)}" + (g.pm?.let { ", give or take ${String.format(Locale.US, "%.1f", it)}" } ?: "") + ". $how One reading also moves with water and salt."
    }

    /** Less than this over is not worth a notification (kcal). */
    const val OVER_FROM = 500.0
    data class Over(val kcal: Double, val to: LocalDate, val text: String)
    /**
     * This week so far, from closed days at most two days old. [own]: against the day targets (travelling, or before the goal's food guide starts);
     * else Cadence's balance against maintenance.
     */
    fun over(figures: Map<LocalDate, JSONObject>, today: LocalDate, own: Boolean): Over? {
        val w = week(figures, today, today); val to = w.closed.lastOrNull()?.date ?: return null
        if (ChronoUnit.DAYS.between(to, today) !in 1..2) return null
        val v = (if (own) w.eaten - w.target else FoodData.num(FoodData.obj(figures[to], "energy"), "week_balance_kcal")) ?: return null
        if (v < OVER_FROM) return null
        val guess = if (w.closed.any { it.estimate }) ", partly a best guess" else ""
        return Over(v, to, "About ${FoodUi.n((v / 10).roundToInt() * 10.0)} kcal over ${if (own) "your day targets" else "maintenance"} (to ${day(to)}$guess). Eating to today's target stops it growing.")
    }
    fun ownTargets(goal: JSONObject?, today: LocalDate, travelling: Boolean) = travelling || date(goal, "kcal_from")?.isAfter(today) == true

    /** At most twice a week, two days apart, and only when it has grown. [told]: "monday|times|day|kcal". */
    fun overAgain(told: String?, today: LocalDate, kcal: Double): Boolean {
        val p = told?.split('|')?.takeIf { it.size == 4 && it[0] == Goals.monday(today).toString() } ?: return true
        val d = runCatching { LocalDate.parse(p[2]) }.getOrNull() ?: return true
        return (p[1].toIntOrNull() ?: 0) < 2 && ChronoUnit.DAYS.between(d, today) >= 2 && kcal > (p[3].toDoubleOrNull() ?: 0.0)
    }
    fun overTold(told: String?, today: LocalDate, kcal: Double): String {
        val m = Goals.monday(today).toString(); val n = told?.split('|')?.takeIf { it.size == 4 && it[0] == m }?.get(1)?.toIntOrNull() ?: 0
        return "$m|${n + 1}|$today|${kcal.roundToInt()}"
    }

    /** The last full week of the goal, when it moved 0.1 kg or more the right way: title, text, and its last day as the key. */
    fun good(w: Goals.Weight, today: LocalDate): Triple<String, String, String>? {
        val b = Goals.Calc(Goals.Inputs(today, weight = w)).bars().lastOrNull { it.to.isBefore(today) && it.from.plusDays(5) < it.to } ?: return null
        val t = (b.b - b.a) * w.dir
        if (ChronoUnit.DAYS.between(b.to, today) > 6 || t < 0.0995) return null
        val left = w.goalKg?.let { (it - b.b) * w.dir }?.takeIf { it > 0.049 }
        return Triple("${Goals.kg(t)} towards your goal", "In the week to ${day(b.to)} ${Goals.dm(b.to)}" + (if (b.guess) " (best guess)" else "") + ". What you ate worked: do the same this week." +
            (left?.let { " ${Goals.kg(it)} to go." } ?: ""), b.to.toString())
    }

    /** One thing to do this week, for the Monday summary; null when nothing was closed (that text already says what to do). */
    fun oneThing(w: Week, lastWeighIn: LocalDate?, today: LocalDate, travelling: Boolean): String? {
        val n = w.closed.size
        return when {
            n == 0 -> null
            n < 7 -> "This week: close every day."
            !travelling && (lastWeighIn == null || ChronoUnit.DAYS.between(lastWeighIn, today) >= 7) -> "This week: weigh in twice."
            w.met < 6 -> "This week: one more day on target than last week."
            else -> "This week: the same again."
        }
    }

    // ---------------------------------------------------------------- the goal, as Cadence judges it

    /** A date Cadence says fits, with its calories on normal days and at weekends. */
    data class Option(val by: LocalDate, val weekday: Double?, val weekend: Double?)
    fun options(goal: JSONObject?): List<Option> = goal?.optJSONArray("date_options")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
        .mapNotNull { o -> runCatching { LocalDate.parse(o.optString("by")) }.getOrNull()?.let { Option(it, FoodData.num(o, "weekday_kcal"), FoodData.num(o, "weekend_kcal")) } }

    /** Null while the goal fits (or Cadence doesn't say); else what to tell: title, text and a key for "already told". */
    fun noFit(goal: JSONObject?): Triple<String, String, String>? {
        if (goal == null || !goal.has("reachable") || goal.isNull("reachable") || goal.optBoolean("reachable", true)) return null
        val by = runCatching { LocalDate.parse(goal.optString("by")) }.getOrNull() ?: return null
        val kg = FoodData.num(goal, "weight_kg") ?: return null
        val o = options(goal).take(3)
        return Triple("${Goals.kg(kg)} by ${Goals.dm(by)} no longer fits",
            (FoodData.num(goal, "floor_kcal")?.let { "It would need days under ${FoodUi.n(it)} kcal. " } ?: "") +
                (if (o.isEmpty()) "" else "Dates that fit: " + o.joinToString(", ") { Goals.dm(it.by) + (it.weekday?.let { k -> " (${FoodUi.n(k)} a day)" } ?: "") } + ". ") + "Pick a new date in Cadence.", "$by|$kg")
    }
    /** Told once per goal, and again after two weeks. */
    fun tellAgain(told: String?, key: String, today: LocalDate): Boolean {
        val (k, d) = told?.split('#')?.takeIf { it.size == 2 } ?: return true
        return k != key || (runCatching { LocalDate.parse(d) }.getOrNull()?.let { ChronoUnit.DAYS.between(it, today) >= 14 } ?: true)
    }

    /** Days of the last week before [today] that haven't been sent (not from before the first day ever sent). */
    fun open(figures: Set<LocalDate>, today: LocalDate): List<LocalDate> {
        val first = figures.minOrNull() ?: return emptyList()
        return (7L downTo 1L).map { today.minusDays(it) }.filter { it !in figures && it > first }
    }
    fun closeText(open: List<LocalDate>): String = when {
        open.isEmpty() -> "Close the day and share it, so the week adds up."
        open.size == 1 -> "${day(open[0])} is still open too."
        open.size <= 3 -> open.joinToString(", ") { day(it) } + " are still open too."
        else -> "${open.size} of the last 7 days are still open too."
    }
    private fun day(d: LocalDate) = d.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() }

    /** Monday's look back: title and text. */
    fun summary(w: Week, change: Double?, guess: Boolean): Pair<String, String> {
        val n = w.closed.size
        if (n == 0) return "Last week: no days closed" to "Close and share them in Cadence and the week adds up."
        val b = w.both
        val avg = if (b.isEmpty()) null else "Average ${FoodUi.n(w.eaten / b.size)} kcal, target ${FoodUi.n(w.target / b.size)}."
        val kg = change?.let { "Weight ${signedKg(it)}" + (if (guess) " (best guess)" else "") + "." }
        return "Last week: ${w.met} of $n closed days on target" to listOfNotNull(avg, kg, if (n < 7) "${7 - n} not closed." else null).joinToString(" ")
    }
}

/** The two cards on the Food page. */
object FoodWeeksUi {
    fun days(ui: GymUi, col: LinearLayout, d: FoodUi.Data, date: LocalDate, move: (LocalDate) -> Unit, open: (LocalDate) -> Unit) {
        if (d.figures.isEmpty()) return
        val w = FoodWeeks.week(d.figures, date, d.today); val c = ui.card(col)
        val now = w.from == Goals.monday(d.today)
        ui.label(c, if (now) "This week's calories" else "Calories · ${Goals.dm(w.from)} – ${Goals.dm(w.from.plusDays(6))}",
            note = "White line: Cadence's target for that day. Green: Cadence says met. Red: not met. Only days you closed count. Cadence doesn't send targets for days to come, so the open days have none.")
        val say: android.widget.TextView
        if (w.both.isEmpty()) { say = ui.text(c, "No days closed yet", 16f, GymColors.DIM, bold = true, top = 4) } else {
            val diff = w.eaten - w.target
            ui.text(c, "${FoodUi.n(w.eaten)} of ${FoodUi.n(w.target)} kcal", 20f, bold = true, top = 4)
            say = ui.text(c, "${w.both.size} closed day${if (w.both.size == 1) "" else "s"}: " + (if (abs(diff) < 25) "right on target" else "${FoodUi.n(abs(diff))} ${if (diff > 0) "over" else "under"} target, ${FoodUi.n(abs(diff) / w.both.size)} a day") + " · ${w.met} met",
                13.5f, if (diff > w.target * 0.03) GymColors.WARN else GymColors.GOOD, top = 2)
        }
        val v = DaysView(ui.a, w); v.onPick = { i ->
            val x = w.days[i]
            say.setTextColor(GymColors.TEXT)
            say.text = Goals.dm(x.date) + ": " + (if (x.kcal == null) (if (x.date.isBefore(d.today)) "not closed yet" else "to come") else FoodUi.n(x.kcal) + " kcal" + (x.target?.let { ", target ${FoodUi.n(it)}" } ?: "") + (if (x.estimate) " (Est)" else "") + " · tap again to open")
        }
        v.onOpen = { i -> if (w.days[i].kcal != null) open(w.days[i].date) }
        ui.addView(c, v, h = ui.dp(178), top = 8)
        if (w.missing.isNotEmpty()) ui.text(c, "${w.missing.size} day${if (w.missing.size == 1) "" else "s"} not closed: ${w.missing.joinToString(", ") { it.date.dayOfWeek.name.take(3).lowercase().replaceFirstChar { x -> x.uppercase() } }}", 13f, GymColors.WARN, top = 4)
        val first = d.figures.keys.min()
        ui.smallButtons(c, listOfNotNull(
            if (w.from.isAfter(first)) Triple("‹ Week before", false) { move(w.from.minusWeeks(1)) } else null,
            if (!now) Triple("Next week ›", false) { move(w.from.plusWeeks(1)) } else null))
    }

    fun weeks(ui: GymUi, col: LinearLayout, d: FoodUi.Data) {
        if (d.figures.isEmpty()) return
        val goal = FoodUi.currentGoal(d); val w = Goals.weightOf(d.figures, goal)
        val rows = FoodWeeks.rows(d.figures, w, d.today)
        if (rows.isEmpty()) return
        val c = ui.card(col)
        ui.label(c, "Week in, week out", note = "Bar: the week's calories against Cadence's maintenance, down is under. Number: how Cadence's weight trend moved that week. Striped: some days not closed, so the bar is only part of the week. ~ is a best guess without a weigh-in.")
        val say = ui.text(c, "Does the food move the weight?", 13.5f, GymColors.DIM, top = 2)
        val v = WeeksView(ui.a, rows, w.dir)
        v.onPick = { i -> val r = rows[i]; say.setTextColor(GymColors.TEXT)
            say.text = "${Goals.dm(r.from)} – ${Goals.dm(r.from.plusDays(6))}: " + (r.balance?.let { "${FoodUi.signed(it)} kcal" } ?: "no calories") + " in ${r.closed} closed days, weight " + (r.change?.let { FoodWeeks.signedKg(it) + if (r.guess) " (best guess)" else "" } ?: "not known") }
        ui.addView(c, v, h = ui.dp(170), top = 6)
        FoodWeeks.pace(w, d.today)?.let { p ->
            ui.text(c, "Last ${p.weeks} full weeks: ${FoodWeeks.signedKg(p.perWeek)} a week" + if (p.guess) " (best guess)" else "", 14f, bold = true, top = 4)
            val late = p.weeksLate
            ui.text(c, when {
                late == null -> "At this pace the weight isn't moving toward the goal."
                late <= 0 -> "At this pace you reach the goal in time."
                else -> "At this pace you reach the goal ${Goals.dm(p.arrives!!)}${if (p.arrives.year != d.today.year) " ${p.arrives.year}" else ""}, $late week${if (late == 1) "" else "s"} late."
            }, 13.5f, if (late != null && late <= 0) GymColors.GOOD else GymColors.WARN, top = 2)
        }
        FoodData.str(goal, "status")?.let { ui.text(c, "Cadence on the goal: $it", 13f, if (it.startsWith("On track")) GymColors.GOOD else GymColors.DIM, top = 2) }
    }

    /** Settings lines for the alerts. */
    fun settings(ui: GymUi, c: LinearLayout, redraw: () -> Unit) {
        val a = ui.a
        ui.text(c, "Weigh-in reminder", 14f, top = 10)
        ui.chipRow(c, FoodWeeks.Weigh.entries.map { m -> ui.chip(m.label, m == FoodAlerts.weigh(a)) { FoodAlerts.setWeigh(a, m); redraw() } })
        ui.text(c, "On, off and time: Settings › Notifications › Other. No weigh-in reminders while you travel.", 12.5f, GymColors.FAINT, top = 2)
        val l = FoodAlerts.link(a)
        ui.smallButtons(c, listOf(Triple(if (l == null) "Set Cadence link from clipboard" else "Change Cadence link", false) {
            val clip = (a.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(a)?.toString()
            if (FoodAlerts.setLink(a, clip)) { ui.toast("The alerts now have an “Open Cadence” button"); redraw() } else ui.toast("Copy Cadence's web address first")
        }).let { if (l != null) it + Triple("Open Cadence", false) { runCatching { a.startActivity(FoodAlerts.openIntent(l)) }.onFailure { ui.toast("No app can open the link") } } else it })
    }

    private abstract class Picks(ctx: Context, private val n: Int) : View(ctx) {
        protected val d = resources.displayMetrics.density
        var onPick: ((Int) -> Unit)? = null; var onOpen: ((Int) -> Unit)? = null
        protected var picked = -1
        private var fresh = false; private var x0 = 0f; private var y0 = 0f
        protected val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; color = GymColors.DIM; textSize = 11 * resources.displayMetrics.density }
        protected val num = Paint(txt).apply { color = GymColors.TEXT; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val i = (e.x / width * n).toInt().coerceIn(0, n - 1)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x0 = e.x; y0 = e.y; fresh = i != picked; pick(i) }
                MotionEvent.ACTION_MOVE -> if (abs(e.x - x0) > 8 * d) { parent?.requestDisallowInterceptTouchEvent(true); if (i != picked) fresh = true; pick(i) }
                MotionEvent.ACTION_UP -> if (!fresh && abs(e.x - x0) < 10 * d && abs(e.y - y0) < 10 * d) onOpen?.invoke(i)
            }
            return true   // the pick stays after the finger lifts
        }
        private fun pick(i: Int) { if (i == picked) return; picked = i; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onPick?.invoke(i); invalidate() }
        protected fun mark(c: Canvas, i: Int) { if (i == picked) c.drawRoundRect(RectF(width / n.toFloat() * i, 0f, width / n.toFloat() * (i + 1), height.toFloat()), 8 * d, 8 * d, Paint().apply { color = 0x14FFFFFF }) }
        /** Diagonal stripes: part of the week, or a best guess. */
        protected fun stripes(c: Canvas, r: RectF, col: Int) {
            c.save(); c.clipRect(r); val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col; strokeWidth = 2.4f * d }
            var x = r.left - r.height(); while (x < r.right) { c.drawLine(x, r.bottom, x + r.height(), r.top, p); x += 6 * d }; c.restore()
        }
    }

    private class DaysView(ctx: Context, val w: FoodWeeks.Week) : Picks(ctx, 7) {
        init { contentDescription = "Calories by day: " + w.days.joinToString("; ") { "${Goals.dm(it.date)} " + (it.kcal?.let { k -> "${k.roundToInt()}" + (it.target?.let { t -> " of ${t.roundToInt()}" } ?: "") } ?: "open") } }
        override fun onDraw(c: Canvas) {
            val top = 20 * d; val bot = height - 20 * d; val s = width / 7f; val bw = min(34 * d, s * 0.7f)
            val hi = (w.days.flatMap { listOfNotNull(it.kcal, it.target) }.maxOrNull() ?: 2000.0) * 1.02
            fun y(v: Double) = (bot - v / hi * (bot - top)).toFloat()
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            for ((i, x) in w.days.withIndex()) {
                mark(c, i); val cx = s * (i + 0.5f)
                c.drawText("MTWTFSS"[i].toString(), cx, height - 5 * d, if (x.date == w.today) num else txt)
                if (x.kcal == null) {
                    p.style = Paint.Style.STROKE; p.color = 0xFF4A5163.toInt(); p.strokeWidth = d; p.pathEffect = DashPathEffect(floatArrayOf(4 * d, 3 * d), 0f)
                    c.drawRoundRect(RectF(cx - bw / 2, bot - 26 * d, cx + bw / 2, bot), 5 * d, 5 * d, p); p.pathEffect = null; continue
                }
                p.style = Paint.Style.FILL; p.color = when (x.met) { true -> Goals.G.FOOD.a; false -> 0xFFFF5A52.toInt(); null -> 0xFF6B7386.toInt() }
                c.drawRoundRect(RectF(cx - bw / 2, y(x.kcal), cx + bw / 2, bot), 5 * d, 5 * d, p)
                x.target?.let { t -> p.color = Color.WHITE; c.drawRect(cx - bw / 2 - 4 * d, y(t) - d, cx + bw / 2 + 4 * d, y(t) + d, p) }
                c.drawText(FoodUi.n(x.kcal), cx, min(y(x.kcal), y(x.target ?: 0.0)) - 5 * d, num)
            }
        }
    }

    private class WeeksView(ctx: Context, val rows: List<FoodWeeks.Row>, val dir: Int) : Picks(ctx, rows.size) {
        init { contentDescription = "By week: " + rows.joinToString("; ") { "${Goals.dm(it.from)} " + (it.balance?.let { b -> "${b.roundToInt()} kcal" } ?: "no calories") + ", " + (it.change?.let { k -> FoodWeeks.signedKg(k) } ?: "weight not known") } }
        override fun onDraw(c: Canvas) {
            val s = width / rows.size.toFloat(); val bw = min(44 * d, s * 0.62f); val top = 22 * d; val bot = height - 36 * d
            val up = max(rows.maxOf { it.balance ?: 0.0 }, 0.0); val dn = max(-rows.minOf { it.balance ?: 0.0 }, 0.0); val all = max(up + dn, 700.0)
            val zero = (top + (bot - top) * up / all).toFloat().coerceIn(top + 2 * d, bot - 14 * d)
            fun h(v: Double) = (abs(v) / all * (bot - top - 14 * d)).toFloat()
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            for ((i, r) in rows.withIndex()) {
                mark(c, i); val cx = s * (i + 0.5f); val b = r.balance
                var ly = zero + 14 * d
                if (b != null) {
                    val good = b * dir >= 0; val col = if (good) Goals.G.WEIGHT.a else 0xFFFF5A52.toInt()
                    val box = if (b < 0) RectF(cx - bw / 2, zero, cx + bw / 2, zero + max(h(b), 3 * d)) else RectF(cx - bw / 2, zero - max(h(b), 3 * d), cx + bw / 2, zero)
                    if (r.closed < 7) { p.color = GoalPaint.mix(Color.BLACK, col, 0.35); c.drawRect(box, p); stripes(c, box, col) } else { p.color = col; c.drawRoundRect(box, 4 * d, 4 * d, p) }
                    ly = if (b < 0) box.bottom + 13 * d else box.top - 5 * d
                }
                c.drawText(r.change?.let { (if (r.guess) "~" else "") + FoodWeeks.signedKg(it) } ?: "—", cx, ly, num)
                c.drawText("${r.from.dayOfMonth} ${r.from.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }}", cx, height - 18 * d, txt)
                c.drawText("${r.closed} of 7", cx, height - 5 * d, txt)
            }
            p.color = 0xFF6B7386.toInt(); c.drawRect(0f, zero - 0.5f * d, width.toFloat(), zero + 0.5f * d, p)
        }
    }
}

/** Weigh in, close the day, last week's food: three alerts, each with its own switch and time in Settings › Notifications. */
object FoodAlerts {
    const val WEIGH_ID = 123
    const val CLOSE_ID = 124
    const val WEEK_ID = 125
    const val WEIGH = "food_weigh"
    const val CLOSE = "food_close"
    const val WEEK = "food_week"
    const val GOAL_ID = 126
    const val GOAL = "food_goal"
    const val SCALE_ID = 127
    const val SCALE = "food_scale"
    const val OVER_ID = 128
    const val OVER = "food_over"
    const val GOOD_ID = 129
    const val GOOD = "food_good"
    const val ONE = "food_one"

    private fun sp(ctx: Context) = ctx.getSharedPreferences("food", Context.MODE_PRIVATE)
    fun weigh(ctx: Context) = FoodWeeks.Weigh.entries.firstOrNull { it.name == sp(ctx).getString("weigh_mode", null) } ?: FoodWeeks.Weigh.FROM3
    fun setWeigh(ctx: Context, m: FoodWeeks.Weigh) = sp(ctx).edit().putString("weigh_mode", m.name).apply()

    /** Cadence's web address, copied once by you; kept on this phone only. */
    fun link(ctx: Context): String? = sp(ctx).getString("cadence_link", null)
    fun setLink(ctx: Context, s: String?): Boolean {
        val u = s?.trim()?.takeIf { it.startsWith("https://claude.ai/") && it.length < 300 && it.none { c -> c.isWhitespace() } } ?: return false
        sp(ctx).edit().putString("cadence_link", u).apply(); return true
    }
    fun openIntent(link: String): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** The last weigh-in: from a day Cadence sent, or your tap on "Weighed in". */
    fun last(ctx: Context, figures: Map<LocalDate, JSONObject>): LocalDate? =
        listOfNotNull(Goals.weightOf(figures, FoodUi.currentGoal(FoodUi.Data(LocalDate.now(), emptyMap(), figures, emptyMap()))).lastWeighIn, sp(ctx).getString("weighed", null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }).maxOrNull()
    fun setWeighed(ctx: Context, d: LocalDate) = sp(ctx).edit().putString("weighed", d.toString()).apply()

    fun run(ctx: Context, today: LocalDate = LocalDate.now(), now: LocalTime = LocalTime.now()) {
        if (!FoodStore.ever(ctx) || QuietHours.isQuiet(now)) return
        val N = NotifySettings
        fun due(key: String, hours: Int) = N.cat(key).let { N.isOn(ctx, it) && N.inWindow(now, N.time(ctx, it), hours) }
        val data by lazy { FoodUi.load(ctx) }
        val figures by lazy { data.figures }
        val block by lazy { FoodUi.currentGoal(data) }
        val travelling by lazy { GoalsData.travelling(ctx) }
        if (due(WEIGH, 4) && !travelling) {
            val last = last(ctx, figures)
            if (FoodWeeks.weighDue(weigh(ctx), today, last)) Notifier.once(ctx, WEIGH, today.toString()) {
                val (t, x) = FoodWeeks.weighText(today, last, FoodWeeks.guessOf(block))
                Notifier.post(ctx, Notifier.DAILY, WEIGH_ID, t, x, "FOOD", weighed(ctx), more = listOfNotNull(cadence(ctx, WEIGH_ID)))
            }
        }
        if (N.isOn(ctx, N.cat(SCALE)) && now.hour * 60 + now.minute >= N.alertsFrom(ctx)) FoodWeeks.scale(figures, block)
            ?.takeIf { ChronoUnit.DAYS.between(it.date, today) in 0..3 }?.let { m -> Notifier.once(ctx, SCALE, m.date.toString()) {
                val (t, x) = FoodWeeks.scaleText(m); Notifier.post(ctx, Notifier.DAILY, SCALE_ID, t, x, "FOOD") } }
        if (due(OVER, 6) && PhaseStore.profile(ctx) == PhaseNotify.Profile.NORMAL) FoodWeeks.over(figures, today, FoodWeeks.ownTargets(block, today, travelling))?.let { o ->
            val told = sp(ctx).getString("over_told", null)
            if (FoodWeeks.overAgain(told, today, o.kcal)) {
                Notifier.post(ctx, Notifier.DAILY, OVER_ID, "This week is over so far", o.text, "FOOD")
                sp(ctx).edit().putString("over_told", FoodWeeks.overTold(told, today, o.kcal)).apply()
            }
        }
        // Monday has its own summary
        if (today.dayOfWeek.value != 1 && due(GOOD, 10)) FoodWeeks.good(Goals.weightOf(figures, block), today)?.let { (t, x, key) ->
            Notifier.once(ctx, GOOD, key) { Notifier.post(ctx, Notifier.DAILY, GOOD_ID, t, x, "FOOD") } }
        if (due(GOAL, 6)) goal(ctx, today, block)
        if (due(CLOSE, 2) && today !in figures) Notifier.once(ctx, CLOSE, today.toString()) {
            Notifier.post(ctx, Notifier.DAILY, CLOSE_ID, "Close today in Cadence", FoodWeeks.closeText(FoodWeeks.open(figures.keys, today)), "FOOD", cadence(ctx, CLOSE_ID))
        }
        if (today.dayOfWeek.value == 1 && due(WEEK, 6)) Notifier.once(ctx, WEEK, today.toString()) {
            val w = FoodWeeks.week(figures, today.minusDays(1), today)
            val r = FoodWeeks.rows(figures, Goals.weightOf(figures, block), today, 2).firstOrNull { it.from == w.from }
            val (t, s) = FoodWeeks.summary(w, r?.change, r?.guess ?: false)
            val one = if (N.isOn(ctx, N.cat(ONE))) FoodWeeks.oneThing(w, last(ctx, figures), today, travelling) else null
            Notifier.post(ctx, Notifier.DAILY, WEEK_ID, t, listOfNotNull(s, one).joinToString(" "), "FOOD")
        }
    }

    /** Only when Cadence itself says the goal doesn't fit; never in the days around a race. */
    private fun goal(ctx: Context, today: LocalDate, goal: JSONObject?) {
        val (t, s, key) = FoodWeeks.noFit(goal) ?: return
        if (PhaseStore.profile(ctx) != PhaseNotify.Profile.NORMAL || !FoodWeeks.tellAgain(sp(ctx).getString("goal_told", null), key, today)) return
        Notifier.post(ctx, Notifier.DAILY, GOAL_ID, t, s, "FOOD", cadence(ctx, GOAL_ID))
        sp(ctx).edit().putString("goal_told", "$key#$today").apply()
    }

    fun weighedOn(ctx: Context, d: LocalDate) = last(ctx, FoodUi.load(ctx).figures)?.isBefore(d) == false
    fun closed(ctx: Context, d: LocalDate) = d in FoodUi.load(ctx).figures
    /** The buttons again, for a notice that comes back. */
    fun actions(ctx: Context, id: Int): List<Notification.Action> = when (id) { WEIGH_ID -> listOfNotNull(weighed(ctx), cadence(ctx, id)); CLOSE_ID -> listOfNotNull(cadence(ctx, id)); else -> emptyList() }

    private fun weighed(ctx: Context): Notification.Action = Notification.Action.Builder(null, "Weighed in",
        PendingIntent.getBroadcast(ctx, 1707, Intent(ctx, FoodAlertReceiver::class.java).setAction("food.weighed").putExtra("id", WEIGH_ID), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()
    private fun cadence(ctx: Context, id: Int): Notification.Action? = link(ctx)?.let { l ->
        Notification.Action.Builder(null, "Open Cadence", PendingIntent.getActivity(ctx, 1720 + id, openIntent(l), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build() }
}

/** The weigh-in alert's button: only remembered on this phone, nothing is written anywhere else. */
class FoodAlertReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) { "food.weighed" -> FoodAlerts.setWeighed(ctx, LocalDate.now()); else -> return }
        NoticeState.answered(ctx, FoodAlerts.WEIGH); NoticeOrder.clear(ctx, intent.getIntExtra("id", FoodAlerts.WEIGH_ID), "you weighed in"); NoticeOrder.fold(ctx)
    }
}
