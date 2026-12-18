package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.roundToInt

/** The planned step shape on a calendar tile: one outlined bar per step, its height the target as a share of CP, work steps green. */
class PlanShapeView(ctx: Context, private val plan: List<WorkoutDetail.Plan>, private val ftp: Double?, scrub: Boolean = true) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (30 * d).toInt())

    init { if (scrub) Scrubber.attach(this, hold = true) { x, _ -> scrub(x) } }

    /** Hold and slide: the step under your finger, its length and target. */
    private fun scrub(x: Float): Scrubber.Info? {
        val tot = plan.sumOf { it.seconds.coerceAtLeast(1) }.toFloat()
        if (plan.isEmpty() || tot <= 0 || width <= 0) return null
        var at = 0f
        for ((k, p) in plan.withIndex()) {
            val w = width * p.seconds.coerceAtLeast(1) / tot
            if (x < at + w || k == plan.lastIndex) {
                val same = plan.filter { it.kind == p.kind }
                val name = if (same.size > 1) "${p.kind.label} ${same.indexOf(p) + 1}" else p.kind.label
                val len = if (p.seconds > 0) SubtModel.time(p.seconds.toDouble()) else Fmt.dist(p.distance)
                val lines = mutableListOf(Scrubber.Line("$name · $len"))
                val lo = p.loW; val hi = p.hiW ?: lo
                if (lo != null && hi != null) lines += if (p.hrTarget) Scrubber.Line("♥ ${lo.roundToInt()}–${hi.roundToInt()} bpm", DoneGraphView.HEART_ICON)
                    else Scrubber.Line("⚡ ${lo.roundToInt()}–${hi.roundToInt()} W" + (if (p.hrLo != null && p.hrHi != null) "  ♥ ${p.hrLo.roundToInt()}–${p.hrHi.roundToInt()}" else ""),
                        if (p.kind == WorkoutDetail.Kind.WORK || p.kind == WorkoutDetail.Kind.TEST) GymColors.GOOD else Scrubber.WHITE)
                return Scrubber.Info(at + w / 2, emptyList(), lines)
            }
            at += w
        }
        return null
    }

    override fun onDraw(c: Canvas) {
        val tot = plan.sumOf { it.seconds.coerceAtLeast(1) }.toFloat()
        if (plan.isEmpty() || tot <= 0) {
            line.color = GymColors.GOOD; c.drawRect(1f, 1f, width - 1f, height - 1f, line); return
        }
        val top = plan.mapNotNull { p -> p.hiW ?: p.loW }.maxOrNull()?.takeIf { it > 0 } ?: (ftp ?: 1.0)
        var x = 0f
        for (p in plan) {
            val w = width * p.seconds.coerceAtLeast(1) / tot
            val mid = listOfNotNull(p.loW, p.hiW).average().takeUnless { it.isNaN() }
            val frac = if (p.hrTarget || mid == null) 0.35f else (mid / top).toFloat().coerceIn(0.15f, 1f)
            line.color = when (p.kind) { WorkoutDetail.Kind.WORK, WorkoutDetail.Kind.TEST -> GymColors.GOOD; else -> 0xFF5B6B80.toInt() }
            c.drawRect(x + 1f, height * (1 - frac) + 1f, x + w - 1f, height - 1f, line)
            x += w
        }
    }
}

/**
 * The done-run graph on a calendar tile, with the workout page's own rules (see [StepCurve]): power green inside its target band, amber under,
 * red over, plain where the step has no power target, the band shaded behind it; heart rate in the step's scheme colours (SubT, Easy, Long) with
 * that scheme's dashed lines; work reps outlined (dotted) in the colour of the rep's average. Optional: a mini fit bar per step on top.
 * [dots]: the dot view instead (per work rep, where the average sat in the target and the % of time on or over it).
 */
