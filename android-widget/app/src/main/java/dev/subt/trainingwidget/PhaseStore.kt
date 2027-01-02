package dev.subt.trainingwidget

import android.content.Context
import java.time.LocalDate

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

    /** The most training (run, gym, bike) you want in a day, for the same picks: 150, 180 (default) or 210 minutes, 0 = off. */
    fun dayLimit(ctx: Context): Int = sp(ctx).getInt("day_limit", BuildDay.DEFAULT_LIMIT).takeIf { it in BuildDay.LIMITS } ?: BuildDay.DEFAULT_LIMIT
    fun setDayLimit(ctx: Context, m: Int) = sp(ctx).edit().putInt("day_limit", m).apply()

    /** Race build-out you chose: 7 or 14 days; null when none is chosen (then by priority: 7 after a C race, 14 after A / B, [RacePhases.defaultOut]). */
    fun raceBuildOut(ctx: Context): Int? = sp(ctx).getInt(K_RACE_OUT, 0).takeIf { it in RacePhases.OUT_LENGTHS }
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

    /** The window the Changes page lists: the race's phases and the trip's together (from the earlier start to the later end), so the
     *  trip's records stay listed while a race phase is on. */
    fun activeWindow(ctx: Context): Pair<LocalDate, LocalDate>? {
        val race = raceInfo(ctx)?.let { RacePhases.window(it.race, raceBuildOut(ctx)) }
        val trip = TravelStore.trip(ctx)?.let { TravelPhases.window(it, LocalDate.now(), TravelStore.buildIn(ctx), TravelStore.buildOut(ctx), TravelStore.homeOn(ctx)) }
        return union(race, trip)
    }

    /** The span covering both windows (either may be null). */
    fun union(a: Pair<LocalDate, LocalDate>?, b: Pair<LocalDate, LocalDate>?): Pair<LocalDate, LocalDate>? = when {
        a == null -> b
        b == null -> a
        else -> minOf(a.first, b.first) to maxOf(a.second, b.second)
    }

    // ---------------------------------------------------------------- notifications

    /** Today's race notification profile (none without a race phase); worked out once per [withRunProfile] run. */
    fun profile(ctx: Context): PhaseNotify.Profile = runProfile.get()
        ?: runCatching { PhaseNotify.profile(raceInfo(ctx)) }.getOrDefault(PhaseNotify.Profile.NORMAL)

    private val runProfile = ThreadLocal<PhaseNotify.Profile?>()

    /** Runs [block] with today's profile read once (the snapshot and race history are parsed once per notifier run, not per notice). */
    fun <T> withRunProfile(ctx: Context, block: () -> T): T {
        if (runProfile.get() != null) return block()
        runProfile.set(profile(ctx))
        try { return block() } finally { runProfile.remove() }
    }

    /** Whether notification [id] may go out today under the race profile. Any failure lets it through (nothing changes without a race). */
    fun notifyAllowed(ctx: Context, id: Int, carriesUndo: Boolean = false, positive: Boolean = false): Boolean {
        val p = profile(ctx)
        val ok = PhaseNotify.allowed(id, p, carriesUndo, positive)
        if (!ok) runCatching { DebugLog.decision(ctx, "notification $id held back: ${if (p == PhaseNotify.Profile.TAPER) "taper (no \"more load\" pushes)" else "last days before a race (positive notices only)"}") }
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
        out.toMap()
    }.getOrDefault(emptyMap())
}

/**
 * Race day: the one notification of the day (id [PhaseNotify.RACE_MORNING_ID]), sent only when it is genuinely good news: the weather at the
 * start (from the run-window forecast of where you are) is good ([PhaseNotify.goodRaceWeather]), with when to warm up. When the conditions
 * aren't clearly good, or there is no start time or forecast, nothing is sent (no weather warnings before a race). Sent once, from 05:00
 * (06:00 for a start from 08:00), before the start. Read-only.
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
        if (startMin == null) return
        // positive only: sent when the conditions at the start are good; otherwise skipped (decided once for the day)
        Notifier.once(ctx, "race_morning", today.toString()) {
            val good = weatherAt(ctx, today, startMin)
            if (good == null) { runCatching { DebugLog.decision(ctx, "race morning: no notice (conditions at the start not clearly good, or no forecast)") }; return@once }
            val (wf, wt) = PhaseNotify.warmUp(startMin)
            val parts = listOf("$good. Start ${Swaps.hhmm(startMin)}.", "Warm up ${Swaps.hhmm(wf)}–${Swaps.hhmm(wt)}: easy, a few strides. Enjoy it!")
            Notifier.post(ctx, Notifier.DAILY, PhaseNotify.RACE_MORNING_ID, "Race day: ${RacePhases.short(ri.race.name, 30)}", parts.joinToString("\n"), "RACE",
                positive = true)
        }
    }

    /** The positive weather line for the forecast hour holding [startMin], or null without a forecast or when it isn't clearly good. */
    private fun weatherAt(ctx: Context, date: LocalDate, startMin: Int): String? = runCatching {
        val p = RunWindows.plan(ctx, date) ?: return null
        if (p.noData) return null
        val zone = java.time.ZoneId.systemDefault()
        val at = date.atStartOfDay(zone).plusMinutes(startMin.toLong()).toEpochSecond()
        val h = p.hours.filter { it.t <= at }.maxByOrNull { it.t } ?: return null
        if (at - h.t > 3600) return null
        PhaseNotify.goodRaceWeather(h.temp, h.feels, h.rainPct, h.wind)
    }.getOrNull()
}
