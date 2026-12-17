package dev.subt.trainingwidget

import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.floor

/**
 * Walks from steps, one row per walk, pure (no Android), tested.
 *
 * The day's total stays the daily rule ([ProxyWalk]: steps − 3,000 − the steps of logged runs and walks, ÷ 110, rounded down): it is the CAP.
 * Health Connect's step records with their times split it into walks:
 *  1. the day's records are taken from Garmin Connect when it has any that day (else every origin), exact duplicates dropped, overlaps merged
 *     (where records overlap, the highest steps-per-second rate counts, never the sum: as Check steps does);
 *  2. a record of an hour or longer has no useful timing (Garmin may write hourly blocks or one record for the whole day): it isn't used
 *     for the split, so its steps end up in "Spread over the day";
 *  3. the timed steps are laid out per minute, the minutes of logged activities (start + moving time, 5 min either side) are taken out, and
 *     stretches of steady walking are found: minutes at [ACTIVE_SPM] steps a minute or more, joined across gaps under [GAP_MIN] minutes while the
 *     whole stretch still averages [ACTIVE_SPM]; a stretch counts from [MIN_STRETCH_MIN] minutes;
 *  4. a steady stretch of [MIN_STRETCH_MIN]+ minutes worth [WALK_MIN]+ walk minutes (steps ÷ 110, rounded down) is its own walk; the shorter
 *     bits are joined into one walk when they fall within a [WINDOW_MIN]-minute window (never across a walk of their own) and add up to
 *     [WALK_MIN]+ walk minutes; the rest goes to the spread walk;
 *  5. the walks never add up to more than the cap: if they would, each is scaled down (rounded down; one that drops under [WALK_MIN] min is
 *     left out); what the cap has beyond the walks, from [WALK_MIN] min, is one more walk "Spread over the day". No stretch (or no timed records) gives
 *     only the spread walk with the whole cap: the old one-walk-a-day behaviour.
 * Walks already added (or being added, or undone) and walks you skipped are not offered again; the ones offered fit in what the cap has left
 * after the walks already in intervals.icu. Never overcounted.
 */
object WalkSplit {
    /** A Health Connect record this long or longer has no useful timing: its steps go to the spread walk. */
    const val COARSE_SEC = 60 * 60L
    /** Steady walking: at least this many steps a minute (on average over a stretch). */
    const val ACTIVE_SPM = 60.0
    /** A stretch counts from this long. */
    const val MIN_STRETCH_MIN = 10
    /** A walk of its own (a steady stretch, joined short bits, or the spread rest) from this many minutes. */
    const val WALK_MIN = 10
    /** Short bits of walking within this many minutes are joined into one walk. */
    const val WINDOW_MIN = 3 * 60
    /** A pause this long (or longer) starts a new walk. */
    const val GAP_MIN = 15
    /** Logged activities are taken out with this much room either side (watch clocks, warm-up, cool-down). */
    const val PAD_MIN = 5
    /** The spread walk is written at 12:00, as the one-a-day walk always was. */
    const val SPREAD_AT_MIN = 12 * 60
    const val GARMIN = "com.garmin.android.apps.connectmobile"

    /** One piece of the day's merged timeline: seconds from local midnight [startSec, endSec) and the steps in it. */
    data class Piece(val startSec: Int, val endSec: Int, val steps: Double)

    /** The day's timed steps from Health Connect ([pieces], records under an hour, merged) and where they came from ([source]: "Garmin", "phone"…). */
    data class Timeline(val pieces: List<Piece>, val source: String)

    /** A stretch of steady walking: minutes of the day [startMin, endMin) and its steps. */
    data class Stretch(val startMin: Int, val endMin: Int, val steps: Int, val parts: Int = 1)

    /** One walk to add: timed ([startMin]..[endMin], minutes of the day) or spread over the day ([startMin] null). */
    data class Walk(val date: LocalDate, val startMin: Int?, val endMin: Int?, val minutes: Int, val source: String? = null, val parts: Int = 1) {
        val spread: Boolean get() = startMin == null
        val load: Int get() = ProxyWalk.load(minutes)
        /** How the walk is known on the phone (its record, a skip): "2026-12-14@455", or "2026-12-14@spread". */
        val key: String get() = key(date, startMin)
    }

    /** A walk the app wrote, or is writing, that day: [inForce] still in intervals.icu (or being written), [pending] the write's answer never came. */
    data class Mark(val startMin: Int?, val minutes: Int, val inForce: Boolean, val pending: Boolean = false)

