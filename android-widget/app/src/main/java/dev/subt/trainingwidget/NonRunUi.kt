package dev.subt.trainingwidget

import android.app.Activity
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/**
 * Non-running steps on screen ([NonRunSteps]): the card on Streaks › Steps (7k streak, today's split, 14 days) and the travel-day switch
 * "Count running steps today" (Steps page and Today's travel view). Each part is guarded by its caller.
 */
object NonRunUi {
    private const val PURPLE = 0xFFB18CFF.toInt()

    /**
     * "Count running steps today": only on travel days (where the targets count non-running steps). Today only; off again tomorrow.
     * [onChange] redraws the screen.
     */
    fun toggleRow(a: Activity, parent: LinearLayout, onChange: (() -> Unit)?, topDp: Int = 8) {
        if (!runCatching { TravelStore.isTravellingForUi(a) }.getOrDefault(false)) return
        val ui = GymUi(a)
        val on = StepsStore.countRunningToday(a)
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(topDp), 0, 0) }
        val words = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        words.addView(TextView(a).apply { text = "Count running steps today"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(GymColors.TEXT) })
        words.addView(TextView(a).apply {
            text = if (on) "On: today's targets count all steps. Back to non-running steps tomorrow."
                   else "Travel: targets count non-running steps only."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setTextColor(GymColors.DIM)
        })
        r.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(Switch(a).apply {
            isChecked = on
            contentDescription = "Count running steps today"
            setOnCheckedChangeListener { _, checked ->
                StepsStore.setCountRunningToday(a, checked)
                onChange?.invoke()
            }
        })
        parent.addView(r)
    }

    /** The steps ring of the travel Focus view: today's target count ([StepsStore.targetToday]) against 20k, the week average of the same counts. */
    fun ring(a: Activity, v: StepsStore.View): FocusRings.Ring {
        val target = StepsStore.forTargets(a, v.steps)
        val avg = Steps.pace(target, v.today, java.time.LocalTime.now().hour).avg.toInt()
        return FocusRings.steps(target[v.today] ?: 0, avg, allAvg = v.pace.avg.toInt())
    }

    /** Streaks › Steps: the 7k non-running streak, today's steps minus run steps, the last 14 days of non-running steps, and the switch. */
    fun card(a: Activity, col: LinearLayout, v: StepsStore.View, onChange: (() -> Unit)?) {
        val ui = GymUi(a)
        val c = ui.card(col)
        ui.label(c, "Non-running steps",
            "A day's steps minus the steps of its runs. Run steps come from the RunSteps field on each run in intervals.icu (Garmin's strides × 2); " +
                "a run without it is estimated from its cadence × time (marked ≈). The ${Steps.k(NonRunSteps.LINE)} streak counts days in a row with " +
                "${Steps.fmt(NonRunSteps.LINE)}+ non-running steps (today counts once it's there). The ${Steps.k(Steps.PILL_LINE)} streaks above still count all steps. " +
                "On travel days every step target counts non-running steps, unless you switch on \"Count running steps today\".")
        val st = v.nonRunStreak
        val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(6), 0, 0) }
        top.addView(TextView(a).apply {
            text = "${st.current}"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f); setTextColor(PURPLE)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        })
        top.addView(TextView(a).apply {
            text = "  ${Steps.k(NonRunSteps.LINE)} non-running · day${if (st.current == 1) "" else "s"} in a row · best ${st.best}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(GymColors.DIM)
        })
        c.addView(top)
        val today = v.today
        val n = v.steps[today]
        if (n != null) {
            val run = v.runs[today]
            val non = v.nonRun[today] ?: n
            ui.text(c, "Today: " + NonRunSteps.breakdown(n, run), 13.5f, if (non >= NonRunSteps.LINE) GymColors.GOOD else GymColors.TEXT, top = 6)
        }
        // last 14 days of non-running steps against 7k
        val days = (13 downTo 0).map { today.minusDays(it.toLong()) }
        ui.addView(c, StepsUi.BarsView(a, days.map { (v.nonRun[it] ?: 0).toDouble() }, days.map { it.dayOfWeek.getDisplayName(java.time.format.TextStyle.NARROW, java.util.Locale.US) },
            days.map { d -> val x = v.nonRun[d] ?: 0; val col0 = if (x >= NonRunSteps.LINE) PURPLE else 0xFF3A4152.toInt(); if (d == today) (col0 and 0x00FFFFFF) or 0xB0000000.toInt() else col0 },
            listOf(NonRunSteps.LINE.toDouble()),
            days.map { d -> "${d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.US)} ${d.dayOfMonth} · " +
                (v.runs[d]?.let { NonRunSteps.runText(it) } ?: "no run") + if (d == today) " (so far)" else "" }, " non-running"), ui.dp(120), 8)
        toggleRow(a, c, onChange, 10)
    }
}
