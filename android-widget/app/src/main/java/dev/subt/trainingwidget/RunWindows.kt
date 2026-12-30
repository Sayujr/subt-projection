package dev.subt.trainingwidget

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Ties the forecast cache, your settings and the intervals.icu week together into day plans. */
object RunWindows {
    enum class Lead { TODAY, TOMORROW }

    /**
     * Which day the Today run-window card leads with: tomorrow from 20:00, once today's run is done, or when no window
     * remains today (the best one has started or passed, or none fits and there's no split). Otherwise today.
     */
    fun leadDay(hour: Int, passed: Boolean, done: Boolean, hasWindow: Boolean, hasSplit: Boolean = false): Lead =
        // Today stays first until 20:00 unless today's run is done: a passed or missing window
        // still shows today (with the next best time), never jumps to tomorrow early
        if (hour >= 20 || done) Lead.TOMORROW else Lead.TODAY

    /** Every source's cached forecast, parsed. */
    class WxData(
        val src: Map<String, List<Weather.Hour>>,
        val rbHours: List<Weather.Hour>,
        val now: List<Weather.NowStep>,
        val aqi: Map<Long, Double>,
        val suns: List<Weather.Sun>,
        val fetched: Map<String, Long>,
        /** Learned source weights from self-scoring (empty = equal). */
        val weights: Map<String, Double> = emptyMap(),
        /** Open-Meteo 15-minute slots for today and tomorrow (empty when that forecast isn't there). */
        val m15: List<Weather.Hour> = emptyList(),
        /** Observed "now" (satellite, station, your tap) that corrects the current and next hours' cloud. */
        val obs: List<Weather.Obs> = emptyList(),
        val obsNow: Long = 0L,
    ) {
        val all: List<Weather.Combined> by lazy { Weather.applyObs(Weather.combine(src, now, aqi, weights), obs, obsNow) }
        val rb: List<Weather.Combined> by lazy { if (rbHours.isEmpty()) emptyList() else Weather.applyObs(Weather.combine(mapOf("rainbow" to rbHours), now, aqi), obs, obsNow) }
        /** The 15-minute slots as full samples: window edges and the scrub steps for today and tomorrow. */
        val fine: List<Weather.Combined> by lazy { runCatching { Weather.applyObs(Weather.fineCombined(m15, all, now), obs, obsNow) }.getOrDefault(emptyList()) }
        val lastFetch: Long get() = fetched.values.maxOrNull() ?: 0L
    }

    private val IDS = listOf("om", "om15", "nws", "rainbow", "nowcast", "aqi")
    @Volatile private var memo: Pair<String, WxData>? = null
    @Volatile private var busy = false
    @Volatile private var lastAttempt = 0L

    fun hasLocation(ctx: Context): Boolean = RwStore.load(ctx).let { it.lat != null && it.lon != null }

    /** The cached forecasts, parsed (and kept parsed until a source is refreshed); null when nothing is cached. */
    fun data(ctx: Context): WxData? {
        val caches = IDS.associateWith { RwStore.cache(ctx, it) }
        val weights = Scoring.weights(ctx)
        val key0 = caches.entries.joinToString("|") { "${it.key}:${it.value?.second}" } + "|w" + weights.toSortedMap().toString()
        val obs = SkyObs.load(ctx)
        val nowSec = System.currentTimeMillis() / 1000
        val key = key0 + "|o" + SkyObs.stamp(ctx) + "|n" + nowSec / 60
        memo?.let { if (it.first == key) return it.second }
        val d = runCatching { build(caches, weights, obs, nowSec) }.getOrNull() ?: return null
        memo = key to d
        return d
    }

    private fun build(caches: Map<String, Pair<String, Long>?>, weights: Map<String, Double>, obs: List<Weather.Obs>, nowSec: Long): WxData? {
        val src = LinkedHashMap<String, List<Weather.Hour>>()
        var suns: List<Weather.Sun> = emptyList()
        val fetched = HashMap<String, Long>()
        caches["om"]?.let { (body, t) ->
            Weather.parseOpenMeteo(body)?.let { om -> src.putAll(om.models); suns = om.sun; fetched["Forecast models"] = t }
        }
        caches["nws"]?.let { (body, t) -> Weather.parseNws(body).takeIf { it.isNotEmpty() }?.let { src["nws"] = it; fetched["NWS"] = t } }
        var rbHours: List<Weather.Hour> = emptyList()
        caches["rainbow"]?.let { (body, t) -> Weather.parseRainbow(body).takeIf { it.isNotEmpty() }?.let { rbHours = it; src["rainbow"] = it; fetched["Rainbow"] = t } }
        val now = caches["nowcast"]?.let { (body, t) -> fetched["Rainbow nowcast"] = t; Weather.parseNowcast(body) }.orEmpty()
        val aqi = caches["aqi"]?.let { (body, t) -> fetched["Air quality"] = t; Weather.parseAqi(body) }.orEmpty()
        // the 15-minute answer only counts while it is about as fresh as the hourly one it refines
        val omT = caches["om"]?.second ?: 0L
        val m15 = if (src.isEmpty()) emptyList<Weather.Hour>()
        else caches["om15"]?.takeIf { omT - it.second < 3 * 3600_000L }?.let { (body, _) -> Weather.parseMinutely15(body) }.orEmpty()
        if (src.isEmpty()) return null
        return WxData(src, rbHours, now, aqi, suns, fetched, weights, m15, obs, nowSec)
    }

