package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * Address search for your stay: the phone's own Geocoder first, then OpenStreetMap's Nominatim as a second lookup (it finds addresses
 * the Geocoder misses, e.g. some "… Court" streets). Nominatim's usage policy is kept: a generic app name as User-Agent, at most one
 * request a second, only on your tap or once for an address you wrote in the trip note ([NoteStay]), never in bulk. The address you type is never logged; only the places found
 * are shown, on this phone.
 */
object StaySearch {
    const val NOMINATIM = "https://nominatim.openstreetmap.org/search"
    /** A generic name for the app; no personal data. */
    const val USER_AGENT = "TrainingToday-Android/1.0 (stay address search)"
    const val MIN_GAP_MS = 1_100L

    @Volatile private var lastCall = 0L

    /** The query as typed, with the stop's city added when it names no place of its own (no comma). */
    fun query(typed: String, city: String?): String {
        val q = typed.trim()
        return if (q.contains(',') || city.isNullOrBlank()) q else "$q, $city"
    }

    /** The URL for Nominatim (pure). */
    fun nominatimUrl(q: String): String =
        "$NOMINATIM?format=jsonv2&limit=5&addressdetails=0&q=" + URLEncoder.encode(q, "UTF-8")

    /** Nominatim's JSON answer → places (pure; bad rows are skipped). */
    fun parseNominatim(body: String): List<LocPrompt.Place> = runCatching {
        val a = JSONArray(body)
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val la = o.optString("lat").toDoubleOrNull() ?: return@mapNotNull null
            val lo = o.optString("lon").toDoubleOrNull() ?: return@mapNotNull null
            if (la !in -90.0..90.0 || lo !in -180.0..180.0) return@mapNotNull null
            LocPrompt.Place(la, lo, o.optString("display_name").ifBlank { String.format(Locale.US, "%.4f, %.4f", la, lo) })
        }
    }.getOrDefault(emptyList())

    /** The phone's Geocoder only (nothing leaves the phone beyond what Android's own service does). Blocking. */
    @Suppress("DEPRECATION")
    fun phone(ctx: Context, q: String): List<LocPrompt.Place> {
        val out = ArrayList<LocPrompt.Place>()
        runCatching {
            if (!android.location.Geocoder.isPresent()) return@runCatching
            android.location.Geocoder(ctx, Locale.getDefault()).getFromLocationName(q, 5).orEmpty().forEach { ad ->
                if (!ad.hasLatitude() || !ad.hasLongitude()) return@forEach
                val street = listOfNotNull(ad.subThoroughfare, ad.thoroughfare).joinToString(" ").takeIf { it.isNotBlank() }
                val label = listOfNotNull(street ?: ad.featureName, ad.locality ?: ad.subAdminArea, ad.adminArea)
                    .filter { it.isNotBlank() }.distinct().joinToString(", ")
                out += LocPrompt.Place(ad.latitude, ad.longitude, label.ifBlank { q })
            }
        }
        return out
    }

    /** OpenStreetMap Nominatim, at most one request a second. Blocking; empty on any failure. Not logged (the query is your address). */
    fun osm(q: String): List<LocPrompt.Place> {
        if (q.isBlank()) return emptyList()
        synchronized(this) {
            val wait = MIN_GAP_MS - (System.currentTimeMillis() - lastCall)
            if (wait > 0) Thread.sleep(wait)
            lastCall = System.currentTimeMillis()
        }
        return runCatching {
            val conn = Net.open(URL(nominatimUrl(q)))
            try {
                conn.connectTimeout = 12_000
                conn.readTimeout = 20_000
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty("Accept-Language", Locale.getDefault().toLanguageTag())
                if (conn.responseCode !in 200..299) emptyList()
                else parseNominatim(conn.inputStream.bufferedReader().use { it.readText() })
            } finally { conn.disconnect() }
        }.getOrDefault(emptyList())
    }

    /** Places within about 200 m of each other count once. */
    fun dedupe(l: List<LocPrompt.Place>): List<LocPrompt.Place> = l.fold(ArrayList<LocPrompt.Place>()) { acc, p ->
        if (acc.none { Math.abs(it.lat - p.lat) < 0.002 && Math.abs(it.lon - p.lon) < 0.002 }) acc += p; acc
    }.take(6)
}
