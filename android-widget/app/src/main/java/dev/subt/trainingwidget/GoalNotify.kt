package dev.subt.trainingwidget

import android.content.Context
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * How you stand towards sub-3, told after a SubT run (inside "Run done ✓ Gym next" when that goes out, else on its own), after a 5K test
 * or race, and once a month. Each at most once per run or month.
 */
object GoalNotify {
    const val TAB = "SUBT_GOAL"
    const val SUBT_ID = 205; const val TEST_ID = 206; const val MONTH_ID = 207

    fun check(ctx: Context) { subt(ctx); test(ctx); month(ctx) }

    // ---- pure words (tested)

    /** "2 s/mi ahead of the Nov 2030 line" per goal date, the reps and what is left this week. */
    fun subtText(s: GoalMath.Session, lines: List<GoalMath.Line>, left: Int?): Pair<String, String> {
        val a = lines.map { s.ahead(it) to it.to }
        val body = ArrayList<String>()
        body += "${s.minutes}' reps at ${Fmt.paceMi(s.run.pace)}." + a.drop(1).joinToString("") { " " + GoalMath.aheadText(it.first, it.second) + "." }
        if (left != null && left > 0) body += "$left min of SubT left this week."
        return "SubT done: ${GoalMath.aheadText(a[0].first, a[0].second).replaceFirstChar { it.lowercase() }}" to body.joinToString(" ")
    }
    fun testText(sec: Double, before: Double?, level: Double, likely: LocalDate?): Pair<String, String> {
        val d = before?.let { (it - sec).roundToInt() }
        return "5K ${SubtModel.time(sec)}" + (if (d == null) "" else if (d == 0) ": same as last time" else ": ${SubtModel.time(abs(d).toDouble()).let { if (abs(d) < 60) "${abs(d)} s" else it }} ${if (d > 0) "faster" else "slower"} than last time") to
            "Sub-3 level is ${SubtModel.time(level)}." + (likely?.let { " Likely sub-3: ${GoalMath.my(it)}." } ?: "")
    }
    fun monthText(g: GoalData.Goal): Pair<String, String> {
        val st = g.states(0)
        val each = g.signals.zip(st).joinToString(" · ") { (s, x) -> val n = s.name.removeSuffix(" pace").replace("Critical Power", "CP"); if (x == GoalMath.State.STALLED) "$n stalled since ${GoalMath.my(s.stalledSince!!)}" else "$n ${x.word}" }
        return "Sub-3 check: ${GoalMath.score(st)} for ${GoalMath.my(g.dates[0])}" to "$each.\nFor ${GoalMath.my(g.dates[1])}: ${GoalMath.score(g.states(1))}." + (g.likely?.let { " Likely: ${GoalMath.my(it)}." } ?: "")
    }

    // ---- checks

    private fun on(ctx: Context, key: String) = NotifySettings.cat(key).let { NotifySettings.isOn(ctx, it) }

    /** Today's SubT run not told yet: its id and words. */
    private fun today(ctx: Context): Triple<String, String, String>? {
        if (!on(ctx, "goal_subt")) return null
        val d = LocalDate.now().toString()
        val id = Prefs.subtReps(ctx)?.second.orEmpty().filter { it.date.take(10) == d }.map { it.activityId }.distinct().lastOrNull { Prefs.lastNotified(ctx, "goal_subt") != it } ?: return null
        val r = GoalData.run(ctx, id) ?: return null
        if (r.live.isEmpty()) return null
        val left = Prefs.snapshot(ctx)?.week.orEmpty().filter { it.status != WorkoutStatus.DONE && it.date >= d && it.type.contains("Run", true) && SubtWorkouts.isSubtWorkout(it.name) }.sumOf { TravelPlan.subtMinutes(it.name) }
        val (t, b) = subtText(r.session, r.live, left)
        return Triple(id, t, b)
    }
    /** For the "Run done" notice: the line to add under it. Counts as told. */
    fun lineForRunDone(ctx: Context): String? = runCatching { today(ctx) }.getOrNull()?.let { Prefs.setLastNotified(ctx, "goal_subt", it.first); it.second }

    private fun subt(ctx: Context) {
        val (id, t, b) = today(ctx) ?: return
        Notifier.once(ctx, "goal_subt", id) { Notifier.post(ctx, Notifier.channelFor(SUBT_ID), SUBT_ID, t, b, TAB) }
    }

    private fun test(ctx: Context) {
        if (!on(ctx, "goal_5k")) return
        val today = LocalDate.now(); val l = GoalData.fiveKs(ctx, today); val x = l.firstOrNull()?.takeIf { it.first >= today.minusDays(1) } ?: return
        if (Prefs.lastNotified(ctx, "goal_5k") == x.third) return
        val g = GoalData.of(ctx, today) ?: return
        val (t, b) = testText(x.second, l.getOrNull(1)?.second, Vdot.time(SubtModel.vdot(g.subt.need), 5000.0), g.likely)
        Notifier.once(ctx, "goal_5k", x.third) { Notifier.post(ctx, Notifier.channelFor(TEST_ID), TEST_ID, t, b, TAB) }
    }

    private fun month(ctx: Context) {
        val c = NotifySettings.cat("goal_month"); val today = LocalDate.now()
        if (!NotifySettings.isOn(ctx, c) || !MechMonthlyNotify.due(today, LocalTime.now(), NotifySettings.time(ctx, c), Prefs.lastNotified(ctx, "goal_month"))) return
        val g = GoalData.of(ctx, today) ?: return
        val (t, b) = monthText(g)
        Notifier.once(ctx, "goal_month", YearMonth.from(today).toString()) { Notifier.post(ctx, Notifier.channelFor(MONTH_ID), MONTH_ID, t, b, TAB) }
    }
}
