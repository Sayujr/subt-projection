package dev.subt.trainingwidget

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.ImageView
import kotlin.math.abs

/**
 * Scrubbing for every graph in the app, one look everywhere: a white line where your finger is, a ringed dot on each line
 * in that line's colour, and a label above the graph (first line white, then one line per value in its band colour).
 * Lift your finger and the line and label stay where you left them (every graph, one rule): tap the label to open what it
 * points at (a workout, when [Info.open] is set), touch any graph or scroll and it goes. Nothing in the graph itself changes.
 *
 * [hold]: on graphs you can also tap or scroll past (calendar tiles, cards), a short hold starts it, so a tap still taps
 * and a swipe still scrolls. Full-page graphs start on touch.
 */
object Scrubber {
    data class Dot(val y: Float, val color: Int)
    data class Line(val text: String, val color: Int = WHITE)
    /** Where to draw, in the graph view's own pixels. */
    data class Info(val x: Float, val dots: List<Dot>, val lines: List<Line>, val open: (() -> Unit)? = null)

    /** The one label left on screen after you lift your finger (only ever one, app-wide). */
    private class Stuck(val layer: Layer, val owner: View, val scroll: android.view.ViewTreeObserver.OnScrollChangedListener) { var tap: View? = null }
    private var stuck: Stuck? = null

    /** Takes the label that stayed after a scrub off the screen (also when the page scrolls or another graph is touched). */
    fun clearSticky() {
        val st = stuck ?: return
        stuck = null
        st.layer.remove()
        st.tap?.let { (it.parent as? ViewGroup)?.removeView(it) }
        runCatching { st.owner.viewTreeObserver.takeIf { it.isAlive }?.removeOnScrollChangedListener(st.scroll) }
    }

    /** Leaves [layer] on screen; its label becomes a button that opens [Info.open] (or just closes when there is nothing to open). */
    private fun stick(v: View, layer: Layer) {
        clearSticky()
        val scroll = android.view.ViewTreeObserver.OnScrollChangedListener { clearSticky() }
        val st = Stuck(layer, v, scroll)
        stuck = st
        runCatching { v.viewTreeObserver.addOnScrollChangedListener(scroll) }
        layer.sticky = true; layer.invalidateSelf(); (v.rootView as? ViewGroup)?.invalidate()
        val root = v.rootView as? android.widget.FrameLayout ?: return
        root.post {
            if (stuck !== st) return@post
            val r = layer.labelRect ?: return@post
            val tap = View(v.context).apply {
                isClickable = true
                contentDescription = layer.text()
                setOnClickListener { val o = layer.current?.open; clearSticky(); o?.invoke() }
            }
            root.addView(tap, android.widget.FrameLayout.LayoutParams(r.width().toInt(), r.height().toInt()).apply { leftMargin = r.left.toInt(); topMargin = r.top.toInt() })
            st.tap = tap
        }
    }

    const val WHITE = 0xFFF2F4F8.toInt()
    private const val BG = 0xF20E1118.toInt()
    private const val EDGE = 0xFF464E60.toInt()
    private const val RING = 0xFF0E1118.toInt()
    /** How long a finger rests before a hold graph starts scrubbing. */
    const val HOLD_MS = 280L

    /** Index of the sample nearest [x] when [n] samples span [left]..[right]. */
    fun nearest(x: Float, n: Int, left: Float, right: Float): Int =
        if (n <= 1 || right <= left) 0 else (((x - left) / (right - left)) * (n - 1)).toInt().coerceIn(0, n - 1).let { i ->
            val step = (right - left) / (n - 1); if (i + 1 < n && abs(left + (i + 1) * step - x) < abs(left + i * step - x)) i + 1 else i
        }

    /** [onTap]: what a quick tap does on a hold graph (pick a day, a week); without it the tap goes to the card the graph sits in. */
    fun attach(v: View, hold: Boolean = false, onTap: ((x: Float, y: Float) -> Unit)? = null, /** With [hold]: a quick tap shows the label too. */ tapShows: Boolean = false, info: (x: Float, y: Float) -> Info?) {
        v.setOnTouchListener(listener(v, hold, onTap, tapShows, info))
    }

