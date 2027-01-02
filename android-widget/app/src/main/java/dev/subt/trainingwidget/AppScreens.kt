package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.text.InputType
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.graphics.Bitmap
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Detailed in-app screens (Race, Recovery, SubT) built from normal views so they can scroll. */
class AppScreens(private val a: Activity, private val wDp: Int, private val onChange: () -> Unit = {}) {
    companion object {
        /** Which ⓘ notes you've opened (kept while the app runs). */
        val openInfo = mutableSetOf<String>()

        const val TRAVEL_TREADMILL = "🏃 outside 05–23 while travelling · 🏋 treadmill: any time"
        const val TRAVEL_NOTE = "While travelling the windows run 05:00–23:00 at the stop; outside them, or in rain, the treadmill fits any time. " +
            "The shade row is when today's top route (your saved pick first) is at least 60% shaded, from its shade by start hour."
    }

    private val d = a.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).roundToInt()
    private fun dpf(v: Float) = (v * d).roundToInt()

    private val TEXT = 0xFFF2F4F8.toInt()
    private val DIM = 0xFF9AA3B2.toInt()
    private val FAINT = 0xFF6B7386.toInt()
    private val GOOD = 0xFF3DD68C.toInt()
    private val WARN = 0xFFFFC53D.toInt()
    private val BAD = 0xFFFF7A7A.toInt()
    private val TILE = 0xFF222733.toInt()

    private val loc = Locale.getDefault()
    private val dm = DateTimeFormatter.ofPattern("d MMM", loc)
    private val edm = DateTimeFormatter.ofPattern("EEE d MMM", loc)

    // ---------------------------------------------------------------- building blocks

    private fun page(): Pair<ScrollView, LinearLayout> {
        val sv = ScrollView(a).apply { isVerticalScrollBarEnabled = false }
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(16)) }
        sv.addView(col)
        return sv to col
    }

    private fun card(parent: LinearLayout): LinearLayout {
        val c = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.tile_bg)
            setPadding(dp(14), dp(12), dp(14), dp(14))
        }
        parent.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        return c
    }

    private fun text(parent: LinearLayout, t: CharSequence, sp: Float = 14f, color: Int = TEXT, bold: Boolean = false, top: Int = 0): TextView {
        val tv = TextView(a).apply {
            text = t
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setLineSpacing(dpf(2f).toFloat(), 1f)
            setPadding(0, dp(top), 0, 0)
        }
        parent.addView(tv)
        return tv
    }

    private fun label(parent: LinearLayout, t: String, color: Int = DIM) =
        text(parent, t.uppercase(loc), 11f, color).apply { letterSpacing = 0.08f }

    private fun image(parent: LinearLayout, bmp: Bitmap, hDp: Int, hold: Boolean = false) {
        val iv = ImageView(a).apply { setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_XY }
        parent.addView(iv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(hDp)).apply { topMargin = dp(8) })
        ChartHits.get(bmp)?.let { Scrub.attach(iv, bmp, it, hold) }   // touch and drag to read values (hold first in lists)
    }

    private fun spans(vararg parts: Pair<String, Int>): CharSequence {
        val sb = SpannableStringBuilder()
        for ((t, c) in parts) {
            val s = sb.length; sb.append(t)
            sb.setSpan(ForegroundColorSpan(c), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    /** A row of cells; weights let the first column be wider. */
    private fun row(parent: LinearLayout, cells: List<Pair<CharSequence, Int>>, header: Boolean = false, weights: List<Float>? = null) {
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(if (header) 8 else 5), 0, dp(5)) }
        cells.forEachIndexed { i, (t, c) ->
            val tv = TextView(a).apply {
                text = t
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (header) 11f else 14f)
                setTextColor(c)
                gravity = if (i == 0) Gravity.START else Gravity.END
                if (header) letterSpacing = 0.06f
            }
            r.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weights?.getOrNull(i) ?: if (i == 0) 1.6f else 1f))
        }
        parent.addView(r)
    }

    private fun divider(parent: LinearLayout) {
        val v = View(a).apply { setBackgroundColor(0xFF2C3240.toInt()) }
        parent.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { topMargin = dp(2) })
    }

    /** "ⓘ How to read this": explanations stay folded away until you tap. */
    private fun info(parent: LinearLayout, t: CharSequence) {
        val key = t.toString().take(40)
        val body = TextView(a).apply {
            text = t; setTextColor(DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setLineSpacing(dpf(2f).toFloat(), 1f)
            setPadding(0, dp(4), 0, 0); visibility = if (key in openInfo) View.VISIBLE else View.GONE
        }
        val head = TextView(a).apply {
            text = "ⓘ  How to read this"; setTextColor(FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(8), 0, dp(2))
            setOnClickListener {
                val open = body.visibility != View.VISIBLE
                body.visibility = if (open) View.VISIBLE else View.GONE
                if (open) openInfo += key else openInfo -= key
            }
        }
        parent.addView(head); parent.addView(body)
    }

    private fun bullet(parent: LinearLayout, color: Int, t: CharSequence) {
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(7), 0, 0) }
        r.addView(TextView(a).apply { text = "●"; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f); setPadding(0, dp(3), dp(8), 0) })
        r.addView(TextView(a).apply {
            text = t; setTextColor(TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setLineSpacing(dpf(2f).toFloat(), 1f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        parent.addView(r)
    }

    /** Three side-by-side numbers: label, big value, small caption. */
    private fun stats3(parent: LinearLayout, items: List<Triple<String, Pair<String, Int>, String>>) {
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
        for ((lbl, value, cap) in items) {
            val c = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            c.addView(TextView(a).apply { text = lbl.uppercase(loc); letterSpacing = 0.08f; setTextColor(DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f) })
            c.addView(TextView(a).apply {
                text = value.first; setTextColor(value.second); setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            c.addView(TextView(a).apply { text = cap; setTextColor(FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f) })
            r.addView(c, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        parent.addView(r)
    }

    private fun chartW() = dp(wDp - 28)
    private fun fmt1(v: Double) = String.format(loc, "%.1f", v)
    private fun hm(minutes: Double): String { val m = minutes.roundToInt(); return "${m / 60}h${"%02d".format(m % 60)}" }
    private fun date(s: String) = runCatching { LocalDate.parse(s) }.getOrNull()

    /** Hevy workout title by local date (from the gym cache; empty without a Hevy key). */
    private fun hevyByDate(): Map<LocalDate, String> = runCatching {
        GymStore.hevyWorkouts(a).mapNotNull { h -> h.date()?.let { it to h.title } }.toMap()
    }.getOrDefault(emptyMap())

    private fun isWeights(w: Workout) = w.type.contains("weight", true) || w.type.contains("strength", true)

    /** Display name for an unnamed activity that was a gym session (display only; nothing is written to intervals.icu). */
    private fun gymLabel(w: Workout, hevy: Map<LocalDate, String>): String? {
        val unnamed = w.name.isBlank() || w.name.equals("Activity", true) || w.name.equals("Intervals.icu Activity", true) || w.name.equals(w.type, true)
        if (!unnamed) return null
        val d = date(w.date) ?: return null
        hevy[d]?.let { return "Gym · $it" }
        return if (isWeights(w)) "Gym" else null
    }

    private fun stats(v: List<Double>): Pair<Double, Double> {
        val m = v.average()
        val sd = sqrt(v.sumOf { (it - m) * (it - m) } / maxOf(1, v.size - 1))
        return m to sd
    }

    // ---------------------------------------------------------------- Race

    /** Form range usually wanted on race morning, by race priority. */
    private fun formTarget(category: String) = when (category) {
        "RACE_A" -> 10 to 25
        "RACE_C" -> 0 to 10
        else -> 5 to 15
    }

    fun race(raceIndex: Int): View {
        val (sv, col) = page()
        val s = Prefs.snapshot(a)
        val today = LocalDate.now()
        val races = s?.races.orEmpty().filter { it.date >= today.toString() }
        if (s == null || races.isEmpty()) {
            val c = card(col)
            text(c, if (s == null) "Loading…" else "No race planned", 18f, bold = true)
            text(c, "Add a race (A, B or C priority) to your intervals.icu calendar and it shows up here with a taper plan.", 14f, DIM, top = 6)
            if (s != null) text(c, "Add a race ›", 15f, 0xFF4EA1FF.toInt(), top = 10).setOnClickListener { RacesActivity.open(a, add = true) }
            return sv
        }
        val race = races[raceIndex.coerceIn(0, races.lastIndex)]
        val rd = LocalDate.parse(race.date)
        val eve = rd.minusDays(1)
        val daysTo = ChronoUnit.DAYS.between(today, rd)

        // Header
        val h = card(col)
        label(h, "Race · " + (race.category.removePrefix("RACE_").takeIf { it.length == 1 }?.let { "$it priority" } ?: ""))
        text(h, race.name, 20f, bold = true, top = 2)
        text(h, spans(
            (if (daysTo == 0L) "Today" else "$daysTo days") to TEXT,
            "  ·  ${rd.format(edm)}${race.type.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""}" to DIM,
        ), 16f, top = 2)
        // Priority: tap A / B / C to change it in intervals.icu (asks first)
        val cats = listOf("RACE_A", "RACE_B", "RACE_C")
        val creds = Prefs.credentials(a)
        if (race.eventId != null && creds != null) chipRow(h, listOf("A race", "B race", "C race"), cats.indexOf(race.category)) { i ->
            val cat = cats[i]
            if (cat == race.category) return@chipRow
            AlertDialog.Builder(a)
                .setTitle("Make ${race.name.take(40)} ${"ABC"[i]} priority?")
                .setMessage("This changes the race in your intervals.icu calendar. The taper targets here switch to ${"ABC"[i]}-race numbers.")
                .setPositiveButton("Change") { _, _ ->
                    Thread {
                        val r = runCatching { PreviewAsk.check(a); IcuApi(creds).updateEventCategory(race.eventId, cat) }
                        a.runOnUiThread {
                            android.widget.Toast.makeText(a, r.fold({ "✓ Now an ${"ABC"[i]} race. Refreshing…" }, { "Couldn't change it: ${ErrText.shown("AppScreens", it)}" }), android.widget.Toast.LENGTH_LONG).show()
                            if (r.isSuccess) Refresh.now(a, replace = true)
                        }
                    }.start()
                }
                .setNegativeButton("Cancel", null).show()
        }

        // The last 7 days before the race: race week cards right under the header
        RaceWeekUi.add(a, col, race)
        // Course, usual weather, finish time, cost, getting there, hotels
        RaceInfoUi.add(a, col, RaceInfo.of(a, race))

        // Series: history + projection, from 90 days before the race to race eve
        val series = (s.days + s.proj).distinctBy { it.date }.sortedBy { it.date }
        val start = rd.minusDays(90).toString()
        val window = series.filter { it.date >= start && it.date <= eve.toString() }
        val hasEve = window.lastOrNull()?.date == eve.toString()
        val dist = RaceDistance.of(race.distanceM, race.name)
        val history = Prefs.raceHistory(a)?.second.orEmpty()
        val preset = Prefs.taperPreset(a)
        val tt = Taper.targets(series, rd, race.category, dist, history, preset)
        val fatTarget = tt?.fatTarget

        if (window.size < 2) {
            val c = card(col)
            text(c, "Not enough fitness history yet to chart this race build-up.", 14f, DIM)
            return sv
        }
        val nowDay = s.days.lastOrNull()
        val eveTop = if (hasEve) window.last() else null
        if (eveTop != null) {
            val z = FormZone.of(eveTop.form)
            label(h, "Race day (morning)", DIM).apply { setPadding(0, dp(12), 0, 0) }
            stats3(h, listOf(
                Triple("Fitness", "${eveTop.ctl.roundToInt()}" to FormColors.FITNESS, nowDay?.let { "now ${it.ctl.roundToInt()}" } ?: ""),
                Triple("Fatigue", "${eveTop.atl.roundToInt()}" to FormColors.FATIGUE, nowDay?.let { "now ${it.atl.roundToInt()}" } ?: ""),
                Triple("Form", FormCalc.fmt(eveTop.form) to z.color, z.label),
            ))
        }
        CoachSheet.attach(a, h) { Coach.race(a, raceIndex) }
        val peakIdx = window.indices.maxBy { window[it].ctl }
        val peak = window[peakIdx]
        val floor = tt?.floor ?: peak.ctl * 0.9
        val ref = tt?.ref ?: peak.ctl
        val todayIdx = window.indexOfLast { it.date <= today.toString() }

        fun idxFor(dd: LocalDate) = window.indexOfFirst { it.date == dd.toString() }
        // Chart runs through race day itself; the race-morning values (end of the day before) get dots
        val chartDays = series.filter { it.date >= start && it.date <= rd.toString() }
        fun cIdx(dd: LocalDate) = chartDays.indexOfFirst { it.date == dd.toString() }
        val cps = listOf(
            "12 wk" to rd.minusWeeks(12), "3 wk" to rd.minusWeeks(3), "1 wk" to rd.minusWeeks(1),
            "race ${rd.format(dm)}" to rd,
        ).mapNotNull { (l, dd) -> cIdx(dd).takeIf { it >= 0 }?.let { it to l } }
        val chartToday = chartDays.indexOfLast { it.date <= today.toString() }
        val chartPeak = chartDays.indexOfFirst { it.date == peak.date }

        // Build-up chart
        val cc = card(col)
        label(cc, "Fitness build-up · last 3 months")
        image(cc, Charts.raceBuild(chartDays, chartToday, cps, chartPeak, floor, fatTarget, chartW(), dp(240), d, TILE,
            eveIndex = cIdx(eve).takeIf { it >= 0 }), 240)
        text(cc, spans(
            "━ Fitness " to FormColors.FITNESS, "(solid = done, dashed = planned)   " to FAINT,
            "━ Fatigue   " to FormColors.FATIGUE, "┅ fatigue target · fitness floor   " to DIM, "● race morning" to TEXT,
        ), 11f, top = 6)
        if (!hasEve) text(cc, "Your plan is projected only 12 weeks ahead, so race-day values appear once the race is within 12 weeks.", 12f, WARN, top = 6)

        // Checkpoints table
        val t = card(col)
        label(t, "Checkpoints · race day = morning (end of the day before)")
        row(t, listOf("" to FAINT, "FITNESS" to FAINT, "FATIGUE" to FAINT, "FORM" to FAINT, "% REF" to FAINT), header = true)
        divider(t)
        fun cpRow(name: String, dd: Day?, highlight: Boolean = false) {
            if (dd == null) return
            val z = FormZone.of(dd.form)
            val pct = (dd.ctl / ref * 100).roundToInt()
            val pctColor = when {
                !highlight -> DIM
                dd.ctl >= floor -> GOOD
                else -> BAD
            }
            val dl = date(dd.date)?.format(dm) ?: ""
            row(t, listOf(
                spans(name to (if (highlight) TEXT else DIM), "\n$dl" to FAINT) to TEXT,
                "${dd.ctl.roundToInt()}" to FormColors.FITNESS,
                "${dd.atl.roundToInt()}" to (if (highlight && tt != null) fatColor(dd.atl, tt) else FormColors.FATIGUE),
                FormCalc.fmt(dd.form) to z.color,
                "$pct%" to pctColor,
            ))
        }
        cpRow("Peak (3 mo)", peak)
        cpRow("12 weeks out", window.getOrNull(idxFor(rd.minusWeeks(12))))
        cpRow("3 weeks out", window.getOrNull(idxFor(rd.minusWeeks(3))))
        cpRow("1 week out", window.getOrNull(idxFor(rd.minusWeeks(1))))
        if (todayIdx >= 0 && window[todayIdx].date != eve.toString()) cpRow("Today", window[todayIdx])
        if (hasEve) cpRow("Race day", window.last(), highlight = true)

        // Targets from the formula: Fatigue is the target, Fitness a guardrail, Form the result
        val eveDay = if (hasEve) window.last() else null
        val tg = card(col)
        label(tg, "Race-morning targets · ${dist.label}, ${race.category.removePrefix("RACE_")} race")
        if (tt == null) {
            text(tg, "Not enough Fitness history before this race to set targets.", 14f, DIM, top = 4)
        } else {
            stats3(tg, listOf(
                Triple("Fatigue target", "${tt.fatTarget.roundToInt()}" to FormColors.FATIGUE, "range ${tt.fatLo.roundToInt()}–${tt.fatHi.roundToInt()}"),
                Triple("Fitness floor", "${tt.floor.roundToInt()}" to FormColors.FITNESS, "higher is fine"),
                Triple("Reference peak", "${tt.ref.roundToInt()}" to TEXT, "blended"),
            ))
            if (eveDay != null) {
                val okFit = eveDay.ctl >= tt.floor
                val fc = fatColor(eveDay.atl, tt)
                text(tg, spans(
                    "Projected: " to DIM,
                    "Fatigue ${eveDay.atl.roundToInt()} (${Taper.pct(eveDay.atl / tt.ref)}) " to fc, fatVerdict(eveDay.atl, tt) to fc,
                    "   Fitness ${eveDay.ctl.roundToInt()} (${Taper.pct(eveDay.ctl / tt.ref)}) " to TEXT, (if (okFit) "✓" else "⚠ below floor") to (if (okFit) GOOD else BAD),
                    "   → Form ${FormCalc.fmt(eveDay.form)}" to FormZone.of(eveDay.form).color,
                ), 15f, top = 10)
            }
            // Show the working
            val f = DateTimeFormatter.ofPattern("d MMM", loc)
            info(tg, "How it's worked out\n" +
                "Reference peak = 50% × 2-month peak ${tt.p60?.roundToInt() ?: "–"} + 30% × 3-month ${tt.p90?.roundToInt() ?: "–"} + 20% × 4-month ${tt.p120?.roundToInt() ?: "–"} = ${tt.ref.roundToInt()}\n" +
                "Fatigue range = ${Taper.pct(tt.f - 0.04)}–${Taper.pct(tt.f + 0.03)} of reference, target at the low end (${Taper.pct(tt.f - 0.03)}). Centre ${Taper.pct(tt.f)}: ${race.category.removePrefix("RACE_")} race, ${dist.label.lowercase(loc)}, ${listOf("strict", "standard", "relaxed")[preset]} preset → ${Taper.pct(tt.baseF)}" +
                (if (tt.personalF != null) ", blended 50/50 with your ${tt.personalN} improved race${if (tt.personalN > 1) "s" else ""} (${Taper.pct(tt.personalF)})" else ", not yet calibrated (load Past races)") +
                "\nFitness floor = ${Taper.pct(tt.g)} of reference (by distance and priority)\n\n" +
                (if (FormCalc.percent) "Form is (Fitness minus Fatigue) as a % of Fitness, as intervals.icu shows it, so it follows from these two." else "Form is Fitness minus Fatigue, so it follows from these two.") + " Change the strictness with the chips above.")
        }

        // Coach notes
        val cn = card(col)
        label(cn, "Coach notes")
        coachNotes(cn, s, race, races, eveDay, peak, tt, daysTo)
        info(cn, "Rule-of-thumb guidance from your intervals.icu data. It isn't medical advice.")
        return sv
    }

    private fun coachNotes(
        c: LinearLayout, s: Snapshot, race: Race, races: List<Race>, eve: Day?, peak: Day,
        tt: Taper.Targets?, daysTo: Long,
    ) {
        val today = LocalDate.now()
        if (eve != null) {
            // Fatigue target first: it's what decides race-day freshness
            if (tt != null) {
                val ka = LoadModel.K_FATIGUE
                when {
                    eve.atl > tt.fatHi -> {
                        // ATL falls by ~13 % of any load removed per day; spread a cut over the last 3 days
                        val excess = eve.atl - tt.fatTarget
                        val perDay = excess / (ka * (1 + (1 - ka) + (1 - ka) * (1 - ka)))
                        bullet(c, WARN, "Race-morning Fatigue ${eve.atl.roundToInt()} is above your ${tt.fatLo.roundToInt()}–${tt.fatHi.roundToInt()} range. " +
                            "Trimming about ${perDay.roundToInt()} load a day from the last 3 days (shorter or easier sessions, not total rest) would bring it to ${tt.fatTarget.roundToInt()}.")
                    }
                    eve.atl < tt.fatLo -> bullet(c, FormColors.FITNESS, "Race-morning Fatigue ${eve.atl.roundToInt()} is below the ${tt.fatLo.roundToInt()}–${tt.fatHi.roundToInt()} range, so you'd be fresher than you need to be. " +
                        "You could keep a little more steady running in the final week to protect Fitness.")
                    eve.atl > tt.fatTarget + 1 -> bullet(c, GOOD, "Race-morning Fatigue ${eve.atl.roundToInt()} is in your ${tt.fatLo.roundToInt()}–${tt.fatHi.roundToInt()} range but above the low-end target of ${tt.fatTarget.roundToInt()}. A slightly easier last 2–3 days would get you there.")
                    else -> bullet(c, GOOD, "Race-morning Fatigue ${eve.atl.roundToInt()} is at the low end of your ${tt.fatLo.roundToInt()}–${tt.fatHi.roundToInt()} range, right on target.")
                }
                if (eve.ctl < tt.floor) bullet(c, BAD, "Fitness ${eve.ctl.roundToInt()} would be under your ${tt.floor.roundToInt()} floor (${Taper.pct(tt.g)} of the ${tt.ref.roundToInt()} reference peak). The taper is too deep, so keep some volume and drop Fatigue with shorter, easier sessions rather than rest days.")
                else bullet(c, GOOD, "Fitness ${eve.ctl.roundToInt()} stays above the ${tt.floor.roundToInt()} floor. High Fitness is fine as long as Fatigue is managed.")
            }
            val form = eve.form
            if (form < 0) bullet(c, WARN, "Form ${FormCalc.fmt(form)}: you'd start the race carrying fatigue.")
            else if (form > FormZone.TRANSITION.lower) bullet(c, DIM, "Form ${FormCalc.fmt(form)} is in the Transition zone (very fresh), and some runners feel flat at this level. A short opener with a few race-pace minutes 1–2 days before helps.")
        }
        // Fatigue: how much it sheds into the race
        if (eve != null) {
            val recent = (s.days + s.proj).filter { it.date >= LocalDate.parse(race.date).minusDays(21).toString() && it.date <= eve.date }
            val peakAtl = recent.maxByOrNull { it.atl }
            if (peakAtl != null && peakAtl.atl > 0) {
                val dropPct = (1 - eve.atl / peakAtl.atl) * 100
                val txt = "Fatigue falls from ${peakAtl.atl.roundToInt()} (${date(peakAtl.date)?.format(dm)}) to ${eve.atl.roundToInt()} by race morning, " +
                    "${dropPct.roundToInt()}% lower. That drop is where race-day freshness comes from."
                when {
                    eve.atl > eve.ctl -> bullet(c, WARN, "$txt Fatigue is still above Fitness, so you'd start tired. Ease off in the final days.")
                    dropPct < 25 -> bullet(c, WARN, "$txt That's a small drop. Shorter, easier runs in the last week would help more.")
                    else -> bullet(c, GOOD, txt)
                }
            }
        }
        // Phase advice
        val days = s.days
        val ramp = days.lastOrNull()?.rampRate ?: if (days.size >= 8) days.last().ctl - days[days.size - 8].ctl else null
        when {
            daysTo <= 3 -> bullet(c, FormColors.FITNESS, "Final days: keep runs short and easy with a few strides. Sleep, carbs and hydration matter more than training now.")
            daysTo <= 10 -> bullet(c, FormColors.FITNESS, "Taper: cut volume by about 40–60% while keeping some race-pace work, so you stay sharp without adding fatigue.")
            daysTo <= 21 -> bullet(c, FormColors.FITNESS, "Last block: your final long run and key session belong here. Start the taper about 10–14 days before a half or 7–10 days before a 10K.")
            ramp != null -> {
                val rr = fmt1(ramp)
                when {
                    ramp > 8 -> bullet(c, WARN, "Fitness is ramping $rr/week, which is steep. Watch resting HR and sleep, and add a lighter week if they slip.")
                    ramp < 0 -> bullet(c, WARN, "Fitness has fallen $rr over the last week. That's fine in a recovery week; otherwise consistency is what builds it.")
                    else -> bullet(c, GOOD, "Fitness is building $rr/week, a sustainable ramp.")
                }
            }
        }
        // Heavy session right before the race
        val rd = LocalDate.parse(race.date)
        s.week.filter { it.status == WorkoutStatus.PLANNED && it.load >= 60 }
            .firstOrNull { val dd = date(it.date); dd != null && dd.isBefore(rd) && !dd.isBefore(rd.minusDays(2)) }
            ?.let { bullet(c, WARN, "\"${it.name}\" (load ${it.load}) is planned ${ChronoUnit.DAYS.between(date(it.date), rd)} day(s) before the race. Consider moving it or making it easier.") }
        // Recovery signals
        val rhr = s.days.mapNotNull { it.rhr }
        if (rhr.size >= 14) {
            val base = rhr.dropLast(7).average()
            val delta = rhr.takeLast(7).average() - base
            if (delta >= 3) bullet(c, WARN, "Resting HR is up ${fmt1(delta)} bpm on your normal (${base.roundToInt()}). Prioritise sleep, hydrate, and take an extra easy day if it stays high.")
        }
        val sleep = s.days.mapNotNull { it.sleepSecs?.div(60)?.takeIf { m -> m <= 14 * 60 } }
        if (sleep.size >= 5 && sleep.takeLast(7).average() < 420) {
            bullet(c, WARN, "Sleep is averaging ${hm(sleep.takeLast(7).average())}. Aim for 8 hours or more in the nights before the race.")
        }
        // Next race soon after
        val idx = races.indexOf(race)
        races.getOrNull(idx + 1)?.let { nx ->
            val gap = ChronoUnit.DAYS.between(rd, LocalDate.parse(nx.date))
            if (gap in 1..35) bullet(c, FormColors.FITNESS, "Next: ${nx.name} is $gap days later. Plan 3–5 easy days after this race, then a short mini-taper to bring Form back to about +5…+10.")
        }
        if (today.isAfter(rd)) bullet(c, DIM, "This race is in the past.")
    }

    private fun fatColor(atl: Double, tt: Taper.Targets) = when {
        atl > tt.fatHi -> WARN
        atl < tt.fatLo -> 0xFF5EC8FF.toInt()
        else -> GOOD
    }

    private fun fatVerdict(atl: Double, tt: Taper.Targets) = when {
        atl > tt.fatHi -> "⚠ above range"
        atl < tt.fatLo -> "fresher than needed"
        else -> "✓"
    }

    // ---------------------------------------------------------------- Past races

    fun pastRaces(col: LinearLayout, loading: Boolean, error: String?, onRefresh: () -> Unit) {
        val cached = Prefs.raceHistory(a)
        val top = card(col)
        label(top, "Past races · last 3 years")
        text(top, when {
            loading -> "Loading your races from intervals.icu…"
            error != null -> "Couldn't load: $error"
            cached != null -> "Updated ${android.text.format.DateFormat.getTimeFormat(a).format(java.util.Date(cached.first))} · tap to refresh"
            else -> "Tap to load"
        }, 13f, if (error != null) WARN else FAINT, top = 2).setOnClickListener { onRefresh() }
        val list = cached?.second.orEmpty().filter { it.seconds != null }
        if (cached == null) return
        if (list.isEmpty()) { text(top, "No past A/B/C races with a recorded run found.", 15f, DIM, top = 8); return }

        // Summary by distance
        val byDist = list.groupBy { RaceDistance.of(it.distanceM, it.name) }
        val sum = card(col)
        label(sum, "By distance")
        row(sum, listOf("DISTANCE" to FAINT, "RACES" to FAINT, "BEST" to FAINT, "LATEST" to FAINT, "CHANGE" to FAINT), header = true,
            weights = listOf(1.2f, 0.7f, 1.1f, 1.1f, 1.1f))
        divider(sum)
        for (dd in RaceDistance.entries) {
            val l = byDist[dd]?.sortedBy { it.date } ?: continue
            val best = l.minOf { it.seconds!! }
            val change = if (l.size >= 2) l.last().seconds!! - l.first().seconds!! else null
            row(sum, listOf(
                dd.label to TEXT, "${l.size}" to DIM, t(best) to GOOD, t(l.last().seconds!!) to TEXT,
                (change?.let { (if (it < 0) "−" else "+") + t(abs1(it)) } ?: "–") to (if (change != null && change < 0) GOOD else if (change != null) BAD else FAINT),
            ), weights = listOf(1.2f, 0.7f, 1.1f, 1.1f, 1.1f))
        }
        // Times chart for the distance raced most
        byDist.filterKeys { it != RaceDistance.OTHER }.maxByOrNull { it.value.size }?.takeIf { it.value.size >= 2 }?.let { (dd, l) ->
            val pts = l.mapNotNull { r -> date(r.date)?.let { it to r.seconds!! / 60 } }
            image(sum, Charts.timeChart(pts, pts.minOf { it.first }.minusDays(20), pts.maxOf { it.first }.plusDays(20), GOOD, chartW(), dp(150), d, TILE,
                scatter = false, invert = true, fmt = { m -> "%d:%02d".format(m.toInt(), ((m - m.toInt()) * 60).roundToInt()) }), 150)
            info(sum, "${dd.label} times (minutes), with faster plotted higher.")
        }

        // Each race, newest first, against the previous race at the same distance
        for (r in list.sortedByDescending { it.date }) {
            val dd = RaceDistance.of(r.distanceM, r.name)
            val prev = byDist[dd].orEmpty().filter { it.date < r.date }.maxByOrNull { it.date }.takeIf { dd != RaceDistance.OTHER }
            val c = card(col)
            label(c, "${date(r.date)?.format(edm) ?: r.date} ${date(r.date)?.year ?: ""} · ${r.category.removePrefix("RACE_")} race · ${dd.label}")
            text(c, r.name, 17f, bold = true, top = 2)
            val km = (r.distanceM ?: dd.metres) / 1000
            val pace = if (km > 0) r.seconds!! / km / 60 else null
            stats3(c, listOf(
                Triple("Time", t(r.seconds!!) to TEXT, pace?.let { Fmt.paceMi(it) } ?: ""),
                Triple("Avg HR", (r.avgHr?.roundToInt()?.toString() ?: "–") to 0xFFFF7A90.toInt(), Fmt.dist2(km * 1000)),
                Triple("Race-morning Form", (if (r.eveCtl != null && r.eveAtl != null) FormCalc.fmt(FormCalc.of(r.eveCtl, r.eveAtl)) else "–") to
                    (if (r.eveCtl != null && r.eveAtl != null) FormZone.of(FormCalc.of(r.eveCtl, r.eveAtl)).color else DIM), ""),
            ))
            val refP = Taper.reference(r.peak60, r.peak90, r.peak120)
            if (r.eveCtl != null && r.eveAtl != null && refP != null) {
                text(c, spans(
                    "Fitness ${r.eveCtl.roundToInt()} (${Taper.pct(r.eveCtl / refP)} of ref peak ${refP.roundToInt()})" to FormColors.FITNESS,
                    "  ·  " to FAINT,
                    "Fatigue ${r.eveAtl.roundToInt()} (${Taper.pct(r.eveAtl / refP)})" to FormColors.FATIGUE,
                ), 13f, top = 6)
            }
            val prevSec = prev?.seconds
            if (prev != null && prevSec != null) {
                val delta = r.seconds!! - prevSec
                val per = if (km > 0) delta / km else 0.0
                text(c, spans(
                    (if (delta < 0) "▲ ${t(-delta)} faster" else if (delta > 0) "▼ ${t(delta)} slower" else "＝ same time") to (if (delta < 0) GOOD else if (delta > 0) BAD else DIM),
                    " than ${prev.name.take(30)} (${date(prev.date)?.format(dm)} ${date(prev.date)?.year}), ${if (per < 0) "−" else "+"}${Fmt.perMi(per)}" to DIM,
                ), 14f, top = 6)
                val pr = Taper.reference(prev.peak60, prev.peak90, prev.peak120)
                if (pr != null && refP != null && prev.eveAtl != null && r.eveAtl != null) {
                    text(c, "Going in: reference peak ${pr.roundToInt()} → ${refP.roundToInt()}, race-morning Fatigue ${Taper.pct(prev.eveAtl / pr)} → ${Taper.pct(r.eveAtl / refP)} of peak.", 12f, FAINT, top = 4)
                }
            } else if (dd != RaceDistance.OTHER) text(c, "Your first ${dd.label} in this period.", 12f, FAINT, top = 6)
        }
        info(col, "Races where you beat your previous time at that distance calibrate your Fatigue target on upcoming races.")
    }

    // ---------------------------------------------------------------- Recovery

    fun recovery(period: Int): View {
        val (sv, col) = page()
        val s = Prefs.snapshot(a)
        if (s == null) { text(card(col), "Loading…", 16f); return sv }
        val today = LocalDate.now()
        val start = today.minusDays(period - 1L)
        val days = s.days.filter { it.date >= start.toString() }
        val pLabel = Periods.label(period)
        val signals = mutableListOf<Pair<Int, String>>()

        // Summary first (filled after computing signals)
        val summary = card(col)
        HabitsUi.recoveryLink(a, col)   // only while Daily habits is on
        LastNight.now(a, today)?.let { n ->
            val c = card(col); label(c, "Last night")
            text(c, n.title, 20f, if (n.off.isEmpty()) GOOD else WARN, bold = true, top = 2)
            c.addView(LastNightView(a, n), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            text(c, n.line(), 13f, DIM, top = 4)
            info(c, "The green band is your usual range: your average of the last ${LastNight.NIGHTS} nights, give or take ${LastNight.WIDE} times how much it normally moves. Amber is outside it on the side that matters: resting HR or breathing high, HRV or sleep low. Two or more together send one notice in the morning.")
        }

        fun dailyCard(
            title: String, color: Int, values: List<Pair<LocalDate, Double>>, unit: String, higherIsBetter: Boolean,
            fmtV: (Double) -> String, whatItMeans: String,
        ) {
            val c = card(col)
            label(c, title, color)
            if (values.isEmpty()) {
                text(c, "No $title data in intervals.icu for this period.", 14f, DIM, top = 4)
                info(c, whatItMeans)
                return
            }
            val v = values.map { it.second }
            val baseVals = if (v.size > 10) v.dropLast(7) else v
            val (mean, sd) = stats(baseVals)
            val recent = v.takeLast(7).average()
            val delta = recent - mean
            val good = if (higherIsBetter) delta >= -0.5 * sd else delta <= 0.5 * sd
            val bad = if (higherIsBetter) delta < -sd else delta > sd
            val col2 = if (bad) BAD else if (good) GOOD else WARN
            text(c, spans(fmtV(v.last()) to TEXT, " $unit · latest" to DIM), 24f, bold = true, top = 2)
            text(c, spans(
                "7-day avg ${fmtV(recent)} " to TEXT,
                "(${if (delta >= 0) "+" else ""}${fmt1(delta)} vs your normal ${fmtV(mean - sd)}–${fmtV(mean + sd)})" to col2,
            ), 14f, top = 2)
            image(c, Charts.timeChart(values, start, today, color, chartW(), dp(150), d, TILE,
                band = (mean - sd) to (mean + sd), fmt = fmtV), 150)
            info(c, "Shaded band = your normal range (average ± 1 SD over $pLabel). $whatItMeans")
            if (bad) signals += BAD to "$title ${if (higherIsBetter) "below" else "above"} normal (${fmtV(recent)} $unit vs ${fmtV(mean)})"
            else if (!good) signals += WARN to "$title drifting ${if (higherIsBetter) "down" else "up"}"
            else signals += GOOD to "$title normal"
        }

        fun withToday(list: List<Pair<LocalDate, Double>>, v: Double?) = if (v == null) list else list.filter { it.first != today } + (today to v)
        dailyCard("Resting HR", 0xFFFF7A90.toInt(), withToday(days.mapNotNull { dd -> dd.rhr?.let { date(dd.date)!! to it } }, Prefs.rhrOverride(a)), "bpm", false,
            { it.roundToInt().toString() },
            "Higher than normal often means fatigue, illness, heat, alcohol or short sleep.")
        dailyCard("HRV", 0xFF2DD4BF.toInt(), withToday(days.mapNotNull { dd -> dd.hrv?.let { date(dd.date)!! to it } }, Prefs.hrvOverride(a)), "ms", true,
            { it.roundToInt().toString() },
            "Lower than normal suggests your body is still absorbing stress. Higher means well recovered.")

        // Sleep (target band 7–9 h)
        run {
            val c = card(col)
            val color = 0xFF8C9EFF.toInt()
            label(c, "Sleep", color)
            val raw = days.mapNotNull { dd -> dd.sleepSecs?.let { dd.date to it / 3600.0 } }
            // Nights over 14 h are tracking errors (watch left recording): leave them out
            val bad = raw.filter { it.second > 14 }
            val vals = raw.filter { it.second <= 14 }.map { date(it.first)!! to it.second }
            if (vals.isEmpty()) { text(c, "No sleep data in intervals.icu for this period.", 14f, DIM, top = 4); return@run }
            for ((bd, hrs) in bad) {
                val dl = date(bd)?.format(edm) ?: bd
                text(c, spans("Left out $dl: ${hm(hrs * 60)} recorded, likely a tracking error.  " to WARN, "Set to 8h in intervals.icu ›" to FormColors.FITNESS), 13f, top = 4)
                    .setOnClickListener { fixSleep(bd, hrs) }
            }
            val avg7 = vals.takeLast(7).map { it.second }.average()
            val colr = when { avg7 >= 7 -> GOOD; avg7 < 6 -> BAD; else -> WARN }
            text(c, spans(hm(vals.last().second * 60) to TEXT, " last night" to DIM), 24f, bold = true, top = 2)
            text(c, spans("7-day avg ${hm(avg7 * 60)}" to colr, "   ·   ${pLabel} avg ${hm(vals.map { it.second }.average() * 60)}" to DIM), 14f, top = 2)
            image(c, Charts.timeChart(vals, start, today, color, chartW(), dp(150), d, TILE,
                band = 7.0 to 9.0, bandColor = GOOD, fmt = { "${it.roundToInt()}h" }), 150)
            info(c, "Green band = 7–9 h, the range most athletes recover best in.")
            signals += colr to (if (colr == GOOD) "Sleep on target" else "Sleep short (${hm(avg7 * 60)} avg)")
        }

        // Run metrics (last ~90 days available)
        val runStart = maxOf(start, today.minusDays(89))
        val runs = s.runs.filter { it.date >= runStart.toString() }
        run {
            val c = card(col)
            label(c, "HR drift (aerobic decoupling)", 0xFFFF9F5A.toInt())
            val pts = runs.filter { it.seconds >= 1800 && it.decoupling != null }.mapNotNull { r -> date(r.date)?.let { it to r.decoupling!! } }
            if (pts.isEmpty()) {
                text(c, "No decoupling values on runs of 30 min or more. intervals.icu computes them for steady runs with HR.", 14f, DIM, top = 4)
                return@run
            }
            val last5 = pts.takeLast(5).map { it.second }.average()
            val colr = when { last5 < 5 -> GOOD; last5 < 10 -> WARN; else -> BAD }
            text(c, spans(fmt1(last5) to TEXT, " % · average of last ${minOf(5, pts.size)} runs" to DIM), 24f, bold = true, top = 2)
            text(c, when {
                last5 < 5 -> "Under 5%: heart rate stays steady for the same output, so your aerobic durability is good."
                last5 < 10 -> "5–10%: moderate drift. Common with fatigue, heat, dehydration or pacing above aerobic."
                else -> "Over 10%: big drift. You're tired or running too hard for your current base."
            }, 14f, colr, top = 2)
            image(c, Charts.timeChart(pts, runStart, today, 0xFFFF9F5A.toInt(), chartW(), dp(150), d, TILE,
                threshold = 5.0, scatter = true, fmt = { "${it.roundToInt()}%" }), 150)
            info(c, "Dots = runs of 30 min or more, line = 5-run average, dashed = the 5% line. Most meaningful on steady runs.")
            signals += colr to "HR drift ${fmt1(last5)}%"
        }
        run {
            val usePower = runs.count { it.powerHr != null } >= 3
            val pts = runs.mapNotNull { r ->
                val v = if (usePower) r.powerHr else r.ef
                v?.let { vv -> date(r.date)?.let { it to vv } }
            }
            val c = card(col)
            label(c, if (usePower) "Power : HR" else "Efficiency factor", 0xFF4EA1FF.toInt())
            if (pts.size < 3) {
                text(c, "Not enough runs with power or efficiency values yet.", 14f, DIM, top = 4)
                return@run
            }
            val v = pts.map { it.second }
            val recent = v.takeLast(5).average()
            val before = v.dropLast(5).takeLast(10).ifEmpty { v }.average()
            val ch = (recent / before - 1) * 100
            val colr = if (ch >= 1) GOOD else if (ch <= -3) BAD else WARN
            text(c, spans(String.format(loc, "%.2f", recent) to TEXT, " · last 5 runs" to DIM), 24f, bold = true, top = 2)
            text(c, "${if (ch >= 0) "+" else ""}${fmt1(ch)}% vs the runs before. " +
                (if (ch >= 1) "More output per heartbeat: aerobic fitness improving or well recovered."
                else if (ch <= -3) "Less output per heartbeat: often fatigue, heat or illness."
                else "Holding steady."), 14f, colr, top = 2)
            image(c, Charts.timeChart(pts, runStart, today, 0xFF4EA1FF.toInt(), chartW(), dp(150), d, TILE,
                scatter = true, fmt = { String.format(loc, "%.2f", it) }), 150)
            info(c, (if (usePower) "Average power ÷ average HR" else "Output ÷ heart rate") + " per run. Higher is better. Compare similar runs (easy with easy).")
            signals += colr to "Efficiency ${if (ch >= 0) "+" else ""}${fmt1(ch)}%"
        }
        // SubT HR from the repo's data
        run {
            val sub = Prefs.subt(a) ?: return@run
            val months = sub.months.filter { !it.outlier && it.hr != null }.takeLast(12)
            if (months.size < 2) return@run
            val c = card(col)
            label(c, "Heart rate during SubT laps", 0xFFFF9F5A.toInt())
            val last = months.last()
            val ref = months.getOrNull(months.size - 4) ?: months.first()
            val effCh = ((last.efficiency!! / ref.efficiency!!) - 1) * 100
            val colr = if (effCh >= 1) GOOD else if (effCh <= -2) BAD else WARN
            val mn = { m: SubtMonth -> runCatching { LocalDate.parse(m.month + "-01").format(DateTimeFormatter.ofPattern("MMM", loc)) }.getOrDefault(m.month) }
            text(c, spans("${last.hr!!.roundToInt()}" to TEXT, " bpm at ${Fmt.pace(last.pace)} · ${mn(last)}" to DIM), 24f, bold = true, top = 2)
            text(c, "vs ${ref.hr!!.roundToInt()} bpm at ${Fmt.pace(ref.pace)} in ${mn(ref)}: ${if (effCh >= 0) "+" else ""}${fmt1(effCh)}% speed per heartbeat. " +
                (if (effCh >= 1) "You're getting faster for the same effort." else if (effCh <= -2) "Less speed per beat. Check fatigue." else "About the same."), 14f, colr, top = 2)
            val pts = months.mapNotNull { m -> runCatching { LocalDate.parse(m.month + "-15") }.getOrNull()?.let { it to m.hr!! } }
            image(c, Charts.timeChart(pts, pts.first().first.minusDays(15), pts.last().first.plusDays(15), 0xFFFF9F5A.toInt(),
                chartW(), dp(140), d, TILE, fmt = { it.roundToInt().toString() }), 140)
            info(c, "Monthly median HR on SubT laps. Lower HR at the same or faster pace means adaptation.")
            signals += colr to "SubT efficiency ${if (effCh >= 0) "+" else ""}${fmt1(effCh)}%"
        }

        // Fill summary
        val bads = signals.count { it.first == BAD }
        val warns = signals.count { it.first == WARN }
        val (verdict, vc) = when {
            bads >= 2 -> "Recovery needed" to BAD
            bads == 1 || warns >= 2 -> "Take it a bit easier" to WARN
            else -> "Good to train" to GOOD
        }
        label(summary, "Readiness · $pLabel")
        text(summary, verdict, 22f, vc, bold = true, top = 2)
        signals.forEach { (c, t) -> bullet(summary, c, t) }
        info(summary, "Based on resting HR, HRV, sleep, HR drift, efficiency and SubT HR. One bad night isn't a trend. Look for several signals together.")
        return sv
    }

    /** Corrects a wrong sleep value in intervals.icu (after confirmation), then refreshes. */
    private fun fixSleep(dateStr: String, hrs: Double) {
        val creds = Prefs.credentials(a) ?: return
        AlertDialog.Builder(a)
            .setTitle("Fix sleep on ${date(dateStr)?.format(edm) ?: dateStr}?")
            .setMessage("intervals.icu has ${hm(hrs * 60)} of sleep for this night. Set it to 8h 00m in your intervals.icu wellness data?")
            .setPositiveButton("Set to 8 h") { _, _ ->
                Thread {
                    val r = runCatching { PreviewAsk.check(a); IcuApi(creds).updateWellness(dateStr, org.json.JSONObject().put("sleepSecs", 8 * 3600)) }
                    a.runOnUiThread {
                        android.widget.Toast.makeText(a, r.fold({ "Updated. Refreshing…" }, { "Couldn't update: ${ErrText.shown("AppScreens", it)}" }), android.widget.Toast.LENGTH_LONG).show()
                        if (r.isSuccess) Refresh.now(a, replace = true)
                    }
                }.start()
            }
            .setNegativeButton("Cancel", null).show()
    }

    /** Asks for a race time as m:ss or h:mm:ss. */
    private fun askTime(title: String, current: Double?, onValue: (Double?) -> Unit) {
        val et = EditText(a).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = "e.g. 20:45 or 1:32:10"
            setText(current?.let { t(it) } ?: "")
            setTextColor(TEXT)
        }
        AlertDialog.Builder(a).setTitle(title).setView(et)
            .setPositiveButton("Save") { _, _ ->
                val parts = et.text.toString().trim().split(":").mapNotNull { it.trim().toIntOrNull() }
                val sec = when (parts.size) { 2 -> parts[0] * 60 + parts[1]; 3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]; else -> null }
                onValue(sec?.toDouble()); onChange()
            }
            .setNeutralButton("Clear") { _, _ -> onValue(null); onChange() }
            .setNegativeButton("Cancel", null).show()
    }

    /** Your actual bests (intervals.icu or entered) plus the race-gap choice they feed. */
    private fun pbCard(col: LinearLayout, cur: Double) {
        val pbs = Prefs.effectivePbs(a)
        val c = card(col)
        label(c, "Your bests · last 12 months")
        fun cap(p: Pb?) = p?.let { listOfNotNull(it.date?.let { d -> date(d)?.format(dm) }, it.name?.take(18)).joinToString(" · ") } ?: "tap Edit to add"
        stats3(c, listOf(
            Triple("5K", (pbs.fiveK?.let { t(it.seconds) } ?: "–") to GOOD, cap(pbs.fiveK)),
            Triple("10K", (pbs.tenK?.let { t(it.seconds) } ?: "–") to TEXT, cap(pbs.tenK)),
            Triple("Half", (pbs.half?.let { t(it.seconds) } ?: "–") to TEXT, cap(pbs.half)),
        ))
        val edits = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, 0) }
        for ((key, lbl) in listOf("5k" to "5K", "10k" to "10K", "hm" to "Half")) {
            edits.addView(TextView(a).apply {
                text = "Edit $lbl"; setTextColor(FormColors.FITNESS); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setOnClickListener { askTime("Your $lbl PB", Prefs.manualPb(a, key)) { Prefs.setManualPb(a, key, it) } }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        c.addView(edits)
        if (Prefs.pbs(a) == null) text(c, "Still loading PBs from intervals.icu. Tap ⟳ on any screen, or enter them with Edit.", 12f, FAINT, top = 4)
        if (pbs.fiveK != null || pbs.half != null) {
            SubtModel.calibrate(a)
            val b = SubtModel.BASIS
            text(c, spans(
                "Your SubT is " to DIM, SubtModel.ratioText() to TEXT, " than threshold pace" to DIM,
                (if (b != null) ", measured at your ${t(b.seconds)} 5K${b.date?.let { d -> date(d)?.let { " of ${it.format(dm)}" } } ?: ""}." else ", measured at your half.") to DIM,
            ), 13f, top = 10)
            raceTimesPick(c)
            info(c, "Predictions are never shown slower than a best you've already run. The 5K used is your best of the last 12 months. When it is over 6 months old, your fastest 5K since then is used.")
        }
    }

    private var timesOpen = false
    /** Plain VDOT times, or half and marathon from your own half best. Closed until tapped. */
    private fun raceTimesPick(c: LinearLayout) {
        val adj = Prefs.raceAdjusted(a)
        if (Prefs.effectivePbs(a).half == null && !adj) return
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; visibility = if (timesOpen) View.VISIBLE else View.GONE }
        val name = if (adj) "adjusted to my bests" else "plain VDOT"
        val head = text(c, "", 13f, FormColors.FITNESS, top = 8)
        fun title() { head.text = "Race times: $name " + if (timesOpen) "▴" else "▾" }
        title()
        head.setOnClickListener { timesOpen = !timesOpen; box.visibility = if (timesOpen) View.VISIBLE else View.GONE; title() }
        c.addView(box)
        chipRow(box, listOf("Plain VDOT", "Adjusted to my bests"), if (adj) 1 else 0) { Prefs.setRaceAdjusted(a, it == 1); SubtModel.calibrate(a); onChange() }
        text(box, "Plain: what your 5K level is worth at every distance. Adjusted: half and marathon from your own best half, and the marathon 2% slower than that half says.", 12.5f, DIM, top = 6)
    }

    // ---------------------------------------------------------------- SubT extras (below the widget card)

    /** SubT split by rep length (short 3′ / medium 6′ / long 10′+) with each one's trend. */
    private fun subtKindsCard(col: LinearLayout) {
        // 3-6-10 reps only (from the switch month); earlier laps follow the HR rule and have no set lengths
        val reps = Prefs.subtReps(a)?.second.orEmpty().filter { it.date.take(7) >= SubtWorkouts.SWITCH_MONTH }
        if (reps.isEmpty()) return
        val c = card(col)
        label(c, "SubT by rep length")
        val series = SubtWorkouts.kindSeries(reps)
        image(c, Charts.subtKinds(series, chartW(), dp(170), d, TILE), 170)
        val cutoff = LocalDate.now().minusDays(30).toString()
        row(c, listOf("" to DIM, "LATEST /MI" to DIM, "REPS 30D" to DIM, "TREND /MO" to DIM), header = true, weights = listOf(1.5f, 1f, 1f, 1.2f))
        for ((k, ms) in series) {
            val reg = ms.filter { !it.outlier }
            val latest = (reg.lastOrNull() ?: ms.last())
            val n30 = reps.count { SubtWorkouts.kind(it.seconds) == k && it.date >= cutoff }
            val tr = SubtWorkouts.trendWithError(ms)
            val trTxt = SubtWorkouts.trendText(tr)
            // green / red only when the trend is bigger than its error (a real change, not noise)
            val trCol = tr?.let { (sl, se) -> if (sl < 0 && -sl > se) GOOD else if (sl > 0 && sl > se) BAD else DIM } ?: DIM
            row(c, listOf(k.label to k.color, (pmi(latest.pace) + " ${monthShort(latest.month)}") to TEXT, n30.toString() to TEXT, trTxt to trCol),
                weights = listOf(1.5f, 1f, 1f, 1.2f))
        }
        // Speed per heartbeat: the same pace at a lower HR (or faster at the same HR) = fitter
        val effSeries = series.map { (k, ms) -> k to ms.filter { it.efficiency != null } }.filter { it.second.size >= 2 }
        if (effSeries.isNotEmpty()) {
            text(c, "Speed per heartbeat (m/beat) · higher = fitter", 12.5f, DIM, top = 12)
            image(c, Charts.subtKinds(effSeries, chartW(), dp(130), d, TILE, value = { it.efficiency }, fmt = { String.format(loc, "%.2f", it) }), 130)
        }
        info(c, "From May 2026: SubT pace = the average pace of every work rep in your SubT workouts (runs named like \"3'x10\", \"6'x5\", \"10'x3 repeats\", or Sub-T plans), " +
            "as total time ÷ total distance per month. Short reps are under 4½ min, medium 4½–8, long 8+. CP tests and time trials in the same run are left out (named efforts, or a rep 50 W+ above its siblings). " +
            "A month needs 3+ reps of a length to be plotted, and a longer rep that came out faster than the shorter reps that month is dropped as a test effort. Trend = change per month over the last six months, ± its error: green or red only when the change is bigger than the error. " +
            "Your headline SubT is the last 28 days, adjusted for rep mix (each length's usual gap to your average is taken out), so doing more 3′ reps doesn't make it look faster. " +
            "Speed per heartbeat = metres per beat on the reps: it rises when you get faster at the same HR, and isn't fooled by an easy-paced hot day. Touch a chart to read a month. " +
            "Before May 2026 the SubT chart uses your HR rule: any lap with average HR 155–172 lasting 2–12 min (monthly average). Both rules drop anything slower than 9:15 /mi (5:45 /km).")
    }

    private fun monthShort(m: String) = runCatching { LocalDate.parse("$m-01").format(DateTimeFormatter.ofPattern("MMM", loc)) }.getOrDefault(m)

    fun subtExtras(col: LinearLayout) {
        PaceCard.add(a, col)
        subtKindsCard(col)
        val sub = Prefs.subt(a) ?: return
        val months = sub.months.filter { !it.outlier }
        val cur = SubtModel.currentPace(a) ?: return
        SubtModel.calibrate(a)
        pbCard(col, cur)
        val pb5 = Prefs.effectivePbs(a).fiveK

        val c = card(col)
        label(c, "Projection to 5K goals")
        val real = SubtModel.path(cur, SubtModel.REAL, 24)
        val fast = SubtModel.path(cur, SubtModel.FAST, 24)
        val slow = SubtModel.path(cur, SubtModel.SLOW, 24)
        image(c, Charts.subtProjection(months.takeLast(12), real, fast, slow, SubtModel.GOALS.map { it.first to SubtModel.requiredSubtFor5k(it.second) },
            chartW(), dp(220), d, TILE), 220)
        text(c, spans("━ SubT history  " to Charts.SUBT, "┅ realistic projection  " to Charts.SUBT, "▇ fast–slow range  " to FAINT, "┄ goal pace" to WARN), 11f, top = 6)

        text(c, spans(
            "Predicted now (SubT ${Fmt.pace(cur)}): " to DIM,
            "5K ${SubtModel.time(SubtModel.fiveK(cur))} · HM ${SubtModel.time(SubtModel.half(cur))} · FM ${SubtModel.time(SubtModel.full(cur))}" to TEXT,
        ), 14f, top = 10)

        row(c, listOf("GOAL" to FAINT, "NEEDS /MI" to FAINT, "REALISTIC" to FAINT, "RANGE" to FAINT), header = true, weights = listOf(1.3f, 0.9f, 1.1f, 1.4f))
        divider(c)
        val now = LocalDate.now().withDayOfMonth(1)
        val my = DateTimeFormatter.ofPattern("MMM yy", loc)
        val longR = SubtModel.path(cur, SubtModel.REAL, 60)
        val longF = SubtModel.path(cur, SubtModel.FAST, 60)
        val longS = SubtModel.path(cur, SubtModel.SLOW, 60)
        for ((name, sec) in SubtModel.GOALS) {
            val need = SubtModel.requiredSubtFor5k(sec)
            val byPb = pb5 != null && pb5.seconds < sec
            val done = byPb || cur <= need
            val r = SubtModel.arrival(longR, need)
            val f = SubtModel.arrival(longF, need)
            val sl = SubtModel.arrival(longS, need)
            fun m(x: Int?) = x?.let { now.plusMonths(it.toLong()).format(my) } ?: ">5 yr"
            row(c, listOf(
                name to (if (done) GOOD else TEXT),
                pmi(need) to DIM,
                (if (byPb) "✓ PB ${t(pb5!!.seconds)}" else if (done) "✓ now" else m(r)) to (if (done) GOOD else Charts.SUBT),
                (if (done) "" else "${m(f)} – ${m(sl)}") to FAINT,
            ), weights = listOf(1.3f, 0.9f, 1.1f, 1.4f))
        }
        info(c, "From Jack Daniels' VDOT formula and your own SubT: yours is ${SubtModel.ratioText()} than threshold pace (measured at your 5K best). Steady gains of 3 s/mi (2 s/km) a month (fast 5, slow 2 s/mi) down to 6:26 /mi (4:00 /km), then about 2 s/mi (1 s/km).")
    }

    // ---------------------------------------------------------------- shared controls

    private fun chipRow(parent: LinearLayout, items: List<String>, selected: Int, onPick: (Int) -> Unit) {
        val hs = HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false }
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        items.forEachIndexed { i, t ->
            r.addView(TextView(a).apply {
                text = t
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(if (i == selected) TEXT else DIM)
                setBackgroundResource(if (i == selected) R.drawable.chip_on else R.drawable.chip_off)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                setOnClickListener { onPick(i) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
        }
        hs.addView(r)
        parent.addView(hs)
    }

    private fun askNumber(title: String, current: Double?, onValue: (Double?) -> Unit) {
        val et = EditText(a).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(current?.let { String.format(Locale.US, "%.1f", it) } ?: "")
            setTextColor(TEXT)
        }
        AlertDialog.Builder(a).setTitle(title).setView(et)
            .setPositiveButton("Save") { _, _ -> onValue(et.text.toString().replace(',', '.').toDoubleOrNull()); onChange() }
            .setNeutralButton("Clear") { _, _ -> onValue(null); onChange() }
            .setNegativeButton("Cancel", null).show()
    }

    private val my = DateTimeFormatter.ofPattern("MMM yy", loc)
    private fun monthLabel(m: Int) = LocalDate.now().withDayOfMonth(1).plusMonths(m.toLong()).format(my)
    private fun t(sec: Double) = SubtModel.time(sec)
    /** A pace in min/km shown as min/mi without the unit ("7:45"), for table cells and chart labels headed /mi. */
    private fun pmi(minPerKm: Double) = Fmt.clock(minPerKm * Fmt.KM_PER_MI * 60)

    /** Weight inputs: current (override or intervals.icu), goal floor and selected plan. */
    private data class WeightIn(val w0: Double?, val fromIcu: Boolean, val goal: Double, val plan: SubtModel.WeightPlan, val planIndex: Int)

    private fun weightIn(): WeightIn {
        val icu = Prefs.snapshot(a)?.weight
        val ov = Prefs.weightOverride(a)
        val w0 = ov ?: icu
        val goal = Prefs.goalWeight(a) ?: (w0?.minus(5) ?: 0.0)
        val i = Prefs.weightPlan(a).coerceIn(0, SubtModel.WEIGHT_PLANS.lastIndex)
        return WeightIn(w0, ov == null && icu != null, goal, SubtModel.WEIGHT_PLANS[i], i)
    }

    private fun weightCard(col: LinearLayout, cur: Double, need: Double) {
        val w = weightIn()
        val c = card(col)
        label(c, "Body weight scenario")
        if (w.w0 == null) {
            text(c, "No weight found in intervals.icu. Tap to enter yours so the weight scenarios work.", 14f, DIM, top = 4)
                .setOnClickListener { askNumber("Your weight (kg)", null) { Prefs.setWeightOverride(a, it) } }
            return
        }
        val now = text(c, spans("Now ${fmt1(w.w0)} kg" to TEXT, (if (w.fromIcu) "  (intervals.icu) · edit" else "  (entered) · edit") to FAINT), 15f, top = 4)
        now.setOnClickListener { askNumber("Your weight (kg)", w.w0) { Prefs.setWeightOverride(a, it) } }
        val g = text(c, spans("Goal / floor ${fmt1(w.goal)} kg" to TEXT, "  · edit (losing stops here)" to FAINT), 15f, top = 2)
        g.setOnClickListener { askNumber("Goal weight (kg)", w.goal) { v -> if (v != null) Prefs.setGoalWeight(a, v) } }
        chipRow(c, SubtModel.WEIGHT_PLANS.map { it.label }, w.planIndex) { Prefs.setWeightPlan(a, it); onChange() }

        row(c, listOf("PLAN" to FAINT, "IN 6 MO" to FAINT, "IN 12 MO" to FAINT, "SUBT 12 MO /MI" to FAINT, "SUB-3" to FAINT), header = true,
            weights = listOf(1.5f, 1f, 1f, 1.1f, 1.1f))
        divider(c)
        for ((i, p) in SubtModel.WEIGHT_PLANS.withIndex()) {
            val path = SubtModel.pathWithWeight(cur, SubtModel.REAL, 72, w.w0, p.kgPerWeek, w.goal)
            val eta = SubtModel.arrival(path, need)
            val sel = i == w.planIndex
            row(c, listOf(
                p.label to (if (sel) TEXT else DIM),
                "${fmt1(SubtModel.weightAt(w.w0, p.kgPerWeek, 6.0, w.goal))} kg" to DIM,
                "${fmt1(SubtModel.weightAt(w.w0, p.kgPerWeek, 12.0, w.goal))} kg" to DIM,
                pmi(path[12]) to Charts.SUBT,
                (eta?.let { monthLabel(it) } ?: ">6 yr") to (if (sel) GOOD else DIM),
            ), weights = listOf(1.5f, 1f, 1f, 1.1f, 1.1f))
        }
        info(c, "Assumes fat-only change: about 0.7% faster per 1% of body weight lost (roughly 3–5 s/mi (2–3 s/km) per kg), the usual rule of thumb. " +
            "Losing more than about 0.5 kg/week while training hard risks low energy availability (RED-S), injury and lost fitness, so fuel your key sessions.")
    }

    private data class SubtNow(val months: List<SubtMonth>, val cur: Double)

    private fun subtNow(col: LinearLayout): SubtNow? {
        val sub = Prefs.subt(a)
        val months = sub?.months.orEmpty().filter { !it.outlier }
        val cur = SubtModel.currentPace(a)
        if (cur == null) { text(card(col), "Loading SubT data…", 16f); return null }
        return SubtNow(months, cur)
    }

    // ---------------------------------------------------------------- Goal

    fun goal(col: LinearLayout) = GoalPage.draw(a, col, onChange) { raceTimesPick(it) }

    // ---------------------------------------------------------------- Sub-3 forecast

    fun sub3Forecast(col: LinearLayout) {
        val sn = subtNow(col) ?: return
        SubtModel.calibrate(a)
        val cur = sn.cur
        val w = weightIn()
        val need = SubtModel.requiredSubt(3, SubtModel.SUB3)
        val real = SubtModel.pathWithWeight(cur, SubtModel.REAL, 72, w.w0, w.plan.kgPerWeek, w.goal)
        val fast = SubtModel.pathWithWeight(cur, SubtModel.FAST, 72, w.w0, w.plan.kgPerWeek, w.goal)
        val slow = SubtModel.pathWithWeight(cur, SubtModel.SLOW, 72, w.w0, w.plan.kgPerWeek, w.goal)
        val eR = SubtModel.arrival(real, need); val eF = SubtModel.arrival(fast, need); val eS = SubtModel.arrival(slow, need)

        pbCard(col, cur)
        val h = card(col)
        label(h, "Sub-3 marathon forecast · weight: ${w.plan.label.lowercase(loc)}")
        text(h, spans((eR?.let { monthLabel(it) } ?: "Beyond 6 years") to GOOD, "  realistic" to DIM), 26f, bold = true, top = 4)
        text(h, spans("Fast ${eF?.let { monthLabel(it) } ?: ">6 yr"}" to TEXT, "  ·  " to FAINT, "Slow ${eS?.let { monthLabel(it) } ?: ">6 yr"}" to TEXT), 15f, top = 2)
        stats3(h, listOf(
            Triple("SubT now", Fmt.clock(cur * Fmt.KM_PER_MI * 60) to Charts.SUBT, "/mi (${Charts.paceText(cur)} /km)"),
            Triple("Sub-3 needs", Fmt.clock(need * Fmt.KM_PER_MI * 60) to TEXT, "SubT /mi (${Charts.paceText(need)} /km)"),
            Triple("Gap", "${((cur - need) * 60 * Fmt.KM_PER_MI).roundToInt()} s" to WARN, "per mi to find (${((cur - need) * 60).roundToInt()} s/km)"),
        ))
        text(h, spans(
            "Sub-3 equivalents: " to DIM, "5K ${t(SubtModel.fiveK(need))} · HM ${t(SubtModel.half(need))}" to TEXT,
        ), 14f, top = 10)
        Charts.subtTrendPerMonth(sn.months)?.takeIf { it < 0 }?.let { slope ->
            val months = ((cur - need) / -slope).roundToInt()
            text(h, spans(
                "If your last-6-month trend of ${Fmt.perMi(slope * 60)} faster a month simply continued: " to DIM, monthLabel(months) to TEXT,
                ". That's optimistic, because gains slow as you get fitter, which the model allows for." to FAINT,
            ), 13f, top = 8)
        }

        // Chart
        val horizon = ((eS ?: eR ?: 48) + 4).coerceIn(12, 72)
        val c = card(col)
        label(c, "SubT path to sub-3")
        val fmGoals = listOf(3 * 3600 + 30 * 60.0 to "3:30 FM", 3 * 3600 + 15 * 60.0 to "3:15 FM", SubtModel.SUB3 to "Sub-3")
            .map { (sec, n) -> n to SubtModel.requiredSubt(3, sec) }
        image(c, Charts.subtProjection(sn.months.takeLast(12), real.take(horizon + 1), fast.take(horizon + 1), slow.take(horizon + 1), fmGoals,
            chartW(), dp(230), d, TILE), 230)
        text(c, spans("━ history  " to Charts.SUBT, "┅ realistic  " to Charts.SUBT, "▇ fast–slow  " to FAINT, "┄ marathon goal paces" to WARN), 11f, top = 6)

        // Month-by-month expectations
        val tb = card(col)
        label(tb, "What to expect each month (realistic)")
        row(tb, listOf("MONTH" to FAINT, "SUBT /MI" to FAINT, "5K" to FAINT, "HM" to FAINT, "FM" to FAINT), header = true, weights = listOf(1f, 0.9f, 1f, 1.2f, 1.2f))
        divider(tb)
        val last = minOf(real.lastIndex, (eR ?: 36) + 3)
        val step = if (last > 30) 3 else 1
        var shownSub3 = false
        for (m in 0..last step step) {
            val p = real[m]
            val fm = SubtModel.full(p)
            val hit = fm < SubtModel.SUB3 + 1
            val first = hit && !shownSub3
            if (hit) shownSub3 = true
            row(tb, listOf(
                monthLabel(m) to (if (first) GOOD else DIM),
                pmi(p) to Charts.SUBT,
                t(SubtModel.fiveK(p)) to TEXT,
                t(SubtModel.half(p)) to TEXT,
                t(fm) to (if (hit) GOOD else TEXT),
            ), weights = listOf(1f, 0.9f, 1f, 1.2f, 1.2f))
        }
        info(tb, "These are the race times your SubT supports each month, from Jack Daniels' VDOT formula${if (SubtModel.ADJUSTED) ", with half and marathon adjusted to your own half" else ""}, never slower than your bests. A 5K at or under the time shown means you're on or ahead of the curve.")

        weightCard(col, cur, need)
    }

    // ---------------------------------------------------------------- Sub-3 plan (work back from a date)

    private fun defaultMarathonDate(): LocalDate {
        val today = LocalDate.now()
        val year = if (today.monthValue >= 11) today.year + 1 else today.year
        return LocalDate.of(year, 11, 1).with(java.time.temporal.TemporalAdjusters.firstInMonth(java.time.DayOfWeek.SUNDAY))
    }

    fun sub3Plan(col: LinearLayout) {
        val sn = subtNow(col) ?: return
        SubtModel.calibrate(a)
        val cur = sn.cur
        val w = weightIn()
        val today = LocalDate.now()
        val race = Prefs.marathonDate(a)?.let { date(it) } ?: defaultMarathonDate()
        val target = Prefs.marathonTarget(a).toDouble()
        val months = ChronoUnit.DAYS.between(today, race) / 30.44
        val need = SubtModel.requiredSubt(3, target)

        // Controls
        val ctl = card(col)
        label(ctl, "Target")
        val targets = listOf(SubtModel.SUB3.toInt(), 3 * 3600 + 5 * 60, 3 * 3600 + 10 * 60, 3 * 3600 + 15 * 60, 3 * 3600 + 30 * 60)
        chipRow(ctl, targets.map { if (it == SubtModel.SUB3.toInt()) "Sub-3" else t(it.toDouble()).dropLast(3) }, targets.indexOf(target.toInt())) {
            Prefs.setMarathonTarget(a, targets[it]); onChange()
        }
        val dt = text(ctl, spans("Race date: " to DIM, race.format(edm) + " ${race.year}" to TEXT, "  · change" to FAINT), 15f, top = 8)
        dt.setOnClickListener {
            DatePickerDialog(a, { _, y, m, dd -> Prefs.setMarathonDate(a, LocalDate.of(y, m + 1, dd).toString()); onChange() },
                race.year, race.monthValue - 1, race.dayOfMonth).apply { datePicker.minDate = System.currentTimeMillis() + 30L * 86400000 }.show()
        }

        if (months < 1) { text(ctl, "Pick a date at least a month away.", 14f, WARN, top = 6); return }

        // Weight contribution
        val wRace = w.w0?.let { SubtModel.weightAt(it, w.plan.kgPerWeek, months, w.goal) }
        val factor = if (w.w0 != null && wRace != null) SubtModel.weightFactor(w.w0, wRace) else 1.0
        val needAtCurrentWeight = need / factor
        val fromWeight = (needAtCurrentWeight - need) * 60
        val fromTraining = (cur - needAtCurrentWeight) * 60
        val perMonth = fromTraining / months

        // Feasibility vs the model
        val mInt = months.roundToInt().coerceAtLeast(1)
        val realAt = SubtModel.path(cur, SubtModel.REAL, mInt)[mInt]
        val fastAt = SubtModel.path(cur, SubtModel.FAST, mInt)[mInt]
        val (verdict, vc) = when {
            cur <= needAtCurrentWeight -> "Already there" to GOOD
            realAt <= needAtCurrentWeight -> "On track with realistic progress" to GOOD
            fastAt <= needAtCurrentWeight -> "Stretch: needs fast-rate progress" to WARN
            else -> "Unlikely by this date" to BAD
        }
        val h = card(col)
        label(h, "${t(target)} marathon on ${race.format(dm)} ${race.year} · in ${fmt1(months)} months")
        text(h, verdict, 22f, vc, bold = true, top = 4)
        stats3(h, listOf(
            Triple("SubT now", Fmt.clock(cur * Fmt.KM_PER_MI * 60) to Charts.SUBT, "/mi (${Charts.paceText(cur)} /km)"),
            Triple("Race-day SubT", Fmt.clock(need * Fmt.KM_PER_MI * 60) to TEXT, "needed /mi (${Charts.paceText(need)} /km)"),
            Triple("Per month", "${String.format(loc, "%.1f", perMonth * Fmt.KM_PER_MI)} s" to (if (perMonth <= 2.2) GOOD else if (perMonth <= 3.2) WARN else BAD), "/mi from training (${String.format(loc, "%.1f", perMonth)} s/km)"),
        ))
        text(h, spans(
            "Gap ${Fmt.perMi((cur - need) * 60)}. Per km: " to DIM,
            "${fromWeight.roundToInt()} s from weight (${w.plan.label.lowercase(loc)}${wRace?.let { ", ${fmt1(it)} kg on race day" } ?: ""})" to TEXT,
            " + " to DIM, "${fromTraining.roundToInt()} s from training" to TEXT,
        ), 14f, top = 10)
        info(h, "For reference, the model expects about −3 s/mi (−2 s/km) a month at your level (fast −5, slow −2 s/mi), slowing to −1.9 s/mi (−1.2 s/km) once SubT is under 6:26 /mi (4:00 /km).")
        if (verdict == "Unlikely by this date") {
            val path = SubtModel.pathWithWeight(cur, SubtModel.REAL, 72, w.w0, w.plan.kgPerWeek, w.goal)
            SubtModel.arrival(path, need)?.let { text(h, "Earliest realistic month for this target: ${monthLabel(it)}.", 14f, WARN, top = 6) }
        }

        // Monthly targets
        val tb = card(col)
        label(tb, "Monthly checkpoints to stay on track")
        row(tb, listOf("MONTH" to FAINT, "SUBT /MI" to FAINT, "5K" to FAINT, "HM" to FAINT, "WEIGHT" to FAINT), header = true, weights = listOf(1f, 0.9f, 1f, 1.2f, 1f))
        divider(tb)
        val steps = (0..mInt).toList()
        for (m in steps) {
            val frac = (m / months).coerceAtMost(1.0)
            val trainPace = cur - (cur - needAtCurrentWeight) * frac
            val wm = w.w0?.let { SubtModel.weightAt(it, w.plan.kgPerWeek, m.toDouble(), w.goal) }
            val p = if (w.w0 != null && wm != null) trainPace * SubtModel.weightFactor(w.w0, wm) else trainPace
            val isRace = m == mInt
            row(tb, listOf(
                (if (isRace) "Race" else monthLabel(m)) to (if (isRace) GOOD else DIM),
                pmi(p) to Charts.SUBT,
                t(SubtModel.fiveK(p)) to TEXT,
                t(SubtModel.half(p)) to TEXT,
                (wm?.let { "${fmt1(it)}" } ?: "–") to DIM,
            ), weights = listOf(1f, 0.9f, 1f, 1.2f, 1f))
        }
        info(tb, "SubT = the median pace your SubT reps should average that month (HR kept under your 172 ceiling). " +
            "5K and HM are the race times that SubT supports. Run a 5K or a hard parkrun every 4–6 weeks: matching the 5K column means you're on schedule.")

        val g = card(col)
        label(g, "How to train for it")
        bullet(g, FormColors.FITNESS, "SubT sessions 2–3 a week (e.g. 3×10 min, 5×6 min or 10×3 min) at this month's SubT pace, at least 48 h apart, with everything else easy.")
        bullet(g, FormColors.FITNESS, "Volume builds the marathon. Grow weekly load by roughly 5–8% at most, using the Week screen, with a lighter week every 3–4 weeks.")
        bullet(g, FormColors.FITNESS, "From 12–16 weeks out, add marathon-pace work (${Fmt.paceSec(target / 42.195)}) inside long runs. The SubT plan keeps the engine growing.")
        bullet(g, WARN, "Re-check monthly: if your SubT median falls behind the table for two months, move the date or the target rather than forcing pace.")

        weightCard(col, cur, need)
    }

    // ---------------------------------------------------------------- SubT analysis

    fun subtAnalysis(col: LinearLayout, all: List<SubtRep>?, fetchedAt: Long?, loading: Boolean, error: String?, onRefresh: () -> Unit) {
        val top = card(col)
        label(top, "SubT analysis · last 5 weeks")
        val status = when {
            loading -> "Loading SubT laps from intervals.icu (one request per run, so this takes a few seconds)…"
            error != null -> "Couldn't load: $error"
            fetchedAt != null -> "Updated ${android.text.format.DateFormat.getTimeFormat(a).format(java.util.Date(fetchedAt))} · tap to refresh"
            else -> "Tap to load"
        }
        text(top, status, 13f, if (error != null) WARN else FAINT, top = 2).setOnClickListener { onRefresh() }
        info(top, "Laps count as SubT with your projection page's filter: average HR over 160, max HR up to 172, 1.5–15 min long.")
        if (all == null) return
        // the saved list goes back about 18 months: everything on this page is the last 5 weeks, only "Vs last time" looks further back
        val reps = SubtRep.lastWeeks(all, LocalDate.now(), 5)
        if (reps.isEmpty()) {
            text(top, "No SubT laps found in the last 5 weeks.", 15f, DIM, top = 8)
            if (all.isNotEmpty()) CompareUi.vsLastCard(a, col, all)
            return
        }

        val sessions = reps.groupBy { it.activityId }.values.sortedBy { it.first().date }
        val latest = sessions.last().sortedBy { it.index }
        val allPaces = reps.map { it.pace }.sorted()
        val medPace = allPaces[allPaces.size / 2]
        val allHr = reps.map { it.avgHr }.sorted()
        val medHr = allHr[allHr.size / 2]

        // ---- Vs last time (the last session with the same reps)
        CompareUi.vsLastCard(a, col, all)

        // ---- Latest session
        val ls = card(col)
        val ld = date(latest.first().date)
        label(ls, "Latest session · ${ld?.format(edm) ?: latest.first().date}")
        text(ls, latest.first().activityName, 17f, bold = true, top = 2).also { tv ->
            val id = latest.first().activityId; val nm = latest.first().activityName
            LinkUi.set(tv, Linked(nm, listOf(Link(0, nm.length, id)))) { WorkoutActivity.open(a, it, nm) }
        }
        val totalMin = latest.sumOf { it.seconds } / 60.0
        val avgPace = latest.sumOf { it.pace * it.seconds } / latest.sumOf { it.seconds }
        val avgHr = latest.sumOf { it.avgHr * it.seconds } / latest.sumOf { it.seconds }
        stats3(ls, listOf(
            Triple("SubT time", "${totalMin.roundToInt()}′" to TEXT, "${latest.size} reps"),
            Triple("Avg pace", Fmt.clock(avgPace * Fmt.KM_PER_MI * 60) to Charts.SUBT, "/mi · 5-wk median ${Fmt.paceMi(medPace)}"),
            Triple("Avg HR", "${avgHr.roundToInt()}" to 0xFFFF7A90.toInt(), "5-wk median ${medHr.roundToInt()}"),
        ))
        val hasW = latest.any { it.watts != null }
        val cols = mutableListOf("#" to FAINT, "TIME" to FAINT, "PACE /MI" to FAINT, "HR" to FAINT, "MAX" to FAINT)
        if (hasW) cols += "W" to FAINT
        cols += "M/BEAT" to FAINT
        row(ls, cols, header = true, weights = List(cols.size) { if (it == 0) 0.5f else 1f })
        divider(ls)
        for (r in latest) {
            val cells = mutableListOf<Pair<CharSequence, Int>>(
                "${r.index}" to FAINT, "%d:%02d".format(r.seconds / 60, r.seconds % 60) to DIM,
                pmi(r.pace) to Charts.SUBT, "${r.avgHr.roundToInt()}" to TEXT,
                "${r.maxHr.roundToInt()}" to (if (r.maxHr >= 171) WARN else DIM),
            )
            if (hasW) cells += (r.watts?.roundToInt()?.toString() ?: "–") to DIM
            cells += String.format(loc, "%.2f", r.efficiency) to DIM
            row(ls, cells, weights = List(cells.size) { if (it == 0) 0.5f else 1f })
        }
        info(ls, "M/BEAT = metres per minute per heartbeat (speed ÷ HR). Higher means more speed for the same cardiac effort.")

        val notes = card(col)
        label(notes, "Coach notes · this session")
        val first = latest.first(); val lastR = latest.last()
        val hrRise = lastR.avgHr - first.avgHr
        val paceChange = (lastR.pace / first.pace - 1) * 100   // + = slower
        val (pm, psd) = stats(latest.map { it.pace })
        val cv = psd / pm * 100
        val peak = latest.maxOf { it.maxHr }
        when {
            totalMin < 20 -> bullet(notes, WARN, "Short SubT dose (${totalMin.roundToInt()} min). Sub-threshold sessions usually accumulate about 25–40 min (3×10, 5×6 or 10×3 min) to give a real training stimulus.")
            totalMin > 45 -> bullet(notes, WARN, "Big dose (${totalMin.roundToInt()} min of SubT). Make the next day genuinely easy.")
            else -> bullet(notes, GOOD, "${totalMin.roundToInt()} min at SubT, a solid dose in the usual 25–40 min range.")
        }
        if (latest.size >= 2) when {
            hrRise > 6 && paceChange > -1 -> bullet(notes, WARN, "HR crept up ${hrRise.roundToInt()} bpm from first to last rep without faster running. That's cardiac drift from heat, dehydration, fatigue or a pace a touch too hot. Start 3–5 s/mi (2–3 s/km) slower next time.")
            paceChange < -2 && hrRise > 4 -> bullet(notes, DIM, "You sped up ${fmt1(-paceChange)}% through the session and HR rose with it. Fine if you planned to, but SubT works best kept even and controlled.")
            hrRise <= 3 && abs1(paceChange) <= 1.5 -> bullet(notes, GOOD, "HR stayed within ${hrRise.roundToInt().coerceAtLeast(0)} bpm across reps at a steady pace. That's well-controlled sub-threshold work.")
            else -> bullet(notes, DIM, "HR ${if (hrRise >= 0) "+" else ""}${hrRise.roundToInt()} bpm and pace ${if (paceChange >= 0) "+" else ""}${fmt1(paceChange)}% first to last rep. A normal amount of drift.")
        }
        if (peak >= 171) bullet(notes, WARN, "Peak HR reached ${peak.roundToInt()}, right at your 172 ceiling. Sub-threshold should sit below lactate threshold, so ease off slightly to keep lactate controlled.")
        if (latest.size >= 3) {
            if (cv < 1.5) bullet(notes, GOOD, "Even pacing: reps within ±${fmt1(cv)}%.")
            else if (cv > 3) bullet(notes, WARN, "Uneven pacing (±${fmt1(cv)}%). Aim for reps within 3–5 s/mi (2–3 s/km) of each other.")
        }
        val faster = avgPace < medPace - 0.01
        val lowerHr = avgHr <= medHr + 1
        if (faster && lowerHr) bullet(notes, GOOD, "Faster than your 5-week median (${Fmt.pace(medPace)}) at the same or lower HR, a sign of adaptation.")
        else if (!faster && avgHr > medHr + 3) bullet(notes, WARN, "Slower than usual at a higher HR. You may be tired; check the Recovery tab before the next hard day.")

        // ---- 5 weeks trends
        val start = LocalDate.now().minusDays(35)
        val today = LocalDate.now()
        val tr = card(col)
        label(tr, "Trends · every SubT rep, last 5 weeks")
        val weeks = 5.0
        val mins = reps.sumOf { it.seconds } / 60.0
        stats3(tr, listOf(
            Triple("Sessions", "${sessions.size}" to TEXT, String.format(loc, "%.1f / week", sessions.size / weeks)),
            Triple("SubT time", "${mins.roundToInt()}′" to TEXT, "${(mins / weeks).roundToInt()}′ / week"),
            Triple("Reps", "${reps.size}" to TEXT, "median ${Fmt.paceMi(medPace)}"),
        ))
        fun pts(f: (SubtRep) -> Double?) = reps.mapNotNull { r -> f(r)?.let { v -> date(r.date)?.let { it to v } } }
        // the workout each rep came from (same filter and order as pts): the scrub label opens it
        fun acts(f: (SubtRep) -> Double?): List<Pair<String, String>?> = reps.filter { r -> f(r) != null && date(r.date) != null }.map { r -> r.activityId.takeIf { it.isNotEmpty() }?.let { it to r.activityName } }
        fun slopePerMonth(p: List<Pair<LocalDate, Double>>): Double? {
            if (p.size < 4) return null
            val xs = p.map { it.first.toEpochDay().toDouble() }; val ys = p.map { it.second }
            val mx = xs.average(); val myy = ys.average()
            val den = xs.sumOf { (it - mx) * (it - mx) }
            if (den == 0.0) return null
            return xs.indices.sumOf { (xs[it] - mx) * (ys[it] - myy) } / den * 30
        }
        val paceP = pts { it.pace }
        label(tr, "Pace per rep (/mi)").apply { setPadding(0, dp(12), 0, 0) }
        image(tr, Charts.timeChart(paceP, start, today, Charts.SUBT, chartW(), dp(140), d, TILE, scatter = true, invert = true,
            fmt = { pmi(it) }, acts = acts { it.pace }), 140)
        slopePerMonth(paceP)?.let { sl ->
            val sec = (sl * 60)
            text(tr, if (sec < -0.5) "Getting faster: ${Fmt.perMi(sec, 1)} a month." else if (sec > 0.5) "Getting slower: ${Fmt.perMi(sec, 1)} a month. Check fatigue, heat or terrain." else "Pace steady.", 13f, if (sec < -0.5) GOOD else if (sec > 0.5) WARN else DIM, top = 4)
        }
        val hrP = pts { it.avgHr }
        label(tr, "Heart rate per rep").apply { setPadding(0, dp(12), 0, 0) }
        image(tr, Charts.timeChart(hrP, start, today, 0xFFFF7A90.toInt(), chartW(), dp(140), d, TILE, scatter = true, threshold = 172.0,
            fmt = { it.roundToInt().toString() }, acts = acts { it.avgHr }), 140)
        info(tr, "Dashed line = your 172 bpm ceiling.")
        val effP = pts { it.efficiency }
        label(tr, "Speed per heartbeat (efficiency)").apply { setPadding(0, dp(12), 0, 0) }
        image(tr, Charts.timeChart(effP, start, today, GOOD, chartW(), dp(140), d, TILE, scatter = true,
            fmt = { String.format(loc, "%.2f", it) }, acts = acts { it.efficiency }), 140)
        slopePerMonth(effP)?.let { sl ->
            val pct = sl / effP.map { it.second }.average() * 100
            text(tr, "${if (pct >= 0) "+" else ""}${fmt1(pct)}% per month. " + when {
                pct >= 1 -> "More speed for the same HR: your SubT engine is improving."
                pct <= -1.5 -> "Less speed per beat: often accumulated fatigue, heat or illness."
                else -> "Holding steady."
            }, 13f, if (pct >= 1) GOOD else if (pct <= -1.5) WARN else DIM, top = 4)
        }
        val powerP = pts { r -> r.watts?.let { it / r.avgHr } }
        if (powerP.size >= 4) {
            label(tr, "Power : HR per rep").apply { setPadding(0, dp(12), 0, 0) }
            image(tr, Charts.timeChart(powerP, start, today, FormColors.FITNESS, chartW(), dp(140), d, TILE, scatter = true,
                fmt = { String.format(loc, "%.2f", it) }, acts = acts { r -> r.watts?.let { it / r.avgHr } }), 140)
            slopePerMonth(powerP)?.let { sl ->
                val pct = sl / powerP.map { it.second }.average() * 100
                text(tr, "${if (pct >= 0) "+" else ""}${fmt1(pct)}% per month in watts per beat. Unlike pace, power ignores wind and hills, so this is the cleaner signal.", 13f, if (pct >= 0) GOOD else WARN, top = 4)
            }
        }

        // ---- Program notes
        val pn = card(col)
        label(pn, "Coach notes · last 5 weeks")
        val perWeek = sessions.size / weeks
        when {
            perWeek < 1.5 -> bullet(pn, WARN, "${String.format(loc, "%.1f", perWeek)} SubT sessions a week. Most sub-threshold programmes use 2–3 a week, which is what drives the steady monthly gains the projection assumes.")
            perWeek > 3.5 -> bullet(pn, WARN, "${String.format(loc, "%.1f", perWeek)} SubT sessions a week is a lot. Make sure the rest stays truly easy.")
            else -> bullet(pn, GOOD, "${String.format(loc, "%.1f", perWeek)} SubT sessions a week, right in the 2–3 range.")
        }
        val dates = sessions.mapNotNull { date(it.first().date) }
        val tight = dates.zipWithNext().count { (x, y) -> ChronoUnit.DAYS.between(x, y) < 2 }
        if (tight > 0) bullet(pn, WARN, "$tight time(s) SubT sessions were on back-to-back days. Leave at least 48 h between them so each one gets absorbed.")
        val capHits = reps.count { it.maxHr >= 171 }
        if (capHits > reps.size / 4) bullet(pn, WARN, "$capHits of ${reps.size} reps touched 171–172 bpm. SubT is being run a little hot, and a few seconds per mile slower would keep it sub-threshold.")
        else bullet(pn, GOOD, "Only $capHits of ${reps.size} reps reached the top of your HR ceiling, so intensity is well controlled.")

        val why = card(col)
        label(why, "Why these matter")
        text(why, "• Sub-threshold training (the \"Norwegian singles\" approach) keeps reps just under lactate threshold. You can accumulate more quality time with less fatigue than at or above threshold, then repeat it 2–3 times a week.\n" +
            "• Cardiac drift: at a steady pace, rising HR reflects heat, dehydration and fatigue, a long-established exercise-physiology finding. Over a whole run, under about 5% decoupling is a common guide (Friel).\n" +
            "• Daniels' threshold (T) pace is \"comfortably hard\", roughly what you could hold for about an hour. SubT sits a little slower.\n" +
            "• More speed per heartbeat at the same effort over weeks is one of the clearest signs aerobic fitness is improving.", 13f, DIM, top = 4)
    }

    private fun abs1(v: Double) = if (v < 0) -v else v

    // ================================================================ Home cards

    /** Push / Hold / Back off / Taper: a clean stack (label, call, one-line reason, signals as bullets). */
    fun verdictCard(col: LinearLayout) {
        val v = Verdict.compute(Prefs.snapshot(a), Prefs.rhrOverride(a), Prefs.hrvOverride(a), Prefs.lt1(a)) ?: return
        val c = card(col)
        c.setOnClickListener { FitnessActivity.open(a) }
        label(c, "Today's call")
        // compact: the call and what to do side by side, the reasons as small coloured chips
        val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(2), 0, 0) }
        top.addView(TextView(a).apply {
            text = v.call.label; setTextColor(v.call.color); setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f); letterSpacing = 0.02f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setPadding(0, 0, dp(14), 0)
        })
        top.addView(TextView(a).apply {
            text = v.headline; setTextColor(DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setLineSpacing(dpf(2f).toFloat(), 1f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        c.addView(top)
        if (v.reasons.isNotEmpty()) {
            val chips = FlowRow(a, dp(6))
            for ((color, t) in v.reasons) chips.addView(TextView(a).apply {
                text = android.text.SpannableString("● $t").apply { setSpan(android.text.style.ForegroundColorSpan(color), 0, 1, 0) }
                setTextColor(TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor((color and 0x00FFFFFF) or 0x22000000); setStroke(dp(1), (color and 0x00FFFFFF) or 0x66000000); cornerRadius = dp(14).toFloat()
                }
                setPadding(dp(9), dp(4), dp(10), dp(4))
            })
            c.addView(chips, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        }
        // "Why this call?": the numbers behind it, folded away until tapped
        val facts = Verdict.explain(Prefs.snapshot(a), Prefs.rhrOverride(a), Prefs.hrvOverride(a), Prefs.loadIndex(a)?.first)
        if (facts.isEmpty()) { CoachSheet.attach(a, c) { Coach.today(a) }; return }
        val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; visibility = if ("why" in openInfo) View.VISIBLE else View.GONE }
        for ((k, v2) in facts) row(body, listOf(k to DIM, v2 to TEXT), weights = listOf(1f, 2.1f))
        text(body, "Push = recovered and balanced. Hold = one warning sign. Back off = several, or one strong one. Taper overrides near a race.", 12f, FAINT, top = 6)
        val head = TextView(a).apply {
            text = if ("why" in openInfo) "Why this call?  ▴" else "Why this call?  ▾"
            setTextColor(0xFF4EA1FF.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setPadding(0, dp(10), 0, dp(2))
            setOnClickListener {
                val o = body.visibility != View.VISIBLE
                body.visibility = if (o) View.VISIBLE else View.GONE
                if (o) openInfo += "why" else openInfo -= "why"
                text = if (o) "Why this call?  ▴" else "Why this call?  ▾"
            }
        }
        c.addView(head); c.addView(body)
        CoachSheet.attach(a, c) { Coach.today(a) }
    }

    // ================================================================ Run windows

    /**
     * The Today card's prompt: "Missed X? Options to fit it in" (yellow), "No good time to run ..." (orange, with "Show options" and
     * "I'll still run it"), or a tight-window nudge. Re-judged on every draw, so it goes away when a good window appears.
     */
    private fun swapBanner(c: LinearLayout, only: LocalDate? = null) {
        val cand = runCatching { SwapFlow.banner(a) }.getOrNull() ?: return
        // When the card leads with tomorrow, today's "missed" prompt moves to the Today line instead
        if (only != null && cand.date != only) return
        val name = cand.workout.name
        val orange = 0xFFFF9F43.toInt()
        val atRisk = cand.trigger == Swaps.Trigger.AT_RISK
        val color = if (atRisk) orange else WARN
        val dayWord = if (cand.date == LocalDate.now()) "today" else "tomorrow"
        val msg = when (cand.trigger) {
            Swaps.Trigger.MISSED_PASSED -> "Window passed — missed $name? Options to fit it in ›"
            Swaps.Trigger.AT_RISK -> "No good time to run $dayWord — likely to miss $name? See options ›"
            Swaps.Trigger.TIGHT -> "Tight window today ${cand.why ?: ""} — can't fit it? Options ›".replace("  ", " ")
            else -> "Missed $name? Options to fit it in ›"
        }
        val open = { SwapActivity.open(a, cand.date, cand.workout.eventId, cand.trigger, cand.why) }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply { setColor((color and 0x00FFFFFF) or 0x33000000); cornerRadius = dp(10).toFloat() }
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        box.addView(TextView(a).apply { text = msg; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setOnClickListener { open() } })
        if (atRisk) {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
            row.addView(TextView(a).apply {
                text = "Show options"; setTextColor(TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.chip_off); setPadding(dp(8), dp(9), dp(8), dp(9)); setOnClickListener { open() }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(TextView(a).apply {
                text = "I'll still run it"; setTextColor(TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.chip_off); setPadding(dp(8), dp(9), dp(8), dp(9))
                setOnClickListener { cand.workout.eventId?.let { SwapFlow.mark(a, it, "dismissed") }; onChange() }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
            box.addView(row)
        }
        c.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8); bottomMargin = dp(4) })
    }

    /** "RUN WINDOW · TODAY · 2 RUNS" with a ⓘ that explains the chart. */
    private fun rwLabel(c: LinearLayout, p: Weather.DayPlan, day: String, extra: String? = null) {
        val t = (if (p.windows.size > 1) "RUN WINDOWS" else "RUN WINDOW") + " · $day" + (if (p.second != null) " · 2 RUNS" else "")
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(TextView(a).apply { text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); setTextColor(DIM); letterSpacing = 0.08f }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val body = TextView(a).apply {
            text = RwUi.CHART_KEY + " Green is the time you can run, amber means tight. The pill under it has the times; under that, UV by hour" +
                (if (p.run.type == Weather.RunType.SUBT || p.run.type == Weather.RunType.TT) ", dew point and wind. " else ". ") + "'Best' is the stretch inside the window that suits this workout: it grows while it stays cloudy and low-UV, up to 2 h longer than the run." + " Touch and drag across the chart to read each hour (every 10 minutes in the next 4 h of rain radar, then every 15 minutes today and tomorrow)." +
                (extra?.let { "\n\n$it" } ?: "")
            setTextColor(DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setLineSpacing(dpf(2f).toFloat(), 1f)
            setPadding(0, dp(4), 0, 0); visibility = if ("rwinfo" in openInfo) View.VISIBLE else View.GONE
        }
        row.addView(TextView(a).apply {
            text = "⟳"; setTextColor(0xFF4EA1FF.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setPadding(dp(10), 0, dp(4), 0)
            contentDescription = "Refresh forecast"
            setOnClickListener { text = "…"; isEnabled = false; RunWindows.refreshAsync(a, manual = true) { onChange() } }
        })
        row.addView(TextView(a).apply {
            text = "ⓘ"; setTextColor(FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setPadding(dp(10), 0, 0, 0)
            setOnClickListener {
                val o = body.visibility != View.VISIBLE
                body.visibility = if (o) View.VISIBLE else View.GONE
                if (o) openInfo += "rwinfo" else openInfo -= "rwinfo"
            }
        })
        c.addView(row)
        c.addView(body)
    }

    /** Today's gym warning under the window, only when the gym squeezes it (see [GymHours.squeezeText]). */
    private fun gymSqueeze(p: Weather.DayPlan, zone: java.time.ZoneId): String? = runCatching {
        if (!p.run.planned || p.run.done || p.windows.isEmpty() || p.second != null) return@runCatching null
        val today = LocalDate.now()
        if (TravelStore.isTravelling(a, today) || !GymDay.isGymDay(a) || GymHours.Store.needsSetup(a)) return@runCatching null
        val cfg = GymHours.Store.config(a)
        val gym = GymHours.effectiveGym(cfg, GymStore.defaultGym(a), today)
        val h = GymHours.hoursFor(cfg, gym, today)
        if (h.isClosed) return@runCatching null
        fun min(sec: Long) = java.time.Instant.ofEpochSecond(sec).atZone(zone).toLocalTime().let { it.hour * 60 + it.minute }
        val now = java.time.LocalTime.now().let { it.hour * 60 + it.minute }
        GymHours.squeezeText(h.close, cfg.travelMin(gym), p.run.minutes, min(p.windows.minOf { it.start }), min(p.windows.maxOf { it.end }), now)
    }.onFailure { DebugLog.error("gym squeeze", it) }.getOrNull()

    /** The v3 window block for one day: headline, sub lines, best stretch, the chart, the bike swap, and the links. */
    private fun windowBlock(c: LinearLayout, p: Weather.DayPlan, s: RwSettings, zone: java.time.ZoneId, today: Boolean,
                            compact: Boolean = false, shade: List<Pair<Int, Int>>? = null, move: MoveCard? = null) {
        if (move != null) MoveCardUi(a, move, shade, { l, q -> windowTop(l, q, s, zone, today) }, onChange).add(c)
        else {
            windowTop(c, p, s, zone, today)
            // a day you fly: when to be at the airport, when to leave, and the latest the run can end
            RunWindows.flightLine(a, p.date)?.let { t -> c.addView(TextView(a).apply { text = t; setTextColor(0xFFC9CED8.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setPadding(0, dp(4), 0, 0) }) }
            // travel: the compact chart (05–23, rain and windows boxed) with the window row and the top route's shade row; links come later
            val chart = if (compact) RwUi.compactChart(a, p, s, today, shade) else RwUi.chart(a, p, s, today)
            c.addView(chart, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        }
        RunWindows.asOf(a)?.let { text(c, "Forecast $it", 12f, WARN, top = 4) }
        if (p.bikeSwap != null) RwUi.bikeBox(a, c, p, onChange)
        if (!compact) rwLinks(c, p)
    }

    /** The words over the chart: headline, sub lines, best stretch, and today's advice. */
    private fun windowTop(c: LinearLayout, p: Weather.DayPlan, s: RwSettings, zone: java.time.ZoneId, today: Boolean) {
        val nowSec = if (today) System.currentTimeMillis() / 1000 else null
        val head = RwText.headline(p, zone, nowSec)
        val passed = p.windows.isNotEmpty() && head.none
        val headText = when {
            passed -> "Window passed"
            head.none && p.split != null -> Weather.splitLabel(p.split, zone)
            else -> head.text
        }
        text(c, headText, 24f, if (head.tight) WARN else if (passed) DIM else TEXT, bold = true, top = 2).apply { letterSpacing = 0.01f }
        if (p.second != null && p.windows.isNotEmpty()) RwUi.twoRunLines(a, c, p, zone)
        else {
            val sub = RwText.subLine(p, s, zone) + (if (head.tight) RwText.nextText(p, zone, nowSec)?.let { " · $it" }.orEmpty() else "")
            val pre = if (passed) "Was ${RwText.windowsList(p.windows, zone)} · " else ""
            val line = android.text.SpannableStringBuilder(pre + sub)
            // the planned time from intervals.icu as a small tag right after the workout name ("6'x6 SubT Repeats  1h12 ")
            if (p.run.planned && p.run.timed && sub.startsWith(p.run.name)) {
                val at = pre.length + p.run.name.length
                val tag = "\u00A0${Fmt.dur(p.run.minutes)}\u00A0"
                line.insert(at, " $tag")
                line.setSpan(android.text.style.BackgroundColorSpan(0x334EA1FF), at + 1, at + 1 + tag.length, 0)
                line.setSpan(android.text.style.ForegroundColorSpan(0xFF4EA1FF.toInt()), at + 1, at + 1 + tag.length, 0)
                line.setSpan(android.text.style.StyleSpan(Typeface.BOLD), at + 1, at + 1 + tag.length, 0)
            }
            text(c, line, 13.5f, DIM, top = 3)
        }
        RwText.beforeLine(p, s, zone, nowSec)?.let { text(c, it, 13f, DIM, top = 3) }
        RwText.bestLine(p.best, p.run, p.hours, zone)?.let { text(c, it, 13.5f, GOOD, top = 3) }
        if (today && !passed && nowSec != null && p.run.planned && !p.run.done && p.second == null)
            RwText.remaining(p, nowSec).firstOrNull()?.let { w -> RwText.cutLine(p.run.type, p.run.minutes, p.needSec, nowSec, w, zone)?.let { it to w } }?.let { (line, w) ->
                // offer the same cut in intervals.icu (confirm first, Undo after), when today's planned run can be shortened there
                val run = runCatching { Weather.plannedWorkout(RunWindows.weekRuns(a), LocalDate.now().toString()) }.getOrNull()?.takeIf { SessionFlow.canShorten(it) }
                val over = RwText.overMin(p.run.minutes, p.needSec, nowSec, w) ?: 0
                text(c, if (run != null) "$line · Shorten in intervals.icu ›" else line, 13.5f, WARN, top = 3).apply {
                    if (run != null) setOnClickListener { SessionFlow.shortenToFit(a, run, over) { onChange() } }
                }
            }
        if (today && !passed) gymSqueeze(p, zone)?.let { text(c, it, 13f, 0xFFFF9F43.toInt(), top = 3) }
        if (today && head.none) runCatching { RunWindows.fallbackLines(a, p) }.getOrDefault(emptyList()).forEach { text(c, it, 13.5f, WARN, top = 3) }
        p.summary.note?.let { text(c, it, 12.5f, DIM, top = 2) }
        if (head.none && !passed && p.split == null) text(c, p.summary.pick, 13f, DIM, top = 2)
        if (today) Watch.reason(a)?.let { text(c, "Watching closely: $it", 12.5f, GOOD, top = 2) }
    }

    /** Links: the hour list always, Sky now (travel: the Right-now chips as a small sheet), options when the window is tight or at risk. */
    private fun rwLinks(c: LinearLayout, p: Weather.DayPlan, skyNow: Boolean = false) {
        val cand = runCatching { SwapFlow.forDate(a, p.date) }.getOrNull()
        val options = cand != null && (cand.trigger == Swaps.Trigger.TIGHT || cand.trigger == Swaps.Trigger.AT_RISK)
        if (skyNow) {
            val fr = FlowRow(a, dp(4))
            fun link(t: String, onClick: () -> Unit) = TextView(a).apply {
                text = t; setTextColor(0xFF4EA1FF.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setPadding(0, dp(4), dp(18), dp(4))
                setOnClickListener { onClick() }
            }
            fr.addView(link("Hour by hour ›") { RunWindowActivity.open(a, p.date, hours = true) })
            fr.addView(link("Sky now ›") { skyNowSheet() })
            if (options && cand != null) fr.addView(link("Can't make it? Options ›") { SwapActivity.open(a, p.date, cand.workout.eventId, cand.trigger, cand.why) })
            c.addView(fr, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
            return
        }
        val links = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        links.addView(TextView(a).apply {
            text = "Hour by hour ›"; setTextColor(0xFF4EA1FF.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setOnClickListener { RunWindowActivity.open(a, p.date, hours = true) }
        })
        if (options && cand != null) {
            links.addView(TextView(a).apply { text = "  ·  "; setTextColor(FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) })
            links.addView(TextView(a).apply {
                text = "Can't make it? Options ›"; setTextColor(0xFF4EA1FF.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setOnClickListener { SwapActivity.open(a, p.date, cand.workout.eventId, cand.trigger, cand.why) }
            })
        }
        c.addView(links)
    }

    /** Travel: the "Right now" sky chips (Cloudy, Partly, Clear, Rain) as a small sheet; a tap re-plans the windows and closes it. */
    private fun skyNowSheet() {
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(4)) }
        text(box, "What's the sky like where you are? The windows re-plan from it.", 13f, DIM)
        var dlg: AlertDialog? = null
        box.addView(RwUi.outsideRow(a) { dlg?.dismiss(); onChange() })
        dlg = AlertDialog.Builder(a).setTitle("Sky now").setView(box).setNegativeButton("Close", null).show()
    }

    /** "Run window · today" under today's call: whole windows, the sky chart (touch to scrub), links; tap the card for the day plan. */
    fun runWindowCard(col: LinearLayout, travel: Boolean = false) {
        val zone = java.time.ZoneId.systemDefault()
        // travel (display only): the 05:00–23:00 travel hours, also while previewing; normal mode is unchanged
        val s = RwStore.load(a).let { if (travel) TravelStore.travelHours(it) else it }
        val c = card(col)
        // travel: the treadmill and the 05–23 hours, said once in each state of the card
        val treadmill: () -> Unit = { if (travel) text(c, TRAVEL_TREADMILL, 12.5f, DIM, top = 6) }
        if (s.lat == null || s.lon == null) {
            label(c, "Run window")
            text(c, "Set your location in Settings → Run windows", 14.5f, DIM, top = 4)
            treadmill()
            c.setOnClickListener { a.startActivity(android.content.Intent(a, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_OPEN, "rw")) }
            return
        }
        val today = LocalDate.now()
        val plans = RunWindows.plans(a, today, 2, travelHours = travel)
        RunWindows.autoRefresh(a) { onChange() }
        val p = plans.getOrNull(0)
        if (p == null || p.noData) {
            label(c, "Run window")
            text(c, "Forecast not loaded yet. Tap to fetch it.", 14.5f, DIM, top = 4)
            treadmill()
            c.setOnClickListener { RunWindows.refreshAsync(a, manual = true) { onChange() } }
            return
        }
        val travelNote = if (travel) TRAVEL_NOTE else null
        val t = plans.getOrNull(1)
        // travel, a day you change towns: both of them on one card
        fun moveOn(d: LocalDate): MoveCard? = if (!travel) null else runCatching { RunWindows.moveCard(a, d)?.takeIf { it.sameClock } }.onFailure { DebugLog.error("travel run windows: move day", it) }.getOrNull()
        val lead = RunWindows.leadDay(java.time.LocalTime.now().hour, p.passed, p.run.done, p.window != null, p.split != null)
        if (lead == RunWindows.Lead.TOMORROW && t != null && !t.noData) {
            // Evening, today's run done, or nothing left today: tomorrow leads, today shrinks to one line
            rwLabel(c, t, "TOMORROW", travelNote)
            swapBanner(c, today.plusDays(1))
            windowBlock(c, t, s, zone, today = false, compact = travel, move = moveOn(today.plusDays(1)))
            val pw = p.window
            val todayLine = when {
                p.run.done -> "Today: ✓ run done"
                p.passed -> "Today: window passed" + (if (pw != null) " (" + Weather.range(pw, zone) + ")" else "")
                pw == null -> "Today: no window fits"
                else -> "Today: " + RwText.headline(p, zone, System.currentTimeMillis() / 1000).text
            }
            text(c, todayLine, 13f, if (p.run.done) GOOD else DIM, top = 8)
            if (travel) { treadmill(); rwLinks(c, t, skyNow = true) }
            c.setOnClickListener { RunWindowActivity.open(a, today.plusDays(1)) }
            return
        }
        if (p.run.done) {
            rwLabel(c, p, "TODAY", travelNote)
            text(c, "✓ Today's run is done", 22f, GOOD, bold = true, top = 2)
            text(c, "Tap for today's plan  ›", 12f, 0xFF4EA1FF.toInt(), top = 8)
            treadmill()
            c.setOnClickListener { RunWindowActivity.open(a, today) }
            return
        }
        rwLabel(c, p, "TODAY", travelNote)
        swapBanner(c)
        // travel: the hours today's top route (your saved pick first) is shaded 60 %+, from its shade by hour
        val shade = if (travel) runCatching {
            val place = RouteInputs.today(a) ?: return@runCatching null
            val sum = RouteStore.summary(a, place.key)?.takeIf { it.date == place.date } ?: return@runCatching null
            val top = sum.picks.firstOrNull { it.name == RouteStore.savedPick(a, place.key) } ?: sum.picks.firstOrNull() ?: return@runCatching null
            top.byHour.takeIf { h -> h.any { it >= 0 } }?.let { FocusText.shadeSpans(it) }
        }.getOrNull() else null
        val move = moveOn(today)
        windowBlock(c, p, s, zone, today = true, compact = travel, shade = shade, move = move)
        if (travel && move == null) runCatching {
            // what's dry outside the drawn window (05–23 while travelling), and rain in the morning or at night
            val ref = p.best ?: RwText.remaining(p, System.currentTimeMillis() / 1000).firstOrNull() ?: p.window
            TravelDry.lines(p.hours, today, ref?.start, ref?.end, System.currentTimeMillis() / 1000, zone, p.why)
                .forEach { text(c, it.text, 13f, if (it.warn) WARN else GOOD, top = 3) }
        }.onFailure { DebugLog.error("travel run window: dry hours", it) }
        if (travel) {
            // tomorrow and the treadmill in one line, then Hour by hour › and Sky now › (the Right-now chips as a sheet)
            text(c, (if (t != null && !t.noData) "Tomorrow " + RwText.headline(t, zone).text.removePrefix("Run any time ").replaceFirstChar { it.lowercase() } + " · " else "") + "treadmill any time", 13f, DIM, top = 8)
            rwLinks(c, p, skyNow = true)
        } else {
            if (t != null && !t.noData) {
                text(c, "Tomorrow  " + RwText.headline(t, zone).text, 13f, DIM, top = 8)
            }
            // "Right now" taps: what it's like outside, to check the forecasts (today only)
            c.addView(RwUi.outsideRow(a) { onChange() })
        }
        c.setOnClickListener { RunWindowActivity.open(a, today) }
    }

    /** "Run windows · 7 days" on the Week screen: one row per day with a mini strip; rows fade further out. */
    fun runWindowsWeek(col: LinearLayout, insetDp: Int = 0) {
        val zone = java.time.ZoneId.systemDefault()
        val s = RwStore.load(a)
        val c = card(col)
        c.tag = "rw7"
        label(c, "Run windows · 7 days")
        if (s.lat == null || s.lon == null) {
            text(c, "Set your location in Settings → Run windows", 14.5f, DIM, top = 4)
            c.setOnClickListener { a.startActivity(android.content.Intent(a, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_OPEN, "rw")) }
            return
        }
        RunWindows.autoRefresh(a) { onChange() }
        val plans = RunWindows.plans(a, LocalDate.now(), 7)
        if (plans.isEmpty()) text(c, "Forecast not loaded yet. Tap Refresh now.", 14f, DIM, top = 4)
        val wPx = chartW() - dp(insetDp)
        val nowSec = System.currentTimeMillis() / 1000
        val weekRuns = RunWindows.weekRuns(a)
        plans.forEachIndexed { i, p ->
            val row = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; setPadding(0, dp(10), 0, dp(4))
                alpha = (1f - i * 0.08f).coerceAtLeast(0.45f)
            }
            val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            top.addView(TextView(a).apply {
                text = p.date.format(DateTimeFormatter.ofPattern("EEE d", loc)); setTextColor(TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }, LinearLayout.LayoutParams(dp(62), ViewGroup.LayoutParams.WRAP_CONTENT))
            val w = p.window
            top.addView(TextView(a).apply {
                text = when {
                    p.noData -> "no forecast"
                    p.windows.isNotEmpty() -> RwText.headline(p, zone, if (p.date == LocalDate.now()) nowSec else null).text.removePrefix("Run any time ")
                    w == null -> "no window"
                    else -> Weather.range(w, zone) + (if (w.icons.isEmpty()) "" else "  " + w.icons.joinToString(" "))
                }
                setTextColor(TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            top.addView(TextView(a).apply { text = if (p.run.planned) p.run.type.label else "no run"; setTextColor(FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) })
            row.addView(top)
            if (!p.noData) {
                text(row, (if (p.run.planned) p.run.name + " · " else "") + p.summary.short, 12.5f, DIM)
                val bmp = RwViews.strip(a, p, s, wPx, true, if (i == 0) nowSec else null)
                image(row, bmp, (bmp.height / d).roundToInt(), hold = true)
            }
            val pw = Weather.plannedWorkout(weekRuns, p.date.toString())
            val pwId = pw?.eventId
            if (pw != null && pwId != null && SwapFlow.state(a, pwId) == null) {
                val risk = Swaps.atRisk(p, s)
                if (risk != null) {
                    text(row, "No good time to run (" + risk + ") — likely to miss " + pw.name + "? See options ›", 12.5f, 0xFFFF9F43.toInt(), top = 4).setOnClickListener {
                        SwapActivity.open(a, p.date, pwId, Swaps.Trigger.AT_RISK, risk)
                    }
                }
                if (!p.date.isBefore(LocalDate.now())) row.setOnLongClickListener {
                    AlertDialog.Builder(a)
                        .setTitle(pw.name)
                        .setItems(arrayOf<CharSequence>(LoadImpactUi.item("Can't make " + pw.name + " ›", LoadImpactUi.line(a, LoadImpact.skip(pw))))) { _, _ -> SwapActivity.open(a, p.date, pwId, Swaps.Trigger.MANUAL) }
                        .setNegativeButton("Cancel", null)
                        .show()
                    true
                }
            }
            row.setOnClickListener { RunWindowActivity.open(a, p.date) }
            c.addView(row)
        }
        if (plans.isNotEmpty()) c.addView(TextView(a).apply {
            text = "Missed a session, or can't make one? Fit it in ›"
            setTextColor(0xFF4EA1FF.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setPadding(0, dp(12), 0, 0)
            setOnClickListener { SwapActivity.open(a, null, null, Swaps.Trigger.MANUAL) }
        })
        val foot = TextView(a).apply {
            text = "Refresh now" + (RunWindows.asOf(a)?.let { "   ·   forecast $it" } ?: "")
            setTextColor(0xFF4EA1FF.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setPadding(0, dp(12), 0, 0)
            setOnClickListener { text = "Refreshing…"; RunWindows.refreshAsync(a, manual = true) { onChange() } }
        }
        c.addView(foot)
    }

    /** "Coach replied": answers and recaps from today's and yesterday's coach notes that haven't been shown yet. */
    fun coachRepliedCard(col: LinearLayout) {
        val notes = Prefs.coachNotes(a)
        if (notes.isEmpty()) return
        val seen = Prefs.coachSeen(a)
        class Item(val key: String, val title: String, val line: String, val activityId: String?, val name: String?)
        val items = mutableListOf<Item>()
        val today = java.time.LocalDate.now()
        for (date in listOf(today.minusDays(1).toString(), today.toString())) {
            val n = notes[date]?.let { CoachNotes.parse(it) } ?: continue
            for (w in n.workouts) { val r = w.recap ?: continue; val k = "$date|W|${w.activityId}"
                if (k !in seen) items += Item(k, w.name, r.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim(), w.activityId, w.name) }
            for (q in n.questions) { val ans = q.answer ?: continue; val k = "$date|Q|${q.n}"
                if (k !in seen) items += Item(k, q.topic, ans.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim(), n.workouts.firstOrNull { it.name == q.topic }?.activityId, q.topic) }
        }
        if (items.isEmpty()) return
        val shown = items.take(3)
        val c = card(col)
        label(c, "Coach replied", GOOD)
        for (item in shown) {
            val row = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0) }
            row.addView(TextView(a).apply { text = item.title; setTextColor(TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
            row.addView(TextView(a).apply { text = item.line; setTextColor(DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
            item.activityId?.let { id -> row.setOnClickListener { GymRoute.open(a, id, item.name ?: item.title, item.key.substringBefore("|")) } }
            c.addView(row)
        }
        Prefs.saveCoachSeen(a, seen + shown.map { it.key })
    }

    /** Differences between your entered numbers and intervals.icu (the app uses yours). */
    fun deviationsCard(col: LinearLayout) {
        val dev = Deviations.compute(a)
        if (dev.isEmpty()) return
        val c = card(col)
        label(c, "Check intervals.icu", WARN)
        dev.forEach { bullet(c, WARN, it) }
        info(c, "The app is using your numbers. Update intervals.icu yourself if it should match. The app never changes it.")
    }

    /** Today's planned sessions with their power steps (app only). */
    fun todayPowerCard(col: LinearLayout) {
        val s = Prefs.snapshot(a) ?: return
        val todo = s.workouts.filter { it.status != WorkoutStatus.DONE }
        val canAdd = s.today == LocalDate.now().toString() && Prefs.credentials(a) != null
        if (todo.isEmpty() && !(canAdd && SessionRules.offerAddWorkout(s.workouts.size)) && !(canAdd && s.workouts.isNotEmpty())) return
        val c = card(col)
        val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        label(head, "Today's targets").apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        if (canAdd) head.addView(TextView(a).apply {
            text = "＋"; setTextColor(DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f); setPadding(dp(10), 0, 0, 0)
            contentDescription = "Add a workout"
            setOnClickListener { AddToday.addWorkout(a, onChange) }
        })
        c.addView(head)
        if (todo.isEmpty()) {
            if (s.workouts.isEmpty()) {
                text(c, "Nothing planned today", 15f, DIM, top = 8)
                c.addView(TextView(a).apply {
                    text = "+ Add a workout ›"
                    setTextColor(0xFF4EA1FF.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setPadding(0, dp(10), 0, 0)
                    setOnClickListener { AddToday.addWorkout(a, onChange) }
                })
            } else text(c, "All done today", 15f, DIM, top = 8)
            return
        }
        val cp = PowerModel.now(a)?.cp
        for (w in todo) {
            // a planned row has a ribbed grip on its right edge; long-press the row or tap the grip to move it to another day
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            text(body, spans(WidgetRenderer.sportIcon(w.type) + "  " to TEXT, w.name to TEXT, "   " + WidgetRenderer.meta(w) + ExpDistUi.suffix(a, w) to FAINT), 15f, top = 8)
            val steps = w.steps
            if (steps != null) text(body, steps, 13.5f, Charts.SUBT, top = 2)
            else if (cp != null && Regex("sub.?t|threshold", RegexOption.IGNORE_CASE).containsMatchIn(w.name))
                text(body, "SubT reps ≈ ${(cp * 0.88).roundToInt()}–${(cp * 0.92).roundToInt()} W (88–92% of CP ${cp.roundToInt()} W), HR under 172", 13.5f, Charts.SUBT, top = 2)
            row.addView(body, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            // a planned run opens its sheet: targets, expected distance and the speed of each step
            if (RunStore.expected(a, w) != null) row.setOnClickListener { SessionSheet.show(a, w, onChange) }
            if (w.eventId != null && canAdd) {
                row.addView(TextView(a).apply {
                    text = "⋮⋮"; setTextColor(FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); setPadding(dp(12), dp(8), dp(2), 0)
                    contentDescription = "Move ${w.name} to another day"
                    setOnClickListener { MoveDay.open(a, w, onChange) }
                })
                row.setOnLongClickListener { MoveDay.open(a, w, onChange); true }
            }
            c.addView(row)
        }
    }

    /** Quiet weekly checklist: key sessions and load against plan. */
    /** Recently done workouts: tap one for its steps against targets. */
    fun recentWorkoutsCard(col: LinearLayout) {
        val s = Prefs.snapshot(a) ?: return
        val done = s.week.filter { it.status == WorkoutStatus.DONE && it.activityId != null && !it.type.contains("Walk", true) }.sortedByDescending { it.date }.take(5)
        if (done.isEmpty()) return
        val c = card(col)
        label(c, "Done this week · tap for detail")
        val hevyDone = hevyByDate()
        for (w in done) {
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(9), 0, dp(3)); gravity = Gravity.CENTER_VERTICAL }
            r.addView(TextView(a).apply {
                val gl = gymLabel(w, hevyDone)
                text = spans((if (gl != null) "🏋️" else WidgetRenderer.sportIcon(w.type)) + "  " to TEXT, (gl ?: w.name) to TEXT, "   " + (date(w.date)?.format(DateTimeFormatter.ofPattern("EEE", loc)) ?: "") to FAINT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(TextView(a).apply { text = WidgetRenderer.meta(w) + "  ›"; setTextColor(DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) })
            r.setOnClickListener { GymRoute.open(a, w) }
            c.addView(r)
        }
    }

    fun weekChecklist(col: LinearLayout) {
        val s = Prefs.snapshot(a) ?: return
        val wk = s.week
        if (wk.isEmpty()) return
        val c = card(col)
        label(c, "This week")
        fun matches(w: Workout, re: Regex) = re.containsMatchIn(w.name)
        val subt = Regex("sub.?t|threshold", RegexOption.IGNORE_CASE)
        val strength = Regex("gym|strength|weights", RegexOption.IGNORE_CASE)
        fun line(name: String, done: Int, total: Int, caption: String = "", mark: Int = 0) {
            val r = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0) }
            val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            val complete = total > 0 && done >= total
            top.addView(TextView(a).apply { text = name; setTextColor(if (complete) DIM else TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            top.addView(TextView(a).apply {
                text = (if (caption.isNotEmpty()) "$caption  " else "") + (if (total > 0) "$done / $total" else "–") + if (complete) "  ✓" else ""
                setTextColor(if (complete) GOOD else FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            })
            r.addView(top)
            // hairline progress
            val bar = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, 0) }
            val frac = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
            bar.addView(View(a).apply { setBackgroundColor(if (complete) 0x993DD68C.toInt() else 0x994EA1FF.toInt()) }, LinearLayout.LayoutParams(0, dp(2), frac.coerceAtLeast(0.001f)))
            bar.addView(View(a).apply { setBackgroundColor(0xFF2C3240.toInt()) }, LinearLayout.LayoutParams(0, dp(2), (1 - frac).coerceAtLeast(0.001f)))
            if (mark in 1 until total) {
                // a small tick on the bar at [mark] (e.g. the gym-streak minimum)
                val fl = android.widget.FrameLayout(a)
                fl.addView(bar, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                val tick = View(a).apply { setBackgroundColor(if (done >= mark) GOOD else DIM) }
                fl.addView(tick, android.widget.FrameLayout.LayoutParams(dp(2), dp(8)))
                fl.post { tick.translationX = fl.width * mark.toFloat() / total - dp(1); tick.translationY = -dp(1).toFloat() }
                r.addView(fl)
                r.addView(TextView(a).apply { text = "$mark needed for the gym streak"; setTextColor(FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f) })
            } else r.addView(bar)
            c.addView(r)
        }
        val subtAll = wk.filter { matches(it, subt) }
        line("SubT sessions", subtAll.count { it.status == WorkoutStatus.DONE }, subtAll.size)
        val longDone = wk.any { it.status == WorkoutStatus.DONE && it.type.contains("Run", true) && it.seconds >= 75 * 60 }
        val longPlanned = wk.any { it.type.contains("Run", true) && it.seconds >= 75 * 60 }
        line("Long run (75′+)", if (longDone) 1 else 0, if (longPlanned || longDone) 1 else 0)
        val str = wk.filter { matches(it, strength) }
        // A gym day counts when the planned event is done, a weight-training activity exists, or Hevy has a workout that day
        val hevy = hevyByDate()
        val wkDates = wk.mapNotNull { date(it.date) }.toSet()
        val gymDays = (str.filter { it.status == WorkoutStatus.DONE }.mapNotNull { date(it.date) } +
            wk.filter { it.status == WorkoutStatus.DONE && isWeights(it) }.mapNotNull { date(it.date) } +
            hevy.keys.filter { d -> wkDates.isNotEmpty() && Gym.weekStart(d) == Gym.weekStart(wkDates.min()) }).toSet()
        line("Strength", gymDays.size, maxOf(str.size, gymDays.size), mark = 3)
        val loadDone = LoadFactors.sum(wk.filter { it.status == WorkoutStatus.DONE })
        val loadPlan = LoadFactors.sum(wk) { if (it.status == WorkoutStatus.DONE) maxOf(it.plannedLoad, it.load) else it.load }
        line("Load", loadDone, loadPlan, "vs plan")
    }

    /** One-line streak summary for home. */
    fun streakLine(col: LinearLayout) {
        val st = Streaks.compute(a) ?: return
        val c = card(col)
        label(c, "Load-balance streak")
        text(c, spans("${st.weekStreak}" to TEXT, " week${if (st.weekStreak == 1) "" else "s"}" to DIM, "   ·   " to FAINT,
            "${st.monthStreak}" to TEXT, " month${if (st.monthStreak == 1) "" else "s"}" to DIM), 18f, top = 2)
        text(c, "Day streak ${st.dayStreak}", 12f, FAINT, top = 2)
        st.thisWeek?.let { dayDots(c, it.days, LocalDate.now()) }
        weekOutlook(c, st)
    }

    /** "This week: on track / at risk / lost" with the smallest fix (Apply adds the easy run in intervals.icu; Undo removes it). */
    private fun weekOutlook(c: LinearLayout, st: Streaks.Summary) {
        val o = runCatching { WeekOutlook.compute(a, st) }.getOrNull() ?: return
        val (word, col) = when (o.state) {
            WeekOutlook.State.ON_TRACK -> "On track" to GOOD
            WeekOutlook.State.AT_RISK -> "At risk" to WARN
            WeekOutlook.State.LOST -> "Won't pass" to BAD
            WeekOutlook.State.RECOVERY -> (if (o.why == WeekOutlook.TRAVEL_KIND) "Travel week · streak safe" else "Recovery week · streak safe") to 0xFF5EC8FF.toInt()
        }
        text(c, spans("This week: " to DIM, word to col), 14f, top = 10)
        o.why?.let { text(c, it, 12.5f, DIM, top = 2) }
        when {
            o.fix != null && o.state == WeekOutlook.State.AT_RISK -> text(c, "To save it: ${o.fix.text}", 13f, TEXT, top = 2)
            o.fix != null -> text(c, o.fix.text, 12f, FAINT, top = 2)
            else -> {
                val m = st.months.lastOrNull()
                text(c, if (m != null && m.failedWeeks == 0) "The month streak is still safe: one missed week a month is allowed." else
                    "Reset next Monday; the month streak needs the remaining weeks to pass.", 12f, FAINT, top = 2)
            }
        }
        val fix = o.fix
        val creds = Prefs.credentials(a)
        if (o.state == WeekOutlook.State.AT_RISK && fix != null && fix.adds.isNotEmpty() && creds != null) {
            val undo = SwapFlow.undoRec(a)
            val opts = if (undo != null) listOf("Add to intervals.icu", "Undo") else listOf("Add to intervals.icu")
            chipRow(c, opts, -1) { i ->
                if (i == 1) {
                    Thread { val r = runCatching { SwapFlow.undo(a) }
                        a.runOnUiThread { android.widget.Toast.makeText(a, r.fold({ it }, { "Couldn't undo: ${ErrText.shown("AppScreens", it)}" }), android.widget.Toast.LENGTH_LONG).show() } }.start()
                    return@chipRow
                }
                val what = fix.adds.joinToString(" and ") { "a ${it.minutes} min ${if (it.hike) "hike" else "walk"} on ${it.date}" }
                AlertDialog.Builder(a)
                    .setTitle("Add " + fix.adds.joinToString(" + ") { "${it.minutes} min ${if (it.hike) "hike" else "walk"}" } + "?")
                    .setMessage(LoadImpactUi.message("Adds $what to your intervals.icu calendar, written as heart-rate steps so its load counts. Undo removes it.",
                        LoadImpactUi.line(a, LoadImpact.Plan(fix.adds.map { LoadImpact.Change(it.date, it.minutes * WeekOutlook.rateOf(it.hike), if (it.hike) "Hike" else "Walk") }, true))))
                    .setPositiveButton("Add") { _, _ ->
                        val opt = Swaps.Option("week-save-walk", "Walk or hike to save the week", emptyList(),
                            fix.adds.map { Swaps.Change.AddWalk(it.date, it.minutes, it.hike) }, emptyList(), 0, 0.0)
                        Thread { val r = runCatching { SwapFlow.apply(a, opt, "this week's load balance", null) }
                            a.runOnUiThread { android.widget.Toast.makeText(a, r.fold({ it }, { "Couldn't add it: ${ErrText.shown("AppScreens", it)}" }), android.widget.Toast.LENGTH_LONG).show() } }.start()
                    }
                    .setNegativeButton("Cancel", null).show()
            }
        } else if (o.state == WeekOutlook.State.AT_RISK && fix?.addDate != null && creds != null) {
            val undo = SwapFlow.undoRec(a)
            val opts = if (undo != null) listOf("Add to intervals.icu", "Undo") else listOf("Add to intervals.icu")
            chipRow(c, opts, -1) { i ->
                if (i == 1) {
                    Thread { val r = runCatching { SwapFlow.undo(a) }
                        a.runOnUiThread { android.widget.Toast.makeText(a, r.fold({ it }, { "Couldn't undo: ${ErrText.shown("AppScreens", it)}" }), android.widget.Toast.LENGTH_LONG).show() } }.start()
                    return@chipRow
                }
                AlertDialog.Builder(a)
                    .setTitle("Add ${fix.addMinutes} min easy run?")
                    .setMessage(LoadImpactUi.message("Adds an easy run on ${fix.addDate} to your intervals.icu calendar, written as a workout step so its load counts. Undo removes it.",
                        LoadImpactUi.line(a, LoadImpact.add(fix.addDate, LoadImpact.easyRunLoad(LoadImpactUi.snapshot(a), fix.addMinutes), "Run", true))))
                    .setPositiveButton("Add") { _, _ ->
                        val opt = Swaps.Option("week-save", "Easy run to save the week", emptyList(),
                            listOf(Swaps.Change.AddEasy(fix.addDate, fix.addMinutes, name = "Easy run (save the week)")), emptyList(), 0, 0.0)
                        Thread { val r = runCatching { SwapFlow.apply(a, opt, "this week's load balance", null) }
                            a.runOnUiThread { android.widget.Toast.makeText(a, r.fold({ it }, { "Couldn't add it: ${ErrText.shown("AppScreens", it)}" }), android.widget.Toast.LENGTH_LONG).show() } }.start()
                    }
                    .setNegativeButton("Cancel", null).show()
            }
        }
    }

    private fun statusColor(st: Streaks.Status) = when (st) {
        Streaks.Status.GREEN -> GOOD
        Streaks.Status.AMBER -> WARN
        Streaks.Status.RED -> BAD
        Streaks.Status.EXEMPT, Streaks.Status.TAPER_OK, Streaks.Status.TAPER_MISS -> 0xFF5EC8FF.toInt()
        Streaks.Status.MINI -> 0xFF8C9EFF.toInt()
        Streaks.Status.NONE -> 0xFF2C3240.toInt()
    }

    private fun dayDots(parent: LinearLayout, days: List<Streaks.DayResult>, today: LocalDate) {
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        val monday = days.firstOrNull()?.date ?: return
        for (i in 0 until 7) {
            val dd = monday.plusDays(i.toLong())
            val res = days.firstOrNull { it.date == dd }
            val cell = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            cell.addView(TextView(a).apply {
                text = if (res == null) "○" else "●"; gravity = Gravity.CENTER
                setTextColor(if (res == null) 0xFF2C3240.toInt() else statusColor(res.status)); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            })
            cell.addView(TextView(a).apply {
                text = dd.dayOfWeek.getDisplayName(java.time.format.TextStyle.NARROW, loc); gravity = Gravity.CENTER
                setTextColor(if (dd == today) TEXT else FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            })
            r.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        parent.addView(r)
    }

    // ================================================================ Streaks tab

    /** A card whose body opens on tap (closed by default). */
    private fun collapsible(col: LinearLayout, title: String, open: Boolean = false): LinearLayout {
        val c = card(col)
        val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; visibility = if (open) View.VISIBLE else View.GONE }
        val head = TextView(a).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); letterSpacing = 0.08f; setTextColor(DIM)
            fun label(o: Boolean) { text = title.uppercase(loc) + if (o) "   ⌄" else "   ›" }
            label(open)
            setOnClickListener { val o = body.visibility != View.VISIBLE; body.visibility = if (o) View.VISIBLE else View.GONE; label(o) }
        }
        c.addView(head); c.addView(body)
        return body
    }

    /** Six badges in two rows; the ones still to earn are dimmed and say what is missing. Worked out again in the background while you look. */
    private fun awards(col: LinearLayout) {
        val c = card(col); label(c, "Awards")
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }; c.addView(box)
        fun fill(l: List<Awards.Got>) {
            box.removeAllViews()
            if (l.isEmpty()) { text(box, "Working your awards out…", 14f, DIM, top = 4); return }
            for (r in l.chunked(3)) {
                val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
                for (g in r) {
                    val t = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL; contentDescription = "${g.a.title}: " + (if (g.earned) "earned, " else "not yet, ") + g.line }
                    t.addView(BadgeView(a, g.a.a, g.a.b, g.badge).apply { alpha = if (g.earned) 1f else 0.45f }, LinearLayout.LayoutParams(dp(68), dp(72)))
                    text(t, g.a.title, 13.5f, if (g.earned) TEXT else DIM, bold = true, top = 4).gravity = android.view.Gravity.CENTER
                    text(t, g.line, 12f, DIM).gravity = android.view.Gravity.CENTER
                    row.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                }
                box.addView(row)
            }
        }
        val had = Awards.load(a); fill(had)
        val app = a.applicationContext
        Thread { runCatching { Awards.update(app); Awards.load(app) }.onSuccess { l -> if (l != had) box.post { fill(l) } }.onFailure { DebugLog.error("awards not worked out", it) } }.start()
    }

    fun streaks(col: LinearLayout) {
        val st = Streaks.compute(a)
        val top = card(col)
        label(top, "Load-balance streaks")
        if (st == null) { text(top, "Needs about two months of Fitness history. Loading…", 14f, DIM, top = 4); return }
        stats3(top, listOf(
            Triple("Week streak", "${st.weekStreak}" to GOOD, "best ${st.bestWeekStreak}"),
            Triple("Month streak", "${st.monthStreak}" to GOOD, "${st.months.count { it.passed == true }} passed"),
            Triple("This week", (st.thisWeek?.let { w -> if (w.kind == "taper / race week") "Taper" else w.avgForm?.let { FormCalc.fmt(it) } } ?: "–") to
                (st.thisWeek?.avgForm?.let { if (it in -10.0..5.0) GOOD else WARN } ?: 0xFF5EC8FF.toInt()), "avg Form so far"),
        ))
        st.thisWeek?.let { dayDots(top, it.days, LocalDate.now()) }
        text(top, "Day streak ${st.dayStreak} · best ${st.bestDayStreak}", 12f, FAINT, top = 6)

        awards(col)

        // Calibrate (up front)
        val cal = card(col)
        label(cal, "Calibrate")
        val band = Prefs.fitnessBand(a); val fat = Prefs.fatigueMin(a); val tol = Prefs.planTolerance(a)
        text(cal, "Fitness floor: stay within this % of your reference peak", 12.5f, FAINT, top = 4)
        chipRow(cal, listOf(5, 10, 15, 20).map { "$it%" }, listOf(5, 10, 15, 20).indexOf(band)) { Prefs.setFitnessBand(a, listOf(5, 10, 15, 20)[it]); onChange() }
        text(cal, "Fatigue: weekly average at least this % of Fitness", 12.5f, FAINT, top = 8)
        chipRow(cal, listOf(90, 95, 100, 105).map { "$it%" }, listOf(90, 95, 100, 105).indexOf(fat)) { Prefs.setFatigueMin(a, listOf(90, 95, 100, 105)[it]); onChange() }
        text(cal, "On-plan weeks count (build blocks): actual load within ± of planned", 12.5f, FAINT, top = 8)
        chipRow(cal, listOf(0, 10, 15, 20).map { if (it == 0) "Off" else "±$it%" }, listOf(0, 10, 15, 20).indexOf(tol)) { Prefs.setPlanTolerance(a, listOf(0, 10, 15, 20)[it]); onChange() }
        if (Prefs.loadIndex(a) == null) text(cal, "Loading your planned vs actual load history…", 11.5f, FAINT, top = 4)

        streakInsights(col, st)
        streakHistory(col, "Week streaks", st.weekRuns, st.weeks.firstOrNull()?.monday, "weeks",
            periods = st.weeks.filter { it.complete }.map { Triple(it.monday, it.monday.plusDays(6), it.passed) })
        streakHistory(col, "Month streaks", st.monthRuns, st.months.firstOrNull()?.month, "months",
            periods = st.months.filter { it.passed != null }.map { Triple(it.month, it.month.plusMonths(1).minusDays(1), it.passed) })

        // Week by week (collapsed)
        val wc = collapsible(col, "Week by week")
        for (w in st.weeks.reversed()) {
            val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
            head.addView(TextView(a).apply { text = "${w.monday.format(dm)} – ${w.monday.plusDays(6).format(dm)}"; setTextColor(TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(TextView(a).apply {
                text = when { !w.complete -> "in progress"; w.passed == true -> if (w.borderline) "✓ Pass, borderline" else "✓ passed"; w.passed == false -> "missed"; else -> "not judged" }
                setTextColor(when { !w.complete -> DIM; w.passed == true -> GOOD; w.passed == false -> BAD; else -> FAINT }); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            })
            wc.addView(head)
            dayDots(wc, w.days, LocalDate.now())
            val facts = listOfNotNull(
                w.kind.takeIf { it != "build week" },
                w.avgForm?.let { "avg Form ${FormCalc.fmt(it)}" },
                w.avgRatio?.let { "Fatigue ${(it * 100).roundToInt()}% of Fitness" },
                if (w.exitCtl != null && w.floor != null) "exit Fitness ${w.exitCtl.roundToInt()} (floor ${w.floor.roundToInt()})" else null,
                w.exitForm?.let { "exit Form ${FormCalc.fmt(it)}" },
                if (w.planned != null && w.actual != null && w.planned > 0) "load ${w.actual}/${w.planned} planned (${(w.actual * 100 / w.planned)}%)" else null,
            )
            text(wc, facts.joinToString(" · "), 11.5f, FAINT, top = 2)
            if (w.reasons.isNotEmpty() && (w.passed == false || w.relaxed)) text(wc, w.reasons.joinToString(" · "), 11.5f, if (w.passed == false || w.borderline) WARN else FAINT, top = 1)
        }
        // Months (collapsed)
        val mc = collapsible(col, "Months")
        for (m in st.months.reversed()) {
            row(mc, listOf(
                m.month.format(DateTimeFormatter.ofPattern("MMMM yyyy", loc)) to TEXT,
                (when (m.passed) { true -> "✓ passed"; false -> "missed"; null -> "in progress" }) to (when (m.passed) { true -> GOOD; false -> BAD; null -> FAINT }),
            ), weights = listOf(1.4f, 1f))
            val parts = listOfNotNull(
                m.avgForm?.let { "avg Form ${FormCalc.fmt(it)}" },
                if (m.entryCtl != null && m.exitCtl != null) "Fitness ${m.entryCtl.roundToInt()} → ${m.exitCtl.roundToInt()} (${if (m.exitCtl >= m.entryCtl) "+" else "−"}${abs1((m.exitCtl / m.entryCtl - 1) * 100).roundToInt()}%)" else null,
                "${m.failedWeeks} week${if (m.failedWeeks == 1) "" else "s"} failed",
                if (m.hadRace) "race month" else null,
                if (m.onPlan) "on plan" else null,
            )
            text(mc, parts.joinToString(" · "), 11.5f, FAINT, top = 0)
        }
        // Day streaks (collapsed)
        val dc = collapsible(col, "Day streaks")
        streakHistory(dc, "Day streaks", st.dayRuns, st.days.firstOrNull()?.date, "days", inCard = false)

        // Rules & settings (collapsed)
        val rules = collapsible(col, "Rules")
        text(rules, spans("Week (Mon–Sun) passes when:" to TEXT), 14f, bold = true, top = 8)
        text(rules, "• average Form across the week is in the Grey zone (−10${FormCalc.unit} to +5${FormCalc.unit})\n" +
            "• average Fatigue is at least $fat% of average Fitness\n" +
            "• you exit the week (Sunday) with Fitness within $band% of your reference peak and Form in the Grey zone (unless Sunday is a TT or race)", 13.5f, DIM, top = 2)
        text(rules, "• or it was run on plan: actual load within ±$tol% of planned, average Form no deeper than −30${FormCalc.unit} and exit Fitness above the floor. That lets deliberate build weeks count", 13.5f, DIM, top = 2)
        text(rules, "• the 2nd week after an A race (days 8 to 14) is judged on relaxed limits: average Form −10${FormCalc.unit} to +${Streaks.RELAXED_FORM_MAX.toInt()}${FormCalc.unit}, average Fatigue at least ${(Streaks.RELAXED_FATIGUE_MIN * 100).roundToInt()}% of Fitness, and Fitness rising on the Sunday before. Exit rules stay. A pass within ${Streaks.BORDERLINE_MARGIN.toInt()} points of a limit is \"Pass, borderline\". The 1st week after still doesn't count and doesn't break the streak", 13.5f, DIM, top = 2)
        text(rules, spans("Month passes when:" to TEXT), 14f, bold = true, top = 12)
        text(rules, "• average Form is −12${FormCalc.unit} to +5${FormCalc.unit}, or down to −30${FormCalc.unit} if the month's load was on plan (a build month)\n• exit Fitness is at least 97% of entry (90% in a race month)\n• no more than one week failed", 13.5f, DIM, top = 2)
        text(rules, spans("Day streak (relaxed) passes when:" to TEXT), 14f, bold = true, top = 12)
        text(rules, "• Fitness stays within $band% of your reference peak\n• the 3-day average Form is −15${FormCalc.unit} to +8${FormCalc.unit}, so one rest or recovery day is fine\n• TT, taper and race days pass if the floor holds", 13.5f, DIM, top = 2)
        text(rules, spans("Lighter rules:" to TEXT), 14f, bold = true, top = 12)
        text(rules, "• TT / race / CP-test days: any workout or activity whose name contains race, TT, time trial, parkrun, CP or CPT (\"race pace\" doesn't count). The 2 days before, the day itself and the day after are left out of the Form and Fatigue averages, but the Fitness floor still applies\n" +
            "• Race taper (A 14 · B 10 · C 5 days), race day and the 3 days after always count as passed", 13.5f, DIM, top = 2)
        text(rules, spans("Day dots: " to FAINT, "● all build rules  " to GOOD, "● day streak OK  " to WARN, "● day streak broken  " to BAD, "● TT mini-taper  " to 0xFF8C9EFF.toInt(), "● race / taper" to 0xFF5EC8FF.toInt()), 11.5f, top = 10)
    }

    /** What broke the last streak, whether it was a one-off, the trend, and this week's action items. */
    private fun streakInsights(col: LinearLayout, st: Streaks.Summary) {
        val c = card(col)
        label(c, "Insights")
        val done = st.weeks.filter { it.complete && it.passed != null }
        if (done.isEmpty()) { text(c, "No completed weeks to learn from yet.", 13.5f, DIM, top = 4); return }

        // 1) What happened to the streak
        val lastFail = done.lastOrNull { it.passed == false }
        text(c, "What happened", 14f, TEXT, bold = true, top = 6)
        if (lastFail == null) {
            bullet(c, GOOD, "No failed weeks in your history here. The ${st.weekStreak}-week streak is your whole record.")
        } else {
            val before = st.weekRuns.firstOrNull { it.brokenOn == lastFail.monday }
            val afterIdx = done.indexOf(lastFail)
            val prevFails = done.take(afterIdx).takeLast(8).count { it.passed == false }
            val oneOff = (before?.length ?: 0) >= 3 && prevFails == 0
            bullet(c, BAD, "Week of ${lastFail.monday.format(dm)} broke " + (before?.let { "a ${it.length}-week streak" } ?: "the run") + ": " +
                lastFail.reasons.joinToString("; ").ifBlank { "missed the rules" } + ".")
            if (oneOff) bullet(c, GOOD, "It looks like a one-off: you'd passed ${before!!.length} weeks in a row with no misses in the 8 weeks before. Since then: ${st.weekStreak} week${if (st.weekStreak == 1) "" else "s"} back on track.")
            else if (prevFails > 0) bullet(c, WARN, "Not a one-off: $prevFails other miss${if (prevFails == 1) "" else "es"} in the 8 weeks before it.")
            if (st.weekStreak < st.bestWeekStreak) {
                val best = st.weekRuns.maxBy { it.length }
                bullet(c, DIM, "Your best was ${best.length} weeks (${best.start.format(dm)} – ${best.end.format(dm)} ${best.end.year}). You're ${st.bestWeekStreak - st.weekStreak} away from matching it.")
            }
        }

        val onPlanWeeks = done.count { it.kind == "on-plan build week" }
        if (onPlanWeeks > 0) bullet(c, 0xFF5EC8FF.toInt(), "$onPlanWeeks week${if (onPlanWeeks == 1) "" else "s"} passed on plan: Form deliberately below Grey in a build, with load within ±${Prefs.planTolerance(a)}% of planned.")

        // 2) Pattern / reflection
        text(c, "Pattern", 14f, TEXT, bold = true, top = 12)
        fun rate(l: List<Streaks.WeekResult>) = if (l.isEmpty()) null else l.count { it.passed == true } * 100 / l.size
        val r4 = rate(done.takeLast(4)); val r12 = rate(done.takeLast(12)); val rPrev = rate(done.dropLast(12).takeLast(12))
        bullet(c, if ((r12 ?: 0) >= 75) GOOD else WARN, "Passed ${r4 ?: 0}% of the last 4 weeks and ${r12 ?: 0}% of the last 12" + (rPrev?.let { " (vs $it% the 12 before)" } ?: "") + ".")
        val fails = done.filter { it.passed == false }
        val common = fails.flatMap { w -> w.reasons.map { r -> w to r } }.map { (w, r) -> when {
            r.startsWith("Average Form") -> if ((w.avgForm ?: 0.0) < -10.0) "weeks too hard (avg Form below −10${FormCalc.unit})" else "weeks too easy (avg Form above +5${FormCalc.unit})"
            r.startsWith("Exited with Form") -> "ending the week outside Grey"
            r.startsWith("Average Fatigue") -> "too little load (Fatigue low vs Fitness)"
            r.startsWith("Exited with Fitness") -> "Fitness slipping under the floor"
            else -> r
        } }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
        if (common.isNotEmpty()) bullet(c, WARN, "Weeks usually fail from " + common.take(2).joinToString(" and ") { "${it.key} (${it.value}×)" } + ".")
        val forms = done.mapNotNull { it.avgForm }
        if (forms.size >= 4) {
            val recent = forms.takeLast(4).average()
            bullet(c, DIM, "Average weekly Form over the last 4 weeks: ${FormCalc.fmt(recent)}" +
                (if (recent > 5) ". You're drifting fresh, which can quietly cost Fitness." else if (recent < -10) ". You're digging deep, so watch recovery." else ", right in the Grey zone."))
        }

        // 3) This week: projection from the plan + actions
        val s = Prefs.snapshot(a) ?: return
        val tw = st.thisWeek ?: return
        text(c, "This week", 14f, TEXT, bold = true, top = 12)
        if (tw.kind == "taper / race week") {
            bullet(c, 0xFF5EC8FF.toInt(), "Taper / race week: counts as a passed week. Rest up.")
            return
        }
        val sunday = tw.monday.plusDays(6).toString()
        val past = tw.days.mapNotNull { it.day }
        val future = s.proj.filter { it.date > LocalDate.now().toString() && it.date <= sunday }
        val all = past + future
        if (all.isEmpty()) return
        val avgForm = all.map { it.form }.average()
        val exit = all.last()
        val ratio = all.map { it.atl }.average() / all.map { it.ctl }.average()
        bullet(c, DIM, "Projected from your plan: avg Form ${FormCalc.fmt(avgForm)}, Sunday Form ${FormCalc.fmt(exit.form)}, Fatigue ${(ratio * 100).roundToInt()}% of Fitness.")
        val fatMin = Prefs.fatigueMin(a) / 100.0
        val actions = mutableListOf<Pair<Int, String>>()
        if (exit.form > 5) actions += WARN to "Sunday Form ${FormCalc.fmt(exit.form)} would be above Grey. Keep the planned long run, or add some steady volume late in the week."
        if (exit.form < -10) actions += WARN to "Sunday Form ${FormCalc.fmt(exit.form)} would be too deep. Make Saturday and Sunday easier."
        if (avgForm > 5) actions += WARN to "The week is trending too fresh. Don't skip the key sessions."
        if (avgForm < -10) actions += WARN to "The week is trending too hard. Swap one session for easy running."
        if (ratio < fatMin) actions += WARN to "Fatigue is only ${(ratio * 100).roundToInt()}% of Fitness, short of the ${(fatMin * 100).roundToInt()}% the week needs."
        if (actions.isEmpty()) actions += GOOD to "On track to pass. Run the plan as written."
        actions.forEach { (col2, t) -> bullet(c, col2, t) }
    }

    private fun streakHistory(col: LinearLayout, title: String, runs: List<Streaks.Run>, from: LocalDate?, unit: String, inCard: Boolean = true,
        periods: List<Triple<LocalDate, LocalDate, Boolean?>> = emptyList()) {
        val c = if (inCard) card(col) else col
        if (inCard) label(c, "History · $title")
        if (runs.isEmpty() || from == null) { text(c, "No completed $unit yet.", 13.5f, DIM, top = 4); return }
        val today = LocalDate.now()
        image(c, Charts.streakTimeline(runs, from, today, "$unit · green streak · red failed · blue race/taper", chartW(), dp(64), d, periods), 64)
        val current = runs.lastOrNull()?.takeIf { it.brokenOn == null }?.length ?: 0
        val longest = runs.maxBy { it.length }
        val avg = runs.filter { it.brokenOn != null }.map { it.length }.takeIf { it.isNotEmpty() }?.average()
        val breaks = runs.count { it.brokenOn != null }
        stats3(c, listOf(
            Triple("Current", "$current" to GOOD, unit),
            Triple("Longest", "${longest.length}" to TEXT, "${longest.start.format(dm)} – ${longest.end.format(dm)}"),
            Triple("Average", (avg?.let { fmt1(it) } ?: "–") to TEXT, "$breaks break${if (breaks == 1) "" else "s"}"),
        ))
        val why = runs.mapNotNull { it.brokenBy }.map { it.substringBefore(" ·").replace(Regex("[−-]?\\d+"), "#").trim() }
            .groupingBy { it }.eachCount().maxByOrNull { it.value }
        why?.let { text(c, spans("Most often ended by: " to FAINT, "${it.key.replace("#", "…")} (${it.value}×)" to WARN), 12.5f, top = 6) }
        for (r in runs.reversed().take(12)) {
            val head = "${r.start.format(dm)} → ${if (r.brokenOn == null) "now" else r.end.format(dm)}"
            text(c, spans(head to TEXT, "  ·  ${r.length} $unit" to (if (r.brokenOn == null) GOOD else DIM)), 13.5f, top = 8)
            if (r.brokenOn != null) text(c, "ended ${r.brokenOn.format(dm)}: ${r.brokenBy}", 12f, WARN, top = 0)
        }
        if (runs.size > 12) text(c, "+ ${runs.size - 12} earlier streaks", 11.5f, FAINT, top = 6)
    }

    // ================================================================ Streak calendar (multi-year / year)

    fun streakCalendar(col: LinearLayout, history: List<Day>?, loading: Boolean, error: String?, multiYear: Boolean, year: Int, unread: List<Int> = emptyList(), block: Int = 1, onRefresh: () -> Unit) {
        val head = card(col)
        label(head, if (!multiYear) "Streak calendar · $year" else if (block > 1) "Streak calendar · $block-year blocks" else "Streak calendar · multi-year")
        text(head, when {
            loading -> "Loading your Fitness history from intervals.icu…"
            error != null -> "Couldn't load: $error · tap to retry"
            unread.isNotEmpty() -> "Couldn't read: ${unread.joinToString()} · tap to retry"
            else -> "Each square is a day, coloured by its streak status. Tap to refresh."
        }, 12.5f, if (error != null || (!loading && unread.isNotEmpty())) WARN else FAINT, top = 2).setOnClickListener { onRefresh() }
        text(head, spans("● all rules  " to GOOD, "● day streak OK  " to WARN, "● broken  " to BAD, "● TT mini-taper  " to 0xFF8C9EFF.toInt(), "● race / taper  " to 0xFF5EC8FF.toInt(), "● no data" to 0xFF2C3240.toInt()), 11.5f, top = 6)
        val st = Streaks.compute(a, history) ?: return
        val byDate = st.days.associateBy { it.date }
        val today = LocalDate.now()
        val firstYear = st.days.firstOrNull { it.status != Streaks.Status.NONE }?.date?.year ?: today.year
        fun colorOf(d: LocalDate): Int = when {
            d.isAfter(today) -> 0xFF1B1F28.toInt()
            else -> byDate[d]?.let { statusColor(it.status) } ?: 0xFF262B36.toInt()
        }
        val years = if (multiYear) (today.year downTo firstYear).toList() else listOf(year)
        val sdf = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.getDefault())
        // hold and slide on a year: the day under your finger and its streak status
        fun scrubGrid(iv: ImageView, y: Int, w: Int, labels: Boolean) = Scrubber.attachImage(iv, hold = true) { bx, by ->
            val (day, cx) = Charts.yearGridDay(y, w, d, labels, bx, by) ?: return@attachImage null
            val r = byDate[day]
            val stt = r?.status
            val word = if (day.isAfter(today)) "Not yet" else when (stt) {
                Streaks.Status.GREEN -> "All rules"; Streaks.Status.AMBER -> "Day streak OK"; Streaks.Status.RED -> "Broken"
                Streaks.Status.TAPER_OK -> "Taper OK"; Streaks.Status.TAPER_MISS -> "Taper missed"; Streaks.Status.MINI -> "TT mini-taper"
                Streaks.Status.EXEMPT -> "Race / taper"; Streaks.Status.NONE, null -> "No data"
            }
            val lines = mutableListOf(Scrubber.Line(day.format(sdf)), Scrubber.Line(word, if (stt == null || stt == Streaks.Status.NONE || day.isAfter(today)) FAINT else statusColor(stt)))
            r?.notes?.firstOrNull()?.let { lines += Scrubber.Line(it, DIM) }
            Scrubber.Info(cx, emptyList(), lines)
        }
        fun summary(c: LinearLayout, ys: Set<Int>, label: String) {
            val yd = st.days.filter { it.date.year in ys && it.status != Streaks.Status.NONE }
            val green = yd.count { it.status == Streaks.Status.GREEN }
            val dayOk = yd.count { it.status != Streaks.Status.RED }
            val wk = st.weeks.filter { it.monday.year in ys && it.complete && it.passed != null }
            val bestDay = st.dayRuns.filter { it.start.year in ys || it.end.year in ys }.maxOfOrNull { it.length } ?: 0
            val bestWeek = st.weekRuns.filter { it.start.year in ys || it.end.year in ys }.maxOfOrNull { it.length } ?: 0
            if (yd.isEmpty()) text(c, "No Fitness data for $label.", 12.5f, FAINT, top = 4)
            else text(c, spans(
                "$green" to GOOD, " all-rules days · " to FAINT, "${(dayOk * 100.0 / yd.size).roundToInt()}%" to TEXT, " day-streak days · " to FAINT,
                "${wk.count { it.passed == true }}/${wk.size}" to TEXT, " weeks passed · best " to FAINT, "$bestDay d / $bestWeek wk" to TEXT,
            ), 12f, top = 6)
        }
        if (multiYear && block > 1) {
            // Blocks aligned to the current year: e.g. 2025–2026, 2023–2024 … or 2022–2026, 2017–2021 …
            val labelW = dp(40)
            for (grp in years.chunked(block)) {
                val c = card(col)
                val lo = grp.last(); val hi = grp.first()
                text(c, if (lo == hi) "$hi" else "$lo–$hi", 18f, TEXT, bold = true)
                grp.forEachIndexed { i, y ->
                    val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.BOTTOM }
                    val bmp = Charts.yearGrid(y, ::colorOf, chartW() - labelW, d, labels = i == 0)
                    val lab = TextView(a).apply {
                        text = "$y"; setTextColor(FAINT); setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f); typeface = android.graphics.Typeface.DEFAULT_BOLD
                        gravity = android.view.Gravity.CENTER_VERTICAL
                    }
                    val gridH = bmp.height - (if (i == 0) (14f * d).toInt() else 0)
                    row.addView(lab, LinearLayout.LayoutParams(labelW, gridH))
                    val giv = ImageView(a).apply { setImageBitmap(bmp); adjustViewBounds = true }
                    scrubGrid(giv, y, chartW() - labelW, i == 0)
                    row.addView(giv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    c.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(if (i == 0) 6 else 4) })
                }
                summary(c, grp.toSet(), if (lo == hi) "$hi" else "$lo–$hi")
            }
        } else for (y in years) {
            val c = card(col)
            text(c, "$y", if (multiYear) 18f else 22f, TEXT, bold = true)
            val bmp = Charts.yearGrid(y, ::colorOf, chartW(), d)
            val iv = ImageView(a).apply { setImageBitmap(bmp); adjustViewBounds = true }
            scrubGrid(iv, y, chartW(), true)
            c.addView(iv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
            summary(c, setOf(y), "$y")
        }
        if (history == null && !loading) text(card(col), "Showing the last 12 months until your full history loads.", 12f, FAINT)
    }

    // ================================================================ Power tab

    fun power(col: LinearLayout, view: Int) {
        val p = PowerModel.now(a)
        val s = Prefs.snapshot(a)
        if (p == null || s == null) {
            val c = card(col)
            label(c, "Power")
            text(c, "No running power found yet. Make sure Stryd (or Garmin) power syncs to intervals.icu, and set your running FTP or CP under intervals.icu Settings → Run.", 14f, DIM, top = 4)
            return
        }
        when (view) {
            0 -> powerDashboard(col, p, s)
            1 -> powerTrends(col, p, s)
            2 -> powerZones(col, s)
            else -> powerRace(col, p)
        }
        info(col, "Power comes from intervals.icu's primary power source (CP source: ${p.cpSource}). Stryd and Garmin read about 20% apart, so keep one source, ideally Stryd, as primary.")
    }

    private fun fmtW(v: Double?) = v?.let { "${it.roundToInt()} W" } ?: "–"
    private fun delta(now: Double, then: Double?, unit: String = "W") =
        then?.let { val dd = now - it; (if (dd >= 0) "+" else "−") + "${abs1(dd).roundToInt()} $unit" } ?: ""

    private fun powerDashboard(col: LinearLayout, p: PowerModel.Now, s: Snapshot) {
        val c = card(col)
        label(c, "Power dashboard")
        stats3(c, listOf(
            Triple("CP (FTP)", "${p.cp.roundToInt()}" to FormColors.FITNESS, p.eftp?.let { "eFTP ${it.roundToInt()}" + (delta(it, p.cp6wAgo).takeIf { d -> d.isNotEmpty() }?.let { d -> " · $d in 6 wk" } ?: "") } ?: "W"),
            Triple("W/kg", (p.wkg?.let { String.format(loc, "%.2f", it) } ?: "–") to TEXT, p.kg?.let { "${fmt1(it)} kg" } ?: "add weight"),
            Triple("RE", (p.re?.let { String.format(loc, "%.3f", it) } ?: "–") to GOOD, "speed per W/kg"),
        ))
        text(c, spans("Weight ${p.kg?.let { "${fmt1(it)} kg" } ?: "not set"}" to DIM,
            (if (Prefs.weightOverride(a) != null) "  (yours) · update ›" else "  (intervals.icu) · enter yours ›") to FormColors.FITNESS), 13f, top = 4)
            .setOnClickListener { askNumber("Your weight today (kg)", p.kg) { Prefs.setWeightOverride(a, it) } }
        val longDrift = s.runs.filter { it.seconds >= 75 * 60 && it.decoupling != null }.takeLast(5).map { it.decoupling!! }
        val reps = Prefs.subtReps(a)?.second.orEmpty().filter { it.watts != null }
        val subtW = reps.mapNotNull { it.watts }.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
        stats3(c, listOf(
            Triple("Power : HR", (p.powerHr?.let { String.format(loc, "%.2f", it) } ?: "–") to TEXT, "W per beat · 10 runs"),
            Triple("Durability", (if (longDrift.isEmpty()) "–" else "${fmt1(longDrift.average())}%") to (if (longDrift.isEmpty()) DIM else if (longDrift.average() < 5) GOOD else WARN), "drift on 75′+ runs"),
            Triple("SubT power", fmtW(subtW) to Charts.SUBT, subtW?.let { "${(it / p.cp * 100).roundToInt()}% of CP" } ?: "load Analysis"),
        ))
        // Reading
        val n = card(col)
        label(n, "What it says")
        p.slopePerMonth?.let { sl ->
            bullet(n, if (sl > 0.5) GOOD else if (sl < -0.5) WARN else DIM, "eFTP ${if (sl >= 0) "rising" else "falling"} ${fmt1(abs1(sl))} W/month over the last 90 days" +
                (p.eftp?.let { e -> p.cp3moAgo?.let { " (${delta(e, it)} vs 3 months ago)" } } ?: "") + ".")
            p.eftp?.let { e -> if (abs1(e - p.cp) >= 8) bullet(n, WARN, "eFTP ${e.roundToInt()} W is ${abs1(e - p.cp).roundToInt()} W ${if (e > p.cp) "above" else "below"} your set FTP ${p.cp.roundToInt()} W. Consider ${if (e > p.cp) "a CP test before raising" else "whether"} FTP in intervals.icu needs updating. I won't change it.") }
        }
        p.re?.let { re ->
            val reRuns = s.runs.mapNotNull { it.re(p.kg) }
            val ch = if (reRuns.size >= 10) (reRuns.takeLast(5).average() / reRuns.take(5).average() - 1) * 100 else null
            bullet(n, if (ch == null) DIM else if (ch >= 0) GOOD else WARN, "Running effectiveness ${String.format(loc, "%.3f", re)}" +
                (ch?.let { ", ${if (it >= 0) "up" else "down"} ${fmt1(abs1(it))}% over 90 days" } ?: "") +
                ". Judge RE by its trend rather than its absolute level: Garmin power usually gives about 0.85–0.90 and Stryd about 1.0. Strides, hills, strength and cadence work tend to lift it.")
        }
        if (longDrift.isNotEmpty()) bullet(n, if (longDrift.average() < 5) GOOD else WARN,
            if (longDrift.average() < 5) "Power:HR drift under 5% on long runs, which is good marathon durability." else "Power:HR drift ${fmt1(longDrift.average())}% on long runs. Build durability with longer easy runs and late-run steady segments.")
        subtW?.let { w -> val pct = w / p.cp * 100
            bullet(n, if (pct in 86.0..93.0) GOOD else WARN, "SubT reps at ${pct.roundToInt()}% of CP. Sub-threshold usually sits at 88–92%${if (pct > 93) ", so you're running them a bit hot" else if (pct < 86) ", so you could press a little" else ""}.") }
        // Predictions
        powerPredictions(col, p)
    }

    private fun powerPredictions(col: LinearLayout, p: PowerModel.Now) {
        val re = p.re; val kg = p.kg
        val c = card(col)
        label(c, "Race predictions from power")
        if (re == null || kg == null) { text(c, "Needs your weight and a few runs with power to work out running effectiveness.", 14f, DIM, top = 4); return }
        val fm = PowerModel.fmShare(a)
        SubtModel.calibrate(a)
        val subt = SubtModel.currentPace(a)
        val pbs = Prefs.effectivePbs(a)
        row(c, listOf("" to FAINT, "POWER" to FAINT, "@ W" to FAINT, "VDOT" to FAINT, "PB" to FAINT), header = true, weights = listOf(0.9f, 1.1f, 0.8f, 1.1f, 1.1f))
        divider(c)
        val rows = listOf(RaceDistance.K5, RaceDistance.K10, RaceDistance.HALF, RaceDistance.FULL).map { Triple(it.label, it.metres, PowerModel.share(a, it)!!) }
        for ((name, dist, share) in rows) {
            val tp = PowerModel.time(dist, p.cp, share, re, kg)
            val vd = subt?.let { when (name) { "5K" -> SubtModel.fiveK(it); "Half" -> SubtModel.half(it); "Marathon" -> SubtModel.full(it); else -> null } }
            val pb = when (name) { "5K" -> pbs.fiveK; "10K" -> pbs.tenK; "Half" -> pbs.half; else -> null }?.seconds
            row(c, listOf(name to TEXT, t(tp) to FormColors.FITNESS, "${(p.cp * share).roundToInt()}" to DIM, (vd?.let { t(it) } ?: "–") to Charts.SUBT, (pb?.let { t(it) } ?: "–") to GOOD),
                weights = listOf(0.9f, 1.1f, 0.8f, 1.1f, 1.1f))
        }
        info(c, "Power: time = distance ÷ (RE × W/kg at race power). Race power as % of CP: 5K 104, 10K 100, half 94, marathon ${(fm * 100).roundToInt()} (set in Race model). Where power and VDOT disagree, the gap is usually RE or durability.")
    }

    private fun powerTrends(col: LinearLayout, p: PowerModel.Now, s: Snapshot) {
        val today = LocalDate.now(); val start = today.minusDays(89)
        fun pts(f: (RunMetric) -> Double?) = s.runs.mapNotNull { r -> f(r)?.let { v -> date(r.date)?.let { it to v } } }
        val charts = listOf(
            Triple("CP / eFTP (W)", pts { it.cp }, FormColors.FITNESS),
            Triple("W/kg (CP)", pts { r -> r.cp?.let { cp -> p.kg?.let { cp / it } } }, GOOD),
            Triple("Running effectiveness", pts { it.re(p.kg) }, 0xFF5EC8FF.toInt()),
            Triple("Power : HR (W per beat)", pts { r -> r.watts?.let { w -> r.avgHr?.let { w / it } } }, 0xFFFF7A90.toInt()),
            Triple("Average power per run (W)", pts { it.watts }, Charts.SUBT),
        )
        for ((title, data, color) in charts) {
            val c = card(col)
            label(c, title, color)
            if (data.size < 2) { text(c, "Not enough runs with this value yet.", 13f, DIM, top = 4); continue }
            val first = data.take(5).map { it.second }.average(); val last = data.takeLast(5).map { it.second }.average()
            val ch = (last / first - 1) * 100
            text(c, spans(String.format(loc, if (last < 10) "%.2f" else "%.0f", last) to TEXT, "  recent  ·  ${if (ch >= 0) "+" else ""}${fmt1(ch)}% over 90 days" to (if (ch >= 0) GOOD else WARN)), 16f, top = 2)
            image(c, Charts.timeChart(data, start, today, color, chartW(), dp(140), d, TILE, scatter = data.size > 12,
                fmt = { v -> if (v < 10) String.format(loc, "%.2f", v) else v.roundToInt().toString() }), 140)
        }
    }

    private fun powerZones(col: LinearLayout, s: Snapshot) {
        val since = LocalDate.now().minusDays(27).toString()
        val runs = s.runs.filter { it.date >= since && it.zoneSecs.isNotEmpty() }
        val c = card(col)
        label(c, "Time in power zones · last 4 weeks")
        if (runs.isEmpty()) { text(c, "intervals.icu hasn't sent power-zone times for recent runs. Check your power zones are set under Settings → Run.", 14f, DIM, top = 4); return }
        val n = runs.maxOf { it.zoneSecs.size }
        val totals = IntArray(n); runs.forEach { r -> r.zoneSecs.forEachIndexed { i, v -> totals[i] += v } }
        val all = totals.sum().coerceAtLeast(1)
        val colors = listOf(0xFF5EC8FF, 0xFF3DD68C, 0xFFFFC53D, 0xFFFF9F5A, 0xFFFF7A7A, 0xFFC17BFF, 0xFFFF5CA8).map { it.toInt() }
        for (i in 0 until n) {
            val pct = totals[i] * 100.0 / all
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, 0) }
            r.addView(TextView(a).apply { text = "Z${i + 1}"; setTextColor(TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) }, LinearLayout.LayoutParams(dp(34), ViewGroup.LayoutParams.WRAP_CONTENT))
            val bar = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            bar.addView(View(a).apply { setBackgroundColor(colors[i % colors.size]) }, LinearLayout.LayoutParams(0, dp(8), pct.toFloat().coerceAtLeast(0.2f)))
            bar.addView(View(a).apply { setBackgroundColor(0xFF2C3240.toInt()) }, LinearLayout.LayoutParams(0, dp(8), (100 - pct).toFloat().coerceAtLeast(0.2f)))
            r.addView(bar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(TextView(a).apply { text = "  ${pct.roundToInt()}% · ${totals[i] / 60}′"; setTextColor(DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) }, LinearLayout.LayoutParams(dp(96), ViewGroup.LayoutParams.WRAP_CONTENT))
            c.addView(r)
        }
        val low = (totals.getOrElse(0) { 0 } + totals.getOrElse(1) { 0 }) * 100.0 / all
        text(c, "Zones are your intervals.icu power zones. Easy (Z1–Z2) is ${low.roundToInt()}% of your time. " +
            (if (low >= 75) "That's a healthy base for sub-threshold training." else "Most SubT-based plans keep 75–80% easy, so the easy days may be drifting too hard."), 12.5f, if (low >= 75) GOOD else WARN, top = 10)
    }

    private fun powerRace(col: LinearLayout, p: PowerModel.Now) {
        val re = p.re; val kg = p.kg
        val c = card(col)
        label(c, "Sub-3 by power")
        val fmPct = Prefs.fmPct(a)
        chipRow(c, listOf(84, 86, 88, 90).map { "Marathon at $it% CP" }, listOf(84, 86, 88, 90).indexOf(fmPct)) { Prefs.setFmPct(a, listOf(84, 86, 88, 90)[it]); onChange() }
        if (re == null || kg == null) { text(c, "Needs your weight and runs with power.", 14f, DIM, top = 8); return }
        val share = fmPct / 100.0
        val need = PowerModel.cpFor(SubtModel.SUB3, share, re, kg)
        val gap = need - p.cp
        stats3(c, listOf(
            Triple("CP now", "${p.cp.roundToInt()} W" to FormColors.FITNESS, String.format(loc, "%.2f W/kg", p.cp / kg)),
            Triple("Sub-3 needs", "${need.roundToInt()} W" to TEXT, String.format(loc, "%.2f W/kg", need / kg)),
            Triple("Gap", (if (gap <= 0) "✓" else "+${gap.roundToInt()} W") to (if (gap <= 0) GOOD else WARN), "marathon @ ${(need * share).roundToInt()} W"),
        ))
        // ETA from the CP trend, with the weight plan
        val w = weightIn()
        val slope = p.slopePerMonth
        if (gap > 0 && slope != null && slope > 0.1) {
            var m = 0; var hit: Int? = null
            while (m <= 72) {
                val w0 = w.w0
                val kgM = if (w0 != null) SubtModel.weightAt(w0, w.plan.kgPerWeek, m.toDouble(), w.goal) * kg / w0 else kg
                if (p.cp + slope * m >= PowerModel.cpFor(SubtModel.SUB3, share, re, kgM)) { hit = m; break }
                m++
            }
            text(c, spans("At your current CP trend (+${fmt1(slope)} W/month) and weight plan (${w.plan.label.lowercase(loc)}): " to DIM,
                (hit?.let { monthLabel(it) } ?: "beyond 6 years") to GOOD), 15f, top = 8)
        } else if (gap > 0) text(c, "Your CP isn't trending up over the last 90 days, so there's no ETA yet. The levers below show what moves it.", 14f, WARN, top = 8)

        // What each lever is worth on marathon time
        val base = PowerModel.time(42195.0, p.cp, share, re, kg)
        fun diff(x: Double) = (base - x).let { (if (it >= 0) "−" else "+") + t(abs1(it)) }
        val lv = card(col)
        label(lv, "What each lever is worth (marathon time)")
        row(lv, listOf("+5 W CP" to TEXT, diff(PowerModel.time(42195.0, p.cp + 5, share, re, kg)) to GOOD), weights = listOf(1.5f, 1f))
        row(lv, listOf("+1% running effectiveness" to TEXT, diff(PowerModel.time(42195.0, p.cp, share, re * 1.01, kg)) to GOOD), weights = listOf(1.5f, 1f))
        row(lv, listOf("−1 kg body weight" to TEXT, diff(PowerModel.time(42195.0, p.cp, share, re, kg - 1)) to GOOD), weights = listOf(1.5f, 1f))
        row(lv, listOf("+1% durability (race at a higher % of CP)" to TEXT, diff(PowerModel.time(42195.0, p.cp, share + 0.01, re, kg)) to GOOD), weights = listOf(1.5f, 1f))
        text(lv, "Predicted marathon now: ${t(base)} at ${(p.cp * share).roundToInt()} W. Compare it with the Sub-3 forecast (VDOT) on the SubT tab.", 12.5f, FAINT, top = 8)
        weightCard(col, SubtModel.currentPace(a) ?: 4.5, SubtModel.requiredSubt(3, SubtModel.SUB3))
    }
}
