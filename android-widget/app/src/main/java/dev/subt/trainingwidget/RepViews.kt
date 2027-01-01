package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Small pieces the test page, the pace card and the reports are made of. */
internal object Rep {
    const val LINE = 0xFF2F3546.toInt()
    const val EMPTY = 0xFF262B3A.toInt()
    fun mix(a: Int, b: Int, t: Float): Int { val k = t.coerceIn(0f, 1f)
        fun c(s: Int): Int { val x = (a shr s) and 255; val y = (b shr s) and 255; return (x + (y - x) * k).roundToInt() }
        return (255 shl 24) or (c(16) shl 16) or (c(8) shl 8) or c(0) }
    /** Dark or light ink, whichever reads on [bg]. */
    fun ink(bg: Int): Int = if (0.299 * ((bg shr 16) and 255) + 0.587 * ((bg shr 8) and 255) + 0.114 * (bg and 255) > 135) 0xFF10131A.toInt() else GymColors.TEXT
    fun paint(color: Int, sp: Float, d: Float, align: Paint.Align = Paint.Align.LEFT, bold: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; textAlign = align; if (sp > 0) textSize = sp * d; if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }

    fun rule(ui: GymUi, c: LinearLayout, top: Int = 6) = ui.addView(c, View(ui.a).apply { setBackgroundColor(LINE) }, 1, top)

    /** One table line; the first column left, the others right. [sub] goes under the first. */
    fun cols(ui: GymUi, c: LinearLayout, cells: List<Pair<CharSequence, Int>>, weights: List<Float>, sub: CharSequence? = null, head: Boolean = false, bold: Int = -1, rule: Boolean = !head, tap: (() -> Unit)? = null): LinearLayout {
        if (rule) rule(ui, c, 0)
        val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(if (head) 6 else 8), 0, ui.dp(if (head) 4 else 8)) }
        fun tv(t: CharSequence, col: Int, sp: Float, g: Int, b: Boolean) = TextView(ui.a).apply { text = t; setTextColor(col); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); gravity = g; if (b) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
        for ((i, x) in cells.withIndex()) {
            val v = tv(x.first, x.second, if (head) 11f else 14f, if (i == 0) Gravity.START else Gravity.END, i == bold)
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weights[i])
            if (i == 0 && sub != null) { val b = LinearLayout(ui.a).apply { orientation = LinearLayout.VERTICAL }; b.addView(v); b.addView(tv(sub, GymColors.FAINT, 12f, Gravity.START, false)); r.addView(b, lp) } else r.addView(v, lp)
        }
        if (tap != null) r.setOnClickListener { tap() }
        c.addView(r); return r
    }

    /** A quiet note in its own box. */
    fun note(ui: GymUi, c: LinearLayout, t: CharSequence, top: Int = 8) {
        val v = TextView(ui.a).apply { text = t; setTextColor(0xFFC8CEDA.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setLineSpacing(ui.dp(2).toFloat(), 1f); setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9))
            background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFF1B2030.toInt()); cornerRadius = ui.dp(8).toFloat() } }
        ui.addView(c, v, top = top)
    }

    /** Big numbers side by side: small heading, value, line under it. */
    class Big(val head: String, val value: CharSequence, val sub: CharSequence? = null, val color: Int = GymColors.TEXT)
    fun bigs(ui: GymUi, c: LinearLayout, l: List<Big>, top: Int = 8) {
        val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(top), 0, 0) }
        for (b in l) { val x = LinearLayout(ui.a).apply { orientation = LinearLayout.VERTICAL }
            ui.text(x, b.head, 12f, GymColors.DIM); ui.text(x, b.value, 20f, b.color, bold = true); b.sub?.let { ui.text(x, it, 12f, GymColors.DIM) }
            r.addView(x, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
        c.addView(r)
    }

    /** Chips over as many lines as they need. */
    fun chips(ui: GymUi, c: LinearLayout, l: List<Triple<String, Boolean, () -> Unit>>, perRow: Int) { for (r in l.chunked(perRow)) ui.chipRow(c, r.map { ui.chip(it.first, it.second, it.third) }) }
}

