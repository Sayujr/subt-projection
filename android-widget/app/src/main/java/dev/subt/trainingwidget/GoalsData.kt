package dev.subt.trainingwidget

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** What you chose on the Goals page: the rings and their order (home and travelling), words along them, your own goals. */
object GoalsStore {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("goals", Context.MODE_PRIVATE)

    // ---- rings and their order
    private fun key(trip: Boolean, v: Goals.View?) = (if (trip) "order_trip" else "order_home") + (v?.let { "_" + it.name } ?: "")
    fun sync(ctx: Context) = sp(ctx).getBoolean("same_views", true)
    /** On again: Week's set is used everywhere; each view's own set is kept for the next time it's off. */
    fun setSync(ctx: Context, on: Boolean) {
        val e = sp(ctx).edit().putBoolean("same_views", on)
        for (trip in listOf(false, true)) {
            if (on) sp(ctx).getString(key(trip, Goals.View.WEEK), null)?.let { e.putString(key(trip, null), it) }
            else {
                val common = Goals.text(Goals.parse(sp(ctx).getString(key(trip, null), null)))
                for (v in Goals.View.entries) if (v == Goals.View.WEEK || !sp(ctx).contains(key(trip, v))) e.putString(key(trip, v), common)
            }
        }
        e.apply()
    }
    /** Once: the Move ring joins the sets you saved before it existed. Taken off later, it stays off. */
    private fun addMove(ctx: Context) {
        if (sp(ctx).getBoolean("move_in", false)) return
        val e = sp(ctx).edit().putBoolean("move_in", true)
        for (t in listOf(false, true)) for (v in listOf<Goals.View?>(null) + Goals.View.entries) sp(ctx).getString(key(t, v), null)?.let { e.putString(key(t, v), Goals.text(Goals.withMove(Goals.parse(it)))) }
        e.apply()
    }
    fun order(ctx: Context, trip: Boolean, v: Goals.View): List<Goals.G> = addMove(ctx).let { Goals.parse(sp(ctx).getString(key(trip, if (sync(ctx)) null else v), null)) }
    fun setOrder(ctx: Context, trip: Boolean, v: Goals.View, l: List<Goals.G>) = sp(ctx).edit().putString(key(trip, if (sync(ctx)) null else v), Goals.text(l)).apply()

    // ---- words along the rings (all on at first)
    private fun off(ctx: Context) = sp(ctx).getString("words_off", null).orEmpty().split(',').filter { it.isNotBlank() }.toSet()
    fun word(ctx: Context, g: Goals.G) = g.name !in off(ctx)
    fun setWord(ctx: Context, g: Goals.G, on: Boolean) = sp(ctx).edit().putString("words_off", (if (on) off(ctx) - g.name else off(ctx) + g.name).joinToString(",")).apply()
    fun floorWords(ctx: Context) = sp(ctx).getBoolean("floor_words", true)
    fun setFloorWords(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("floor_words", on).apply()
    fun allWords(ctx: Context, on: Boolean) = sp(ctx).edit().putString("words_off", if (on) "" else Goals.G.entries.joinToString(",") { it.name }).putBoolean("floor_words", on).apply()

    // ---- the page
    fun view(ctx: Context): Goals.View = Goals.View.entries.firstOrNull { it.name == sp(ctx).getString("view", null) } ?: Goals.View.WEEK
    fun setView(ctx: Context, v: Goals.View) = sp(ctx).edit().putString("view", v.name).apply()
    fun open(ctx: Context, what: String) = sp(ctx).getBoolean("open_$what", false)
    fun setOpen(ctx: Context, what: String, on: Boolean) = sp(ctx).edit().putBoolean("open_$what", on).apply()

    fun easyGoal(ctx: Context): Int? = sp(ctx).getInt("easy_goal", 0).takeIf { it > 0 }
    fun setEasyGoal(ctx: Context, v: Int?) = sp(ctx).edit().putInt("easy_goal", v ?: 0).apply()
    /** Minutes after 18:00. */
    fun bedGoal(ctx: Context): Int? = sp(ctx).getInt("bed_goal", -1).takeIf { it >= 0 }
    fun setBedGoal(ctx: Context, v: Int?) = sp(ctx).edit().putInt("bed_goal", v ?: -1).apply()

    // ---- closings already celebrated, per period (only the latest period of each view is kept)
    fun celebrated(ctx: Context, v: Goals.View, from: LocalDate): Set<String> =
        sp(ctx).getString("party_${v.name}", null).orEmpty().split('|').let { if (it.firstOrNull() == from.toString()) it.drop(1).toSet() else emptySet() }
    fun setCelebrated(ctx: Context, v: Goals.View, from: LocalDate, s: Set<String>) = sp(ctx).edit().putString("party_${v.name}", (listOf(from.toString()) + s).joinToString("|")).apply()

    // ---- everything on the Arrange rings page, for Undo
    private val ARRANGE = listOf("same_views", "words_off", "floor_words") + listOf(false, true).flatMap { t -> listOf(key(t, null)) + Goals.View.entries.map { key(t, it) } }
    fun save(ctx: Context): Map<String, Any?> = sp(ctx).all.let { a -> ARRANGE.associateWith { a[it] } }
    fun restore(ctx: Context, m: Map<String, Any?>) {
        val e = sp(ctx).edit()
        for ((k, v) in m) when (v) { is Boolean -> e.putBoolean(k, v); is String -> e.putString(k, v); else -> e.remove(k) }
        e.apply()
    }
    fun reset(ctx: Context) = restore(ctx, ARRANGE.associateWith { null })

    fun syncedAt(ctx: Context, from: LocalDate): Long = sp(ctx).getLong("synced_$from", 0L)
    fun setSynced(ctx: Context, from: LocalDate) {
        val e = sp(ctx).edit()
        sp(ctx).all.keys.filter { it.startsWith("synced_") }.sorted().dropLast(24).forEach { e.remove(it) }
        e.putLong("synced_$from", System.currentTimeMillis()).apply()
    }
}

/** Reads what the Goals page needs out of the app's caches, and fetches past weeks and the runs' zones (reads only). */
object GoalsData {
    private const val DAYS = "goals_days.json"
    private const val ZONES = "goals_zones.json"
    /** Counted by other rules than this: read again. 2: SubT by each workout's own target. */
    private const val ZONES_V = 2
    private const val BEDS = "goals_beds.json"