    /** "as of 14:05" when the newest data is older than 3 hours; null when fresh. */
    fun asOf(ctx: Context): String? {
        val d = data(ctx) ?: return null
        val age = System.currentTimeMillis() - d.lastFetch
        if (age <= 3 * 3600_000L) return null
        return "as of " + Weather.hhmm(d.lastFetch / 1000, ZoneId.systemDefault())
    }

    // ---------------------------------------------------------------- travel: another place's forecast for days at another stop

    /** Cache id of the forecast for a trip day's place other than the one run windows follow today. */
    fun locId(lat: Double, lon: Double) = "om@$lat,$lon"

    @Volatile private var altMemo: Map<String, Pair<String, WxData?>> = emptyMap()

    /** The cached forecast models for another place (no Rainbow, NWS, air quality or sky observation there), parsed; null when none yet. */
    private fun altData(ctx: Context, lat: Double, lon: Double): WxData? {
        val id = locId(lat, lon)
        val c = RwStore.cache(ctx, id) ?: return null
        val nowSec = System.currentTimeMillis() / 1000
        val stamp = "${c.second}|${nowSec / 60}"
        altMemo[id]?.let { if (it.first == stamp) return it.second }
        val d = runCatching { build(mapOf("om" to c), Scoring.weights(ctx), emptyList(), nowSec) }.getOrNull()
        altMemo = altMemo + (id to (stamp to d))
        return d
    }

    /**
     * With a trip: fetches the forecast for each other place a day of the next week is at (by [TravelStore.stopFor]: that day's stop, the
     * origin on a move day), at most every 3 hours, and drops the ones no longer needed. No trip: nothing.
     */
    private fun fetchTripForecasts(ctx: Context) {
        if (TravelStore.trip(ctx) == null) {
            val old = RwStore.getStr(ctx, "rw_trip_locs") ?: return
            old.split(';').filter { it.isNotBlank() }.forEach { RwStore.drop(ctx, it) }
            RwStore.remove(ctx, "rw_trip_locs")
            return
        }
        val s = RwStore.load(ctx)
        val today = LocalDate.now()
        val need = (0..6).mapNotNull { i ->
            val sd = RwStore.loadFor(ctx, today.plusDays(i.toLong()))
            val la = sd.lat; val lo = sd.lon
            if (la == null || lo == null || (la == s.lat && lo == s.lon)) null else la to lo
        }.plus((0..6).mapNotNull { i ->
            // a move day: the destination's forecast too, for the windows after you arrive
            val dest = runCatching { moveDest(ctx, today.plusDays(i.toLong())) }.getOrNull()
            val la = dest?.lat; val lo = dest?.lon
            if (la == null || lo == null || (la == s.lat && lo == s.lon)) null else la to lo
        }).distinct()
        // the drive of a move day by road, asked once and kept (between the towns, never your exact stay)
        for (i in 0..6) runCatching { moveDrive(ctx, today.plusDays(i.toLong()), net = true) }
        for (i in 0..6) runCatching { flightPre(ctx, today.plusDays(i.toLong()), net = true) }
        for ((la, lo) in need) {
            val id = locId(la, lo)
            val c = RwStore.cache(ctx, id)
            if (c != null && System.currentTimeMillis() - c.second < 3 * 3600_000L) continue
            runCatching { WeatherApi.fetchOm(ctx, la, lo, id) }.onFailure { DebugLog.error("run windows: forecast for a trip stop not fetched", it) }
        }
        val keep = need.map { locId(it.first, it.second) }.toSet()
        RwStore.getStr(ctx, "rw_trip_locs")?.split(';')?.filter { it.isNotBlank() && it !in keep }?.forEach { RwStore.drop(ctx, it) }
        RwStore.putStr(ctx, "rw_trip_locs", keep.joinToString(";"))
    }

