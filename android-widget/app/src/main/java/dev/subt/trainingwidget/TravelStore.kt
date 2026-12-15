package dev.subt.trainingwidget

import android.content.Context
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Travel mode on the device: the trip (from the intervals.icu "Travel itinerary" note or pasted / shared text), the phase lengths, the
 * Focus switch and "Home again?" confirmation. Everything stays in the app's own storage; nothing personal goes into the repo or the logs.
 */
object TravelStore {
    const val NOTE_NAME = "Travel itinerary"
    private const val K_TRIP = "trip"
    private const val K_IN = "build_in"
    private const val K_OUT = "build_out"
    private const val K_HOME = "home_on"
    private const val K_FOCUS_OFF = "focus_off_until"
    private const val K_NOTE_ID = "note_id"
    private const val K_NOTE_AT = "note_at"
    private const val K_LOC = "loc_applied"

    private fun sp(ctx: Context) = ctx.getSharedPreferences("travel", Context.MODE_PRIVATE)

    @Volatile private var memo: Pair<String, Travel.Trip?>? = null

    fun trip(ctx: Context): Travel.Trip? {
        val raw = sp(ctx).getString(K_TRIP, null) ?: return null
        memo?.let { if (it.first == raw) return it.second }
        val t = Travel.Trip.fromJson(raw)
        memo = raw to t
        return t
    }

    fun saveTrip(ctx: Context, t: Travel.Trip?) {
        if (t == null) sp(ctx).edit().remove(K_TRIP).remove(K_HOME).apply() else sp(ctx).edit().putString(K_TRIP, t.toJson()).apply()
    }

    fun buildIn(ctx: Context): Int = sp(ctx).getInt(K_IN, TravelPhases.DEFAULT_LENGTH)
    fun buildOut(ctx: Context): Int = sp(ctx).getInt(K_OUT, TravelPhases.DEFAULT_LENGTH)
    fun setBuildIn(ctx: Context, d: Int) = sp(ctx).edit().putInt(K_IN, d).apply()
    fun setBuildOut(ctx: Context, d: Int) = sp(ctx).edit().putInt(K_OUT, d).apply()

