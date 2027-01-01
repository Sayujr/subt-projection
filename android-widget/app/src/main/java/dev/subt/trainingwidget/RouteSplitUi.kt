package dev.subt.trainingwidget

import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/** How much of a run is on the nice path (green) and how much is running there and back (blue): the bar and its words. */
object RouteSplitUi {
    private fun bar(ui: GymUi, col: LinearLayout, pk: RouteFinder.Pick, h: Int) {
        val b = LinearLayout(col.context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { cornerRadius = ui.dp(h).toFloat(); setColor(RouteColors.WATER) }
            clipToOutline = true
        }
        val n = RouteEngine.nicePct(pk).coerceIn(0, 100)
        b.addView(View(col.context).apply { setBackgroundColor(if (pk.kind == RouteFinder.Kind.DOOR) GymColors.FAINT else GymColors.GOOD) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, n.toFloat()))
        if (n < 100) b.addView(View(col.context), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 100f - n))
        ui.addView(col, b, h = ui.dp(h), top = 10)
    }

    /** Green is for a real path; plain streets from the door are grey. */
    private fun tone(p: RouteFinder.Pick) = if (p.kind == RouteFinder.Kind.DOOR) GymColors.DIM else GymColors.GOOD

    private fun apart(p: RouteFinder.Pick): String? = when (p.access.mode) {
        RouteFinder.Mode.WALK -> "Walk ${p.access.minutes} min each way, not part of the run"
        RouteFinder.Mode.DRIVE -> "Drive ${p.access.minutes} min each way, not part of the run"
        else -> null
    }

    /** On a route in the list: how it's run, the thin bar and the two shares. Nothing without your easy pace. */
    fun small(ui: GymUi, c: LinearLayout, pk: RouteFinder.Pick, known: Boolean, input: RouteEngine.Input? = null) {
        if (!known) return
        ui.text(c, RouteEngine.howText(pk), 13.5f, GymColors.TEXT, top = 4)
        input?.let { RouteEngine.turnWhere(pk, it) }?.let { ui.text(c, it, 13.5f, GymColors.TEXT, top = 2) }
        bar(ui, c, pk, 8)
        val (nice, there) = RouteEngine.splitText(pk)
        val r = FlowRow(c.context, ui.dp(8))
        fun t(s: String, col: Int) = r.addView(TextView(c.context).apply { text = s; textSize = 13f; setTextColor(col) })
        t(nice, tone(pk)); there?.let { t(it, RouteColors.WATER) }
        c.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(5) })
    }

    /** The card on a route's own page: "Your 1h00 here" with the shares in miles. */
    fun card(ui: GymUi, col: LinearLayout, pk: RouteFinder.Pick, runMin: Int, input: RouteEngine.Input? = null) {
        val c = ui.card(col).also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(10) }
        ui.text(c, "Your ${PlanCalc.dur(runMin)} here", 15.5f, GymColors.TEXT, bold = true)
        bar(ui, c, pk, 14)
        fun row(k: String, v: String, color: Int, size: Float = 14.5f) {
            val r = LinearLayout(c.context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(7), 0, 0) }
            r.addView(TextView(c.context).apply { text = k; textSize = size; setTextColor(color) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(TextView(c.context).apply { text = v; textSize = size; setTextColor(if (color == GymColors.DIM) color else GymColors.TEXT) })
            c.addView(r)
        }
        val (nice, there) = RouteEngine.splitText(pk)
        row(nice, RGeo.miKm(pk.niceM), tone(pk))
        there?.let { row(it, RGeo.miKm(pk.thereM), RouteColors.WATER) }
        if (there != null) row("Whole run, from your door", RGeo.miKm(pk.totalM), GymColors.DIM, 13f)
        ui.text(c, RouteEngine.howText(pk), 14f, if (pk.tooShort) GymColors.WARN else GymColors.TEXT, top = 10)
        input?.let { RouteEngine.turnWhere(pk, it) }?.let { ui.text(c, it, 14f, GymColors.TEXT, top = 2) }
        if (pk.reps > 1) ui.text(c, "The map and the course for your watch show it once.", 12.5f, GymColors.DIM, top = 2)
        apart(pk)?.let { ui.text(c, it, 13f, GymColors.DIM, top = 2) }
    }
}
