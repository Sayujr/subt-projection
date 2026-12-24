package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/**
 * The exact place for a day: your stay at a trip stop (searched, "where I am now", or a dropped pin), an earlier stay in the same city
 * reused, or the live location you switched on. Kept on this phone only and never logged.
 *
 * Only weather lookups and the route finder ever see it, and only rounded: the weather gets [weatherLat] / [weatherLon] (2 decimals,
 * about 1 km), the route finder rounds its requests to 3 decimals ([RouteReq]).
 */
data class Stay(val lat: Double, val lon: Double, val label: String, val source: Source, val reusedFrom: Travel.Stop? = null) {
    enum class Source { SAVED, REUSED, LIVE }

    val ll: LL get() = LL(lat, lon)
    val weatherLat: Double get() = LocRules.round2(lat)
    val weatherLon: Double get() = LocRules.round2(lon)
}

object Stays {
    const val HOME = "home"

    // ================================================================ pure

    /** "Town A, CA" and "town a" are the same city. */
    fun sameCity(a: String, b: String): Boolean =
        Travel.splitCity(a).first.trim().equals(Travel.splitCity(b).first.trim(), ignoreCase = true)

    /**
     * The stay for [stop]: its own saved stay, else the nearest EARLIER stop of [trip] in the same city that has one (reused), else null
     * (the city centre is used). [saved] reads a stop's own saved stay (place, label). [centre]: you chose "Use city centre" for that
     * stop, so nothing is reused for it.
     */
    fun resolve(trip: Travel.Trip?, stop: Travel.Stop, saved: (Travel.Stop) -> Pair<LL, String>?): Stay? = resolve(trip, stop, { false }, saved)

    fun resolve(trip: Travel.Trip?, stop: Travel.Stop, centre: (Travel.Stop) -> Boolean, saved: (Travel.Stop) -> Pair<LL, String>?): Stay? {
        if (centre(stop)) return null
        saved(stop)?.let { (ll, label) -> return Stay(ll.lat, ll.lon, label, Stay.Source.SAVED) }
        val earlier = trip?.stops.orEmpty()
            .filter { it.from.isBefore(stop.from) && sameCity(it.city, stop.city) }
            .sortedByDescending { it.from }
        for (e in earlier) {
            val s = saved(e) ?: continue
            return Stay(s.first.lat, s.first.lon, s.second, Stay.Source.REUSED, e)
        }
        return null
    }

    /** "3–5 Mar", "8 Mar", "27 Feb–2 Mar". */
    fun rangeLabel(from: LocalDate, to: LocalDate): String {
        fun mon(d: LocalDate) = d.month.getDisplayName(TextStyle.SHORT, Locale.UK).take(3)
        return when {
            from == to -> "${from.dayOfMonth} ${mon(from)}"
            from.month == to.month && from.year == to.year -> "${from.dayOfMonth}–${to.dayOfMonth} ${mon(to)}"
            else -> "${from.dayOfMonth} ${mon(from)}–${to.dayOfMonth} ${mon(to)}"
        }
    }

    /** The line under a stop on the Travel page. */
    fun statusLine(stay: Stay?): String = when (stay?.source) {
        null -> "City centre · Set exact stay ›"
        Stay.Source.SAVED -> "Exact: ${stay.label}"
        Stay.Source.REUSED -> stay.reusedFrom?.let { "Same as ${rangeLabel(it.from, it.to)} ✓ (reused)" } ?: "Exact: ${stay.label} (reused)"
        Stay.Source.LIVE -> "Live location (for now)"
    }

    // ---------------------------------------------------------------- the live-location override

    /**
     * "Use live location now": one fix, taken on [setOn], tied to the place in effect then ([anchor]: a stop's key, or [HOME]). It applies on
     * [setOn] and later while the same place is in effect, so it ends by itself when the next stop starts (or you get home), or when
     * you switch it off.
     */
    data class Live(val lat: Double, val lon: Double, val setOn: LocalDate, val anchor: String) {
        fun toJson(): String = JSONObject().put("la", lat).put("lo", lon).put("d", setOn.toString()).put("a", anchor).toString()

