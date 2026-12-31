package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Year-by-year numbers. Shown from the last read, kept on this phone; the first time the page reads them itself. A read takes the daily wellness
 * (Fitness / Fatigue / load) year by year from intervals.icu, recomputes the same aggregates and caches them in the app's files.
 */
object YearsData {
    data class Year(val year: Int, val days: Int, val avgLoad: Double, val totalLoad: Int, val avgCtl: Double, val peakCtl: Double, val avgAtl: Double, val avgForm: Double, val endCtl: Double)
    data class Month(val month: String, val avgLoad: Double, val avgCtl: Double, val avgForm: Double)
    /** [updated]: the day a refresh from intervals.icu was cached; null when not known. */
    data class Data(val first: String, val years: List<Year>, val months: List<Month>, val updated: String? = null, val fetched: String? = null,
        /** Whether avgForm is intervals.icu's percentage form (older reads are in points). */
        val formPercent: Boolean = false) {
        fun monthsOf(y: Int) = months.filter { it.month.startsWith("$y-") }
    }
    /** One day of wellness: [load] is intervals.icu's daily training load (ctlLoad). */
    data class Row(val id: String, val ctl: Double, val atl: Double, val load: Double)

    fun parse(text: String): Data {
        val o = JSONObject(text)
        val ys = o.getJSONArray("years"); val ms = o.optJSONArray("months")
        return Data(o.optString("first"),
            (0 until ys.length()).map { ys.getJSONObject(it) }.map { Year(it.getInt("year"), it.optInt("days"), it.optDouble("avgLoad"), it.optInt("totalLoad"), it.optDouble("avgCtl"), it.optDouble("peakCtl"), it.optDouble("avgAtl"), it.optDouble("avgForm"), it.optDouble("endCtl")) },
            if (ms == null) emptyList() else (0 until ms.length()).map { ms.getJSONObject(it) }.map { Month(it.getString("month"), it.optDouble("avgLoad"), it.optDouble("avgCtl"), it.optDouble("avgForm")) },
            o.optString("updated").ifBlank { null }, o.optString("fetched").ifBlank { null }, o.optBoolean("formPercent", false))
    }

    private fun r1(v: Double) = Math.round(v * 10) / 10.0

    /** The page's numbers from daily rows: per year and per month (form = Fitness − Fatigue). */
    fun aggregate(rows: List<Row>, first: String = rows.minByOrNull { it.id }?.id ?: "", pct: Boolean = FormCalc.percent): Data {
        val sorted = rows.sortedBy { it.id }
        val years = sorted.groupBy { it.id.take(4) }.toSortedMap().map { (y, l) ->
            Year(y.toInt(), l.size, r1(l.sumOf { it.load } / l.size), l.sumOf { it.load }.roundToInt(), r1(l.sumOf { it.ctl } / l.size), r1(l.maxOf { it.ctl }),
                r1(l.sumOf { it.atl } / l.size), r1(l.sumOf { FormCalc.of(it.ctl, it.atl, pct) } / l.size), r1(l.last().ctl))
        }
        val months = sorted.groupBy { it.id.take(7) }.toSortedMap().map { (m, l) ->
            Month(m, r1(l.sumOf { it.load } / l.size), r1(l.sumOf { it.ctl } / l.size), r1(l.sumOf { FormCalc.of(it.ctl, it.atl, pct) } / l.size))
        }
        return Data(first, years, months, formPercent = pct)
    }

    fun toJson(d: Data, updated: String): JSONObject = JSONObject().put("source", "intervals.icu wellness").put("updated", updated).put("first", d.first).put("formPercent", d.formPercent)
        .put("years", JSONArray().apply { d.years.forEach { put(JSONObject().put("year", it.year).put("days", it.days).put("avgLoad", it.avgLoad).put("totalLoad", it.totalLoad).put("avgCtl", it.avgCtl).put("peakCtl", it.peakCtl).put("avgAtl", it.avgAtl).put("avgForm", it.avgForm).put("endCtl", it.endCtl)) } })
        .put("months", JSONArray().apply { d.months.forEach { put(JSONObject().put("month", it.month).put("avgLoad", it.avgLoad).put("avgCtl", it.avgCtl).put("avgForm", it.avgForm)) } })

    private fun cacheFile(ctx: Context) = File(ctx.filesDir, "years_cache.json")

    /** The last read; null before the first. */
    fun load(ctx: Context): Data? = runCatching { cacheFile(ctx).takeIf { it.exists() }?.let { parse(it.readText()) } }.getOrNull()

    /** Re-reads wellness for every year (one request per year), recomputes and caches. Throws when nothing could be read. */
    fun refresh(ctx: Context, today: LocalDate = LocalDate.now()): Data {
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        val api = IcuApi(creds)
        val rows = ArrayList<Row>()
        // back from this year until two years in a row have nothing (at most 25)
        var empty = 0
        for (y in today.year downTo today.year - 25) {
            val l = runCatching { api.fetchWellnessYear(y, today) }.recoverCatching { if (it is AuthException) throw it else api.fetchWellnessYear(y, today) }.getOrThrow()
            rows += l
            empty = if (l.isEmpty()) empty + 1 else 0
            if (empty == 2) break
        }
        if (rows.isEmpty()) throw java.io.IOException("intervals.icu returned no wellness data")
        val d = aggregate(rows)
        cacheFile(ctx).writeText(toJson(d, today.toString()).toString())
        return d
    }

