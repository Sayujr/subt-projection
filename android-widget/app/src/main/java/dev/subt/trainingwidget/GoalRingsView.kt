package dev.subt.trainingwidget

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** How the rings are drawn, shared by the big ring and the small ones. */
object GoalPaint {
    fun mix(a: Int, b: Int, t: Double): Int {
        val k = t.coerceIn(0.0, 1.0)
        fun c(x: Int, y: Int) = (x + (y - x) * k).roundToInt()
        return Color.rgb(c(Color.red(a), Color.red(b)), c(Color.green(a), Color.green(b)), c(Color.blue(a), Color.blue(b)))
    }
    fun track(r: Goals.Ring): Int = mix(Color.BLACK, r.a, if (r.planned && !r.na && r.frac < 1) 0.45 else 0.2)
    /** Black or white words, whichever reads better on [c]. */
    fun ink(c: Int): Int = if (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c) > 125) 0xFF10151E.toInt() else Color.WHITE

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun pt(cx: Float, cy: Float, r: Float, deg: Float): Pair<Float, Float> { val a = (deg - 90) * PI / 180; return (cx + r * cos(a)).toFloat() to (cy + r * sin(a)).toFloat() }

    /** The colour at the top running to the brighter one at the tip, [deg] round, with round ends. */
    fun sweep(c: Canvas, cx: Float, cy: Float, r: Float, w: Float, deg: Float, a: Int, b: Int, startCap: Boolean = true) {
        if (deg <= 0f) return
        val end = (deg / 360f).coerceIn(0.001f, 1f)
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = w; p.strokeCap = Paint.Cap.BUTT
        p.shader = SweepGradient(cx, cy, intArrayOf(a, b, b), floatArrayOf(0f, end, 1f)).apply { setLocalMatrix(Matrix().apply { setRotate(-90f, cx, cy) }) }
        c.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -90f, min(deg, 360f), false, p)
        p.shader = null; p.style = Paint.Style.FILL
        if (startCap) { p.color = a; c.drawCircle(cx, cy - r, w / 2, p) }
        p.color = b; pt(cx, cy, r, deg).let { c.drawCircle(it.first, it.second, w / 2, p) }
    }

    /** The shadow under the tip of a second lap (inside the ring only). */
    private fun shadow(c: Canvas, cx: Float, cy: Float, r: Float, w: Float, deg: Float) {
        c.save()
        c.clipPath(Path().apply { fillType = Path.FillType.EVEN_ODD; addCircle(cx, cy, r + w / 2, Path.Direction.CW); addCircle(cx, cy, r - w / 2, Path.Direction.CW) })
        p.reset(); p.isAntiAlias = true; p.color = 0x2E000000
        // each layer reaches further ahead of the tip and never behind it
        for (k in 1..5) { val g = w * 0.07f * k; val (x, y) = pt(cx, cy, r, deg + Math.toDegrees((g / r).toDouble()).toFloat()); c.drawCircle(x, y, w / 2 + g, p) }
        c.restore()
    }

    /** One ring at radius [r] (middle of the band). [grow]: 0 to 1 while it runs round. */
    fun ring(c: Canvas, cx: Float, cy: Float, r: Float, w: Float, q: Goals.Ring, grow: Float = 1f) {
        p.reset(); p.isAntiAlias = true
        val dots = q.dots
        if (dots != null) {   // the wrong way: red dots from the top backwards, on a strip as thin as this band
            val n = max(12, (2 * PI * r / (w * 0.62)).roundToInt()); val on = max(1, (dots * n * grow).roundToInt())
            for (i in 0 until n) { val (x, y) = pt(cx, cy, r, 360f - (i + 0.5f) * 360f / n); p.color = if (i < on) 0xFFFF4A46.toInt() else 0xFF5A4A20.toInt(); c.drawCircle(x, y, if (i < on) w * 0.22f else w * 0.12f, p) }
            return
        }
        p.style = Paint.Style.STROKE; p.strokeWidth = w; p.color = track(q); c.drawCircle(cx, cy, r, p)
        val cap = Math.toDegrees((w / r).toDouble()).toFloat()
        val f = q.frac.toFloat() * grow
        if (q.frac >= 1 - 1e-9 && grow >= 1f) {
            sweep(c, cx, cy, r, w, 360f, q.a, q.b, startCap = false)
            val e = 360f * q.over.toFloat()
            shadow(c, cx, cy, r, w, e)
            if (e > 0) { if (q.lapRed) sweep(c, cx, cy, r, w, e, 0xFFD81E2C.toInt(), 0xFFFF5A52.toInt()) else sweep(c, cx, cy, r, w, e, q.b, mix(q.b, Color.WHITE, 0.45)) }
            else { p.reset(); p.isAntiAlias = true; p.color = q.b; c.drawCircle(cx, cy - r, w / 2, p) }
        } else {
            // almost there keeps a clear gap, so only a closed ring looks closed
            val deg = if (f <= 0) 0f else min(360f * f, 360f - cap * 1.35f)
            if (q.back > 0) sweep(c, cx, cy, r, w, min(360f * (f + q.back.toFloat()), 360f - cap * 1.35f), 0xFFD81E2C.toInt(), 0xFFFF5A52.toInt())
            sweep(c, cx, cy, r, w, deg, q.a, q.b)
        }
        q.mark?.let { m ->
            p.reset(); p.isAntiAlias = true; p.color = Color.WHITE; p.strokeWidth = max(2f, w * 0.13f)
            val (x0, y0) = pt(cx, cy, r - w * 0.62f, (360 * m).toFloat()); val (x1, y1) = pt(cx, cy, r + w * 0.62f, (360 * m).toFloat())
            c.drawLine(x0, y0, x1, y1, p)
        }
    }

    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.BOLD) }

    /** Words along the band: from [from] degrees on, or centred on [mid]. Along the bottom they are turned so they stay upright. */
    fun words(c: Canvas, cx: Float, cy: Float, r: Float, w: Float, t: String, q: Goals.Ring, from: Float? = null, mid: Float? = null, size: Float = w * 0.62f): Float {
        if (t.isEmpty()) return 0f
        tp.textSize = size
        var len = tp.measureText(t)
        val room = 2 * PI.toFloat() * r * 0.44f
        if (len > room) { tp.textSize = size * room / len; len = tp.measureText(t) }
        val low = mid != null && mid > 90 && mid < 270
        val rr = if (low) r + tp.textSize * 0.36f else r - tp.textSize * 0.36f
        val deg = Math.toDegrees((len / rr).toDouble()).toFloat()
        val a = from ?: (mid!! - deg / 2)
        val box = RectF(cx - rr, cy - rr, cx + rr, cy + rr)
        val path = Path().apply { if (low) addArc(box, a + deg - 90 + 2, -(deg + 4)) else addArc(box, a - 90, deg + 4) }
        // as far as ring() draws it, round end included
        val cap = Math.toDegrees((w / r).toDouble()).toFloat()
        val tip = if (q.frac >= 1 - 1e-9) 360f else min(360 * q.frac.toFloat(), 360f - cap * 1.35f)
        val fill = if (tip <= 0f || tip >= 360f) tip else tip + cap / 2
        // light on the dark track; where the ring has got that far, the ink that reads on its colour
        val off = if (low) Math.toRadians(2.0).toFloat() * rr else 0f
        val pie = Path().apply { if (fill >= 360f) addCircle(cx, cy, r + w, Path.Direction.CW) else { moveTo(cx, cy); arcTo(RectF(cx - r - w, cy - r - w, cx + r + w, cy + r + w), -90f, tip.coerceAtLeast(0f), false); close(); if (tip > 0f) { val (x, y) = pt(cx, cy, r, tip); addCircle(x, y, w / 2, Path.Direction.CW) } } }
        if (fill < a + deg) {
            c.save(); if (fill > a) c.clipOutPath(pie)
            tp.color = mix(q.b, Color.WHITE, 0.35); c.drawTextOnPath(t, path, off, 0f, tp); c.restore()
        }
        if (fill > a) {
            c.save(); c.clipPath(pie)
            tp.color = ink(mix(q.a, q.b, ((a + deg / 2) / fill).toDouble())); c.drawTextOnPath(t, path, off, 0f, tp); c.restore()
        }
        return a + deg
    }
    private val ip = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    fun icon(c: Canvas, x: Float, y: Float, t: String, size: Float) { ip.textSize = size; c.drawText(t, x, y + size * 0.36f, ip) }
}