    /**
     * Plans for [days] days from [from]. Today's plan skips windows already started (unless [useNow] is false). With a trip each day uses that
     * day's stop ([RwStore.loadFor]) and that place's forecast; without one every day uses today's settings and forecast, as always.
     */
    /** [travelHours]: display only (the travel card), the day's settings with the travel hours 05:00–23:00; the place is unchanged. */
    fun plans(ctx: Context, from: LocalDate, days: Int, useNow: Boolean = true, travelHours: Boolean = false): List<Weather.DayPlan> {
        val s = RwStore.load(ctx)
        if (s.lat == null || s.lon == null) return emptyList()
        val d = data(ctx) ?: return emptyList()
        val week = runCatching { weekRuns(ctx) }.getOrDefault(emptyList())
        val zone = ZoneId.systemDefault()
        val nowSec = System.currentTimeMillis() / 1000
        val today = LocalDate.now()
        val trip = runCatching { TravelStore.trip(ctx) }.getOrNull()
        val list = (0 until days).map { i ->
            val date = from.plusDays(i.toLong())
            val run = Weather.runOf(week, date.toString())
            val now = if (useNow && date == today) nowSec else null
            val sd0 = if (trip == null) s else runCatching { RwStore.loadFor(ctx, date) }.getOrDefault(s)
            // a move day: the origin's windows before you leave, the destination's (its own clock) once you've left
            val mv = if (trip == null) null else runCatching { moveParts(ctx, trip, date) }.getOrNull()
            if (mv != null) {
                val useDest = MoveSplit.destNow(mv.split, now)
                val part = if (useDest) mv.split.dest else mv.split.origin
                val ps = if (useDest) mv.destSettings else mv.originSettings
                partPlan(ctx, date, if (travelHours) TravelStore.travelHours(ps) else ps, part, s, d, week, run, now)
            } else {
            val sd = if (travelHours) TravelStore.travelHours(sd0) else sd0
            val dd: WxData? = if (sd.lat == s.lat && sd.lon == s.lon) d else { val la = sd.lat; val lo = sd.lon; if (la != null && lo != null) altData(ctx, la, lo) else null }
            runCatching {
                if (dd == null) throw IllegalStateException("no forecast for that place yet")
                Weather.plan(date, dd.all, dd.rb, dd.suns, run, sd, now, zone, second = if (run.planned && !run.done) Weather.secondOf(week, date.toString()) else null, fine = dd.fine)
            }.getOrElse { Weather.plan(date, emptyList(), emptyList(), dd?.suns ?: emptyList(), run, sd, null, zone) }   // a plan that can't be built reads "no forecast", never a crash
            }
        }
        // busy times (on this phone): the windows are cut around them; a day without any is unchanged
        return list.mapIndexed { i, p -> BusyStore.apply(ctx, p, if (useNow && from.plusDays(i.toLong()) == today) nowSec else null) }
    }

    // ---------------------------------------------------------------- travel: the move-day split

    /** A move day's two sides: the split ([MoveSplit]) and each side's run-window settings (at its exact stay when set). */
    class MoveParts(val split: MoveSplit.Split, val originSettings: RwSettings, val destSettings: RwSettings, val drive: HikeDrive?, val flight: FlightDay.Pre? = null)

    private val driveMemo = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, HikeDrive>>()

    /**
     * How long the drive of a move day takes: by road with your OpenRouteService key, else about, from the straight line. Null for a flight or
     * an unknown place. Town to town as the trip has them (about 1 km); a drive from home is only estimated, home's place is never sent.
     */
    private fun moveDrive(ctx: Context, date: LocalDate, net: Boolean = false): HikeDrive? {
        val t = TravelStore.trip(ctx) ?: return null
        val to = t.moveDest(date)?.takeIf { it.kind == Travel.Kind.ROAD } ?: return null
        val b = LL(to.lat ?: return null, to.lon ?: return null)
        val o = t.originOn(date)
        if (o == null) {
            val h = RwStore.loadHome(ctx)
            return Hikes.about(LL(h.lat ?: return null, h.lon ?: return null), b)
        }
        val a = LL(o.lat ?: return null, o.lon ?: return null)
        val key = "${a.lat},${a.lon},${b.lat},${b.lon}"
        val now = System.currentTimeMillis()
        driveMemo[key]?.let { (at, d) -> if (!d.about || (!net && now - at in 0..60_000L)) return d }
        return HikeFinder.drive(ctx, a, b, net).also { driveMemo[key] = now to it }
    }

    /**
     * A flight day's time before the flight: the drive to the airport of the trip note ("from XXX") from the town you leave, by road with your
     * OpenRouteService key, else about. Without an airport in the note, or from home, a round guess; home's place is never sent.
     */
    fun flightPre(ctx: Context, date: LocalDate, net: Boolean = false): FlightDay.Pre? {
        val t = TravelStore.trip(ctx) ?: return null
        val to = t.moveDest(date)?.takeIf { it.kind == Travel.Kind.FLIGHT } ?: return null
        val ap = Airports.of(to.airport) ?: return FlightDay.Pre(to.airport, FlightDay.DRIVE_DEFAULT, true)
        val o = t.originOn(date)
        if (o == null) {
            val h = RwStore.loadHome(ctx)
            val d = Hikes.about(LL(h.lat ?: return FlightDay.Pre(to.airport, FlightDay.DRIVE_DEFAULT, true), h.lon ?: return FlightDay.Pre(to.airport, FlightDay.DRIVE_DEFAULT, true)), ap)
            return FlightDay.Pre(to.airport, d.minutes, true)
        }
        val a = LL(o.lat ?: return FlightDay.Pre(to.airport, FlightDay.DRIVE_DEFAULT, true), o.lon ?: return FlightDay.Pre(to.airport, FlightDay.DRIVE_DEFAULT, true))
        val key = "${a.lat},${a.lon},${ap.lat},${ap.lon}"
        val now = System.currentTimeMillis()
        val d = driveMemo[key]?.takeIf { (at, d) -> !d.about || (!net && now - at in 0..60_000L) }?.second
            ?: HikeFinder.drive(ctx, a, ap, net).also { driveMemo[key] = now to it }
        return FlightDay.Pre(to.airport, d.minutes, d.about)
    }

