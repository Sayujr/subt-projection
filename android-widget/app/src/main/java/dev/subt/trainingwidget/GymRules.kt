package dev.subt.trainingwidget

import java.util.Locale
import kotlin.math.max

/**
 * Pure rules for the weight-based gym detail (backlog 3 Dec / 4 Dec): which sets are warm-ups, work or holds when Hevy doesn't say,
 * the progression rule per exercise, weight targets from history (or an estimate), and the weight-bar verdict.
 */
object GymRules {
    enum class ExKind { COMPOUND, BIG_LEG, SMALL }
    enum class Role { WARMUP, WORK, HOLD }

    private val BIG_LEG_KEYS = listOf("leg extension", "leg curl", "glute drive", "hip thrust", "glute bridge")

    fun kindOf(title: String): ExKind = when {
        Gym.liftOfExercise(title) != null -> ExKind.COMPOUND
        BIG_LEG_KEYS.any { title.lowercase(Locale.US).contains(it) } -> ExKind.BIG_LEG
        else -> ExKind.SMALL
    }

    /** The RPE the user typed, or null (SetLog.rpe falls back to 7 for judging; progression must not use that). */
    fun logged(s: Gym.SetLog): Double? = if (s.rpeAssumed) null else s.rpe

    // ---------------------------------------------------------------- set roles

    /**
     * Role of each set of one exercise on one day. Warm-up: marked warm-up in Hevy, or RPE logged at 6.5 or lower with a harder set after it,
     * or (no RPE, at the start of the exercise, under 85% of that day's top multi-rep weight). Everything else is work: heavy 1-2 rep
     * sets on a compound are top sets, and on other exercises a 1-rep (or timed) set is an isometric hold, judged against the hold target.
     */
    fun roles(sets: List<Gym.SetLog>, compound: Boolean): List<Role> {
        val topMulti = sets.filter { it.type != "warmup" && it.reps >= 2 }.maxOfOrNull { it.weightLb }
        val out = ArrayList<Role>()
        var atStart = true
        for ((i, s) in sets.withIndex()) {
            val lr = logged(s)
            val laterHard = (i + 1 until sets.size).any { j -> val t = sets[j]; val tl = logged(t); t.type != "warmup" && (tl == null || tl > 6.5) }
            val warm = s.type == "warmup" ||
                (lr != null && lr <= 6.5 && laterHard) ||
                (lr == null && atStart && topMulti != null && s.weightLb < 0.85 * topMulti)
            out += when {
                warm -> Role.WARMUP
                !compound && s.reps <= 1 -> Role.HOLD
                else -> Role.WORK
            }
            if (!warm) atStart = false
        }
        return out
    }

    class Split(val warm: List<Gym.SetLog>, val work: List<Gym.SetLog>, val holds: List<Gym.SetLog>)

    fun split(sets: List<Gym.SetLog>, compound: Boolean): Split {
        val r = roles(sets, compound)
        return Split(sets.filterIndexed { i, _ -> r[i] == Role.WARMUP }, sets.filterIndexed { i, _ -> r[i] == Role.WORK }, sets.filterIndexed { i, _ -> r[i] == Role.HOLD })
    }

    class Classified(val set: Gym.SetLog, val role: Role, val top: Boolean) {
        /** The set as the judge should see it: unmarked warm-ups become warm-ups. */
        val judged: Gym.SetLog get() = if (role == Role.WARMUP && !set.warmup) Gym.SetLog("warmup", set.weightLb, set.reps, logged(set), set.durationSec) else set
    }

    /** Every set with its role, and (compounds) whether it is a top set. */
    fun classify(sets: List<Gym.SetLog>, compound: Boolean): List<Classified> {
        val r = roles(sets, compound)
        val tops = if (compound) splitTop(sets.filterIndexed { i, _ -> r[i] == Role.WORK }).second else emptyList()
        return sets.mapIndexed { i, s -> Classified(s, r[i], tops.any { it === s }) }
    }

