package dev.subt.trainingwidget

import android.content.Context
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * Phase settings and lookups on the device: the Form guard, the race build-out length, the pre-trip Fitness (for "Refill the valley"),
 * the race phase of a day, the window the Changes page covers, the tags on changed workouts, and the notification gate of the race
 * profile ([PhaseNotify]). Travel + race overlap: race rules win (see [RacePhases]).
 */
object PhaseStore {
    private const val K_GUARD = "form_guard"
    private const val K_RACE_OUT = "race_build_out"
    private const val K_PRE = "pre_trip_fit"

    private fun sp(ctx: Context) = ctx.getSharedPreferences("phases", Context.MODE_PRIVATE)

    /** The Form guard for build-in / build-out picks: −20, −25, −30 (default) or 0 = off. */
    fun guard(ctx: Context): Int = sp(ctx).getInt(K_GUARD, PhaseProj.DEFAULT_GUARD).takeIf { it in PhaseProj.GUARDS } ?: PhaseProj.DEFAULT_GUARD
    fun setGuard(ctx: Context, g: Int) = sp(ctx).edit().putInt(K_GUARD, g).apply()

    /** Race build-out: 7 or 14 days (default 14). */
    fun raceBuildOut(ctx: Context): Int = sp(ctx).getInt(K_RACE_OUT, RacePhases.DEFAULT_OUT).takeIf { it in RacePhases.OUT_LENGTHS } ?: RacePhases.DEFAULT_OUT
    fun setRaceBuildOut(ctx: Context, d: Int) = sp(ctx).edit().putInt(K_RACE_OUT, d).apply()

    /** A / B / C races: the upcoming ones on the calendar and the past ones from the race history (read-only, from intervals.icu). */
    fun races(ctx: Context, s: Snapshot? = Prefs.snapshot(ctx)): List<Streaks.RaceRef> =
        (Prefs.raceHistory(ctx)?.second.orEmpty().mapNotNull { r -> runCatching { Streaks.RaceRef(LocalDate.parse(r.date), r.category, r.name) }.getOrNull() } +
            s?.races.orEmpty().mapNotNull { r -> runCatching { Streaks.RaceRef(LocalDate.parse(r.date), r.category, r.name) }.getOrNull() })
            .filter { RacePhases.isRace(it) }.distinctBy { it.date }

    fun raceInfo(ctx: Context, d: LocalDate = LocalDate.now(), s: Snapshot? = Prefs.snapshot(ctx)): RacePhases.Info? =
        runCatching { RacePhases.on(d, races(ctx, s), raceBuildOut(ctx)) }.getOrNull()

    /** The race phase's day test for the streaks: build-out days after recovery count as build-out; null otherwise. */
    fun raceStreakPhase(ctx: Context, races: List<Streaks.RaceRef>): (LocalDate) -> TravelPhases.Phase? {
        val out = raceBuildOut(ctx)
        val rs = races.filter { RacePhases.isRace(it) }
        return { d -> RacePhases.streakPhase(d, rs, out) }
    }

    /** The window the Changes page lists: the race's phases when one is on today (race rules win), else the trip's. */
    fun activeWindow(ctx: Context): Pair<LocalDate, LocalDate>? {
        raceInfo(ctx)?.let { return RacePhases.window(it.race, raceBuildOut(ctx)) }
        val t = TravelStore.trip(ctx) ?: return null
        return TravelPhases.window(t, LocalDate.now(), TravelStore.buildIn(ctx), TravelStore.buildOut(ctx), TravelStore.homeOn(ctx))
    }

    // ---------------------------------------------------------------- notifications

    /** Today's race notification profile (none without a race phase). */
    fun profile(ctx: Context): PhaseNotify.Profile = runCatching { PhaseNotify.profile(raceInfo(ctx)) }.getOrDefault(PhaseNotify.Profile.NORMAL)

