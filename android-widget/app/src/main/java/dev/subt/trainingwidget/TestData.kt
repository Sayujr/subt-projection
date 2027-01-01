package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.LocalDate

/** What the test page works from: your next planned test, your Stryd CP readings and your 90-day power curves from intervals.icu. Reads only. */
object TestData {
    /** A planned CP test or time trial. [metres] or [sec] when its name says so. */
    class Plan(val name: String, val date: LocalDate, val metres: Double?, val sec: Int?) { val title get() = Tests.title(name) }

    fun plan(name: String, date: LocalDate): Plan {
        val t = Tests.title(name)
        val m = Regex("""^(\d+(?:\.\d+)?)(K| mile| m) time""").find(t)?.let { x -> x.groupValues[1].toDouble() * when (x.groupValues[2]) { "K" -> 1000.0; " mile" -> RGeo.M_PER_MI; else -> 1.0 } }
        // the longest effort its name gives, "3/9 min" or "12'"
        val s = if (m != null) null else Regex("""(\d+)\s?(?:min\b|m\b|'|′)""").findAll(name).map { it.groupValues[1].toInt() }.filter { it in 2..25 }.maxOrNull()?.times(60)
        return Plan(name, date, m, s)
    }

    /** The next planned test within [ahead] days; real races are never one. */
    fun next(ctx: Context, today: LocalDate = LocalDate.now(), ahead: Long = 120): Plan? {
        val s = Prefs.snapshot(ctx)
        val a = (s?.let { it.workouts + it.week + it.ahead }.orEmpty()).filter { it.status != WorkoutStatus.DONE && it.type.contains("Run", true) }.mapNotNull { w -> runCatching { LocalDate.parse(w.date) }.getOrNull()?.let { w.name to it } } +
            PlannerStore.data(ctx)?.events.orEmpty().filter { !it.paired && it.isRun }.map { it.name to it.date } + s?.races.orEmpty().mapNotNull { r -> runCatching { LocalDate.parse(r.date) }.getOrNull()?.let { r.name to it } }
        val done = RunStore.acts(ctx).values.filter { Tests.counts(it) && it.date == today.toString() }.isNotEmpty()
        return a.filter { (n, d) -> Tests.isTest(n) && !d.isBefore(today) && !d.isAfter(today.plusDays(ahead)) && !(done && d == today) }.minByOrNull { it.second }?.let { plan(it.first, it.second) }
    }

    /**
     * Your Stryd CP after a day's running. A run carries the CP it started with, so what a test did shows on the next run. Kept for each day
     * the number moved and for each test.
     */
    fun readings(acts: Collection<RunStore.Act>, today: LocalDate): List<Pair<String, Double>> {
        val from = today.minusDays(150).toString()
        val l = acts.filter { it.isRun && it.date in from..today.toString() }.groupBy { it.date }.toSortedMap().map { (d, x) ->
            Triple(d, x.filter { it.strydCp != null }.minByOrNull { it.start }?.strydCp, x.any { Tests.counts(it) }) }
        return l.indices.mapNotNull { i -> val next = l.drop(i + 1).firstOrNull { it.second != null }?.takeIf { LocalDate.parse(it.first) <= LocalDate.parse(l[i].first).plusDays(8) }?.second ?: return@mapNotNull null
            if (l[i].third || (l[i].second != null && l[i].second != next)) l[i].first to next else null }.takeLast(10)
    }
    fun cpNow(acts: Collection<RunStore.Act>): Double? = acts.filter { it.isRun && it.strydCp != null }.maxByOrNull { it.start.ifEmpty { it.date } }?.strydCp

    /** [test]: your bests that still count on the test day; [later]: two weeks on. */
    class Set(val plan: Plan, val cpNow: Double, val now: CpModel.Curve, val test: CpModel.Curve, val later: CpModel.Curve, val model: CpModel.Model?)

    /** Two weeks after the test. */
    const val LATER = 14L
    private val mem = java.util.concurrent.ConcurrentHashMap<String, Set>()
    private fun key(p: Plan, cp: Double) = "${p.date}|${p.name}|$cp|${LocalDate.now()}"
    /** For tests: a set that was worked out elsewhere. */
    internal fun keep(s: Set) { mem[key(s.plan, s.cpNow)] = s }
    fun cached(ctx: Context, p: Plan): Set? = cpNow(RunStore.acts(ctx).values)?.let { mem[key(p, it)] }

    internal fun spec(end: LocalDate) = "r.${end.minusDays(89)}.$end"
    internal fun curves(text: String): Map<String, CpModel.Curve> {
        val root = org.json.JSONTokener(text).nextValue(); val a = (root as? JSONObject)?.optJSONArray("list") ?: root as? JSONArray ?: return emptyMap()
        return (0 until a.length()).mapNotNull { i -> val o = a.getJSONObject(i); val s = o.getJSONArray("secs"); val w = o.optJSONArray("watts") ?: o.optJSONArray("values") ?: return@mapNotNull null; val id = o.optJSONArray("activity_id")
            CpModel.Curve.of((0 until s.length()).map { s.getInt(it) }, (0 until w.length()).map { w.optDouble(it, 0.0) }, (0 until (id?.length() ?: 0)).map { if (id!!.isNull(it)) null else id.getString(it) })?.let { o.optString("id") to it } }.toMap()
    }

