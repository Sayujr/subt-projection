package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate

/**
 * An address in the trip note ("… Town A hotel @ 1 Example Street, Town A") sets that stop's exact stay. It is looked up as in "Search
 * address" (the phone first, then OpenStreetMap), once per address. The newest wins: a new or changed address in the note replaces
 * what was set before; a stay you set by hand after that stays until the note's address changes again.
 * The address and its place are never logged.
 */
object NoteStay {
    const val LABEL = "your stay (trip note)"
    /** A result further than this from the town is a wrong match and isn't used. */
    const val MAX_KM = 60.0
    private const val K = "note_stays"
    private const val RETRY_MS = 15 * 60_000L
    private val tried = HashMap<String, Long>()

    private fun sp(ctx: Context) = ctx.getSharedPreferences("travel", Context.MODE_PRIVATE)

    /** Whether the note's address is to be used: new or changed, or already used but its stay is gone (and you didn't choose the city centre). */
    fun wanted(address: String?, usedBefore: Int?, stayLabel: String?, centre: Boolean): Boolean =
        !address.isNullOrBlank() && (usedBefore != address.trim().hashCode() || (stayLabel == null && !centre))

    /** The first place found close enough to the town. */
    fun choose(found: List<LocPrompt.Place>, s: Travel.Stop): LocPrompt.Place? {
        val la = s.lat ?: return null; val lo = s.lon ?: return null
        return found.firstOrNull { RGeo.dist(la, lo, it.lat, it.lon) <= MAX_KM * 1000 }
    }

    /**
     * The stop's address, or the one its line has in the note's text ([Travel.Trip.raw]): a trip read by a version that didn't know addresses
     * was saved without them, and an unchanged note isn't read again.
     */
    fun addressOf(t: Travel.Trip, s: Travel.Stop): String? = s.address
        ?: Travel.parse(t.raw).stops.firstOrNull { it.address != null && it.from == s.from && it.to == s.to && it.kind == s.kind && it.city.equals(s.city, true) }?.address

    /** What to look up: the address, then without its ZIP code, which some maps don't match. */
    fun queries(address: String, city: String?): List<String> {
        val q = StaySearch.query(address, city)
        return listOf(q, q.replace(Regex("""\s+\d{5}(-\d{4})?\s*$"""), "")).distinct()
    }

    private val missed = java.util.Collections.synchronizedSet(HashSet<String>())
    /** The note has an address for this stop, but no map found it. */
    fun notFound(s: Travel.Stop): Boolean = RouteStore.stopKey(s) in missed

    /** Blocking; off the main thread. True when a stay was set. */
    @Synchronized fun apply(ctx: Context): Boolean {
        var any = false
        val t = TravelStore.trip(ctx) ?: return false
        val today = LocalDate.now()
        for (s in t.stops) {
            val ad = addressOf(t, s) ?: continue
            if (s.to.isBefore(today) || !s.located) continue
            val key = RouteStore.stopKey(s)
            val used = runCatching { JSONObject(sp(ctx).getString(K, "{}")!!) }.getOrDefault(JSONObject())
            if (!wanted(ad, if (used.has(key)) used.getInt(key) else null, RouteStore.stay(ctx, key)?.label, RouteStore.isCentre(ctx, key))) continue
            val now = System.currentTimeMillis()
            if (now - (tried["$key${ad.hashCode()}"] ?: 0L) < RETRY_MS) continue
            if (Net.offline) continue   // not a try: it is looked up as soon as there is a connection
            tried["$key${ad.hashCode()}"] = now
            val p = queries(ad, s.city).firstNotNullOfOrNull { q -> choose(StaySearch.phone(ctx, q), s) ?: choose(StaySearch.osm(q), s) }
            if (p == null) { missed += key; DebugLog.decision(ctx, "travel: the address in the note wasn't found"); continue }
            missed -= key; any = true
            Stays.save(ctx, s, LL(p.lat, p.lon), LABEL)
            sp(ctx).edit().putString(K, used.put(key, ad.trim().hashCode()).toString()).apply()
            DebugLog.decision(ctx, "travel: exact stay set from the address in the note")
        }
        return any
    }
}