    /** intervals.icu recalculates Fitness after load changes: refresh after [seconds] on a background thread. */
    fun refreshLater(ctx: Context, seconds: Long) {
        val app = ctx.applicationContext
        Thread { runCatching { Thread.sleep(seconds * 1000); refresh(app) } }.start()
    }
}

class YearsActivity : Activity() {
    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, YearsActivity::class.java).apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
    }

    private lateinit var col: LinearLayout
    private lateinit var ui: GymUi
    private val open = HashSet<Int>()
    private var busy = false
    private var status: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col)
        setContentView(sv)
        render()
    }

    private fun n0(v: Double) = v.roundToInt().toString()
    private fun signed(v: Double, pct: Boolean) = FormCalc.fmt(v, pct)

    private fun refresh() {
        if (busy) return
        busy = true; status = "Reading wellness year by year…"; render()
        val app = applicationContext
        Thread {
            val err = runCatching { YearsData.refresh(app) }.exceptionOrNull()
            runOnUiThread { busy = false; status = err?.let { "Couldn't refresh: ${ErrText.shown("YearsActivity", it)}" }; if (!isFinishing) render() }
        }.start()
    }

    private fun render() {
        col.removeAllViews()
        val data = YearsData.load(this)
        // the bundled / cached numbers were made in the other Form unit: read the wellness again
        if (data != null && data.formPercent != FormCalc.percent && !busy && Prefs.credentials(this) != null) col.post { refresh() }
        ui.header(col, "Years", "Training load and fitness, year by year")
        if (data == null || data.years.isEmpty()) {
            // the first time: read them now
            val c = ui.card(col)
            val can = Prefs.credentials(this) != null
            if (can && !busy && status == null) { refresh(); return }
            ui.text(c, status ?: "Connect intervals.icu first (Settings).", 14f, GymColors.DIM)
            if (can && !busy) ui.button(c, "Try again") { refresh() }
            return
        }
        val chart = ui.card(col)
        ui.label(chart, "Average fitness by year", "Average Fitness (CTL) over each year's days. The green column is the year with the highest average.")
        ui.addView(chart, YearBars(this, data.years.filter { it.days >= 30 }.map { it.year.toString() to it.avgCtl }), h = ui.dp(130), top = 8)
        val scale = data.years.maxOf { maxOf(it.peakCtl, it.avgCtl) }.coerceAtLeast(1.0)
        val c = ui.card(col)
        ui.label(c, "Each year", "Bar: average fitness. Tick: peak fitness. Dot: average form (grey zone −10 to +5 is grey; fresher is blue, more tired is green, amber or red as elsewhere in the app). Tap a year for its months.")
        for (y in data.years.sortedByDescending { it.year }) {
            val z = FormZone.of(y.avgForm)
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(8), 0, ui.dp(2)) }
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            r.addView(TextView(this).apply { text = "${y.year}"; textSize = 14f; setTextColor(GymColors.TEXT) }, LinearLayout.LayoutParams(ui.dp(46), ViewGroup.LayoutParams.WRAP_CONTENT))
            r.addView(YearBar(this, y.avgCtl, y.peakCtl, scale), LinearLayout.LayoutParams(0, ui.dp(18), 1f))
            r.addView(TextView(this).apply { text = "${n0(y.avgCtl)} · pk ${n0(y.peakCtl)}"; textSize = 12f; setTextColor(GymColors.DIM); gravity = Gravity.END }, LinearLayout.LayoutParams(ui.dp(80), ViewGroup.LayoutParams.WRAP_CONTENT))
            r.addView(Dot(this, z.color), LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)).apply { marginStart = ui.dp(6) })
            box.addView(r)
            box.addView(TextView(this).apply { text = "avg load ${n0(y.avgLoad)}/day · total ${y.totalLoad} · form ${signed(y.avgForm, data.formPercent)} · ${y.days} days"; textSize = 11.5f; setTextColor(GymColors.FAINT); setPadding(ui.dp(46), ui.dp(2), 0, 0) })
            if (y.year in open) months(box, data, y.year)
            box.setOnClickListener { if (!open.add(y.year)) open.remove(y.year); render() }
            c.addView(box)
        }
        val act = ui.card(col)
        ui.button(act, if (busy) "Refreshing…" else "Refresh from intervals.icu", enabled = !busy && Prefs.credentials(this) != null) { refresh() }
        status?.let { ui.text(act, it, 12.5f, GymColors.DIM, top = 6) }
        ui.text(act, data.updated?.let { "Updated ${fmtDate(it)}" } ?: "From intervals.icu", 11.5f, GymColors.FAINT, top = 6)
        ui.text(act, "After changing loads, intervals.icu needs a minute to recalculate Fitness: refresh then.", 11.5f, GymColors.FAINT, top = 2)
    }

    private fun fmtDate(s: String) = runCatching { LocalDate.parse(s).format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault())) }.getOrDefault(s)

    private fun months(parent: LinearLayout, data: YearsData.Data, year: Int) {
        val ms = data.monthsOf(year)
        if (ms.isEmpty()) { ui.text(parent, "No monthly data.", 12.5f, GymColors.FAINT, top = 6); return }
        val maxV = ms.maxOf { it.avgCtl }.coerceAtLeast(1.0)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(8), 0, 0) }
        for (m in ms) {
            val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            cell.addView(MiniBar(this, m.avgCtl, maxV, FormZone.of(m.avgForm).color), LinearLayout.LayoutParams(ui.dp(14), ui.dp(54)))
            cell.addView(TextView(this).apply { text = n0(m.avgCtl); textSize = 9.5f; setTextColor(GymColors.TEXT); gravity = Gravity.CENTER })
            cell.addView(TextView(this).apply { text = java.time.Month.of(m.month.substring(5, 7).toInt()).getDisplayName(java.time.format.TextStyle.NARROW, Locale.getDefault()); textSize = 9.5f; setTextColor(GymColors.DIM); gravity = Gravity.CENTER })
            cell.addView(TextView(this).apply { text = n0(m.avgLoad); textSize = 9.5f; setTextColor(GymColors.DIM); gravity = Gravity.CENTER })
            cell.addView(TextView(this).apply { text = signed(m.avgForm, data.formPercent); textSize = 9.5f; setTextColor(FormZone.of(m.avgForm).color); gravity = Gravity.CENTER })
            row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        parent.addView(row)
        ui.text(parent, "Bars and top number: average fitness. Then month, average load, average form.", 10.5f, GymColors.FAINT, top = 4)
    }
}