    /**
     * The same touch handling as [attach] without setting it, for a view that also handles touch itself (say, a sideways drag that pages):
     * its own listener forwards every event here first. With [hold], a drag that moves before [HOLD_MS] never starts the scrub.
     */
    fun listener(v: View, hold: Boolean = false, onTap: ((x: Float, y: Float) -> Unit)? = null, tapShows: Boolean = false, info: (x: Float, y: Float) -> Info?): View.OnTouchListener {
        val slop = ViewConfiguration.get(v.context).scaledTouchSlop
        val h = Handler(Looper.getMainLooper())
        var on = false; var downX = 0f; var downY = 0f; var lastX = 0f; var lastY = 0f; var moved = false
        var layer: Layer? = null
        fun show() {
            val i = runCatching { info(lastX, lastY) }.getOrNull() ?: return
            val l = layer ?: Layer(v).also { layer = it }
            l.set(i)
        }
        fun stop() { on = false; h.removeCallbacksAndMessages(null); layer?.remove(); layer = null }
        val start = Runnable {
            on = true; v.parent?.requestDisallowInterceptTouchEvent(true)
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); show()
        }
        return View.OnTouchListener { _, e ->
            try {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        clearSticky()
                        downX = e.x; downY = e.y; lastX = e.x; lastY = e.y; moved = false
                        if (hold) h.postDelayed(start, HOLD_MS) else { on = true; v.parent?.requestDisallowInterceptTouchEvent(true); show() }
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        lastX = e.x; lastY = e.y
                        if (on) show()
                        else if (abs(e.x - downX) > slop || abs(e.y - downY) > slop) { moved = true; h.removeCallbacksAndMessages(null) }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        val wasOn = on
                        // the line and label stay where you lifted your finger; tap the label to open it
                        val keep = if (wasOn) layer else null
                        if (keep != null) { on = false; h.removeCallbacksAndMessages(null); layer = null; stick(v, keep) } else stop()
                        // a quick tap on a hold graph still taps whatever it sits in (opens the workout, etc.)
                        if (hold && !wasOn && !moved && tapShows) { show(); layer?.let { layer = null; stick(v, it) } }
                        else if (hold && !wasOn && !moved) { if (onTap != null) onTap(downX, downY) else clickUp(v) }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> { stop(); true }
                    else -> true
                }
            } catch (t: Throwable) { stop(); true }
        }
    }

    /** For a graph drawn into a bitmap: [info] works in bitmap pixels; this maps the finger and the result to the view. */
    fun attachImage(iv: ImageView, hold: Boolean = false, info: (bx: Float, by: Float) -> Info?) = attach(iv, hold) { x, y ->
        val inv = Matrix(); iv.imageMatrix.invert(inv)
        val pt = floatArrayOf(x - iv.paddingLeft, y - iv.paddingTop); inv.mapPoints(pt)
        val r = info(pt[0], pt[1]) ?: return@attach null
        val pts = FloatArray(2 + r.dots.size * 2)
        pts[0] = r.x; pts[1] = 0f
        r.dots.forEachIndexed { k, dt -> pts[2 + 2 * k] = r.x; pts[3 + 2 * k] = dt.y }
        iv.imageMatrix.mapPoints(pts)
        Info(pts[0] + iv.paddingLeft, r.dots.mapIndexed { k, dt -> Dot(pts[3 + 2 * k] + iv.paddingTop, dt.color) }, r.lines, r.open)
    }

    private fun clickUp(v: View) {
        var p: View? = v
        while (p != null) {
            if (p.isClickable && p.hasOnClickListeners()) { p.performClick(); return }
            p = p.parent as? View
        }
    }

    /** Drawn on the window's top layer, so the label can sit above the graph without moving anything. */
    private class Layer(val v: View) : Drawable() {
        private val root = v.rootView as? ViewGroup
        private var info: Info? = null
        val current: Info? get() = info
        var sticky = false
        /** Where the label was last drawn, in the root view's pixels (the tap target once it stays). */
        var labelRect: RectF? = null
        fun text(): String = info?.lines?.joinToString(", ") { it.text } ?: ""
        private val linkColor = 0xFF4EA1FF.toInt()
        private val d = v.resources.displayMetrics.density
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FFFFFF.toInt(); strokeWidth = 1.5f * d }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13f * d; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD) }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * d; color = EDGE }
        private val at = IntArray(2); private val rootAt = IntArray(2)

        init { root?.let { setBounds(0, 0, it.width, it.height); it.overlay.add(this) } }

        fun set(i: Info) { info = i; invalidateSelf(); root?.invalidate() }
        fun remove() { root?.overlay?.remove(this); root?.invalidate() }

        override fun draw(c: Canvas) {
            val i = info ?: return
            v.getLocationInWindow(at); root?.getLocationInWindow(rootAt)
            val ox = (at[0] - rootAt[0]).toFloat(); val oy = (at[1] - rootAt[1]).toFloat()
            val x = ox + i.x.coerceIn(0f, v.width.toFloat())
            c.drawLine(x, oy, x, oy + v.height, line)
            for (dt in i.dots) {
                fill.color = RING; c.drawCircle(x, oy + dt.y, 6f * d, fill)
                fill.color = dt.color; c.drawCircle(x, oy + dt.y, 4.2f * d, fill)
            }
            // once it stays, a label that opens something says so
            val lines = if (sticky && i.open != null) i.lines + Line("Open ›", linkColor) else i.lines
            if (lines.isEmpty()) return
            val pad = 9f * d; val lh = 17f * d
            val w = lines.maxOf { txt.measureText(it.text) } + 2 * pad
            val hgt = lines.size * lh + 2 * pad - 3f * d
            val W = (root?.width ?: v.width).toFloat()
            val left = (x - w / 2).coerceIn(6f * d, maxOf(6f * d, W - w - 6f * d))
            // above the graph when there is room, else just under its top edge
            val top = if (oy - hgt - 6f * d > 24f * d) oy - hgt - 6f * d else oy + 4f * d
            val r = RectF(left, top, left + w, top + hgt)
            labelRect = RectF(r)
            edge.color = if (sticky && i.open != null) linkColor else EDGE
            fill.color = BG; c.drawRoundRect(r, 10f * d, 10f * d, fill); c.drawRoundRect(r, 10f * d, 10f * d, edge)
            lines.forEachIndexed { k, l -> txt.color = l.color; c.drawText(l.text, left + pad, top + pad + 12.5f * d + k * lh, txt) }
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
