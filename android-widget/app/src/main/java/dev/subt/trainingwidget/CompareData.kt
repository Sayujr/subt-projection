package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

/**
 * What the Compare screen and the "vs last time" card read (never writes anything to intervals.icu): one workout with its curves, from the
 * same cache as the workout page, and a small list of your runs and rides (name, date, length, temperature) to pick the other one from.
 */
object CompareData {
    private const val LIST_DAYS = 400L
    private const val FRESH_MS = 6 * 3600_000L
    private const val FULL_MS = 30 * 24 * 3600_000L

    /** [at] = last read, [fullAt] = when the whole [LIST_DAYS] were last read. */
    class Listing(val at: Long, val fullAt: Long, val acts: List<Compare.Act>) {
        fun find(id: String): Compare.Act? = acts.firstOrNull { it.id == id }
    }

    @Volatile private var mem: Listing? = null
    @Volatile private var triedAt = 0L

    private fun file(ctx: Context) = File(ctx.filesDir, "compare_list.json")

    private fun num(o: JSONObject, k: String): Double? = if (o.has(k) && !o.isNull(k)) o.optDouble(k).takeUnless { it.isNaN() } else null

    /** An intervals.icu activity as a list line. "average_weather_temp" is the weather's temperature, "average_temp" the watch's (both °C). */
    fun actOf(a: JSONObject): Compare.Act = Compare.Act(
        a.optString("id"), a.optString("start_date_local"), if (a.isNull("name")) a.optString("type") else a.optString("name").ifBlank { a.optString("type") }, a.optString("type"),
        num(a, "moving_time")?.toInt() ?: 0, a.optBoolean("race"), num(a, "average_weather_temp"), num(a, "average_temp"),
    )

    fun toJson(l: Listing): JSONObject = JSONObject().put("at", l.at).put("full", l.fullAt).put("acts", JSONArray().apply {
        for (a in l.acts) put(JSONObject().put("id", a.id).put("d", a.start).put("n", a.name).put("t", a.type).put("s", a.seconds).put("r", a.race)
            .putOpt("we", a.weatherC).putOpt("wa", a.watchC))
    })