private class YearBar(ctx: Context, private val avg: Double, private val peak: Double, private val scale: Double) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        p.color = GymColors.TRACK; c.drawRect(0f, h * 0.25f, w, h * 0.75f, p)
        p.color = GymColors.LINK; c.drawRect(0f, h * 0.25f, (w * (avg / scale)).toFloat(), h * 0.75f, p)
        p.color = GymColors.TEXT; val x = (w * (peak / scale)).toFloat().coerceAtMost(w - 2f * d)
        c.drawRect(x, 0f, x + 2f * d, h, p)
    }
}

private class Dot(ctx: Context, private val color: Int) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) { p.color = color; c.drawCircle(width / 2f, height / 2f, minOf(width, height) / 2f - 2f, p) }
}

private class MiniBar(ctx: Context, private val v: Double, private val max: Double, private val color: Int) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val h = (height * (v / max)).toFloat().coerceAtLeast(1f)
        p.color = color; c.drawRect(0f, height - h, width.toFloat(), height.toFloat(), p)
    }
}

/** Simple column chart: one column per label, value on top. */
private class YearBars(ctx: Context, private val bars: List<Pair<String, Double>>) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    init { Scrubber.attach(this, hold = true) { x, _ -> scrub(x) } }

    /** Hold and slide: the year and its average fitness. */
    private fun scrub(x: Float): Scrubber.Info? {
        if (bars.isEmpty() || width <= 0) return null
        val slot = width.toFloat() / bars.size
        val i = (x / slot).toInt().coerceIn(0, bars.lastIndex)
        val b = bars[i]
        val best = b.second == bars.maxOf { it.second }
        return Scrubber.Info(i * slot + slot / 2, emptyList(),
            listOf(Scrubber.Line(b.first + if (best) " · best" else ""), Scrubber.Line("Average fitness ${b.second.roundToInt()}", if (best) GymColors.GOOD else GymColors.LINK)))
    }
    override fun onDraw(c: Canvas) {
        if (bars.isEmpty()) return
        val maxV = (bars.maxOf { it.second }).coerceAtLeast(1.0)
        val w = width.toFloat(); val h = height.toFloat()
        val label = 14f * d; val top = 16f * d
        val slot = w / bars.size; val bw = slot * 0.62f
        val best = bars.maxOf { it.second }
        for ((i, b) in bars.withIndex()) {
            val bh = ((h - label - top) * (b.second / maxV)).toFloat()
            val x = i * slot + (slot - bw) / 2
            p.color = if (b.second == best) GymColors.GOOD else GymColors.LINK
            c.drawRect(x, h - label - bh, x + bw, h - label, p)
            p.color = GymColors.DIM; p.textSize = 9.5f * d; p.textAlign = Paint.Align.CENTER
            c.drawText(b.second.roundToInt().toString(), x + bw / 2, h - label - bh - 3f * d, p)
            c.drawText("’" + b.first.takeLast(2), x + bw / 2, h - 3f * d, p)
        }
    }
}