/**
 * The big ring: every goal one inside the other, the first outermost, with an icon at the top and words along it. A tap opens the ring that was
 * touched ([onTap]); [onDrop] gets a goal dragged here from More goals and the ring it was let go over.
 */
class GoalRingsView(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    var rings: List<Goals.Ring> = emptyList(); private set
    private var words: List<Boolean> = emptyList()
    private var floorWords = true
    private var wide: Set<Int> = emptySet()
    private var gapBefore: Int? = null
    var onTap: ((Int) -> Unit)? = null
    var onDrop: ((String, Int?) -> Unit)? = null
    private var hover = false

    /** Rings just closed: they run round, flash and buzz once. */
    private var closing: Set<Int> = emptySet()
    private var burst = false
    private var t = 1f
    private var anim: ValueAnimator? = null

    /** [wide]: rings drawn a little thicker (load, which holds floor and full); [gapBefore]: a wider gap before this one (results sit inside). */
    fun show(l: List<Goals.Ring>, words: List<Boolean> = l.map { true }, floorWords: Boolean = true, wide: Set<Int> = emptySet(), gapBefore: Int? = null) {
        rings = l; this.words = words; this.floorWords = floorWords; this.wide = wide; this.gapBefore = gapBefore
        contentDescription = "Rings, outside in: " + l.joinToString("; ") { describe(it) } + ". Tap a ring to open it."
        invalidate()
    }

    fun celebrate(which: Set<Int>, all: Boolean) {
        if (which.isEmpty()) return
        anim?.cancel(); closing = which; burst = all; t = 0f
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (all) 2200 else 1300
            var buzzed = false
            addUpdateListener { a ->
                t = a.animatedValue as Float
                if (t > 0.6f && !buzzed) { buzzed = true; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
                if (t >= 1f) { closing = emptySet(); burst = false }
                invalidate()
            }
            start()
        }
    }
    override fun onDetachedFromWindow() { anim?.cancel(); t = 1f; closing = emptySet(); super.onDetachedFromWindow() }

    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws); setMeasuredDimension(w, min(w, (380 * d).toInt()))
    }

    private class Band(val r: Float, val w: Float)
    /** Each ring's middle radius and thickness: a goal going the wrong way takes a third of a ring. */
    private fun bands(): List<Band> {
        val out = min(width, height) / 2f - 5 * d
        val gap = 3.2f * d
        val k = rings.mapIndexed { i, q -> if (q.dots != null) 0.36f else if (i in wide) 1.25f else 1f }
        val hole = max(20 * d, out * 0.16f)
        val extra = if (gapBefore != null && gapBefore!! in 1 until rings.size) 5 * d else 0f
        val w0 = min(21 * d, (out - hole - gap * (rings.size - 1) - extra) / k.sum())
        var r = out
        return rings.indices.map { i ->
            if (i == gapBefore && i > 0) r -= 5 * d
            val w = w0 * k[i]; val b = Band(r - w / 2, w); r -= w + gap; b
        }
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        c.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), 18 * d, 18 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK })
        if (hover) c.drawRoundRect(RectF(d, d, width - d, height - d), 18 * d, 18 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2 * d })
        val bs = bands()
        val run = (t / 0.6f).coerceAtMost(1f)
        for ((i, q) in rings.withIndex()) {
            val b = bs[i]; val on = i in closing
            GoalPaint.ring(c, cx, cy, b.r, b.w, q, if (on) run * run * (3 - 2 * run) else 1f)
            if (on && t > 0.6f) c.drawCircle(cx, cy, b.r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = b.w; color = Color.WHITE; alpha = (200 * (1 - (t - 0.6f) / 0.4f)).toInt().coerceIn(0, 255) })
            if (q.dots == null) {
                if (words.getOrElse(i) { true }) {
                    val from = Math.toDegrees((b.w * 0.95f / b.r).toDouble()).toFloat()
                    GoalPaint.words(c, cx, cy, b.r, b.w, q.word, q, from = from, size = b.w * (if (i in wide) 0.54f else 0.62f))
                }
                if (floorWords) {
                    val s = b.w * 0.5f
                    if (q.markWord.isNotEmpty() && q.mark != null) {
                        val m = (q.mark * 360).toFloat() - 27f
                        if (m > 100) GoalPaint.words(c, cx, cy, b.r, b.w, q.markWord, q, mid = m, size = s)
                    }
                    if (q.fullWord.isNotEmpty() && (q.mark == null || q.mark < 0.8)) GoalPaint.words(c, cx, cy, b.r, b.w, q.fullWord, q, mid = 322f, size = s)
                }
                GoalPaint.icon(c, cx, cy - b.r, q.icon, b.w * 0.62f)
            }
        }
        if (burst && t > 0.6f) {
            val k = (t - 0.6f) / 0.4f
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            for (n in 0 until 40) {
                val a = n * 2 * PI / 40 + (n % 3) * 0.05; val far = min(width, height) * (0.1f + 0.42f * k * (0.7f + 0.3f * ((n * 7) % 10) / 10f))
                p.color = rings[n % rings.size].b; p.alpha = (255 * (1 - k)).toInt().coerceIn(0, 255)
                c.drawCircle((cx + far * cos(a)).toFloat(), (cy + far * sin(a)).toFloat(), (2.5f + n % 3) * d, p)
            }
        }
    }

    /** The ring at a point: the nearest band, or null well outside the rings. */
    fun ringAt(x: Float, y: Float): Int? {
        if (rings.isEmpty()) return null
        val r = hypot(x - width / 2f, y - height / 2f); val bs = bands()
        if (r > bs.first().r + bs.first().w * 1.2f) return null
        return bs.indices.minByOrNull { abs(bs[it].r - r) }
    }

    private var downX = 0f; private var downY = 0f
    @SuppressLint("ClickableViewAccessibility")   // the list under the ring opens the same goals
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (onTap == null) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; return ringAt(e.x, e.y) != null }
            MotionEvent.ACTION_UP -> if (hypot(e.x - downX, e.y - downY) < 14 * d) ringAt(e.x, e.y)?.let { performClick(); onTap?.invoke(it) }
        }
        return true
    }

    /** Lets goals be dropped here. */
    fun acceptDrops(name: (Any?) -> String?) = setOnDragListener { _, e ->
        when (e.action) {
            android.view.DragEvent.ACTION_DRAG_STARTED -> name(e.localState) != null
            android.view.DragEvent.ACTION_DRAG_ENTERED -> { hover = true; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); invalidate(); true }
            android.view.DragEvent.ACTION_DRAG_EXITED, android.view.DragEvent.ACTION_DRAG_ENDED -> { hover = false; invalidate(); true }
            android.view.DragEvent.ACTION_DROP -> { hover = false; invalidate(); name(e.localState)?.let { onDrop?.invoke(it, ringAt(e.x, e.y)) }; true }
            else -> true
        }
    }

    companion object {
        fun describe(q: Goals.Ring) = listOf(q.label, q.text, q.tag.replace("✓", "closed")).filter { it.isNotBlank() }.joinToString(", ")
    }
}

