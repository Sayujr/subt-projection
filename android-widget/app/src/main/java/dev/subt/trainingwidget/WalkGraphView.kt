package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/**
 * The small day graph on the walks list: steps by quarter hour from 06:00 to 22:00 ([quarters]), the walks offered ([walks], minutes of the
 * day) shaded and their bars blue, logged activities ([acts]) purple (left out of the walks), everything else grey, with hour labels.
 */
class WalkGraphView(ctx: Context, private val quarters: IntArray, private val walks: List<Pair<Int, Int>>, private val acts: List<Pair<Int, Int>>,
                    private val fromMin: Int = 6 * 60) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shade = Paint().apply { color = 0x332F7DD8 }
    private val base = Paint().apply { color = 0xFF3A4152.toInt(); strokeWidth = 1f * d }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.FAINT; textSize = 9.5f * d; textAlign = Paint.Align.CENTER }

    init { Scrubber.attach(this, hold = true) { x, _ -> scrub(x) } }

    /** Hold and slide: the quarter hour under your finger, its steps, and whether it's a walk or a logged activity. */
    private fun scrub(x: Float): Scrubber.Info? {
        val n = quarters.size
        if (n == 0 || width <= 0) return null
        val bw = width.toFloat() / n
        val q = (x / bw).toInt().coerceIn(0, n - 1)
        val start = fromMin + q * 15; val mid = start + 7
        fun hm(m: Int) = String.format(java.util.Locale.US, "%02d:%02d", (m / 60) % 24, m % 60)
        val (col, what) = when {
            walks.any { (a, b) -> mid in a until b } -> 0xFF4EA1FF.toInt() to " · walk"
            acts.any { (a, b) -> mid in a until b } -> 0xFF9A6FE0.toInt() to " · activity"
            else -> 0xFF6E7482.toInt() to ""
        }
        return Scrubber.Info(q * bw + bw / 2, emptyList(),
            listOf(Scrubber.Line("${hm(start)}–${hm(start + 15)}$what"), Scrubber.Line("${Steps.fmt(quarters[q])} steps", col)))
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val n = quarters.size
        if (n == 0) return
        val w = width.toFloat()
        val labelH = 12f * d
        val h = height - labelH
        val bw = w / n
        fun x(min: Int) = ((min - fromMin) / 15f * bw).coerceIn(0f, w)
        for ((a, b) in walks) c.drawRect(x(a), 0f, x(b), h, shade)
        val max = (quarters.maxOrNull() ?: 0).coerceAtLeast(1)
        for (q in 0 until n) {
            val v = quarters[q]
            if (v <= 0) continue
            val mid = fromMin + q * 15 + 7
            bar.color = when {
                walks.any { (a, b) -> mid in a until b } -> 0xFF4EA1FF.toInt()
                acts.any { (a, b) -> mid in a until b } -> 0xFF9A6FE0.toInt()
                else -> 0xFF6E7482.toInt()
            }
            val bh = (h * v / max).coerceAtLeast(2f * d)
            c.drawRect(q * bw + 0.5f * d, h - bh, (q + 1) * bw - 0.5f * d, h, bar)
        }
        c.drawLine(0f, h, w, h, base)
        for (hr in listOf(6, 9, 12, 15, 18, 21)) {
            val lx = x(hr * 60).coerceIn(8f * d, w - 8f * d)
            c.drawText(String.format(java.util.Locale.US, "%02d", hr), lx, height - 1f * d, label)
        }
    }
}