    /** A walk you said no to: never offered again. */
    data class Skip(val date: LocalDate, val startMin: Int?, val endMin: Int?) {
        fun encode(): String = if (startMin == null) "$date@spread" else "$date@$startMin@${endMin ?: startMin}"
        companion object {
            fun of(w: Walk) = Skip(w.date, w.startMin, w.endMin)
            fun decode(s: String): Skip? = runCatching {
                val p = s.split('@')
                val d = LocalDate.parse(p[0])
                if (p[1] == "spread") Skip(d, null, null) else Skip(d, p[1].toInt(), p.getOrNull(2)?.toInt() ?: p[1].toInt())
            }.getOrNull()
        }
    }

    fun key(date: LocalDate, startMin: Int?): String = "$date@${startMin ?: "spread"}"

    // ---------------------------------------------------------------- Health Connect records → the day's timeline

    /** "phone" for the phone's own counter, "Health Connect" for anything else that isn't Garmin. */
    fun sourceName(origins: Collection<String>): String = when {
        GARMIN in origins -> "Garmin"
        origins.isNotEmpty() && origins.all { it == "android" || it.startsWith("com.android") || it.startsWith("com.google.android") || it.startsWith("com.sec.android") } -> "phone"
        else -> "Health Connect"
    }

    /**
     * The day's timeline from raw records (any days; only [date]'s part is used), or null when there is no timed record that day (none at all,
     * or only records of an hour or more). Garmin's records when it has any that day, else every origin.
     */
    fun timeline(date: LocalDate, raw: List<RawSteps>, zone: ZoneId = ZoneId.systemDefault()): Timeline? {
        val from = date.atStartOfDay(zone).toEpochSecond()
        val to = date.plusDays(1).atStartOfDay(zone).toEpochSecond()
        val inDay = raw.filter { it.count > 0 && it.endSec > from && it.startSec < to }.distinctBy { listOf(it.origin, it.startSec, it.endSec, it.count) }
        if (inDay.isEmpty()) return null
        val use = if (inDay.any { it.origin == GARMIN }) inDay.filter { it.origin == GARMIN } else inDay
        val timed = use.filter { it.endSec > it.startSec && it.endSec - it.startSec < COARSE_SEC }
        if (timed.isEmpty()) return null
        val cuts = (timed.flatMap { listOf(it.startSec.coerceIn(from, to), it.endSec.coerceIn(from, to)) }).distinct().sorted()
        val pieces = ArrayList<Piece>()
        for (i in 0 until cuts.size - 1) {
            val a = cuts[i]; val b = cuts[i + 1]
            if (b <= a) continue
            val rate = timed.filter { it.startSec <= a && it.endSec >= b }.maxOfOrNull { it.count.toDouble() / (it.endSec - it.startSec) } ?: continue
            if (rate <= 0.0) continue
            pieces += Piece((a - from).toInt(), (b - from).toInt(), rate * (b - a))
        }
        if (pieces.isEmpty()) return null
        return Timeline(pieces, sourceName(timed.map { it.origin }.toSet()))
    }

    // ---------------------------------------------------------------- the timeline → stretches of walking

    /** Steps per minute of the day (index = minute from local midnight), the [exclude] minute ranges ([start, end)) set to nothing. */
    fun perMinute(t: Timeline, exclude: List<Pair<Int, Int>> = emptyList()): DoubleArray {
        val n = maxOf(25 * 60, (t.pieces.maxOfOrNull { it.endSec } ?: 0) / 60 + 1)
        val per = DoubleArray(n)
        for (p in t.pieces) {
            val len = p.endSec - p.startSec
            if (len <= 0 || p.steps <= 0.0) continue
            val rate = p.steps / len
            var s = p.startSec
            while (s < p.endSec) {
                val m = s / 60
                val e = minOf(p.endSec, (m + 1) * 60)
                if (m in per.indices) per[m] += rate * (e - s)
                s = e
            }
        }
        for ((a, b) in exclude) for (m in a.coerceAtLeast(0) until b.coerceAtMost(n)) per[m] = 0.0
        return per
    }