    /** The day you confirmed you're home (travel ended the day before), or null. */
    fun homeOn(ctx: Context): LocalDate? = sp(ctx).getString(K_HOME, null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    fun phase(ctx: Context, d: LocalDate = LocalDate.now()): TravelPhases.Info =
        TravelPhases.on(d, trip(ctx), LocalDate.now(), buildIn(ctx), buildOut(ctx), homeOn(ctx))

    /** Phase of any day, for the streak rules (one read of the settings). */
    fun phaseOf(ctx: Context): (LocalDate) -> TravelPhases.Phase {
        val t = trip(ctx) ?: return { TravelPhases.Phase.NONE }
        val today = LocalDate.now(); val bi = buildIn(ctx); val bo = buildOut(ctx); val h = homeOn(ctx)
        return { d -> TravelPhases.on(d, t, today, bi, bo, h).phase }
    }

    fun isTravelDay(ctx: Context, d: LocalDate = LocalDate.now()): Boolean = phase(ctx, d).phase == TravelPhases.Phase.TRAVEL

    /** The stop that run windows and the weather follow today, or null when you're not travelling (or it has no location yet). */
    fun activeStop(ctx: Context): Travel.Stop? {
        val today = LocalDate.now()
        if (!isTravelDay(ctx, today)) return null
        return trip(ctx)?.stopOn(today)?.takeIf { it.located }
    }

    /** Travel: run windows use the stop's place and 05:00-23:00 (the daylight rule is off; a treadmill works any time). Home settings otherwise. */
    fun overlay(ctx: Context, home: RwSettings): RwSettings {
        val s = activeStop(ctx) ?: return home
        return home.copy(lat = s.lat, lon = s.lon, place = Travel.splitCity(s.city).first + " (travel)", auto = false,
            summerFrom = TRAVEL_FROM, summerTo = TRAVEL_TO, winterFrom = TRAVEL_FROM, winterTo = TRAVEL_TO)
    }

    const val TRAVEL_FROM = 5 * 60
    const val TRAVEL_TO = 23 * 60

    // ---------------------------------------------------------------- Focus

    /** Focus mode is on during travel days unless you switched it off; it comes back on the next morning at 06:00. */
    fun focusOn(ctx: Context): Boolean = isTravelDay(ctx) && System.currentTimeMillis() >= sp(ctx).getLong(K_FOCUS_OFF, 0L)

    fun setFocus(ctx: Context, on: Boolean) {
        val until = if (on) 0L else LocalDate.now().plusDays(1).atTime(QuietHours.TO_HOUR, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        sp(ctx).edit().putLong(K_FOCUS_OFF, until).apply()
    }

    // ---------------------------------------------------------------- itinerary

    /** Reads itinerary text into the trip (coordinates kept for cities already looked up). Returns what was read. */
    fun applyText(ctx: Context, text: String, source: String): Travel.Parsed {
        val p = Travel.parse(text)
        if (p.stops.isNotEmpty()) {
            val old = trip(ctx)?.stops.orEmpty()
            saveTrip(ctx, Travel.Trip(Travel.carryLocations(p.stops, old), source, text))
        }
        return p
    }

    /** Looks up every stop that has no place yet (approximate: 2 decimals). Blocking; call off the main thread. Returns how many were found. */
    fun geocodeMissing(ctx: Context): Int {
        val t = trip(ctx) ?: return 0
        var n = 0
        val out = t.stops.map { s ->
            if (s.located) s else TravelGeo.lookup(ctx, s.city)?.let { g -> n++; s.copy(lat = LocRules.round2(g.first), lon = LocRules.round2(g.second), zone = g.third) } ?: s
        }
        if (n > 0) {
            // carry the found places to other stops in the same city
            saveTrip(ctx, t.copy(stops = Travel.carryLocations(out, out)))
        }
        return n
    }

    /**
     * On refresh: reads the "Travel itinerary" note from intervals.icu (when it changed) unless you pasted a trip since, looks up new places,
     * and points run windows at the current stop (or back home). Read-only on intervals.icu.
     */
    fun sync(ctx: Context, creds: Credentials?, force: Boolean = false, takeNote: Boolean = false) {
        if (creds != null) {
            val last = sp(ctx).getLong(K_NOTE_AT, 0L)
            if (force || System.currentTimeMillis() - last > 3 * 3600_000L) {
                runCatching {
                    val today = LocalDate.now()
                    val notes = IcuApi(creds).fetchItineraryNotes(today.minusDays(60), today.plusDays(365))
                    sp(ctx).edit().putLong(K_NOTE_AT, System.currentTimeMillis()).apply()
                    // the note whose trip is current or next: the last one dated on or before 30 days from now, else the first upcoming
                    val pick = notes.lastOrNull { it.first <= today.plusDays(30).toString() } ?: notes.firstOrNull()
                    val cur = trip(ctx)
                    if (pick != null && pick.third.isNotBlank() && (cur == null || cur.source == "note" || takeNote) && (takeNote || cur?.raw != pick.third || sp(ctx).getLong(K_NOTE_ID, 0L) != pick.second)) {
                        val p = applyText(ctx, pick.third, "note")
                        sp(ctx).edit().putLong(K_NOTE_ID, pick.second).apply()
                        DebugLog.decision(ctx, "travel: itinerary note read (${p.stops.size} stops, ${p.errors.size} lines not read)")
                    }
                }.onFailure { DebugLog.error("travel: itinerary note not read", it) }
            }
        }
        runCatching { geocodeMissing(ctx) }.onFailure { DebugLog.error("travel: place lookup failed", it) }
        syncLocation(ctx)
    }

    /** When the place run windows follow changes (a new stop, or home again), the old forecasts are dropped and fetched for the new one. */
    fun syncLocation(ctx: Context) {
        val s = activeStop(ctx)
        val key = s?.let { "${it.lat},${it.lon}" } ?: "home"
        if (sp(ctx).getString(K_LOC, "home") == key) return
        sp(ctx).edit().putString(K_LOC, key).apply()
        for (id in listOf("om", "om15", "nws", "rainbow", "nowcast", "aqi")) RwStore.drop(ctx, id)
        val today = LocalDate.now()
        for (i in 0..1) RwStore.putStr(ctx, "rw_sig_${today.plusDays(i.toLong())}", "")
        runCatching { Scoring.clearForecasts(ctx) }
        DebugLog.decision(ctx, "travel: run windows now follow ${if (s == null) "home" else "the trip stop"}")
        runCatching { RunWindows.refreshAsync(ctx, manual = true) { } }
    }

    /** "Home again?" → yes: travel ends today (build-out starts), run windows go back home. */
    fun confirmHome(ctx: Context) {
        sp(ctx).edit().putString(K_HOME, LocalDate.now().toString()).putLong(K_FOCUS_OFF, 0L).apply()
        syncLocation(ctx)
    }

    /** Whether a trip is in its last day or past it without a confirmation: time to ask "Home again?". */
    fun askHome(ctx: Context, today: LocalDate = LocalDate.now()): Boolean {
        val t = trip(ctx) ?: return false
        if (homeOn(ctx)?.let { !it.isBefore(t.start) } == true) return false
        return !today.isBefore(t.end) && isTravelDay(ctx, today)
    }

    fun clear(ctx: Context) { sp(ctx).edit().remove(K_TRIP).remove(K_HOME).remove(K_NOTE_ID).remove(K_FOCUS_OFF).apply(); syncLocation(ctx) }

    /** Local time at the stop: the phone's own zone (it follows the place you're in), named for the header. */
    fun zoneLabel(stop: Travel.Stop?): String {
        val z = runCatching { ZoneId.of(stop?.zone ?: ZoneId.systemDefault().id) }.getOrDefault(ZoneId.systemDefault())
        return z.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.US)
    }

    fun now(): LocalDateTime = LocalDateTime.now()
}

/** Approximate places for trip stops: the Open-Meteo place search (with the time zone), the phone's own search as a fallback. Cached by city. */
object TravelGeo {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("travel_geo", Context.MODE_PRIVATE)

    /** (lat, lon, zone) for "City, ST", or null. Blocking. */
    fun lookup(ctx: Context, city: String): Triple<Double, Double, String?>? {
        val key = city.trim().lowercase()
        sp(ctx).getString(key, null)?.split('|')?.let { p ->
            val la = p.getOrNull(0)?.toDoubleOrNull(); val lo = p.getOrNull(1)?.toDoubleOrNull()
            if (la != null && lo != null) return Triple(la, lo, p.getOrNull(2)?.ifBlank { null })
        }
        val (name, region) = Travel.splitCity(city)
        val hit = runCatching { WeatherApi.geocodeZoned(name) }.getOrDefault(emptyList())
            .let { hits -> hits.firstOrNull { Travel.regionMatches(region, it.admin1, it.country) } ?: hits.firstOrNull().takeIf { region == null } }
        val r: Triple<Double, Double, String?>? = if (hit != null) Triple(hit.lat, hit.lon, hit.zone)
        else runCatching { LocPrompt.search(ctx, city).firstOrNull() }.getOrNull()?.let { Triple(it.lat, it.lon, null) }
        if (r != null) sp(ctx).edit().putString(key, "${LocRules.round2(r.first)}|${LocRules.round2(r.second)}|${r.third ?: ""}").apply()
        return r
    }
}
