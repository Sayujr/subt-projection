package dev.subt.trainingwidget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt
import dev.subt.trainingwidget.WidgetRenderer as R0

// ---------------------------------------------------------------- the nine providers (each its own entry in the launcher's widget list)

/** Shared provider for the plan widgets: renders its [kind], keeps the 15-minute countdown tick armed. */
abstract class PlanWidgetProvider : BaseWidgetProvider() {
    abstract val kind: PlanWidgets.Kind

    override fun render(ctx: Context, mgr: AppWidgetManager, id: Int) = PlanWidgets.render(ctx, mgr, id, kind)

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        super.onUpdate(ctx, mgr, ids)
        PlanWidgets.armTick(ctx)
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == PlanWidgets.ACTION_TICK) {
            runCatching { PlanWidgets.renderAll(ctx) }
            PlanWidgets.armTick(ctx)
            return
        }
        super.onReceive(ctx, intent)
    }
}

/** A · Countdown (4×2): start by HH:MM to be done by 18:00. */
class PlanCountdownWidgetProvider : PlanWidgetProvider() { override val kind = PlanWidgets.Kind.COUNTDOWN }
/** B · Plan & fallback (4×2): next window and the backup; after 18:00 the night run / treadmill. */
class PlanFallbackWidgetProvider : PlanWidgetProvider() { override val kind = PlanWidgets.Kind.FALLBACK }
/** C · Small ring (2×2): time left to the start-by time. */
class PlanRingWidgetProvider : PlanWidgetProvider() { override val kind = PlanWidgets.Kind.RING }
/** D · Risk tile (2×2): traffic light, risk and the next slot. */
class PlanRiskWidgetProvider : PlanWidgetProvider() { override val kind = PlanWidgets.Kind.RISK }
/** E · Travel focus (4×3). */
class TravelFocusWidgetProvider : PlanWidgetProvider() { override val kind = PlanWidgets.Kind.TRAVEL_FOCUS }
/** F · Move day (4×2). */
class TravelMoveWidgetProvider : PlanWidgetProvider() { override val kind = PlanWidgets.Kind.MOVE_DAY }
/** G · Small travel (2×2). */
class TravelSmallWidgetProvider : PlanWidgetProvider() { override val kind = PlanWidgets.Kind.TRAVEL_SMALL }
/** H · Steps & floor (2×2). */
class TravelStepsWidgetProvider : PlanWidgetProvider() { override val kind = PlanWidgets.Kind.STEPS_FLOOR }
/** I · Move day (4×2), normal days: the run window and start-by, and steps against your target. */
class PlanMoveWidgetProvider : PlanWidgetProvider() { override val kind = PlanWidgets.Kind.MOVE_NORMAL }
/** Smart (4×2): countdown, then the fallback after 18:00, then ✓ done with the streak, with a progress ring. */
class PlanSmartWidgetProvider : PlanWidgetProvider() { override val kind = PlanWidgets.Kind.SMART }
/** Week strip (4×1): Mon–Sun runs, planned against done, from intervals.icu. */
class PlanWeekWidgetProvider : PlanWidgetProvider() { override val kind = PlanWidgets.Kind.WEEK_STRIP }
/** Trip strip (4×1, travel): the stops with a dot per day, today's day and the next move. */
class TravelTripWidgetProvider : PlanWidgetProvider() { override val kind = PlanWidgets.Kind.TRIP_STRIP }
/** Training Today (4×2): travel content while travelling, the Smart widget's content otherwise. */
class PlanAutoWidgetProvider : PlanWidgetProvider() { override val kind = PlanWidgets.Kind.AUTO }

/**
 * The plan widgets: for normal days countdown, plan & fallback, ring, risk tile, move day, Smart, the week strip and Training Today (which
 * switches to travel content by itself); for travel focus, move day, small travel, steps & floor and the trip strip. Data: today's planned run from intervals.icu (the same done-detection as Run windows), the run windows, travel mode, steps
 * and the week's load; the risk line from your own run history ([PlanCalc.risk]). Nothing here writes anywhere.
 */
object PlanWidgets {
    /** [strip]: the slim 4×1 layout. [travel]: reads "Trip over" / "Travel mode off" outside a trip (the auto-swap one doesn't). */
    enum class Kind(val cls: Class<*>, val small: Boolean, val travel: Boolean, val strip: Boolean = false) {
        COUNTDOWN(PlanCountdownWidgetProvider::class.java, false, false),
        FALLBACK(PlanFallbackWidgetProvider::class.java, false, false),
        RING(PlanRingWidgetProvider::class.java, true, false),
        RISK(PlanRiskWidgetProvider::class.java, true, false),
        TRAVEL_FOCUS(TravelFocusWidgetProvider::class.java, false, true),
        MOVE_DAY(TravelMoveWidgetProvider::class.java, false, true),
        TRAVEL_SMALL(TravelSmallWidgetProvider::class.java, true, true),
        STEPS_FLOOR(TravelStepsWidgetProvider::class.java, true, true),
        MOVE_NORMAL(PlanMoveWidgetProvider::class.java, false, false),
        SMART(PlanSmartWidgetProvider::class.java, false, false),
        WEEK_STRIP(PlanWeekWidgetProvider::class.java, false, false, strip = true),
        TRIP_STRIP(TravelTripWidgetProvider::class.java, false, true, strip = true),
        AUTO(PlanAutoWidgetProvider::class.java, false, false),
    }

    val PROVIDERS: List<Class<*>> = Kind.entries.map { it.cls }

    const val ACTION_TICK = "dev.subt.trainingwidget.PLAN_TICK"
    private const val TICK_MS = 15 * 60_000L

    // colours (as the mockups)
    private const val GREEN = 0xFF34C77B.toInt()
    private const val AMBER = 0xFFF5C542.toInt()
    private const val PURPLE = 0xFF7B6FCF.toInt()
    private const val RED = 0xFFE06666.toInt()
    private const val ORANGE = 0xFFF5A04A.toInt()
    private const val BLUE = 0xFF5BC8F5.toInt()
    private const val TRACK = 0xFF2A2F3A.toInt()
    private const val TEXT = 0xFFF2F4F8.toInt()
    private const val DIM = 0xFF9AA3B2.toInt()
    private const val GREY_SEG = 0xFF555A66.toInt()

    private val zone: ZoneId get() = ZoneId.systemDefault()

    // ---------------------------------------------------------------- rendering entry points

    fun ids(ctx: Context, mgr: AppWidgetManager = AppWidgetManager.getInstance(ctx)): List<Pair<Kind, Int>> =
        Kind.entries.flatMap { k -> mgr.getAppWidgetIds(ComponentName(ctx, k.cls)).map { k to it } }

    fun renderAll(ctx: Context) {
        val mgr = AppWidgetManager.getInstance(ctx)
        val all = ids(ctx, mgr)
        if (all.isEmpty()) return
        val d = Data(ctx)
        all.forEach { (k, id) -> runCatching { draw(ctx, mgr, id, k, d) }.onFailure { DebugLog.error("plan widget ${k.name}", it) } }
    }

    fun render(ctx: Context, mgr: AppWidgetManager, id: Int, kind: Kind) {
        runCatching { draw(ctx, mgr, id, kind, Data(ctx)) }.onFailure { DebugLog.error("plan widget ${kind.name}", it) }
    }

    private fun draw(ctx: Context, mgr: AppWidgetManager, id: Int, kind: Kind, d: Data) {
        val (w, h) = R0.sizeDp(mgr, id, if (kind.small) 150 else 300, if (kind.small) 150 else if (kind == Kind.TRAVEL_FOCUS) 220 else if (kind.strip) 80 else 150)
        mgr.updateAppWidget(id, build(ctx, kind, w, h, d))
    }