    /**
     * The walks in [t] ([exclude]: logged activities' minutes taken out): each steady stretch of [MIN_STRETCH_MIN]+ minutes and [WALK_MIN]+ walk
     * minutes, and the shorter bits joined per [WINDOW_MIN]-minute window (when they add up to [WALK_MIN]+ walk minutes; [Stretch.parts] > 1).
     */
    fun stretches(t: Timeline, exclude: List<Pair<Int, Int>> = emptyList()): List<Stretch> {
        val per = perMinute(t, exclude)
        // runs of walking minutes
        val runs = ArrayList<IntArray>()
        var m = 0
        while (m < per.size) {
            if (per[m] >= ACTIVE_SPM) {
                val s = m
                while (m < per.size && per[m] >= ACTIVE_SPM) m++
                runs += intArrayOf(s, m)
            } else m++
        }
        fun sum(a: Int, b: Int): Double { var x = 0.0; for (i in a until b) x += per[i]; return x }
        // joined across short pauses while the whole stretch still averages a walk
        val out = ArrayList<Stretch>()
        var cur: IntArray? = null
        for (r in runs) {
            val c = cur
            if (c == null) { cur = r; continue }
            if (r[0] - c[1] < GAP_MIN && sum(c[0], r[1]) / (r[1] - c[0]) >= ACTIVE_SPM) cur = intArrayOf(c[0], r[1])
            else { out += Stretch(c[0], c[1], floor(sum(c[0], c[1]) + 1e-6).toInt()); cur = r }
        }
        cur?.let { out += Stretch(it[0], it[1], floor(sum(it[0], it[1]) + 1e-6).toInt()) }
        val own = out.filter { it.endMin - it.startMin >= MIN_STRETCH_MIN && it.steps / ProxyWalk.STEPS_PER_MIN >= WALK_MIN }
        val bits = out.filter { b -> own.none { it === b } }.sortedBy { it.startMin }
        return (own + joinBits(bits, own)).sortedBy { it.startMin }
    }

    /** Short [bits] joined: a window opens at a bit and takes the next ones ending within [WINDOW_MIN] minutes of its start (never across one of [own]). */
    fun joinBits(bits: List<Stretch>, own: List<Stretch>): List<Stretch> {
        val out = ArrayList<Stretch>()
        var i = 0
        while (i < bits.size) {
            val first = bits[i]
            var j = i + 1
            while (j < bits.size && bits[j].endMin - first.startMin <= WINDOW_MIN &&
                own.none { o -> o.startMin >= bits[j - 1].endMin && o.endMin <= bits[j].startMin }) j++
            val group = bits.subList(i, j)
            val steps = group.sumOf { it.steps }
            if (steps / ProxyWalk.STEPS_PER_MIN >= WALK_MIN) out += Stretch(first.startMin, group.last().endMin, steps, group.size)
            i = j
        }
        return out
    }

    /** Steps per quarter hour from [fromMin] to [toMin] (minutes of the day), for the small day graph. */
    fun quarters(t: Timeline, fromMin: Int = 6 * 60, toMin: Int = 22 * 60): IntArray {
        val per = perMinute(t)
        val n = (toMin - fromMin) / 15
        return IntArray(n) { q ->
            var sum = 0.0
            for (m in fromMin + q * 15 until fromMin + (q + 1) * 15) if (m in per.indices) sum += per[m]
            floor(sum + 1e-6).toInt()
        }
    }

    // ---------------------------------------------------------------- stretches → walks, capped by the daily rule

    /** Scales [walks] down so their minutes add up to at most [budget] (each rounded down; under [WALK_MIN] min left out). Unchanged when they fit. */
    fun fit(walks: List<Walk>, budget: Int): List<Walk> {
        if (budget < WALK_MIN) return emptyList()
        val sum = walks.sumOf { it.minutes }
        if (sum <= budget) return walks
        return walks.map { it.copy(minutes = (it.minutes.toLong() * budget / sum).toInt()) }.filter { it.minutes >= WALK_MIN }
    }

    /** Every walk of the day ([cap]: the daily rule's minutes): one per stretch, scaled to the cap, plus the rest as "Spread over the day". */
    fun plan(date: LocalDate, cap: Int?, stretches: List<Stretch>, source: String?): List<Walk> {
        if (cap == null || cap < WALK_MIN) return emptyList()
        val timed = fit(stretches.sortedBy { it.startMin }
            .map { Walk(date, it.startMin, it.endMin, it.steps / ProxyWalk.STEPS_PER_MIN, source, it.parts) }
            .filter { it.minutes >= WALK_MIN }, cap)
        val rest = cap - timed.sumOf { it.minutes }
        return if (rest >= WALK_MIN) timed + Walk(date, null, null, rest) else timed
    }

    private fun overlaps(a0: Int, a1: Int, b0: Int, b1: Int) = a0 < b1 && b0 < a1

    /** The walk of [all] that a walk starting at [startMin] lasting [minutes] is (overlapping times), else the spread walk (null start). */
    private fun same(w: Walk, startMin: Int?, endMin: Int?): Boolean =
        if (w.spread || startMin == null) w.spread && startMin == null
        else overlaps(w.startMin ?: 0, w.endMin ?: (w.startMin ?: 0) + 1, startMin, maxOf(endMin ?: startMin, startMin + 1))

