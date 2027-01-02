package dev.subt.trainingwidget

import android.content.Context
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Last night against your own usual range: resting HR, HRV, sleep and breathing. One off is a normal night; two together are worth a word. */
object LastNight {
    const val ID = 208
    const val KEY = "last_night"
    /** Nights the usual range is made of, and the fewest it needs. */
    const val NIGHTS = 28
    const val LEAST = 10
    /** How far from the average is still usual (standard deviations). */
    const val WIDE = 1.5

    /** [worse]: +1 when high is the bad side, -1 when low is. [least]: the range is never narrower than this each way. */
    enum class Kind(val label: String, val worse: Int, val least: Double) {
        RHR("Resting HR", 1, 2.0), HRV("HRV", -1, 5.0), SLEEP("Sleep", -1, 0.5), BREATH("Breathing", 1, 0.5);
        fun text(v: Double): String = when (this) { RHR, HRV -> "${v.roundToInt()}"; SLEEP -> Fmt.dur((v * 60).roundToInt()); BREATH -> String.format(java.util.Locale.US, "%.1f", v) }
    }

    /** [value] null: no reading for this night. [lo]..[hi]: your usual range. */
    data class Sign(val kind: Kind, val value: Double?, val lo: Double?, val hi: Double?) {
        /** Outside the range on the side that matters (a lower resting HR or a longer night isn't counted). */
        val off: Boolean get() = value != null && lo != null && hi != null && (if (kind.worse > 0) value > hi else value < lo)
        val judged: Boolean get() = value != null && lo != null && hi != null
        /** 0 in the middle of the range, 1 at its upper edge, -1 at its lower one. */
        val place: Double? get() = if (!judged) null else (value!! - (lo!! + hi!!) / 2) / ((hi - lo) / 2)
        val words: String get() = "${kind.label} ${if (kind.worse > 0) "is high" else if (kind == Kind.SLEEP) "was short" else "is low"}"
        val range: String get() = "${kind.text(lo!!)}–${kind.text(hi!!)}"
    }
    data class Night(val signs: List<Sign>) {
        val off: List<Sign> get() = signs.filter { it.off }
        val judged: Int get() = signs.count { it.judged }
        val title: String get() = if (off.isEmpty()) "All as usual" else "${off.size} of $judged outside your usual"
        fun line(): String {
            val none = signs.filter { it.value == null }.map { it.kind.label }
            val a = when (off.size) {
                0 -> ""
                1 -> "${off[0].words}. One alone stays quiet; two together send one morning notice."
                else -> off.map { it.words }.let { it.dropLast(1).joinToString(", ") + " and " + it.last().let { w -> if (w.startsWith("HRV")) w else w.replaceFirstChar { c -> c.lowercase() } } } + "."
            }
            return listOf(a, if (none.isEmpty()) "" else "No ${none.joinToString(" or ") { if (it == "HRV") it else it.replaceFirstChar { c -> c.lowercase() } }} reading for last night.").filter { it.isNotEmpty() }.joinToString(" ")
        }
    }

    /** [days] in any order; null when today has no reading at all, or too little came before it. [rhr], [hrv]: what you typed in for today. */
    fun of(days: List<Day>, today: LocalDate, rhr: Double? = null, hrv: Double? = null): Night? {
        fun v(d: Day, k: Kind): Double? = when (k) { Kind.RHR -> d.rhr; Kind.HRV -> d.hrv; Kind.SLEEP -> d.sleepSecs?.div(3600)?.takeIf { it in 1.0..14.0 }; Kind.BREATH -> d.breath }
        val from = today.minusDays(NIGHTS.toLong()).toString(); val t = today.toString()
        val now = days.firstOrNull { it.date == t }; val past = days.filter { it.date >= from && it.date < t }
        val l = Kind.entries.map { k ->
            val own = when (k) { Kind.RHR -> rhr; Kind.HRV -> hrv; else -> null } ?: now?.let { v(it, k) }
            val b = past.mapNotNull { v(it, k) }
            if (b.size < LEAST) return@map Sign(k, own, null, null)
            val m = b.average(); val w = max(k.least, WIDE * sqrt(b.sumOf { (it - m) * (it - m) } / b.size))
            Sign(k, own, m - w, m + w)
        }
        return Night(l).takeIf { it.judged > 0 }
    }
    fun now(ctx: Context, today: LocalDate = LocalDate.now()): Night? = Prefs.snapshot(ctx)?.let { of(it.days, today, Prefs.rhrOverride(ctx), Prefs.hrvOverride(ctx)) }

    /** What today holds, said without asking for more. */
    fun advice(runs: List<Workout>): String {
        val w = runs.maxByOrNull { it.load } ?: return "No run planned today: a good day for it."
        val hard = SubtWorkouts.isSubtWorkout(w.name) || Streaks.isTtName(w.name)
        return "Today: ${w.name}${if (w.load > 0) ", load ${w.load}" else ""}. " + if (hard) "See how the warm-up feels; an easy run or another day is fine too." else "Keep it easy."
    }

    /** One notice in the morning, when two or more are off. */
    fun run(ctx: Context, now: LocalTime = LocalTime.now(), today: LocalDate = LocalDate.now()) {
        val N = NotifySettings; val c = N.cat(KEY)
        if (!N.isOn(ctx, c) || !N.inWindow(now, N.time(ctx, c), 5)) return
        val n = now(ctx, today) ?: return
        if (N.pauseNearRace(ctx) && N.pausingRace(today, Prefs.snapshot(ctx)?.races.orEmpty()) != null) return
        if (n.off.size < 2) return
        val runs = Prefs.snapshot(ctx)?.week.orEmpty().filter { it.date.take(10) == today.toString() && it.type.contains("Run", true) && it.status != WorkoutStatus.DONE }
        Notifier.once(ctx, KEY, today.toString()) {
            Notifier.post(ctx, NotifyChannels.channelFor(ID), ID, "Last night: ${n.title}",
                n.off.joinToString(" · ") { "${it.kind.label} ${it.kind.text(it.value!!)} (usual ${it.range})" } + "\n" + advice(runs), "RECOVERY")
        }
    }
}
