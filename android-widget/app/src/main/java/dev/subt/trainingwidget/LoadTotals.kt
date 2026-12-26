package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * The day and week Load / time follow intervals.icu's own totals. Activities that reach intervals.icu through Strava (Hevy, Peloton) come back
 * from the API as empty stubs (no load, no time, no sport) although intervals.icu counts them. Its athlete-summary gives the day (or week)
 * totals its calendar shows, also per sport; what the visible activities don't account for belongs to the hidden ones, so each gets its
 * sport, time and load. Two hidden ones that can't be told apart share it and are marked "(est.)".
 */
object LoadTotals {
    /** One sport's part of a day or week in intervals.icu's athlete-summary ("Run", "Ride", "Walk", "Workout": gym). */
    data class Cat(val name: String, val count: Int, val load: Int, val secs: Int)

    /** Load and moving time (s) of a day or week as intervals.icu reports it, and per sport ([cats], empty when not known). */
    data class Tot(val load: Int, val secs: Int, val cats: List<Cat> = emptyList())

    /** Counted by intervals.icu, but nothing in the activity list for it. */
    const val OTHER_NAME = "Activity"
    const val EST = " (est.)"
    /** intervals.icu's summary group for gym sessions. */
    const val GYM_CAT = "Workout"

    /** When the Hevy workouts started (set by the app): tells a hidden gym session from another hidden activity that day. */
    @Volatile var hevyStarts: (() -> List<Instant>)? = null

    fun mondayOf(date: String): String =
        runCatching { LocalDate.parse(date).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toString() }.getOrDefault(date)

    /** intervals.icu's summary group of a sport. */
    fun catOf(type: String): String = when {
        type.contains("Run", true) -> "Run"
        type.contains("Ride", true) -> "Ride"
        type.contains("Walk", true) -> "Walk"
        type.contains("Weight", true) || type.equals("Workout", true) || type.equals("Yoga", true) || type.equals("Pilates", true) -> GYM_CAT
        else -> type
    }

    /** What a hidden activity of a group is called, and the sport it counts as (a gym session is WeightTraining, as Hevy sends it). */
    private fun nameOf(cat: String) = if (cat == GYM_CAT) "Gym" else cat
    private fun typeOf(cat: String) = if (cat == GYM_CAT) "WeightTraining" else cat

    private fun isStub(w: Workout) = GymLink.isStravaId(w.activityId) && w.load <= 0

    /** intervals.icu rounds each activity's Fitness load, then adds them up (checked against its day totals). */
    private fun rounded(w: Workout, factors: Map<String, LoadFactors.F>) = Math.round(LoadFactors.fit(w, factors)).toInt()

    /** The sport group of each stub in [stubs] (null: can't be told), when the hidden activities of [cats] add up to exactly these stubs. */
    private fun assign(items: List<Workout>, stubs: List<Int>, visible: List<Int>, cats: List<Cat>): Map<Int, String?> {
        val left = LinkedHashMap<String, Int>()
        for (c in cats) (c.count - visible.count { catOf(items[it].type) == c.name }).let { if (it > 0) left[c.name] = it }
        if (left.values.sum() != stubs.size) return emptyMap()
        val out = HashMap<Int, String?>()
        val starts = if (left.size > 1) runCatching { hevyStarts?.invoke() }.getOrNull().orEmpty() else emptyList()
        for (i in stubs) {
            val w = items[i]
            val c = when {
                w.type.isNotBlank() -> catOf(w.type)
                starts.any { GymLink.sameStart(w, it) } -> GYM_CAT
                else -> null
            } ?: continue
            if ((left[c] ?: 0) > 0) { out[i] = c; left[c] = left.getValue(c) - 1 }
        }
        val open = left.filterValues { it > 0 }.keys
        for (i in stubs) if (i !in out) out[i] = open.singleOrNull()
        return out
    }