    fun fromJson(o: JSONObject): Listing {
        val arr = o.optJSONArray("acts") ?: JSONArray()
        return Listing(o.optLong("at"), o.optLong("full"), (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map {
            Compare.Act(it.optString("id"), it.optString("d"), it.optString("n"), it.optString("t"), it.optInt("s"), it.optBoolean("r"), num(it, "we"), num(it, "wa"))
        })
    }

    /** The list kept on the phone, or null before the first read. */
    fun listing(ctx: Context): Listing? = mem ?: runCatching { file(ctx).takeIf { it.exists() }?.let { fromJson(JSONObject(it.readText())) } }.getOrNull()?.also { mem = it }

    fun save(ctx: Context, l: Listing) { mem = l; runCatching { file(ctx).writeText(toJson(l).toString()) } }

    /** Whether the list has to be read again: none yet, older than 6 hours, or it doesn't hold a workout asked for. */
    fun stale(l: Listing?, ids: List<String>, now: Long = System.currentTimeMillis()): Boolean = l == null || now - l.at !in 0 until FRESH_MS || ids.any { l.find(it) == null }

    /**
     * Reads the list from intervals.icu (background thread): the last 400 days the first time and once a month, else only the last 30 days.
     * [around]: also the year before this workout, when it is older than the list.
     */
    @Synchronized fun refresh(ctx: Context, creds: Credentials, around: Compare.Act? = null): Listing {
        val api = IcuApi(creds); val today = LocalDate.now(); val now = System.currentTimeMillis()
        val old = listing(ctx)
        val full = old == null || now - old.fullAt !in 0 until FULL_MS
        val from = today.minusDays(if (full) LIST_DAYS else 30L)
        fun read(a: LocalDate, b: LocalDate) = api.fetchActivitiesRaw(a, b).map { actOf(it) }.filter { it.id.isNotEmpty() && Compare.comparable(it.type) }
        var acts = read(from, today)
        // what was read replaces the same days (a deleted or renamed workout goes); older days stay
        acts = old?.acts.orEmpty().filter { it.date < from.toString() } + acts
        val day = around?.let { runCatching { LocalDate.parse(it.date) }.getOrNull() }
        if (day != null && around != null && acts.none { it.id == around.id } && day.isBefore(today.minusDays(LIST_DAYS))) acts = read(day.minusDays(365), day) + acts
        return Listing(now, if (full) now else old!!.fullAt, acts.distinctBy { it.id }.sortedBy { it.start }).also { save(ctx, it) }
    }

    /**
     * The card's temperatures come from what is on the phone; the list is read once when they are missing. That is background work, so it
     * waits for Wi-Fi when "Wi-Fi only" is on, and it isn't tried again for 10 minutes after a failure.
     */
    fun refreshForCard(ctx: Context, ids: List<String>) {
        val l = listing(ctx)
        val now = System.currentTimeMillis()
        if (ids.all { l?.find(it) != null } || (l != null && now - l.at in 0 until FRESH_MS) || now - triedAt in 0 until 600_000L || WifiOnly.blocked(ctx)) return
        val creds = Prefs.credentials(ctx) ?: return
        triedAt = now
        runCatching { refresh(ctx, creds) }.onFailure { DebugLog.error("compare: list for the card", it) }
    }

    /** A workout's temperatures: Stryd's from the Running mechanics data, the weather's and the watch's from the activity. */
    fun temps(ctx: Context, id: String, act: Compare.Act?): Compare.Temps =
        Compare.Temps(runCatching { MechStore.load(ctx)?.runs?.firstOrNull { it.id == id }?.tempC }.getOrNull(), act?.weatherC, act?.watchC)

    // ---------------------------------------------------------------- one workout

    enum class Metric(val label: String) { HR("Heart rate"), POWER("Power"), PACE("Pace"), CADENCE("Cadence") }

    /** One workout ready to compare. [reps] null = compared as a whole. */
    class Loaded(
        val act: Compare.Act, val det: WorkoutDetail.Detail, val reps: List<WorkoutDetail.Step>?, val temps: Compare.Temps,
        val t: List<Double>, val curves: Map<Metric, List<Double?>>, val halves: List<Compare.Side>,
    ) {
        val id: String get() = act.id
        val ride: Boolean get() = det.isRide
        /** The kind for the list; an interval session whose name doesn't say so counts as intervals. */
        val cand: Compare.Cand? get() {
            val c = Compare.cand(act, reps?.map { it.seconds }) ?: return null
            return if (reps != null && c.kind == Compare.Kind.EASY) Compare.Cand(act, Compare.Kind.INTERVALS, reps.map { it.seconds }) else c
        }
        /** The reps' start and end in seconds, or null when a rep has no place in the streams. */
        val spans: List<Compare.Span>? by lazy {
            reps?.map { st ->
                val a = t.getOrNull(st.start); val b = t.getOrNull(st.end.coerceAtMost(t.lastIndex))
                if (a == null || b == null || b <= a) null else Compare.Span(a, b)
            }?.takeIf { l -> l.none { it == null } }?.filterNotNull()
        }
    }

    /** The workout from the workout page's cache, else from intervals.icu (kept in that cache). Background thread. */
    fun load(ctx: Context, id: String): Loaded {
        val raw = WorkoutDetail.cached(ctx, id) ?: (Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu in Settings.")).let { c ->
            IcuApi(c).fetchWorkoutRaw(id).also { WorkoutDetail.save(ctx, id, it) }
        }
        return build(ctx, id, raw)
    }

    /** The steps and averages exactly as the workout page builds them (marks by hand, power notes, test steps). */
    fun build(ctx: Context, id: String, raw: JSONObject): Loaded {
        val ftp = Prefs.cpOverride(ctx) ?: Prefs.snapshot(ctx)?.runFtp
        val det = WorkoutDetail.fromRaw(raw, ftp, powerBars = true, overrides = StepMarks.forRaw(ctx, raw), autoTest = true)
        val act = actOf(raw.getJSONObject("a")).let { if (it.id == id) it else it.copy(id = id) }
        val s = raw.optJSONArray("s")
        val w = WorkoutDetail.stream(s, "watts"); val h = WorkoutDetail.stream(s, "heartrate"); val v = WorkoutDetail.stream(s, "velocity_smooth"); val c = WorkoutDetail.stream(s, "cadence")
        val time = WorkoutDetail.stream(s, "time")
        val n = maxOf(maxOf(w.size, h.size), maxOf(v.size, c.size))
        val t = ArrayList<Double>(n)
        for (i in 0 until n) t += time.getOrNull(i) ?: (if (i == 0) 0.0 else t[i - 1] + 1)
        val ride = det.isRide
        val curves = mapOf(
            Metric.HR to h.map { x -> x?.takeIf { it > 0 } },
            Metric.POWER to w,
            // pace in seconds a mile (rides: mph); standing still has no pace
            Metric.PACE to v.map { x -> x?.takeIf { it >= 1.0 }?.let { if (ride) it * 3.6 * Fmt.MPH_PER_KMH else Fmt.M_PER_MI / it } },
            Metric.CADENCE to c.map { x -> x?.let { if (ride) it else it * 2 }?.takeIf { it >= (if (ride) 20.0 else 60.0) } },
        )
        val halves = Compare.halves(w, h, v) { i -> !ride && WorkoutDetail.isStopped(v.getOrNull(i), w.getOrNull(i), det.ftp) }
        return Loaded(act, det, Compare.repSteps(det, act.race), temps(ctx, id, act), t, curves, halves)
    }
}