/** A small single ring: a day of the week or month, or a tile under More goals ([center] and [small] inside it). */
class GoalMiniView(ctx: Context, private val q: Goals.Ring?, private val center: String = "", private val small: String = "", private val thick: Float = 0.17f, private val dim: Boolean = false) : View(ctx) {
    private val d = resources.displayMetrics.density
    override fun onDraw(c: Canvas) {
        val s = min(width, height).toFloat(); val cx = width / 2f; val cy = height / 2f
        val w = s * thick; val r = s / 2 - w / 2 - d
        if (q == null || q.na && center.isEmpty()) c.drawCircle(cx, cy, 2 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF4A5163.toInt() })
        else GoalPaint.ring(c, cx, cy, r, w, q)
        if (center.isNotEmpty()) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (dim) GymColors.FAINT else Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); textSize = s * (if (small.isEmpty()) 0.34f else 0.22f) }
            val room = 2 * (r - w / 2) - 4 * d
            while (p.measureText(center) > room && p.textSize > 6 * d) p.textSize -= 0.5f * d
            c.drawText(center, cx, cy + p.textSize * 0.36f, p)
        }
    }
}

/** The weight goal week by week: the whole goal, one step per week (striped = best guess), and what is still to go. Hold and slide reads a bar. */
class GoalBarsView(ctx: Context, private val bars: List<Goals.Calc.Bar>, private val startKg: Double, private val goalKg: Double) : View(ctx) {
    private val d = resources.displayMetrics.density
    private var picked: Int? = null
    var onPick: ((Int?) -> Unit)? = null
    private val shown = bars.takeLast(12)
    private val n get() = shown.size + 2
    private val nowKg = bars.lastOrNull()?.b ?: startKg