    /** Redraws at least every 15 minutes while a plan widget is placed: an inexact, non-waking alarm (nothing runs while the screen is off). */
    fun armTick(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            ctx, 0x504C,
            Intent(ctx, PlanCountdownWidgetProvider::class.java).setAction(ACTION_TICK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (runCatching { ids(ctx) }.getOrDefault(emptyList()).isEmpty()) { am.cancel(pi); return }
        val now = System.currentTimeMillis()
        val next = (now / TICK_MS + 1) * TICK_MS + 20_000L
        runCatching { am.set(AlarmManager.RTC, next, pi) }
    }

    // ---------------------------------------------------------------- what every widget reads, once per redraw

    internal class Data(val ctx: Context) {
        val today: LocalDate = LocalDate.now()
        val nowSec = System.currentTimeMillis() / 1000
        val nowMin = LocalTime.now().let { it.hour * 60 + it.minute }
        val t = PlanHistory.toggles(ctx)
        val creds = Prefs.credentials(ctx)
        val snap = Prefs.snapshot(ctx)
        val fresh = snap != null && snap.today == today.toString()
        val week = runCatching { RunWindows.weekRuns(ctx) }.getOrDefault(emptyList())
        val run = Weather.runOf(week, today.toString())
        val runTomorrow = Weather.runOf(week, today.plusDays(1).toString())
        val plans = if (RunWindows.hasLocation(ctx)) runCatching { RunWindows.plans(ctx, today, 2) }.getOrDefault(emptyList()) else emptyList()
        val p0 = plans.getOrNull(0)?.takeIf { !it.noData }
        val p1 = plans.getOrNull(1)?.takeIf { !it.noData }
        val mode = PlanCalc.mode(run.planned, run.done, nowMin)
        val ahead: List<Weather.Window> = p0?.let { RwText.remaining(it, nowSec) }.orEmpty()
        val nightAhead: List<Weather.Window> = p0?.let { Weather.ahead(it.night, nowSec, it.needSec, Weather.fitSec(it.needSec, it.run.minutes)) }.orEmpty()
        val gymDay by lazy { runCatching { GymDay.isGymDay(ctx) }.getOrDefault(false) }
        val buffer by lazy { PlanCalc.bufferMin(NotifySettings.readyMin(ctx), gymDay) }
        /** Busy times (on this phone): today's blocks, the buffers, and the start-by around them (null with none: the plain 18:00 rule). */
        val busyBuf: BusyTimes.Buffers by lazy { runCatching { BusyStore.buffers(ctx) }.getOrDefault(BusyTimes.Buffers()) }
        val busy: List<BusyBlock> by lazy { busyOn(today) }
        val busyStart: BusyTimes.Start? by lazy {
            if (busy.isEmpty()) null else runCatching { BusyTimes.startPlan(run.minutes, buffer, BusyTimes.spans(busy, busyBuf.before, busyBuf.after), nowMin) }.getOrNull()
        }
        val startBy by lazy { busyStart?.startBy ?: PlanCalc.startBy(run.minutes, buffer) }
        /** When the run must be over: 18:00, or a busy block's start minus the get-ready time. */
        val endBy by lazy { busyStart?.endBy ?: PlanCalc.DEADLINE_MIN }
        /** "or after 19:15" / "not before 10:15"; null without busy times. */
        val busyNote: String? by lazy { busyStart?.note }
        /** Busy minutes still ahead until 21:00 (the steps pace leaves them out). */
        val busyAhead: Int by lazy { if (busy.isEmpty()) 0 else BusyTimes.busyMinutes(busy, maxOf(nowMin, PlanCalc.WAKE_MIN), PlanCalc.LATE_MIN) }
        fun busyOn(date: LocalDate): List<BusyBlock> = runCatching { BusyStore.blocksOn(ctx, date) }.getOrDefault(emptyList())
        val history: List<PlanCalc.DayRec> by lazy { runCatching { PlanHistory.load(ctx) }.getOrDefault(emptyList()) }
        val risk: PlanCalc.Risk? by lazy {
            if (mode != PlanCalc.Mode.COUNTDOWN && mode != PlanCalc.Mode.FALLBACK) null
            else PlanCalc.risk(history, today, nowMin, onlyFallbackLeft = p0 != null && ahead.isEmpty())
        }
        /** "Risk X% → Y% if you start by HH:MM": only before the start-by time, with the countdown on. */
        val earlier: PlanMore.Earlier? by lazy {
            if (mode != PlanCalc.Mode.COUNTDOWN || !t.countdown) null
            else runCatching { PlanMore.earlierStart(history, today, nowMin, startBy, onlyFallbackLeft = p0 != null && ahead.isEmpty()) }.getOrNull()
        }
        val profile by lazy { runCatching { PhaseStore.profile(ctx) }.getOrDefault(PhaseNotify.Profile.NORMAL) }
        val riskAllowed by lazy { PlanCalc.showRisk(profile) }
        /** The last days before an A / B / C race and race day: no risk and nothing red on any widget. */
        val positiveOnly by lazy { PlanMore.positiveOnly(profile) }
        /** "Race in N days" (and "Taper on track ✓" only when true), shown in those days unless switched off. */
        val race: PreRace? by lazy { if (!positiveOnly || !t.prerace) null else runCatching { preRace(ctx, today, snap) }.getOrNull() }
        /** Today's top route near the stay (travelling, once worked out). */
        val route: RouteStore.Brief? by lazy {
            runCatching {
                RouteStore.summaryFor(ctx, today)?.takeIf { it.date == today }?.let { sum ->
                    sum.picks.firstOrNull { it.name == RouteStore.savedPick(ctx, sum.key) } ?: sum.picks.firstOrNull()
                }
            }.getOrNull()
        }
        /** The stop's weather now, from what is on the phone. */
        val stopWx: StopWeather.Now? by lazy {
            runCatching { val s = TravelStore.uiStop(ctx); val la = s?.lat; val lo = s?.lon; if (la != null && lo != null) StopWeather.cached(ctx, la, lo) else null }.getOrNull()
        }
        val streak: Int? by lazy { runCatching { Streaks.compute(ctx)?.dayStreak }.getOrNull() }
        // travel
        val trip = runCatching { TravelStore.trip(ctx) }.getOrNull()
        val travelling = runCatching { TravelStore.isTravellingForUi(ctx, today) }.getOrDefault(false)   // display: the real trip or the preview
        val preview = runCatching { PreviewStore.active(ctx) }.getOrDefault(false)
        private val town = if (preview) null else runCatching { TravelStore.town(ctx) }.getOrNull()
        /** A move day, and you haven't left yet. */
        val moving = town?.leg != null && !town.left
        val stop = if (preview) PreviewStore.stop(ctx) else town?.stop
        val info by lazy { TravelStore.uiPhase(ctx, today) }
        val tctx by lazy { snap?.let { s -> runCatching { TravelWrites.ctx(ctx, s, today) }.getOrNull() } }
        val lands by lazy { tctx?.let { c -> runCatching { TravelPlan.weekLands(c, TravelWrites.savedPlan(ctx).filter { !it.date.isBefore(today) }) }.getOrNull() } }
        val steps by lazy { runCatching { StepsStore.view(ctx) }.getOrNull() }
        val stepsTarget: Int? by lazy { runCatching { StepsStore.targetToday(ctx) }.getOrNull() }
        val coords: Pair<Double, Double>? by lazy {
            val s = runCatching { TravelStore.uiStop(ctx) }.getOrNull()
            val la = s?.lat; val lo = s?.lon
            if (travelling && la != null && lo != null) la to lo
            else RwStore.load(ctx).let { r -> val a = r.lat; val b = r.lon; if (a != null && b != null) a to b else null }
        }

        fun showRisk(): Boolean = t.risk && riskAllowed && risk != null
    }

    /** [days] to the race (0 = race day), its priority, whether the taper is on track, and the Form line (intervals.icu's Form). */
    internal data class PreRace(val days: Int, val cat: String, val onTrack: Boolean, val formLine: String?)

    /** Built from the race phase the app already uses ([PhaseStore.raceInfo]) and the existing taper check; Form as intervals.icu gives it. */
    private fun preRace(ctx: Context, today: LocalDate, s: Snapshot?): PreRace? {
        val info = PhaseStore.raceInfo(ctx, today, s) ?: return null
        if (info.stage != RacePhases.Stage.TAPER && info.stage != RacePhases.Stage.RACE_DAY) return null
        val days = if (info.stage == RacePhases.Stage.RACE_DAY) 0 else info.toRace
        var onTrack = false
        var formLine: String? = null
        if (s != null && days > 0) {
            val rd = info.race.date
            val r = s.races.firstOrNull { it.date == rd.toString() }
            val series = (s.days + s.proj).distinctBy { it.date }.sortedBy { it.date }
            val tt = r?.let { Taper.targets(series, rd, it.category, RaceDistance.of(it.distanceM, it.name), Prefs.raceHistory(ctx)?.second.orEmpty(), Prefs.taperPreset(ctx)) }
            val eve = series.firstOrNull { it.date == rd.minusDays(1).toString() }
            val form = s.days.lastOrNull { it.date <= today.toString() }?.shownForm
            onTrack = PlanMore.taperOnTrack(eve?.atl, tt?.fatHi, form)
            if (onTrack && form != null) formLine = "${FormZone.of(form).label}: Form ${FormCalc.fmt(form)} from intervals.icu"
        }
        return PreRace(days, PlanMore.raceCat(info.race.category), onTrack, formLine)
    }

    // ---------------------------------------------------------------- small helpers

    private fun dayMin(sec: Long): Int = Instant.ofEpochSecond(sec).atZone(zone).toLocalTime().let { it.hour * 60 + it.minute }
    private fun hm(sec: Long) = Weather.hhmm(sec, zone)
    private fun range(w: Weather.Window) = Weather.range(w, zone)

    private fun winColor(w: Weather.Window) = if (w.night || w.narrow) AMBER else GREEN

    /** "dry · 52°F (11°C) · UV 0" for a window. */
    private fun wxLine(w: Weather.Window): String {
        val parts = ArrayList<String>()
        parts += if (w.wet) "wet" else "dry"
        val tc = listOfNotNull(w.minTemp, w.maxTemp).takeIf { it.isNotEmpty() }?.average()
        tc?.let { parts += PlanCalc.temp(it) }
        if (!w.night) parts += "UV ${w.maxUv.roundToInt()}"
        return parts.joinToString(" · ")
    }

    private fun riskColor(l: PlanCalc.Level) = when (l) { PlanCalc.Level.LOW -> GREEN; PlanCalc.Level.MEDIUM -> AMBER; PlanCalc.Level.HIGH -> RED }

    private fun runLabel(r: Weather.PlannedRun): String =
        if (Regex("\\d").containsMatchIn(r.name)) r.name else "${r.name} · ${PlanCalc.dur(r.minutes)}"

    /** The day's first window for tomorrow (or the best), as "HH:MM–HH:MM". */
    private fun tomorrowWin(d: Data): Weather.Window? = d.p1?.let { it.windows.firstOrNull() ?: it.window }

    private fun appTap(ctx: Context) = R0.appIntent(ctx, "HOME")

    private fun planTap(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0x504D, TravelActivity.intent(ctx, TravelActivity.MODE_PLAN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun heatTap(ctx: Context, lat: Double, lon: Double, req: Int = 0x504E): PendingIntent = R0.browser(ctx, req, PlanCalc.heatmapUrl(lat, lon))

    /** Today's run windows and plan (the day screen). */
    private fun todayPlanTap(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0x5053, Intent(ctx, RunWindowActivity::class.java).putExtra(RunWindowActivity.EXTRA_DATE, LocalDate.now().toString())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Directions to the route's start (Google Maps, else the browser): walking, or driving when you drive there. */
    private fun goTap(ctx: Context, b: RouteStore.Brief): PendingIntent {
        val (la, lo) = b.trail.firstOrNull() ?: (b.lat to b.lon)
        val drive = b.access.startsWith("Drive", ignoreCase = true)
        val i = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(RGeo.mapsWebUrl(la, lo, drive))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(ctx, 0x5052, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun tripTap(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0x5054, TravelActivity.intent(ctx, TravelActivity.MODE_TRIP).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Day bar segments (minutes after midnight, colour) for a plan: windows green / amber, split amber, night fallback purple. */
    private fun segs(p: Weather.DayPlan?): List<Triple<Int, Int, Int>> {
        p ?: return emptyList()
        val out = ArrayList<Triple<Int, Int, Int>>()
        p.windows.forEach { out += Triple(dayMin(it.start), dayMin(it.end).let { e -> if (e == 0) 24 * 60 else e }, winColor(it)) }
        p.split?.let { sp -> listOf(sp.first, sp.second).forEach { out += Triple(dayMin(it.start), dayMin(it.end), AMBER) } }
        p.night.forEach { out += Triple(dayMin(it.start), dayMin(it.end).let { e -> if (e == 0) 24 * 60 else e }, PURPLE) }
        return out
    }

    // ---------------------------------------------------------------- build

    internal fun build(ctx: Context, kind: Kind, wDp: Int, hDp: Int, d: Data = Data(ctx)): RemoteViews {
        val v = RemoteViews(ctx.packageName, if (kind.small) R.layout.widget_plan_small else if (kind.strip) R.layout.widget_plan_strip else R.layout.widget_plan_wide)
        val root = if (kind.small) R.id.ps_root else if (kind.strip) R.id.pst_root else R.id.pw_root
        v.setOnClickPendingIntent(root, appTap(ctx))
        // no data yet: one honest line, never a guessed "rest day"
        val msg = when {
            d.creds == null -> "Tap to connect intervals.icu"
            d.snap == null -> "Loading…"
            kind.travel && !d.travelling -> when {
                d.trip != null && !d.today.isBefore(d.trip.start) -> "Trip over — long-press to remove"
                d.trip != null -> "Travel mode off · trip starts ${d.trip.start.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)} ${d.trip.start.dayOfMonth}"
                else -> "Travel mode off · tap to open the app"
            }
            !d.fresh -> "Updating for today…"
            else -> null
        }
        if (msg != null) {
            if (d.creds == null) v.setOnClickPendingIntent(root, R0.setupIntent(ctx))
            if (!kind.small && !kind.strip) { v.setViewVisibility(R.id.pw_big, View.GONE); v.setViewVisibility(R.id.pw_sub, View.GONE); v.setViewVisibility(R.id.pw_status, View.GONE) }
            message(v, kind, msg)
            return v
        }
        when (kind) {
            Kind.COUNTDOWN, Kind.FALLBACK -> normalWide(ctx, v, kind, wDp, hDp, d)
            Kind.RING -> ring(ctx, v, wDp, hDp, d)
            Kind.RISK -> riskTile(ctx, v, wDp, hDp, d)
            Kind.TRAVEL_FOCUS -> travelFocus(ctx, v, wDp, hDp, d, compact = false)
            Kind.MOVE_DAY -> moveDay(ctx, v, wDp, hDp, d)
            Kind.TRAVEL_SMALL -> travelSmall(ctx, v, d)
            Kind.STEPS_FLOOR -> stepsFloor(ctx, v, wDp, hDp, d)
            Kind.MOVE_NORMAL -> moveNormal(ctx, v, wDp, hDp, d)
            Kind.SMART -> smart(ctx, v, wDp, hDp, d)
            Kind.WEEK_STRIP -> weekStrip(ctx, v, wDp, hDp, d)
            Kind.TRIP_STRIP -> tripStrip(ctx, v, wDp, hDp, d)
            Kind.AUTO -> when (PlanMore.autoMode(d.travelling, d.moving, d.t.auto)) {
                PlanMore.AutoMode.NORMAL -> smart(ctx, v, wDp, hDp, d)
                PlanMore.AutoMode.TRAVEL -> travelFocus(ctx, v, wDp, hDp, d, compact = true)
                PlanMore.AutoMode.MOVE -> moveDay(ctx, v, wDp, hDp, d)
            }
        }
        runCatching { wireTaps(ctx, v, kind, d) }.onFailure { DebugLog.error("plan widget taps ${kind.name}", it) }
        return v
    }

    // ---------------------------------------------------------------- taps: each part opens its own screen (empty space: Today)

    private fun runWinTap(ctx: Context, date: LocalDate, req: Int): PendingIntent = PendingIntent.getActivity(
        ctx, req, Intent(ctx, RunWindowActivity::class.java).putExtra(RunWindowActivity.EXTRA_DATE, date.toString())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun todayWinTap(ctx: Context, d: Data) = runWinTap(ctx, d.today, 0x5060)
    private fun tomorrowWinTap(ctx: Context, d: Data) = runWinTap(ctx, d.today.plusDays(1), 0x5061)

    /** Today's finished run in intervals.icu (its activity id), when the snapshot has it. */
    private fun doneRunId(d: Data): String? = d.snap?.week?.lastOrNull {
        it.date == d.today.toString() && it.status == WorkoutStatus.DONE && it.activityId != null && it.type.contains("Run", ignoreCase = true)
    }?.activityId

    private fun workoutTap(ctx: Context, id: String): PendingIntent = PendingIntent.getActivity(
        ctx, 0x5062, Intent(ctx, WorkoutActivity::class.java).putExtra(WorkoutActivity.EXTRA_ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun stepsTap(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0x5063, Intent(ctx, MainActivity::class.java).setData(android.net.Uri.parse("trainingtoday://screen/STREAKS/steps"))
            .putExtra(MainActivity.EXTRA_TAB, "STREAKS").putExtra(MainActivity.EXTRA_SCROLL, MainActivity.SCROLL_STEPS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * Title / "Done ✓" → the workout (done) or today's run window; the day bar, times and risk → that day's run window ("tomorrow …"
     * → tomorrow's); the streak and the done ring → Streaks; steps → Streaks › Steps; week load → Week; long run → Plan ahead.
     * Buttons keep their own targets, and the background still opens Today.
     */
    private fun wireTaps(ctx: Context, v: RemoteViews, kind: Kind, d: Data) {
        if (kind.strip) return
        val doneOrRest = d.mode == PlanCalc.Mode.DONE || d.mode == PlanCalc.Mode.REST
        val runId = if (d.mode == PlanCalc.Mode.DONE) doneRunId(d) else null
        val today = runId?.let { workoutTap(ctx, it) } ?: todayWinTap(ctx, d)
        if (kind.small) {
            when (kind) {
                Kind.RING, Kind.RISK -> v.setOnClickPendingIntent(R.id.ps_root, if (doneOrRest) (runId?.let { workoutTap(ctx, it) } ?: tomorrowWinTap(ctx, d)) else todayWinTap(ctx, d))
                Kind.STEPS_FLOOR -> v.setOnClickPendingIntent(R.id.ps_root, stepsTap(ctx))
                else -> {}
            }
            return
        }
        val travel = kind.travel || kind == Kind.MOVE_NORMAL ||
            (kind == Kind.AUTO && PlanMore.autoMode(d.travelling, d.moving, d.t.auto) != PlanMore.AutoMode.NORMAL)
        // the parts every wide widget shares
        v.setOnClickPendingIntent(R.id.pw_steps_bar, stepsTap(ctx))
        v.setOnClickPendingIntent(R.id.pw_steps_text, stepsTap(ctx))
        v.setOnClickPendingIntent(R.id.pw_stat0, R0.appIntent(ctx, "WEEK"))
        v.setOnClickPendingIntent(R.id.pw_stat1, stepsTap(ctx))
        v.setOnClickPendingIntent(R.id.pw_stat2, planTap(ctx))
        v.setOnClickPendingIntent(R.id.pw_risk, todayWinTap(ctx, d))
        if (travel) { v.setOnClickPendingIntent(R.id.pw_bar, todayWinTap(ctx, d)); return }
        if (doneOrRest) {
            val tmr = tomorrowWinTap(ctx, d)
            v.setOnClickPendingIntent(R.id.pw_title, today)
            // Smart shows "Done ✓ 1h10" big; A / B show tomorrow's window there
            v.setOnClickPendingIntent(R.id.pw_big, if (kind == Kind.SMART || kind == Kind.AUTO) today else tmr)
            v.setOnClickPendingIntent(R.id.pw_sub, tmr)
            v.setOnClickPendingIntent(R.id.pw_bar, tmr)
            v.setOnClickPendingIntent(R.id.pw_status, R0.appIntent(ctx, "STREAKS"))
            v.setOnClickPendingIntent(R.id.pw_side, R0.appIntent(ctx, "STREAKS"))
        } else {
            val win = todayWinTap(ctx, d)
            for (id in listOf(R.id.pw_title, R.id.pw_big, R.id.pw_sub, R.id.pw_bar, R.id.pw_side)) v.setOnClickPendingIntent(id, win)
        }
    }

    private fun message(v: RemoteViews, kind: Kind, t: String) {
        if (kind.strip) {
            v.setViewVisibility(R.id.pst_img, View.GONE)
            set(v, R.id.pst_text, t, DIM)
        } else if (kind.small) {
            set(v, R.id.ps_top, t, DIM)
            v.setViewVisibility(R.id.ps_fill, View.VISIBLE)
        } else {
            set(v, R.id.pw_title, t, DIM)
        }
    }

    /** Sets a text and shows it, or hides the view (GONE) when there is nothing to say. */
    private fun set(v: RemoteViews, id: Int, t: CharSequence?, color: Int? = null) {
        if (t.isNullOrBlank()) { v.setViewVisibility(id, View.GONE); return }
        v.setViewVisibility(id, View.VISIBLE)
        v.setTextViewText(id, t)
        if (color != null) v.setTextColor(id, color)
    }

    private fun px(ctx: Context, dp: Float) = (dp * ctx.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)

    private fun barImage(ctx: Context, v: RemoteViews, id: Int, wDp: Int, p: Weather.DayPlan?, nowMin: Int?, d: Data, markers: Boolean = true) {
        if (!d.t.bar) { v.setViewVisibility(id, View.GONE); return }
        v.setViewVisibility(id, View.VISIBLE)
        val busy = p?.let { d.busyOn(it.date) }.orEmpty().map { it.startMin to it.endMin }
        v.setImageViewBitmap(id, PlanDraw.bar(ctx, segs(p), nowMin, px(ctx, (wDp - 28).coerceAtLeast(120).toFloat()), px(ctx, 30f), markers, noRed = d.positiveOnly,
            busy = busy, busyBefore = d.busyBuf.before, busyAfter = d.busyBuf.after))
    }

    /** [arrow]: "Risk X% → Y% if you start by HH:MM" when an earlier start lowers it (A, Smart, Training Today). */
    private fun riskLine(v: RemoteViews, id: Int, d: Data, arrow: Boolean = false) {
        val r = d.risk
        if (!d.showRisk() || r == null) { v.setViewVisibility(id, View.GONE); return }
        val e = d.earlier?.takeIf { arrow && d.t.arrow && d.t.pct }
        if (e != null) set(v, id, PlanMore.earlierLine(e), riskColor(e.x.level))
        else set(v, id, PlanCalc.riskLine(r, d.t.pct, d.streak), riskColor(r.level))
    }

    // ---------------------------------------------------------------- A · countdown and B · plan & fallback

    private fun normalWide(ctx: Context, v: RemoteViews, kind: Kind, wDp: Int, hDp: Int, d: Data) {
        val tight = hDp < 125
        // the last days before a race: "Race in N days", taper on track only when it is, else just the plan
        if (d.race != null && (d.mode == PlanCalc.Mode.COUNTDOWN || d.mode == PlanCalc.Mode.FALLBACK)) { preRaceWide(ctx, v, wDp, d); return }
        when (d.mode) {
            PlanCalc.Mode.DONE, PlanCalc.Mode.REST -> doneWide(ctx, v, wDp, d, streak = kind == Kind.COUNTDOWN)
            PlanCalc.Mode.FALLBACK -> fallbackWide(ctx, v, wDp, d)
            PlanCalc.Mode.COUNTDOWN -> if (kind == Kind.COUNTDOWN) countdownWide(ctx, v, wDp, hDp, tight, d) else planWide(ctx, v, wDp, tight, d)
        }
    }

    /** [streak]: A shows "✓ streak N d" at the top right once the run is done. */
    private fun doneWide(ctx: Context, v: RemoteViews, wDp: Int, d: Data, streak: Boolean = false) {
        set(v, R.id.pw_title, if (d.mode == PlanCalc.Mode.DONE) "✓ ${runLabel(d.run)} done" else "✓ Rest day", GREEN)
        set(v, R.id.pw_status, if (streak && d.mode == PlanCalc.Mode.DONE) d.streak?.takeIf { it > 0 }?.let { "✓ streak $it d" } else null, GREEN)
        d.race?.let { set(v, R.id.pw_status, "🏁 " + PlanMore.raceIn(it.days), GREEN) }
        val tw = tomorrowWin(d)
        set(v, R.id.pw_big, if (tw != null) "Tomorrow ${range(tw)}" else "Tomorrow", GREEN)
        set(v, R.id.pw_sub, if (d.runTomorrow.planned) runLabel(d.runTomorrow) else "nothing planned tomorrow", DIM)
        if (d.t.weather && tw != null) { set(v, R.id.pw_side2, wxLine(tw), DIM); v.setViewVisibility(R.id.pw_side, View.VISIBLE); set(v, R.id.pw_side1, null) }
        barImage(ctx, v, R.id.pw_bar, wDp, d.p1, null, d)
        v.setViewVisibility(R.id.pw_risk, View.GONE)
    }

    /**
     * A · Countdown: start by HH:MM, the route line when today's top route is known, the day bar, the risk line with what an earlier start
     * does, and Heatmap › / Today's plan ›. With the buttons on and not much height, "to finish by" makes room and the time left moves up
     * into the corner.
     */
    private fun countdownWide(ctx: Context, v: RemoteViews, wDp: Int, hDp: Int, tight0: Boolean, d: Data) {
        val buttons = buttonsA(ctx, v, d)
        val tight = tight0 || (buttons && hDp < 175)
        set(v, R.id.pw_title, "Run today: ${runLabel(d.run)}", TEXT)
        set(v, R.id.pw_status, "not done yet", AMBER)
        val left = PlanCalc.leftMin(d.startBy, d.nowMin)
        if (d.t.countdown) {
            if (left >= 0) {
                set(v, R.id.pw_big, "Start by ${PlanCalc.hhmm(d.startBy)}", if (left < 30) AMBER else GREEN)
                set(v, R.id.pw_sub, if (tight) null else listOfNotNull("to finish by ${PlanCalc.hhmm(d.endBy)} · ${PlanCalc.dur(left)} left", d.busyNote).joinToString(" · "), DIM)
                if (tight && !tight0) set(v, R.id.pw_status, "${PlanCalc.dur(left)} left", TEXT)
            } else {
                set(v, R.id.pw_big, "Start now", AMBER)
                set(v, R.id.pw_sub, if (tight) null else "done ~${PlanCalc.hhmm(d.nowMin + d.run.minutes + d.buffer)} · still counts till ${PlanCalc.hhmm(PlanCalc.LATE_MIN)}", DIM)
            }
            side(v, d, tight)
        } else {
            val w = d.ahead.firstOrNull()
            set(v, R.id.pw_big, if (w != null) "Go ${range(w)}" else "No window left today", if (w != null) winColor(w) else AMBER)
            set(v, R.id.pw_sub, if (!tight && d.t.weather && w != null) wxLine(w) else null, DIM)
        }
        set(v, R.id.pw_where, if (tight0) null else routeLine(d), GREEN)
        barImage(ctx, v, R.id.pw_bar, wDp, d.p0, d.nowMin, d)
        riskLine(v, R.id.pw_risk, d, arrow = true)
    }

    /** A's buttons: Heatmap › (the Strava heatmap where you are) and Today's plan › (today's run windows). False when none shows. */
    private fun buttonsA(ctx: Context, v: RemoteViews, d: Data): Boolean {
        if (!d.t.buttons) { v.setViewVisibility(R.id.pw_buttons, View.GONE); return false }
        v.setViewVisibility(R.id.pw_buttons, View.VISIBLE)
        val c = d.coords
        if (d.t.heatmap && c != null) { set(v, R.id.pw_btn0, "Heatmap ›"); v.setOnClickPendingIntent(R.id.pw_btn0, heatTap(ctx, c.first, c.second, 0x5050)) }
        else v.setViewVisibility(R.id.pw_btn0, View.GONE)
        set(v, R.id.pw_btn1, "Today's plan ›"); v.setOnClickPendingIntent(R.id.pw_btn1, todayPlanTap(ctx))
        v.setViewVisibility(R.id.pw_btn2, View.GONE)
        return true
    }

    /** "Creek loop · shaded til 17:30 · dry 52°F (11°C)": today's top route (Where line on, once routes are worked out) and the window's weather. */
    private fun routeLine(d: Data): String? {
        if (!PlanHistory.isOn(d.ctx, "w_where")) return null
        val b = d.route ?: return null
        val w = d.ahead.firstOrNull()
        val wx = w?.takeIf { d.t.weather }?.let { win ->
            listOfNotNull(if (win.wet) "wet" else "dry", listOfNotNull(win.minTemp, win.maxTemp).takeIf { it.isNotEmpty() }?.average()?.let { PlanCalc.temp(it) }).joinToString(" ")
        }
        return listOfNotNull(b.name, if (b.night) null else PlanMore.shadeShort(b.byHour), wx).joinToString(" · ")
    }

    // ---------------------------------------------------------------- the last days before a race (positive only)

    /** "🏁 Race in 3 days · B race", then "Taper on track ✓" with Form from intervals.icu only when that is true, else just today's plan. */
    private fun preRaceWide(ctx: Context, v: RemoteViews, wDp: Int, d: Data) {
        val r = d.race ?: return
        set(v, R.id.pw_title, "🏁 " + PlanMore.raceIn(r.days), TEXT)
        set(v, R.id.pw_status, r.cat, DIM)
        val w = d.ahead.firstOrNull()
        val night = d.nightAhead.firstOrNull()
        val late = d.nowMin >= PlanCalc.LATE_MIN
        val (planBig, planCol) = when {
            late -> (tomorrowWin(d)?.let { "Tomorrow ${range(it)}" } ?: "Fresh start tomorrow") to GREEN
            w != null && w.start <= d.nowSec + 900 -> "Now → ${hm(w.end)}" to GREEN
            w != null -> "Go ${range(w)}" to GREEN
            night != null -> "Night run ${range(night)}" to PURPLE
            else -> "Treadmill any time" to PURPLE
        }
        val today = "Today ${runLabel(d.run)}"
        if (r.onTrack) {
            set(v, R.id.pw_big, "Taper on track ✓", GREEN)
            set(v, R.id.pw_sub, r.formLine, DIM)
            set(v, R.id.pw_extra, "$today · ${planBig.replaceFirstChar { it.lowercase() }}", TEXT)
        } else {
            set(v, R.id.pw_big, planBig, planCol)
            set(v, R.id.pw_sub, today, DIM)
        }
        v.setViewVisibility(R.id.pw_side, View.GONE)
        barImage(ctx, v, R.id.pw_bar, wDp, if (late) d.p1 else d.p0, if (late) null else d.nowMin, d)
        v.setViewVisibility(R.id.pw_risk, View.GONE)
    }

    /** Right column: the best stretch now ("Best now → 17:20" inside a window, else the next one) and its weather. */
    private fun side(v: RemoteViews, d: Data, tight: Boolean) {
        val w = d.ahead.firstOrNull() ?: run { v.setViewVisibility(R.id.pw_side, View.GONE); return }
        v.setViewVisibility(R.id.pw_side, View.VISIBLE)
        set(v, R.id.pw_side1, if (w.start <= d.nowSec + 900) "Best now → ${hm(w.end)}" else "Next ${range(w)}", TEXT)
        set(v, R.id.pw_side2, if (d.t.weather && !tight) wxLine(w) else null, DIM)
    }

    private fun planWide(ctx: Context, v: RemoteViews, wDp: Int, tight: Boolean, d: Data) {
        set(v, R.id.pw_title, "Run today: ${runLabel(d.run)}", TEXT)
        set(v, R.id.pw_status, "not done yet", AMBER)
        val w = d.ahead.firstOrNull()
        set(v, R.id.pw_big, when {
            w == null && d.p0 == null -> "Set a location for run windows"
            w == null -> "No outdoor window left"
            w.start <= d.nowSec + 900 -> "Now → ${hm(w.end)}"
            else -> "Next ${range(w)}"
        }, if (w != null) winColor(w) else AMBER)
        val night = d.nightAhead.firstOrNull()
        set(v, R.id.pw_sub, if (night != null) "Backup: night run ${range(night)} · or treadmill" else "Backup: treadmill any time", DIM)
        if (w != null && d.t.weather && !tight) { v.setViewVisibility(R.id.pw_side, View.VISIBLE); set(v, R.id.pw_side1, null); set(v, R.id.pw_side2, wxLine(w), DIM) }
        else v.setViewVisibility(R.id.pw_side, View.GONE)
        barImage(ctx, v, R.id.pw_bar, wDp, d.p0, d.nowMin, d)
        riskLine(v, R.id.pw_risk, d)
    }

    private fun fallbackWide(ctx: Context, v: RemoteViews, wDp: Int, d: Data) {
        if (d.nowMin >= PlanCalc.LATE_MIN) {
            // the day is over for outdoor runs: tomorrow, positively
            set(v, R.id.pw_title, "Tomorrow's chance", TEXT)
            val tw = tomorrowWin(d)
            set(v, R.id.pw_big, if (tw != null) "Go ${range(tw)}" else "Fresh start tomorrow", GREEN)
            set(v, R.id.pw_sub, if (d.runTomorrow.planned) runLabel(d.runTomorrow) else null, DIM)
            barImage(ctx, v, R.id.pw_bar, wDp, d.p1, null, d)
            v.setViewVisibility(R.id.pw_risk, View.GONE)
            return
        }
        set(v, R.id.pw_title, "${PlanCalc.hhmm(PlanCalc.DEADLINE_MIN)} goal missed? Still fine:", TEXT)
        set(v, R.id.pw_status, null)
        val night = d.nightAhead.firstOrNull()
        val w = d.ahead.firstOrNull()
        when {
            night != null -> {
                set(v, R.id.pw_big, "Night run ${range(night)}", PURPLE)
                set(v, R.id.pw_sub, listOfNotNull("lit loop", night.minTemp?.takeIf { d.t.weather }?.let { PlanCalc.temp(it) }, "or treadmill any time").joinToString(" · "), DIM)
            }
            w != null -> {
                set(v, R.id.pw_big, "Run ${range(w)}", winColor(w))
                set(v, R.id.pw_sub, listOfNotNull(if (d.t.weather) wxLine(w) else null, "or treadmill any time").joinToString(" · "), DIM)
            }
            else -> {
                set(v, R.id.pw_big, "Treadmill any time", PURPLE)
                set(v, R.id.pw_sub, "${runLabel(d.run)} still counts till ${PlanCalc.hhmm(PlanCalc.LATE_MIN)}", DIM)
            }
        }
        v.setViewVisibility(R.id.pw_side, View.GONE)
        barImage(ctx, v, R.id.pw_bar, wDp, d.p0, d.nowMin, d)
        riskLine(v, R.id.pw_risk, d)
    }

    // ---------------------------------------------------------------- Smart (and Training Today at home)

    /**
     * One widget through the day, reusing A / B / C: before 18:00 the countdown (start by, time left and the weather, a ring of the time
     * left), after it the night run or treadmill (a purple ring of the time to 21:00), and once the run is done ✓ with the streak (a full
     * green ring). A / B / C stay as they are.
     */
    private fun smart(ctx: Context, v: RemoteViews, wDp: Int, hDp: Int, d: Data) {
        val tight = hDp < 125
        if (d.race != null && (d.mode == PlanCalc.Mode.COUNTDOWN || d.mode == PlanCalc.Mode.FALLBACK)) { preRaceWide(ctx, v, wDp, d); return }
        val size = px(ctx, 64f)
        fun ring(frac: Float, col: Int, big: String, small: String) {
            if (!d.t.smartRing) return
            v.setViewVisibility(R.id.pw_side, View.VISIBLE)
            v.setViewVisibility(R.id.pw_side_img, View.VISIBLE)
            v.setImageViewBitmap(R.id.pw_side_img, PlanDraw.ring(ctx, frac, col, big, small, size))
            set(v, R.id.pw_side1, null); set(v, R.id.pw_side2, null)
        }
        when (d.mode) {
            PlanCalc.Mode.DONE, PlanCalc.Mode.REST -> {
                val done = d.mode == PlanCalc.Mode.DONE
                val st = d.streak?.takeIf { it > 0 }
                set(v, R.id.pw_title, if (done) "Run today: ${runLabel(d.run)}" else "No run planned today", TEXT)
                set(v, R.id.pw_status, d.race?.let { "🏁 " + PlanMore.raceIn(it.days) } ?: st?.let { "streak $it d" }, GREEN)
                set(v, R.id.pw_big, if (done) "Done ✓ ${PlanCalc.dur(d.run.minutes)}" else "✓ Rest day", GREEN)
                val tw = tomorrowWin(d)
                set(v, R.id.pw_sub, listOfNotNull(st?.takeIf { done }?.let { "streak $it d" }, tw?.let { "tomorrow ${range(it)}" }).joinToString(" · ").ifBlank { null }, DIM)
                ring(1f, GREEN, "✓", if (done) "done" else "rest day")
                barImage(ctx, v, R.id.pw_bar, wDp, d.p1, null, d)
                v.setViewVisibility(R.id.pw_risk, View.GONE)
            }
            PlanCalc.Mode.FALLBACK -> {
                fallbackWide(ctx, v, wDp, d)
                if (d.nowMin < PlanCalc.LATE_MIN) {
                    val night = d.nightAhead.firstOrNull()
                    val leftLate = (PlanCalc.LATE_MIN - d.nowMin).coerceAtLeast(0)
                    ring(leftLate / 180f, PURPLE, PlanCalc.dur(leftLate), if (night != null) "to 21:00" else "treadmill")
                } else ring(1f, GREEN, "✓", "tomorrow")
            }
            PlanCalc.Mode.COUNTDOWN -> {
                set(v, R.id.pw_title, "Run today: ${runLabel(d.run)}", TEXT)
                set(v, R.id.pw_status, "not done yet", AMBER)
                val left = PlanCalc.leftMin(d.startBy, d.nowMin)
                val w = d.ahead.firstOrNull()
                val wx = w?.takeIf { d.t.weather }?.let { wxLine(it) }
                if (d.t.countdown) {
                    val span = (d.startBy - PlanCalc.BAR_FROM_H * 60).coerceAtLeast(60)
                    if (left >= 0) {
                        set(v, R.id.pw_big, "Start by ${PlanCalc.hhmm(d.startBy)}", if (left < 30) AMBER else GREEN)
                        set(v, R.id.pw_sub, if (tight) null else listOfNotNull("${PlanCalc.dur(left)} left", d.busyNote, wx).joinToString(" · "), DIM)
                        ring(left.toFloat() / span, if (left < 30) AMBER else GREEN, PlanCalc.dur(left), "left")
                    } else {
                        set(v, R.id.pw_big, "Start now", AMBER)
                        set(v, R.id.pw_sub, if (tight) null else "still counts till ${PlanCalc.hhmm(PlanCalc.LATE_MIN)}" + (wx?.let { " · $it" } ?: ""), DIM)
                        ring(1f, AMBER, "Now", "start now")
                    }
                } else {
                    set(v, R.id.pw_big, if (w != null) "Go ${range(w)}" else "No window left today", if (w != null) winColor(w) else AMBER)
                    set(v, R.id.pw_sub, if (tight) null else wx, DIM)
                    if (w != null) ring(1f, winColor(w), hm(w.start), "window") else ring(1f, PURPLE, "Treadmill", "any time")
                }
                set(v, R.id.pw_where, if (tight) null else routeLine(d), GREEN)
                barImage(ctx, v, R.id.pw_bar, wDp, d.p0, d.nowMin, d)
                riskLine(v, R.id.pw_risk, d, arrow = true)
            }
        }
    }

    // ---------------------------------------------------------------- week strip and trip strip (4×1)

    private fun stripImage(ctx: Context, v: RemoteViews, b: Bitmap) {
        v.setViewVisibility(R.id.pst_img, View.VISIBLE)
        v.setImageViewBitmap(R.id.pst_img, b)
    }

    /** Mon–Sun runs from intervals.icu: done green, missed red (grey in the last days before a race), today outlined, minutes or LR under each. */
    private fun weekStrip(ctx: Context, v: RemoteViews, wDp: Int, hDp: Int, d: Data) {
        val snap = d.snap ?: return
        val days = PlanMore.weekStrip(snap.week, d.today)
        stripImage(ctx, v, PlanMoreDraw.week(ctx, days, d.t.weekMin, d.positiveOnly, px(ctx, (wDp - 20).coerceAtLeast(160).toFloat()), px(ctx, (hDp - 12).coerceIn(36, 120).toFloat())))
        v.setViewVisibility(R.id.pst_text, View.GONE)
        v.setOnClickPendingIntent(R.id.pst_root, R0.appIntent(ctx, "WEEK"))
    }

    /** The whole trip: stops with a dot per day (done, today, ahead), and "today: day N of M · next move Sat (drive 5h40)". */
    private fun tripStrip(ctx: Context, v: RemoteViews, wDp: Int, hDp: Int, d: Data) {
        val trip = d.trip
        if (trip == null || trip.stops.isEmpty()) { message(v, Kind.TRIP_STRIP, if (d.preview) "Preview · no trip saved to show" else "No trip saved"); return }
        val strip = PlanMore.tripStrip(trip, d.today)
        val line = if (d.t.tripLine) PlanMore.tripLine(strip) else null
        val imgH = (hDp - 12 - if (line != null) 18 else 0).coerceIn(28, 110)
        stripImage(ctx, v, PlanMoreDraw.trip(ctx, strip, px(ctx, (wDp - 20).coerceAtLeast(160).toFloat()), px(ctx, imgH.toFloat())))
        set(v, R.id.pst_text, line?.let { (if (d.preview) "Preview · " else "") + it }, DIM)
        v.setOnClickPendingIntent(R.id.pst_root, tripTap(ctx))
    }

    // ---------------------------------------------------------------- C · small ring

    private fun ring(ctx: Context, v: RemoteViews, wDp: Int, hDp: Int, d: Data) {
        v.setViewVisibility(R.id.ps_top, View.GONE)
        val size = px(ctx, (minOf(wDp, hDp) - 60).coerceAtLeast(70).toFloat())
        val riskWord = d.risk?.takeIf { d.showRisk() }?.let { " · risk ${it.level.word.lowercase(Locale.US)}" }.orEmpty()
        fun img(b: Bitmap) { v.setViewVisibility(R.id.ps_img, View.VISIBLE); v.setImageViewBitmap(R.id.ps_img, b) }
        when (d.mode) {
            PlanCalc.Mode.DONE, PlanCalc.Mode.REST -> {
                img(PlanDraw.ring(ctx, 1f, GREEN, "✓", if (d.mode == PlanCalc.Mode.DONE) "done" else "rest day", size))
                val tw = tomorrowWin(d)
                set(v, R.id.ps_l1, if (tw != null) "Tomorrow ${hm(tw.start)}" else "See you tomorrow", GREEN)
            }
            PlanCalc.Mode.FALLBACK -> {
                val night = d.nightAhead.firstOrNull()
                val leftLate = (PlanCalc.LATE_MIN - d.nowMin).coerceAtLeast(0)
                img(PlanDraw.ring(ctx, leftLate / 180f, PURPLE, night?.let { hm(it.start) } ?: "Treadmill", if (night != null) "night run" else "any time", size))
                set(v, R.id.ps_l1, runLabel(d.run) + riskWord, d.risk?.takeIf { d.showRisk() }?.let { riskColor(it.level) } ?: PURPLE)
            }
            PlanCalc.Mode.COUNTDOWN -> {
                val left = PlanCalc.leftMin(d.startBy, d.nowMin)
                if (d.t.countdown) {
                    val span = (d.startBy - PlanCalc.BAR_FROM_H * 60).coerceAtLeast(60)
                    val col = if (left < 0) AMBER else if (left < 30) AMBER else GREEN
                    img(PlanDraw.ring(ctx, if (left < 0) 1f else left.toFloat() / span, col,
                        if (left < 0) "Now" else PlanCalc.dur(left), if (left < 0) "start now" else "to start by ${PlanCalc.hhmm(d.startBy)}", size))
                } else {
                    v.setViewVisibility(R.id.ps_img, View.GONE)
                    val w = d.ahead.firstOrNull()
                    set(v, R.id.ps_big, w?.let { hm(it.start) } ?: "—", w?.let { winColor(it) } ?: AMBER)
                    v.setViewVisibility(R.id.ps_fill, View.VISIBLE)
                }
                set(v, R.id.ps_l1, runLabel(d.run) + riskWord, d.risk?.takeIf { d.showRisk() }?.let { riskColor(it.level) } ?: GREEN)
            }
        }
        d.race?.let { r -> set(v, R.id.ps_l2, "🏁 " + PlanMore.raceIn(r.days) + if (r.onTrack) " · taper ✓" else "", GREEN) }
    }

    // ---------------------------------------------------------------- D · risk tile

    private fun riskTile(ctx: Context, v: RemoteViews, wDp: Int, hDp: Int, d: Data) {
        set(v, R.id.ps_top, "Today's run", TEXT)
        val r = d.risk
        val wImg = px(ctx, (wDp - 30).coerceAtLeast(90).toFloat())
        when {
            d.mode == PlanCalc.Mode.DONE || d.mode == PlanCalc.Mode.REST -> {
                v.setViewVisibility(R.id.ps_fill, View.VISIBLE)
                set(v, R.id.ps_l1, if (d.mode == PlanCalc.Mode.DONE) "✓ ${runLabel(d.run)} done" else "✓ Rest day", GREEN)
                val tw = tomorrowWin(d)
                set(v, R.id.ps_l3, tw?.let { "Tomorrow: ${range(it)}" }, GREEN)
            }
            d.showRisk() && r != null && d.t.trend -> riskTrend(ctx, v, wDp, hDp, d, r)
            d.showRisk() && r != null -> {
                v.setViewVisibility(R.id.ps_img, View.VISIBLE)
                v.setImageViewBitmap(R.id.ps_img, PlanDraw.lights(ctx, r.level, wImg, px(ctx, 40f)))
                set(v, R.id.ps_l1, "${r.level.word} risk" + if (d.t.pct) " (${r.pct}%)" else "", riskColor(r.level))
                set(v, R.id.ps_l2, PlanCalc.reasonShort(r), DIM)
                nextSlot(v, d)
            }
            else -> {
                // no history, risk switched off, or the last days before a race: only the plan
                v.setViewVisibility(R.id.ps_fill, View.VISIBLE)
                set(v, R.id.ps_l1, runLabel(d.run), TEXT)
                set(v, R.id.ps_l2, "not done yet", DIM)
                d.race?.let { rc ->
                    set(v, R.id.ps_top, "🏁 " + PlanMore.raceIn(rc.days), TEXT)
                    set(v, R.id.ps_l2, if (rc.onTrack) "Taper on track ✓" else null, GREEN)
                }
                nextSlot(v, d)
            }
        }
    }

    /**
     * D with the trend: "Run risk today · 41%", the last 14 days as dots and the hours your runs start with a now line, "Start by 16:00 →
     * 22% · streak 12 d" and when your runs usually start, then the next slot.
     */
    private fun riskTrend(ctx: Context, v: RemoteViews, wDp: Int, hDp: Int, d: Data, r: PlanCalc.Risk) {
        set(v, R.id.ps_top, "Run risk today · " + if (d.t.pct) "${r.pct}%" else r.level.word.lowercase(Locale.US), riskColor(r.level))
        val dots = PlanMore.lastDays(d.history, d.today).map { it.second }
        val hours = PlanMore.startHours(d.history)
        v.setViewVisibility(R.id.ps_img, View.VISIBLE)
        v.setImageViewBitmap(R.id.ps_img, PlanMoreDraw.trend(ctx, dots, hours, d.nowMin, px(ctx, (wDp - 24).coerceAtLeast(100).toFloat()),
            px(ctx, (hDp - 100).coerceIn(44, 90).toFloat())))
        val start = PlanMore.startLine(d.earlier?.takeIf { d.t.arrow }, if (d.mode == PlanCalc.Mode.COUNTDOWN && d.t.countdown && d.startBy > d.nowMin) d.startBy else null, d.streak)
        set(v, R.id.ps_l1, start, if (d.earlier != null && d.t.arrow) GREEN else TEXT)
        v.setTextViewTextSize(R.id.ps_l1, TypedValue.COMPLEX_UNIT_SP, 12f)
        set(v, R.id.ps_l2, PlanMore.peakText(hours)?.let { "your runs start: $it" }, DIM)
        nextSlot(v, d)
    }

    private fun nextSlot(v: RemoteViews, d: Data) {
        val w = d.ahead.firstOrNull()
        val night = d.nightAhead.firstOrNull()
        when {
            w != null -> set(v, R.id.ps_l3, if (w.start <= d.nowSec + 900) "Now → ${hm(w.end)} ›" else "Next: ${range(w)} ›", winColor(w))
            night != null -> set(v, R.id.ps_l3, "Next: ${hm(night.start)} night run ›", PURPLE)
            else -> set(v, R.id.ps_l3, "Next: treadmill any time ›", PURPLE)
        }
    }

    // ---------------------------------------------------------------- travel: E · focus, F · move day, G · small, H · steps & floor

    private fun chip(d: Data): String {
        val city = d.stop?.city ?: "On the road"
        val trip = d.trip
        // the stop's weather next to its name (from the forecast already on the phone)
        val wx = d.stopWx?.let { n -> n.icon + (n.tempC?.let { " " + PlanCalc.temp(it) } ?: "") }
        return (if (d.preview) "Preview · " else "") + "✈ $city" + (wx?.let { " $it" } ?: "") + " · trip day ${d.info.day}" + (trip?.let { " · " + PlanCalc.tripPhaseText(d.today, it.end) } ?: "")
    }

    /** Today's line: "60m easy · go 07:30–09:00", or done / rest with tomorrow. */
    private fun todayLine(d: Data): Pair<String, Int> = when (d.mode) {
        PlanCalc.Mode.DONE -> "✓ ${runLabel(d.run)} done" + (tomorrowWin(d)?.let { " · tomorrow ${hm(it.start)}" } ?: "") to GREEN
        PlanCalc.Mode.REST -> "Rest day" + (tomorrowWin(d)?.let { " · tomorrow ${range(it)}" } ?: "") to GREEN
        else -> {
            val w = d.ahead.firstOrNull()
            val night = d.nightAhead.firstOrNull()
            when {
                w != null -> "${runLabel(d.run)} · go ${range(w)}" to TEXT
                night != null -> "${runLabel(d.run)} · night ${range(night)}" to PURPLE
                else -> "${runLabel(d.run)} · treadmill any time" to PURPLE
            }
        }
    }

    private fun loadText(d: Data): Triple<String, String, Int>? {
        val c = d.tctx ?: return null
        val lands = d.lands ?: c.weekDone
        val ok = lands >= c.floor
        val sub = if (ok) "floor ✓ projected" else "${(c.floor - lands).roundToInt()} under floor"
        return Triple("${c.weekDone.roundToInt()} / ${c.floor.roundToInt()}", sub, if (ok) GREEN else AMBER)
    }

    /** Today's steps for the targets: on travel days non-running steps only, unless "Count running steps today" ([StepsStore.forTargets]). */
    private fun stepsToday(d: Data): Int? = d.steps?.steps?.get(d.today)?.let { n -> if (d.travelling) d.stepsTarget ?: n else n }

    private fun longRun(d: Data): Pair<String, String>? {
        val snap = d.snap ?: return null
        val next = (snap.week + snap.ahead).filter {
            it.type.contains("Run", true) && it.status == WorkoutStatus.PLANNED && it.date >= d.today.toString() &&
                maxOf(it.plannedSeconds, it.seconds) >= TravelPlan.LONG_MIN * 60
        }.minByOrNull { it.date }
        val since = d.tctx?.daysSinceLong
        val sub = since?.let { "last ${FocusRings.lastDay(it, d.today)}" } ?: "none lately"
        if (next != null) {
            val day = runCatching { LocalDate.parse(next.date).dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US) }.getOrDefault("")
            return "$day ${PlanCalc.dur(maxOf(next.plannedSeconds, next.seconds) / 60)}" to sub
        }
        return (if (since == null) "—" else FocusRings.lastDay(since, d.today)) to "none planned"
    }

    private fun travelFocus(ctx: Context, v: RemoteViews, wDp: Int, hDp: Int, d: Data, compact: Boolean) {
        set(v, R.id.pw_chip, chip(d), ORANGE)
        // the last days before a race: "🏁 Race in N days" (· taper on track ✓ only when it is)
        val rc = d.race
        if (rc != null) set(v, R.id.pw_title, "🏁 " + PlanMore.raceIn(rc.days) + if (rc.onTrack) " · taper on track ✓" else "", GREEN)
        else v.setViewVisibility(R.id.pw_title, View.GONE)
        v.setViewVisibility(R.id.pw_status, View.GONE)
        val (line, col) = todayLine(d)
        set(v, R.id.pw_big, line, col)
        v.setTextViewTextSize(R.id.pw_big, TypedValue.COMPLEX_UNIT_SP, 19f)
        val off = d.mode == PlanCalc.Mode.DONE || d.mode == PlanCalc.Mode.REST
        // E: today's top route as a small map with its name, length, shade and the way there (Settings → Widgets → E · route map)
        val route = if (!compact && !off && d.t.map && PlanHistory.isOn(ctx, "w_where")) d.route else null
        if (route != null) routeRow(ctx, v, route)
        // "Where:" the top route near the stay (Settings → Widgets → Where line), hidden until routes are worked out
        set(v, R.id.pw_sub, if (off || route != null) null else runCatching { RouteUi.widgetLine(ctx, d.today) }.getOrNull(), BLUE)
        if (route != null && hDp < 260) v.setViewVisibility(R.id.pw_bar, View.GONE)
        else barImage(ctx, v, R.id.pw_bar, wDp, if (off) d.p1 else d.p0, if (off) null else d.nowMin, d)
        if (compact) {
            val parts = listOfNotNull(
                loadText(d)?.let { "Load ${it.first}" },
                stepsToday(d)?.takeIf { d.t.steps }?.let { "Steps ${PlanCalc.kSteps(it)} / 20k" },
                longRun(d)?.let { "Long ${it.first}" },
            )
            set(v, R.id.pw_extra, parts.joinToString(" · ").ifBlank { null }, DIM)
            return
        }
        if (hDp >= (if (route != null) 280 else 190)) riskLine(v, R.id.pw_risk, d) else v.setViewVisibility(R.id.pw_risk, View.GONE)
        // three stats
        var any = false
        val load = loadText(d)
        if (load != null) { any = true; stat(v, 0, "Week load", load.first, load.second, load.third) } else v.setViewVisibility(R.id.pw_stat0, View.GONE)
        val st = stepsToday(d)
        if (d.t.steps && st != null) {
            any = true
            val avg = d.steps?.pace?.avg?.roundToInt()
            stat(v, 1, "Steps", "${PlanCalc.kSteps(st)} / 20k", avg?.let { "wk avg ${PlanCalc.kSteps(it)}" } ?: "", if (st >= Steps.TRAVEL_LINE) GREEN else AMBER)
        } else v.setViewVisibility(R.id.pw_stat1, View.GONE)
        val lr = longRun(d)
        if (lr != null) { any = true; stat(v, 2, "Long run", lr.first, lr.second, BLUE) } else v.setViewVisibility(R.id.pw_stat2, View.GONE)
        v.setViewVisibility(R.id.pw_stats, if (any) View.VISIBLE else View.GONE)
        // buttons: with today's top route, Heatmap › there and Go › (directions to its start; the map itself opens the app), else Map › / Heatmap ›
        v.setViewVisibility(R.id.pw_buttons, View.VISIBLE)
        val c = d.coords
        if (route != null) {
            if (d.t.heatmap) { set(v, R.id.pw_btn0, "Heatmap ›"); v.setOnClickPendingIntent(R.id.pw_btn0, heatTap(ctx, route.lat, route.lon, 0x5051)) }
            else v.setViewVisibility(R.id.pw_btn0, View.GONE)
            if (d.t.buttons) { set(v, R.id.pw_btn1, "Go ›", GREEN); v.setOnClickPendingIntent(R.id.pw_btn1, goTap(ctx, route)) }
            else { set(v, R.id.pw_btn1, "Map ›"); v.setOnClickPendingIntent(R.id.pw_btn1, appTap(ctx)) }
        } else {
            set(v, R.id.pw_btn0, "Map ›"); v.setOnClickPendingIntent(R.id.pw_btn0, appTap(ctx))
            if (d.t.heatmap && c != null) { set(v, R.id.pw_btn1, "Heatmap ›"); v.setOnClickPendingIntent(R.id.pw_btn1, heatTap(ctx, c.first, c.second)) }
            else v.setViewVisibility(R.id.pw_btn1, View.GONE)
        }
        set(v, R.id.pw_btn2, "Plan tomorrow ›"); v.setOnClickPendingIntent(R.id.pw_btn2, planTap(ctx))
    }

    /** E's route row: the mini map (as on the travel Focus home), the name, "4.1 mi (6.6 km) out & back", "shaded til 08:10", "walk 6 min". */
    private fun routeRow(ctx: Context, v: RemoteViews, b: RouteStore.Brief) {
        v.setViewVisibility(R.id.pw_route, View.VISIBLE)
        v.setImageViewBitmap(R.id.pw_route_img, PlanMoreDraw.map(ctx, b, px(ctx, 104f), px(ctx, 68f)))
        v.setOnClickPendingIntent(R.id.pw_route, appTap(ctx))
        set(v, R.id.pw_route1, b.name, TEXT)
        set(v, R.id.pw_route2, PlanMore.routeDist(b.outM, b.kindWord, b.reps), DIM)
        set(v, R.id.pw_route3, if (b.night) null else PlanMore.shadeShort(b.byHour), GREEN)
        set(v, R.id.pw_route4, FocusText.rest(b.name, b.access).ifEmpty { null }, DIM)
    }

    private fun stat(v: RemoteViews, i: Int, label: String, value: String, sub: String, color: Int) {
        val ids = listOf(
            listOf(R.id.pw_stat0, R.id.pw_stat0_label, R.id.pw_stat0_value, R.id.pw_stat0_sub),
            listOf(R.id.pw_stat1, R.id.pw_stat1_label, R.id.pw_stat1_value, R.id.pw_stat1_sub),
            listOf(R.id.pw_stat2, R.id.pw_stat2_label, R.id.pw_stat2_value, R.id.pw_stat2_sub),
        )[i]
        v.setViewVisibility(ids[0], View.VISIBLE)
        set(v, ids[1], label, DIM)
        set(v, ids[2], value, color)
        set(v, ids[3], sub, DIM)
    }

    private fun moveDay(ctx: Context, v: RemoteViews, wDp: Int, hDp: Int, d: Data) {
        val trip = d.trip
        if (trip == null || !trip.isMoveDay(d.today)) { travelFocus(ctx, v, wDp, hDp, d, compact = true); return }
        val dest = trip.moveDest(d.today) ?: run { travelFocus(ctx, v, wDp, hDp, d, compact = true); return }
        val origin = trip.originOn(d.today)
        val times = listOfNotNull(dest.depart, dest.arrive).joinToString("–")
        // a move day: get the run in, and move a lot
        set(v, R.id.pw_chip, (if (d.preview) "Preview · " else "") + "Move day — get the run in and move a lot", ORANGE)
        set(v, R.id.pw_title, "${origin?.city ?: "Home"} → ${dest.city}" + " (${dest.kind.label}${if (times.isNotBlank()) " $times" else ""})", DIM)
        v.setTextViewTextSize(R.id.pw_title, TypedValue.COMPLEX_UNIT_SP, 12f)
        set(v, R.id.pw_status, null)
        val leaveMin = Travel.minuteOf(dest.depart) ?: Travel.minuteOf(dest.arrive) ?: 12 * 60
        val before = if (d.mode == PlanCalc.Mode.DONE) emptyList<Pair<Weather.Window, Int>>() else d.ahead.filter { dayMin(it.start) < leaveMin }
            .map { w -> val endMin = minOf(dayMin(w.end), leaveMin); w to endMin }
        when {
            d.mode == PlanCalc.Mode.DONE -> set(v, R.id.pw_big, "✓ ${runLabel(d.run)} done — now the steps", GREEN)
            d.mode == PlanCalc.Mode.REST -> set(v, R.id.pw_big, "Rest day: travel easy, keep moving", GREEN)
            before.isNotEmpty() -> { val (w, e) = before.first(); set(v, R.id.pw_big, "Run before you leave: ${hm(w.start)}–${PlanCalc.hhmm(e)}", GREEN) }
            else -> set(v, R.id.pw_big, "No window before you leave", AMBER)
        }
        v.setTextViewTextSize(R.id.pw_big, TypedValue.COMPLEX_UNIT_SP, 19f)
        // "Where:" the top route for the run before you leave (Settings → Widgets → Where line), when there is room
        set(v, R.id.pw_sub, if (d.mode == PlanCalc.Mode.DONE || d.mode == PlanCalc.Mode.REST || hDp < 165) null else runCatching { RouteUi.widgetLine(ctx, d.today) }.getOrNull(), BLUE)
        // backup at the destination after arrival (its cached forecast): prominent
        val backup = if (d.mode == PlanCalc.Mode.COUNTDOWN || d.mode == PlanCalc.Mode.FALLBACK) {
            val la = dest.lat; val lo = dest.lon
            val arr = (Travel.minuteOf(dest.arrive) ?: leaveMin).coerceAtLeast(d.nowMin)
            val fromSec = Weather.atMinutes(d.today, arr, zone)
            (if (la != null && lo != null) runCatching { RunWindows.planAt(ctx, d.today, la, lo, fromSec) }.getOrNull()
                ?.let { p -> (Weather.ahead(p.windows, fromSec, p.needSec, Weather.fitSec(p.needSec, p.run.minutes)) + Weather.ahead(p.night, fromSec, p.needSec, Weather.fitSec(p.needSec, p.run.minutes))).minByOrNull { it.start } }
                ?.let { "Backup: run in ${Travel.splitCity(dest.city).first} ${range(it)}" } else null) ?: "Backup: treadmill any time"
        } else null
        set(v, R.id.pw_extra, backup?.let { bold(it) }, AMBER)
        if (backup != null) v.setTextViewTextSize(R.id.pw_extra, TypedValue.COMPLEX_UNIT_SP, 13.5f)
        // steps: a bar against 20k, what's left, and per hour till 21:00
        val st = stepsToday(d)
        if (d.t.steps && st != null) {
            val target = Steps.TRAVEL_LINE
            v.setViewVisibility(R.id.pw_steps_bar, View.VISIBLE)
            v.setImageViewBitmap(R.id.pw_steps_bar, PlanDraw.progress(ctx, st / target.toFloat(), if (st >= target) GREEN else BLUE,
                px(ctx, (wDp - 28).coerceAtLeast(120).toFloat()), px(ctx, 7f)))
            val line = if (st >= target) "Steps ${PlanCalc.kSteps(st)} ✓ 20k — a real move day"
            else listOfNotNull("Steps ${PlanCalc.kSteps(st)} / 20k", PlanCalc.toGoText(st, target), PlanCalc.paceText(st, target, d.nowMin, d.busyAhead), "walk at each stop").joinToString(" · ")
            set(v, R.id.pw_steps_text, line, if (st >= target) GREEN else TEXT)
        }
        if (hDp >= 165) barImage(ctx, v, R.id.pw_bar, wDp, d.p0, d.nowMin, d) else v.setViewVisibility(R.id.pw_bar, View.GONE)
        v.setViewVisibility(R.id.pw_risk, View.GONE)
    }

    private fun bold(t: String): CharSequence = android.text.SpannableString(t).apply {
        setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, t.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    // ---------------------------------------------------------------- I · move day (normal days)

    /**
     * For a day you want to move a lot: today's run window and start-by (as A), steps against your target (Settings → Widgets: 10k /
     * 15k / 20k) as a ring, the steps left and the pace per hour to 21:00, ✓ when the run is done and the target met. Only what's left
     * is said, never "behind" (also in the positive-only days before a race); no risk line.
     */
    private fun moveNormal(ctx: Context, v: RemoteViews, wDp: Int, hDp: Int, d: Data) {
        val tight = hDp < 125
        val target = PlanHistory.moveTarget(ctx)
        val st = stepsToday(d)?.takeIf { d.t.steps }
        val met = st != null && st >= target
        val runDone = d.mode == PlanCalc.Mode.DONE
        val rest = d.mode == PlanCalc.Mode.REST
        set(v, R.id.pw_title, "Move day · " + if (rest) "no run today" else runLabel(d.run), TEXT)
        set(v, R.id.pw_status, when {
            (runDone || rest) && met -> "✓ all done"
            runDone -> "run ✓"
            rest -> null
            else -> "not done yet"
        }, if (runDone || rest) GREEN else AMBER)
        val w = d.ahead.firstOrNull()
        when {
            runDone && met -> { set(v, R.id.pw_big, "✓ Run · ✓ ${PlanCalc.kTarget(target)}", GREEN); set(v, R.id.pw_sub, "Great move day", DIM) }
            runDone || rest -> {
                set(v, R.id.pw_big, if (runDone) "✓ Run done" else if (met) "✓ ${PlanCalc.kTarget(target)} steps" else "Walk it today", GREEN)
                set(v, R.id.pw_sub, if (st != null && !met) "Now the steps: ${PlanCalc.toGoText(st, target)}" else tomorrowWin(d)?.let { "Tomorrow ${range(it)}" }, DIM)
            }
            d.mode == PlanCalc.Mode.FALLBACK -> {
                val night = d.nightAhead.firstOrNull()
                set(v, R.id.pw_big, night?.let { "Night run ${range(it)}" } ?: if (w != null) "Run ${range(w)}" else "Treadmill any time", if (night != null) PURPLE else if (w != null) winColor(w) else PURPLE)
                set(v, R.id.pw_sub, "${runLabel(d.run)} still counts till ${PlanCalc.hhmm(PlanCalc.LATE_MIN)}", DIM)
            }
            else -> {
                val left = PlanCalc.leftMin(d.startBy, d.nowMin)
                if (d.t.countdown) set(v, R.id.pw_big, if (left >= 0) "Start by ${PlanCalc.hhmm(d.startBy)}" else "Start now", if (left < 30) AMBER else GREEN)
                else set(v, R.id.pw_big, if (w != null) "Go ${range(w)}" else "No window left today", if (w != null) winColor(w) else AMBER)
                set(v, R.id.pw_sub, if (tight) null else listOfNotNull(w?.let { "Window ${range(it)}" } ?: "Backup: treadmill any time", d.busyNote?.takeIf { d.t.countdown }, w?.takeIf { d.t.weather }?.let { wxLine(it) }).joinToString(" · "), DIM)
            }
        }
        if (st != null) {
            v.setViewVisibility(R.id.pw_side, View.VISIBLE)
            v.setViewVisibility(R.id.pw_side_img, View.VISIBLE)
            v.setImageViewBitmap(R.id.pw_side_img, PlanDraw.ring(ctx, st / target.toFloat(), if (met) GREEN else BLUE, PlanCalc.kSteps(st), "of ${PlanCalc.kTarget(target)}", px(ctx, 64f)))
            set(v, R.id.pw_side1, if (met) "✓ steps" else PlanCalc.toGoText(st, target), if (met) GREEN else TEXT)
            set(v, R.id.pw_side2, null)
            set(v, R.id.pw_extra, if (met) null else PlanCalc.paceText(st, target, d.nowMin, d.busyAhead)?.let { "$it till ${PlanCalc.hhmm(PlanCalc.LATE_MIN)}" }, BLUE)
        } else v.setViewVisibility(R.id.pw_side, View.GONE)
        barImage(ctx, v, R.id.pw_bar, wDp, if (runDone || rest) d.p1 else d.p0, if (runDone || rest) null else d.nowMin, d)
        v.setViewVisibility(R.id.pw_risk, View.GONE)
    }

    private fun floorLine(d: Data): Pair<String, Int>? {
        val c = d.tctx ?: return null
        val lands = d.lands ?: c.weekDone
        return if (lands >= c.floor) "Floor ✓ on track" to GREEN else "Floor: ${(c.floor - lands).roundToInt()} to go" to AMBER
    }

    private fun travelSmall(ctx: Context, v: RemoteViews, d: Data) {
        set(v, R.id.ps_top, (if (d.preview) "Preview · " else "") + "✈ ${d.stop?.city ?: "On the road"}", ORANGE)
        when (d.mode) {
            PlanCalc.Mode.DONE, PlanCalc.Mode.REST -> {
                set(v, R.id.ps_big, "✓", GREEN)
                val tw = tomorrowWin(d)
                set(v, R.id.ps_l1, if (d.mode == PlanCalc.Mode.DONE) "${runLabel(d.run)} done" else "Rest day", TEXT)
                set(v, R.id.ps_l2, tw?.let { "tomorrow ${range(it)}" }, DIM)
            }
            else -> {
                val w = d.ahead.firstOrNull()
                val night = d.nightAhead.firstOrNull()
                val (t, c) = when {
                    w != null && w.start <= d.nowSec + 900 -> "Now" to winColor(w)
                    w != null -> hm(w.start) to winColor(w)
                    night != null -> hm(night.start) to PURPLE
                    else -> "Treadmill" to PURPLE
                }
                set(v, R.id.ps_big, t, c)
                set(v, R.id.ps_l1, runLabel(d.run), TEXT)
                val where = runCatching { RouteUi.widgetLine(ctx, d.today) }.getOrNull()?.removePrefix("Where: ")?.substringBefore(" · ")
                set(v, R.id.ps_l2, listOfNotNull(w?.let { "until ${hm(it.end)}" } ?: night?.let { "night run · until ${hm(it.end)}" }, where?.let { "📍 $it" }).joinToString(" · ").ifBlank { null }, DIM)
            }
        }
        set(v, R.id.ps_l3, stepsToday(d)?.takeIf { d.t.steps }?.let { "Steps ${PlanCalc.kSteps(it)} / 20k" }, AMBER)
        floorLine(d)?.let { set(v, R.id.ps_l4, it.first, it.second) }
        v.setViewVisibility(R.id.ps_fill, View.VISIBLE)
    }

    /**
     * H · Steps & floor. Steps come as one daily total (intervals.icu wellness), so there are no hourly bars: the ring stays, and from the
     * total and the time of day it adds how far you are behind a straight pace line to 20k (07:00–21:00), the walk now that gets you back on
     * it, and the steps per hour left (Settings → Widgets → H · behind pace and walk nudge). Never "behind" in the last days before a race.
     */
    private fun stepsFloor(ctx: Context, v: RemoteViews, wDp: Int, hDp: Int, d: Data) {
        if (d.preview) set(v, R.id.ps_top, "Preview", ORANGE) else v.setViewVisibility(R.id.ps_top, View.GONE)
        val st = stepsToday(d)
        val pace = if (d.t.steps && st != null && st < Steps.TRAVEL_LINE) PlanMore.stepsPace(st, Steps.TRAVEL_LINE, d.nowMin) else null
        if (pace != null && d.t.pace && !d.positiveOnly) {
            PlanMore.behindText(pace)?.let { set(v, R.id.ps_top, (if (d.preview) "Preview · " else "") + "$it vs pace", AMBER) }
            set(v, R.id.ps_l3, PlanMore.walkText(pace), GREEN)
        }
        if (pace != null && d.t.pace) set(v, R.id.ps_l4, PlanMore.perHourText(pace), DIM)
        if (d.t.steps && st != null) {
            val size = px(ctx, (minOf(wDp, hDp) - 60).coerceAtLeast(70).toFloat())
            v.setViewVisibility(R.id.ps_img, View.VISIBLE)
            v.setImageViewBitmap(R.id.ps_img, PlanDraw.ring(ctx, st / Steps.TRAVEL_LINE.toFloat(), if (st >= Steps.TRAVEL_LINE) GREEN else AMBER, PlanCalc.kSteps(st), "of 20k", size))
        } else {
            set(v, R.id.ps_top, (if (d.preview) "Preview · " else "") + "Week load", DIM)
            v.setViewVisibility(R.id.ps_fill, View.VISIBLE)
        }
        val load = loadText(d)
        if (load != null) set(v, R.id.ps_l1, "Load ${load.first}" + if (load.third == GREEN) " ✓" else "", load.third)
        val note = when {
            !d.t.steps -> null
            d.nowMin < ProxyWalk.AUTO_FROM_HOUR * 60 -> "proxy walk adds at ${PlanCalc.hhmm(ProxyWalk.AUTO_FROM_HOUR * 60)}"
            else -> "proxy walk: see Today"
        }
        set(v, R.id.ps_l2, note, DIM)
    }
}

/** Bitmaps for the plan widgets: the 06–22 day bar, the rings and the traffic light. */
internal object PlanDraw {
    private const val TRACK = 0xFF2A2F3A.toInt()
    private const val WHITE = 0xFFF2F4F8.toInt()
    private const val LINE18 = 0xFFF5C542.toInt()
    private const val LINE21 = 0xFFE06666.toInt()
    /** Busy times on the day bar: the block, its hatch, and the buffers either side. */
    private const val BUSY = 0xFF6B7180.toInt()
    private const val BUSY_HATCH = 0xFF9AA3B2.toInt()
    private const val BUSY_BUF = 0xFF3E4350.toInt()

    private fun paint(c: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c }

    /**
     * Segments as (start min, end min, colour); [nowMin] draws the now dot; [markers] the 18:00 and 21:00 lines with labels; [noRed] draws
     * the 21:00 line grey (the last days before a race: nothing red). [busy]: busy times (start, end minutes) drawn grey and hatched, with
     * the get-ready time before ([busyBefore]) and the buffer after ([busyAfter]) in a darker grey either side.
     */
    fun bar(ctx: Context, segs: List<Triple<Int, Int, Int>>, nowMin: Int?, w: Int, h: Int, markers: Boolean = true, noRed: Boolean = false,
            busy: List<Pair<Int, Int>> = emptyList(), busyBefore: Int = 0, busyAfter: Int = 0): Bitmap {
        val dn = ctx.resources.displayMetrics.density
        val b = Bitmap.createBitmap(w.coerceAtLeast(10), h.coerceAtLeast(10), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val from = PlanCalc.BAR_FROM_H * 60f; val to = PlanCalc.BAR_TO_H * 60f
        val pad = 6 * dn
        fun x(m: Float) = pad + ((m - from) / (to - from)).coerceIn(0f, 1f) * (w - 2 * pad)
        val barH = 9 * dn
        val top = 3 * dn
        val r = barH / 2
        c.drawRoundRect(RectF(pad, top, w - pad, top + barH), r, r, paint(TRACK))
        for ((a, e, col) in segs) {
            val x0 = x(a.toFloat()); val x1 = x(e.toFloat())
            if (x1 - x0 < 1f) continue
            c.drawRoundRect(RectF(x0, top, x1, top + barH), r, r, paint(col))
        }
        for ((bs, be) in busy) {
            if (be <= bs) continue
            val xb0 = x((bs - busyBefore).toFloat()); val xs = x(bs.toFloat()); val xe = x(be.toFloat()); val xa1 = x((be + busyAfter).toFloat())
            if (xs - xb0 >= 1f) c.drawRect(xb0, top, xs, top + barH, paint(BUSY_BUF))
            if (xa1 - xe >= 1f) c.drawRect(xe, top, xa1, top + barH, paint(BUSY_BUF))
            if (xe - xs < 1f) continue
            c.drawRect(xs, top, xe, top + barH, paint(BUSY))
            // hatch: thin diagonal lines inside the block
            val hatch = paint(BUSY_HATCH).apply { strokeWidth = 1.2f * dn }
            c.save()
            c.clipRect(xs, top, xe, top + barH)
            var hx = xs - barH
            while (hx < xe) { c.drawLine(hx, top + barH, hx + barH, top, hatch); hx += 4 * dn }
            c.restore()
        }
        if (markers) {
            val text = paint(WHITE).apply { textSize = 9 * dn; textAlign = Paint.Align.CENTER }
            val late = if (noRed) 0xFF9AA3B2.toInt() else LINE21
            for ((m, col) in listOf(PlanCalc.DEADLINE_MIN to LINE18, PlanCalc.LATE_MIN to late)) {
                val xm = x(m.toFloat())
                c.drawRect(xm - 0.8f * dn, top - 2 * dn, xm + 0.8f * dn, top + barH + 2 * dn, paint(col))
                text.color = if (m == PlanCalc.LATE_MIN) late else WHITE
                c.drawText(PlanCalc.hhmm(m), xm, h - 2 * dn, text)
            }
        }
        if (nowMin != null && nowMin >= from && nowMin <= to) {
            val xn = x(nowMin.toFloat())
            c.drawCircle(xn, top + barH / 2, 5 * dn, paint(0xFF161A22.toInt()))
            c.drawCircle(xn, top + barH / 2, 4 * dn, paint(WHITE))
        }
        return b
    }

    /** A ring [frac] full with a big and a small line inside. */
    fun ring(ctx: Context, frac: Float, color: Int, big: String, small: String, size: Int): Bitmap {
        val dn = ctx.resources.displayMetrics.density
        val s = size.coerceAtLeast(40)
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val stroke = s * 0.1f
        val rect = RectF(stroke / 2 + 1, stroke / 2 + 1, s - stroke / 2 - 1, s - stroke / 2 - 1)
        val track = paint(TRACK).apply { style = Paint.Style.STROKE; strokeWidth = stroke }
        c.drawArc(rect, 0f, 360f, false, track)
        val arc = paint(color).apply { style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND }
        val f = frac.coerceIn(0f, 1f)
        if (f > 0f) c.drawArc(rect, -90f, 360f * f, false, arc)
        val bigP = paint(WHITE).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); textSize = s * 0.22f }
        while (bigP.measureText(big) > s * 0.66f && bigP.textSize > 8 * dn) bigP.textSize *= 0.92f
        val smallP = paint(0xFFC9CED8.toInt()).apply { textAlign = Paint.Align.CENTER; textSize = s * 0.085f }
        while (smallP.measureText(small) > s * 0.72f && smallP.textSize > 6 * dn) smallP.textSize *= 0.92f
        c.drawText(big, s / 2f, s / 2f + bigP.textSize * 0.25f, bigP)
        c.drawText(small, s / 2f, s / 2f + bigP.textSize * 0.25f + smallP.textSize * 1.5f, smallP)
        return b
    }

    /** A thin progress bar [frac] full (steps against a target). */
    fun progress(ctx: Context, frac: Float, color: Int, w: Int, h: Int): Bitmap {
        val b = Bitmap.createBitmap(w.coerceAtLeast(10), h.coerceAtLeast(4), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val r = b.height / 2f
        c.drawRoundRect(RectF(0f, 0f, b.width.toFloat(), b.height.toFloat()), r, r, paint(TRACK))
        val f = frac.coerceIn(0f, 1f)
        if (f > 0f) c.drawRoundRect(RectF(0f, 0f, maxOf(b.height.toFloat(), b.width * f), b.height.toFloat()), r, r, paint(color))
        return b
    }

    /** Three lights, the one for [level] lit (green / amber / red). */
    fun lights(ctx: Context, level: PlanCalc.Level, w: Int, h: Int): Bitmap {
        val b = Bitmap.createBitmap(w.coerceAtLeast(30), h.coerceAtLeast(10), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val on = listOf(0xFF34C77B.toInt(), 0xFFF5C542.toInt(), 0xFFE06666.toInt())
        val off = listOf(0xFF0F3A22.toInt(), 0xFF3D3414.toInt(), 0xFF4A2222.toInt())
        val r = minOf(h / 2f - 1, w / 7f)
        val gap = (w - 6 * r) / 4f
        PlanCalc.Level.entries.forEachIndexed { i, l ->
            val cx = gap + r + i * (2 * r + gap)
            c.drawCircle(cx, h / 2f, r, paint(if (l == level) on[i] else off[i]))
        }
        return b
    }
}