    /** Blocking. Null when there is no Stryd CP or no power curve. */
    fun load(ctx: Context, creds: Credentials, p: Plan): Set? {
        val acts = RunStore.acts(ctx).values; val cp = cpNow(acts) ?: return null
        mem[key(p, cp)]?.let { return it }
        val today = LocalDate.now(); val r = readings(acts, today)
        val want = (r.map { LocalDate.parse(it.first) } + today + p.date + p.date.plusDays(LATER)).distinct()
        val k = "cpc_" + Integer.toHexString((want.joinToString() + cp).hashCode())
        val got: Map<String, CpModel.Curve> = PlannerStore.cached(ctx, k, 12 * 3600_000L)?.let { t -> runCatching { JSONObject(t).let { o -> o.keys().asSequence().associateWith { CpModel.Curve.fromJson(o.getJSONObject(it)) } } }.getOrNull() }
            ?: want.chunked(7).fold(emptyMap<String, CpModel.Curve>()) { m, l -> m + curves(IcuHttp.request(creds, "GET", "/athlete/${URLEncoder.encode(creds.athleteId, "UTF-8")}/power-curves?type=Run&curves=" + URLEncoder.encode(l.joinToString(",") { spec(it) }, "UTF-8"))) }
                .also { m -> if (m.isNotEmpty()) PlannerStore.cache(ctx, k, JSONObject().apply { m.forEach { (i, c) -> put(i, c.toJson()) } }.toString()) }
        val now = got[spec(today)] ?: return null; val t = got[spec(p.date)] ?: now; val l = got[spec(p.date.plusDays(LATER))] ?: t
        val model = CpModel.build(r.mapNotNull { (d, c) -> got[spec(LocalDate.parse(d))]?.let { CpModel.Reading(d, c, it) } }, now, cp)
        return Set(p, cp, now, t, l, model).also { mem[key(p, cp)] = it }
    }
}

/** The numbers on the test page, one test length at a time. Pure apart from what it is given. */
class TestCalc(val set: TestData.Set, /** seconds and watts of your last effort at the test's distance, to turn watts into a time */ private val last: Pair<Int, Double>?) {
    class Len(val label: String, val sec: Int)
    /** What the page calls this test: "5K" or "12 min". */
    val raceSec: Int? = set.plan.metres?.let { last?.first }?.takeIf { it in 180..1320 }
    val raceLabel: String? = raceSec?.let { Tests.title(set.plan.name).substringBefore(" time trial") }
    val lens: List<Len> = (listOf(3, 4, 5, 6, 7, 8, 9, 10, 12, 15).map { Len("$it min", it * 60) }.filter { raceSec == null || it.sec < raceSec - 30 } + listOfNotNull(raceSec?.let { Len(raceLabel!!, minOf(it, CpModel.LONGEST)) })).let { l -> if (raceSec == null) l + Len("20 min", 1200) else l }
    /** The length the page opens on. */
    val main: Len = raceSec?.let { lens.last() } ?: set.plan.sec?.let { s -> lens.minByOrNull { Math.abs(it.sec - s) } } ?: lens.first { it.sec == 720 }
    val m get() = set.model!!
    fun best(l: Len): Int = Math.round(set.test.at(l.sec)).toInt()
    private val seen = java.util.concurrent.ConcurrentHashMap<Int, Double>()
    fun gain(l: Len, w: Int): Double = seen.getOrPut(l.sec * 2000 + w) { m.gain(set.test, set.test.with(l.sec, w.toDouble())) }
    /** The least whole watts that add [want] W of CP or more, up to 35 over your best. */
    fun need(l: Len, want: Double): Int? { val b = best(l); return (b..b + 35).firstOrNull { gain(l, it) >= want - 0.02 } }
    fun range(l: Len, w: Int) = m.range(set.test, set.test.with(l.sec, w.toDouble()))
    /** Stryd CP on the test day without a test. */
    val noTest: Double by lazy { m.cp(set.test) }
    val noTestLater: Double by lazy { m.cp(set.later) }
    fun cpAt(l: Len, w: Int) = m.cp(set.test.with(l.sec, w.toDouble()))
    fun cpLater(l: Len, w: Int) = m.cp(set.later.with(l.sec, w.toDouble()))
    /** The watts to hold: the first that adds about 1 W of CP, then 3 and 8 more. Null when 35 W over your best adds less than that. */
    val aim: List<Int>? by lazy { need(main, 1.0)?.let { listOf(it, it + 3, it + 8) } }
    /** Time over the test's distance at [w], from your last one: faster in step with the watts. */
    fun time(w: Int): Double? = if (raceSec == null) null else last?.let { (s, lw) -> s * lw / w }
    enum class Kind { LOWERS, LITTLE, GAINS }
    fun kind(l: Len): Kind { val b = best(l); return if (gain(l, b + 16) <= -0.5) Kind.LOWERS else if (gain(l, b + 16) < 0.5) Kind.LITTLE else Kind.GAINS }
    /** Your best at [l] that is still there on the test day but gone two weeks later. */
    fun leaving(sec: Int): String? = set.test.idAt(sec)?.takeIf { it != set.later.idAt(sec) && set.later.at(sec) < set.test.at(sec) - 0.5 }
}