    /** "✈ 21:00 from SFO · be there 19:00 · leave by 18:10 · run done by 16:40 · start your 1h12 by 15:28" on a day you fly (before the flight); else null. */
    fun flightLine(ctx: Context, date: LocalDate): String? = runCatching {
        val t = TravelStore.trip(ctx) ?: return@runCatching null
        if (!TravelStore.isTravelDay(ctx, date)) return@runCatching null
        val pre = flightPre(ctx, date) ?: return@runCatching null
        val dep = Travel.minuteOf(t.moveDest(date)?.depart) ?: return@runCatching null
        if (date == LocalDate.now() && java.time.LocalTime.now().let { it.hour * 60 + it.minute } >= dep) return@runCatching null
        val run = Weather.runOf(runCatching { weekRuns(ctx) }.getOrDefault(emptyList()), date.toString())
        FlightDay.line(dep, pre, run.minutes.takeIf { run.planned && !run.done })
    }.getOrNull()

    /** The destination of a move day, at its exact place when one is set; null when [date] is not a move day. */
    private fun moveDest(ctx: Context, date: LocalDate): Travel.Stop? {
        val t = TravelStore.trip(ctx) ?: return null
        if (!TravelStore.isTravelDay(ctx, date) || !t.isMoveDay(date)) return null
        val dest = t.moveDest(date)?.takeIf { it.located } ?: return null
        return TravelStore.placed(ctx, dest, date)
    }

    private fun moveParts(ctx: Context, trip: Travel.Trip, date: LocalDate): MoveParts? {
        val dest = moveDest(ctx, date) ?: return null
        val drive = runCatching { moveDrive(ctx, date) }.getOrNull()
        val flight = runCatching { flightPre(ctx, date) }.getOrNull()
        val sp = MoveSplit.of(trip, date, TravelStore.homeZone(ctx), driveMin = drive?.minutes ?: 0, preMin = flight?.total ?: 0) ?: return null
        val home = RwStore.loadHome(ctx)
        val origin = sp.origin.stop?.takeIf { it.located }?.let { TravelStore.placed(ctx, it, date) }
        // the origin by name, not "today's place": that is the destination once you've left
        val os = if (origin != null) TravelStore.overlayStop(home, origin) else if (TravelStore.rawStopFor(ctx, date) == null) RwStore.loadFor(ctx, date) else home
        return MoveParts(sp, os.copy(heatBlocks = false), TravelStore.overlayStop(home, dest), drive, flight)
    }

    /** One side's plan: that place's forecast, in that side's time zone, cut to its hours (before leaving / after arriving). */
    private fun partPlan(ctx: Context, date: LocalDate, sd: RwSettings, part: MoveSplit.Part, s: RwSettings, d: WxData,
                         week: List<Workout>, run: Weather.PlannedRun, now: Long?): Weather.DayPlan {
        val p = wholePlan(ctx, date, sd, part.zone, s, d, week, run, now)
        return runCatching { BusyTimes.trimPlan(p, MoveSplit.cutsOf(part), BusyTimes.Buffers(0, 0), part.zone, now) }.getOrDefault(p)
    }

    /** The whole day at one side's place, before it is cut to that side's hours. */
    private fun wholePlan(ctx: Context, date: LocalDate, sd: RwSettings, zone: ZoneId, s: RwSettings, d: WxData,
                          week: List<Workout>, run: Weather.PlannedRun, now: Long?): Weather.DayPlan {
        val dd: WxData? = if (sd.lat == s.lat && sd.lon == s.lon) d else { val la = sd.lat; val lo = sd.lon; if (la != null && lo != null) altData(ctx, la, lo) else null }
        return runCatching {
            if (dd == null) throw IllegalStateException("no forecast for that place yet")
            Weather.plan(date, dd.all, dd.rb, dd.suns, run, sd, now, zone, second = if (run.planned && !run.done) Weather.secondOf(week, date.toString()) else null, fine = dd.fine)
        }.getOrElse { Weather.plan(date, emptyList(), emptyList(), dd?.suns ?: emptyList(), run, sd, null, zone) }
    }