/** Bars from one line, with the number over each when they fit; [pick] is drawn bright. */
internal class ColsView(ctx: Context, private val v: List<Double?>, private val labels: List<String>, private val color: Int, private val text: (Double) -> String, private var pick: Int = -1,
                        private val colors: List<Int>? = null, private val under: List<String>? = null) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hi = max(1e-9, v.maxOfOrNull { it ?: 0.0 } ?: 1.0); private val lo = min(0.0, v.minOfOrNull { it ?: 0.0 } ?: 0.0)
    fun pickNow(i: Int) { pick = i; invalidate() }
    fun indexAt(x: Float) = (x / (width.toFloat() / v.size)).toInt().coerceIn(0, v.size - 1)
    fun xAt(i: Int) = (i + 0.5f) * width / v.size
    private val top get() = 16 * d; private val foot get() = height - (if (under != null) 30 else 17) * d
    private fun y(x: Double) = (foot - (if (lo < 0) 14 * d else 0f) - (x - lo) / (hi - lo) * (foot - top - (if (lo < 0) 14 * d else 0f))).toFloat()
    fun yAt(i: Int) = y(v[i] ?: 0.0)
    override fun onDraw(c: Canvas) {
        val w = width.toFloat() / v.size; val gap = min(3 * d, w * 0.18f)
        val num = Rep.paint(GymColors.DIM, 10.5f, d, Paint.Align.CENTER); val lab = Rep.paint(GymColors.DIM, 11f, d, Paint.Align.CENTER); val on = Rep.paint(GymColors.TEXT, 11f, d, Paint.Align.CENTER, true)
        val widest = v.maxOfOrNull { it?.let { x -> num.measureText(text(x)) } ?: 0f } ?: 0f
        val lw = labels.maxOfOrNull { lab.measureText(it) } ?: 0f; val skip = max(1, Math.ceil(((lw + 4 * d) / w).toDouble()).toInt())
        fill.color = Rep.LINE; c.drawRect(0f, y(0.0), width.toFloat(), y(0.0) + d, fill)
        for (i in v.indices) {
            val x = xAt(i)
            v[i]?.let { z -> val a = y(z); val b = y(0.0); val col = colors?.get(i) ?: color
                fill.color = if (pick < 0 || pick == i) col else Rep.mix(GymColors.TRACK, col, 0.55f)
                c.drawRoundRect(RectF(i * w + gap, min(a, b), (i + 1) * w - gap, max(max(a, b), min(a, b) + 1.5f * d)), 3 * d, 3 * d, fill)
                if (widest < w - d || i == pick) c.drawText(text(z), x, if (z < 0) a + 11 * d else a - 4 * d, if (i == pick) on else num) }
            if ((pick >= 0 && (i - pick) % skip == 0) || (pick < 0 && (v.size - 1 - i) % skip == 0)) c.drawText(labels[i], x.coerceIn(lw / 2, width - lw / 2), foot + 13 * d, if (i == pick) on else lab)
            under?.get(i)?.let { c.drawText(it, x, foot + 26 * d, Rep.paint(GymColors.FAINT, 10f, d, Paint.Align.CENTER)) }
        }
    }
}

/** A grid of numbers, each on its own colour. [rows]: name and a line under it. */
internal class CellsView(ctx: Context, private val cols: List<String>, private val rows: List<Pair<String, String?>>, private val cell: (Int, Int) -> Pair<String, Int>, private val left: Int = 74, private val rowH: Int = 32,
                         private val ring: Pair<Int, Int>? = null, private val textSp: Float = 11.5f) : View(ctx) {
    private val d = resources.displayMetrics.density
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), ((18 + rows.size * (rowH + 3)) * d).roundToInt())
    fun at(x: Float, y: Float): Pair<Int, Int>? { val r = ((y / d - 18) / (rowH + 3)).toInt(); val k = ((x - left * d) / ((width - left * d) / cols.size)).toInt(); return if (y < 18 * d || x < left * d || r !in rows.indices || k !in cols.indices) null else r to k }
    override fun onDraw(c: Canvas) {
        val cw = (width - left * d) / cols.size; val f = Paint(Paint.ANTI_ALIAS_FLAG); val h = Rep.paint(GymColors.DIM, 11f, d, Paint.Align.CENTER)
        for ((k, t) in cols.withIndex()) c.drawText(t, left * d + (k + 0.5f) * cw, 12 * d, h)
        for ((r, n) in rows.withIndex()) {
            val y = (18 + r * (rowH + 3)) * d
            c.drawText(n.first, 0f, y + (if (n.second == null) rowH / 2f + 4 else rowH / 2f - 1) * d, Rep.paint(GymColors.TEXT, 12.5f, d)); n.second?.let { c.drawText(it, 0f, y + (rowH / 2f + 12) * d, Rep.paint(GymColors.FAINT, 10.5f, d)) }
            for (k in cols.indices) { val (t, bg) = cell(r, k); val b = RectF(left * d + k * cw + 1.5f * d, y, left * d + (k + 1) * cw - 1.5f * d, y + rowH * d)
                f.style = Paint.Style.FILL; f.color = bg; c.drawRoundRect(b, 5 * d, 5 * d, f)
                if (ring == r to k) { f.style = Paint.Style.STROKE; f.strokeWidth = 2 * d; f.color = GymColors.TEXT; c.drawRoundRect(b, 5 * d, 5 * d, f) }
                val p = Rep.paint(Rep.ink(bg), textSp, d, Paint.Align.CENTER); while (p.measureText(t) > cw - 4 * d && p.textSize > 7 * d) p.textSize -= 0.5f * d
                c.drawText(t, b.centerX(), b.centerY() + p.textSize * 0.35f, p) }
        }
    }
    companion object {
        /** Green for a gain, amber-brown for a loss, grey near nothing. */
        fun gain(v: Double, most: Double): Int = if (abs(v) < 0.25) Rep.EMPTY else Rep.mix(0xFF2E5A4C.toInt(), 0xFF3DC98A.toInt(), (v / most).toFloat()).takeIf { v > 0 } ?: Rep.mix(0xFF6A513E.toInt(), 0xFFB07A3C.toInt(), (-v / most * 2).toFloat())
    }
}
