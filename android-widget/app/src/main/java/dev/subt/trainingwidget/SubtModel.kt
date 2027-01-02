package dev.subt.trainingwidget

/**
 * What a SubT pace is worth in races, and the other way round. The times come from Jack Daniels' formula ([Vdot]); the only thing
 * taken from you is [RATIO]: how much slower your SubT was than the formula's threshold pace when you ran your 5K best.
 * Progress is a steady number of seconds per km a month (no quick phase at the start).
 */
object SubtModel {
    /** Threshold effort as a share of VDOT. */
    private const val T_SHARE = 0.88
    /** SubT pace ÷ threshold pace without a race to measure it from: a little easier than threshold. */
    const val RATIO_DEFAULT = 1.06
    /** A marathon "adjusted to your bests" comes out this much slower than your half says. */
    const val FM_EXTRA = 1.02
    private val METRES = mapOf(1 to 5000.0, 2 to 21097.5, 3 to 42195.0)

    /** Your SubT pace ÷ the threshold pace of your 5K best, at the time of that best. */
    @Volatile var RATIO = RATIO_DEFAULT
    /** The same from your half best; used for half and marathon only when [ADJUSTED]. */
    @Volatile var RATIO_HALF: Double? = null
    /** false: plain VDOT times from the 5K level. true: half and marathon from your own half best. */
    @Volatile var ADJUSTED = false
    /** The 5K everything is measured from (your best, or a recent one when the best is old). */
    @Volatile var BASIS: Pb? = null
    /** Your PBs: predictions are never shown slower than a time you've already run. */
    @Volatile var PB5K: Double? = null
    @Volatile var PBHM: Double? = null
    @Volatile var PBFM: Double? = null

    /** A 5K best older than this is out of date: the fastest 5K since then is used. */
    const val OLD_DAYS = 183L

    /** Your 5K best, unless it is over [OLD_DAYS] old and there is a newer 5K. A best without a date is one you typed in: it counts. */
    fun basis(best: Pb?, recent: Pb?, today: java.time.LocalDate): Pb? {
        if (best?.date == null || best.date >= today.minusDays(OLD_DAYS).toString()) return best ?: recent
        return recent ?: best
    }

    /** Threshold pace (min/km) of a race result. */
    fun threshold(metres: Double, sec: Double): Double = Vdot.pace(Vdot.of(metres, sec), T_SHARE) / 60
    /** [subt] against the threshold pace of a result, kept within 0.98–1.20. */
    fun ratioFrom(idx: Int, sec: Double, subt: Double): Double = (subt / threshold(METRES.getValue(idx), sec)).coerceIn(0.98, 1.20)
    /** The VDOT whose threshold pace is [pace] min/km. */
    private fun vdotAt(pace: Double): Double { val v = 1000 / pace; return (-4.6 + 0.182258 * v + 0.000104 * v * v) / T_SHARE }
    /** The race level your SubT pace shows. */
    fun vdot(subt: Double): Double = vdotAt(subt / RATIO)

    /** Current SubT pace: your Settings value if entered, else the latest regular monthly median. */
    fun currentPace(ctx: android.content.Context): Double? =
        Prefs.subtOverride(ctx)
            ?: Prefs.subtReps(ctx)?.second?.let { SubtWorkouts.current(it)?.first }
            ?: Prefs.subt(ctx)?.months?.lastOrNull { !it.outlier }?.pace

    /** SubT when a best was set: the 28 days up to it, else that month; without a date, now. */
    fun subtAt(ctx: android.content.Context, date: String?): Double? {
        if (date == null) return currentPace(ctx)
        val end = runCatching { java.time.LocalDate.parse(date.take(10)) }.getOrNull()
        end?.let { e -> Prefs.subtReps(ctx)?.second?.let { SubtWorkouts.current(it, e)?.first } }?.let { return it }
        val months = Prefs.subt(ctx)?.months.orEmpty().filter { !it.outlier }
        return (months.lastOrNull { it.month <= date.take(7) } ?: months.firstOrNull())?.pace
    }

    /** Measures your SubT against your bests. Call before using the times. */
    fun calibrate(ctx: android.content.Context) {
        val pbs = Prefs.effectivePbs(ctx)
        PB5K = pbs.fiveK?.seconds; PBHM = pbs.half?.seconds; PBFM = null
        val b = basis(pbs.fiveK, pbs.fiveKRecent, java.time.LocalDate.now())
        BASIS = b
        val r5 = b?.let { p -> subtAt(ctx, p.date)?.let { ratioFrom(1, p.seconds, it) } }
        val rh = pbs.half?.let { p -> subtAt(ctx, p.date)?.let { ratioFrom(2, p.seconds, it) } }
        RATIO = r5 ?: rh ?: RATIO_DEFAULT
        RATIO_HALF = rh
        ADJUSTED = Prefs.raceAdjusted(ctx)
    }