    /** The travel card's move day ([MoveCard]), with the travel hours; null on any other day, or without a forecast. */
    fun moveCard(ctx: Context, date: LocalDate): MoveCard? {
        val trip = TravelStore.trip(ctx) ?: return null
        val s = RwStore.load(ctx)
        if (s.lat == null || s.lon == null) return null
        val d = data(ctx) ?: return null
        val mv = moveParts(ctx, trip, date) ?: return null
        val week = runCatching { weekRuns(ctx) }.getOrDefault(emptyList())
        val run = Weather.runOf(week, date.toString())
        val nowSec = System.currentTimeMillis() / 1000
        val now = if (date == LocalDate.now()) nowSec else null
        val os = TravelStore.travelHours(mv.originSettings); val ds = TravelStore.travelHours(mv.destSettings)
        return MoveCard(date, trip, TravelStore.homeZone(ctx), mv.drive?.minutes ?: 0, mv.drive?.about ?: true, TravelStore.noteId(ctx) != null,
            wholePlan(ctx, date, os, mv.split.origin.zone, s, d, week, run, now), wholePlan(ctx, date, ds, mv.split.dest.zone, s, d, week, run, now),
            os, ds, now, mv.flight) { BusyStore.apply(ctx, it, now) }
    }

    /** Both sides of a move day, each with its own plan; null when [date] is not a move day (or no forecast is cached). */
    class MoveDayPlans(val split: MoveSplit.Split, val origin: Weather.DayPlan, val dest: Weather.DayPlan)

    fun moveDay(ctx: Context, date: LocalDate): MoveDayPlans? {
        val trip = TravelStore.trip(ctx) ?: return null
        val s = RwStore.load(ctx)
        if (s.lat == null || s.lon == null) return null
        val d = data(ctx) ?: return null
        val mv = moveParts(ctx, trip, date) ?: return null
        val week = runCatching { weekRuns(ctx) }.getOrDefault(emptyList())
        val run = Weather.runOf(week, date.toString())
        val nowSec = System.currentTimeMillis() / 1000
        val now = if (date == LocalDate.now()) nowSec else null
        return MoveDayPlans(mv.split, partPlan(ctx, date, mv.originSettings, mv.split.origin, s, d, week, run, now), partPlan(ctx, date, mv.destSettings, mv.split.dest, s, d, week, run, now))
    }

    /**
     * A move day's windows with their places, "Town A 07:00–09:00 · Town B 17:00–20:00 (local)" (today: those still ahead);
     * null on any other day.
     */
    fun moveLine(ctx: Context, date: LocalDate): String? = runCatching {
        val m = moveDay(ctx, date) ?: return@runCatching null
        val nowSec = System.currentTimeMillis() / 1000
        fun wins(p: Weather.DayPlan): List<Pair<Long, Long>> =
            if (p.noData) emptyList() else (if (date == LocalDate.now()) RwText.remaining(p, nowSec) else p.windows).map { it.start to it.end }
        MoveSplit.label(MoveSplit.nameOf(m.split.origin.stop), wins(m.origin), m.split.origin.zone,
            MoveSplit.nameOf(m.split.dest.stop), wins(m.dest), m.split.dest.zone, date)
    }.getOrNull()

    /** [n] with the move-day line added (a move day only). */
    private fun withMove(ctx: Context, n: RwText.Note, date: LocalDate): RwText.Note =
        moveLine(ctx, date)?.let { RwText.Note(n.title, n.body + "\n" + it) } ?: n

    /**
     * Travel widgets (move day): [date]'s plan at another place ([lat] / [lon], e.g. where you arrive), counting only windows from [fromSec].
     * Uses that place's cached forecast; null when none is cached yet (nothing is fetched here).
     */
    fun planAt(ctx: Context, date: LocalDate, lat: Double, lon: Double, fromSec: Long): Weather.DayPlan? {
        val s = RwStore.load(ctx)
        val dd = if (lat == s.lat && lon == s.lon) data(ctx) else altData(ctx, lat, lon)
        dd ?: return null
        val week = runCatching { weekRuns(ctx) }.getOrDefault(emptyList())
        val sd = runCatching { RwStore.loadFor(ctx, date) }.getOrDefault(s).copy(lat = lat, lon = lon)
        return runCatching {
            Weather.plan(date, dd.all, dd.rb, dd.suns, Weather.runOf(week, date.toString()), sd, fromSec, ZoneId.systemDefault(), fine = dd.fine)
        }.getOrNull()?.takeIf { !it.noData }?.let { BusyStore.apply(ctx, it, fromSec) }
    }

    /**
     * Display only: the combined forecast hours already cached for a place (the run-window place, or another trip stop's), or null.
     * Nothing is fetched and nothing changes which place run windows follow.
     */
    fun hoursAt(ctx: Context, lat: Double, lon: Double): List<Weather.Combined>? {
        val s = RwStore.load(ctx)
        val dd = if (lat == s.lat && lon == s.lon) data(ctx) else altData(ctx, lat, lon)
        return dd?.all?.takeIf { it.isNotEmpty() }
    }

