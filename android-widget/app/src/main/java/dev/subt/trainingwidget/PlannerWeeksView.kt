package dev.subt.trainingwidget

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Fitness gained each week as bars, your limit as a dashed line, weeks over a limit in orange. Tap a bar to pick its week. */
@SuppressLint("ViewConstructor")
class PlannerWeeksView(ctx: Context, private val weeks: List<Planner.Week>, private val limit: Double, private val picked: Int, private val onPick: (Int) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * d; color = GymColors.DIM; pathEffect = DashPathEffect(floatArrayOf(5 * d, 4 * d), 0f) }
    private val month = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH)

    init { contentDescription = "Fitness gained each week: " + weeks.joinToString(", ") { "${Swaps.dayLabel(it.end)} ${Planner.signed1(it.gain)}" + if (it.over) " over your limit" else "" } }

    private fun slot() = width.toFloat() / weeks.size

    override fun onDraw(c: Canvas) {
        if (weeks.isEmpty()) return
        val top = 18 * d; val bottom = height - 30 * d
        val hi = maxOf(weeks.maxOf { it.gain }, limit) * 1.08; val lo = minOf(0.0, weeks.minOf { it.gain }) * 1.15
        fun y(v: Double) = (bottom - (v - lo) / (hi - lo).coerceAtLeast(0.1) * (bottom - top)).toFloat()
        val w = slot(); val half = minOf(w * 0.36f, 15 * d); val zero = y(0.0)
        for ((i, k) in weeks.withIndex()) {
            val x = w * (i + 0.5f); val v = y(k.gain)
            bar.color = if (k.over) 0xFFE76624.toInt() else 0xFF338CED.toInt()
            bar.alpha = if (picked >= 0 && picked != i) 130 else 255
            val r = 4 * d
            // round at the value end, square on the zero line
            val p = Path().apply { addRoundRect(x - half, minOf(v, zero), x + half, maxOf(v, zero, minOf(v, zero) + d), if (k.gain >= 0) floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) else floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r), Path.Direction.CW) }
            c.drawPath(p, bar)
            txt.textSize = 11 * d * resources.configuration.fontScale.coerceAtMost(1.15f); txt.color = if (picked == i || k.over) GymColors.TEXT else GymColors.DIM
            c.drawText((if (k.over) "⚠" else "") + String.format(Locale.US, "%.1f", k.gain).replace("-", "−"), x, if (k.gain >= 0) v - 4 * d else v + 12 * d, txt)
            txt.color = if (picked == i) GymColors.TEXT else GymColors.DIM
            c.drawText("${k.end.dayOfMonth}", x, height - 15 * d, txt)
            if (i == 0 || weeks[i - 1].end.month != k.end.month) c.drawText(k.end.format(month), x, height - 3 * d, txt)
        }
        bar.alpha = 255
        c.drawLine(0f, y(limit), width.toFloat(), y(limit), dash)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP && weeks.isNotEmpty()) { performClick(); onPick((e.x / slot()).toInt().coerceIn(weeks.indices)) }
        return true
    }
}