    // ---- caches
    @Volatile private var zoneMem: Pair<String, Map<String, Goals.Zone>>? = null
    fun zones(ctx: Context): Map<String, Goals.Zone> {
        val f = File(ctx.filesDir, ZONES); val k = "${f.path}:${f.lastModified()}:${f.length()}"
        zoneMem?.takeIf { it.first == k }?.let { return it.second }
        if (!f.exists()) return emptyMap()
        val m = runCatching {
            val o = JSONObject(f.readText())
            if (o.optInt("v") != ZONES_V || o.optInt("lt1") != Prefs.lt1(ctx)) return@runCatching emptyMap<String, Goals.Zone>()   // another LT1: worked out again
            val r = o.getJSONObject("r")
            r.keys().asSequence().associateWith { id -> r.getJSONArray(id).let { a -> Goals.Zone(a.getString(0), a.getDouble(1), a.getDouble(2), a.getDouble(3), a.getDouble(4)) } }
        }.getOrDefault(emptyMap())
        zoneMem = k to m
        return m
    }
    fun saveZones(ctx: Context, m: Map<String, Goals.Zone>) {
        val r = JSONObject(); m.forEach { (id, z) -> r.put(id, JSONArray().put(z.date).put(z.subt).put(z.easy).put(z.lt1).put(z.run)) }
        runCatching { File(ctx.filesDir, ZONES).writeText(JSONObject().put("v", ZONES_V).put("lt1", Prefs.lt1(ctx)).put("r", r).toString()) }
        zoneMem = null
    }

    fun days(ctx: Context): Map<LocalDate, Goals.DayInfo> = runCatching {
        val f = File(ctx.filesDir, DAYS); if (!f.exists()) return emptyMap()
        val o = JSONObject(f.readText())
        o.keys().asSequence().associate { k ->
            val x = o.getJSONObject(k); val rs = x.optJSONArray("r") ?: JSONArray()
            LocalDate.parse(k) to Goals.DayInfo(x.optInt("d"), x.optInt("p"), x.optInt("sp"), x.optInt("n"), x.optInt("np"), x.optInt("g"), x.optInt("gp"),
                (0 until rs.length()).map { rs.getJSONObject(it) }.map { Goals.RunInfo(it.optString("id").ifBlank { null }, it.optString("n"), it.optInt("s")) }, x.optInt("rp"))
        }
    }.getOrDefault(emptyMap())
    fun saveDays(ctx: Context, m: Map<LocalDate, Goals.DayInfo>) {
        val o = JSONObject()
        for ((d, x) in m) o.put(d.toString(), JSONObject().put("d", x.done).put("p", x.plan).put("sp", x.subtPlan).put("n", x.sessions).put("np", x.sessionsPlan).put("g", x.gym).put("gp", x.gymPlan)
            .put("rp", x.runPlanSec).put("r", JSONArray().apply { x.runs.forEach { r -> put(JSONObject().putOpt("id", r.id).put("n", r.name).put("s", r.seconds)) } }))
        runCatching { File(ctx.filesDir, DAYS).writeText(o.toString()) }
    }