    /** This week's sessions plus the planned ones over the next week (with their intervals.icu event ids). */
    fun weekRuns(ctx: Context): List<Workout> {
        val snap = Prefs.snapshot(ctx) ?: return emptyList()
        return snap.week + snap.ahead.filter { a -> snap.week.none { it.date == a.date && it.name == a.name && it.eventId == a.eventId } }
    }

    /** One day's plan (computed over the 7 days from today when it falls in that range, so it matches the Week list). */
    fun plan(ctx: Context, date: LocalDate): Weather.DayPlan? {
        val today = LocalDate.now()
        val offset = java.time.temporal.ChronoUnit.DAYS.between(today, date).toInt()
        if (offset in 0..6) return plans(ctx, today, 7).getOrNull(offset)
        return plans(ctx, date, 1).firstOrNull()
    }

    /**
     * Fallbacks for a run that can't be done in a window any more: a night run (the night window from the plan) and the treadmill at
     * today's gym with its leave-by time (and "then gym after" on a gym day). Empty when the run is done, not planned, or nothing fits.
     */
    fun fallbackLines(ctx: Context, p: Weather.DayPlan): List<String> {
        if (!NotifySettings.isOn(ctx, NotifySettings.cat("rw_fallback"))) return emptyList()
        val today = LocalDate.now()
        if (p.date != today || p.noData || !p.run.planned || p.run.done) return emptyList()
        val nowSec = System.currentTimeMillis() / 1000
        if (RwText.remaining(p, nowSec).isNotEmpty()) return emptyList()
        val zone = ZoneId.systemDefault()
        val nowMin = LocalTime.now().let { it.hour * 60 + it.minute }
        val night = Weather.ahead(p.night, nowSec, p.needSec, Weather.fitSec(p.needSec, p.run.minutes)).firstOrNull()
        // travelling: no home gym lines, a treadmill or hotel gym instead
        if (TravelStore.isTravelling(ctx, today)) return RwText.travelFallbackLines(night, zone)
        val cfg = GymHours.Store.config(ctx)
        val gym = GymHours.effectiveGym(cfg, GymStore.defaultGym(ctx), today)
        val h = GymHours.hoursFor(cfg, gym, today)
        val open = !h.isClosed && nowMin >= 0 && !GymHours.Store.needsSetup(ctx)   // no quoted gym hours until you have checked them
        val gymDay = runCatching { GymDay.isGymDay(ctx) }.getOrDefault(false)
        val by = GymHours.leaveBy(h.close, cfg.travelMin(gym), p.run.minutes)
        return RwText.fallbackLines(night, zone, if (open) cfg.title(gym) else null, h.close, by, nowMin, gymDay)
    }

    /** "Today: 07:00–14:00 · best for SubT 08:00–10:00" (plus the ② line) for the morning notification; null when there is no usable window today. */
    fun todayLine(ctx: Context): String? {
        val p = plan(ctx, LocalDate.now()) ?: return null
        if (p.noData || p.passed || p.run.done) return null
        val zone = ZoneId.systemDefault()
        p.split?.let { return "Run window: " + Weather.splitLabel(it, zone) }
        if (p.windows.isEmpty()) return null
        val n = RwText.dayNote(p, RwStore.load(ctx), zone, today = true, nowSec = System.currentTimeMillis() / 1000)
        return (listOf(n.title) + n.body.lines().filter { it.startsWith("②") } + listOfNotNull(moveLine(ctx, p.date))).joinToString("\n")
    }

    // ---------------------------------------------------------------- refreshing

    /** Fetches every source; [notify] also checks whether today's or tomorrow's best window moved and says so. */
    fun refresh(ctx: Context, notify: Boolean): WeatherApi.Report {
        val rep = WeatherApi.fetchAll(ctx)
        runCatching { fetchTripForecasts(ctx) }.onFailure { DebugLog.error("run windows: trip forecasts", it) }
        DebugLog.decision(ctx, "run windows refresh: sources ok=${rep.ok} failed=${rep.failed}, notify=$notify")
        if (rep.anyOk) {
            runCatching { data(ctx)?.let { Scoring.recordForecasts(ctx, it) } }
            runCatching { Scoring.observeTile(ctx, data(ctx)) }
            runCatching { checkWindows(ctx, notify) }
            if (notify) runCatching { Notifier.swapPrompts(ctx) }
            runCatching { Watch.evaluate(ctx) }
            runCatching { RwWidgets.renderAll(ctx) }
        }
        return rep
    }