    init {
        contentDescription = "Weight goal by week: start ${Goals.kg(startKg)}, now ${Goals.kg(nowKg)}, goal ${Goals.kg(goalKg)}"
    }
    override fun onMeasure(ws: Int, hs: Int) = setMeasuredDimension(MeasureSpec.getSize(ws), (210 * d).toInt())

    private fun slot() = (width - 34 * d) / n
    override fun onDraw(c: Canvas) {
        val all = listOf(startKg, goalKg) + shown.flatMap { listOf(it.a, it.b) }
        val lo = all.min(); val hi = all.max(); val pad = (hi - lo) * 0.12 + 0.1
        val top = 16 * d; val bot = height - 34 * d
        fun y(v: Double) = (bot - (v - (lo - pad * 0.3)) / (hi + pad - (lo - pad * 0.3)) * (bot - top)).toFloat()
        val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10.5f * d; color = GymColors.DIM }
        val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF4A5163.toInt(); strokeWidth = d; pathEffect = android.graphics.DashPathEffect(floatArrayOf(4 * d, 4 * d), 0f); style = Paint.Style.STROKE }
        val right = width - 34 * d
        for ((v, l) in listOf(startKg to "start", goalKg to "goal")) {
            c.drawPath(Path().apply { moveTo(0f, y(v)); lineTo(right, y(v)) }, dash)
            c.drawText(l, right + 4 * d, y(v) - 1 * d, txt); c.drawText(String.format(java.util.Locale.US, "%.1f", v), right + 4 * d, y(v) + 10 * d, txt)
        }
        val s = slot(); val bw = min(30 * d, s * 0.72f)
        val num = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = min(11.5f * d, s * 0.36f); color = GymColors.TEXT; textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD) }
        val lab = Paint(txt).apply { textAlign = Paint.Align.CENTER; textSize = min(10f * d, s * 0.3f) }
        val f = Paint(Paint.ANTI_ALIAS_FLAG)
        fun box(i: Int, a: Double, b: Double): RectF { val x = s * i + s / 2; val y0 = min(y(a), y(b)); val y1 = max(y(a), y(b)); return RectF(x - bw / 2, y0, x + bw / 2, max(y1, y0 + 3 * d)) }
        fun two(i: Int, l1: String, l2: String) { val x = s * i + s / 2; c.drawText(l1, x, bot + 13 * d, lab); c.drawText(l2, x, bot + 25 * d, lab) }
        // the whole goal, outlined
        box(0, startKg, goalKg).let { f.color = 0xFF3A3000.toInt(); c.drawRoundRect(it, 5 * d, 5 * d, f)
            c.drawRoundRect(it, 5 * d, 5 * d, Paint(f).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d; color = Goals.G.WEIGHT.a })
            c.drawText(String.format(java.util.Locale.US, "%.1f", abs(startKg - goalKg)), it.centerX(), it.top - 4 * d, num) }
        two(0, "Whole", "goal")
        val link = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF6B7386.toInt(); strokeWidth = d }
        c.drawLine(s / 2 + bw / 2, y(shown.firstOrNull()?.a ?: startKg), s * 1.5f - bw / 2, y(shown.firstOrNull()?.a ?: startKg), link)
        for ((k, b) in shown.withIndex()) {
            val r = box(k + 1, b.a, b.b); val closer = abs(b.b - goalKg) <= abs(b.a - goalKg)
            val col = if (closer) Goals.G.WEIGHT.a else 0xFFFF5A52.toInt()
            if (b.guess) {
                f.color = GoalPaint.mix(Color.BLACK, col, 0.35); c.drawRoundRect(r, 3 * d, 3 * d, f)
                c.save(); c.clipPath(Path().apply { addRoundRect(r, 3 * d, 3 * d, Path.Direction.CW) })
                f.color = col; f.strokeWidth = 2.4f * d
                var x = r.left - r.height(); while (x < r.right) { c.drawLine(x, r.bottom, x + r.height(), r.top, f); x += 6 * d }
                c.restore()
            } else { f.color = col; c.drawRoundRect(r, 3 * d, 3 * d, f) }
            if (picked == k + 1) c.drawRoundRect(r, 3 * d, 3 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d; color = Color.WHITE })
            c.drawText((if (b.b > b.a) "+" else "−") + String.format(java.util.Locale.US, "%.1f", abs(b.b - b.a)), r.centerX(), if (closer && r.bottom + 14 * d < bot) r.bottom + 12 * d else r.top - 4 * d, num)
            two(k + 1, "${b.from.dayOfMonth}", b.from.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() })
            c.drawLine(r.right, y(b.b), s * (k + 2) + s / 2 - bw / 2, y(b.b), link)
        }
        box(n - 1, nowKg, goalKg).let { f.color = 0xFF4A5163.toInt(); c.drawRoundRect(it, 5 * d, 5 * d, f); c.drawText(String.format(java.util.Locale.US, "%.1f", abs(nowKg - goalKg)), it.centerX(), it.top - 4 * d, num) }
        two(n - 1, "Still", "to go")
    }

    /** A bar's words; index 0 is the whole goal, the last one what is still to go. */
    fun words(i: Int): String = when (i) {
        0 -> "Whole goal: ${Goals.kg(startKg)} to ${Goals.kg(goalKg)}"
        n - 1 -> "Still to go: ${Goals.kg(abs(nowKg - goalKg))}"
        else -> shown[i - 1].let { "${Goals.dm(it.from)} – ${Goals.dm(it.to)}: ${Goals.kg(it.a)} to ${Goals.kg(it.b)}" + if (it.guess) ", best guess" else "" }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                if (e.actionMasked == MotionEvent.ACTION_MOVE) parent?.requestDisallowInterceptTouchEvent(true)
                val i = (e.x / slot()).toInt().coerceIn(0, n - 1)
                if (i != picked) { picked = i; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onPick?.invoke(i); invalidate() }
            }
        }
        return true   // the pick stays after the finger lifts
    }
}
