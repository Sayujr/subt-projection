package dev.subt.trainingwidget

import android.content.Context
import java.time.temporal.ChronoUnit

/**
 * Exact stays when the itinerary is read again. A stay is kept per stop key ("start date|city"), so a stop whose start date shifted
 * would lose it. Here a stop of the old trip is matched to the stop of the new trip in the same city whose dates overlap, and its stay
 * moves to the new key. Stays of stops that are no longer in the trip are deleted. Coordinates are never logged.
 */
object StayCarry {
    /** Days two stops share (0 when they don't overlap). */
    fun overlapDays(a: Travel.Stop, b: Travel.Stop): Long {
        val from = maxOf(a.from, b.from); val to = minOf(a.to, b.to)
        return if (to.isBefore(from)) 0L else ChronoUnit.DAYS.between(from, to) + 1
    }

    /**
     * Old key → new key for every old stop whose key is gone from [new] but that has a match there: the same city with overlapping
     * dates, the most shared days first, then the nearest start. A new stop that already had its own key in [old] (unchanged), or that
     * is already taken by another old stop, is never matched.
     */
    fun moves(old: List<Travel.Stop>, new: List<Travel.Stop>): Map<String, String> {
        val oldKeys = old.map { RouteStore.stopKey(it) }.toSet()
        val newKeys = new.map { RouteStore.stopKey(it) }.toSet()
        val taken = HashSet<String>()
        val out = LinkedHashMap<String, String>()
        for (o in old.sortedBy { it.from }) {
            val ok = RouteStore.stopKey(o)
            if (ok in newKeys || ok in out) continue
            val best = new.filter { n ->
                val nk = RouteStore.stopKey(n)
                nk !in oldKeys && nk !in taken && Stays.sameCity(o.city, n.city) && overlapDays(o, n) > 0
            }.sortedWith(compareByDescending<Travel.Stop> { overlapDays(o, it) }.thenBy { kotlin.math.abs(ChronoUnit.DAYS.between(o.from, it.from)) })
                .firstOrNull() ?: continue
            val nk = RouteStore.stopKey(best)
            taken += nk
            out[ok] = nk
        }
        return out
    }

    /** The saved stop keys ([saved]) that belong to no stop of [new] once [moves] are done: to delete. */
    fun orphans(saved: Collection<String>, new: List<Travel.Stop>, moves: Map<String, String>): Set<String> {
        val newKeys = new.map { RouteStore.stopKey(it) }.toSet()
        return saved.filter { it !in newKeys && it !in moves.keys }.toSet()
    }

    /** On the phone: carries the stays from [old] to [new], moves the live override with its stop, deletes orphaned stays. */
    fun apply(ctx: Context, old: List<Travel.Stop>, new: List<Travel.Stop>) {
        val mv = moves(old, new)
        for ((from, to) in mv) RouteStore.moveStop(ctx, from, to)
        runCatching { Stays.remapLive(ctx, mv) }
        val gone = orphans(RouteStore.stayKeys(ctx), new, mv)
        for (k in gone) RouteStore.dropStop(ctx, k)
        if (mv.isNotEmpty() || gone.isNotEmpty()) DebugLog.decision(ctx, "stays: ${mv.size} carried to new dates, ${gone.size} removed (stop no longer in the trip)")
    }
}
