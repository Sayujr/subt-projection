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
    private const val K_NOTE_VER = "note_ver"
    private const val K_IGNORED = "ignored_notes"
    private const val K_OFFER = "note_offer"
    private const val K_NORMAL = "normal_loads"
    private const val K_HOME_ZONE = "home_zone"
    /** Your own word on when you left today ([Travel.Left]). */
    private const val K_LEFT = "left_today"

    private fun sp(ctx: Context) = ctx.getSharedPreferences("travel", Context.MODE_PRIVATE)

    @Volatile private var memo: Pair<String, Travel.Trip?>? = null

    fun trip(ctx: Context): Travel.Trip? {
        val raw = sp(ctx).getString(K_TRIP, null) ?: return null
        val left = sp(ctx).getString(K_LEFT, null)
        val key = "$left|$raw"
        memo?.let { if (it.first == key) return it.second }
        val t = Travel.Trip.fromJson(raw)?.copy(left = Travel.Left.of(left))
        memo = key to t
        return t
    }

    /** Where you are now on the trip, by the clock where you leave from ([Travel.Trip.townAt]); null without a trip. */
    fun town(ctx: Context, nowMs: Long = System.currentTimeMillis()): Travel.Town? {
        val t = trip(ctx) ?: return null
        val today = LocalDate.now()
        val legs = t.legsOn(today)
        return t.townAt(today, if (legs.isEmpty()) 0 else TownSwitch.minuteAt(nowMs, today, MoveSplit.zoneOf(legs.last().from, homeZone(ctx))))
    }

    /** "See Town B now": the app switches to today's destination at once, everywhere. */
    fun leaveNow(ctx: Context) {
        val t = trip(ctx) ?: return
        val today = LocalDate.now()
        val z = MoveSplit.zoneOf(t.originOn(today), homeZone(ctx))
        setLeft(ctx, Travel.Left(today, TownSwitch.minuteAt(System.currentTimeMillis(), today, z).coerceIn(0, Travel.STAY - 1)))
    }

    /** "Still in Town A?": back to it, until the note's time when that is still ahead, else until you say you've left. */
    fun stillHere(ctx: Context) {
        val today = LocalDate.now()
        val plan = trip(ctx)?.copy(left = null) ?: return
        val z = MoveSplit.zoneOf(plan.originOn(today), homeZone(ctx))
        val ahead = !plan.townAt(today, TownSwitch.minuteAt(System.currentTimeMillis(), today, z)).left
        setLeft(ctx, if (ahead) null else Travel.Left(today, Travel.STAY))
    }

    private fun setLeft(ctx: Context, l: Travel.Left?) {
        sp(ctx).edit().apply { if (l == null) remove(K_LEFT) else putString(K_LEFT, l.toString()) }.apply()
        TownSwitch.apply(ctx)
    }

    fun saveTrip(ctx: Context, t: Travel.Trip?) {
        if (t == null) sp(ctx).edit().remove(K_TRIP).remove(K_HOME).apply() else sp(ctx).edit().putString(K_TRIP, t.toJson()).apply()
        widgets(ctx)
        runCatching { TownSwitch.arm(ctx) }.onFailure { DebugLog.error("travel: town switch not set", it) }
    }

    /** Travel widgets follow travel mode at once (on / off / trip over). */
    internal fun widgets(ctx: Context) { runCatching { PlanWidgets.renderAll(ctx) }; runCatching { WidgetNudge.run(ctx) } }

    fun buildIn(ctx: Context): Int = sp(ctx).getInt(K_IN, TravelPhases.DEFAULT_LENGTH)
    fun buildOut(ctx: Context): Int = sp(ctx).getInt(K_OUT, TravelPhases.DEFAULT_LENGTH)
    fun setBuildIn(ctx: Context, d: Int) = sp(ctx).edit().putInt(K_IN, d).apply()
    fun setBuildOut(ctx: Context, d: Int) = sp(ctx).edit().putInt(K_OUT, d).apply()

    /** The day you confirmed you're home (travel ended the day before), or null. */
    /** The trip wrap-up card ([TripWrap]) waiting for "Got it"; null = none. */
    fun wrap(ctx: Context): String? = sp(ctx).getString("wrap", null)
    fun setWrap(ctx: Context, s: String?) = sp(ctx).edit().apply { if (s == null) remove("wrap") else putString("wrap", s) }.apply()

    fun homeOn(ctx: Context): LocalDate? = sp(ctx).getString(K_HOME, null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    fun phase(ctx: Context, d: LocalDate = LocalDate.now()): TravelPhases.Info =
        TravelPhases.on(d, trip(ctx), LocalDate.now(), buildIn(ctx), buildOut(ctx), homeOn(ctx))

    /** Phase of any day, for the streak rules (one read of the settings). Days after the trip's last date are never travel days here. */
    fun phaseOf(ctx: Context): (LocalDate) -> TravelPhases.Phase {
        val t = trip(ctx) ?: return { TravelPhases.Phase.NONE }
        val today = LocalDate.now(); val bi = buildIn(ctx); val bo = buildOut(ctx); val h = homeOn(ctx)
        return { d -> TravelPhases.streakPhase(d, t, today, bi, bo, h).phase }
    }

    fun isTravelDay(ctx: Context, d: LocalDate = LocalDate.now()): Boolean = phase(ctx, d).phase == TravelPhases.Phase.TRAVEL

    /** Travel turns off the home gym's logic (gym hours, leave-by, run-then-gym, moving missed gym sessions): true on travel days. */
    fun isTravelling(ctx: Context, d: LocalDate = LocalDate.now()): Boolean = runCatching { isTravelDay(ctx, d) }.getOrDefault(false)

    /**
     * The stop that run windows and the weather follow on [date] (today: where you are now, [town]; another day: [Travel.Trip.forecastStop],
     * the origin on a move day), or null for home
     * (not travelling, a leg that starts at home, or a place not found yet). After travel ended on its own with "Home again?" unanswered,
     * the last stop is kept until you answer (or the build-out window is over).
     */
    fun stopFor(ctx: Context, date: LocalDate): Travel.Stop? = rawStopFor(ctx, date)?.let { placed(ctx, it, date) }

    /** [stopFor] with the stop's city-centre place, as the trip has it (the exact stay not applied). */
    fun rawStopFor(ctx: Context, date: LocalDate): Travel.Stop? {
        val t = trip(ctx) ?: return null
        if (isTravelDay(ctx, date)) return (if (date == LocalDate.now()) town(ctx)?.stop else t.forecastStop(date))?.takeIf { it.located }
        if (date.isAfter(t.end) && awaitingHome(ctx)) return t.stopOn(t.end)?.takeIf { it.located }
        return null
    }

    /**
     * [s] at its exact place on [date] when one is set ([Stays.forStop]: the live override, your stay, or an earlier stay in the same city),
     * rounded to about 1 km as the weather gets it; unchanged otherwise. The exact stay itself stays on the phone.
     */
    fun placed(ctx: Context, s: Travel.Stop, date: LocalDate): Travel.Stop {
        val st = runCatching { Stays.forStop(ctx, s, date) }.getOrNull() ?: return s
        return s.copy(lat = st.weatherLat, lon = st.weatherLon)
    }

    /** The stop that run windows and the weather follow today, or null when you're not travelling (or it has no location yet). */
    fun activeStop(ctx: Context): Travel.Stop? = stopFor(ctx, LocalDate.now())

    /** Travel: run windows use the stop's place and 05:00-23:00 (the daylight rule is off; a treadmill works any time). Home settings otherwise. */
    fun overlay(ctx: Context, home: RwSettings): RwSettings = overlayFor(ctx, home, LocalDate.now())

    /** [overlay] for any day: that day's stop ([stopFor]). With no trip it is always [home], unchanged. */
    fun overlayFor(ctx: Context, home: RwSettings, date: LocalDate): RwSettings {
        val s = stopFor(ctx, date)
        if (s == null) {
            // at home: "Use live location now" moves run windows to where you are until you switch it off
            // (a trip day whose stop has no location yet keeps the home place, but heat doesn't block there either)
            val base = if (runCatching { isTravelDay(ctx, date) }.getOrDefault(false)) home.copy(heatBlocks = false) else home
            val live = runCatching { Stays.forDate(ctx, date) }.getOrNull() ?: return base
            return base.copy(lat = live.weatherLat, lon = live.weatherLon, place = "Live location")
        }
        return overlayStop(home, s)
    }

    /** Run-window settings at a stop [s] (already [placed]): its place and the travel hours 05:00–23:00. */
    fun overlayStop(home: RwSettings, s: Travel.Stop): RwSettings =
        home.copy(lat = s.lat, lon = s.lon, place = Travel.splitCity(s.city).first + " (travel)", auto = false,
            summerFrom = TRAVEL_FROM, summerTo = TRAVEL_TO, winterFrom = TRAVEL_FROM, winterTo = TRAVEL_TO, heatBlocks = false)

    // ---------------------------------------------------------------- display only: the preview ("Try travel mode")
    // These follow the real trip OR the preview. They are for drawing screens and widgets only: every rule (gym, notifications,
    // streaks, writes, sync) keeps using the real isTravelling / isTravelDay / activeStop / stopFor above.

    /** Display only: travelling for the real trip, or previewing today. */
    fun isTravellingForUi(ctx: Context, d: LocalDate = LocalDate.now()): Boolean =
        PreviewLogic.forUi(isTravelling(ctx, d), PreviewStore.active(ctx), d, LocalDate.now())

    /** Display only: [stopFor], but today's stop is the preview's while it is on. */
    fun uiStop(ctx: Context, date: LocalDate = LocalDate.now()): Travel.Stop? =
        if (date == LocalDate.now() && PreviewStore.active(ctx)) PreviewStore.stop(ctx) else stopFor(ctx, date)

    /** Display only: the town you're in now (as the Focus header shows it; null = home), or the preview's. */
    fun uiTripStop(ctx: Context): Travel.Stop? =
        if (PreviewStore.active(ctx)) PreviewStore.stop(ctx) else town(ctx)?.stop

    /** Display only: [phase], with a travel day shown while previewing today. */
    fun uiPhase(ctx: Context, d: LocalDate = LocalDate.now()): TravelPhases.Info =
        PreviewLogic.phaseForUi(phase(ctx, d), PreviewStore.active(ctx), d, LocalDate.now(), if (PreviewStore.active(ctx)) PreviewStore.stop(ctx) else null)

    /** Display only: the Focus view shows while previewing. */
    fun focusOnForUi(ctx: Context): Boolean = PreviewStore.active(ctx) || focusOn(ctx)

    const val TRAVEL_FROM = 5 * 60
    const val TRAVEL_TO = 23 * 60

    /** Display only: [s] with the travel hours (05:00–23:00, no daylight rule), place unchanged. The travel run-window card uses it. */
    fun travelHours(s: RwSettings): RwSettings =
        s.copy(auto = false, summerFrom = TRAVEL_FROM, summerTo = TRAVEL_TO, winterFrom = TRAVEL_FROM, winterTo = TRAVEL_TO)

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
            runCatching { homeZone(ctx) }   // remember home's time zone while still at home
            val stops = Travel.carryLocations(p.stops, old)
            // exact stays follow a stop whose dates shifted; stays of stops no longer in the trip are deleted
            runCatching { StayCarry.apply(ctx, old, stops) }.onFailure { DebugLog.error("travel: stays not carried over", it) }
            saveTrip(ctx, Travel.Trip(stops, source, text))
        }
        return p
    }

    /** The intervals.icu note the trip was read from; null for a pasted trip. */
    fun noteId(ctx: Context): Long? = if (trip(ctx)?.source != "note") null else sp(ctx).getLong(K_NOTE_ID, 0L).takeIf { it != 0L }

    /** The app changed the trip note itself (a new leaving time, or its Undo): the trip follows at once, and "I've left" for today is forgotten. */
    fun noteChanged(ctx: Context, text: String) {
        applyText(ctx, text, "note")
        sp(ctx).edit().remove(K_LEFT).remove(K_NOTE_VER).apply()   // the version is read again with the note
        sync(ctx, Prefs.credentials(ctx), force = true)
        widgets(ctx)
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

    /** How long the note may go unread: 10 minutes on a trip or in the 3 days before it (plans change on the road), else 3 hours. */
    internal fun noteGapMs(t: Travel.Trip?, today: LocalDate): Long =
        if (t != null && t.stops.isNotEmpty() && !today.isBefore(t.start.minusDays(3)) && !today.isAfter(t.end)) 10 * 60_000L else 3 * 3600_000L

    /**
     * On refresh: reads the "Travel itinerary" note from intervals.icu (when it changed) unless you pasted a trip since, looks up new places,
     * and points run windows at the current stop (or back home). A note you cleared or finished is not read again; an edited one is only
     * offered ([offer]). Read-only on intervals.icu.
     */
    fun sync(ctx: Context, creds: Credentials?, force: Boolean = false, takeNote: Boolean = false) {
        runCatching { homeZone(ctx) }   // remember home's time zone while at home
        if (creds != null) {
            val last = sp(ctx).getLong(K_NOTE_AT, 0L)
            if (force || System.currentTimeMillis() - last > noteGapMs(trip(ctx), LocalDate.now())) {
                runCatching {
                    val today = LocalDate.now()
                    val notes = IcuApi(creds).fetchItineraryNotes(today.minusDays(60), today.plusDays(365))
                    sp(ctx).edit().putLong(K_NOTE_AT, System.currentTimeMillis()).apply()
                    // a trip read before versions were kept: remember the version of the note it came from
                    val cur0 = trip(ctx)
                    if (cur0?.source == "note" && sp(ctx).getString(K_NOTE_VER, null) == null)
                        notes.firstOrNull { it.id == sp(ctx).getLong(K_NOTE_ID, 0L) && it.text == cur0.raw }?.let { sp(ctx).edit().putString(K_NOTE_VER, it.version).apply() }
                    val d = TravelSync.decide(notes, trip(ctx), sp(ctx).getLong(K_NOTE_ID, 0L), ignored(ctx), today, takeNote)
                    val n = d.note
                    when {
                        d.act == TravelSync.Act.APPLY && n != null -> {
                            val p = applyText(ctx, n.text, "note")
                            sp(ctx).edit().putLong(K_NOTE_ID, n.id).putString(K_NOTE_VER, n.version).remove(K_OFFER).apply()
                            if (takeNote) unignore(ctx, n.id)
                            DebugLog.decision(ctx, "travel: itinerary note read (${p.stops.size} stops, ${p.errors.size} lines not read)")
                        }
                        d.act == TravelSync.Act.OFFER && n != null -> {
                            sp(ctx).edit().putString(K_OFFER, org.json.JSONObject().put("d", n.date).put("i", n.id).put("t", n.text).put("v", n.version).toString()).apply()
                            DebugLog.decision(ctx, "travel: an edited itinerary note was found (offered, not applied)")
                        }
                        else -> Unit
                    }
                }.onFailure { DebugLog.error("travel: itinerary note not read", it) }
            }
            runCatching { recordNormalLoads(ctx, creds) }.onFailure { DebugLog.error("travel: normal week loads not recorded", it) }
        }
        runCatching { geocodeMissing(ctx) }.onFailure { DebugLog.error("travel: place lookup failed", it) }
        runCatching { NoteStay.apply(ctx) }.onFailure { DebugLog.log(ctx, DebugLog.NET, "travel: address in the note not looked up (${it.javaClass.simpleName})") }
        syncLocation(ctx)
    }

    // ---------------------------------------------------------------- cleared / finished notes, and the offer of an edited one

    fun ignored(ctx: Context): Map<Long, String> = TravelSync.ignoredFromJson(sp(ctx).getString(K_IGNORED, null))

    private fun ignore(ctx: Context, id: Long, version: String) {
        if (id == 0L) return
        sp(ctx).edit().putString(K_IGNORED, TravelSync.ignoredToJson(ignored(ctx) + (id to version))).apply()
    }

    private fun unignore(ctx: Context, id: Long) {
        sp(ctx).edit().putString(K_IGNORED, TravelSync.ignoredToJson(ignored(ctx) - id)).apply()
    }

    /** The current trip's note (id, version) is remembered so the same note never comes back on its own. */
    private fun ignoreCurrentNote(ctx: Context) {
        if (trip(ctx)?.source != "note") return
        ignore(ctx, sp(ctx).getLong(K_NOTE_ID, 0L), sp(ctx).getString(K_NOTE_VER, null) ?: "")
    }

    /** An edited itinerary note found on refresh ("New itinerary found — use it?"), or null. */
    fun offer(ctx: Context): TravelSync.Note? = runCatching {
        val o = org.json.JSONObject(sp(ctx).getString(K_OFFER, null) ?: return null)
        TravelSync.Note(o.getString("d"), o.getLong("i"), o.getString("t"), o.getString("v"))
    }.getOrNull()

    /** Use the offered note: it becomes the trip (your tap). */
    fun acceptOffer(ctx: Context) {
        val n = offer(ctx) ?: return
        val p = applyText(ctx, n.text, "note")
        sp(ctx).edit().putLong(K_NOTE_ID, n.id).putString(K_NOTE_VER, n.version).remove(K_OFFER).remove(K_HOME).remove(K_FOCUS_OFF).apply()
        unignore(ctx, n.id)
        DebugLog.decision(ctx, "travel: offered itinerary note used (${p.stops.size} stops)")
    }

    /** Not now: this version of the note is left alone (a later edit may be offered again). */
    fun dismissOffer(ctx: Context) {
        val n = offer(ctx) ?: return
        ignore(ctx, n.id, n.version)
        sp(ctx).edit().remove(K_OFFER).apply()
    }

    // ---------------------------------------------------------------- normal week loads (the floor)

    /**
     * Each trip week's planned load before travel changes it, recorded once per trip (read-only), as soon as build-in or the trip starts.
     * The travel floor is half of it; without a record the current planned load is used.
     */
    private fun recordNormalLoads(ctx: Context, creds: Credentials) {
        val t = trip(ctx) ?: return
        val key = "${t.start}|${t.end}"
        if (runCatching { org.json.JSONObject(sp(ctx).getString(K_NORMAL, "{}")).optString("k") }.getOrDefault("") == key) return
        val ph = phase(ctx).phase
        if (ph != TravelPhases.Phase.BUILD_IN && ph != TravelPhases.Phase.TRAVEL) return
        val from = Steps.monday(t.start)
        val to = Steps.monday(t.end).plusDays(6)
        val items = IcuApi(creds).fetchRange(from, to)
        val loads = TravelPlan.weekLoads(items)
        val o = org.json.JSONObject()
        for ((mon, l) in loads) o.put(mon.toString(), l)
        sp(ctx).edit().putString(K_NORMAL, org.json.JSONObject().put("k", key).put("w", o).toString()).apply()
        DebugLog.decision(ctx, "travel: normal planned load recorded for ${loads.size} week(s)")
    }

    /** The recorded normal planned load per week (Monday → load); empty when none was recorded for this trip. */
    fun normalLoads(ctx: Context): Map<LocalDate, Double> = runCatching {
        val t = trip(ctx) ?: return emptyMap()
        val o = org.json.JSONObject(sp(ctx).getString(K_NORMAL, null) ?: return emptyMap())
        if (o.optString("k") != "${t.start}|${t.end}") return emptyMap()
        val w = o.getJSONObject("w")
        w.keys().asSequence().map { LocalDate.parse(it) to w.getDouble(it) }.toMap()
    }.getOrDefault(emptyMap())

    /** A screen is being drawn: when the town switched since run windows last followed a place, they follow it now; [done] redraws. */
    fun followTown(ctx: Context, done: () -> Unit) { if (sp(ctx).contains(K_LOC)) syncLocation(ctx, done) }

    /** When the place run windows follow changes (a new stop, or home again), the old forecasts are dropped and fetched for the new one. */
    fun syncLocation(ctx: Context, done: () -> Unit = {}) {
        val s = activeStop(ctx)
        val live = if (s == null) runCatching { Stays.forDate(ctx, LocalDate.now()) }.getOrNull() else null
        val key = s?.let { "${it.lat},${it.lon}" } ?: live?.let { "live,${it.weatherLat},${it.weatherLon}" } ?: "home"
        if (sp(ctx).getString(K_LOC, "home") == key) return
        sp(ctx).edit().putString(K_LOC, key).apply()
        // the new place's forecast, when it was fetched ahead for a move day: used until the full one arrives (also with no signal)
        val la = s?.lat; val lo = s?.lon
        val ahead = if (la != null && lo != null) RwStore.cache(ctx, RunWindows.locId(la, lo)) else null
        for (id in listOf("om", "om15", "nws", "rainbow", "nowcast", "aqi")) RwStore.drop(ctx, id)
        if (ahead != null) RwStore.putCache(ctx, "om", ahead.first, ahead.second)
        val today = LocalDate.now()
        for (i in 0..1) RwStore.putStr(ctx, "rw_sig_${today.plusDays(i.toLong())}", "")
        runCatching { Scoring.clearForecasts(ctx) }
        DebugLog.decision(ctx, "travel: run windows now follow ${if (s != null) "the trip stop" else if (live != null) "your live location" else "home"}")
        runCatching { RunWindows.refreshAsync(ctx, manual = true) { done() } }
    }

    /**
     * "Home again?" → yes: travel ends today (build-out starts), run windows go back home. Once travel already ended on its own, home is
     * recorded as the day after the last stop. The trip's note is remembered, so it isn't read again as a new trip.
     */
    fun confirmHome(ctx: Context) {
        val t = trip(ctx)
        if (t != null && t.stops.isNotEmpty() && homeOn(ctx) == null) TripWrap.make(ctx, t)   // the wrap-up card, once
        val day = if (t != null) TravelPhases.homeDay(t, LocalDate.now()) else LocalDate.now()
        ignoreCurrentNote(ctx)
        sp(ctx).edit().putString(K_HOME, day.toString()).putLong(K_FOCUS_OFF, 0L).apply()
        syncLocation(ctx)
        widgets(ctx)
    }

    /** Whether to ask "Home again?": the trip's last day and after it, until answered (also after travel ended on its own). */
    fun askHome(ctx: Context, today: LocalDate = LocalDate.now()): Boolean =
        TravelPhases.askHome(trip(ctx), today, homeOn(ctx), buildOut(ctx))

    /** The trip is over (past its last stop) and "Home again?" isn't answered yet. */
    fun awaitingHome(ctx: Context, today: LocalDate = LocalDate.now()): Boolean {
        val t = trip(ctx) ?: return false
        return today.isAfter(t.end) && askHome(ctx, today)
    }

    /** Travel ended on its own (2 days past the last stop, unanswered). */
    fun autoEnded(ctx: Context, today: LocalDate = LocalDate.now()): Boolean {
        val t = trip(ctx) ?: return false
        return TravelPhases.autoEnded(t, today, homeOn(ctx)) && askHome(ctx, today)
    }

    /** Clears the trip from the phone. Its note is remembered, so the next refresh doesn't bring the same trip back. */
    fun clear(ctx: Context) {
        ignoreCurrentNote(ctx)
        sp(ctx).edit().remove(K_TRIP).remove(K_HOME).remove(K_NOTE_ID).remove(K_NOTE_VER).remove(K_FOCUS_OFF).remove(K_OFFER).apply()
        widgets(ctx)
        syncLocation(ctx)
    }

    /**
     * Home's time zone, for a move day that starts or ends at home: the phone's zone, remembered while you're at home (not a travel
     * day), so a phone that already switched to the trip's zone doesn't move home with it. Without a remembered one, the phone's zone.
     */
    fun homeZone(ctx: Context): ZoneId {
        val sys = ZoneId.systemDefault()
        val atHome = runCatching { !isTravelDay(ctx) && !awaitingHome(ctx) }.getOrDefault(false)
        val stored = sp(ctx).getString(K_HOME_ZONE, null)
        if (atHome && stored != sys.id) sp(ctx).edit().putString(K_HOME_ZONE, sys.id).apply()
        return MoveSplit.homeZone(stored, atHome, sys)
    }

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
