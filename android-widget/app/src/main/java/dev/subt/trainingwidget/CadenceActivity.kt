package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Cadence (steps per minute, goal 174+): this workout over time with its work steps shaded, the trend by run type over the last 12 weeks,
 * and cadence against pace. Run values come from intervals.icu's steps (per-foot cadence × 2) and are kept in a small cache, so only new
 * runs are fetched. Every graph: hold and slide to read it; the label stays when you lift your finger and tapping it opens that workout.
 */
class CadenceActivity : Activity() {
    companion object {
        const val EXTRA_ID = "activity_id"
        private const val EXTRA_FROM_WORKOUT = "from_workout"
        private const val WEEKS = 12L
        private const val CACHE = "cadence_trend.json"
        private const val VERSION = 1

        fun open(ctx: Context, activityId: String?) = ctx.startActivity(Intent(ctx, CadenceActivity::class.java)
            .putExtra(EXTRA_ID, activityId).putExtra(EXTRA_FROM_WORKOUT, ctx is WorkoutActivity)
            .apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
    }

    /** One run's cadence point per type. */
    class Run(val id: String, val date: String, val name: String, val pts: Map<Cadence.Type, Cadence.Pt>)

    /** This workout: averages, the cadence line (seconds, spm; null = no cadence), work stretches and step names by time. */
    private class ThisRun(
        val id: String, val name: String, val date: String, val workAvg: Int?, val wuAvg: Int?, val cdAvg: Int?,
        val t: List<Double>, val spm: List<Double?>, val workSpans: List<Pair<Double, Double>>, val steps: List<Triple<Double, Double, String>>,
    )

    private lateinit var col: LinearLayout
    private lateinit var ui: GymUi
    private var actId: String? = null
    private var fromWorkout = false

    private var thisRun: ThisRun? = null
    private var thisMsg: String? = "Loading…"
    private var runs: List<Run> = emptyList()
    private var trendMsg: String? = "Loading…"
    private var trendLoading = false
    private val shownTrend = Cadence.Type.entries.toMutableSet()
    private val shownScatter = mutableSetOf(Cadence.Type.EASY, Cadence.Type.SUBT, Cadence.Type.LONG)

    private var thisBox: LinearLayout? = null
    private var trendBox: LinearLayout? = null
    private var scatterBox: LinearLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        actId = intent?.getStringExtra(EXTRA_ID)?.takeIf { it.isNotEmpty() }
        fromWorkout = intent?.getBooleanExtra(EXTRA_FROM_WORKOUT, false) == true
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col); setContentView(sv)
        render()
        loadThis()
        loadTrend(force = false)
    }

    // ---------------------------------------------------------------- loading

    private fun ftp(): Double? = Prefs.cpOverride(this) ?: Prefs.snapshot(this)?.runFtp

    private fun loadThis() {
        val id = actId
        if (id == null) { thisMsg = null; renderThis(); return }
        val creds = Prefs.credentials(this)
        val app = applicationContext
        val ftp = ftp()
        Thread {
            val r = runCatching {
                val raw = WorkoutDetail.cached(app, id) ?: (creds ?: throw IllegalStateException("Connect intervals.icu in Settings.")).let { c ->
                    IcuApi(c).fetchWorkoutRaw(id).also { WorkoutDetail.save(app, id, it) }
                }
                buildThis(app, raw, ftp)
            }
            runOnUiThread {
                r.onSuccess { thisRun = it; thisMsg = if (it == null) "This workout has no run cadence." else null }
                    .onFailure { thisMsg = "Couldn't load: ${it.message ?: it.javaClass.simpleName}"; DebugLog.error("cadence: workout $id", it) }
                if (!isFinishing) renderThis()
            }
        }.start()
    }

    private fun buildThis(ctx: Context, raw: JSONObject, ftp: Double?): ThisRun? {
        val det = WorkoutDetail.fromRaw(raw, ftp, powerBars = true, overrides = StepMarks.forRaw(ctx, raw))
        if (det.isRide) return null
        val s = raw.optJSONArray("s")
        val time = WorkoutDetail.stream(s, "time"); val cad = WorkoutDetail.stream(s, "cadence")
        val segs = det.steps.map { Cadence.seg(it) }
        val work = Cadence.average(segs.filter { it.role == Cadence.Role.WORK })?.roundToInt()
        val wu = Cadence.average(segs.filter { it.role == Cadence.Role.WARMUP })?.roundToInt()
        val cd = Cadence.average(segs.filter { it.role == Cadence.Role.COOLDOWN })?.roundToInt()
        // the line: at most ~400 points, each the average of its samples (zeros = stopped, left out)
        val n = cad.size
        val stride = maxOf(1, n / 400)
        val ts = ArrayList<Double>(); val vs = ArrayList<Double?>()
        var i = 0
        while (i < n) {
            var sum = 0.0; var c = 0
            for (j in i until minOf(i + stride, n)) { val v = cad[j]?.times(2) ?: continue; if (v >= 60) { sum += v; c++ } }
            ts += time.getOrNull(i) ?: i.toDouble(); vs += if (c == 0) null else sum / c
            i += stride
        }
        fun at(k: Int) = time.getOrNull(k) ?: k.toDouble()
        val shown = det.steps.filter { it.start >= 0 && it.end > it.start }
        val spans = shown.filter { it.isWork }.map { at(it.start) to at(it.end) }
        var workNo = 0
        val names = shown.map { st -> Triple(at(st.start), at(st.end), st.kind.label + (if (st.isWork) " ${++workNo}" else "")) }
        if (vs.none { it != null } && work == null && wu == null && cd == null) return null
        return ThisRun(det.id.ifEmpty { actId.orEmpty() }, det.name, det.date, work, wu, cd, ts, vs, spans, names)
    }

    private fun loadTrend(force: Boolean) {
        if (trendLoading) return
        val creds = Prefs.credentials(this)
        val app = applicationContext
        val ftp = ftp()
        trendLoading = true
        Thread {
            val today = LocalDate.now()
            val start = today.minusWeeks(WEEKS).plusDays(1)
            val cache = readCache(app).toMutableMap()
            // what's already known shows straight away
            val first = cache.values.filter { it.date >= start.toString() }.sortedBy { it.date }
            if (first.isNotEmpty()) runOnUiThread { runs = first; trendMsg = "Updating…"; if (!isFinishing) renderTrend() }
            val r = runCatching {
                if (creds == null) throw IllegalStateException("Connect intervals.icu in Settings.")
                if (force) cache.entries.removeAll { it.value.date >= today.minusDays(2).toString() }
                val api = IcuApi(creds)
                val acts = api.fetchActivitiesRaw(start, today).filter { it.optString("type").contains("Run", ignoreCase = true) }
                val todo = acts.filter { it.optString("id").isNotEmpty() && it.optString("id") !in cache }
                if (todo.isNotEmpty()) {
                    val pool = Executors.newFixedThreadPool(4)
                    try {
                        val fut = todo.map { act -> pool.submit<Run?> { runCatching { runOf(app, api, act, ftp) }.onFailure { DebugLog.error("cadence: run ${act.optString("id")}", it) }.getOrNull() } }
                        fut.forEach { f -> f.get()?.let { cache[it.id] = it } }
                    } finally { pool.shutdown() }
                    writeCache(app, cache.filterValues { it.date >= start.minusWeeks(4).toString() })
                }
                val ids = acts.map { it.optString("id") }.toSet()
                cache.values.filter { it.id in ids && it.date >= start.toString() }.sortedBy { it.date }
            }
            runOnUiThread {
                trendLoading = false
                r.onSuccess { runs = it; trendMsg = null }
                    .onFailure { trendMsg = (if (runs.isNotEmpty()) "Showing saved runs. " else "") + "Couldn't load: ${it.message ?: it.javaClass.simpleName}" }
                if (!isFinishing) renderTrend()
            }
        }.start()
    }

    /** One run's points from its steps (the workout's own cache when it has one, else intervals.icu). */
    private fun runOf(ctx: Context, api: IcuApi, act: JSONObject, ftp: Double?): Run {
        val id = act.optString("id")
        val raw = WorkoutDetail.cached(ctx, id) ?: api.fetchWorkoutRaw(id)
        val det = WorkoutDetail.fromRaw(raw, ftp, powerBars = true, overrides = StepMarks.forRaw(ctx, raw))
        var segs = det.steps.map { Cadence.seg(it) }
        // no steps with cadence: the run as one piece
        if (segs.none { it.spm != null }) segs = listOf(Cadence.Seg(Cadence.Role.OTHER, det.seconds, det.cadence?.let { it * 2 }, det.distance))
        return Run(id, det.date, det.name, Cadence.points(det.name, det.date, det.seconds, segs, race = act.optBoolean("race")))
    }

    // ---------------------------------------------------------------- cache

    private fun cacheFile(ctx: Context) = File(ctx.filesDir, CACHE)

    private fun readCache(ctx: Context): Map<String, Run> = runCatching {
        val f = cacheFile(ctx)
        if (!f.exists()) return@runCatching emptyMap<String, Run>()
        val o = JSONObject(f.readText())
        if (o.optInt("v") != VERSION) return@runCatching emptyMap<String, Run>()
        val arr = o.optJSONArray("runs") ?: JSONArray()
        (0 until arr.length()).mapNotNull { k ->
            val r = arr.optJSONObject(k) ?: return@mapNotNull null
            val p = r.optJSONObject("p") ?: JSONObject()
            val pts = Cadence.Type.entries.mapNotNull { t ->
                p.optJSONObject(t.name)?.let { q ->
                    t to Cadence.Pt(q.optDouble("s"), q.optInt("t"), if (q.has("p") && !q.isNull("p")) q.optDouble("p").takeUnless { it.isNaN() } else null)
                }
            }.filter { !it.second.spm.isNaN() }.toMap()
            Run(r.optString("id"), r.optString("d"), r.optString("n"), pts)
        }.filter { it.id.isNotEmpty() }.associateBy { it.id }
    }.getOrDefault(emptyMap())

    private fun writeCache(ctx: Context, runs: Map<String, Run>) {
        runCatching {
            val arr = JSONArray()
            for (r in runs.values) {
                val p = JSONObject()
                for ((t, pt) in r.pts) p.put(t.name, JSONObject().put("s", pt.spm).put("t", pt.seconds).putOpt("p", pt.pace))
                arr.put(JSONObject().put("id", r.id).put("d", r.date).put("n", r.name).put("p", p))
            }
            cacheFile(ctx).writeText(JSONObject().put("v", VERSION).put("runs", arr).toString())
        }
    }

    // ---------------------------------------------------------------- screen

    private fun spans(vararg parts: Pair<String, Int>): CharSequence {
        val sb = SpannableStringBuilder()
        for ((t, c) in parts) { val s = sb.length; sb.append(t); sb.setSpan(ForegroundColorSpan(c), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        return sb
    }

    private fun dateText(d: String, pattern: String = "EEE d MMM"): String =
        runCatching { LocalDate.parse(d).format(DateTimeFormatter.ofPattern(pattern, Locale.US)) }.getOrDefault(d)

    /** Opens a workout; the one this page was opened from is just gone back to. */
    private fun openWorkout(id: String, name: String) {
        if (fromWorkout && id == actId) finish() else WorkoutActivity.open(this, id, name)
    }

    private fun render() {
        col.removeAllViews()
        ui.header(col, "Cadence", "Steps per minute · goal ${Cadence.GOAL}+", debug = {
            "cadence" to listOf("activity: ${actId ?: "none"}", "runs in trend: ${runs.size}", "this run: ${thisRun?.let { "${it.t.size} points" } ?: thisMsg}")
        })
        val right = android.widget.TextView(this).apply {
            text = "⟳ Refresh"; textSize = 13f; setTextColor(GymColors.LINK); setPadding(0, 0, 0, ui.dp(8))
            setOnClickListener { trendMsg = "Updating…"; renderTrend(); loadTrend(force = true) }
        }
        col.addView(right)
        if (actId != null) thisBox = ui.card(col)
        trendBox = ui.card(col)
        scatterBox = ui.card(col)
        renderThis(); renderTrend()
    }

    private fun chartLp(hDp: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(hDp)).apply { topMargin = ui.dp(8) }

    private fun renderThis() {
        val c = thisBox ?: return
        Scrubber.clearSticky()
        c.removeAllViews()
        ui.label(c, "This workout", "Cadence over the run in steps per minute (intervals.icu keeps it per foot, so it is doubled here). " +
            "Shaded = work steps, dashed = ${Cadence.GOAL}. Green ${Cadence.GOAL}+, amber ${Cadence.AMBER}–${Cadence.GOAL - 1}, red under ${Cadence.AMBER}.")
        val tr = thisRun
        if (tr == null) { thisMsg?.let { ui.text(c, it, 13f, GymColors.DIM, top = 4) }; return }
        ui.text(c, "${tr.name} · ${dateText(tr.date)}", 12.5f, GymColors.DIM, top = 2)
        val parts = ArrayList<Pair<String, Int>>()
        fun add(label: String, v: Int?) {
            if (v == null) return
            if (parts.isNotEmpty()) parts += " · " to GymColors.FAINT
            parts += "$label " to GymColors.DIM; parts += "$v" to Cadence.color(v)
        }
        add("Work", tr.workAvg); add("Warm-up", tr.wuAvg); add("Cool-down", tr.cdAvg)
        if (parts.isNotEmpty()) ui.text(c, spans(*parts.toTypedArray()), 16f, bold = true, top = 4)
        if (tr.spm.any { it != null }) c.addView(RunLine(this, tr) { openWorkout(tr.id, tr.name) }, chartLp(170))
        else ui.text(c, "No cadence stream for this run.", 13f, GymColors.DIM, top = 4)
    }

    private fun renderTrend() {
        Scrubber.clearSticky()
        trendBox?.let { c ->
            c.removeAllViews()
            ui.label(c, "Trend by run type · last $WEEKS weeks", "One point per run. SubT: its work steps. Long: the run without warm-up, cool-down and recoveries. " +
                "Easy: the whole run. FatMax: steps whose power note is %FMP (so an Easy run written in HR mode shows on both lines). " +
                "Walking (under ${Cadence.WALK} spm) and recoveries are left out; time trials and races too.")
            trendMsg?.let { ui.text(c, it, 12.5f, GymColors.FAINT, top = 2) }
            // 12-week average per type, in its line colour
            val avgs = Cadence.Type.entries.mapNotNull { t -> runs.mapNotNull { it.pts[t] }.takeIf { it.isNotEmpty() }?.let { l -> t to l.map { it.spm }.average() } }
            if (avgs.isNotEmpty()) {
                val parts = ArrayList<Pair<String, Int>>()
                for ((t, a) in avgs) { if (parts.isNotEmpty()) parts += "  ·  " to GymColors.FAINT; parts += "${t.label} " to t.color; parts += "${a.roundToInt()}" to Cadence.color(a.roundToInt()) }
                ui.text(c, spans(*parts.toTypedArray()), 13.5f, top = 4)
            }
            if (runs.any { it.pts.isNotEmpty() }) {
                val today = LocalDate.now()
                c.addView(TrendChart(this, runs, shownTrend.toSet(), today.minusWeeks(WEEKS).plusDays(1), today) { r -> openWorkout(r.id, r.name) }, chartLp(190))
            } else if (trendMsg == null) ui.text(c, "No runs with cadence in the last $WEEKS weeks.", 13f, GymColors.DIM, top = 4)
            // chips under the graph, so the scrub label (drawn above the graph) never covers them
            ui.chipRow(c, Cadence.Type.entries.map { t ->
                ui.chip(t.label, t in shownTrend) { if (!shownTrend.remove(t)) shownTrend += t; renderTrend() }.apply { if (t in shownTrend) setTextColor(t.color) }
            })
        }
        scatterBox?.let { c ->
            c.removeAllViews()
            ui.label(c, "Cadence vs pace", "Each dot is one run: SubT = its work steps, Easy = the whole run, Long = the run without warm-up and cool-down. " +
                "Faster to the right. Cadence usually rises with pace; dots under the dashed ${Cadence.GOAL} line at easy pace are where it has most room.")
            val any = runs.any { r -> shownScatter.any { r.pts[it]?.pace != null } } || runs.any { r -> r.pts.values.any { it.pace != null } }
            if (any) c.addView(PaceScatter(this, runs, shownScatter.toSet()) { r -> openWorkout(r.id, r.name) }, chartLp(200))
            else if (trendMsg == null) ui.text(c, "No runs with pace and cadence yet.", 13f, GymColors.DIM, top = 4)
            ui.chipRow(c, listOf(Cadence.Type.EASY, Cadence.Type.SUBT, Cadence.Type.LONG).map { t ->
                ui.chip(if (t == Cadence.Type.SUBT) "SubT work" else t.label, t in shownScatter) { if (!shownScatter.remove(t)) shownScatter += t; renderTrend() }
                    .apply { if (t in shownScatter) setTextColor(t.color) }
            })
        }
    }

    // ---------------------------------------------------------------- graphs

    /** Shared frame: steps per minute up the side (labels every 5 or 10), the dashed goal line. */
    private abstract class Plot(ctx: Context) : View(ctx) {
        val dp = ctx.resources.displayMetrics.density
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10.5f * dp; color = GymColors.FAINT }
        // plot edges (View already has left / top / right / bottom)
        val gl: Float get() = 30 * dp
        val gr: Float get() = width - 6 * dp
        val gt: Float get() = 8 * dp
        val gb: Float get() = height - 18 * dp
        var lo = 160.0; var hi = 185.0

        fun range(vals: List<Double>) {
            val all = vals + Cadence.GOAL.toDouble()
            lo = floor((all.min() - 3) / 5) * 5; hi = ceil((all.max() + 3) / 5) * 5
            if (hi - lo < 10) hi = lo + 10
        }
        fun y(v: Double) = (gb - (gb - gt) * (v - lo) / (hi - lo)).toFloat()

        fun frame(c: Canvas) {
            val step = if (hi - lo > 40) 10 else 5
            var v = ceil(lo / step) * step
            p.style = Paint.Style.STROKE; p.strokeWidth = 1f; p.color = 0x339AA3B2
            t.color = GymColors.FAINT
            while (v <= hi + 0.01) {
                c.drawLine(gl, y(v), gr, y(v), p)
                c.drawText("${v.toInt()}", 2 * dp, y(v) + 3.5f * dp, t)
                v += step
            }
            p.color = 0x993DD68C.toInt(); p.strokeWidth = 1.3f * dp; p.pathEffect = DashPathEffect(floatArrayOf(5 * dp, 4 * dp), 0f)
            c.drawLine(gl, y(Cadence.GOAL.toDouble()), gr, y(Cadence.GOAL.toDouble()), p)
            p.pathEffect = null
        }
    }

    /** This run's cadence over time, work steps shaded. */
    private class RunLine(ctx: Context, val r: ThisRun, val onOpen: () -> Unit) : Plot(ctx) {
        private val t0 = r.t.firstOrNull() ?: 0.0
        private val t1 = (r.t.lastOrNull() ?: 1.0).let { if (it <= t0) t0 + 1 else it }
        init {
            range(r.spm.filterNotNull())
            Scrubber.attach(this, hold = true) { x, _ -> scrub(x) }
        }
        private fun x(s: Double) = (gl + (gr - gl) * (s - t0) / (t1 - t0)).toFloat()

        private fun scrub(xf: Float): Scrubber.Info? {
            if (width <= 0) return null
            var best = -1; var bd = Float.MAX_VALUE
            r.t.forEachIndexed { i, s -> if (r.spm[i] != null) { val dd = abs(x(s) - xf); if (dd < bd) { bd = dd; best = i } } }
            if (best < 0) return null
            val s = r.t[best]; val v = r.spm[best]!!
            val step = r.steps.firstOrNull { s >= it.first && s <= it.second }?.third
            val sv = v.roundToInt()
            return Scrubber.Info(x(s), listOf(Scrubber.Dot(y(v), Cadence.color(sv))),
                listOf(Scrubber.Line(SubtModel.time(s - t0) + (step?.let { " · $it" } ?: "")), Scrubber.Line("$sv spm", Cadence.color(sv))), onOpen)
        }

        override fun onDraw(c: Canvas) {
            if (width <= 0) return
            p.style = Paint.Style.FILL; p.color = 0x224EA1FF
            for ((a, b) in r.workSpans) c.drawRect(x(a), gt, maxOf(x(b), x(a) + 1f), gb, p)
            frame(c)
            val path = Path(); var on = false
            r.t.forEachIndexed { i, s ->
                val v = r.spm[i]
                if (v == null) on = false
                else if (!on) { path.moveTo(x(s), y(v)); on = true } else path.lineTo(x(s), y(v))
            }
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f * dp; p.color = Cadence.COLOR; c.drawPath(path, p)
            // minutes along the bottom
            val mins = (t1 - t0) / 60
            val every = when { mins <= 30 -> 5; mins <= 75 -> 15; mins <= 150 -> 30; else -> 60 }
            var m = 0
            t.color = GymColors.FAINT
            while (m <= mins) {
                val lbl = if (m == 0) "0" else "$m′"
                val xx = x(t0 + m * 60.0) - t.measureText(lbl) / 2
                c.drawText(lbl, xx.coerceIn(gl - 4 * dp, width - t.measureText(lbl)), height - 4 * dp, t)
                m += every
            }
        }
    }

    /** One point per run and type over the weeks, joined in date order. */
    private class TrendChart(ctx: Context, runs: List<Run>, types: Set<Cadence.Type>, val start: LocalDate, val end: LocalDate, val onOpen: (Run) -> Unit) : Plot(ctx) {
        private class P(val run: Run, val type: Cadence.Type, val pt: Cadence.Pt, val day: LocalDate)
        private val pts: List<P> = Cadence.Type.entries.filter { it in types }.flatMap { ty ->
            runs.mapNotNull { r -> r.pts[ty]?.let { pt -> runCatching { LocalDate.parse(r.date) }.getOrNull()?.let { P(r, ty, pt, it) } } }.sortedBy { it.day }
        }
        private val span = (end.toEpochDay() - start.toEpochDay()).coerceAtLeast(1).toDouble()
        init {
            range(runs.flatMap { it.pts.values.map { p -> p.spm } }.ifEmpty { listOf(Cadence.GOAL.toDouble()) })
            Scrubber.attach(this, hold = true) { x, y -> scrub(x, y) }
        }
        private fun x(d: LocalDate) = (gl + (gr - gl) * (d.toEpochDay() - start.toEpochDay()) / span).toFloat()

        private fun scrub(xf: Float, yf: Float): Scrubber.Info? {
            if (width <= 0 || pts.isEmpty()) return null
            val q = pts.minByOrNull { val dx = x(it.day) - xf; val dy = (y(it.pt.spm) - yf) * 0.35f; dx * dx + dy * dy } ?: return null
            val v = q.pt.spm.roundToInt()
            return Scrubber.Info(x(q.day), listOf(Scrubber.Dot(y(q.pt.spm), q.type.color)), listOf(
                Scrubber.Line("${q.day.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.US))} · ${q.type.label}"),
                Scrubber.Line(q.run.name, GymColors.DIM),
                Scrubber.Line("$v spm", Cadence.color(v)),
            ), open = { onOpen(q.run) })
        }

        override fun onDraw(c: Canvas) {
            if (width <= 0) return
            frame(c)
            for (ty in Cadence.Type.entries) {
                val l = pts.filter { it.type == ty }
                if (l.isEmpty()) continue
                val path = Path()
                l.forEachIndexed { i, q -> if (i == 0) path.moveTo(x(q.day), y(q.pt.spm)) else path.lineTo(x(q.day), y(q.pt.spm)) }
                p.style = Paint.Style.STROKE; p.strokeWidth = 1.8f * dp; p.color = ty.color; c.drawPath(path, p)
                p.style = Paint.Style.FILL
                for (q in l) { p.color = 0xFF1A1E27.toInt(); c.drawCircle(x(q.day), y(q.pt.spm), 3.6f * dp, p); p.color = ty.color; c.drawCircle(x(q.day), y(q.pt.spm), 2.5f * dp, p) }
            }
            // a date every two weeks, newest at the right
            t.color = GymColors.FAINT
            var d = end
            val f = DateTimeFormatter.ofPattern("d MMM", Locale.US)
            while (!d.isBefore(start)) {
                val lbl = d.format(f); val tw = t.measureText(lbl)
                c.drawText(lbl, (x(d) - tw / 2).coerceIn(gl - 4 * dp, width - tw), height - 4 * dp, t)
                d = d.minusWeeks(2)
            }
        }
    }

    /** Steps per minute against pace (min/mi), faster to the right. */
    private class PaceScatter(ctx: Context, runs: List<Run>, types: Set<Cadence.Type>, val onOpen: (Run) -> Unit) : Plot(ctx) {
        private class P(val run: Run, val type: Cadence.Type, val spm: Double, val pace: Double)
        private val pts: List<P> = runs.flatMap { r ->
            r.pts.filter { (ty, pt) -> ty in types && pt.pace != null && pt.pace in 4.0..16.0 }.map { (ty, pt) -> P(r, ty, pt.spm, pt.pace!!) }
        }
        private var fast = 7.0; private var slow = 11.0
        init {
            range(pts.map { it.spm }.ifEmpty { listOf(Cadence.GOAL.toDouble()) })
            if (pts.isNotEmpty()) {
                fast = floor(pts.minOf { it.pace } * 2 - 0.5) / 2; slow = ceil(pts.maxOf { it.pace } * 2 + 0.5) / 2
            }
            if (slow - fast < 1) slow = fast + 1
            Scrubber.attach(this, hold = true) { x, y -> scrub(x, y) }
        }
        /** Slower paces to the left. */
        private fun x(pace: Double) = (gl + 4 * dp + (gr - gl - 8 * dp) * (slow - pace) / (slow - fast)).toFloat()

        private fun scrub(xf: Float, yf: Float): Scrubber.Info? {
            if (width <= 0 || pts.isEmpty()) return null
            val q = pts.minByOrNull { val dx = x(it.pace) - xf; val dy = y(it.spm) - yf; dx * dx + dy * dy } ?: return null
            val v = q.spm.roundToInt()
            val day = runCatching { LocalDate.parse(q.run.date).format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.US)) }.getOrDefault(q.run.date)
            return Scrubber.Info(x(q.pace), listOf(Scrubber.Dot(y(q.spm), q.type.color)), listOf(
                Scrubber.Line("$day · ${if (q.type == Cadence.Type.SUBT) "SubT work" else q.type.label}"),
                Scrubber.Line(q.run.name, GymColors.DIM),
                Scrubber.Line("${Cadence.paceText(q.pace)} /mi (${Cadence.paceText(q.pace / 1.609344)} /km) · $v spm", q.type.color),
            ), open = { onOpen(q.run) })
        }

        override fun onDraw(c: Canvas) {
            if (width <= 0) return
            frame(c)
            p.style = Paint.Style.FILL
            for (q in pts) {
                p.color = 0xFF1A1E27.toInt(); c.drawCircle(x(q.pace), y(q.spm), 3.8f * dp, p)
                p.color = q.type.color; c.drawCircle(x(q.pace), y(q.spm), 2.8f * dp, p)
            }
            // pace along the bottom (min/mi)
            t.color = GymColors.FAINT
            val every = if (slow - fast <= 3) 0.5 else 1.0
            var v = ceil(fast / every) * every
            while (v <= slow + 1e-6) {
                val lbl = Cadence.paceText(v); val tw = t.measureText(lbl)
                c.drawText(lbl, (x(v) - tw / 2).coerceIn(gl - 4 * dp, width - tw), height - 4 * dp, t)
                v += every
            }
            val u = "/mi"; c.drawText(u, 2 * dp, height - 4 * dp, t)
        }
    }
}