    /** The work sets at the top weight (back-off and drop sets leave progression alone). */
    fun topWeightSets(work: List<Gym.SetLog>): List<Gym.SetLog> {
        if (work.isEmpty()) return emptyList()
        val top = work.maxOf { it.weightLb }
        return work.filter { it.weightLb >= top - 0.75 }
    }

    /** A compound's rep sets and its top set(s): 1-2 reps, heavier than the 3+ rep sets by at least 4%. */
    fun splitTop(work: List<Gym.SetLog>): Pair<List<Gym.SetLog>, List<Gym.SetLog>> {
        val rep = work.filter { it.reps >= 3 }
        if (rep.isEmpty()) return work to emptyList()
        val base = rep.maxOf { it.weightLb }
        val tops = work.filter { it.reps <= 2 && it.weightLb >= base * 1.04 }
        return work.filter { it !in tops } to tops
    }

    // ---------------------------------------------------------------- progression

    const val DOUBLE_TOP = 10

    class Progress(val next: Double, val steps: Int, val why: String)

    private fun half(v: Double) = Math.rint(v * 2) / 2

    /**
     * The next weight after one session of a non-compound exercise (from its [work] sets, warm-ups and holds already left out).
     * Big leg machines with a logged RPE on the last top set: RIR 3 is +1 step, RIR 4+ is +2, else the same weight. Everything else, and any
     * exercise whose last top set has no logged RPE: double progression to 10 reps (every top set at 10+ is +1 step, +2 when the last was
     * RPE 7 or easier). Never a step down: the next weight is at least the heaviest weight lifted.
     */
    fun nextTarget(kind: ExKind, work: List<Gym.SetLog>, incLb: Double): Progress? {
        if (work.isEmpty() || kind == ExKind.COMPOUND) return null
        val top = work.maxOf { it.weightLb }
        val topSets = topWeightSets(work)
        val last = topSets.last()
        val lr = logged(last)
        val steps: Int
        val why: String
        if (kind == ExKind.BIG_LEG && lr != null) {
            val rir = 10.0 - lr
            steps = when { rir >= 3.5 -> 2; rir >= 2.5 -> 1; else -> 0 }
            why = "last set RIR ${Gym.n1(rir)} (target 2)"
        } else {
            val full = topSets.size >= 2 && topSets.all { it.reps >= DOUBLE_TOP }
            steps = if (!full) 0 else if (lr != null && lr <= 7.0) 2 else 1
            why = if (!full) "not every set reached $DOUBLE_TOP reps yet" else if (steps == 2) "all sets $DOUBLE_TOP+ reps, last set RPE ${Gym.n1(lr!!)}" else "all sets $DOUBLE_TOP+ reps"
        }
        return Progress(half(top + steps * incLb), steps, why)
    }

    // ---------------------------------------------------------------- targets from history

    class ExTarget(val weight: Double, val holdWeight: Double?, val estimated: Boolean, val basis: String, val step: Double, val reps: Int) {
        val lo: Double get() = weight - 5.0
    }

    /**
     * Weight target for [title] from its earlier sessions ([history], oldest first, each the exercise's logged sets of one day).
     * Null when there is no history (use [estimate]). The hold target is the heaviest hold of the latest session that had one.
     */
    fun targetFor(title: String, history: List<List<Gym.SetLog>>): ExTarget? {
        val kind = kindOf(title)
        if (kind == ExKind.COMPOUND) return null
        val splits = history.map { split(it, false) }
        val allWork = splits.flatMap { it.work }.map { it.weightLb }
        val step = Gym.learnIncrement(allWork)
        val hold = splits.lastOrNull { it.holds.isNotEmpty() }?.holds?.maxOf { it.weightLb }?.let { half(it) }
        var lastIdx = splits.indexOfLast { it.work.isNotEmpty() }
        // Never step down: a lighter latest session does not become the base, the session before it (the previous best) stays.
        if (lastIdx >= 0) {
            val prevIdx = (0 until lastIdx).lastOrNull { splits[it].work.isNotEmpty() }
            if (prevIdx != null && splits[lastIdx].work.maxOf { it.weightLb } < splits[prevIdx].work.maxOf { it.weightLb } - 0.5) lastIdx = prevIdx
        }
        if (lastIdx < 0) return if (hold != null) ExTarget(hold, hold, false, "holds only", step, 1) else null
        val work = splits[lastIdx].work
        val p = nextTarget(kind, work, step) ?: return null
        val reps = work.groupingBy { it.reps }.eachCount().entries.maxWithOrNull(compareBy<Map.Entry<Int, Int>>({ it.value }, { it.key }))?.key ?: 12
        return ExTarget(p.next, hold, false, p.why, step, reps)
    }