class DoneGraphView(ctx: Context, private val det: WorkoutDetail.Detail, private val lt1: Double, private val fit: Boolean, private val dots: Boolean) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 8 * resources.displayMetrics.scaledDensity }

    companion object {
        const val GOOD = 0xFF3DD68C.toInt(); const val WARN = 0xFFFFC53D.toInt(); const val BAD = 0xFFFF7A7A.toInt(); const val PLAIN = 0xFF78AAE6.toInt()
        const val POWER_ICON = 0xFFE6FF28.toInt(); const val HEART_ICON = 0xFFF04650.toInt()
        fun zoneColor(z: StepCurve.Zone) = when (z) { StepCurve.Zone.IN -> GOOD; StepCurve.Zone.UNDER -> WARN; StepCurve.Zone.OVER -> BAD; StepCurve.Zone.NONE -> PLAIN }
    }

    private val work = det.steps.filter { it.isWork || it.isTest }
    private val fitH get() = if (fit) 14 * d else 0f

    // a wide tile (the day's only one) gets a taller graph, so the steps and both curves read better
    override fun onMeasure(w: Int, h: Int) {
        val wd = MeasureSpec.getSize(w)
        val base = (if (dots) 64 else 78) * d
        setMeasuredDimension(wd, (maxOf(base, minOf(wd * 0.36f, 150 * d)) + fitH).toInt())
    }

    // what the last draw used, so the scrub reads the same lines
    private var gYP: ((Double) -> Float)? = null
    private var gYH: ((Double) -> Float)? = null
    private val gSm by lazy { StepCurve.smooth(det.watts, 5) }
    private val gHs by lazy { StepCurve.smooth(det.heart, 5) }

    init { Scrubber.attach(this, hold = true) { x, _ -> if (dots) scrubDots(x) else scrub(x) } }

    private fun scrub(x: Float): Scrubber.Info? {
        val n = det.watts.size
        if (n < 3 || width <= 0) return null
        val i = Scrubber.nearest(x, n, 0f, width.toFloat())
        val st = StepCurve.stepAtPoint(det, i)
        val dl = ArrayList<Scrubber.Dot>(); val lines = ArrayList<Scrubber.Line>()
        lines += Scrubber.Line(SubtModel.time((det.t.getOrNull(i) ?: (i * det.stride)).toDouble()) + (st?.let { " · " + StepCurve.stepName(det, it) } ?: ""))
        val (lo, hi) = target(st)
        gSm.getOrNull(i)?.let { v -> val pl = StepCurve.powerLine(v, lo, hi); gYP?.let { y -> dl += Scrubber.Dot(y(v), pl.color) }; lines += pl }
        gHs.getOrNull(i)?.let { v ->
            val hl = StepCurve.hrLine(v, st?.let { StepCurve.scheme(det, it) } ?: StepCurve.HrScheme.EASY, lt1)
            gYH?.let { y -> dl += Scrubber.Dot(y(v), hl.color) }; lines += hl
        }
        return Scrubber.Info(width * i / (n - 1).toFloat(), dl, lines)
    }

    private fun scrubDots(x: Float): Scrubber.Info? {
        if (work.isEmpty() || width <= 0) return null
        val slot = width / work.size.toFloat()
        val k = (x / slot).toInt().coerceIn(0, work.lastIndex)
        val st = work[k]
        val (lo, hi) = target(st)
        val lines = mutableListOf(Scrubber.Line("${StepCurve.stepName(det, st)} · ${SubtModel.time(st.seconds.toDouble())}"))
        st.power.avg?.let { lines += StepCurve.powerLine(it, lo, hi) }
        st.hr.avg?.let { lines += StepCurve.hrLine(it, StepCurve.scheme(det, st), lt1) }
        val onOver = listOfNotNull(st.inT, st.over).sum()
        lines += Scrubber.Line("${(onOver * 100).toInt()}% on or over target", if (onOver >= 0.7) GOOD else BAD)
        return Scrubber.Info(slot * (k + 0.5f), emptyList(), lines)
    }

    private fun stepAt(streamIdx: Int) = det.steps.firstOrNull { streamIdx in it.start..it.end }
    private fun target(st: WorkoutDetail.Step?) = st?.takeIf { !it.hrTarget }?.let { it.loW to it.hiW } ?: (null to null)

    override fun onDraw(c: Canvas) {
        if (dots) { drawDots(c); return }
        val n = det.watts.size
        if (n < 3) return
        fun x(i: Int) = width * i / (n - 1).toFloat()
        fun xs(streamIdx: Int) = x((streamIdx / det.stride.coerceAtLeast(1)).coerceIn(0, n - 1))
        val top = fitH + 2 * d
        val pH = (height - top) * 0.55f
        val hTop = top + pH + 4 * d
        val hH = height - hTop - 2 * d

        if (fit) drawFit(c, ::xs)

        // work reps: dotted outline in the rep's colour
        val dash = DashPathEffect(floatArrayOf(3 * d, 3 * d), 0f)
        for (st in work) {
            val (lo, hi) = target(st)
            p.style = Paint.Style.FILL; p.pathEffect = null; p.color = 0x22FFFFFF
            c.drawRect(xs(st.start), top, xs(st.end), height.toFloat(), p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f * d; p.pathEffect = dash; p.color = zoneColor(StepCurve.zone(st.power.avg, lo, hi))
            c.drawRect(xs(st.start), top, xs(st.end), height - 1f, p)
        }
        p.pathEffect = null

        // power: scale, bands, line
        val sm = StepCurve.smooth(det.watts, 5)
        val vals = sm.filterNotNull().sorted()
        if (vals.isNotEmpty()) {
            val bandMax = det.steps.mapNotNull { target(it).second }.maxOrNull() ?: 0.0
            val pMax = maxOf(vals[(vals.size * 0.98).toInt().coerceAtMost(vals.size - 1)], bandMax) * 1.05
            val pMin = vals[(vals.size * 0.05).toInt()] * 0.85
            fun yP(v: Double) = top + pH * (1 - ((v.coerceIn(pMin, pMax) - pMin) / (pMax - pMin)).toFloat())
            gYP = ::yP
            for (st in det.steps) {
                val (lo, hi) = target(st); if (lo == null || hi == null) continue
                p.style = Paint.Style.FILL; p.color = 0x2A3DD68C
                c.drawRect(xs(st.start), yP(hi), xs(st.end), yP(lo), p)
            }
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.4f * d
            var first: Float? = null
            for (i in 1 until n) {
                val a = sm[i - 1] ?: continue; val b = sm[i] ?: continue
                val (lo, hi) = target(stepAt(i * det.stride))
                p.color = zoneColor(StepCurve.zone((a + b) / 2, lo, hi))
                c.drawLine(x(i - 1), yP(a), x(i), yP(b), p)
                if (first == null) first = yP(a)
            }
            first?.let { txt.color = POWER_ICON; c.drawText("⚡", 0f, (it - 2 * d).coerceAtLeast(top + 7 * d), txt) }
        }

        // heart rate: scheme of the main work (Easy otherwise) for the dashed lines; each point coloured by its own step's scheme
        val hs = StepCurve.smooth(det.heart, 5)
        val hv = hs.filterNotNull()
        if (hv.isNotEmpty()) {
            val main = work.firstOrNull()?.let { StepCurve.scheme(det, it) } ?: StepCurve.HrScheme.EASY
            val lines = StepCurve.hrLines(main, lt1)
            val hMin = minOf(hv.min(), lines.min()) - 3; val hMax = maxOf(hv.max(), lines.max()) + 3
            fun yH(v: Double) = hTop + hH * (1 - ((v - hMin) / (hMax - hMin)).toFloat())
            gYH = ::yH
            p.style = Paint.Style.STROKE; p.strokeWidth = 1f * d; p.pathEffect = DashPathEffect(floatArrayOf(4 * d, 3 * d), 0f); p.color = 0x669AA3B2
            for (l in lines) c.drawLine(0f, yH(l), width.toFloat(), yH(l), p)
            p.pathEffect = null; p.strokeWidth = 1.4f * d
            var first: Float? = null
            for (i in 1 until n) {
                val a = hs[i - 1] ?: continue; val b = hs[i] ?: continue
                val st = stepAt(i * det.stride)
                val sch = st?.let { StepCurve.scheme(det, it) } ?: StepCurve.HrScheme.EASY
                p.color = StepCurve.hrColor((a + b) / 2, sch, lt1)
                c.drawLine(x(i - 1), yH(a), x(i), yH(b), p)
                if (first == null) first = yH(a)
            }
            first?.let { txt.color = HEART_ICON; c.drawText("♥", 0f, (it - 2 * d).coerceAtLeast(hTop + 7 * d), txt) }
        }
    }

    /** One mini fit bar per step with a power target: the faded track, the target band with end ticks, a white mark at the average. */
    private fun drawFit(c: Canvas, xs: (Int) -> Float) {
        val my = 7 * d
        for (st in det.steps) {
            val (lo, hi) = target(st); if (lo == null || hi == null || hi <= lo) continue
            val a = xs(st.start) + 2 * d; val b = xs(st.end) - 2 * d
            if (b - a < 6 * d) continue
            val col = zoneColor(StepCurve.zone(st.power.avg, lo, hi))
            val span = hi - lo; val tLo = lo - span * 1.2; val tHi = hi + span * 1.2
            fun fx(v: Double) = a + (b - a) * ((v.coerceIn(tLo, tHi) - tLo) / (tHi - tLo)).toFloat()
            p.style = Paint.Style.FILL; p.color = (col and 0x00FFFFFF) or 0x66000000
            c.drawRoundRect(RectF(a, my - 2.5f * d, b, my + 2.5f * d), 2.5f * d, 2.5f * d, p)
            p.color = col; c.drawRect(fx(lo), my - 2.5f * d, fx(hi), my + 2.5f * d, p)
            p.color = 0xFFE1E4EB.toInt(); p.strokeWidth = 1f * d
            c.drawLine(fx(lo), my - 4.5f * d, fx(lo), my + 4.5f * d, p); c.drawLine(fx(hi), my - 4.5f * d, fx(hi), my + 4.5f * d, p)
            st.power.avg?.let { v -> p.color = 0xFFFFFFFF.toInt(); c.drawRoundRect(RectF(fx(v) - 1.5f * d, my - 6 * d, fx(v) + 1.5f * d, my + 6 * d), d, d, p) }
        }
    }

    /** The dot view: per work rep a track, the dot where its average sat against the target, and the % of time on or over it. */
    private fun drawDots(c: Canvas) {
        if (work.isEmpty()) return
        val slot = width / work.size.toFloat()
        val tTop = 16 * d; val tBot = height - 14 * d
        for ((i, st) in work.withIndex()) {
            val cx = slot * (i + 0.5f)
            val (lo, hi) = target(st)
            p.style = Paint.Style.FILL; p.color = 0xFF3A4150.toInt()
            c.drawRoundRect(RectF(cx - 4 * d, tTop, cx + 4 * d, tBot), 4 * d, 4 * d, p)
            val onOver = listOfNotNull(st.inT, st.over).sum()
            txt.color = if (onOver >= 0.7) GOOD else BAD; txt.textAlign = Paint.Align.CENTER
            c.drawText("${(onOver * 100).toInt()}%", cx, tTop - 4 * d, txt)
            val v = st.power.avg
            if (v != null && lo != null && hi != null && hi > lo) {
                val span = hi - lo; val f = ((v - (lo - span)) / (span * 3)).coerceIn(0.0, 1.0).toFloat()
                val y = tBot - (tBot - tTop) * f
                p.color = zoneColor(StepCurve.zone(v, lo, hi)); c.drawCircle(cx, y, 5 * d, p)
            }
            txt.color = GymColors.FAINT; c.drawText("${i + 1}", cx, height - 2 * d, txt)
        }
        txt.textAlign = Paint.Align.LEFT
    }
}
