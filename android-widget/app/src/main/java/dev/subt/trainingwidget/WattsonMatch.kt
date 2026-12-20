package dev.subt.trainingwidget

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Which Garmin activity a Wattson run belongs to (pure, unit tested): the one whose time range (start to start + elapsed time) overlaps the
 * Wattson run's range (start to end) the most, with at least half of the shorter of the two overlapping. A range of no length (an old run
 * file without an end, an activity without an elapsed time) falls back to the old rule: starts within 2 minutes.
 */
object WattsonMatch {
    /** One activity: [id], [startMs] epoch ms, [elapsedSec] intervals.icu's elapsed_time (0 when unknown). */
    data class Act(val id: String, val startMs: Long, val elapsedSec: Long)

    /** At least this share of the shorter range must overlap. */
    const val MIN_SHARE = 0.5
    /** The fallback for a range of no length: starts within this many ms. */
    const val START_MS = 120_000L

    /** Overlap of [aStart]..[aEnd] and [bStart]..[bEnd] in ms (0 when they don't meet). */
    fun overlapMs(aStart: Long, aEnd: Long, bStart: Long, bEnd: Long): Long = max(0L, min(aEnd, bEnd) - max(aStart, bStart))

    /** The matching activity's id, or null when none qualifies. */
    fun match(runStartMs: Long, runEndMs: Long, acts: List<Act>): String? {
        val runLen = runEndMs - runStartMs
        var best: Act? = null; var bestOverlap = 0L; var bestGap = Long.MAX_VALUE
        for (a in acts) {
            val actEnd = a.startMs + a.elapsedSec.coerceAtLeast(0L) * 1000L
            val actLen = actEnd - a.startMs
            val gap = abs(a.startMs - runStartMs)
            if (runLen <= 0L || actLen <= 0L) {
                // no length to overlap: the old start-time rule, ranked after any real overlap
                if (gap <= START_MS && bestOverlap == 0L && gap < bestGap) { best = a; bestGap = gap }
                continue
            }
            val ov = overlapMs(runStartMs, runEndMs, a.startMs, actEnd)
            if (ov <= 0L || ov < MIN_SHARE * min(runLen, actLen)) continue
            if (ov > bestOverlap || (ov == bestOverlap && gap < bestGap)) { best = a; bestOverlap = ov; bestGap = gap }
        }
        return best?.id
    }
}
