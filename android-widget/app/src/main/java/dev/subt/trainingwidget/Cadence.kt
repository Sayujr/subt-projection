package dev.subt.trainingwidget

import kotlin.math.roundToInt

/**
 * Run cadence in steps per minute (pure, no Android). intervals.icu keeps run cadence per foot, so steps per minute is that times two.
 * Colours: green at 174+ (the goal), amber 166–173, red under 166. Stretches under [WALK] spm are walking and are left out of averages.
 *
 * Trend points per run type: SubT = its work steps; Long = the run without warm-up, cool-down and recoveries; Easy = the whole run;
 * FatMax = steps whose bracketed power note is %FMP (not warm-up / cool-down / recovery). Time trials and races are left out.
 */
object Cadence {
    const val GOAL = 174
    const val AMBER = 166
    /** Under this many steps a minute a stretch is walking. */
    const val WALK = 140
    /** The cadence dot colour (same as the step detail's Cadence row). */
    const val COLOR = 0xFFC17BFF.toInt()

    /** Steps per minute from intervals.icu's per-foot cadence (null when missing or zero). */
    fun spm(perFoot: Double?): Int? = perFoot?.takeIf { it > 0 }?.let { (it * 2).roundToInt() }

    enum class Level { GOOD, WARN, BAD }
    fun level(spm: Int): Level = when { spm >= GOAL -> Level.GOOD; spm >= AMBER -> Level.WARN; else -> Level.BAD }
    fun color(spm: Int): Int = when (level(spm)) { Level.GOOD -> GymColors.GOOD; Level.WARN -> GymColors.WARN; Level.BAD -> GymColors.BAD }

    enum class Type(val label: String, val color: Int) {
        EASY("Easy", 0xFF3DD68C.toInt()), SUBT("SubT", 0xFFFF9F5A.toInt()), LONG("Long", 0xFF4EA1FF.toInt()), FATMAX("FatMax", 0xFF2DD4BF.toInt())
    }

    enum class Role { WARMUP, WORK, RECOVERY, COOLDOWN, OTHER }

    /** One step of a run: its role, length, average steps per minute and distance (m); [fmp]: its power note is %FMP. */
    data class Seg(val role: Role, val seconds: Int, val spm: Double?, val distance: Double = 0.0, val fmp: Boolean = false)

    /** A step of the workout page as a [Seg]. */
    fun seg(st: WorkoutDetail.Step): Seg = Seg(
        role = when (st.kind) {
            WorkoutDetail.Kind.WARMUP -> Role.WARMUP; WorkoutDetail.Kind.COOLDOWN -> Role.COOLDOWN; WorkoutDetail.Kind.RECOVERY -> Role.RECOVERY
            WorkoutDetail.Kind.WORK -> Role.WORK; else -> Role.OTHER
        },
        seconds = st.seconds, spm = st.cadence?.takeIf { it > 0 }?.let { it * 2 }, distance = st.distance,
        fmp = st.note?.label?.equals("FMP", ignoreCase = true) == true,
    )

    /** Steps that count: with cadence, longer than 0 s, and not walking. */
    private fun counted(segs: List<Seg>) = segs.filter { it.seconds > 0 && (it.spm ?: 0.0) >= WALK }

    /** Time-weighted steps per minute over [segs] (walking left out), or null. */
    fun average(segs: List<Seg>): Double? {
        val c = counted(segs)
        val t = c.sumOf { it.seconds }
        return if (t <= 0) null else c.sumOf { it.spm!! * it.seconds } / t
    }

    /** Lowest and highest step average over [segs] (walking left out), or null. */
    fun range(segs: List<Seg>): Pair<Double, Double>? {
        val c = counted(segs).mapNotNull { it.spm }
        return if (c.isEmpty()) null else c.min() to c.max()
    }

    /** Pace in min/mi over [segs] (walking left out), or null without distance. */
    fun paceMinMi(segs: List<Seg>): Double? {
        val c = counted(segs)
        val t = c.sumOf { it.seconds }; val m = c.sumOf { it.distance }
        return if (t <= 0 || m < 100) null else t / 60.0 / (m / 1609.344)
    }

    /** One run's value for one type: steps per minute, seconds it covers, pace (min/mi). */
    data class Pt(val spm: Double, val seconds: Int, val pace: Double?)

    /** The run type a run's name, date and length give (null for time trials and races). FatMax is not a run type: see [points]. */
    fun typeOf(name: String, date: String, seconds: Int, race: Boolean = false): Type? = when {
        race || Streaks.isTtName(name) -> null
        SubtWorkouts.isSubtWorkout(name) -> Type.SUBT
        Zones.isLong(name, date, seconds) -> Type.LONG
        else -> Type.EASY
    }

    /** The run's points: one for its type, and one for FatMax when it has %FMP steps. */
    fun points(name: String, date: String, seconds: Int, segs: List<Seg>, race: Boolean = false): Map<Type, Pt> {
        val type = typeOf(name, date, seconds, race) ?: return emptyMap()
        val ends = setOf(Role.WARMUP, Role.COOLDOWN, Role.RECOVERY)
        val main = when (type) {
            Type.SUBT -> segs.filter { it.role == Role.WORK }
            Type.LONG -> segs.filter { it.role !in ends }
            else -> segs.filter { it.role != Role.RECOVERY }
        }
        val out = LinkedHashMap<Type, Pt>()
        fun put(t: Type, s: List<Seg>) {
            val a = average(s) ?: return
            out[t] = Pt(a, counted(s).sumOf { it.seconds }, paceMinMi(s))
        }
        put(type, main)
        put(Type.FATMAX, segs.filter { it.fmp && it.role !in ends })
        return out
    }

    /** "8:05" for a pace in min/mi. */
    fun paceText(minPerMi: Double): String {
        var m = minPerMi.toInt(); var s = ((minPerMi - m) * 60).roundToInt()
        if (s == 60) { m++; s = 0 }
        return String.format(java.util.Locale.US, "%d:%02d", m, s)
    }
}
