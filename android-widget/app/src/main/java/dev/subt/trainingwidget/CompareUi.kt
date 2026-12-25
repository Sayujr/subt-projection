package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** The "vs last time" card, and the table and chart of the Compare screen. */
object CompareUi {
    /** This session and the other one, in the chart and the tables. */
    const val NOW = 0xFF4EA1FF.toInt()
    const val THEN = 0xFFFFC53D.toInt()

    // ---------------------------------------------------------------- vs last time

    /** SubT analysis: the latest session next to the last one with the same reps, from the reps the app already has. Tap = the Compare screen. */
    fun vsLastCard(a: Activity, col: LinearLayout, reps: List<SubtRep>) {
        val all = Compare.sessions(reps)
        val now = all.lastOrNull() ?: return
        val then = Compare.lastSameSession(all)
        val ui = GymUi(a)
        val c = ui.card(col)
        if (then == null) {
            ui.label(c, "Vs last time")
            ui.text(c, "No earlier session with the same reps yet", 14f, GymColors.DIM, top = 4)
            return
        }
        ui.text(c, "Vs last time · ${then.name}, ${Compare.dayText(then.date, now.date)}".uppercase(), 11f, GymColors.GOOD).letterSpacing = 0.08f
        val h = Compare.headline(Compare.average(now.reps) { it.watts }, Compare.average(then.reps) { it.watts }, Compare.average(now.reps) { it.hr }, Compare.average(then.reps) { it.hr })
        ui.text(c, h.text, 18f, if (h.good) GymColors.GOOD else GymColors.TEXT, bold = true, top = 4)
        val temp = ui.text(c, "Temperature…", 13f, GymColors.DIM, top = 3)
        val w = listOf(0.5f, 1f, 1f, 1f, 1f, 1f)
        cells(a, c, listOf("#", "W", "THEN", "HR", "THEN", "DIFF").map { it to GymColors.FAINT }, w, 11f, 8)
        for (i in 0 until maxOf(now.reps.size, then.reps.size)) {
            val x = now.reps.getOrNull(i); val y = then.reps.getOrNull(i)
            val good = Compare.hrGood(x?.watts, y?.watts, x?.hr, y?.hr)
            fun n(v: Double?) = v?.roundToInt()?.toString() ?: "–"
            val diff = if (x?.hr == null || y?.hr == null) "–" else Compare.signed(x.hr.roundToInt() - y.hr.roundToInt())
            cells(a, c, listOf("${i + 1}" to GymColors.FAINT, n(x?.watts) to GymColors.TEXT, n(y?.watts) to GymColors.DIM, n(x?.hr) to GymColors.TEXT, n(y?.hr) to GymColors.DIM,
                diff to (if (good) GymColors.GOOD else GymColors.DIM)), w, 14f, 5)
        }
        ui.text(c, "Compare the curves ›", 13f, GymColors.LINK, top = 8)
        c.setOnClickListener { CompareActivity.open(a, now.id, then.id) }
        // temperatures: read off the screen's thread, from the phone first
        val app = a.applicationContext
        Thread {
            val pair = runCatching {
                CompareData.refreshForCard(app, listOf(now.id, then.id))
                val l = CompareData.listing(app)
                Compare.tempPair(CompareData.temps(app, now.id, l?.find(now.id)), CompareData.temps(app, then.id, l?.find(then.id)))
            }.getOrDefault(Compare.TempPair(null, null, false))
            a.runOnUiThread {
                val t = listOfNotNull(Compare.tempLine(pair), Compare.tempNote(pair)).joinToString("\n")
                temp.text = t
                if (t.isEmpty()) temp.visibility = View.GONE
            }
        }.start()
    }

    // ---------------------------------------------------------------- tables

