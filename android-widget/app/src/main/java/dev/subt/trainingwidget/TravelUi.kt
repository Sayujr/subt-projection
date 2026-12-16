package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Travel mode and steps on the main screens:
 *  - Today, normal days: the build-in / build-out ticker ("Changes ›"), the 10k steps pill, the walk-from-steps card;
 *  - Today, travel days with Focus on: the focus view (where you are, week load vs floor, long run, SubT, steps vs 20k, run windows);
 *  - Streaks › Steps: weekly-average streaks, this week's pace, and the charts.
 * Every write goes through [TravelWrites] (recorded, with Undo); numbers come from intervals.icu ([LoadImpactUi] for impact lines).
 */
object TravelUi {
    private const val BLUE = 0xFF4EA1FF.toInt()

    /** Top of Today on every day: ticker (build-in / build-out), the steps pill, the walk-from-steps card. Each part is guarded. */
    fun homeTop(a: Activity, col: LinearLayout, onChange: () -> Unit) {
        val ui = GymUi(a)
        // race rules win: the race ticker replaces the travel ticker on days of a race phase
        val ri = runCatching { PhaseStore.raceInfo(a) }.getOrNull()   // read once per draw
        runCatching { if (!PhaseUi.raceTicker(a, ui, col, ri)) ticker(a, ui, col) }.onFailure { DebugLog.error("travel ticker", it) }
        runCatching { PhaseUi.taperCard(a, ui, col, ri) }.onFailure { DebugLog.error("taper card", it) }
        runCatching { PhaseUi.refillCard(a, ui, col, ri) }.onFailure { DebugLog.error("refill card", it) }
        runCatching { stepsPill(a, ui, col) }.onFailure { DebugLog.error("steps pill", it) }
        runCatching { proxyCard(a, ui, col, onChange) }.onFailure { DebugLog.error("walk from steps card", it) }
        runCatching { homeAgainCard(a, ui, col, onChange) }.onFailure { DebugLog.error("home again card", it) }
        runCatching { offerCard(a, ui, col, onChange) }.onFailure { DebugLog.error("itinerary offer card", it) }
        runCatching { homeByLocation(a, onChange) }.onFailure { DebugLog.error("home by location", it) }
    }

    /** "New itinerary found — use it?": an edited "Travel itinerary" note (after the trip was cleared or finished) is only ever offered. */
    private fun offerCard(a: Activity, ui: GymUi, col: LinearLayout, onChange: () -> Unit) {
        val n = TravelStore.offer(a) ?: return
        val stops = Travel.parse(n.text).stops
        if (stops.isEmpty()) return
        val c = ui.card(col)
        ui.label(c, "Travel mode", "Your \"${TravelStore.NOTE_NAME}\" note in intervals.icu changed after the last trip was cleared or finished. It's only used if you say so.")
        ui.text(c, "New itinerary found — use it?", 17f, GymColors.TEXT, bold = true, top = 2)
        val first = stops.minOf { it.from }; val last = stops.maxOf { it.to }
        ui.text(c, "${Gym.dayLabel(first)} – ${Gym.dayLabel(last)} · ${stops.size} stop${if (stops.size == 1) "" else "s"}", 12.5f, GymColors.DIM, top = 2)
        ui.button(c, "Use it", primary = true) {
            TravelStore.acceptOffer(a)
            Thread { runCatching { TravelStore.geocodeMissing(a); TravelStore.syncLocation(a) }; a.runOnUiThread { onChange() } }.start()
        }
        ui.button(c, "Not now") { TravelStore.dismissOffer(a); onChange() }
    }

    @Volatile private var homeCheckAt = 0L

    /**
     * After the trip's last day with "Home again?" unanswered: if approximate location was already allowed, one coarse fix; within 25 km of
     * your home location, you're home (answered for you). Never asks for the permission here (the card asks you instead).
     */
    private fun homeByLocation(a: Activity, onChange: () -> Unit) {
        if (Net.offline || !TravelStore.awaitingHome(a) || !LocPrompt.granted(a)) return
        val now = System.currentTimeMillis()
        if (now - homeCheckAt < 30 * 60_000L) return
        homeCheckAt = now
        val home = RwStore.loadHome(a)
        val hl = home.lat ?: return
        val ho = home.lon ?: return
        LocPrompt.coarseFix(a) { loc ->
            if (loc == null || a.isFinishing) return@coarseFix
            if (LocRules.distanceKm(loc.latitude, loc.longitude, hl, ho) <= LocRules.MOVED_KM) {
                TravelStore.confirmHome(a)
                DebugLog.decision(a, "travel: back near home (approximate location): travel mode ended")
                ui0(a).toast("Welcome home: run windows are back home")
                onChange()
            }
        }
    }