    /** "Your SubT runs 9% slower than threshold pace." for the notes. */
    fun ratioText(): String = ((RATIO - 1) * 100).let { x -> "${Math.round(Math.abs(x))}% " + if (x >= 0) "slower" else "faster" }
    const val FLOOR = 3 + 20 / 60.0

    /** Seconds per km a month: [pre4] while SubT is slower than 4:00 /km, then [post4], then [elite] under 3:30. */
    data class Rates(val pre4: Double, val post4: Double, val elite: Double)
    val FAST = Rates(-3.0, -2.0, -0.8)
    val REAL = Rates(-2.0, -1.2, -0.4)
    val SLOW = Rates(-1.0, -0.6, -0.15)

    /** 5K goals from the page, in seconds. */
    val GOALS = listOf(22, 21, 20, 19, 18, 17, 16).map { "Sub-$it 5K" to it * 60.0 }

    private fun adjusted(idx: Int): Double? = if (ADJUSTED && idx != 1) RATIO_HALF else null
    private fun raw(idx: Int, subt: Double): Double {
        val r = adjusted(idx)
        return Vdot.time(vdotAt(subt / (r ?: RATIO)), METRES.getValue(idx)) * (if (r != null && idx == 3) FM_EXTRA else 1.0)
    }
    fun fiveK(subt: Double) = raw(1, subt).let { t -> PB5K?.let { minOf(t, it) } ?: t }
    fun half(subt: Double) = raw(2, subt).let { t -> PBHM?.let { minOf(t, it) } ?: t }
    fun full(subt: Double) = raw(3, subt).let { t -> PBFM?.let { minOf(t, it) } ?: t }

    fun requiredSubtFor5k(targetSec: Double): Double = requiredSubt(1, targetSec)

    /** SubT pace needed for a race time; [idx] 1 = 5K, 2 = HM, 3 = FM. */
    fun requiredSubt(idx: Int, targetSec: Double): Double {
        val r = adjusted(idx)
        return threshold(METRES.getValue(idx), targetSec / (if (r != null && idx == 3) FM_EXTRA else 1.0)) * (r ?: RATIO)
    }

    // ---- body weight

    /**
     * Pace scales with body mass to this power for fat-only weight change: about 0.7 % faster per 1 %
     * of body weight lost, roughly 2–3 s/km per kg at these paces (the common rule of thumb).
     */
    const val WEIGHT_EXP = 0.7

    data class WeightPlan(val label: String, val kgPerWeek: Double)
    val WEIGHT_PLANS = listOf(
        WeightPlan("Lose 1 kg/wk", -1.0), WeightPlan("Lose 0.5 kg/wk", -0.5), WeightPlan("Lose 0.1 kg/wk", -0.1),
        WeightPlan("Stable", 0.0), WeightPlan("Gain 0.1 kg/wk", 0.1),
    )

    /** Body weight after [months] on a plan, stopping at [goal] when losing (and capped at +8 kg when gaining). */
    fun weightAt(w0: Double, kgPerWeek: Double, months: Double, goal: Double): Double {
        val w = w0 + kgPerWeek * months * 4.345
        return if (kgPerWeek < 0) maxOf(w, minOf(goal, w0)) else minOf(w, w0 + 8)
    }

    fun weightFactor(w0: Double, w: Double) = Math.pow(w / w0, WEIGHT_EXP)

    /** Training-model path with the weight plan applied month by month. */
    fun pathWithWeight(start: Double, r: Rates, months: Int, w0: Double?, kgPerWeek: Double, goal: Double): List<Double> {
        val base = path(start, r, months)
        if (w0 == null || kgPerWeek == 0.0) return base
        return base.mapIndexed { m, p -> maxOf(FLOOR, p * weightFactor(w0, weightAt(w0, kgPerWeek, m.toDouble(), goal))) }
    }

    /** Monthly SubT pace path from [start], index = months from now. */
    fun path(start: Double, r: Rates, months: Int = 36): List<Double> {
        val out = mutableListOf(start)
        var cur = start
        repeat(months) {
            val rate = when {
                cur > 4.0 -> r.pre4
                cur > 3.5 -> r.post4
                else -> r.elite
            }
            cur = maxOf(cur + rate / 60.0, FLOOR)
            out += cur
        }
        return out
    }

    /** Sub-3 marathon (2:59:59). */
    const val SUB3 = 2 * 3600 + 59 * 60 + 59.0

    fun arrival(path: List<Double>, target: Double): Int? = path.indexOfFirst { it <= target }.takeIf { it >= 0 }

    fun time(sec: Double): String {
        val s = Math.round(sec).toInt()
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }
}