    /** A row of cells: the first on the left, the others on the right. */
    fun cells(a: Activity, parent: LinearLayout, items: List<Pair<CharSequence, Int>>, weights: List<Float>, sp: Float, padDp: Int, bold: Set<Int> = emptySet()) {
        val d = a.resources.displayMetrics.density
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, (padDp * d).roundToInt(), 0, (5 * d).roundToInt()) }
        items.forEachIndexed { i, (t, color) ->
            r.addView(TextView(a).apply {
                text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color); gravity = if (i == 0) Gravity.START else Gravity.END
                if (i in bold) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weights[i]))
        }
        parent.addView(r)
    }

    /** Title with the two dates in their curve colours, then one line per [rows] entry. */
    fun table(a: Activity, parent: LinearLayout, title: String, dayNow: String, dayThen: String, rows: List<Compare.Row>, change: String = "change", weights: List<Float> = listOf(1.25f, 1.15f, 1.15f, 0.6f)) {
        cells(a, parent, listOf(title to GymColors.TEXT, dayNow to NOW, dayThen to THEN, change to GymColors.FAINT), weights, 13f, 0, setOf(0, 1, 2))
        for (r in rows) cells(a, parent, listOf(r.name to GymColors.DIM, r.now to GymColors.TEXT, r.then to GymColors.TEXT, r.change to (if (r.good) GymColors.GOOD else GymColors.DIM)), weights, 13f, 6, setOf(1))
    }

    /** One line of the picker: a dot (filled = on screen now), the session, its temperature. */
    fun pickRow(a: Activity, parent: LinearLayout, name: String, day: String, right: String, color: Int?, onTap: (() -> Unit)?) {
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).roundToInt()
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, dp(8)); if (onTap != null) setOnClickListener { onTap() } }
        r.addView(TextView(a).apply { text = if (color != null) "●" else "○"; textSize = 14f; setTextColor(color ?: GymColors.FAINT); setPadding(0, 0, dp(10), 0) })
        r.addView(TextView(a).apply { text = name; textSize = 14f; setTextColor(if (color != null) GymColors.TEXT else GymColors.DIM); maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(a).apply { text = " · $day"; textSize = 14f; setTextColor(if (color != null) GymColors.TEXT else GymColors.DIM); maxLines = 1 })
        r.addView(TextView(a).apply { text = right; textSize = 12f; setTextColor(GymColors.DIM); gravity = Gravity.END; minWidth = dp(84); maxLines = 1 })
        parent.addView(r)
    }

    // ---------------------------------------------------------------- chart

    /** What the chart draws. [slots] empty = by time from the start. [band]: shade heart rate 155–172 over the reps. */
    class Spec(
        val now: List<Compare.Pt>, val then: List<Compare.Pt>, val slots: List<Compare.Slot>, val length: Double, val step: Double,
        val metric: CompareData.Metric, val ride: Boolean, val band: Boolean, val dayNow: String, val dayThen: String,
    )

    private fun line(l: CompareData.Loaded, m: CompareData.Metric, spans: List<Compare.Span>?, slots: List<Compare.Slot>, step: Double): List<Compare.Pt> {
        val v = l.curves[m].orEmpty()
        return if (v.none { it != null }) emptyList() else if (spans != null) Compare.repLine(l.t, v, spans, slots, step) else Compare.timeLine(l.t, v, step)
    }

    /** Both curves of [m]: rep by rep when both sessions have reps, else by time from the start. */
    fun spec(a: CompareData.Loaded, b: CompareData.Loaded, m: CompareData.Metric, dayNow: String, dayThen: String): Spec {
        val sa = a.spans; val sb = b.spans
        val byRep = sa != null && sb != null
        val slots = if (sa != null && sb != null) Compare.slots(sa, sb) else emptyList()
        fun len(l: CompareData.Loaded) = if (l.t.isEmpty()) 0.0 else l.t.last() - l.t.first() + 1
        val length = (slots.lastOrNull()?.let { it.x0 + it.len } ?: maxOf(len(a), len(b))).coerceAtLeast(60.0)
        val step = maxOf(3.0, ceil(length / 320))
        val subt = a.cand?.kind == Compare.Kind.SUBT || b.cand?.kind == Compare.Kind.SUBT
        return Spec(line(a, m, if (byRep) sa else null, slots, step), line(b, m, if (byRep) sb else null, slots, step), slots, length, step,
            m, a.ride, byRep && subt && m == CompareData.Metric.HR && !a.ride, dayNow, dayThen)
    }

    fun unit(m: CompareData.Metric, ride: Boolean): String = when (m) {
        CompareData.Metric.HR -> "bpm"; CompareData.Metric.POWER -> "W"; CompareData.Metric.PACE -> if (ride) "mph" else "/mi"; CompareData.Metric.CADENCE -> if (ride) "rpm" else "spm"
    }

    fun valueText(v: Double?, m: CompareData.Metric, ride: Boolean): String = when {
        v == null -> "–"
        m == CompareData.Metric.PACE && ride -> Fmt.speed(v / Fmt.MPH_PER_KMH)
        m == CompareData.Metric.PACE -> Fmt.pace(v / 60 / Fmt.KM_PER_MI)
        else -> "${v.roundToInt()} ${unit(m, ride)}"
    }

    /** Both curves. Hold and slide to read both; the label stays, and tapping it opens the workout whose curve is nearest your finger ("›" marks it). */
    class Chart(ctx: Context, val s: Spec, val onOpen: (first: Boolean) -> Unit) : View(ctx) {
        private val dp = ctx.resources.displayMetrics.density
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10.5f * dp; color = GymColors.FAINT }
        private val gl get() = 34 * dp
        private val gr get() = width - 6 * dp
        private val gt get() = 8 * dp
        private val gb get() = height - 18 * dp
        private val down = s.metric == CompareData.Metric.PACE && !s.ride   // faster (fewer seconds) at the top
        private var lo = 0.0
        private var hi = 1.0
        private var tick = 10.0

        init {
            val all = (s.now + s.then).mapNotNull { it.v }.sorted()
            if (all.isNotEmpty()) {
                // a stop or a spike doesn't squash the curves: 1 % at each end may run off the graph
                lo = all[(all.size * 0.01).toInt()]; hi = all[(all.size * 0.99).toInt().coerceAtMost(all.lastIndex)]
            }
            if (s.band) { lo = minOf(lo, 150.0); hi = maxOf(hi, 174.0) }
            tick = (if (down) listOf(10.0, 15.0, 30.0, 60.0, 120.0, 300.0) else listOf(2.0, 5.0, 10.0, 20.0, 50.0, 100.0, 200.0)).let { l -> l.firstOrNull { (hi - lo) / it <= 5 } ?: l.last() }
            val pad = maxOf((hi - lo) * 0.05, 1.0); lo -= pad; hi += pad
            Scrubber.attach(this, hold = true) { x, y -> scrub(x, y) }
        }

        private fun x(v: Double) = (gl + (gr - gl) * v / s.length).toFloat()
        private fun y(v: Double): Float { val f = ((v - lo) / (hi - lo)).toFloat(); return if (down) gt + (gb - gt) * f else gb - (gb - gt) * f }

        fun scrub(xf: Float, yf: Float): Scrubber.Info? {
            if (width <= 0) return null
            val at = ((xf - gl) / (gr - gl) * s.length).coerceIn(0.0, s.length)
            val a = Compare.valueAt(s.now, at, s.step * 2); val b = Compare.valueAt(s.then, at, s.step * 2)
            if (a == null && b == null) return null
            val first = b == null || (a != null && abs(y(a) - yf) <= abs(y(b) - yf))
            fun yc(v: Double) = y(v).coerceIn(gt, gb)
            return Scrubber.Info(x(at), listOfNotNull(a?.let { Scrubber.Dot(yc(it), NOW) }, b?.let { Scrubber.Dot(yc(it), THEN) }), listOf(
                Scrubber.Line(Compare.placeText(s.slots, at)),
                Scrubber.Line("${valueText(a, s.metric, s.ride)} · ${s.dayNow}${if (first) " ›" else ""}", NOW),
                Scrubber.Line("${valueText(b, s.metric, s.ride)} · ${s.dayThen}${if (first) "" else " ›"}", THEN),
            ), open = { onOpen(first) })
        }

        override fun onDraw(c: Canvas) {
            if (width <= 0) return
            if (s.band) {
                p.style = Paint.Style.FILL; p.color = 0x333DD68C
                for (k in s.slots) c.drawRect(x(k.x0), y(172.0), x(k.x0 + k.work), y(155.0), p)
            }
            p.style = Paint.Style.STROKE; p.strokeWidth = 1f; p.color = 0x339AA3B2
            t.color = GymColors.FAINT
            fun grid(v: Double) {
                c.drawLine(gl, y(v), gr, y(v), p)
                c.drawText(if (down) Fmt.clock(v) else "${v.roundToInt()}", 2 * dp, y(v) + 3.5f * dp, t)
            }
            if (s.band) { grid(155.0); grid(172.0) }
            var v = ceil(lo / tick) * tick
            while (v <= hi) { if (!s.band || (abs(v - 155) >= 6 && abs(v - 172) >= 6)) grid(v); v += tick }
            c.save(); c.clipRect(gl, gt - 2 * dp, gr, gb)
            draw(c, s.then, THEN); draw(c, s.now, NOW)
            c.restore()
            if (s.slots.isNotEmpty()) {
                // rep numbers under their work; every second or third one when they are close together
                val need = t.measureText("00") + 6 * dp
                val every = s.slots.minOf { x(it.x0 + it.len) - x(it.x0) }.let { w -> maxOf(1, ceil(need / maxOf(w, 1f)).toInt()) }
                for (k in s.slots) if ((k.no - 1) % every == 0) c.drawText("${k.no}", x(k.x0 + k.work / 2) - t.measureText("${k.no}") / 2, height - 4 * dp, t)
                c.drawText("Rep", 2 * dp, height - 4 * dp, t)
            } else {
                val mins = s.length / 60
                val step = when { mins <= 30 -> 5; mins <= 75 -> 15; mins <= 150 -> 30; else -> 60 }
                for (m in 0..floor(mins).toInt() step step) {
                    val lbl = if (m == 0) "0" else "$m′"
                    c.drawText(lbl, (x(m * 60.0) - t.measureText(lbl) / 2).coerceIn(gl - 4 * dp, width - t.measureText(lbl)), height - 4 * dp, t)
                }
            }
        }

        private fun draw(c: Canvas, l: List<Compare.Pt>, color: Int) {
            val path = Path(); var on = false; var last = 0.0
            for (q in l) {
                val v = q.v
                if (v == null) { on = false; continue }
                // a recovery shorter than the other session's leaves a gap, never a line across it
                if (!on || q.x - last > s.step * 2.5) path.moveTo(x(q.x), y(v)) else path.lineTo(x(q.x), y(v))
                on = true; last = q.x
            }
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.8f * dp; p.strokeJoin = Paint.Join.ROUND; p.color = color
            c.drawPath(path, p)
        }
    }
}
