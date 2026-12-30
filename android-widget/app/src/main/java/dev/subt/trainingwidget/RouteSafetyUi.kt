package dev.subt.trainingwidget

import android.widget.LinearLayout
import android.widget.TextView
import android.view.ViewGroup
import kotlin.math.roundToInt

/** What a route avoids and what it is like after dark, on its card in the list and on its own page. */
object RouteSafetyUi {
    private fun pct(v: Double) = (v * 100).roundToInt()

    /** "Goes around Area X", or null when none is near. */
    fun around(pk: RouteFinder.Pick, areas: List<SafeAreas.Area>): String? =
        SafeAreas.near(areas, pk.bbox).takeIf { it.isNotEmpty() }?.let { l -> "Goes around " + l.joinToString(" and ") { it.name } }

    /** "After dark: 85% lit, 90% on main streets" and whether that is good enough; "Daylight only: through a park" when it isn't. */
    fun dark(pk: RouteFinder.Pick): Pair<String, Boolean>? {
        val k = pk.dark ?: return null
        val why = RouteFinder.nightWhy(pk.metrics(), false)
        return if (why == null) "After dark: ${pct(k.lit)}% lit, ${pct(k.main)}% on main streets" to true
        else "Daylight only: $why" to false
    }

    fun small(ui: GymUi, c: LinearLayout, pk: RouteFinder.Pick, o: RouteEngine.Output, inc: Incidents.Found? = null) {
        val a = around(pk, o.avoid.areas)
        val d = dark(pk)?.takeIf { o.dark || o.night || !it.second }
        val n = if (o.dark || o.night) Incidents.small(inc?.near?.get(pk.id)) else null
        if (a == null && d == null && n == null) return
        val r = FlowRow(c.context, ui.dp(10))
        fun t(s: String, col: Int) = r.addView(TextView(c.context).apply { text = s; textSize = 13f; setTextColor(col) })
        a?.let { t(it, GymColors.GOOD) }
        d?.let { t(it.first, if (it.second) GymColors.GOOD else GymColors.WARN) }
        n?.let { t(it, GymColors.WARN) }
        c.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(6) })
    }

    fun card(ui: GymUi, col: LinearLayout, pk: RouteFinder.Pick, o: RouteEngine.Output, inc: Incidents.Found? = null) {
        val c = ui.card(col)
        ui.text(c, "Safety", 15.5f, GymColors.TEXT, bold = true)
        val a = around(pk, o.avoid.areas)
        ui.text(c, "●  " + (a ?: "No areas to avoid near here in your trip note"), 14f, if (a != null) GymColors.GOOD else GymColors.DIM, top = 8)
        dark(pk)?.let { (t, ok) -> ui.text(c, "●  $t", 14f, if (ok) GymColors.GOOD else GymColors.WARN, top = 6) }
        val near = inc?.near?.get(pk.id)
        val (t, warn) = if (inc == null) "Checking police reports…" to false
            else if (near == null && inc.failed) "Police reports didn't load; open Routes again to retry" to false
            else Incidents.line(near)
        ui.text(c, "●  $t", 14f, if (warn) GymColors.WARN else GymColors.DIM, top = 6)
        ui.text(c, "From your trip note and the street lights on the map; main streets without light data count as lit. Police reports are counted from your door when you run or walk to the path. They cover Los Angeles (about two weeks behind) and Philadelphia. Not live: ask at the hotel too.", 12.5f, GymColors.DIM, top = 8)
    }

    /** Areas in the note without readable corners: routes can't go around them. */
    fun unplaced(ui: GymUi, col: LinearLayout, p: SafeAreas.Parsed) {
        if (p.noCorners.isEmpty()) return
        ui.text(ui.card(col), "Not avoided: ${p.noCorners.joinToString(", ")}. Its line in your trip note has no corners the app can read.", 13.5f, GymColors.WARN)
    }
}