    private fun ui0(a: Activity) = GymUi(a)

    private fun ticker(a: Activity, ui: GymUi, col: LinearLayout) {
        val info = TravelStore.phase(a)
        val t = TravelPhases.ticker(info) ?: return
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(4), ui.dp(2), ui.dp(4), ui.dp(8)) }
        r.addView(TextView(a).apply { text = t; textSize = 13f; setTextColor(GymColors.DIM) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(a).apply {
            text = "Changes ›"; textSize = 13f; setTextColor(GymColors.LINK); setPadding(ui.dp(8), ui.dp(4), 0, ui.dp(4))
            setOnClickListener { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_CHANGES)) }
        })
        col.addView(r)
    }

    /** One small pill: "👟 10k · N wk" (blue on pace, amber at risk, red ended). Tap: Streaks › Steps. */
    private fun stepsPill(a: Activity, ui: GymUi, col: LinearLayout) {
        val v = StepsStore.view(a) ?: return
        val n = v.weekStreaks[Steps.PILL_LINE]?.current ?: 0
        val color = when (v.pill) { Steps.Pill.ON_PACE -> BLUE; Steps.Pill.AT_RISK -> GymColors.WARN; Steps.Pill.ENDED -> GymColors.BAD }
        val p = TextView(a).apply {
            text = Steps.pillText(v.pill, n); textSize = 12.5f; setTextColor(color)
            background = GradientDrawable().apply { cornerRadius = ui.dp(14).toFloat(); setStroke(ui.dp(1), (color and 0x00FFFFFF) or 0x80000000.toInt()); setColor((color and 0x00FFFFFF) or 0x1A000000) }
            setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4))
            contentDescription = "Steps streak"
            setOnClickListener { a.startActivity(android.content.Intent(a, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "STREAKS").putExtra(MainActivity.EXTRA_SCROLL, MainActivity.SCROLL_STEPS)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
        }
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(ui.dp(2), 0, 0, ui.dp(8)) }
        r.addView(p)
        col.addView(r)
    }

    /** Walk from steps: "Added: walk 48m · load 7 · Undo" once added; otherwise (when steps imply 20+ unlogged minutes) "Tap to add". */
    fun proxyCard(a: Activity, ui: GymUi, col: LinearLayout, onChange: () -> Unit) {
        val today = LocalDate.now()
        val rec = TravelWrites.proxyRec(a, today)
        if (rec != null) {
            if (rec.undone) return
            val min = (rec.after?.optInt("moving_time") ?: 0) / 60
            val load = rec.after?.optInt("icu_training_load") ?: ProxyWalk.load(min)
            val c = ui.card(col)
            c.background = GradientDrawable().apply { cornerRadius = ui.dp(14).toFloat(); setColor(0xFF15241C.toInt()); setStroke(ui.dp(1), GymColors.GOOD) }
            ui.label(c, "Walk from steps", "Your steps showed walking that intervals.icu didn't have, so it was added as a Walk (manual activity). " +
                "Minutes = (steps − 3,000 − the steps of logged runs and walks) ÷ 110, rounded down; load = minutes × 6 ÷ 40, rounded down (intervals.icu's 40m Walk is 6).")
            ui.text(c, "Added: walk ${Fmt.dur(min)} · load $load", 16f, GymColors.TEXT, bold = true, top = 4)
            ui.button(c, "Undo") {
                Thread {
                    val r = runCatching { TravelWrites.undoProxy(a, rec); "Walk removed from intervals.icu" }.getOrElse { "Couldn't undo: ${it.message ?: it.javaClass.simpleName}" }
                    a.runOnUiThread { ui.toast(r); Refresh.now(a.applicationContext, replace = true); onChange() }
                }.start()
            }
            return
        }
        val m = TravelWrites.proposal(a, today) ?: return
        val load = ProxyWalk.load(m)
        val travel = TravelStore.isTravelDay(a, today)
        val c = ui.card(col)
        ui.label(c, "Walk from steps", "Steps beyond 3,000 everyday steps and your logged runs and walks, at 110 a minute, rounded down. Load as intervals.icu's walk (40m = 6).")
        ui.text(c, "Walk ${Fmt.dur(m)} · load $load not logged", 15f, GymColors.TEXT, top = 4)
        ui.text(c, if (travel) "Travel mode adds it on its own after 21:00 (with Undo), or tap to add now." else "Tap to add it to intervals.icu (Undo any time).", 12.5f, GymColors.DIM, top = 2)
        c.setOnClickListener { confirmProxy(a, m, onChange) }
    }

    private fun confirmProxy(a: Activity, m: Int, onChange: () -> Unit) {
        val today = LocalDate.now()
        val load = ProxyWalk.load(m)
        AlertDialog.Builder(a).setTitle("Add walk ${Fmt.dur(m)}?")
            .setMessage(LoadImpactUi.message(a, "Adds a Walk of ${Fmt.dur(m)} (load $load) to today in intervals.icu, from your steps. Undo removes it.",
                LoadImpact.add(today, load.toDouble(), "Walk", approx = true)))
            .setPositiveButton("Add") { _, _ ->
                Thread {
                    runCatching { TravelWrites.addProxyWalk(a, today, m, auto = false) }
                        .onSuccess { rec ->
                            val got = (rec.after?.optInt("moving_time") ?: (m * 60)) / 60
                            SessionFlow.done(a, "Added: walk ${Fmt.dur(got)} · load ${ProxyWalk.load(got)}", { TravelWrites.undoProxy(a, rec); "Walk removed from intervals.icu" }, onChange)
                        }
                        .onFailure { SessionFlow.fail(a, it) }
                }.start()
            }.setNegativeButton("Not now", null).show()
    }

    private fun homeAgainCard(a: Activity, ui: GymUi, col: LinearLayout, onChange: () -> Unit) {
        if (!TravelStore.askHome(a)) return
        val t = TravelStore.trip(a) ?: return
        val today = LocalDate.now()
        val c = ui.card(col)
        val past = today.isAfter(t.end)
        // from the day after the last stop: a banner that stands out until answered
        if (past) c.background = GradientDrawable().apply { cornerRadius = ui.dp(14).toFloat(); setColor(0xFF2A2312.toInt()); setStroke(ui.dp(1), GymColors.WARN) }
        ui.label(c, "Travel mode")
        ui.text(c, "Home again?", 17f, GymColors.TEXT, bold = true, top = 2)
        val ended = TravelStore.autoEnded(a, today)
        ui.text(c, when {
            ended -> "Your trip ended ${Gym.dayLabel(t.end)}, so travel mode stopped counting travel days (streaks count as usual again). Run windows still follow the last stop until you say you're home."
            past -> "The trip's last day was ${Gym.dayLabel(t.end)}. Yes: run windows go back home and build-out starts. Travel mode ends on its own on ${Gym.dayLabel(t.end.plusDays(TravelPhases.AUTO_END_DAYS + 1))}."
            else -> "Travel mode stays on until you say so. Yes: run windows go back home and build-out starts today."
        }, 12.5f, if (past) GymColors.TEXT else GymColors.DIM, top = 2)
        if (PlanWidgets.ids(a).any { it.first.travel }) ui.text(c, "Travel widgets on your home screen: trip over? Long-press each one to remove it.", 12f, GymColors.DIM, top = 4)
        ui.button(c, "Yes, I'm home", primary = true) { TravelStore.confirmHome(a); onChange() }
    }

    // ---------------------------------------------------------------- focus view (travel days)

    /** Whether Today shows the focus view instead of the normal cards. */
    fun focusActive(ctx: Context) = runCatching { TravelStore.focusOn(ctx) }.getOrDefault(false)

    /** On travel days with Focus off: one line back to it. */
    fun travelBar(a: Activity, col: LinearLayout, onChange: () -> Unit) {
        if (!runCatching { TravelStore.isTravelDay(a) }.getOrDefault(false) || focusActive(a)) return
        val ui = GymUi(a)
        val stop = TravelStore.trip(a)?.stopOn(LocalDate.now())
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(4), ui.dp(2), ui.dp(4), ui.dp(8)) }
        r.addView(TextView(a).apply { text = "✈ Travel" + (stop?.let { " · ${it.city}" } ?: "") + " · Focus off until 06:00"; textSize = 13f; setTextColor(GymColors.DIM) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(a).apply { text = "Focus ›"; textSize = 13f; setTextColor(GymColors.LINK); setPadding(ui.dp(8), ui.dp(4), 0, ui.dp(4)); setOnClickListener { TravelStore.setFocus(a, true); onChange() } })
        col.addView(r)
    }

    fun focus(a: Activity, col: LinearLayout, wDp: Int, onChange: () -> Unit) {
        val ui = GymUi(a)
        val today = LocalDate.now()
        val trip = TravelStore.trip(a) ?: return
        val info = TravelStore.phase(a, today)
        val stop = trip.stopOn(today)

        // header: stop · zone · day N of M, Focus toggle
        val h = ui.card(col)
        val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(a).apply { text = "✈ TRAVEL · DAY ${info.day} OF ${info.length}"; letterSpacing = 0.08f; textSize = 11f; setTextColor(GymColors.DIM) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(ui.chip("Focus ✓", true) { TravelStore.setFocus(a, false); ui.toast("Focus off until 06:00 tomorrow"); onChange() })
        h.addView(top)
        ui.text(h, "${stop?.kind?.icon ?: "📍"} ${stop?.city ?: "On the road"}", 19f, GymColors.TEXT, bold = true, top = 4)
        val sub = listOfNotNull(TravelStore.zoneLabel(stop), stop?.kind?.label, stop?.let { s -> "until ${s.to.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)} ${s.to.dayOfMonth}" },
            stop?.takeIf { !it.located }?.let { "place not found: run windows stay at home" })
        ui.text(h, sub.joinToString(" · "), 12.5f, GymColors.DIM, top = 2)
        h.setOnClickListener { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_TRIP)) }
        val hasWidget = runCatching { PlanWidgets.ids(a).any { it.first.travel } }.getOrDefault(false)
        if (!hasWidget) addWidgetButton(a, col, primary = true)   // up top until one is on the home screen

        runCatching { todayRow(a, ui, col, onChange) }.onFailure { DebugLog.error("travel focus: today row", it) }
        runCatching { proxyCard(a, ui, col, onChange) }
        runCatching { homeAgainCard(a, ui, col, onChange) }
        // where to run: shade tip, three picks near the stay, and a move day's before / after options
        runCatching { RouteUi.shadeTipCard(a, col) }.onFailure { DebugLog.error("travel focus: shade tip", it) }
        runCatching { RouteUi.nearYouCard(a, col, onChange) }.onFailure { DebugLog.error("travel focus: where to run", it) }
        runCatching { RouteUi.moveDayCard(a, col, onChange) }.onFailure { DebugLog.error("travel focus: move day", it) }

        val s = Prefs.snapshot(a)
        val c = s?.let { runCatching { TravelWrites.ctx(a, it, today) }.getOrNull() }
        if (c != null) {
            // week load: so far vs floor (half the plan) vs normal, and where it lands
            val wk = ui.card(col)
            ui.label(wk, "This week's load", "Floor: half of this week's normal planned load (from before travel changed it), enough to hold Fitness while away. Normal: that full plan. Projection: done so far plus what's still planned this week. Loads from intervals.icu.")
            val lands = TravelPlan.weekLands(c, TravelWrites.savedPlan(a).filter { !it.date.isBefore(today) })
            ui.text(wk, TravelPlan.whereText(c), 15f, GymColors.TEXT, top = 4)
            ui.addView(wk, LoadBar(a, c.weekDone, lands, c.floor, c.normalOf(c.thisMonday)), ui.dp(30), 6)
            val col2 = if (lands >= c.floor) GymColors.GOOD else GymColors.WARN
            ui.text(wk, "Projected ${lands.toInt()}" + if (lands >= c.floor) " · above the floor ✓" else " · ${(c.floor - lands).roundToInt()} under the floor", 13f, col2, top = 4)

            // long run
            val lr = ui.card(col)
            ui.label(lr, "Long run", "While travelling, a run of 90 min or more every 5–7 days keeps the base. Easy, capped at 2h20.")
            val since = c.daysSinceLong
            if (since == null || since >= 5) {
                ui.text(lr, if (since == null) "No run of 90 min+ lately" else "No run of 90 min+ in $since days", 15f, GymColors.WARN, top = 4)
                ui.text(lr, "Fit an easy 1h30 (at most 2h20) into a free part of a day.", 12.5f, GymColors.DIM, top = 2)
                ui.button(lr, "Plan it ›") { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_PLAN)) }
            } else ui.text(lr, "Last one $since day${if (since == 1) "" else "s"} ago ✓", 15f, GymColors.GOOD, top = 4)

            // SubT minutes
            val st = ui.card(col)
            ui.label(st, "SubT minutes")
            val subtCol = if (c.subtPlanned == 0 || c.subtDone >= c.subtPlanned) GymColors.GOOD else GymColors.TEXT
            ui.text(st, "${c.subtDone} of ${c.subtPlanned} min this week", 15f, subtCol, top = 4)
        }

        // steps vs 20k
        StepsStore.view(a)?.let { v ->
            val sc = ui.card(col)
            ui.label(sc, "Steps · travel target 20k")
            val t = v.steps[today] ?: 0
            ui.text(sc, "Today ${Steps.fmt(t)} of 20,000", 15f, if (t >= Steps.TRAVEL_LINE) GymColors.GOOD else GymColors.TEXT, top = 4)
            ui.addView(sc, ProgressView(a, t / Steps.TRAVEL_LINE.toDouble(), if (t >= Steps.TRAVEL_LINE) GymColors.GOOD else BLUE), ui.dp(8), 6)
            val avg = v.pace.avg.toInt()
            ui.text(sc, "Week average ${Steps.fmt(avg)} of 20,000", 13f, GymColors.DIM, top = 8)
            ui.addView(sc, ProgressView(a, avg / Steps.TRAVEL_LINE.toDouble(), if (avg >= Steps.TRAVEL_LINE) GymColors.GOOD else BLUE), ui.dp(8), 6)
        }

        // today's saved plan
        TravelWrites.savedPlan(a).firstOrNull { it.date == today }?.takeIf { it.picks.isNotEmpty() || it.walkMin > 0 }?.let { d ->
            val pc = ui.card(col)
            ui.label(pc, "Today's plan")
            for (sec in TravelPlan.Sec.entries) {
                val sl = d.slots[sec] ?: continue
                val what = sl.pick?.title ?: if (sl.use == TravelPlan.Use.WALK) "${if (sl.hike) "Hike" else "Walk"} ${Fmt.dur(sl.walkMin)}" else continue
                ui.row(pc, "${sec.label} ${sec.range}", what, GymColors.TEXT)
            }
        }

        // run windows at the stop, with the travel limits
        runCatching { AppScreens(a, wDp, onChange).runWindowCard(col) }
        ui.text(col, "🏃 outside 05–23 while travelling · 🏋 treadmill: any time", 12.5f, GymColors.DIM).apply { setPadding(ui.dp(4), 0, 0, ui.dp(10)) }

        ui.button(col, "Plan ahead ›", primary = true) { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_PLAN)) }
        ui.button(col, "📍 Where to run ›") { RouteUi.open(a) }
        ui.button(col, "Trip & changes") { a.startActivity(TravelActivity.intent(a, TravelActivity.MODE_TRIP)) }
        if (hasWidget) addWidgetButton(a, col, primary = false)
    }

    /**
     * "＋ Add travel widget": pick E (focus), G (small) or H (steps & floor) and the launcher pins it (Android's own "Add" dialog); launchers
     * that can't pin get short instructions. Apps can't remove widgets: after the trip they read "Trip over — long-press to remove".
     */
    fun addWidgetButton(a: Activity, col: LinearLayout, primary: Boolean = true) {
        val ui = GymUi(a)
        ui.button(col, "＋ Add travel widget", primary = primary) {
            val kinds = listOf(
                PlanWidgets.Kind.TRAVEL_FOCUS to "E · Travel focus (4×3): run, window, load, steps, Map / Heatmap / Plan",
                PlanWidgets.Kind.TRAVEL_SMALL to "G · Small travel (2×2): stop, next run, steps, floor",
                PlanWidgets.Kind.STEPS_FLOOR to "H · Steps & floor (2×2): steps ring and week load",
            )
            AlertDialog.Builder(a).setTitle("Add a travel widget")
                .setItems(kinds.map { it.second }.toTypedArray()) { _, i -> pinWidget(a, kinds[i].first) }
                .setNegativeButton("Cancel", null).show()
        }
    }

    private fun pinWidget(a: Activity, kind: PlanWidgets.Kind) {
        val mgr = android.appwidget.AppWidgetManager.getInstance(a)
        val ok = runCatching { mgr.isRequestPinAppWidgetSupported && mgr.requestPinAppWidget(android.content.ComponentName(a, kind.cls), null, null) }.getOrDefault(false)
        if (!ok) AlertDialog.Builder(a).setTitle("Add it from the home screen")
            .setMessage("Long-press an empty spot on your home screen › Widgets › Training Today, then drag \"${kind.label()}\" onto the screen. After the trip, long-press it to remove it.")
            .setPositiveButton("OK", null).show()
    }

    private fun PlanWidgets.Kind.label() = when (this) {
        PlanWidgets.Kind.TRAVEL_FOCUS -> "E · Travel focus"
        PlanWidgets.Kind.TRAVEL_SMALL -> "G · Small travel"
        PlanWidgets.Kind.STEPS_FLOOR -> "H · Steps & floor"
        else -> name
    }

    /**
     * Focus view, top: today's planned run(s) and gym from intervals.icu (the same sessions Today shows), done or not. Tap: the workout's
     * detail when done (gym sessions open the gym day), the session's details when planned.
     */
    private fun todayRow(a: Activity, ui: GymUi, col: LinearLayout, onChange: () -> Unit) {
        val todays = Prefs.snapshot(a)?.workouts.orEmpty()
        val shown = todays.filter { it.type.contains("Run", true) || GymPlan.isGym(it) || it.type.contains("Ride", true) }.ifEmpty { todays }
        val c = ui.card(col)
        val stop = runCatching { TravelStore.activeStop(a) }.getOrNull()
        val home = if (stop?.located == true) null else runCatching { RwStore.load(a) }.getOrNull()
        val la = stop?.lat ?: home?.lat; val lo = stop?.lon ?: home?.lon
        if (la != null && lo != null && PlanHistory.isOn(a, "w_heat")) {
            // Strava's running heatmap at the stop (opens in the browser; the stop's place is approximate)
            ui.label(c, "Today", right = "Heatmap ›", rightColor = GymColors.LINK)
            c.getChildAt(c.childCount - 1).setOnClickListener { runCatching { a.startActivity(WidgetRenderer.browserIntent(a, PlanCalc.heatmapUrl(la, lo))) } }
        } else ui.label(c, "Today")
        if (shown.isEmpty()) { ui.text(c, "Nothing planned today", 14f, GymColors.DIM, top = 4); return }
        for (w in shown) {
            val done = w.status == WorkoutStatus.DONE
            val icon = if (GymPlan.isGym(w)) "🏋" else "🏃"
            ui.row(c, "$icon ${w.name}", (if (done) "✓ done" else "to do") + (if (w.activityId != null || DayRemove.removable(w)) "  ›" else ""),
                if (done) GymColors.GOOD else GymColors.DIM, WidgetRenderer.meta(w).takeIf { it.isNotBlank() })
            val r = c.getChildAt(c.childCount - 1)
            if (w.activityId != null) r.setOnClickListener { GymRoute.open(a, w) }
            else if (DayRemove.removable(w)) r.setOnClickListener { SessionSheet.show(a, w) { onChange() } }
        }
        // "Where:" the top route near the stay for today's run
        if (shown.any { it.type.contains("Run", true) && it.status != WorkoutStatus.DONE })
            runCatching { RouteUi.whereLine(a, c, onChange) }.onFailure { DebugLog.error("travel focus: where line", it) }
    }

    // ---------------------------------------------------------------- small views

    private fun paint(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

    /** Week load bar: done (solid), projected (light), floor and normal ticks. */
    class LoadBar(ctx: Context, private val done: Double, private val lands: Double, private val floor: Double, private val normal: Double) : View(ctx) {
        private val d = resources.displayMetrics.density
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val max = maxOf(normal, lands, done, 1.0) * 1.08
            fun x(v: Double) = (v / max).coerceIn(0.0, 1.0).toFloat() * w
            val ty = 6 * d; val th = 10 * d
            c.drawRoundRect(RectF(0f, ty, w, ty + th), th / 2, th / 2, paint(GymColors.TRACK))
            c.drawRoundRect(RectF(0f, ty, x(lands), ty + th), th / 2, th / 2, paint(0x664EA1FF))
            c.drawRoundRect(RectF(0f, ty, x(done), ty + th), th / 2, th / 2, paint(BLUE))
            val tick = paint(GymColors.TEXT).apply { strokeWidth = 2 * d }
            c.drawLine(x(floor), ty - 4 * d, x(floor), ty + th + 4 * d, tick)
            c.drawLine(x(normal), ty - 4 * d, x(normal), ty + th + 4 * d, paint(GymColors.DIM).apply { strokeWidth = 2 * d })
            val lab = paint(GymColors.FAINT).apply { textSize = 10 * d; textAlign = Paint.Align.CENTER }
            c.drawText("floor", x(floor).coerceIn(14 * d, w - 14 * d), ty + th + 14 * d, lab)
            if (x(normal) - x(floor) > 40 * d) c.drawText("normal", x(normal).coerceIn(18 * d, w - 18 * d), ty + th + 14 * d, lab)
        }
    }

    class ProgressView(ctx: Context, private val frac: Double, private val color: Int) : View(ctx) {
        override fun onDraw(c: Canvas) {
            val h = height.toFloat(); val w = width.toFloat()
            c.drawRoundRect(RectF(0f, 0f, w, h), h / 2, h / 2, paint(GymColors.TRACK))
            c.drawRoundRect(RectF(0f, 0f, (frac.coerceIn(0.0, 1.0) * w).toFloat().coerceAtLeast(h), h), h / 2, h / 2, paint(color))
        }
    }
}