    /** Whether notification [id] may go out today under the race profile. Any failure lets it through (nothing changes without a race). */
    fun notifyAllowed(ctx: Context, id: Int): Boolean {
        val p = profile(ctx)
        val ok = PhaseNotify.allowed(id, p)
        if (!ok) runCatching { DebugLog.decision(ctx, "notification $id held back: ${if (p == PhaseNotify.Profile.RACE_DAY) "race day (race-morning info only)" else "taper (no \"more load\" pushes)"}") }
        return ok
    }

    // ---------------------------------------------------------------- refill the valley

    /**
     * The Fitness on the day before the trip started, from intervals.icu (its own end-of-day value when fetched), recorded once per trip and
     * kept, so build-out can show how far the valley is refilled. Null until that day is in the data.
     */
    fun preTripFitness(ctx: Context, s: Snapshot? = Prefs.snapshot(ctx)): Double? {
        val t = TravelStore.trip(ctx) ?: return null
        val key = "$K_PRE|${t.start}"
        if (sp(ctx).contains(key)) return sp(ctx).getFloat(key, 0f).toDouble().takeIf { it > 0 }
        val eve = t.start.minusDays(1)
        if (!eve.isBefore(LocalDate.now())) return null
        val day = s?.days?.firstOrNull { it.date == eve.toString() } ?: return null
        val v = day.icuFit ?: day.ctl
        if (v <= 0) return null
        sp(ctx).edit().putFloat(key, v.toFloat()).apply()
        DebugLog.decision(ctx, "phases: pre-trip Fitness recorded")
        return v
    }

    // ---------------------------------------------------------------- tags on changed workouts

    private val TAG_WHYS = mapOf(FixLog.Why.BUILD_IN to BuildKit.Tag.BUILD_IN, FixLog.Why.BUILD_OUT to BuildKit.Tag.BUILD_OUT, FixLog.Why.TAPER to BuildKit.Tag.TAPER)

    fun whyOf(tag: BuildKit.Tag): FixLog.Why = TAG_WHYS.entries.first { it.value == tag }.key

    /** Event id → tag, for workouts the build-in / build-out / taper picks changed or added (not undone). */
    fun tags(ctx: Context): Map<Long, BuildKit.Tag> = runCatching {
        val out = HashMap<Long, BuildKit.Tag>()
        for (r in FixLog.all(ctx)) {
            val tag = TAG_WHYS[r.why] ?: continue
            if (r.kind != FixLog.Kind.EVENT && r.kind != FixLog.Kind.EVENT_CREATED) continue
            val id = r.target.toLongOrNull() ?: continue
            if (r.undone) out.remove(id) else out[id] = tag
        }
        out as Map<Long, BuildKit.Tag>
    }.getOrDefault(emptyMap())
}

/**
 * Race day: the one notification of the day (id [PhaseNotify.RACE_MORNING_ID]): the weather at the start time (from the run-window forecast
 * of where you are) and when to warm up. Sent once, from 05:00 (06:00 for a start from 08:00), before the start. Read-only.
 */
object RaceMorning {
    fun run(ctx: Context) {
        val cat = runCatching { NotifySettings.cat("race_morning") }.getOrNull() ?: return
        if (!NotifySettings.isOn(ctx, cat)) return
        val today = LocalDate.now()
        val s = Prefs.snapshot(ctx) ?: return
        val ri = PhaseStore.raceInfo(ctx, today, s) ?: return
        if (ri.stage != RacePhases.Stage.RACE_DAY) return
        val ev = (s.week + s.workouts).firstOrNull { it.date == today.toString() && it.status == WorkoutStatus.RACE }
        val startMin = ev?.startLocal?.takeIf { it.length >= 16 && it[10] == 'T' }?.let { it.substring(11, 13).toInt() * 60 + it.substring(14, 16).toInt() }?.takeIf { it > 0 }
        val now = java.time.LocalTime.now()
        if (!PhaseNotify.raceMorningDue(now.hour * 60 + now.minute, startMin)) return
        val parts = ArrayList<String>()
        if (startMin != null) {
            parts += "Start ${Swaps.hhmm(startMin)}" + (weatherAt(ctx, today, startMin)?.let { " · $it" } ?: "")
            val (wf, wt) = PhaseNotify.warmUp(startMin)
            parts += "Warm up ${Swaps.hhmm(wf)}–${Swaps.hhmm(wt)} (easy, a few strides), done about 15 min before the start."
        } else parts += "No start time in intervals.icu: warm up about 35 to 15 minutes before your start."
        Notifier.once(ctx, "race_morning", today.toString()) {
            Notifier.post(ctx, Notifier.DAILY, PhaseNotify.RACE_MORNING_ID, "Race day: ${RacePhases.short(ri.race.name, 30)}", parts.joinToString("\n"), "RACE")
        }
    }

    /** "9 °C (feels 7) · rain 10% · wind 12 km/h" for the forecast hour holding [startMin], or null without a forecast. */
    private fun weatherAt(ctx: Context, date: LocalDate, startMin: Int): String? = runCatching {
        val p = RunWindows.plan(ctx, date) ?: return null
        if (p.noData) return null
        val zone = java.time.ZoneId.systemDefault()
        val at = date.atStartOfDay(zone).plusMinutes(startMin.toLong()).toEpochSecond()
        val h = p.hours.filter { it.t <= at }.maxByOrNull { it.t } ?: return null
        if (at - h.t > 3600) return null
        listOfNotNull(
            h.temp?.let { t -> "${t.roundToInt()} °C" + (h.feels?.takeIf { f -> Math.abs(f - t) >= 2 }?.let { f -> " (feels ${f.roundToInt()})" } ?: "") },
            "rain ${h.rainPct.roundToInt()}%",
            h.wind?.let { "wind ${it.roundToInt()} km/h" },
        ).joinToString(" · ")
    }.getOrNull()
}