        companion object {
            fun fromJson(s: String?): Live? = if (s.isNullOrBlank()) null else runCatching {
                val o = JSONObject(s)
                Live(o.getDouble("la"), o.getDouble("lo"), LocalDate.parse(o.getString("d")), o.getString("a"))
            }.getOrNull()
        }
    }

    /** The key of a place for the override: the stop's key, or [HOME] for no stop. */
    fun anchorOf(stop: Travel.Stop?): String = stop?.let { RouteStore.stopKey(it) } ?: HOME

    /** Whether [live] applies on [date], when the place in effect that day is [anchorOnDate]. */
    fun liveApplies(live: Live?, date: LocalDate, anchorOnDate: String): Boolean =
        live != null && !date.isBefore(live.setOn) && live.anchor == anchorOnDate

    /** "until Town B starts (6 Mar)", "until your trip starts (3 Mar)", "until you switch it off". */
    fun liveUntil(live: Live, trip: Travel.Trip?): String {
        if (live.anchor == HOME) {
            val first = trip?.stops?.minByOrNull { it.from }?.takeIf { it.from.isAfter(live.setOn) }
            return if (first != null) "until your trip starts (${rangeLabel(first.from, first.from)})" else "until you switch it off"
        }
        val stops = trip?.stops.orEmpty()
        val cur = stops.firstOrNull { anchorOf(it) == live.anchor } ?: return "until the next stop starts"
        val next = stops.filter { it.from.isAfter(cur.from) }.minByOrNull { it.from } ?: return "until you're home"
        return "until ${Travel.splitCity(next.city).first} starts (${rangeLabel(next.from, next.from)})"
    }

    /** Expired: it no longer applies today and never will again (the place it was tied to is over). */
    fun liveExpired(live: Live?, today: LocalDate, anchorToday: String): Boolean = live != null && !liveApplies(live, today, anchorToday)

    /** [liveExpired] when more than one place is in effect today (a move day: the origin and the destination). */
    fun liveExpired(live: Live?, today: LocalDate, anchorsToday: Set<String>): Boolean =
        live != null && anchorsToday.none { liveApplies(live, today, it) }

    /**
     * The place "Use live location now" is tied to when switched on at [nowSec]: on a move day the destination once you've left
     * ([MoveSplit.destNow]; also on the first leg from home), else [rawStop] (the stop run windows follow that day, null = home).
     */
    fun liveAnchor(rawStop: Travel.Stop?, split: MoveSplit.Split?, nowSec: Long): String =
        if (split != null && MoveSplit.destNow(split, nowSec)) anchorOf(split.dest.stop) else anchorOf(rawStop)

    /** The places in effect on a day: the day's stop ([rawStop], null = home) and, on a move day, the destination too. */
    fun anchorsOn(rawStop: Travel.Stop?, split: MoveSplit.Split?): Set<String> =
        setOfNotNull(anchorOf(rawStop), split?.let { anchorOf(it.dest.stop) })

    /** The override after a re-read itinerary moved its stop to a new key ([moves]: old key → new key); unchanged otherwise. */
    fun remapLive(live: Live, moves: Map<String, String>): Live = moves[live.anchor]?.let { live.copy(anchor = it) } ?: live

    // ================================================================ on the phone

    private fun sp(ctx: Context) = ctx.getSharedPreferences("stays", Context.MODE_PRIVATE)
    private const val K_LIVE = "live"

    /** The stop's own saved stay (Travel page or Where to run, same storage). */
    private fun savedOf(ctx: Context, s: Travel.Stop): Pair<LL, String>? = RouteStore.stay(ctx, RouteStore.stopKey(s))?.let { it.ll to it.label }

    /** The saved or reused stay for [stop] (never the live location). */
    fun saved(ctx: Context, stop: Travel.Stop): Stay? =
        runCatching { resolve(TravelStore.trip(ctx), stop, { RouteStore.isCentre(ctx, RouteStore.stopKey(it)) }) { savedOf(ctx, it) } }.getOrNull()

