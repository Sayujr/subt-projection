package dev.subt.trainingwidget

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * Today, small additions for the phases (the normal Today stays as it is):
 *  - the race ticker ("🏁 Half in 12 days · taper 3/14 · Changes ›"), which wins over the travel ticker (race rules win);
 *  - the taper card: Fatigue now → the taper target (range), the Fitness floor, the projected race morning ([Taper] targets, intervals.icu values);
 *  - the build-out "Refill the valley" card: Fitness now → the pre-trip Fitness, with a progress bar and "See build-out picks ›";
 *  - the tag chip on workouts the picks changed or added ("build-in" / "build-out" / "taper"); tapping it opens the Changes page.
 * Display only; every write goes through [PhaseWrites] on the picks screen.
 */
object PhaseUi {
    /** The race ticker, or null without a race phase today. */
    fun raceTicker(a: Activity, ui: GymUi, col: LinearLayout, ri: RacePhases.Info? = PhaseStore.raceInfo(a)): Boolean {
        ri ?: return false
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(4), ui.dp(2), ui.dp(4), ui.dp(8)) }
        r.addView(TextView(a).apply {
            text = RacePhases.ticker(ri); textSize = 13f; setTextColor(GymColors.DIM)
            // before the race and on race day the line opens the Race page (race week, taper targets)
            if (!ri.buildOut) {
                append(" ›"); setPadding(0, ui.dp(4), 0, ui.dp(4))
                setOnClickListener {
                    a.startActivity(android.content.Intent(a, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "RACE").putExtra(MainActivity.EXTRA_RACE, ri.race.date.toString()))
                }
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(a).apply {
            text = "Changes ›"; textSize = 13f; setTextColor(GymColors.LINK); setPadding(ui.dp(8), ui.dp(4), 0, ui.dp(4))
            setOnClickListener { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_CHANGES)) }
        })
        col.addView(r)
        return true
    }

    /** Taper: Fatigue now → target (range), Fitness floor, projected race morning. Only in a taper with enough history for targets. */
    fun taperCard(a: Activity, ui: GymUi, col: LinearLayout, ri: RacePhases.Info? = PhaseStore.raceInfo(a)) {
        ri ?: return
        if (ri.stage != RacePhases.Stage.TAPER) return
        val s = Prefs.snapshot(a) ?: return
        val race = s.races.firstOrNull { it.date == ri.race.date.toString() } ?: return
        val series = (s.days + s.proj).distinctBy { it.date }.sortedBy { it.date }
        val tt = Taper.targets(series, ri.race.date, race.category, RaceDistance.of(race.distanceM, race.name), Prefs.raceHistory(a)?.second.orEmpty(), Prefs.taperPreset(a)) ?: return
        val now = s.days.lastOrNull() ?: return
        val eve = series.firstOrNull { it.date == ri.race.date.minusDays(1).toString() }
        val c = ui.card(col)
        ui.label(c, "Taper · race-morning targets", "From the Race tab's taper targets (your recent Fitness peaks, the race's priority and distance). " +
            "Projected race morning: intervals.icu's projection with the plan as it is.")
        val fNow = now.atl.roundToInt()
        val onTarget = eve != null && eve.atl in tt.fatLo..tt.fatHi
        ui.row(c, "Fatigue $fNow → target ${tt.fatTarget.roundToInt()}", "${tt.fatLo.roundToInt()}–${tt.fatHi.roundToInt()}", GymColors.DIM)
        val floorOk = now.ctl >= tt.floor
        ui.row(c, "Fitness floor", "${now.ctl.roundToInt()} ≥ ${tt.floor.roundToInt()} " + if (floorOk) "✓" else "✗", if (floorOk) GymColors.GOOD else GymColors.WARN)
        if (eve != null) ui.row(c, "Projected race morning", "Fatigue ${eve.atl.roundToInt()} · Form ${FormCalc.fmt(eve.shownForm)}", if (onTarget) GymColors.GOOD else GymColors.WARN)
        ui.text(c, "Taper picks ›", 13f, GymColors.LINK, top = 6).apply {
            setOnClickListener { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_PICKS)) }
        }
    }

    /** Travel build-out: Fitness now → pre-trip Fitness, a progress bar, "See build-out picks ›". */
    fun refillCard(a: Activity, ui: GymUi, col: LinearLayout, ri: RacePhases.Info? = PhaseStore.raceInfo(a)) {
        if (ri != null) return   // race rules win
        val info = TravelStore.phase(a)
        if (info.phase != TravelPhases.Phase.BUILD_OUT) return
        val s = Prefs.snapshot(a) ?: return
        val pre = PhaseStore.preTripFitness(a, s) ?: return
        val t = TravelStore.trip(a) ?: return
        val now = s.days.lastOrNull()?.let { it.icuFit ?: it.ctl } ?: return
        val low = s.days.filter { it.date >= t.start.toString() }.minOfOrNull { it.icuFit ?: it.ctl } ?: now
        val prog = PhaseProj.refillProgress(now, pre, low)
        val c = ui.card(col)
        ui.label(c, "Build-out · refill the valley", "Fitness (intervals.icu) now against the value on the day before the trip, recorded once. " +
            "The bar runs from the low since the trip started to the pre-trip value.")
        ui.text(c, "${WhatIf.f1(now)} → ${WhatIf.f1(pre)}", 20f, GymColors.TEXT, bold = true, top = 2)
        ui.text(c, "Fitness · pre-trip", 12f, GymColors.FAINT)
        val bar = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { cornerRadius = ui.dp(5).toFloat(); setColor(GymColors.TRACK) }
        }
        bar.addView(View(a).apply { background = GradientDrawable().apply { cornerRadius = ui.dp(5).toFloat(); setColor(GymColors.GOOD) } },
            LinearLayout.LayoutParams(0, ui.dp(10), prog.toFloat().coerceAtLeast(0.001f)))
        bar.addView(View(a), LinearLayout.LayoutParams(0, ui.dp(10), (1 - prog).toFloat().coerceAtLeast(0.001f)))
        ui.addView(c, bar, top = 8)
        val today = LocalDate.now()
        val gap = pre - now
        val back = if (gap <= 0) null else runCatching {
            val base = WhatIf.baseLoads(s, today)
            WhatIf.simulate(s, today, base, WhatIf.planEnd(s, today))?.let { PhaseProj.backBy(it, pre) }
        }.getOrNull()
        ui.text(c, if (gap <= 0) "Refilled ✓" else "Gap ${WhatIf.f1(gap)} · " + (back?.let { "back by ${Gym.dayLabel(it)} as planned" } ?: "not back within the plan yet"),
            12.5f, if (gap <= 0) GymColors.GOOD else GymColors.DIM, top = 4)
        ui.text(c, "See build-out picks ›", 13f, GymColors.LINK, top = 6).apply {
            setOnClickListener { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_PICKS)) }
        }
    }

    /** A small tag chip ("build-in" / "build-out" / "taper") added to a Today workout row; tapping it opens the Changes page. */
    fun addTag(a: Activity, row: View, tag: BuildKit.Tag) {
        val ll = row as? LinearLayout ?: return
        val d = a.resources.displayMetrics.density
        val color = when (tag) { BuildKit.Tag.TAPER -> 0xFFE7C2F5.toInt(); BuildKit.Tag.BUILD_OUT -> 0xFFA8E6C3.toInt(); else -> 0xFFBFE0FF.toInt() }
        val bg = when (tag) { BuildKit.Tag.TAPER -> 0xFF3A1F44.toInt(); BuildKit.Tag.BUILD_OUT -> 0xFF1B3A28.toInt(); else -> 0xFF1E3A5F.toInt() }
        ll.addView(TextView(a).apply {
            text = tag.label; textSize = 11f; setTextColor(color)
            background = GradientDrawable().apply { cornerRadius = 6 * d; setColor(bg) }
            setPadding((6 * d).roundToInt(), (1 * d).roundToInt(), (6 * d).roundToInt(), (1 * d).roundToInt())
            contentDescription = "Changed by ${tag.label}: open the Changes page"
            setOnClickListener { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_CHANGES)) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = (6 * d).roundToInt(); gravity = Gravity.CENTER_VERTICAL
        })
    }
}