    private fun beds(ctx: Context): Map<LocalDate, Int> = runCatching {
        val f = File(ctx.filesDir, BEDS); if (!f.exists()) return emptyMap()
        val o = JSONObject(f.readText()); o.keys().asSequence().associate { LocalDate.parse(it) to o.getInt(it) }
    }.getOrDefault(emptyMap())

    /** Reads the nights again when last night isn't here yet (at most every 20 minutes), else every 6 hours. Never throws. */
    fun nightsIfDue(ctx: Context) {
        val t = System.currentTimeMillis(); val gone = t - nightsAt
        if (gone < 20 * 60_000L || (gone < 6 * 3600_000L && LocalDate.now() in SleepNights.load(ctx))) return
        nightsAt = t
        runCatching { readBeds(ctx) }.onFailure { DebugLog.error("sleep times not read", it) }
    }
    @Volatile private var nightsAt = 0L

    /** The last 35 nights from Health Connect, when it may be read. Naps (under 3 hours) are left out. */
    private fun readBeds(ctx: Context) {
        if (!StepsCheckRun.available(ctx)) return
        val zone = ZoneId.systemDefault(); val now = java.time.Instant.now()
        val all = HashMap<LocalDate, MutableList<SleepNights.Night>>()
        val read = runBlocking {
            val c = HealthConnectClient.getOrCreate(ctx)
            if (HealthPermission.getReadPermission(SleepSessionRecord::class) !in c.permissionController.getGrantedPermissions()) return@runBlocking false
            for (r in c.readRecords(ReadRecordsRequest(SleepSessionRecord::class, TimeRangeFilter.between(now.minusSeconds(35 * 86400L), now), pageSize = 500)).records) {
                if (java.time.Duration.between(r.startTime, r.endTime).toHours() < 3) continue
                val s = r.startTime.atZone(r.startZoneOffset ?: zone); val d = r.endTime.atZone(r.endZoneOffset ?: zone).toLocalDate()
                // one clock for the whole night, the one you went to bed by
                val base = d.minusDays(1).atTime(18, 0); val off = s.offset
                fun at(i: java.time.Instant) = java.time.Duration.between(base, i.atOffset(off).toLocalDateTime()).toMinutes().toInt()
                val m = at(r.startTime)
                if (m in 0..(16 * 60)) all.getOrPut(d) { ArrayList() } += SleepNights.Night(m, at(r.endTime),
                    r.stages.mapNotNull { x -> SleepNights.stage(x.stage)?.let { SleepNights.Part(at(x.startTime), at(x.endTime), it) } }.filter { it.to > it.from }.sortedBy { it.from }, r.metadata.dataOrigin.packageName)
            }
            true
        }
        val nights = all.mapNotNull { (d, l) -> SleepNights.choose(l)?.let { d to it } }.toMap(); val out = nights.mapValues { it.value.start }
        if (read) SleepNights.add(ctx, nights)
        if (read) File(ctx.filesDir, BEDS).writeText(JSONObject().apply { out.forEach { (d, m) -> put(d.toString(), m) } }.toString())
    }

    /** Average steps a minute per day, from the runs the Cadence page has read. */
    private fun cadence(ctx: Context): Map<LocalDate, Double> = runCatching {
        val f = File(ctx.filesDir, "cadence_trend.json"); if (!f.exists()) return emptyMap()
        val a = JSONObject(f.readText()).optJSONArray("runs") ?: return emptyMap()
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.groupBy { it.optString("d").take(10) }.mapNotNull { (d, rs) ->
            var w = 0.0; var s = 0.0
            for (r in rs) r.optJSONObject("p")?.let { p -> for (k in p.keys()) p.optJSONObject(k)?.let { q -> val t = q.optInt("t").toDouble(); val v = q.optDouble("s"); if (!v.isNaN() && t > 0) { w += t; s += v * t } } }
            if (w <= 0) null else LocalDate.parse(d) to s / w
        }.toMap()
    }.getOrDefault(emptyMap())