    /**
     * [items] with the done sessions of each bucket in [totals] brought up to intervals.icu's total. [bucketOf] maps a date to its key in
     * [totals] (the date itself for daily totals, the Monday for weekly ones). [dayFit]: intervals.icu's exact Fitness load of finished days
     * (wellness ctlLoad); on a day with one hidden activity it gives that activity's own load. Otherwise the shortfall is shared evenly by
     * the bucket's hidden ones (of the same sport, when it is known). With none, it is a new "Activity" on the bucket's first date.
     */
    fun reconcile(items: List<Workout>, totals: Map<String, Tot>, bucketOf: (String) -> String = { it },
                  factors: Map<String, LoadFactors.F> = LoadFactors.current, dayFit: Map<String, Double> = emptyMap()): List<Workout> {
        if (totals.isEmpty()) return items
        val out = items.toMutableList()
        val extra = mutableListOf<Workout>()
        for ((key, tot) in totals) {
            val idx = out.indices.filter { out[it].status == WorkoutStatus.DONE && bucketOf(out[it].date) == key }
            val stubs = idx.filter { isStub(out[it]) }
            val visible = idx - stubs.toSet()
            if (stubs.isEmpty()) {
                val dl = tot.load - visible.sumOf { rounded(out[it], factors) }
                val ds = tot.secs - visible.sumOf { out[it].seconds }
                if (dl >= 1 || ds >= 60) {
                    val date = idx.map { out[it].date }.minOrNull() ?: key
                    extra += Workout(OTHER_NAME, "", maxOf(0, ds), maxOf(0, dl), 0.0, WorkoutStatus.DONE, date)
                }
                continue
            }
            val cat = if (tot.cats.isEmpty()) emptyMap() else assign(out, stubs, visible, tot.cats)
            for (i in stubs) cat[i]?.let { c -> if (out[i].type.isBlank()) out[i] = out[i].copy(name = nameOf(c), type = typeOf(c)) }
            fun factor(i: Int) = LoadFactors.of(GymLink.stubType(out[i]), factors).ctl.takeIf { it > 0 } ?: 1.0

            // a finished day with one hidden activity: its load exactly, from intervals.icu's own unrounded day load
            val exact = HashSet<Int>()
            for (i in stubs) {
                val fit = dayFit[out[i].date] ?: continue
                if (stubs.count { out[it].date == out[i].date } != 1) continue
                val rest = fit - visible.filter { out[it].date == out[i].date }.sumOf { LoadFactors.fit(out[it], factors) }
                if (rest < -0.05) continue
                out[i] = out[i].copy(load = Math.round(rest / factor(i)).toInt()); exact += i
            }

            // the rest share what is left, per sport when it is known. A stub's time is a stand-in: it gives way to intervals.icu's.
            var loadLeft = tot.load - visible.sumOf { rounded(out[it], factors) } - exact.sumOf { rounded(out[it], factors) }
            var secsLeft = tot.secs - visible.sumOf { out[it].seconds }
            val groups = stubs.groupBy { cat[it] }.entries.sortedBy { it.key == null }
            for ((c, members) in groups) {
                val open = members.filter { it !in exact }
                val t = c?.let { n -> tot.cats.firstOrNull { it.name == n } }
                val seen = if (c == null) emptyList() else visible.filter { catOf(out[it].type) == c }
                val gap = (if (t != null) t.load - (seen + members.filter { it in exact }).sumOf { rounded(out[it], factors) } else loadLeft).coerceAtLeast(0)
                val secs = (if (t != null) t.secs - seen.sumOf { out[it].seconds } else secsLeft).coerceAtLeast(0)
                loadLeft -= if (open.isEmpty()) 0 else gap
                secsLeft -= secs
                open.forEachIndexed { k, i ->
                    val share = gap / open.size + (if (k < gap % open.size) 1 else 0)
                    out[i] = out[i].copy(load = Math.round(share / factor(i)).toInt())
                }
                members.forEachIndexed { k, i ->
                    out[i] = out[i].copy(seconds = secs / members.size + (if (k == 0) secs % members.size else 0))
                    // shared, so an estimate: said on the hidden ones that have no name of their own
                    if (members.size > 1 && i !in exact && tot.cats.isNotEmpty() && out[i].eventId == null && !out[i].name.endsWith(EST))
                        out[i] = out[i].copy(name = out[i].name.ifBlank { OTHER_NAME } + EST)
                }
            }
        }
        return (out + extra).sortedBy { it.date }
    }

    /** Sum of the done sessions' load in [items] (one per week, say), as the Week header shows it. */
    fun doneLoad(items: List<Workout>): Int = LoadFactors.sum(items.filter { it.status == WorkoutStatus.DONE })
}