    /**
     * Compares today's and tomorrow's windows with the ones last seen. Alerts only when the window itself changes (see
     * [RwText.windowChange]), never while you are inside an open window, plus one "You missed today's window" when the
     * last window has closed with the run not done, and the 1h30 heads-up.
     */
    private val GYM_HOLDS_LINE = "${GymHours.SESSION_MIN} min of holds at home after"

    private fun checkWindows(ctx: Context, notify: Boolean) {
        val zone = ZoneId.systemDefault()
        val nowSec = System.currentTimeMillis() / 1000
        val today = LocalDate.now()
        val plans = plans(ctx, today, 2, useNow = true)
        val trip = runCatching { TravelStore.trip(ctx) }.getOrNull()
        for (p in plans) {
            if (p.noData) continue
            val spans = RwText.spans(p.windows)
            val key = "rw_wins_${p.date}"
            val old0 = RwText.decode(RwStore.getStr(ctx, key))
            // travel: a day whose place changed starts afresh (no "window changed" just because it's another place)
            val old = if (trip == null) old0 else {
                val mvd = runCatching { moveDay(ctx, p.date) }.getOrNull()
                val lk = if (mvd != null && MoveSplit.destNow(mvd.split, if (p.date == today) nowSec else null)) "dest:${mvd.split.dest.stop?.city}"
                else RwStore.loadFor(ctx, p.date).let { "${it.lat},${it.lon}" }
                val same = RwStore.getStr(ctx, "rw_wloc_${p.date}") == lk
                RwStore.putStr(ctx, "rw_wloc_${p.date}", lk)
                if (same) old0 else null
            }
            RwStore.putStr(ctx, key, RwText.encode(spans))
            if (!notify || old == null || p.run.done || !p.run.planned) continue
            if (p.date == today && RwText.insideOpen(spans, nowSec)) continue
            if (!NotifySettings.isOn(ctx, NotifySettings.cat("rw_shift"))) continue
            RwText.windowChange(old, spans, zone)?.let { val n = withMove(ctx, it, p.date); Notifier.windowShifted(ctx, n.body, p.date, n.title) }
        }
        val p0 = plans.firstOrNull() ?: return
        if (!notify || p0.noData || !p0.run.planned || p0.run.done) return
        val spans = RwText.spans(p0.windows)
        if (NotifySettings.isOn(ctx, NotifySettings.cat("rw_missed")) && p0.date == today) {
            val nowMin0 = java.time.LocalTime.now().let { it.hour * 60 + it.minute }
            if (RwText.lateNudgeDue(spans, nowSec, nowMin0)) {
                val gymLine = runCatching {
                    if (!GymDay.isGymDay(ctx)) null
                    else if (TravelStore.isTravelling(ctx, today)) RwText.TRAVEL_GYM
                    else {
                        val cfg = GymHours.Store.config(ctx)
                        val gym = GymHours.effectiveGym(cfg, GymStore.defaultGym(ctx), today)
                        val h = GymHours.hoursFor(cfg, gym, today)
                        if (h.isClosed || nowMin0 >= h.close || GymHours.Store.needsSetup(ctx)) "Gym: $GYM_HOLDS_LINE"
                        else if (GymHours.stackStartBy(h.close, cfg.travelMin(gym), p0.run.minutes) >= nowMin0) "Gym mid-run: ${cfg.title(gym)} till ${GymHours.hhmm(h.close)}"
                        else "Gym: $GYM_HOLDS_LINE"
                    }
                }.getOrNull()
                val n = RwText.lateNudge(p0.run.name, p0.run.minutes, gymLine, nowMin0)
                Notifier.windowMissed(ctx, withMove(ctx, n, today), today, "$today|late")
            }
        }
        if (NotifySettings.isOn(ctx, NotifySettings.cat("rw_missed"))) {
            val closed = RwText.justClosed(spans, nowSec, p0.run.planned, p0.run.done, graceSec = 24 * 3600L)
            val nowMin = java.time.LocalTime.now().let { it.hour * 60 + it.minute }
            if (closed != null && RwText.missedDue(closed, spans, nowSec, nowMin)) {
                val tomorrow = plans.getOrNull(1)?.takeIf { !it.noData }?.let { RwText.spans(it.windows) }.orEmpty()
                val note0 = RwText.missedNote(closed, spans, tomorrow, nowSec, zone)
                val fb = runCatching { fallbackLines(ctx, p0) }.getOrDefault(emptyList())
                val note = if (fb.isEmpty()) note0 else RwText.Note(note0.title, note0.body + "\n" + fb.joinToString("\n"))
                Notifier.windowMissed(ctx, withMove(ctx, note, today), today, "$today|${closed.second}")
            }
        }
        runCatching { headsUp(ctx, plans) }
    }

