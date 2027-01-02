package dev.subt.trainingwidget

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    private fun sp(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)

    // ---- app updates
    fun updateInfo(ctx: Context): String? = sp(ctx).getString("update_info", null)
    fun saveUpdateInfo(ctx: Context, json: String) = sp(ctx).edit().putString("update_info", json).apply()
    fun updateCheckedAt(ctx: Context): Long = sp(ctx).getLong("update_checked", 0L)
    fun setUpdateCheckedAt(ctx: Context, t: Long) = sp(ctx).edit().putLong("update_checked", t).apply()
    fun updateDownload(ctx: Context): Pair<Long, Int>? = sp(ctx).getLong("update_dl_id", -1L).takeIf { it >= 0 }?.let { it to sp(ctx).getInt("update_dl_code", 0) }
    fun setUpdateDownload(ctx: Context, id: Long, code: Int) = sp(ctx).edit().putLong("update_dl_id", id).putInt("update_dl_code", code).apply()
    fun seenVersion(ctx: Context): Long = sp(ctx).getLong("seen_version", 0L)
    fun setSeenVersion(ctx: Context, v: Long) = sp(ctx).edit().putLong("seen_version", v).apply()

    // ---- account

    fun credentials(ctx: Context): Credentials? {
        val p = sp(ctx)
        // the key lives in the Keystore (SecureKey); a plain key from an older version is moved there on first read
        val key = SecureKey.icuKey(ctx) ?: return null
        val ath = p.getString("athlete_id", null)?.takeIf { it.isNotBlank() } ?: "0"
        return Credentials(ath, key)
    }

    fun saveCredentials(ctx: Context, c: Credentials) {
        sp(ctx).edit().putString("athlete_id", c.athleteId).commit()
        SecureKey.storeIcuKey(ctx, c.apiKey)
        DebugLog.forgetSecrets()
    }

    // ---- cached data

    fun snapshot(ctx: Context): Snapshot? = sp(ctx).getString("snapshot", null)?.let { j -> Snapshot.fromJson(j)?.let { GymLink.hideStravaStubs(it) }?.let { sn ->
        val h = GymStore.hevyCached(ctx); val hid = buildHidden(ctx)
        sn.copy(workouts = MileageBuild.excludeReplaced(GymLink.mergeTwins(GymLink.fillStravaFromHevy(sn.workouts, h)), hid), week = MileageBuild.excludeReplaced(GymLink.mergeTwins(GymLink.fillStravaFromHevy(sn.week, h)), hid),
            ahead = MileageBuild.excludeReplaced(sn.ahead, hid), days = withForms(ctx, sn.days)) } }

    // ---- Build page: settings, and the events the last push created (so Undo and the review know exactly which are the app's)
    fun buildSetup(ctx: Context): MileageBuild.Setup {
        val p = sp(ctx); val d = MileageBuild.Setup()
        return MileageBuild.Setup(
            growBy = if (p.getString("build_grow", "PCT") == "MILES") MileageBuild.GrowBy.MILES else MileageBuild.GrowBy.PCT,
            targetMiles = p.getFloat("build_target_mi", d.targetMiles.toFloat()).toDouble(),
            targetPct = p.getFloat("build_target_pct", d.targetPct.toFloat()).toDouble(),
            stepMiles = p.getFloat("build_step_mi", d.stepMiles.toFloat()).toDouble(),
            stepPct = p.getFloat("build_step_pct", d.stepPct.toFloat()).toDouble(),
            holdWeeks = p.getInt("build_hold", d.holdWeeks).coerceIn(1, 12),
            lighter = p.getBoolean("build_lighter", d.lighter),
            capMin = p.getInt("build_cap", d.capMin).coerceIn(60, 240),
            runs = MileageBuild.RunsMode.of(p.getString("build_runs", null)),
            // absent in older saved setups: null = the Monday after the week now
            start = p.getString("build_start", null)?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() },
        )
    }

    fun saveBuildSetup(ctx: Context, s: MileageBuild.Setup) = sp(ctx).edit()
        .putString("build_grow", s.growBy.name).putFloat("build_target_mi", s.targetMiles.toFloat()).putFloat("build_target_pct", s.targetPct.toFloat())
        .putFloat("build_step_mi", s.stepMiles.toFloat()).putFloat("build_step_pct", s.stepPct.toFloat()).putInt("build_hold", s.holdWeeks)
        .putBoolean("build_lighter", s.lighter).putInt("build_cap", s.capMin).putString("build_runs", s.runs.name)
        .apply { if (s.start == null) remove("build_start") else putString("build_start", s.start.toString()) }.apply()

    private var buildRaw: String? = null
    private var buildRec: MileageBuild.PushRecord? = null
    fun buildPush(ctx: Context): MileageBuild.PushRecord? {
        val raw = sp(ctx).getString("build_push", null)
        if (raw != buildRaw) { buildRaw = raw; buildRec = MileageBuild.PushRecord.fromJson(raw) }
        return buildRec
    }

    /** Saves (or, with null, clears) the push record; the originals it replaces drop out of the app's own planned totals while it is pending review. */
    fun saveBuildPush(ctx: Context, rec: MileageBuild.PushRecord?) {
        // committed: the saved copies of removed originals must be on disk before anything is deleted
        sp(ctx).edit().apply { if (rec == null) remove("build_push") else putString("build_push", rec.toJson()) }.commit()
        buildHidden(ctx)
    }

    /** Ids of originals a pending push replaced (also refreshes [BuildPending] for the fetches). */
    fun buildHidden(ctx: Context): Set<Long> = MileageBuild.hiddenOriginals(buildPush(ctx)).also { BuildPending.hidden = it }

    fun saveSnapshot(ctx: Context, s: Snapshot, historyDays: Int) {
        // Finished days' Form as intervals.icu supplied it is kept apart from the snapshot, so it is fetched once per day
        val got = s.days.filter { it.icuFit != null && it.icuFat != null && it.icuForm != null && it.date < s.today }
        if (got.isNotEmpty()) saveFormCache(ctx, formCache(ctx) + got.associate { it.date to Triple(it.icuFit!!, it.icuFat!!, it.icuForm!!) })
        sp(ctx).edit().putString("snapshot", s.toJson()).putInt("history_fetched", historyDays).remove("error").apply()
    }

    // ---- intervals.icu's own end-of-day Fitness / Fatigue / Form (points) per finished day
    @Volatile private var formRaw: String? = null
    @Volatile private var formMap: Map<String, Triple<Double, Double, Double>> = emptyMap()

    fun formCache(ctx: Context): Map<String, Triple<Double, Double, Double>> {
        val raw = sp(ctx).getString("form_cache", null) ?: return emptyMap()
        if (raw == formRaw) return formMap
        val m = runCatching {
            val o = org.json.JSONObject(raw)
            o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { a -> Triple(a.getDouble(0), a.getDouble(1), a.getDouble(2)) } }
        }.getOrDefault(emptyMap())
        formRaw = raw; formMap = m
        return m
    }

    fun saveFormCache(ctx: Context, m: Map<String, Triple<Double, Double, Double>>) {
        val o = org.json.JSONObject()
        m.forEach { (k, v) -> o.put(k, org.json.JSONArray().put(v.first).put(v.second).put(v.third)) }
        sp(ctx).edit().putString("form_cache", o.toString()).apply()
    }

    /** [days] with intervals.icu's fetched Form attached where the cache has it. */
    fun withForms(ctx: Context, days: List<Day>): List<Day> {
        val c = formCache(ctx)
        if (c.isEmpty()) return days
        return days.map { d -> c[d.date]?.let { d.copy(icuFit = it.first, icuFat = it.second, icuForm = it.third) } ?: d }
    }

    /** How many days of history the cached snapshot was fetched with. */
    fun historyFetched(ctx: Context): Int = sp(ctx).getInt("history_fetched", 0)

    /** Days of history needed to draw every widget's chosen period. */
    fun historyNeeded(ctx: Context): Int =
        // 120 days minimum so the Race screen can show the 3-month build-up
        (WidgetRenderer.allIds(ctx).map { period(ctx, it) } + period(ctx, WidgetRenderer.APP_ID) + 365).max()

    fun subt(ctx: Context): SubtData? = sp(ctx).getString("subt", null)?.let { SubtData.fromJson(it) }

    fun saveSubt(ctx: Context, d: SubtData) = sp(ctx).edit().putString("subt", d.toJson()).apply()
    /** The projection page's data.json (the original SubT rule), kept for months before the switch. */
    fun subtPage(ctx: Context): SubtData? = sp(ctx).getString("subt_page", null)?.let { SubtData.fromJson(it) }
    fun saveSubtPage(ctx: Context, d: SubtData) = sp(ctx).edit().putString("subt_page", d.toJson()).apply()

    fun error(ctx: Context): String? = sp(ctx).getString("error", null)

    fun setError(ctx: Context, msg: String) = sp(ctx).edit().putString("error", msg).apply()

    /** "Refreshing" auto-expires after a minute so a killed worker can't leave it stuck. */
    fun isRefreshing(ctx: Context): Boolean =
        System.currentTimeMillis() - sp(ctx).getLong("refreshing_since", 0L) < 60_000

    fun setRefreshing(ctx: Context, on: Boolean) =
        sp(ctx).edit().putLong("refreshing_since", if (on) System.currentTimeMillis() else 0L).apply()

    // ---- race taper target: allowed Fitness drop from the 3-month peak, percent (low..high)

    fun taperDrop(ctx: Context): Pair<Int, Int> {
        val v = sp(ctx).getString("taper_drop", "5-10") ?: "5-10"
        val p = v.split("-").mapNotNull { it.toIntOrNull() }
        return if (p.size == 2) p[0] to p[1] else 5 to 10
    }

    fun setTaperDrop(ctx: Context, lo: Int, hi: Int) = sp(ctx).edit().putString("taper_drop", "$lo-$hi").apply()

    // ---- race taper: Fatigue target (race morning) and Fitness guardrail (max % below 3-month peak)

    fun fatigueTarget(ctx: Context): Double? = sp(ctx).getFloat("fatigue_target", 0f).takeIf { it > 0 }?.toDouble()
    fun setFatigueTarget(ctx: Context, v: Double?) = sp(ctx).edit().putFloat("fatigue_target", (v ?: 0.0).toFloat()).apply()
    fun fitnessGuardrail(ctx: Context): Int = sp(ctx).getInt("fitness_guardrail", 15)
    fun setFitnessGuardrail(ctx: Context, pct: Int) = sp(ctx).edit().putInt("fitness_guardrail", pct).apply()

    // ---- race history + taper preset (0 strict, 1 standard, 2 relaxed)

    fun raceHistory(ctx: Context): Pair<Long, List<RaceResult>>? = sp(ctx).getString("race_history", null)?.let { RaceResult.listFromJson(it) }
    fun saveRaceHistory(ctx: Context, l: List<RaceResult>) = sp(ctx).edit().putString("race_history", RaceResult.listToJson(l, System.currentTimeMillis())).apply()
    fun taperPreset(ctx: Context): Int = sp(ctx).getInt("taper_preset", 1)
    fun setTaperPreset(ctx: Context, i: Int) = sp(ctx).edit().putInt("taper_preset", i).apply()

    // ---- load-balance streak rules
    /** Fitness must stay within this % of the reference peak (outside tapers). */
    fun fitnessBand(ctx: Context): Int = sp(ctx).getInt("streak_fit_band", 10)
    fun setFitnessBand(ctx: Context, v: Int) = sp(ctx).edit().putInt("streak_fit_band", v).apply()
    /** Fatigue must be at least this fraction of Fitness on a build day (×100). */
    fun fatigueMin(ctx: Context): Int = sp(ctx).getInt("streak_fat_min", 95)
    fun setFatigueMin(ctx: Context, v: Int) = sp(ctx).edit().putInt("streak_fat_min", v).apply()
    /** Days per week that must meet every rule. */
    fun greyDays(ctx: Context): Int = sp(ctx).getInt("streak_grey_days", 4)
    fun setGreyDays(ctx: Context, v: Int) = sp(ctx).edit().putInt("streak_grey_days", v).apply()

    // ---- power model
    /** Marathon power as % of CP (Stryd-style default 88). */
    fun fmPct(ctx: Context): Int = sp(ctx).getInt("fm_pct_cp", 88)
    fun setFmPct(ctx: Context, v: Int) = sp(ctx).edit().putInt("fm_pct_cp", v).apply()

    // ---- notifications
    fun notifyMorning(ctx: Context): Boolean = sp(ctx).getBoolean("notify_morning", true)
    fun setNotifyMorning(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("notify_morning", on).apply()
    fun notifyWorkout(ctx: Context): Boolean = sp(ctx).getBoolean("notify_workout", true)
    fun setNotifyWorkout(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("notify_workout", on).apply()
    fun notifyAlerts(ctx: Context): Boolean = sp(ctx).getBoolean("notify_alerts", true)
    fun setNotifyAlerts(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("notify_alerts", on).apply()
    /** Remembers which notification was last sent, so each goes out at most once per day / value. */
    fun lastNotified(ctx: Context, key: String): String? = sp(ctx).getString("notified_$key", null)
    fun setLastNotified(ctx: Context, key: String, v: String) = sp(ctx).edit().putString("notified_$key", v).apply()

    // ---- multi-year Fitness history for the streak calendar (refreshed daily)
    // Kept in its own file (rows of [date, ctl, atl], ~40 bytes a day: 15+ years is a few hundred KB), not in the shared preferences,
    // which are read whole on every start; the fetch time stays a preference. Parsed once and kept in memory until the next save.
    private fun longFile(ctx: Context) = java.io.File(ctx.filesDir, "long_history.json")
    @Volatile private var longMem: Pair<String, List<Day>>? = null
    private fun longRows(a: org.json.JSONArray): List<Day> = (0 until a.length()).map { i -> val x = a.getJSONArray(i); Day(x.getString(0), x.getDouble(1), x.getDouble(2)) }
    fun longHistory(ctx: Context): Pair<Long, List<Day>>? {
        val f = longFile(ctx)
        if (!f.exists() && !java.io.File(f.path + ".bak").exists()) return sp(ctx).getString("long_history", null)?.let {
            // stored by an older version in the preferences
            runCatching { val o = org.json.JSONObject(it); o.getLong("t") to withForms(ctx, longRows(o.getJSONArray("d"))) }.getOrNull()
        }
        val t = sp(ctx).getLong("long_history_t", 0L)
        val key = "${f.path}:${f.lastModified()}:${f.length()}"
        val days = longMem?.takeIf { it.first == key }?.second ?: run {
            val a = SafeFile.read(f).array ?: return null
            runCatching { longRows(a) }.getOrNull()?.also { longMem = key to it } ?: return null
        }
        return t to withForms(ctx, days)
    }
    /** [at]: the fetch time; an older one makes the next opening of the calendar try again sooner (some years couldn't be read). */
    fun saveLongHistory(ctx: Context, days: List<Day>, at: Long = System.currentTimeMillis()) {
        val a = org.json.JSONArray(); days.forEach { a.put(org.json.JSONArray().put(it.date).put(it.ctl).put(it.atl)) }
        val f = longFile(ctx)
        if (runCatching { SafeFile.write(f, a) }.isFailure) return
        longMem = "${f.path}:${f.lastModified()}:${f.length()}" to days.map { Day(it.date, it.ctl, it.atl) }
        sp(ctx).edit().putLong("long_history_t", at).remove("long_history").apply()
    }

    /**
     * Actual load (intervals.icu's week Load on each Monday) and planned load per day, for the plan-adherence streak rules. The key carries a
     * version: the old index (summed from activities, Strava sessions missing) is dropped and rebuilt, so every past week is judged again.
     */
    private const val LOAD_INDEX_KEY = "load_index_v2"
    fun loadIndex(ctx: Context): Pair<Map<String, Int>, Map<String, Int>>? = sp(ctx).getString(LOAD_INDEX_KEY, null)?.let {
        runCatching {
            val o = org.json.JSONObject(it)
            fun m(k: String) = o.getJSONObject(k).let { j -> j.keys().asSequence().associateWith { key -> j.getInt(key) } }
            m("a") to m("p")
        }.getOrNull()
    }
    fun saveLoadIndex(ctx: Context, actual: Map<String, Int>, planned: Map<String, Int>) =
        sp(ctx).edit().remove("load_index").putString(LOAD_INDEX_KEY, org.json.JSONObject().put("a", org.json.JSONObject(actual as Map<*, *>)).put("p", org.json.JSONObject(planned as Map<*, *>)).toString()).apply()
    /** Plan-adherence tolerance in % (0 = off): a week on plan within this counts as passed. */
    fun planTolerance(ctx: Context): Int = sp(ctx).getInt("plan_tolerance", 15)
    fun setPlanTolerance(ctx: Context, v: Int) = sp(ctx).edit().putInt("plan_tolerance", v).apply()

    fun ttDates(ctx: Context): Pair<Long, List<String>>? = sp(ctx).getString("tt_dates", null)?.let {
        runCatching { val o = org.json.JSONObject(it); val a = o.getJSONArray("d"); o.getLong("t") to (0 until a.length()).map { i -> a.getString(i) } }.getOrNull()
    }
    fun saveTtDates(ctx: Context, d: List<String>) =
        sp(ctx).edit().putString("tt_dates", org.json.JSONObject().put("t", System.currentTimeMillis()).put("d", org.json.JSONArray(d)).toString()).apply()

    // ---- numbers you enter in Settings (override intervals.icu / measured values in this app only)
    fun cpOverride(ctx: Context): Double? = sp(ctx).getFloat("cp_override", 0f).takeIf { it > 0 }?.toDouble()
    fun setCpOverride(ctx: Context, w: Double?) = sp(ctx).edit().putFloat("cp_override", (w ?: 0.0).toFloat()).apply()
    /** Today's resting HR / HRV you entered (used as today's reading). Stored with the date they apply to. */
    fun rhrOverride(ctx: Context): Double? = todayValue(ctx, "rhr_override")
    fun setRhrOverride(ctx: Context, v: Double?) = setTodayValue(ctx, "rhr_override", v)
    fun hrvOverride(ctx: Context): Double? = todayValue(ctx, "hrv_override")
    fun setHrvOverride(ctx: Context, v: Double?) = setTodayValue(ctx, "hrv_override", v)
    private fun todayValue(ctx: Context, k: String): Double? {
        val p = sp(ctx)
        if (p.getString("${k}_date", null) != java.time.LocalDate.now().toString()) return null
        return p.getFloat(k, 0f).takeIf { it > 0 }?.toDouble()
    }
    private fun setTodayValue(ctx: Context, k: String, v: Double?) =
        sp(ctx).edit().putFloat(k, (v ?: 0.0).toFloat()).putString("${k}_date", java.time.LocalDate.now().toString()).apply()

    /** SubT pace, min/km. */
    fun subtOverride(ctx: Context): Double? = sp(ctx).getFloat("subt_override", 0f).takeIf { it > 0 }?.toDouble()
    fun setSubtOverride(ctx: Context, p: Double?) = sp(ctx).edit().putFloat("subt_override", (p ?: 0.0).toFloat()).apply()

    // ---- PBs

    fun pbs(ctx: Context): Pbs? = sp(ctx).getString("pbs", null)?.let { Pbs.fromJson(it) }
    fun savePbs(ctx: Context, p: Pbs) = sp(ctx).edit().putString("pbs", p.toJson()).apply()

    /** PBs you typed in (seconds); 0 = none. They win when faster than what intervals.icu has. */
    fun manualPb(ctx: Context, key: String): Double? = sp(ctx).getFloat("pb_manual_$key", 0f).takeIf { it > 0 }?.toDouble()
    fun setManualPb(ctx: Context, key: String, sec: Double?) = sp(ctx).edit().putFloat("pb_manual_$key", (sec ?: 0.0).toFloat()).apply()

    fun effectivePbs(ctx: Context): Pbs {
        val f = pbs(ctx)
        // A PB you entered is treated as accurate and always wins
        fun pick(fetched: Pb?, key: String): Pb? = manualPb(ctx, key)?.let { Pb(it, null, "entered by you") } ?: fetched
        return Pbs(f?.fetchedAt ?: 0L, pick(f?.fiveK, "5k"), pick(f?.tenK, "10k"), pick(f?.half, "hm"), f?.fiveKRecent)
    }
    /** Half and marathon times from your own half best; false = plain VDOT from your 5K level. */
    fun raceAdjusted(ctx: Context): Boolean = sp(ctx).getBoolean("race_adjusted", false)
    fun setRaceAdjusted(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("race_adjusted", on).apply()
    /** The second marathon date of the Goal page (yyyy-MM-dd); the first is [marathonDate]. */
    fun marathonDate2(ctx: Context): String? = sp(ctx).getString("marathon_date2", null)
    fun setMarathonDate2(ctx: Context, d: String) = sp(ctx).edit().putString("marathon_date2", d).apply()

    // ---- marathon / weight planning

    /** User-entered weight overrides the intervals.icu value. */
    fun weightOverride(ctx: Context): Double? = sp(ctx).getFloat("weight_kg", 0f).takeIf { it > 0 }?.toDouble()
    fun setWeightOverride(ctx: Context, kg: Double?) = sp(ctx).edit().putFloat("weight_kg", (kg ?: 0.0).toFloat()).apply()
    fun goalWeight(ctx: Context): Double? = sp(ctx).getFloat("goal_kg", 0f).takeIf { it > 0 }?.toDouble()
    fun setGoalWeight(ctx: Context, kg: Double) = sp(ctx).edit().putFloat("goal_kg", kg.toFloat()).apply()
    fun weightPlan(ctx: Context): Int = sp(ctx).getInt("weight_plan", 3) // Stable
    fun setWeightPlan(ctx: Context, i: Int) = sp(ctx).edit().putInt("weight_plan", i).apply()
    fun marathonDate(ctx: Context): String? = sp(ctx).getString("marathon_date", null)
    fun setMarathonDate(ctx: Context, d: String) = sp(ctx).edit().putString("marathon_date", d).apply()
    /** The pace line to each goal date: "date|start day|start pace" ([GoalData]). */
    fun goalLine(ctx: Context, i: Int): String? = sp(ctx).getString("goal_line_$i", null)
    fun setGoalLine(ctx: Context, i: Int, v: String) = sp(ctx).edit().putString("goal_line_$i", v).apply()
    /** Your own weekly distance target for the Goal page, in miles; null = the plan's. */
    fun goalWeekMi(ctx: Context): Double? = sp(ctx).getFloat("goal_week_mi", 0f).takeIf { it > 0 }?.toDouble()
    fun setGoalWeekMi(ctx: Context, v: Double?) = sp(ctx).edit().putFloat("goal_week_mi", (v ?: 0.0).toFloat()).apply()
    fun marathonTarget(ctx: Context): Int = sp(ctx).getInt("marathon_target", SubtModel.SUB3.toInt())
    fun setMarathonTarget(ctx: Context, sec: Int) = sp(ctx).edit().putInt("marathon_target", sec).apply()

    /** Runs already read for SubT laps (so runs without any aren't fetched again). */
    fun subtScanned(ctx: Context): Set<String> = sp(ctx).getStringSet("subt_scanned_v2", emptySet()) ?: emptySet()
    fun saveSubtScanned(ctx: Context, ids: Set<String>) = sp(ctx).edit().putStringSet("subt_scanned_v2", HashSet(ids)).apply()
    fun subtReps(ctx: Context): Pair<Long, List<SubtRep>>? = sp(ctx).getString("subt_reps", null)?.let { SubtRep.listFromJson(it) }
    fun saveSubtReps(ctx: Context, reps: List<SubtRep>) =
        sp(ctx).edit().putString("subt_reps", SubtRep.listToJson(reps, System.currentTimeMillis())).apply()

    // ---- time in target

    /** Cached runs; before the training-mix update the v6 cache is used as-is (no mix yet) so nothing waits on a re-fetch. */
    fun zones(ctx: Context): List<Zones.Run> = (sp(ctx).getString("zones_v8", null) ?: sp(ctx).getString("zones_v7", null) ?: sp(ctx).getString("zones_v6", null))?.let { Zones.fromJson(it) }.orEmpty()
    fun saveZones(ctx: Context, list: List<Zones.Run>) = sp(ctx).edit().putString("zones_v8", Zones.toJson(list)).apply()
    fun lt1(ctx: Context): Int = sp(ctx).getInt("lt1_hr", 153)
    fun setLt1(ctx: Context, v: Int) = sp(ctx).edit().putInt("lt1_hr", v).apply()

    // ---- intervals.icu seasons (SEASON_START events): (fetched at, [(date, name)])
    fun seasons(ctx: Context): Pair<Long, List<Pair<String, String>>>? = sp(ctx).getString("seasons", null)?.let {
        runCatching {
            val o = org.json.JSONObject(it); val a = o.getJSONArray("s")
            o.getLong("t") to (0 until a.length()).map { i -> a.getJSONObject(i).let { x -> x.getString("d") to x.optString("n") } }
        }.getOrNull()
    }
    fun saveSeasons(ctx: Context, l: List<Pair<String, String>>) = sp(ctx).edit().putString("seasons", org.json.JSONObject().put("t", System.currentTimeMillis())
        .put("s", org.json.JSONArray().apply { l.forEach { put(org.json.JSONObject().put("d", it.first).put("n", it.second)) } }).toString()).apply()

    // ---- coach: tone of the hand-off prompt (0 direct, 1 encouraging, 2 analytical)
    fun coachTone(ctx: Context): Int = sp(ctx).getInt("coach_tone", 0).coerceIn(0, 2)
    fun setCoachTone(ctx: Context, v: Int) = sp(ctx).edit().putInt("coach_tone", v.coerceIn(0, 2)).apply()

    // ---- coach notes (one "Coach notes" note per day in intervals.icu)
    /** Cached note descriptions by date (yyyy-MM-dd), so screens render offline. */
    fun coachNotes(ctx: Context): Map<String, String> = sp(ctx).getString("coach_notes", null)?.let {
        runCatching { val o = org.json.JSONObject(it); o.keys().asSequence().associateWith { k -> o.getString(k) } }.getOrNull()
    }.orEmpty()
    fun saveCoachNotes(ctx: Context, m: Map<String, String>) =
        sp(ctx).edit().putString("coach_notes", org.json.JSONObject(m as Map<*, *>).toString()).apply()
    fun coachSync(ctx: Context): Boolean = sp(ctx).getBoolean("coach_sync", true)
    fun setCoachSync(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("coach_sync", on).apply()
    /** Activity ids already handled (a section written, or skipped as not eligible). */
    fun coachNoted(ctx: Context): Set<String> = sp(ctx).getStringSet("coach_noted", emptySet()) ?: emptySet()
    fun saveCoachNoted(ctx: Context, ids: Set<String>) = sp(ctx).edit().putStringSet("coach_noted", HashSet(ids)).apply()
    /** Replies the "Coach replied" card has already shown: "<date>|W|<activityId>" / "<date>|Q|<n>". */
    fun coachSeen(ctx: Context): Set<String> = sp(ctx).getStringSet("coach_seen", emptySet()) ?: emptySet()
    fun saveCoachSeen(ctx: Context, keys: Set<String>) = sp(ctx).edit().putStringSet("coach_seen", HashSet(keys)).apply()

    // ---- per-widget settings

    fun style(ctx: Context, id: Int): GraphStyle =
        runCatching { GraphStyle.valueOf(sp(ctx).getString("style_$id", null) ?: "AUTO") }.getOrDefault(GraphStyle.AUTO)

    fun period(ctx: Context, id: Int): Int = sp(ctx).getInt("period_$id", Periods.DEFAULT)

    fun saveWidget(ctx: Context, id: Int, style: GraphStyle, period: Int) =
        sp(ctx).edit().putString("style_$id", style.name).putInt("period_$id", period).apply()

    fun deleteWidget(ctx: Context, id: Int) = sp(ctx).edit().remove("style_$id").remove("period_$id").apply()
}