    // ---- what a week's load was, and the race weeks
    private fun weekLoads(ctx: Context, s: Snapshot?): Map<LocalDate, Int> {
        val out = HashMap<LocalDate, Int>()
        Prefs.loadIndex(ctx)?.first?.forEach { (d, v) -> runCatching { LocalDate.parse(d) }.getOrNull()?.let { x -> Goals.monday(x).let { out[it] = (out[it] ?: 0) + v } } }
        s?.weekLoads?.forEach { (d, v) -> runCatching { LocalDate.parse(d) }.getOrNull()?.let { out[it] = v } }
        return out
    }
    private fun raceWeeks(ctx: Context): Set<LocalDate> =
        Prefs.raceHistory(ctx)?.second.orEmpty().mapNotNull { runCatching { Goals.monday(LocalDate.parse(it.date.take(10))) }.getOrNull() }.toSet()

    /**
     * Fetches what the page still lacks for [from]..[to] and the four weeks before today, the best five weeks' runs, and the inputs of those
     * (week loads, races) when no other page has read them yet. Finished days are read again once a day at most. Returns whether anything new came.
     */
    fun sync(ctx: Context, from: LocalDate, to: LocalDate, force: Boolean = false): Boolean {
        val creds = Prefs.credentials(ctx) ?: return false
        val today = LocalDate.now(); val api = IcuApi(creds); val now = System.currentTimeMillis()
        val lt1 = Prefs.lt1(ctx).toDouble(); val cp = Prefs.cpOverride(ctx) ?: Prefs.snapshot(ctx)?.runFtp
        var got = false
        // the days: in stretches of at most five weeks, so intervals.icu's own day totals are used
        val spans = listOf(Goals.monday(today).minusWeeks(4) to Goals.monday(today).minusDays(1), from to minOf(to, Goals.monday(today).plusDays(6)))
        for ((a0, b) in spans) {
            var a = a0
            while (!a.isAfter(b)) {
                val e = minOf(b, a.plusDays(34))
                if (force || now - GoalsStore.syncedAt(ctx, a) > (if (e.isBefore(today)) 24 else 1) * 3600_000L) {
                    val ws = api.fetchRange(a, e).groupBy { it.date.take(10) }
                    saveDays(ctx, days(ctx) + Goals.span(a, e).associateWith { d -> Goals.dayOf(ws[d.toString()].orEmpty()) })
                    GoalsStore.setSynced(ctx, a); got = true
                }
                a = e.plusDays(1)
            }
        }
        fun runs(a: LocalDate, b: LocalDate) {
            val have = zones(ctx); val last = minOf(b, today)
            if (last.isBefore(a)) return
            val z = api.fetchGoalZones(a, last, lt1, cp, have.keys)
            if (z.isNotEmpty()) { saveZones(ctx, zones(ctx) + z); got = true }
        }
        runs(from, to); runs(Goals.monday(today), today)
        // the best five weeks: week loads of the last year and the races, from the caches when another page has them
        if (yearLoads(ctx).size < 40) {
            val l = api.fetchWeekTotals(Goals.monday(today).minusWeeks(52), today).mapValues { it.value.load }
            File(ctx.filesDir, YEAR).writeText(JSONObject().apply { l.forEach { (d, v) -> put(d, v) } }.toString()); got = true
        }
        if (Prefs.raceHistory(ctx) == null) { Prefs.saveRaceHistory(ctx, api.fetchRaceHistory()); got = true }
        Goals.bestWeeks(yearLoads(ctx), raceWeeks(ctx), today)?.let { w -> if (now - GoalsStore.syncedAt(ctx, w.first().minusDays(1)) > 7 * 86400_000L) { runs(w.first(), w.last().plusDays(6)); GoalsStore.setSynced(ctx, w.first().minusDays(1)) } }
        runCatching { readBeds(ctx) }.onFailure { DebugLog.error("goals: sleep times not read", it) }
        return got
    }
    private const val YEAR = "goals_year.json"
    /** Week loads of the last year: the app's own index, else the copy fetched for this page; the recent weeks as last refreshed. */
    fun yearLoads(ctx: Context): Map<LocalDate, Int> {
        val own = runCatching { val f = File(ctx.filesDir, YEAR); if (!f.exists()) emptyMap() else JSONObject(f.readText()).let { o -> o.keys().asSequence().associate { LocalDate.parse(it) to o.getInt(it) } } }.getOrDefault(emptyMap())
        return own + weekLoads(ctx, Prefs.snapshot(ctx))
    }