    fun save(ctx: Context, stop: Travel.Stop, ll: LL, label: String) {
        RouteStore.saveStay(ctx, RouteStore.stopKey(stop), ll, label)
        changed(ctx)
    }

    /** "Use city centre": the stop's own stay goes, and an earlier stay in the same city is no longer reused for it. */
    fun clear(ctx: Context, stop: Travel.Stop) {
        RouteStore.useCentre(ctx, RouteStore.stopKey(stop))
        changed(ctx)
    }

    /** The move day split for [date] (the home zone as stored), or null when it isn't a move day. */
    private fun splitOn(ctx: Context, date: LocalDate): MoveSplit.Split? = runCatching {
        val t = TravelStore.trip(ctx) ?: return null
        if (!TravelStore.isTravelDay(ctx, date)) return null
        MoveSplit.of(t, date, TravelStore.homeZone(ctx))
    }.getOrNull()

    private fun rawStop(ctx: Context, date: LocalDate): Travel.Stop? = runCatching { TravelStore.rawStopFor(ctx, date) }.getOrNull()

    /** The live override, or null; an expired one is removed. */
    fun live(ctx: Context): Live? {
        val l = Live.fromJson(sp(ctx).getString(K_LIVE, null)) ?: return null
        val today = LocalDate.now()
        if (liveExpired(l, today, anchorsOn(rawStop(ctx, today), splitOn(ctx, today)))) {
            sp(ctx).edit().remove(K_LIVE).apply()
            return null
        }
        return l
    }

    /** Switches the override on at [ll] for the place in effect now (on a move day, the destination once you've left). */
    fun setLive(ctx: Context, ll: LL) {
        val today = LocalDate.now()
        val anchor = liveAnchor(rawStop(ctx, today), splitOn(ctx, today), System.currentTimeMillis() / 1000)
        sp(ctx).edit().putString(K_LIVE, Live(ll.lat, ll.lon, today, anchor).toJson()).apply()
        changed(ctx)
    }

    fun clearLive(ctx: Context) {
        sp(ctx).edit().remove(K_LIVE).apply()
        changed(ctx)
    }

    /** After a re-read itinerary moved stops to new keys: the override follows its stop. */
    fun remapLive(ctx: Context, moves: Map<String, String>) {
        if (moves.isEmpty()) return
        val l = Live.fromJson(sp(ctx).getString(K_LIVE, null)) ?: return
        val n = remapLive(l, moves)
        if (n != l) sp(ctx).edit().putString(K_LIVE, n.toJson()).apply()
    }

    /** The live override as a stay on [date] for the place [stop] (null = home), when it applies. */
    private fun liveFor(ctx: Context, stop: Travel.Stop?, date: LocalDate): Stay? {
        val l = live(ctx) ?: return null
        return if (liveApplies(l, date, anchorOf(stop))) Stay(l.lat, l.lon, "Live location", Stay.Source.LIVE) else null
    }

    /** The exact place for [stop] on [date]: the live override when it applies there, else its saved or reused stay, else null. */
    fun forStop(ctx: Context, stop: Travel.Stop, date: LocalDate): Stay? = liveFor(ctx, stop, date) ?: saved(ctx, stop)

    /**
     * The exact place for [date]: the stop run windows follow that day ([TravelStore.rawStopFor]; the origin on a move day) with its stay,
     * or the live override at home. Null = the city centre of the stop, or your home location from Settings.
     */
    fun forDate(ctx: Context, date: LocalDate): Stay? {
        val stop = runCatching { TravelStore.rawStopFor(ctx, date) }.getOrNull()
        return if (stop != null) forStop(ctx, stop, date) else liveFor(ctx, null, date)
    }

    /** After any change: run windows and the weather follow the new place. */
    private fun changed(ctx: Context) {
        runCatching { TravelStore.syncLocation(ctx) }.onFailure { DebugLog.error("stays: place change", it) }
    }
}
