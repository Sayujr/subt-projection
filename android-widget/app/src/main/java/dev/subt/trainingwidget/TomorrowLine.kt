package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.widget.LinearLayout
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** "Tomorrow" in one line on Today: the run, its best time and the gym. Only from 22:00 to midnight, and never on a trip. */
object TomorrowLine {
    val FROM: LocalTime = LocalTime.of(22, 0)

    /** Pure. */
    fun due(now: LocalTime, travelling: Boolean): Boolean = !travelling && now >= FROM
    fun due(ctx: Context): Boolean = due(LocalTime.now(), runCatching { TravelStore.isTravellingForUi(ctx) }.getOrDefault(false))

    /** "40 min easy · best 07:00–09:00 · gym: Squat"; [best] null with a run: no good time is known. Pure. */
    fun text(runs: List<String>, best: String?, gym: List<String>): String {
        val run = if (runs.isEmpty()) "no run" else runs.joinToString(" + ") + (best?.let { " · best $it" } ?: "")
        return listOfNotNull(run, gym.takeIf { it.isNotEmpty() }?.let { "gym: " + it.joinToString(" + ") }).joinToString(" · ").replaceFirstChar { it.uppercase() }
    }

    fun card(a: Activity, col: LinearLayout) {
        val d = LocalDate.now().plusDays(1)
        val l = RunWindows.weekRuns(a).filter { it.date == d.toString() && it.activityId == null }
        val runs = l.filter { it.type.contains("Run", ignoreCase = true) }
        val gym = l.filter { it.type.contains("Weight", ignoreCase = true) || it.name.startsWith("Gym", ignoreCase = true) }.filter { it !in runs }
        val best = if (runs.isEmpty()) null else runCatching { RunWindows.plan(a, d)?.takeIf { !it.noData }?.best?.let { RwText.range(it, ZoneId.systemDefault()) } }.getOrNull()
        val ui = GymUi(a)
        val c = ui.card(col)
        ui.label(c, "Tomorrow", right = "›", rightColor = GymColors.LINK)
        ui.text(c, text(runs.map { it.name }, best, gym.map { it.name.removePrefix("Gym: ").removePrefix("Gym · ") }), 15f, top = 4)
        c.setOnClickListener { RunWindowActivity.open(a, d) }
    }
}
