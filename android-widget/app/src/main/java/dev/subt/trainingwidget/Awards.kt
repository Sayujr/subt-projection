package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate
import kotlin.math.max
import kotlin.math.roundToInt

/** Six badges from your goals. Once earned they stay, also when the days behind them are no longer on the phone. */
object Awards {
    enum class A(val title: String, val a: Int, val b: Int) {
        FULL("Full week", 0xFFE3001B.toInt(), 0xFFFF2F8E.toInt()), STEPS("Steps week", 0xFF00A0D8.toInt(), 0xFF00D8B8.toInt()), SUBT("SubT hour", 0xFFFF4B00.toInt(), 0xFFFFA500.toInt()),
        HOURS("12 hours", 0xFF1FA85A.toInt(), 0xFF34E5A0.toInt()), BED("Bed on time", 0xFF5A1EFF.toInt(), 0xFFA95CFF.toInt()), PACE("Sub-3 pace", 0xFF7E8AA3.toInt(), 0xFFC4CBD7.toInt()),
    }
    const val BED_NIGHTS = 5

    /** [times]: how often (weeks) or the most in a row (days); [last]: the latest time; [togo]: what is missing while it isn't earned. */
    data class Got(val a: A, val badge: String, val times: Int, val last: LocalDate?, val togo: String = "") {
        val earned: Boolean get() = times > 0
        val line: String get() = if (!earned) togo else when (a) {
            A.FULL -> "all rings, ${last?.let { Goals.dm(it) } ?: ""}"
            A.HOURS -> if (times == 1) "reached once" else "$times days in a row"
            A.PACE -> "SubT at goal pace"
            else -> if (times == 1) "in one week" else "$times times"
        }
    }

    /** [sub3]: the SubT pace a sub-3 needs (seconds a mile). Weeks count once they are over; what a running week has already reached counts too. */
    fun of(c: Goals.Calc, sub3: Double?, nowMin: Int? = null): List<Got> {
        val t = c.i.today; val mon = Goals.monday(t); val W = Goals.View.WEEK
        val firsts = (c.i.days.keys + c.i.steps.keys + c.i.beds.keys).minOrNull()?.let { Goals.monday(it) } ?: mon
        val weeks = generateSequence(maxOf(firsts, mon.minusWeeks(56))) { it.plusWeeks(1) }.takeWhile { !it.isAfter(mon) }.toList(); val done = weeks.filter { it < mon }
        fun sun(w: LocalDate) = w.plusDays(6)
        val big = c.i.order.filter { it != Goals.G.ALL }
        // a week whose days were never read, or with hardly any ring to judge, can't be a full one
        val full = done.filter { w -> w in c.i.days && big.map { c.ring(it, W, w) }.let { l -> Goals.allClosed(l) && l.count { !it.na } * 2 > l.size } }
        val now = Goals.closedCount(c.big(W, t)); val steps = done.filter { w -> Goals.span(w, sun(w)).count { it in c.i.steps } >= 6 && c.steps(W, w).closed }
        val avg = c.steps(W, t)
        val subt = weeks.filter { c.subtDone(it, sun(it)) >= 60 }; val sn = c.subtDone(mon, sun(mon)).roundToInt()
        val good = c.i.moves.filter { (d, m) -> m.count(if (d == t) nowMin else null) >= m.aim }.keys.sorted()
        var run = 0; var best = 0; var prev: LocalDate? = null
        for (d in good) { run = if (prev != null && Goals.span(prev.plusDays(1), d.minusDays(1)).all { c.i.moves[it]?.quiet == true }) run + 1 else 1; best = max(best, run); prev = d }
        val left = c.i.moves[t]?.let { it.aim - it.count(nowMin) } ?: Moves.AIM
        val g = c.i.bedGoal
        fun nights(w: LocalDate) = Goals.span(w, sun(w)).count { d -> g != null && c.i.beds[d]?.let { it <= g } == true }
        val bed = weeks.filter { nights(it) >= BED_NIGHTS }
        val p = c.i.pace?.now
        return listOf(
            Got(A.FULL, "${big.size}/${big.size}", full.size, full.lastOrNull()?.let { sun(it) }, "${now.first} of ${now.second} this week"),
            Got(A.STEPS, "10k", steps.size, steps.lastOrNull()?.let { sun(it) }, if (avg.na) "a week at your step goal" else avg.text + " now"),
            Got(A.SUBT, "60′", subt.size, subt.lastOrNull()?.let { sun(it) }, "${(60 - sn).coerceAtLeast(1)} min to go"),
            Got(A.HOURS, "12h", best, good.lastOrNull(), "$left ${if (left == 1) "hour" else "hours"} to go today"),
            Got(A.BED, "$BED_NIGHTS/7", bed.size, bed.lastOrNull()?.let { sun(it) }, if (g == null) "set a bedtime in Goals" else (BED_NIGHTS - nights(mon)).let { "$it ${if (it == 1) "night" else "nights"} to go" }),
            Got(A.PACE, "3h", if (p != null && sub3 != null && p <= sub3) 1 else 0, if (p != null && sub3 != null && p <= sub3) t else null,
                if (p == null || sub3 == null) "SubT at goal pace" else "${(p - sub3).roundToInt().coerceAtLeast(1)} s/mi to go"),
        )
    }

    /** What was earned before is never taken back. */
    fun merge(old: Got?, new: Got): Got = if (old == null || !old.earned) new else new.copy(times = max(old.times, new.times), last = listOfNotNull(old.last, new.last).maxOrNull())

    private fun sp(ctx: Context) = ctx.getSharedPreferences("awards", Context.MODE_PRIVATE)
    fun load(ctx: Context): List<Got> = A.entries.mapNotNull { a ->
        runCatching { sp(ctx).getString(a.name, null)?.let { JSONObject(it) }?.let { o -> Got(a, o.getString("b"), o.getInt("n"), o.optString("d").ifBlank { null }?.let { LocalDate.parse(it) }, o.optString("t")) } }.getOrNull() }
    fun update(ctx: Context) = update(ctx, Goals.Calc(GoalsData.inputs(ctx, GoalsStore.order(ctx, GoalsData.travelling(ctx), Goals.View.WEEK))))
    fun update(ctx: Context, c: Goals.Calc) {
        val sub3 = SubtModel.requiredSubt(3, SubtModel.SUB3); val old = load(ctx).associateBy { it.a }
        val now = java.time.LocalTime.now().let { it.hour * 60 + it.minute }
        val e = sp(ctx).edit()
        for (g in of(c, sub3, now)) merge(old[g.a], g).let { e.putString(g.a.name, JSONObject().put("b", it.badge).put("n", it.times).putOpt("d", it.last?.toString()).put("t", it.togo).toString()) }
        e.apply()
    }
}
