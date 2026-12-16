package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * The compact weather line under the city on the travel header (as a map app shows it next to a place): an icon, the temperature now,
 * today's high / low and the rain chance when it is 20 % or more. From the forecast run windows already have for that place, else a
 * read-only fetch of the same forecast models for the stop (rounded to about 1 km, cached 3 hours on this phone, never put in the
 * run-window caches), so it also works in the preview. Nothing here changes which place run windows follow.
 */
object StopWeather {
    data class Now(val icon: String, val tempC: Double?, val hiC: Double?, val loC: Double?, val rainPct: Int?)

    private const val MAX_AGE_MS = 3 * 3600_000L

    /** Pure: the line's numbers from combined hours, for [date] at [nowSec]; null without hours for that day. */
    fun summarize(hours: List<Weather.Combined>, date: LocalDate, nowSec: Long, zone: ZoneId): Now? {
        val day = hours.filter { Instant.ofEpochSecond(it.t).atZone(zone).toLocalDate() == date }
        if (day.isEmpty()) return null
        val cur = day.minByOrNull { kotlin.math.abs(it.t + 1800 - nowSec) } ?: return null
        val temps = day.mapNotNull { it.temp }
        val rest = day.filter { it.t + 3600 > nowSec }.ifEmpty { listOf(cur) }
        val rain = rest.maxOf { it.rainPct }.roundToInt().takeIf { it >= 20 }
        val hour = Instant.ofEpochSecond(cur.t).atZone(zone).hour
        return Now(icon(cur, hour), cur.temp, temps.maxOrNull(), temps.minOrNull(), rain)
    }

    fun icon(h: Weather.Combined, hour: Int): String {
        val cloud = h.cloud ?: 50.0
        val night = hour < 6 || hour >= 19
        return when {
            h.frozen && (h.rainMm > 0.1 || h.rainPct >= 50) -> "🌨"
            h.rainMm > 0.25 || h.rainPct >= 60 -> "🌧"
            cloud >= 80 -> "☁"
            night -> if (cloud >= 40) "☁" else "🌙"
            cloud >= 40 -> "⛅"
            else -> "☀"
        }
    }

    private fun f(c: Double) = PlanCalc.fahrenheit(c)

    /** "⛅ 54°F (12°C) · H/L 61/45°F (16/7°C) · 💧 30%". */
    fun line(n: Now): String = listOfNotNull(
        n.icon + (n.tempC?.let { " " + PlanCalc.temp(it) } ?: ""),
        if (n.hiC != null && n.loC != null) "H/L ${f(n.hiC)}/${f(n.loC)}°F (${n.hiC.roundToInt()}/${n.loC.roundToInt()}°C)" else null,
        n.rainPct?.let { "💧 $it%" },
    ).joinToString(" · ")

    private fun key(lat: Double, lon: Double) = "stopwx|" + String.format(java.util.Locale.US, "%.2f|%.2f", lat, lon)

    /** From what is on the phone already (run-window caches, else this screen's own cache); null when nothing is there yet. */
    fun cached(ctx: Context, lat: Double, lon: Double, date: LocalDate = LocalDate.now()): Now? {
        val zone = ZoneId.systemDefault()
        val nowSec = System.currentTimeMillis() / 1000
        runCatching { RunWindows.hoursAt(ctx, lat, lon) }.getOrNull()?.let { h -> summarize(h, date, nowSec, zone)?.let { return it } }
        val body = RouteStore.cacheGet(ctx, key(lat, lon), MAX_AGE_MS) ?: return null
        val om = runCatching { Weather.parseOpenMeteo(body) }.getOrNull() ?: return null
        return summarize(Weather.combine(om.models), date, nowSec, zone)
    }

    /** Fetches the stop's forecast (read-only, at most every 30 min per place), then [after] on the main thread when it worked. */
    fun fetchAsync(a: Activity, lat: Double, lon: Double, after: () -> Unit) {
        if (Net.offline) return
        val k = key(lat, lon)
        if (!RouteStore.due(k, 30 * 60_000L)) return
        val ctx = a.applicationContext
        // about 1 km is plenty for the weather, and the exact stay never leaves the phone
        val la = LocRules.round2(lat); val lo = LocRules.round2(lon)
        Thread {
            val body = WeatherApi.omBody(la, lo)
            if (body != null) RouteStore.cachePut(ctx, k, body)
            if (body != null) a.runOnUiThread { if (!a.isFinishing) after() }
        }.start()
    }
}
