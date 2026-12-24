package dev.subt.trainingwidget

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.View
import kotlin.math.max

/** The course's heights with steeper uphill in amber and red, a green line where your plan changes, and your watts above. [Scrubber] scrubs it. */
@SuppressLint("ViewConstructor")
class RaceCourseView(ctx: Context, private val p: RaceCourse.Profile, private val plan: List<RaceWeek.Segment>) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d; strokeJoin = Paint.Join.ROUND; color = GymColors.TEXT }
    private val cut = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.5f * d; color = GymColors.GOOD }
    private val watts = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f * d; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * d; color = GymColors.FAINT }
    private val lo = p.pts.minOf { it.ele ?: 0.0 }
    private val hi = p.pts.maxOf { it.ele ?: 0.0 }

    init {
        contentDescription = "Course heights: " + RaceCourse.sizeText(p.totalM, null) + ", " + (if (p.climbs.size == 1) "1 climb" else "${p.climbs.size} climbs")
    }

    private fun top() = 40 * d
    private fun bottom() = height - 20 * d
    private fun left() = 2 * d
    private fun right() = width - 2 * d
    private fun xOf(m: Double) = left() + (right() - left()) * (m / p.totalM).coerceIn(0.0, 1.0).toFloat()
    /** A flat course looks flat: the graph never covers less than 40 m of height. */
    private fun yOf(e: Double) = (bottom() - (bottom() - top()) * (0.06 + 0.9 * (e - lo) / max(40.0, hi - lo))).toFloat()

    fun indexAt(x: Float): Int = p.indexAt(((x - left()) / max(1f, right() - left())).coerceIn(0f, 1f) * p.totalM)
    fun xAt(i: Int): Float = xOf(p.pts[i].d)
    fun yAt(i: Int): Float = yOf(p.pts[i].ele ?: lo)

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        if (width <= 0 || height <= 0) return
        val step = max(1f, d)
        var x = left()
        while (x < right()) {
            val i = indexAt(x + step / 2)
            val g = p.grades[i]
            fill.color = if (g >= RaceCourse.RED_GRADE) RouteProfile.RED else if (g >= RaceCourse.AMBER_GRADE) RouteProfile.AMBER else 0xFF344A68.toInt()
            c.drawRect(x, yAt(i), minOf(x + step + 0.5f, right()), bottom(), fill)
            x += step
        }
        val path = Path()
        var last = -10f
        for (i in p.pts.indices) {
            val px = xAt(i)
            if (i == 0) path.moveTo(px, yAt(i)) else if (px - last >= 1f || i == p.pts.lastIndex) path.lineTo(px, yAt(i)) else continue
            last = px
        }
        c.drawPath(path, line)

        val mi = p.totalMi
        for (m in RaceCourse.changes(plan, mi)) xOf(m * RGeo.M_PER_MI).let { c.drawLine(it, top() - 4 * d, it, bottom(), cut) }
        // your watts over each part, on a second row when the first is taken; one that fits on neither is in the list below
        val ends = floatArrayOf(-1e6f, -1e6f)
        for (s in plan) {
            if (s.fromMi >= mi) continue
            val t = if (s.filled) s.watts else "Set watts"
            watts.color = if (s.filled) GymColors.GOOD else GymColors.LINK
            val w = watts.measureText(t)
            val mid = (xOf(s.fromMi * RGeo.M_PER_MI) + xOf(s.toMi * RGeo.M_PER_MI)) / 2
            val at = (mid - w / 2).coerceIn(left(), max(left(), right() - w))
            val row = ends.indices.firstOrNull { at >= ends[it] + 6 * d } ?: continue
            ends[row] = at + w
            c.drawText(t, at, (if (row == 0) 28 else 12) * d, watts)
        }

        val every = RaceCourse.tick(mi)
        var m = 0.0
        while (m <= mi) {
            val t = RaceWeek.num(m)
            val w = mark.measureText(t)
            c.drawText(t, (xOf(m * RGeo.M_PER_MI) - w / 2).coerceIn(left(), max(left(), right() - w)), height - 5 * d, mark)
            m += every
        }
    }
}