    private val STOP = setOf("machine", "cable", "barbell", "dumbbell", "seated", "standing", "the", "bar", "grip", "gold", "lying", "single", "arm")

    private fun tokens(t: String): Set<String> = t.lowercase(Locale.US).split(Regex("[^a-z]+")).filter { it.length > 2 && it !in STOP }.toSet()

    /** Closest exercise you have a target for (shared words, at least a third of them), as its title. */
    fun closest(title: String, known: Collection<String>): String? {
        val a = tokens(title)
        if (a.isEmpty()) return null
        return known.filter { it != title }.map { k -> k to tokens(k).let { b -> if (b.isEmpty()) 0.0 else a.intersect(b).size.toDouble() / a.union(b).size } }
            .filter { it.second >= 0.34 }.maxByOrNull { it.second }?.first
    }

    /** A target for an exercise with no history: the closest similar exercise's target, else a share of your bench / squat e1RM. Always "estimated". */
    fun estimate(title: String, known: Map<String, ExTarget>, e1rm: Map<Gym.Lift, Double>): ExTarget {
        val c = closest(title, known.keys)
        if (c != null) {
            val k = known.getValue(c)
            return ExTarget(k.weight, null, true, "estimated from $c", k.step, k.reps)
        }
        val kind = kindOf(title)
        val base = if (kind == ExKind.BIG_LEG) (e1rm[Gym.Lift.SQUAT] ?: 174.0) * 0.8 else (e1rm[Gym.Lift.BENCH] ?: 143.0) * 0.25
        return ExTarget(max(5.0, Gym.round5(base)), null, true, "estimated from your ${if (kind == ExKind.BIG_LEG) "squat" else "bench"} e1RM", 5.0, 12)
    }

    // ---------------------------------------------------------------- weight bar

    /** Green when the average is inside target-5..target and nothing is above the target; red when the max (or avg) is over; amber when under. */
    fun weightVerdict(avg: Double, mx: Double, target: Double): Gym.Verdict = when {
        mx > target + 0.5 || avg > target + 0.5 -> Gym.Verdict.RED
        avg < target - 5.0 - 0.5 -> Gym.Verdict.AMBER
        else -> Gym.Verdict.GREEN
    }

    fun weightWord(v: Gym.Verdict): String = when (v) { Gym.Verdict.GREEN -> "in range ✓"; Gym.Verdict.AMBER -> "under target"; Gym.Verdict.RED -> "over target"; Gym.Verdict.NONE -> "" }

    /** "RPE avg 8.5 · max 9 · hard", with a star when some sets had no RPE (7 assumed). */
    fun rpeText(avg: Double?, mx: Double?, assumed: Boolean, lo: Double, hi: Double): String {
        if (avg == null || mx == null) return "RPE not logged"
        val star = if (assumed) "*" else ""
        val word = when { avg > hi + 0.01 || mx > hi + 0.01 -> " · hard"; avg < lo - 0.01 -> " · easy"; else -> "" }
        fun f(v: Double) = Gym.n1(Math.rint(v * 10) / 10) + star
        return "RPE avg ${f(avg)} · max ${f(mx)}$word"
    }
}