/** Streaks › Steps: weekly-average streaks (primary), this week's pace, the charts, day streaks. */
object StepsUi {
    private const val BLUE = 0xFF4EA1FF.toInt()
    private val LINE_COLORS = mapOf(5000 to GymColors.DIM, 10000 to BLUE, 20000 to GymColors.GOOD)

    fun section(a: Activity, col: LinearLayout, wDp: Int, onSync: (() -> Unit)? = null) {
        val ui = GymUi(a)
        val v = StepsStore.view(a)
        if (v == null) {
            val c = ui.card(col)
            ui.label(c, "Steps")
            ui.text(c, "No step counts yet. They come from intervals.icu's wellness (steps), synced from your watch or phone; they load on the next refresh.", 13f, GymColors.DIM, top = 4)
            if (onSync != null) ui.button(c, "Load now") { onSync() }
            return
        }
        val today = v.today

        // this week: average so far and per-day needed for each line
        val wk = ui.card(col)
        ui.label(wk, "Steps · this week", "Weekly streaks count Monday–Sunday weeks whose average (over the days with a count) is at or above the line. This week counts once it's complete; until then it's on pace or at risk, judged on the days already done (today from 21:00, or once it passes the line).")
        ui.text(wk, "Average ${Steps.fmt(v.pace.avg.toInt())} · ${v.pace.days} day${if (v.pace.days == 1) "" else "s"} · ${Steps.fmt(v.pace.total)} total", 15f, GymColors.TEXT, top = 4)
        for (line in Steps.LINES) {
            val need = v.pace.need[line] ?: 0
            val ok = v.pace.daysFor(line) > 0 && v.pace.avgFor(line) >= line
            val right = when {
                v.pace.daysLeft == 0 -> if (ok) "made it ✓" else "missed"
                need == 0 -> "made it ✓"
                else -> "${Steps.fmt(need)}/day needed"
            }
            ui.row(wk, "${Steps.k(line)} line", right, if (ok || need == 0) GymColors.GOOD else if (need > line * 1.5) GymColors.BAD else GymColors.DIM)
        }

        // three weekly tiles, 10k emphasised
        val tiles = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        for (line in Steps.LINES) {
            val st = v.weekStreaks[line] ?: Steps.Streak(0, 0)
            val big = line == Steps.PILL_LINE
            val t = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(ui.dp(8), ui.dp(10), ui.dp(8), ui.dp(10))
                if (big) background = GradientDrawable().apply { cornerRadius = ui.dp(14).toFloat(); setColor(0xFF1A2232.toInt()); setStroke(ui.dp(1), BLUE) }
                else setBackgroundResource(R.drawable.tile_bg)
            }
            t.addView(TextView(a).apply { text = "${Steps.k(line)} WEEKS"; textSize = 10.5f; letterSpacing = 0.08f; setTextColor(GymColors.DIM); gravity = Gravity.CENTER })
            t.addView(TextView(a).apply { text = "${st.current}"; textSize = if (big) 26f else 20f; setTextColor(LINE_COLORS[line] ?: GymColors.TEXT); gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) })
            t.addView(TextView(a).apply { text = "best ${st.best}"; textSize = 11f; setTextColor(GymColors.FAINT); gravity = Gravity.CENTER })
            tiles.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, if (big) 1.25f else 1f).apply { marginEnd = ui.dp(6) })
        }
        col.addView(tiles, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(10) })

        // 12-week weekly-average bars with the 5k / 10k / 20k lines
        val wc = ui.card(col)
        ui.label(wc, "Weekly average · 12 weeks")
        val last12 = v.weeks.takeLast(12)
        ui.addView(wc, BarsView(a, last12.map { it.avg }, last12.map { "${it.monday.dayOfMonth}/${it.monday.monthValue}" },
            last12.map { w -> colorFor(w.avg, !w.complete) }, Steps.LINES.map { it.toDouble() }), ui.dp(150), 6)

        // day streaks
        val dc = ui.card(col)
        ui.label(dc, "Day streaks", "Days in a row at or above each line (today counts once it's there).")
        ui.chipRow(dc, Steps.LINES.map { line ->
            val st = v.dayStreaks[line] ?: Steps.Streak(0, 0)
            ui.chip("${Steps.k(line)} · ${st.current} d (best ${st.best})", line == Steps.PILL_LINE) {}
        })

        // last 14 days
        val fc = ui.card(col)
        ui.label(fc, "Last 14 days")
        val days = (13 downTo 0).map { today.minusDays(it.toLong()) }
        ui.addView(fc, BarsView(a, days.map { (v.steps[it] ?: 0).toDouble() }, days.map { it.dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.US) },
            days.map { colorFor((v.steps[it] ?: 0).toDouble(), it == today) }, Steps.LINES.map { it.toDouble() }), ui.dp(130), 6)

        // monthly daily averages
        val months = v.steps.entries.groupBy { it.key.toString().take(7) }.map { (k, l) -> k to l.sumOf { it.value }.toDouble() / l.size }.sortedBy { it.first }.takeLast(12)
        if (months.size >= 2) {
            val mc = ui.card(col)
            ui.label(mc, "Monthly · average a day")
            ui.addView(mc, BarsView(a, months.map { it.second }, months.map { m -> runCatching { java.time.Month.of(m.first.takeLast(2).toInt()).getDisplayName(TextStyle.NARROW, Locale.US) }.getOrDefault("") },
                months.map { colorFor(it.second, it.first == today.toString().take(7)) }, Steps.LINES.map { it.toDouble() }), ui.dp(120), 6)
        }

        // 10-week heat grid
        val hc = ui.card(col)
        ui.label(hc, "10 weeks", "Each square is a day: grey under 5k, dim blue 5k+, blue 10k+, green 20k+.")
        ui.addView(hc, HeatGrid(a, v.steps, today, 10), ui.dp(7 * 18 + 4), 6)
    }

    private fun colorFor(n: Double, current: Boolean): Int {
        val c = when {
            n >= 20000 -> GymColors.GOOD
            n >= 10000 -> BLUE
            n >= 5000 -> 0xFF35557A.toInt()
            else -> 0xFF3A4152.toInt()
        }
        return if (current) (c and 0x00FFFFFF) or 0xB0000000.toInt() else c
    }

    /** Bars with dashed reference lines (5k / 10k / 20k), a label under each bar. */
    class BarsView(ctx: Context, private val values: List<Double>, private val labels: List<String>, private val colors: List<Int>, private val lines: List<Double>) : View(ctx) {
        private val d = resources.displayMetrics.density
        override fun onDraw(c: Canvas) {
            if (values.isEmpty()) return
            val w = width.toFloat(); val h = height.toFloat()
            val left = 26 * d; val bottom = h - 14 * d; val top = 6 * d
            val max = maxOf(values.maxOrNull() ?: 0.0, lines.maxOrNull() ?: 0.0) * 1.05
            fun y(v: Double) = bottom - (v / max).toFloat() * (bottom - top)
            val slot = (w - left) / values.size
            val lab = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.FAINT; textSize = 9.5f * d; textAlign = Paint.Align.CENTER }
            for ((i, v) in values.withIndex()) {
                val x0 = left + i * slot + slot * 0.18f; val x1 = left + (i + 1) * slot - slot * 0.18f
                if (v > 0) c.drawRoundRect(RectF(x0, y(v), x1, bottom), 3 * d, 3 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.getOrElse(i) { GymColors.DIM } })
                if (values.size <= 14 || i % 2 == values.size % 2) c.drawText(labels.getOrElse(i) { "" }, (x0 + x1) / 2, h - 2 * d, lab)
            }
            val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * d; pathEffect = DashPathEffect(floatArrayOf(5 * d, 4 * d), 0f) }
            val tl = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9.5f * d; textAlign = Paint.Align.LEFT }
            for (l in lines) {
                val col = LINE_COLORS[l.toInt()] ?: GymColors.DIM
                dash.color = col; tl.color = col
                c.drawLine(left, y(l), w, y(l), dash)
                c.drawText(Steps.k(l.toInt()), 0f, y(l) + 3.5f * d, tl)
            }
        }
    }

    /** Monday-first columns of days for the last [weeks] weeks, coloured by the line each day passed. */
    class HeatGrid(ctx: Context, private val steps: Map<LocalDate, Int>, private val today: LocalDate, private val weeks: Int) : View(ctx) {
        private val d = resources.displayMetrics.density
        override fun onDraw(c: Canvas) {
            val start = Steps.monday(today).minusWeeks((weeks - 1).toLong())
            val left = 18 * d
            val cell = minOf((width - left) / weeks, 18 * d); val gap = 3 * d
            val lab = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.FAINT; textSize = 9 * d }
            listOf("M", "", "W", "", "F", "", "S").forEachIndexed { r, t -> if (t.isNotEmpty()) c.drawText(t, 0f, r * cell + cell * 0.7f, lab) }
            for (wk in 0 until weeks) for (r in 0 until 7) {
                val day = start.plusDays((wk * 7 + r).toLong())
                if (day.isAfter(today)) continue
                val n = steps[day]
                val color = when (Steps.level(n)) { 20000 -> GymColors.GOOD; 10000 -> BLUE; 5000 -> 0xFF35557A.toInt(); else -> if (n == null) 0xFF1E2330.toInt() else 0xFF3A4152.toInt() }
                val x = left + wk * cell; val y = r * cell
                c.drawRoundRect(RectF(x, y, x + cell - gap, y + cell - gap), 3 * d, 3 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
            }
        }
    }
}
