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
    private const val RETRY_MS = 3600_000L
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

    /** Blocking; off the main thread. */
    @Synchronized fun apply(ctx: Context) {
        val t = TravelStore.trip(ctx) ?: return
        val today = LocalDate.now()
        for (s in t.stops) {
            val ad = s.address ?: continue
            if (s.to.isBefore(today) || !s.located) continue
            val key = RouteStore.stopKey(s)
            val used = runCatching { JSONObject(sp(ctx).getString(K, "{}")!!) }.getOrDefault(JSONObject())
            if (!wanted(ad, if (used.has(key)) used.getInt(key) else null, RouteStore.stay(ctx, key)?.label, RouteStore.isCentre(ctx, key))) continue
            val now = System.currentTimeMillis()
            if (now - (tried["$key${ad.hashCode()}"] ?: 0L) < RETRY_MS) continue
            tried["$key${ad.hashCode()}"] = now
            val q = StaySearch.query(ad, s.city)
            val p = choose(StaySearch.phone(ctx, q), s) ?: choose(StaySearch.osm(q), s)
            if (p == null) { DebugLog.decision(ctx, "travel: the address in the note wasn't found"); continue }
            Stays.save(ctx, s, LL(p.lat, p.lon), LABEL)
            sp(ctx).edit().putString(K, used.put(key, ad.trim().hashCode()).toString()).apply()
            DebugLog.decision(ctx, "travel: exact stay set from the address in the note")
        }
    }
}