    /**
     * The heads-up: [RwText.HEADS_UP_SEC] (1h30) or less left in the window you are in, today's run planned and not done:
     * one notice per window. Judged from the cached forecast, so it also works when a refresh failed.
     */
    fun headsUp(ctx: Context, plans: List<Weather.DayPlan> = plans(ctx, LocalDate.now(), 2, useNow = true)) {
        if (!NotifySettings.isOn(ctx, NotifySettings.cat("rw_left"))) return
        if (Weather.quiet(LocalTime.now().hour)) return
        val p0 = plans.firstOrNull()?.takeIf { it.date == LocalDate.now() } ?: return
        if (p0.noData) return
        val nowSec = System.currentTimeMillis() / 1000
        val w = RwText.headsUp(RwText.spans(p0.windows), nowSec, p0.run.planned, p0.run.done) ?: return
        val zone = ZoneId.systemDefault()
        val ready = NotifySettings.readyMin(ctx)
        val later = RwText.spans(p0.windows)
        val tomorrow = plans.getOrNull(1)?.takeIf { !it.noData && it.date == p0.date.plusDays(1) }?.let { RwText.spans(it.windows) }.orEmpty()
        val note = RwText.headsUpNote(w, nowSec, p0.run.name, zone, p0.run.minutes, ready, later, tomorrow)
        Notifier.windowLeft(ctx, withMove(ctx, note, p0.date), p0.date, w, fits = RwText.fits(w.second, nowSec, p0.run.minutes, ready))
    }

    /** When to look again for the heads-up: 1h30 before the next window closes today (epoch seconds), null when there is nothing to wait for. */
    fun nextHeadsUpAt(ctx: Context): Long? {
        if (!hasLocation(ctx) || !NotifySettings.isOn(ctx, NotifySettings.cat("rw_left"))) return null
        val p = plans(ctx, LocalDate.now(), 1, useNow = false).firstOrNull() ?: return null
        if (p.noData || !p.run.planned || p.run.done) return null
        val at = RwText.nextHeadsUpAt(RwText.spans(p.windows), System.currentTimeMillis() / 1000) ?: return null
        val hour = java.time.Instant.ofEpochSecond(at).atZone(ZoneId.systemDefault()).hour
        return at.takeUnless { Weather.quiet(hour) }
    }

    /** Refreshes when the cache is older than [maxAgeMin], outside quiet hours (22:00–05:00). */
    fun refreshIfDue(ctx: Context, maxAgeMin: Int) {
        if (!hasLocation(ctx) || Weather.quiet(LocalTime.now().hour)) return
        val age = System.currentTimeMillis() - (data(ctx)?.lastFetch ?: 0L)
        if (age > maxAgeMin * 60_000L) refresh(ctx, notify = true)
    }

    /** Background refresh for the screens; [done] runs on the main thread. Manual taps ([manual]) skip the retry throttle. */
    fun refreshAsync(ctx: Context, manual: Boolean, done: (WeatherApi.Report) -> Unit) {
        if (busy) return
        if (!manual && System.currentTimeMillis() - lastAttempt < 10 * 60_000L) return
        busy = true
        lastAttempt = System.currentTimeMillis()
        val app = ctx.applicationContext
        Thread {
            val r = runCatching { refresh(app, notify = false) }.getOrElse { WeatherApi.Report(emptyList(), listOf("Error")) }
            busy = false
            Handler(Looper.getMainLooper()).post { done(r) }
        }.start()
    }

    /** From a screen: fetch quietly when there is no data or it is over an hour old. */
    fun autoRefresh(ctx: Context, done: () -> Unit) {
        if (!hasLocation(ctx) || Weather.quiet(LocalTime.now().hour)) return
        val age = System.currentTimeMillis() - (data(ctx)?.lastFetch ?: 0L)
        if (age > 60 * 60_000L) refreshAsync(ctx, manual = false) { done() }
        else observeAsync(ctx, done)
    }

    @Volatile private var observing = false

    /** On app open with a fresh forecast: a stale (over 30 min) sky observation is re-read in daylight, then [done] runs on the main thread. */
    fun observeAsync(ctx: Context, done: () -> Unit) {
        if (observing || busy || !SkyObs.stale(ctx)) return
        observing = true
        val app = ctx.applicationContext
        Thread {
            runCatching { Scoring.observeTile(app, data(app)) }
            observing = false
            if (!SkyObs.stale(app)) Handler(Looper.getMainLooper()).post { runCatching { RwWidgets.renderAll(app) }; done() }
        }.start()
    }

    /** On a day with a planned run still ahead: check hourly from 05:00 until its window starts. */
    fun needsHourly(ctx: Context): Boolean {
        if (!hasLocation(ctx)) return false
        val hour = LocalTime.now().hour
        if (hour < 5 || hour >= 22) return false
        val p = plans(ctx, LocalDate.now(), 1, useNow = false).firstOrNull() ?: return false
        val last = p.windows.maxOfOrNull { it.end } ?: p.window?.end ?: return false
        // until the last window has closed (plus a check for the "missed" notice)
        return p.run.planned && !p.run.done && System.currentTimeMillis() / 1000 < last + 90 * 60
    }
}