    /**
     * The walks still to offer for the day: [plan] minus the walks the app wrote ([marks]: by key time; any pending write holds the whole day),
     * minus the app's walks found in intervals.icu ([appWalks]: start minute or null, minutes; one matching no timed walk counts as the spread
     * walk), minus [skips]; and they fit in what the cap has left after the walks already there.
     */
    fun offer(date: LocalDate, cap: Int?, stretches: List<Stretch>, source: String?, marks: List<Mark>, appWalks: List<Pair<Int?, Int>>, skips: List<Skip>): List<Walk> {
        if (marks.any { it.pending }) return emptyList()
        val all = plan(date, cap, stretches, source)
        if (all.isEmpty() || cap == null) return emptyList()
        val taken = HashSet<String>()
        fun take(startMin: Int?, endMin: Int?) {
            val hit = all.filter { same(it, startMin, endMin) }
            if (hit.isNotEmpty()) hit.forEach { taken += it.key }
            else all.firstOrNull { it.spread }?.let { taken += it.key }   // matches nothing timed: counted as the spread walk
        }
        for (m in marks) take(m.startMin, m.startMin?.let { it + maxOf(1, m.minutes) })
        val spreadMarked = marks.any { it.startMin == null }
        for ((s, min) in appWalks) {
            // the app's own spread walk (12:00, recorded here as the spread walk) is that one, even when a timed walk crosses noon
            val ownSpread = s == SPREAD_AT_MIN && spreadMarked && marks.none { m -> m.startMin != null && overlaps(m.startMin, m.startMin + maxOf(1, m.minutes), s, s + maxOf(1, min)) }
            if (s == null || ownSpread) take(null, null) else take(s, s + maxOf(1, min))
        }
        val used = maxOf(marks.filter { it.inForce }.sumOf { it.minutes }, appWalks.sumOf { it.second })
        val left = all.filter { it.key !in taken && skips.none { s -> s.date == date && same(it, s.startMin, s.endMin) } }
        return fit(left, cap - used)
    }

    /** The minute of the day of an intervals.icu start_date_local ("2026-12-14T07:35:00"), or null. */
    fun minuteOf(startLocal: String?): Int? {
        val s = startLocal ?: return null
        if (s.length < 16 || s[10] != 'T') return null
        val h = s.substring(11, 13).toIntOrNull() ?: return null
        val m = s.substring(14, 16).toIntOrNull() ?: return null
        return h * 60 + m
    }

    // ---------------------------------------------------------------- texts

    fun hhmm(min: Int): String = String.format(Locale.US, "%02d:%02d", Math.floorMod(min, 24 * 60) / 60, Math.floorMod(min, 24 * 60) % 60)

    /** The start rounded to 5 minutes. */
    fun round5(min: Int): Int = (min + 2) / 5 * 5

    /** "Walk ~07:40", or "Spread over the day". */
    fun title(w: Walk): String = when {
        w.startMin == null -> "Spread over the day"
        w.parts > 1 -> "Short walks ~${hhmm(round5(w.startMin))}–${hhmm(round5(w.endMin ?: w.startMin))}"
        else -> "Walk ~${hhmm(round5(w.startMin))}"
    }

    /** "walk 35m · load 5 · Garmin, 07:35–08:15", or "walk 23m · load 3 · no single walk". */
    fun sub(w: Walk): String = "walk ${Fmt.dur(w.minutes)} · load ${w.load} · " +
        if (w.startMin == null) "no single walk" else "${w.source ?: "Health Connect"}, " +
            (if (w.parts > 1) "${w.parts} short walks " else "") + "${hhmm(w.startMin)}–${hhmm(w.endMin ?: w.startMin)}"

    /** "Walk ~12:15 · skipped". */
    fun skippedTitle(w: Walk): String = "${title(w)} · skipped"

    /** "3 walks · load 11 not in intervals.icu". */
    fun header(walks: List<Walk>): String = "${walks.size} walk${if (walks.size == 1) "" else "s"} · load ${walks.sumOf { it.load }} not in intervals.icu"

    /** "Add all 3 · load 11". */
    fun addAll(walks: List<Walk>): String = "Add all ${walks.size} · load ${walks.sumOf { it.load }}"

    /** The Today pill: "Walks found: 3 · load 11 ›". */
    fun pill(walks: List<Walk>): String = "Walks found: ${walks.size} · load ${walks.sumOf { it.load }} ›"
}