    // ---- everything the page shows, from the caches
    fun travelling(ctx: Context): Boolean = runCatching { TravelStore.isTravellingForUi(ctx) || TravelSwitch.any(ctx) }.getOrDefault(false)

    fun inputs(ctx: Context, order: List<Goals.G>, today: LocalDate = LocalDate.now()): Goals.Inputs {
        val s = Prefs.snapshot(ctx)
        val zones = zones(ctx); val year = yearLoads(ctx)
        val week = s?.week.orEmpty().groupBy { it.date.take(10) }
        val mon = Goals.monday(today)
        val days = days(ctx) + (if (s == null || s.week.isEmpty()) emptyMap() else Goals.span(mon, mon.plusDays(6)).associateWith { Goals.dayOf(week[it.toString()].orEmpty()) })
        val c = s?.let { runCatching { TravelWrites.ctx(ctx, it, today) }.getOrNull() }
        val trip = travelling(ctx)
        val phase = runCatching { TravelStore.phaseOf(ctx) }.getOrNull()
        val food = runCatching { FoodUi.load(ctx) }.getOrNull()
        val best = Goals.bestWeeks(year, raceWeeks(ctx), today)
        val reps = Prefs.subtReps(ctx)?.second.orEmpty()
        val hevy = GymStore.hevyCached(ctx); val muscles = GymStore.muscles(ctx); val aims = GymStore.muscleAims(ctx)
        return Goals.Inputs(
            today, { d -> if (d == today) trip else runCatching { phase?.invoke(d) == TravelPhases.Phase.TRAVEL }.getOrDefault(false) },
            days, year, zones, if (trip) c?.floor else null, c?.weekPlanned,
            StepsStore.all(ctx), StepsStore.nonRunning(ctx),
            s?.days.orEmpty().mapNotNull { x -> x.sleepSecs?.let { it / 3600 }?.takeIf { it > 0 && it <= 14 }?.let { LocalDate.parse(x.date) to it } }.toMap(),
            food?.figures.orEmpty().mapValues { Goals.foodOf(it.value) }, FoodStore.ever(ctx), Goals.weightOf(food?.figures.orEmpty(), food?.let { FoodUi.currentGoal(it) }),
            best?.let { Goals.peakOf(it, zones.values) }, pace(reps, today),
            { a, b -> if (hevy.isEmpty()) emptyList() else GymOverload.tally(hevy, a, b, muscles).let { t -> val w = (Goals.span(a, b).size / 7.0); GymOverload.Group.entries.map { Goals.Muscle(it.label, (t.sets[it] ?: 0) / w, aims[it] ?: it.aim) } } },
            runCatching { Streaks.compute(ctx)?.let { it.weekStreak to it.bestWeekStreak } }.getOrNull(),
            s?.races.orEmpty().filter { it.date >= today.toString() }.minByOrNull { it.date }?.let { r -> Goals.RaceInfo(r.name, LocalDate.parse(r.date.take(10)), s?.days?.lastOrNull { it.date <= today.toString() }?.ctl, r.projCtl) },
            c?.daysSinceLong, c?.let { FocusRings.nextLong(it.planned, today) }, SleepNights.load(ctx).mapValues { it.value.start } + beds(ctx), GoalsStore.bedGoal(ctx), GoalsStore.easyGoal(ctx), cadence(ctx), order,
            moves = MoveStore.days(ctx), nowMin = java.time.LocalTime.now().let { it.hour * 60 + it.minute },
        )
    }

    /** SubT pace now, and the next 5K step of the SubT page it is working towards. */
    fun pace(reps: List<SubtRep>, today: LocalDate): Goals.Pace? {
        val now = SubtWorkouts.current(reps, today)?.first ?: return null
        val steps = SubtModel.GOALS.map { it.first to SubtModel.requiredSubtFor5k(it.second) }.sortedByDescending { it.second }
        val k = steps.indexOfFirst { it.second < now }
        if (k < 0) return steps.lastOrNull()?.let { Goals.Pace(now, it.second, it.first, it.second + 0.1) }
        val from = if (k > 0) steps[k - 1].second else steps[k].second + 0.5
        return Goals.Pace(now, steps[k].second, steps[k].first, maxOf(from, now))
    }
}
