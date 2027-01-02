package dev.subt.trainingwidget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Account setup (intervals.icu athlete ID + API key) and, when opened for a specific widget
 * (adding it, or long-press → Settings), that widget's graph style and time period.
 */
class SetupActivity : Activity() {

    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private val styleIds = mutableMapOf<Int, GraphStyle>()
    private val periodIds = mutableMapOf<Int, Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)

        widgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // If the user backs out while adding a widget, the widget isn't placed.
        setResult(RESULT_CANCELED, resultIntent())

        val athlete = findViewById<EditText>(R.id.athlete_id)
        val key = findViewById<EditText>(R.id.api_key)
        val status = findViewById<TextView>(R.id.status)
        val save = findViewById<Button>(R.id.save)
        val styleGroup = findViewById<RadioGroup>(R.id.style_group)
        val periodGroup = findViewById<RadioGroup>(R.id.period_group)

        buildNotifyRows()
        // Your numbers: show entered values, with the automatic value as the hint
        fun tm(sec: Double) = SubtModel.time(sec)
        val autoPb = Prefs.pbs(this)
        val autoKg = Prefs.snapshot(this)?.weight
        val autoCp = Prefs.snapshot(this)?.runFtp
        val autoSubt = Prefs.subt(this)?.months?.lastOrNull { !it.outlier }?.pace
        val todayIcu = Prefs.snapshot(this)?.days?.lastOrNull()?.takeIf { it.date == java.time.LocalDate.now().toString() }
        val fields = listOf(
            Triple(R.id.num_weight, Prefs.weightOverride(this)?.let { String.format(java.util.Locale.US, "%.1f", it) }, autoKg?.let { "auto: %.1f (intervals.icu)".format(it) }),
            Triple(R.id.num_cp, Prefs.cpOverride(this)?.let { it.roundToInt().toString() }, autoCp?.let { "auto: ${it.roundToInt()} W (intervals.icu FTP)" }),
            Triple(R.id.num_rhr, Prefs.rhrOverride(this)?.let { it.roundToInt().toString() }, todayIcu?.rhr?.let { "auto: ${it.roundToInt()} (intervals.icu today)" }),
            Triple(R.id.num_hrv, Prefs.hrvOverride(this)?.let { it.roundToInt().toString() }, todayIcu?.hrv?.let { "auto: ${it.roundToInt()} ms (intervals.icu today)" }),
            Triple(R.id.num_subt, Prefs.subtOverride(this)?.let { Charts.paceText(it) }, autoSubt?.let { "auto: ${Charts.paceText(it)} (latest monthly median)" }),
            Triple(R.id.num_pb5, Prefs.manualPb(this, "5k")?.let { tm(it) }, autoPb?.fiveK?.let { "auto: ${tm(it.seconds)}" }),
            Triple(R.id.num_pb10, Prefs.manualPb(this, "10k")?.let { tm(it) }, autoPb?.tenK?.let { "auto: ${tm(it.seconds)}" }),
            Triple(R.id.num_pbhm, Prefs.manualPb(this, "hm")?.let { tm(it) }, autoPb?.half?.let { "auto: ${tm(it.seconds)}" }),
        )
        for ((id, v, hint) in fields) findViewById<EditText>(id).apply { setText(v ?: ""); this.hint = hint ?: "auto" }
        Deviations.compute(this).takeIf { it.isNotEmpty() }?.let { dev ->
            findViewById<TextView>(R.id.num_deviations).apply {
                visibility = View.VISIBLE
                text = "Differs from intervals.icu (the app uses yours):\n" + dev.joinToString("\n") { "• $it" }
            }
        }

        buildSyncButtons()
        val stored = Prefs.credentials(this)
        stored?.let {
            athlete.setText(if (it.athleteId == "0") "" else it.athleteId)
            key.setText(it.apiKey)
        }

        // Per-widget options (not for the workouts-only widget, which has no graphs)
        val provider = if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            AppWidgetManager.getInstance(this).getAppWidgetInfo(widgetId)?.provider?.className
        } else null
        val graphWidgets = setOf(
            TrainingWidgetProvider::class.java.name, TrendWidgetProvider::class.java.name, CompactWidgetProvider::class.java.name,
        )
        val showStyle = provider in graphWidgets
        val showPeriod = showStyle || provider == RecoveryWidgetProvider::class.java.name
        val hasGraphs = showPeriod
        if (hasGraphs) {
            findViewById<View>(R.id.widget_section).visibility = View.VISIBLE
            findViewById<View>(R.id.widget_hint).visibility = View.GONE
            if (!showStyle) {
                findViewById<View>(R.id.style_label).visibility = View.GONE
                styleGroup.visibility = View.GONE
            }
            val styles = listOf(
                GraphStyle.AUTO to "Automatic (default): ${WidgetRenderer.autoStyleDescription(provider)}",
                GraphStyle.THREE to "Three separate graphs",
                GraphStyle.TWO to "Fitness + Fatigue together, Form separate",
                GraphStyle.ONE to "All three in one chart",
            )
            val current = Prefs.style(this, widgetId)
            for ((style, label) in styles) {
                val rb = radio(label)
                styleGroup.addView(rb)
                styleIds[rb.id] = style
                if (style == current) styleGroup.check(rb.id)
            }
            val currentPeriod = Prefs.period(this, widgetId)
            for (days in Periods.ALL) {
                val rb = radio(Periods.label(days) + if (days == Periods.DEFAULT) " (default)" else "")
                periodGroup.addView(rb)
                periodIds[rb.id] = days
                if (days == currentPeriod) periodGroup.check(rb.id)
            }
        } else if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            findViewById<View>(R.id.widget_hint).visibility = View.GONE
        }

        organiseSections(hasGraphs)
        for (id in listOf(R.id.info_account, R.id.info_numbers, R.id.info_send, R.id.widget_hint)) findViewById<TextView>(id)?.let { collapseNote(it) }

        save.setOnClickListener {
            saveNumbers()
            val apiKey = key.text.toString().trim()
            var ath = athlete.text.toString().trim()
            if (ath.isNotEmpty() && ath.all { it.isDigit() }) ath = "i$ath"
            if (apiKey.isEmpty()) {
                status.text = "Paste your API key first."
                return@setOnClickListener
            }
            if (hasGraphs) {
                Prefs.saveWidget(
                    this, widgetId,
                    styleIds[styleGroup.checkedRadioButtonId] ?: GraphStyle.AUTO,
                    periodIds[periodGroup.checkedRadioButtonId] ?: Periods.DEFAULT,
                )
            }
            val creds = Credentials(ath.ifEmpty { "0" }, apiKey)
            val history = Prefs.historyNeeded(this)
            val needFetch = creds != Prefs.credentials(this) || Prefs.snapshot(this) == null ||
                history > Prefs.historyFetched(this)

            if (!needFetch) {
                WidgetRenderer.renderAll(this)
                setResult(RESULT_OK, resultIntent())
                finish()
                return@setOnClickListener
            }

            save.isEnabled = false
            status.text = "Checking with intervals.icu…"
            Thread {
                Prefs.buildHidden(this)
                val result = runCatching { IcuApi(creds).fetchSnapshot(historyDays = history.toLong(), knownForms = Prefs.formCache(this)) }
                runOnUiThread {
                    save.isEnabled = true
                    result.onSuccess { snap ->
                        Prefs.saveCredentials(this, creds)
                        Prefs.saveSnapshot(this, snap, history)
                        Prefs.setRefreshing(this, false)
                        Refresh.schedulePeriodic(this)
                        WidgetRenderer.renderAll(this)
                        val last = snap.days.lastOrNull()
                        status.text = if (last != null) {
                            "Connected ✓  Fitness ${last.ctl.roundToInt()} · Fatigue ${last.atl.roundToInt()} · " +
                                "Form ${FormCalc.fmt(last.form)}  ·  ${snap.workouts.size} workout(s) today"
                        } else "Connected ✓"
                        setResult(RESULT_OK, resultIntent())
                        status.postDelayed({ finish() }, 900)
                    }.onFailure { e ->
                        status.text = when (e) {
                            is AuthException -> "intervals.icu rejected that API key / athlete ID. Double-check both."
                            else -> "Couldn't reach intervals.icu: ${ErrText.shown("SetupActivity", e)}"
                        }
                    }
                }
            }.start()
        }
    }

    companion object {
        const val EXTRA_OPEN = "open_section"
        private const val REQ_BACKUP = 41
        private const val REQ_LOC = 43
        private val sentToday = mutableMapOf<String, String>()
        private val sectionOpen = mutableMapOf<String, Boolean>()
    }

    /**
     * Folds Settings into tappable sections: Account, Your numbers, Send to intervals.icu, Rules,
     * Widgets, Notifications & refresh. Save stays at the bottom.
     */
    private fun organiseSections(widgetMode: Boolean) {
        val root = (findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup).getChildAt(0) as android.widget.LinearLayout
        val kids = (0 until root.childCount).map { root.getChildAt(it) }
        fun idxText(t: String) = kids.indexOfFirst { (it as? TextView)?.text?.toString() == t }
        val iAcc = idxText("Connect intervals.icu"); val iNot = idxText("Notifications")
        val iWid = kids.indexOfFirst { it.id == R.id.widget_hint }; val iNum = idxText("Your numbers")
        val iSend = idxText("Send to intervals.icu"); val iEnd = kids.indexOfFirst { it.id == R.id.status }
        if (listOf(iAcc, iNot, iWid, iNum, iSend, iEnd).any { it < 0 }) return
        val groups = linkedMapOf(
            "acc" to kids.subList(iAcc + 1, iNot), "num" to kids.subList(iNum + 1, iSend),
            "send" to kids.subList(iSend + 1, iEnd), "wid" to kids.subList(iWid, iNum), "not" to kids.subList(iNot + 1, iWid),
        )
        val tail = kids.subList(iEnd, kids.size)
        root.removeAllViews()
        val d = resources.displayMetrics.density
        val hasCreds = Prefs.credentials(this) != null
        val batteryOk = DailyRefresh.batteryUnrestricted(this)
        fun section(key: String, title: String, sub: String?, open: Boolean, views: List<View>) {
            val body = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
            views.forEach { body.addView(it) }
            val isOpen = sectionOpen[key] ?: open
            body.visibility = if (isOpen) View.VISIBLE else View.GONE
            val head = TextView(this).apply {
                fun label(o: Boolean): CharSequence {
                    val sb = android.text.SpannableStringBuilder((if (o) "▾  " else "▸  ") + title)
                    if (sub != null) {
                        val st = sb.length
                        sb.append("\n").append(sub)
                        sb.setSpan(android.text.style.RelativeSizeSpan(0.76f), st, sb.length, 0)
                        sb.setSpan(android.text.style.ForegroundColorSpan(if (sub.startsWith("⚠")) 0xFFFFC53D.toInt() else 0xFF9AA3B2.toInt()), st, sb.length, 0)
                        sb.setSpan(android.text.style.TypefaceSpan("sans-serif"), st, sb.length, 0)
                    }
                    return sb
                }
                text = label(isOpen)
                setTextColor(0xFFF2F4F8.toInt()); textSize = 17f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(0, (18 * d).toInt(), 0, (8 * d).toInt())
                setLineSpacing(3 * d, 1f)
                setOnClickListener {
                    val o = body.visibility != View.VISIBLE
                    body.visibility = if (o) View.VISIBLE else View.GONE
                    sectionOpen[key] = o; text = label(o)
                }
            }
            root.addView(head); root.addView(body)
            root.addView(View(this).apply { setBackgroundColor(0xFF2C3240.toInt()) }, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
        }
        val dev = Deviations.compute(this).size
        section("acc", "Account", if (hasCreds) "Connected to intervals.icu" else "Not connected yet", !hasCreds, groups["acc"]!!)
        section("num", "Your numbers", if (dev > 0) "$dev differ from intervals.icu" else "Weight, CP, RHR, HRV, SubT, PBs", false, groups["num"]!!)
        section("send", "Send to intervals.icu", "Optional, asks before each change", false, groups["send"]!!)
        section("rules", "Rules", "Plan tolerance, streak bands, marathon power", false, rulesViews())
        section("targets", "Training targets", "Easy & E-Steady runs: ${RunTargetsStore.mode(this).label}", false, runTargetViews())
        section("rw", "Run windows", rwSub(), intent?.getStringExtra(EXTRA_OPEN) == "rw", runWindowViews())
        section("busy", "Busy times", BusyStore.buffers(this).let { "Get ready ${it.before} min before, ${it.after} min after" }, intent?.getStringExtra(EXTRA_OPEN) == "busy", busyViews())
        section("habits", "Daily habits", HabitsUi.SETTINGS_SUB, intent?.getStringExtra(EXTRA_OPEN) == "habits", HabitsUi.settingsViews(this))
        section("steps", "Steps", stepsSub(), intent?.getStringExtra(EXTRA_OPEN) == "steps", stepsViews())
        section("gym", "Gym", gymSub(), intent?.getStringExtra(EXTRA_OPEN) == "gym", gymViews())
        section("routes", "Routes", RouteUi.settingsSub(this), intent?.getStringExtra(EXTRA_OPEN) == "routes",
            RouteUi.settingsViews(this, { note(it) }, { t, f -> smallButton(t, f) }) { android.widget.Toast.makeText(this, it, android.widget.Toast.LENGTH_LONG).show() })
        section("strava", "Strava", StravaUi.settingsSub(this), intent?.getStringExtra(EXTRA_OPEN) == "strava",
            StravaUi.settingsViews(this, { note(it) }, { t, f -> smallButton(t, f) }) { android.widget.Toast.makeText(this, it, android.widget.Toast.LENGTH_LONG).show() })
        section("travel", "Travel", BodyClockUi.settingsSub(this), intent?.getStringExtra(EXTRA_OPEN) == "travel", BodyClockUi.settingsViews(this) + travelSwitchViews())
        section("tpreview", "Travel mode preview", PreviewStore.sub(this), false, previewViews())
        section("whatif", "What-if pages", "Swipe the Today chart: skip a run, miss days, doubles", false, whatIfViews())
        section("home", "Home screen", "Order of the cards on Today, ☰ More, menu on the app's icon", false, homeOrderViews() + moreMenuViews() + iconMenuViews())
        section("wid", "Widgets", if (widgetMode) "This widget's graphs and period" else "Long-press a widget to change it", widgetMode || intent?.getStringExtra(EXTRA_OPEN) == "wid", listOf(galleryLink()) + groups["wid"]!! + planWidgetViews())
        section("coach", "Read-out tone", "Tone of the read-out you take to the Claude app", false, coachViews())
        section("backup", "Backup", BackupAuto.sub(this), false, backupViews())
        val crashes = CrashLog.count(this)
        section("crash", "Crash reports", if (crashes == 0) "No crashes recorded" else "⚠ $crashes recorded, last ${CrashLog.lastTime(this)}", false, crashViews())
        section("dbg", "Debug log", if (DebugLog.isOn(this)) "On until you switch it off" else "Off · records requests and decisions for troubleshooting", false, debugViews())
        section("not", "Notifications & refresh", if (batteryOk) "Background refresh allowed" else "⚠ Battery saving may block refresh", false, groups["not"]!! + wifiOnlyViews() + quietViews())
        val upd = Updater.available(this)
        section("update", "App updates", if (upd != null) "⚠ ${upd.name} ready to install (you have ${Updater.currentName(this)})" else "Version ${Updater.currentName(this)}",
            intent?.getStringExtra(EXTRA_OPEN) == "update", updateViews())
        tail.forEach { root.addView(it) }
    }

    /** Settings → What-if pages: which pages swipe in behind the Today chart, N for "miss N days", the horizon and which blocks show. */
    private fun whatIfViews(): List<View> {
        val d = resources.displayMetrics.density
        val out = ArrayList<View>()
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        for (k in WhatIf.Kind.entries) row2(box, k.label, when (k) {
            WhatIf.Kind.AS_PLANNED -> "Plan with doubles against without (2nd runs dropped)"
            WhatIf.Kind.SKIP_TODAY -> "Drop the next open run and see what it costs"
            WhatIf.Kind.MISS_DAYS -> "Drop every session for the next N days"
            WhatIf.Kind.SKIP_DOUBLE -> "Only shown when a double is in the next 7 days"
            WhatIf.Kind.SKIP_LONG -> "This week's long run"
            WhatIf.Kind.SKIP_SUBT -> "The next SubT session"
            WhatIf.Kind.ADD_EASY -> "What an extra easy half hour adds"
        }, WhatIfPrefs.on(this, k)) { WhatIfPrefs.setOn(this, k, it) }
        out += box
        fun chips(title: String, items: List<String>, selected: () -> Int, pick: (Int) -> Unit): View {
            val col = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
            col.addView(TextView(this).apply { text = title; setTextColor(0xFFF2F4F8.toInt()); textSize = 14f; setPadding(0, (12 * d).toInt(), 0, 0) })
            val row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; setPadding(0, (6 * d).toInt(), 0, 0) }
            fun draw() {
                row.removeAllViews()
                items.forEachIndexed { i, label ->
                    val on = selected() == i
                    row.addView(TextView(this).apply {
                        text = label; textSize = 13.5f; setTextColor(if (on) 0xFFF2F4F8.toInt() else 0xFF9AA3B2.toInt())
                        setBackgroundResource(if (on) R.drawable.chip_on else R.drawable.chip_off)
                        gravity = android.view.Gravity.CENTER; setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
                        setOnClickListener { pick(i); draw() }
                    }, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = (6 * d).toInt() })
                }
            }
            draw(); col.addView(android.widget.HorizontalScrollView(this).apply { addView(row); isHorizontalScrollBarEnabled = false })
            return col
        }
        out += chips("Days to miss", WhatIfPrefs.MISS_OPTIONS.map { "$it days" }, { WhatIfPrefs.MISS_OPTIONS.indexOf(WhatIfPrefs.missDays(this)) }) { WhatIfPrefs.setMissDays(this, WhatIfPrefs.MISS_OPTIONS[it]) }
        out += chips("Chart horizon", WhatIfPrefs.HORIZONS, { WhatIfPrefs.horizon(this) }) { WhatIfPrefs.setHorizon(this, it) }
        val nums = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        nums.addView(TextView(this).apply { text = "Numbers to show"; setTextColor(0xFFF2F4F8.toInt()); textSize = 14f; setPadding(0, (12 * d).toInt(), 0, 0) })
        for ((key, label) in WhatIfPrefs.NUMBERS) row2(nums, label, "On every what-if page", WhatIfPrefs.show(this, key)) { WhatIfPrefs.setShow(this, key, it) }
        out += nums
        out += note("Projection only: nothing here writes to intervals.icu. Swipe left on the Today chart; the dots under it show the pages.")
        return out
    }

    /** Settings → Travel: the "Travel view" switch at the top of Today, also on days without a trip. */
    private fun travelSwitchViews(): List<View> {
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        row2(box, "Show the travel view switch any time", "It's always at the top of Today on a trip. With this on it's there every day: at home it shows the travel view for where you are, changes ask first, and it goes off at midnight.",
            TravelSwitch.any(this)) { TravelSwitch.setAny(this, it) }
        return listOf(box)
    }

    /** Settings → Travel mode preview: try the travel screens and widgets today; changes ask first; off at midnight. */
    private fun previewViews(): List<View> {
        val on = PreviewStore.active(this)
        val b = smallButton(if (on) "Exit preview" else "Try travel mode (preview)") {
            if (on) { PreviewStore.exit(this); recreate() } else PreviewUi.pick(this) { recreate() }
        }
        return listOf(note("Shows the travel view, Routes and the travel widgets as if you were at a stop today (or at your current place), with your real plan, load and steps. It is only a view: if you tap something that changes your data, it asks first. It switches itself off at midnight. Pick a stop of your saved trip, or Live."), b)
    }

    /** Settings → Widgets: "All widgets ›", the in-app gallery to preview and add every widget. */
    private fun galleryLink(): View {
        val d = resources.displayMetrics.density
        return TextView(this).apply {
            text = "All widgets: preview and add to home screen ›"; setTextColor(0xFF4EA1FF.toInt()); textSize = 14.5f
            setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
            setOnClickListener { WidgetsActivity.open(this@SetupActivity) }
        }
    }

    /** Settings → Widgets: what the plan and travel widgets (A–I) show, and I's steps target. All on by default; a change redraws them at once. */
    private fun planWidgetViews(): List<View> {
        val d = resources.displayMetrics.density
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        box.addView(TextView(this).apply { text = "Plan & travel widgets (A–I)"; setTextColor(0xFFF2F4F8.toInt()); textSize = 14f; setPadding(0, (14 * d).toInt(), 0, 0) })
        for ((key, label) in PlanHistory.TOGGLES) row2(box, label, PlanHistory.TOGGLE_HELP[key].orEmpty(), PlanHistory.isOn(this, key)) { PlanHistory.set(this, key, it) }
        // I · Move day: the steps target
        box.addView(TextView(this).apply { text = "I · Move day: steps target"; setTextColor(0xFFF2F4F8.toInt()); textSize = 14f; setPadding(0, (12 * d).toInt(), 0, 0) })
        val tRow = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; setPadding(0, (6 * d).toInt(), 0, 0) }
        fun drawTargets() {
            tRow.removeAllViews()
            for (t in PlanHistory.MOVE_TARGETS) {
                val on = PlanHistory.moveTarget(this) == t
                tRow.addView(TextView(this).apply {
                    text = PlanCalc.kTarget(t); textSize = 13.5f; setTextColor(if (on) 0xFFF2F4F8.toInt() else 0xFF9AA3B2.toInt())
                    setBackgroundResource(if (on) R.drawable.chip_on else R.drawable.chip_off)
                    gravity = android.view.Gravity.CENTER; setPadding((12 * d).toInt(), (7 * d).toInt(), (12 * d).toInt(), (7 * d).toInt())
                    setOnClickListener { PlanHistory.setMoveTarget(this@SetupActivity, t); drawTargets() }
                }, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = (6 * d).toInt() })
            }
        }
        drawTargets()
        box.addView(tRow)
        return listOf(box, note("Turned-off parts are removed from the widget, not left blank. Add the widgets from More › Widgets or your launcher's widget list (Training Today · A … I)."))
    }

    /** Settings → Home screen: the Today cards with ↑ / ↓ to reorder, saved at once. */
    private fun homeOrderViews(): List<View> {
        val d = resources.displayMetrics.density
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        fun draw() {
            box.removeAllViews()
            val order = HomeOrder.load(this)
            order.forEachIndexed { i, key ->
                val row = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(0, (4 * d).toInt(), 0, (4 * d).toInt())
                }
                row.addView(TextView(this).apply { text = "${i + 1}. ${HomeOrder.CARDS[key]}"; setTextColor(0xFFF2F4F8.toInt()); textSize = 14.5f },
                    android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                fun arrow(t: String, by: Int, enabled: Boolean) = TextView(this).apply {
                    text = t; textSize = 20f; gravity = android.view.Gravity.CENTER
                    setTextColor(if (enabled) 0xFF4EA1FF.toInt() else 0xFF3A4150.toInt())
                    setPadding((14 * d).toInt(), (4 * d).toInt(), (14 * d).toInt(), (4 * d).toInt())
                    if (enabled) setOnClickListener { HomeOrder.save(this@SetupActivity, HomeOrder.move(HomeOrder.load(this@SetupActivity), key, by)); draw() }
                }
                row.addView(arrow("↑", -1, i > 0)); row.addView(arrow("↓", 1, i < order.size - 1))
                box.addView(row)
            }
        }
        draw()
        return listOf(box, smallButton("Reset to default order") { HomeOrder.save(this, HomeOrder.DEFAULT); draw() },
            note("Changes show next time you open the Today tab."))
    }

    private fun smallButton(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; setTextColor(0xFFF2F4F8.toInt()); setBackgroundResource(R.drawable.input_bg)
        setOnClickListener { onClick() }
        layoutParams = android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = (8 * resources.displayMetrics.density).toInt() }
    }

    /** One short line stays as it is; anything longer folds behind a small "ⓘ" that opens the full note when tapped. */
    private fun note(t: String): TextView {
        val tv = TextView(this).apply { text = t; setTextColor(0xFF6B7386.toInt()); textSize = 12f; setPadding(0, (6 * resources.displayMetrics.density).toInt(), 0, 0) }
        if (t.length > 60) collapseNote(tv)
        return tv
    }

    /** Turns an existing note into a collapsed "ⓘ" (same look as the ⓘ toggles on the main screens). */
    private fun collapseNote(tv: TextView) {
        val full = tv.text.toString()
        val d = resources.displayMetrics.density
        var open = false
        fun draw() { tv.text = if (open) "ⓘ  $full" else "ⓘ"; tv.textSize = if (open) 12.5f else 14f }
        tv.setTextColor(0xFF6B7386.toInt())
        tv.setPadding(0, (6 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
        tv.contentDescription = "Explain"
        tv.setOnClickListener { open = !open; draw() }
        draw()
    }


    /**
     * Notifications in sections (Run windows, Running load, Gym, Motivation, Other), each with a master switch. Every item has its
     * own switch, a one-line description, an ⓘ with an example notification and, where it has one, its time (tap to change).
     */
    private fun buildNotifyRows() {
        val box = findViewById<android.widget.LinearLayout>(R.id.notify_rows)
        box.removeAllViews()
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val N = NotifySettings
        val vertical = android.widget.LinearLayout.VERTICAL
        fun chip(label: String, onClick: () -> Unit) = TextView(this).apply {
            text = label; textSize = 14f; setTextColor(0xFF4EA1FF.toInt())
            setBackgroundResource(R.drawable.chip_off); gravity = android.view.Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6)); setOnClickListener { onClick() }
        }
        fun timeChip(min: Int, onPick: (Int) -> Unit) = chip(N.fmt(min)) {
            android.app.TimePickerDialog(this, { _, h, m -> onPick(h * 60 + m); DailyRefresh.ensure(this); buildNotifyRows() }, min / 60, min % 60, true).show()
        }
        fun small(t: String, color: Int = 0xFF9AA3B2.toInt()) = TextView(this).apply { text = t; textSize = 12.5f; setTextColor(color) }
        fun row(c: NotifySettings.Cat, enabled: Boolean) {
            val r = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, dp(2)); alpha = if (enabled) 1f else 0.45f
            }
            val txt = android.widget.LinearLayout(this).apply { orientation = vertical }
            txt.addView(TextView(this).apply { text = c.label; setTextColor(0xFFF2F4F8.toInt()); textSize = 15f })
            txt.addView(small(N.short(c)))
            val ex = small(c.help + (if (c.example.isBlank()) "" else "\ne.g. " + c.example.replace("\n", "  ·  ")), 0xFF8FD3FF.toInt()).apply { visibility = View.GONE; setPadding(0, dp(3), 0, 0) }
            txt.addView(ex)
            r.addView(txt, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(TextView(this).apply {
                text = "ⓘ"; textSize = 15f; setTextColor(0xFF6B7386.toInt()); setPadding(dp(8), dp(6), dp(8), dp(6)); contentDescription = "About ${c.label}"
                setOnClickListener { ex.visibility = if (ex.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
            })
            if (c.defaultTime != null) r.addView(timeChip(N.time(this, c)) { N.setTime(this, c, it) })
            box.addView(r)
            // on its own, in the stack, or off; a line inside another notice is only on or off
            val part = c.key in N.PARTS; val on = N.ownOn(this, c); val names = if (part) listOf("On", "Off") else listOf("On its own", "In the stack", "Off")
            val sel = if (!on) names.lastIndex else if (!part && N.stacked(this, c.key)) 1 else 0
            val seg = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, dp(4)); alpha = if (enabled) 1f else 0.45f }
            names.forEachIndexed { i, t ->
                seg.addView(TextView(this).apply {
                    text = t; textSize = 13f; gravity = android.view.Gravity.CENTER; setPadding(dp(4), dp(8), dp(4), dp(8)); isSelected = i == sel
                    setTextColor(if (i == sel) 0xFFF2F4F8.toInt() else 0xFF9AA3B2.toInt()); contentDescription = "${c.label}: $t"
                    background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(9).toFloat(); setColor(if (i == sel) 0xFF2B5F9E.toInt() else 0xFF171B23.toInt()) }
                    setOnClickListener {
                        N.setOn(this@SetupActivity, c, i != names.lastIndex); if (!part && i != names.lastIndex) N.setStacked(this@SetupActivity, c.key, i == 1)
                        DailyRefresh.ensure(this@SetupActivity); buildNotifyRows()
                    }
                }, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(4) })
            }
            box.addView(seg)
            if (N.weekly(this, c.key)) box.addView(small("At most once a week · show every time ›", 0xFF4EA1FF.toInt()).apply { setPadding(0, dp(4), 0, dp(6)); setOnClickListener { N.setWeekly(this@SetupActivity, c.key, false); buildNotifyRows() } })
        }
        fun stepper(title: String, help: String, value: Int, unit: String, lo: Int, hi: Int, step: Int, onSet: (Int) -> Unit, enabled: Boolean = true) {
            val r = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(8), 0, dp(2)); alpha = if (enabled) 1f else 0.45f
            }
            val txt = android.widget.LinearLayout(this).apply { orientation = vertical }
            txt.addView(TextView(this).apply { text = title; setTextColor(0xFFF2F4F8.toInt()); textSize = 15f })
            txt.addView(small(help))
            r.addView(txt, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(chip("−") { onSet((value - step).coerceAtLeast(lo)); buildNotifyRows() })
            r.addView(TextView(this).apply { text = "$value $unit"; textSize = 14f; setTextColor(0xFFF2F4F8.toInt()); gravity = android.view.Gravity.CENTER; minWidth = dp(64) })
            r.addView(chip("+") { onSet((value + step).coerceAtMost(hi)); buildNotifyRows() })
            box.addView(r)
        }
        fun header(g: String, title: String) {
            val on = N.groupOn(this, g)
            val h = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, dp(18), 0, 0)
            }
            h.addView(TextView(this).apply { text = title.uppercase(); setTextColor(0xFF9AA3B2.toInt()); textSize = 11f; letterSpacing = 0.08f },
                android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            h.addView(small(if (on) "all on/off" else "off")); 
            h.addView(android.widget.Switch(this).apply {
                isChecked = on; setPadding(dp(8), 0, 0, 0)
                setOnCheckedChangeListener { _, v -> N.setGroupOn(this@SetupActivity, g, v); DailyRefresh.ensure(this@SetupActivity); buildNotifyRows() }
            })
            box.addView(h)
        }

        for ((g, title) in N.GROUPS) {
            val on = N.groupOn(this, g)
            header(g, title)
            for (c in N.catsIn(g)) {
                if (g == N.G_OTHER && c.key == "workout") { /* the section's own settings come first */ }
                row(c, on)
            }
            when (g) {
                N.G_RW -> stepper("Ready time", "Minutes you need to get ready: the heads-up's \"start by\" allows for it", N.readyMin(this), "min", 0, 30, 5, { N.setReadyMin(this, it) }, on)
                N.G_GYM -> {
                    stepper("Ready time", "Same ready time as for runs", N.readyMin(this), "min", 0, 30, 5, { N.setReadyMin(this, it) }, on)
                    for (gym in GymHours.GYMS) stepper("Travel to ${GymHours.Store.title(this, gym)}", "Door to door, used for leave-by times (default ${GymHours.TRAVEL_DEFAULT} min)",
                        GymHours.Store.travel(this, gym), "min", 0, 90, 5, { GymHours.Store.setTravel(this, gym, it) }, on)
                    gymHoursEditor(box)
                }
                N.G_OTHER -> {
                    row2(box, "Pause near races", "No recovery notifications from 2 days before a race through race day", N.pauseNearRace(this)) { N.setPauseNearRace(this, it) }
                    val r = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(8), 0, dp(2)) }
                    val t = android.widget.LinearLayout(this).apply { orientation = vertical }
                    t.addView(TextView(this).apply { text = "Alerts not before"; setTextColor(0xFFF2F4F8.toInt()); textSize = 15f })
                    t.addView(small("Alerts that come up earlier wait until this time"))
                    r.addView(t, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    r.addView(timeChip(N.alertsFrom(this)) { N.setAlertsFrom(this, it) })
                    box.addView(r)
                }
            }
        }
        if (android.os.Build.VERSION.SDK_INT >= 31 && getSystemService(android.app.AlarmManager::class.java)?.canScheduleExactAlarms() == false) {
            box.addView(TextView(this).apply {
                text = "⚠ Android may deliver these a few minutes late. Tap to allow exact times."
                setTextColor(0xFFFFC53D.toInt()); textSize = 13f; setPadding(0, dp(10), 0, 0)
                setOnClickListener { runCatching { startActivity(Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:$packageName"))) } }
            })
        }
    }

    /** Settings › Notifications & refresh: "Wi‑Fi only" for background sync ([WifiOnly]). */
    private fun wifiOnlyViews(): List<View> {
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        row2(box, "Wi‑Fi only", "Background sync and checks wait for Wi‑Fi. Pull to refresh and buttons always run.", WifiOnly.on(this)) { WifiOnly.set(this, it) }
        return listOf(box)
    }

    /** Settings › Notifications & refresh: your own quiet hours ([QuietHours]). */
    private fun quietViews(): List<View> {
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        fun set(f: Int, t: Int) { QuietHours.save(this, f, t); runCatching { DailyRefresh.arm(this) } }
        fun hm(m: Int) = "%02d:%02d".format(m / 60, m % 60)
        fun draw() {
            box.removeAllViews()
            row2(box, "Quiet hours", "No notifications and no background updates in these hours. Bedtime reminders and race morning keep their own times.", !QuietHours.none) { on ->
                if (on) set(QuietHours.FROM_HOUR * 60, QuietHours.TO_HOUR * 60) else set(0, 0); box.post { draw() }
            }
            if (QuietHours.none) return
            fun pick(at: Int, f: (Int) -> Unit) = android.app.TimePickerDialog(this, { _, h, m -> f(h * 60 + m); draw() }, at / 60, at % 60, true).show()
            box.addView(smallButton("Start: ${hm(QuietHours.from)}") { pick(QuietHours.from) { set(it, QuietHours.to) } })
            box.addView(smallButton("End: ${hm(QuietHours.to)}") { pick(QuietHours.to) { set(QuietHours.from, it) } })
        }
        draw()
        return listOf(box)
    }

    /** Settings › Home screen: the row of four on top of ☰ More ([MoreMenu]). */
    private fun moreMenuViews(): List<View> {
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        row2(box, "Your four on top of ☰ More", "A row above the groups with the four screens you use most. Hold a tile in ☰ More to change them.",
            MoreMenu.fourOn(this)) { MoreMenu.setFourOn(this, it) }
        return listOf(box)
    }

    /** Settings › Home screen: the pages in the menu when you hold the app's icon ([IconMenu]). */
    private fun iconMenuViews(): List<View> {
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        val d = resources.displayMetrics.density
        fun draw() {
            box.removeAllViews()
            box.addView(TextView(this).apply { text = "Menu on the app's icon"; setTextColor(0xFFF2F4F8.toInt()); textSize = 15f; setPadding(0, (18 * d).toInt(), 0, 0) })
            box.addView(note("Hold the app's icon on your home screen to jump to a page. Choose up to ${IconMenu.MAX}, in the order you switch them on."))
            val on = IconMenu.chosen(this)
            val f = FlowRow(this, (6 * d).toInt()); val ui = GymUi(this)
            for (i in on + IconMenu.Item.entries.filter { it !in on }) f.addView(ui.chip((if (i in on) "${on.indexOf(i) + 1}  " else "") + i.label, i in on) {
                val n = IconMenu.toggle(on, i)
                if (n == null) ui.toast("${IconMenu.MAX} is the most: switch one off first") else { IconMenu.save(this, n); draw() }
            })
            box.addView(f, android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * d).toInt() })
        }
        draw()
        return listOf(box)
    }

    private fun row2(box: android.widget.LinearLayout, title: String, help: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
        val d = resources.displayMetrics.density
        val r = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, (8 * d).toInt(), 0, (2 * d).toInt()) }
        r.addView(android.widget.CheckBox(this).apply { isChecked = checked; setOnCheckedChangeListener { _, on -> onToggle(on) } })
        val txt = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        txt.addView(TextView(this).apply { text = title; setTextColor(0xFFF2F4F8.toInt()); textSize = 15f })
        txt.addView(TextView(this).apply { text = help; textSize = 12.5f; setTextColor(0xFF9AA3B2.toInt()) })
        r.addView(txt, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(r)
    }

    /** Gym names, opening hours and dates moved to Settings → Gym → Gyms ([GymSettings]); this line links there. */
    private fun gymHoursEditor(box: android.widget.LinearLayout) {
        val d = resources.displayMetrics.density
        box.addView(TextView(this).apply {
            text = "Gym names, opening hours and dates: Settings › Gym ›"; textSize = 15f; setTextColor(0xFF4EA1FF.toInt()); setPadding((8 * d).toInt(), (12 * d).toInt(), 0, (4 * d).toInt())
            setOnClickListener { startActivity(Intent(this@SetupActivity, SetupActivity::class.java).putExtra(EXTRA_OPEN, "gym")) }
        })
    }

    /** Version, what's new, check for updates, and one-tap download → install (Android confirms). */
    private fun updateViews(): List<View> {
        val info = TextView(this).apply { setTextColor(0xFFF2F4F8.toInt()); textSize = 14f; setPadding(0, (4 * resources.displayMetrics.density).toInt(), 0, 0) }
        val notes = TextView(this).apply { setTextColor(0xFF9AA3B2.toInt()); textSize = 13f; setPadding(0, (4 * resources.displayMetrics.density).toInt(), 0, 0) }
        val btn = smallButton("") {}
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var installedFor = 0
        fun render() {
            val l = Updater.available(this)
            if (l == null) {
                info.text = "You have the latest version (${Updater.currentName(this)})."
                notes.text = Updater.whatsNew(this).take(6).joinToString("\n") { "• $it" }.let { if (it.isEmpty()) "" else "In this version:\n$it" }
                btn.text = "Check for updates"
                btn.setOnClickListener {
                    btn.text = "Checking…"
                    Thread {
                        val r = runCatching { Updater.check(this, force = true) }
                        runOnUiThread { if (r.isFailure) info.text = "Couldn't check: ${r.exceptionOrNull()?.message}"; render() }
                    }.start()
                }
                return
            }
            info.text = "Version ${l.name} is ready (you have ${Updater.currentName(this)})."
            notes.text = l.notes.take(8).joinToString("\n") { "• $it" }
            val prog = Updater.progress(this, l.code)
            val st = prog?.first
            val running = st == android.app.DownloadManager.STATUS_RUNNING || st == android.app.DownloadManager.STATUS_PENDING || st == android.app.DownloadManager.STATUS_PAUSED
            btn.text = when {
                running -> "Downloading… ${prog?.second ?: 0}%"
                st == android.app.DownloadManager.STATUS_SUCCESSFUL -> "Install ${l.name}"
                st == android.app.DownloadManager.STATUS_FAILED -> "Download failed: try again"
                else -> "Download and install ${l.name}"
            }
            btn.setOnClickListener {
                when {
                    running -> Unit
                    st == android.app.DownloadManager.STATUS_SUCCESSFUL -> Updater.install(this)
                    else -> { Updater.startDownload(this, l); render() }
                }
            }
            if (running) handler.postDelayed({ if (!isFinishing) render() }, 1000)
            if (st == android.app.DownloadManager.STATUS_SUCCESSFUL && installedFor != l.code) { installedFor = l.code; Updater.install(this) }
        }
        render()
        // Fallback when the phone won't let this app install (e.g. Samsung Auto Blocker greys out the switch)
        val viaBrowser = smallButton("Or download in your browser") {
            runCatching { startActivity(WidgetRenderer.browserIntent(this, "https://github.com/Sayujr/subt-projection/releases/download/android-widget-latest/training-widget.apk")) }
        }
        return listOf(info, notes, btn, viaBrowser,
            note("Android asks you to confirm the install. Your widgets and settings stay. If the \"Install unknown apps\" switch is greyed out, Samsung Auto Blocker is on: turn it off for the install, or use the browser button."))
    }

    /** Tone for the prompt "Talk it through" prepares. */
    private fun coachViews(): List<View> {
        val d = resources.displayMetrics.density
        val names = listOf("Direct", "Encouraging", "Analytical")
        val row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; setPadding(0, (10 * d).toInt(), 0, 0) }
        val chips = names.map { TextView(this) }
        fun paint() {
            val sel = Prefs.coachTone(this)
            chips.forEachIndexed { i, tv ->
                tv.setBackgroundResource(if (i == sel) R.drawable.chip_on else R.drawable.chip_off)
                tv.setTextColor(if (i == sel) 0xFFF2F4F8.toInt() else 0xFF9AA3B2.toInt())
            }
        }
        chips.forEachIndexed { i, tv ->
            tv.apply {
                text = names[i]; textSize = 14f; gravity = android.view.Gravity.CENTER
                setPadding((8 * d).toInt(), (9 * d).toInt(), (8 * d).toInt(), (9 * d).toInt())
                setOnClickListener { Prefs.setCoachTone(this@SetupActivity, i); paint() }
            }
            row.addView(tv, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = (8 * d).toInt() })
        }
        paint()
        val sync = android.widget.CheckBox(this).apply {
            text = "Keep coach notes in intervals.icu"; setTextColor(0xFFF2F4F8.toInt()); textSize = 14.5f
            isChecked = Prefs.coachSync(this@SetupActivity)
            setOnCheckedChangeListener { _, on -> Prefs.setCoachSync(this@SetupActivity, on) }
        }
        return listOf(
            sync,
            note("Adds one 'Coach notes' note per training day to your intervals.icu calendar, for runs with targets and for questions you send. Nothing else in intervals.icu is changed."),
            TextView(this).apply { text = "Tone"; setTextColor(0xFFF2F4F8.toInt()); textSize = 14.5f; setPadding(0, (10 * d).toInt(), 0, 0) },
            row,
            note("Long-press a card or tap Read-out › for a read-out. 'Talk it through' shares the numbers on that card with the Claude app; nothing is sent until you tap it."),
        )
    }

    private fun backupViews(): List<View> = listOf(
        note("Saves everything you entered to a file you pick, by itself or by hand, and restores it. Keys and sign-ins are never saved."),
        smallButton("Open backup ›") { startActivityForResult(Intent(this, BackupActivity::class.java), REQ_BACKUP) },
    )

    private fun debugViews(): List<View> {
        val on = DebugLog.isOn(this)
        return listOf(
            note("Off by default and switches itself off after 24 hours. When on, the app keeps a rolling log (about 2 MB) of requests (path, status, time, size; never keys), decisions with their inputs, cache hits and errors, so a problem can be traced. Share it as a .txt."),
            smallButton(if (on) "Switch debug log off" else "Switch debug log on") { DebugLog.setOn(this, !on); recreate() },
            smallButton("Open debug log") { DebugLogActivity.open(this) },
        )
    }

    private fun crashViews(): List<View> {
        val log = CrashLog.read(this)
        if (log == null) return listOf(note("If the app ever crashes, the details are kept here so you can send them."))
        return listOf(
            note("The app keeps the last few crashes. Send them (email, chat…) and paste into our conversation so they can be fixed."),
            smallButton("Send crash report") {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "Training Today crash report")
                    .putExtra(Intent.EXTRA_TEXT, log.takeLast(60_000)), "Send crash report"))
            },
            smallButton("Clear crash reports") { CrashLog.clear(this); recreate() },
        )
    }

    @Deprecated("Activity result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == StepsCheckRun.REQ_STEPS) { sectionOpen["steps"] = true; recreate(); return }
        if (requestCode == REQ_BACKUP && resultCode == RESULT_OK) { sectionOpen["backup"] = true; recreate() }
    }

    private var redrawCal: () -> Unit = {}

    /** Settings → Busy times: the buffers around a busy time and a link to the Busy times screen. A change redraws the widgets. */
    private fun busyViews(): List<View> {
        val d = resources.displayMetrics.density
        fun stepper(label: String, help: String, get: () -> Int, set: (Int) -> Unit): View {
            val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(0, (10 * d).toInt(), 0, 0) }
            val row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            val value = TextView(this).apply { setTextColor(0xFFF2F4F8.toInt()); textSize = 16f; gravity = android.view.Gravity.CENTER; minWidth = (64 * d).toInt() }
            fun refresh() { value.text = "${get()} min" }
            fun btn(t: String, delta: Int) = TextView(this).apply {
                text = t; textSize = 18f; setTextColor(0xFF4EA1FF.toInt()); gravity = android.view.Gravity.CENTER
                setBackgroundResource(R.drawable.chip_off)
                setOnClickListener { set((get() + delta).coerceIn(0, 60)); refresh(); BusyStore.changed(this@SetupActivity) }
            }
            row.addView(TextView(this).apply { text = label; setTextColor(0xFFF2F4F8.toInt()); textSize = 14.5f },
                android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(btn("−", -5), android.widget.LinearLayout.LayoutParams((40 * d).toInt(), (36 * d).toInt()))
            row.addView(value)
            row.addView(btn("+", 5), android.widget.LinearLayout.LayoutParams((40 * d).toInt(), (36 * d).toInt()))
            refresh()
            box.addView(row)
            box.addView(note(help))
            return box
        }
        val c = this
        val link = TextView(this).apply {
            text = "Busy times: add or remove ›"; setTextColor(0xFF4EA1FF.toInt()); textSize = 14.5f
            setPadding(0, (12 * d).toInt(), 0, (8 * d).toInt())
            setOnClickListener { BusyUi.open(this@SetupActivity) }
        }
        val cal = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        fun drawCal() {
            cal.removeAllViews()
            row2(cal, "Use my phone's calendar", "Timed events count as busy, all-day events don't. Ignore one by tapping it in Busy times. Only read, on this phone.", CalBusy.on(this)) { on ->
                if (on) CalBusy.switchOn(this) { drawCal() } else { CalBusy.switchOff(this); BusyStore.changed(this) }
            }
        }
        drawCal(); redrawCal = { drawCal() }
        return listOf(
            cal,
            stepper("Get ready before", "A run has to end this long before a busy time starts (time to get ready for it).",
                { BusyStore.buffers(c).before }, { BusyStore.setBefore(c, it) }),
            stepper("Buffer after", "A run can start this long after a busy time ends.",
                { BusyStore.buffers(c).after }, { BusyStore.setAfter(c, it) }),
            link,
            note("Busy times stay on this phone and are never sent to intervals.icu. Add them from Today (Busy today, under the run window) or the travel home."),
        )
    }

    /** −/+ rows for the rule settings the app uses everywhere. */
    private fun rulesViews(): List<View> {
        val d = resources.displayMetrics.density
        fun stepper(label: String, help: String, get: () -> Int, set: (Int) -> Unit, min: Int, max: Int, step: Int, unit: String): View {
            val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(0, (10 * d).toInt(), 0, 0) }
            val row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            val value = TextView(this).apply { setTextColor(0xFFF2F4F8.toInt()); textSize = 16f; gravity = android.view.Gravity.CENTER; minWidth = (64 * d).toInt() }
            fun refresh() { value.text = "${get()}$unit" }
            fun btn(t: String, delta: Int) = TextView(this).apply {
                text = t; textSize = 18f; setTextColor(0xFF4EA1FF.toInt()); gravity = android.view.Gravity.CENTER
                setBackgroundResource(R.drawable.chip_off)
                setOnClickListener { set((get() + delta).coerceIn(min, max)); refresh(); WidgetRenderer.renderAll(this@SetupActivity) }
            }
            row.addView(TextView(this).apply { text = label; setTextColor(0xFFF2F4F8.toInt()); textSize = 14.5f },
                android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(btn("−", -step), android.widget.LinearLayout.LayoutParams((40 * d).toInt(), (36 * d).toInt()))
            row.addView(value)
            row.addView(btn("+", step), android.widget.LinearLayout.LayoutParams((40 * d).toInt(), (36 * d).toInt()))
            refresh()
            box.addView(row)
            box.addView(note(help))
            return box
        }
        val c = this
        return listOf(
            stepper("Plan tolerance", "A day or week within ± this of planned load counts as on plan (✓ on the week bars, on-plan streak weeks). 0 = off. Same setting as Streaks → Calibrate.",
                { Prefs.planTolerance(c) }, { Prefs.setPlanTolerance(c, it) }, 0, 20, 5, "%"),
            stepper("Fitness floor", "Streaks need Fitness within this % of your reference peak.",
                { Prefs.fitnessBand(c) }, { Prefs.setFitnessBand(c, it) }, 5, 20, 5, "%"),
            stepper("Fatigue minimum", "A streak week needs average Fatigue at least this % of Fitness.",
                { Prefs.fatigueMin(c) }, { Prefs.setFatigueMin(c, it) }, 90, 105, 5, "%"),
            stepper("Marathon power", "Marathon race power as % of CP, used by the power race model.",
                { Prefs.fmPct(c) }, { Prefs.setFmPct(c, it) }, 84, 90, 2, "%"),
            stepper("LT1 heart rate", "Top of the long-run aerobic band. Default 153 = 89% of threshold HR 172 (a rule of thumb, not a lab value).",
                { Prefs.lt1(c) }, { if (it != Prefs.lt1(c)) { Prefs.setLt1(c, it); Prefs.saveZones(c, emptyList()) } }, 135, 170, 1, " bpm"),
        ) + runCatching { LtWatch.noteViews(this) { recreate() } }.getOrDefault(emptyList())
    }


    // ---------------------------------------------------------------- Training targets

    private var targetStatus: TextView? = null

    /** Settings → Training targets: what the watch follows on Easy and E-Steady runs, the HR ranges by step role, and applying it to the plan. */
    private fun runTargetViews(): List<View> {
        val d = resources.displayMetrics.density
        fun head(t: String) = TextView(this).apply { text = t.uppercase(); setTextColor(0xFF9AA3B2.toInt()); textSize = 11f; letterSpacing = 0.08f; setPadding(0, (16 * d).toInt(), 0, 0) }
        val out = ArrayList<View>()
        targetStatus = TextView(this).apply { setTextColor(0xFF3DD68C.toInt()); textSize = 13f; setPadding(0, (8 * d).toInt(), 0, 0) }
        out += head("Easy & E-Steady runs: watch target")
        val row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; setPadding(0, (8 * d).toInt(), 0, 0) }
        fun chips() {
            row.removeAllViews()
            for (m in RunTargets.Mode.entries) row.addView(TextView(this).apply {
                val on = RunTargetsStore.mode(this@SetupActivity) == m
                text = m.label; textSize = 13.5f; setTextColor(if (on) 0xFFF2F4F8.toInt() else 0xFF9AA3B2.toInt())
                setBackgroundResource(if (on) R.drawable.chip_on else R.drawable.chip_off)
                gravity = android.view.Gravity.CENTER; setPadding((14 * d).toInt(), (9 * d).toInt(), (14 * d).toInt(), (9 * d).toInt())
                setOnClickListener { RunTargetsStore.setMode(this@SetupActivity, m); chips(); targetStatus?.text = "Saved. Tap Apply to change the next 8 weeks; new Easy / E-Steady runs follow it automatically." }
            }, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = (8 * d).toInt() })
        }
        chips()
        out += row
        out += note("Only the workout text changes (never the number or length of steps), only for runs named Easy or E-Steady, and every change is listed in Fixed by Training Today with Undo. The app's bars always use power: from the target, or from the %FMP note in HR mode.")
        out += head("HR range when a step has none")
        for (role in RunTargets.Role.entries) {
            val field = EditText(this).apply {
                setText(RunTargetsStore.hrRange(this@SetupActivity, role)); setTextColor(0xFFF2F4F8.toInt()); textSize = 15f; setBackgroundResource(R.drawable.input_bg); isSingleLine = true
                setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt()); inputType = android.text.InputType.TYPE_CLASS_TEXT
                setOnFocusChangeListener { _, has -> if (!has) { if (!RunTargetsStore.setHrRange(this@SetupActivity, role, text.toString())) { setText(RunTargetsStore.hrRange(this@SetupActivity, role)); targetStatus?.text = "Use a range like 59-64.5." } } }
            }
            out += TextView(this).apply { text = "${role.label} (% of max HR)"; setTextColor(0xFFF2F4F8.toInt()); textSize = 13.5f; setPadding(0, (8 * d).toInt(), 0, 0) }
            out += field
        }
        out += targetStatus!!
        out += smallButton("Apply to the next 8 weeks") {
            val creds = Prefs.credentials(this)
            if (creds == null) { targetStatus?.text = "Connect intervals.icu first." } else {
                targetStatus?.text = "Reading the planned runs…"
                val app = applicationContext
                Thread {
                    val r = runCatching { RunTargetsRun.candidates(app, creds) }
                    runOnUiThread {
                        r.onFailure { targetStatus?.text = "Couldn't read the plan: ${ErrText.shown("SetupActivity", it)}" }
                        r.onSuccess { c ->
                            if (c.isEmpty()) targetStatus?.text = "Nothing to change: every Easy / E-Steady run in the next 8 weeks is already in ${RunTargetsStore.mode(app).label}."
                            else android.app.AlertDialog.Builder(this).setTitle("Change ${c.size} run${if (c.size == 1) "" else "s"}?")
                                .setMessage("Rewrites the workout text to ${RunTargetsStore.mode(app).label}; step counts and lengths stay as they are. Undo is in Fixed by Training Today.\n\n" +
                                    c.take(12).joinToString("\n") { "• ${it.date} ${it.name}" } + (if (c.size > 12) "\n… and ${c.size - 12} more" else ""))
                                .setPositiveButton("Change ${c.size}") { _, _ ->
                                    targetStatus?.text = "Writing…"
                                    Thread {
                                        val p = runCatching { RunTargetsRun.apply(app, creds, c) }
                                        runOnUiThread { targetStatus?.text = p.fold({ it.text("Changed") }, { "Couldn't change: ${ErrText.shown("SetupActivity", it)}" }) }
                                    }.start()
                                }.setNegativeButton("Cancel", null).show()
                        }
                    }
                }.start()
            }
        }
        out += smallButton("Fixed by Training Today") { FixedActivity.open(this) }
        return out
    }

    // ---------------------------------------------------------------- Run windows

    private var rwLocLabel: TextView? = null
    private var rwKeyLabel: TextView? = null
    private var rwCalls: TextView? = null
    private var rwStatus: TextView? = null

    private var gymKeyLabel: TextView? = null
    private var gymStatus: TextView? = null
    private fun gymSay(t: String) { gymStatus?.text = t }
    private fun stepsSub(): String = when (StepsCheckRun.status(this)) {
        HcStepsSource.Status.OK -> "Check Steps on · Health Connect: Steps (read)"
        HcStepsSource.Status.NO_PERMISSION -> "Health Connect: allow Steps to check them"
        HcStepsSource.Status.UNAVAILABLE -> "Health Connect isn't available"
        null -> "Check Steps against Garmin (Health Connect)"
    }

    /** Settings → Steps: the walk-from-steps lower-number switch, the 21:00 check, Health Connect's status and Allow Steps. */
    private fun stepsViews(): List<View> {
        val d = resources.displayMetrics.density
        val out = ArrayList<View>()
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        row2(box, "Walk from steps uses the lower number", "When Health Connect's count differs from intervals.icu's, the walk from steps (card, travel auto-add at 21:00, notices) uses the lower one. Never raised.",
            StepsCheckRun.useLower(this)) { StepsCheckRun.setUseLower(this, it) }
        row2(box, "Check every day at 21:00", "One notice when a day of the last 7 is off by 1,000+ steps (quiet hours and the last days before a race respected). Nothing is written until you tap Fix.",
            StepsCheckRun.dailyCheck(this)) { StepsCheckRun.setDailyCheck(this, it) }
        out += box
        val status = TextView(this).apply { setTextColor(0xFF9AA3B2.toInt()); textSize = 13f; setPadding(0, (10 * d).toInt(), 0, 0); text = "Health Connect: checking…" }
        out += status
        fun show() {
            val app = applicationContext
            Thread {
                StepsCheckRun.refresh(app)
                val st = StepsCheckRun.status(app)
                val n = StepsCheckRun.days(app).size
                val garmin = StepsCheckRun.days(app).values.any { it.garmin }
                runOnUiThread {
                    status.text = "Health Connect: " + when (st) {
                        HcStepsSource.Status.OK -> if (n == 0) "Steps allowed (read) · no step data yet" else "Steps allowed (read) · $n days · from ${if (garmin) "Garmin Connect" else "all sources (no Garmin data)"}"
                        HcStepsSource.Status.NO_PERMISSION -> "Steps not allowed yet"
                        HcStepsSource.Status.UNAVAILABLE -> "not available on this phone"
                        null -> "couldn't be read"
                    }
                    status.setTextColor(if (st == HcStepsSource.Status.OK && n > 0) 0xFF3DD68C.toInt() else 0xFFFFC53D.toInt())
                }
            }.start()
        }
        show()
        out += smallButton("Allow Steps") { if (!StepsCheckRun.request(this)) android.widget.Toast.makeText(this, HcAsk.failText(), android.widget.Toast.LENGTH_LONG).show() }
        out += note("Garmin Connect → Settings → Connected Apps → Health Connect → Steps on. Training Today only reads Steps from Health Connect; it never writes there. The steps of a day in intervals.icu change only when you tap Fix on Streaks › Steps (Undo any time).")
        return out
    }

    private fun gymSub(): String = if (GymHours.Store.needsSetup(this)) "⚠ Set your gym names and hours" else if (SecureKey.hasHevy(this)) "Hevy key saved · ${GymStore.defaultGymName(this)}" else "Hevy key, gym, one-time setup"

    /** Settings → Gym: the Hevy key (its own encrypted slot), the default gym, and the two one-time buttons (both ask before writing). */
    private fun gymViews(): List<View> {
        val d = resources.displayMetrics.density
        fun head(t: String) = TextView(this).apply { text = t.uppercase(); setTextColor(0xFF9AA3B2.toInt()); textSize = 11f; letterSpacing = 0.08f; setPadding(0, (16 * d).toInt(), 0, 0) }
        val out = ArrayList<View>()
        gymStatus = TextView(this).apply { setTextColor(0xFF3DD68C.toInt()); textSize = 13f; setPadding(0, (8 * d).toInt(), 0, 0) }
        out += head("Gyms")
        out += GymSettings.block(this)
        out += head("Warm-up sets and plates")
        out += WarmupSettings.block(this)
        out += head("Hevy API key")
        gymKeyLabel = TextView(this).apply { setTextColor(0xFFF2F4F8.toInt()); textSize = 14.5f; setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt()) }
        out += gymKeyLabel!!
        val keyField = EditText(this).apply {
            hint = "Paste your Hevy key"; setTextColor(0xFFF2F4F8.toInt()); setHintTextColor(0xFF6B7386.toInt()); textSize = 15f
            setBackgroundResource(R.drawable.input_bg); isSingleLine = true
            setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        out += keyField
        fun refresh() { gymKeyLabel?.text = SecureKey.maskedHevy(this)?.let { "Hevy key: $it" } ?: "No Hevy key saved. The calendar still works from intervals.icu." }
        out += smallButton("Save key") {
            val v = Gym.cleanHevyKey(keyField.text.toString())
            if (v.isEmpty()) gymSay("Paste the key first.")
            else if (SecureKey.saveHevy(this, v)) { keyField.setText(""); refresh(); gymSay("✓ Key saved (encrypted on this phone). Fetching…"); GymSync.refreshAsync(this) { e -> runOnUiThread { gymSay(if (e == null) "✓ Hevy and intervals.icu loaded" else "Couldn't load: $e") } } }
            else gymSay("This phone couldn't store the key securely, so it was not saved.")
        }
        out += smallButton("Test key") {
            val k = Gym.cleanHevyKey(keyField.text.toString()).ifEmpty { SecureKey.loadHevy(this).orEmpty() }
            if (k.isEmpty()) gymSay("Paste or save a key first.")
            else { gymSay("Testing…"); Thread { val m = try { "✓ Hevy accepted the key (${HevyApi(k).workoutCount()} workout pages)" } catch (e: Exception) { e.message ?: "Failed" }; runOnUiThread { gymSay(m) } }.start() }
        }
        out += smallButton("Remove key") { SecureKey.removeHevy(this); keyField.setText(""); refresh(); gymSay("Key removed.") }
        out += note("The key is stored encrypted with its own Android Keystore key, left out of backups and logs, and sent only to api.hevyapp.com. It is a UUID: keep the hyphens.")
        out += head("Default gym")
        val gymRow = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; setPadding(0, (8 * d).toInt(), 0, 0) }
        fun gymChips() {
            gymRow.removeAllViews()
            for (g in GymHours.GYMS) gymRow.addView(TextView(this).apply {
                text = GymHours.Store.name(this@SetupActivity, g); textSize = 14f; setTextColor(if (GymStore.defaultGym(this@SetupActivity) == g) 0xFFF2F4F8.toInt() else 0xFF9AA3B2.toInt())
                setBackgroundResource(if (GymStore.defaultGym(this@SetupActivity) == g) R.drawable.chip_on else R.drawable.chip_off)
                gravity = android.view.Gravity.CENTER; setPadding((16 * d).toInt(), (9 * d).toInt(), (16 * d).toInt(), (9 * d).toInt())
                setOnClickListener { GymStore.setDefaultGym(this@SetupActivity, g); gymChips() }
            }, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = (8 * d).toInt() })
        }
        gymChips()
        out += gymRow
        out += head("Muscle group aims (sets per week)")
        for (g in GymOverload.Group.entries) {
            val row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, (8 * d).toInt(), 0, 0) }
            val value = TextView(this).apply { setTextColor(0xFFF2F4F8.toInt()); textSize = 16f; gravity = android.view.Gravity.CENTER; minWidth = (56 * d).toInt() }
            fun show() { value.text = "${GymStore.muscleAim(this@SetupActivity, g)}" }
            fun btn(t: String, delta: Int) = TextView(this).apply {
                text = t; textSize = 18f; setTextColor(0xFF4EA1FF.toInt()); gravity = android.view.Gravity.CENTER; setBackgroundResource(R.drawable.chip_off)
                setOnClickListener { GymStore.setMuscleAim(this@SetupActivity, g, GymStore.muscleAim(this@SetupActivity, g) + delta); show() }
            }
            row.addView(TextView(this).apply { text = g.label; setTextColor(0xFFF2F4F8.toInt()); textSize = 14.5f }, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(btn("−", -1), android.widget.LinearLayout.LayoutParams((40 * d).toInt(), (36 * d).toInt()))
            row.addView(value)
            row.addView(btn("+", 1), android.widget.LinearLayout.LayoutParams((40 * d).toInt(), (36 * d).toInt()))
            show()
            out += row
        }
        out += note("The gym page's Muscle groups card compares each group's sets per week (work sets, iso holds and warm-ups all count) for a month with these aims. Defaults: quads 14, hamstrings 12, glutes 8, calves 8, back 10, chest 8, shoulders 6, core 6, biceps 8, triceps 8.")
        out += head("One-time setup")
        out += smallButton("Set up Hevy routines") { GymSetup.hevy(GymUi(this)) { gymSay(it) } }
        out += note("Shows what it will create first: a Hevy folder \"Current\" with an Isometric routine per gym (named after your gyms above) and four Compound routines. Your logged workouts and your own routines are never changed.")
        out += smallButton("Convert intervals gym events") { GymSetup.convert(GymUi(this)) { gymSay(it) } }
        out += note("Shows every change first: your Gym#1 events are renamed in place (Gym · Isometric, or Gym · Compound · Squat / Deadlift / Press / Bench on SubT, TT and Long days) with a description and planned load, and missing compound days are added. Nothing is deleted. Undo is on the Gym tab.")
        out += smallButton("Fill missing loads on past activities") { HistoryFillUi.again(this, { gymSay(it) }) }
        out += note("Looks through your whole intervals.icu history and lists what it would fill first (only activities with load 0 or missing; runs, rides, walks and hikes are never touched). Each change can be undone.")
        out += smallButton("Check Hevy days missing in intervals.icu") { HevyGaps.check(this) { gymSay(it) } }
        out += note("Read-only: lists Hevy gym sessions whose day has no gym activity in intervals.icu. Nothing is written.")
        out += smallButton("Fixed by Training Today") { FixedActivity.open(this) }
        out += note("Every write the app made in intervals.icu, newest first, with before → after and Undo.")
        out += gymStatus!!
        refresh()
        return out
    }

    private fun rwSub(): String {
        val s = RwStore.load(this)
        return if (s.lat == null || s.lon == null) "⚠ Set your location" else (s.place.ifBlank { "Location set" }) + if (SecureKey.has(this)) " · Rainbow key saved" else " · no Rainbow key"
    }

    private fun rwLocText(): String {
        val s = RwStore.loadHome(this)
        val lat = s.lat; val lon = s.lon
        if (lat == null || lon == null) return "No location set yet."
        return (s.place.ifBlank { "Location" }) + String.format(java.util.Locale.US, " (%.3f, %.3f)", lat, lon)
    }

    private fun rwSay(t: String) { rwStatus?.text = t }

    private fun rwRefreshLabels() {
        rwLocLabel?.text = rwLocText()
        rwKeyLabel?.text = SecureKey.masked(this)?.let { "Rainbow key: $it" } ?: "No Rainbow key saved (optional: the other sources still work)."
        rwCalls?.text = "Rainbow calls this month: ${RwStore.callsThisMonth(this)} of 10,000 (free plan)"
    }

    private fun applyLocation(lat: Double, lon: Double, place: String) {
        RwStore.setLocation(this, lat, lon, place)
        RunWindowSchedule.ensure(this)
        rwRefreshLabels()
        rwSay("Location saved. Fetching the forecast…")
        RunWindows.refreshAsync(this, manual = true) { rep ->
            rwSay(if (rep.anyOk) "✓ Forecast loaded (" + rep.ok.joinToString(", ") + ")" + (if (rep.failed.isEmpty()) "" else "; skipped: " + rep.failed.joinToString(", ")) else "Couldn't load the forecast: " + rep.failed.joinToString(", "))
            rwRefreshLabels()
        }
    }

    /** Last known coarse position, else one network fix. Foreground only: nothing runs in the background. */
    @Suppress("MissingPermission", "DEPRECATION")
    private fun useMyLocation() {
        val lm = getSystemService(android.location.LocationManager::class.java)
        if (lm == null) { rwSay("This phone has no location service."); return }
        var best: android.location.Location? = null
        for (p in listOf(android.location.LocationManager.NETWORK_PROVIDER, android.location.LocationManager.PASSIVE_PROVIDER)) {
            val l = runCatching { lm.getLastKnownLocation(p) }.getOrNull() ?: continue
            val b = best
            if (b == null || l.time > b.time) best = l
        }
        val known = best
        if (known != null) { applyLocation(known.latitude, known.longitude, "Current location"); return }
        val provider = android.location.LocationManager.NETWORK_PROVIDER
        if (!runCatching { lm.isProviderEnabled(provider) }.getOrDefault(false)) { rwSay("Turn location on in Android's settings, then tap again."); return }
        rwSay("Getting your location…")
        val listener = object : android.location.LocationListener {
            override fun onLocationChanged(location: android.location.Location) { runOnUiThread { applyLocation(location.latitude, location.longitude, "Current location") } }
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        runCatching { lm.requestSingleUpdate(provider, listener, android.os.Looper.getMainLooper()) }
            .onFailure { rwSay("Couldn't get your location. Type a place instead.") }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        CalBusy.answered(this, requestCode, grantResults) { redrawCal() }
        // Android 14+: Health Connect's Steps permission is answered here
        if (requestCode == StepsCheckRun.REQ_STEPS) { sectionOpen["steps"] = true; recreate(); return }
        if (StayFix.onResult(this, requestCode, grantResults)) return
        if (requestCode == REQ_LOC) {
            if (grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) useMyLocation()
            else rwSay("No location permission. Type a place or lat, lon instead.")
        }
    }

    private fun runWindowViews(): List<View> {
        val d = resources.displayMetrics.density
        fun head(t: String) = TextView(this).apply {
            text = t.uppercase(); setTextColor(0xFF9AA3B2.toInt()); textSize = 11f; letterSpacing = 0.08f; setPadding(0, (16 * d).toInt(), 0, 0)
        }
        fun field(hint: String, password: Boolean) = EditText(this).apply {
            this.hint = hint; setTextColor(0xFFF2F4F8.toInt()); setHintTextColor(0xFF6B7386.toInt()); textSize = 15f
            setBackgroundResource(R.drawable.input_bg); isSingleLine = true
            setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
            inputType = if (password) android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD else android.text.InputType.TYPE_CLASS_TEXT
        }
        val out = ArrayList<View>()
        rwStatus = TextView(this).apply { setTextColor(0xFF3DD68C.toInt()); textSize = 13f; setPadding(0, (8 * d).toInt(), 0, 0) }

        // ---- location
        out += head("Location")
        rwLocLabel = TextView(this).apply { setTextColor(0xFFF2F4F8.toInt()); textSize = 14.5f; setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt()) }
        out += rwLocLabel!!
        val place = field("Address, place, ZIP / PIN code, or lat, lon", false)
        out += place
        out += smallButton("Set location") {
            val raw = place.text.toString().trim()
            val c = Weather.parseCoords(raw)
            if (raw.isEmpty()) rwSay("Type a place or lat, lon first.")
            else if (c != null) applyLocation(c.first, c.second, "")
            else if (Regex("\\d").containsMatchIn(raw) && Regex("[°NSEWnsew]").containsMatchIn(raw)) rwSay("Couldn't read those coordinates. Try e.g. 39.95, -75.20")
            else {
                rwSay("Searching for “$raw”…")
                Thread {
                    val found = runCatching { LocPrompt.search(this, raw) }.getOrDefault(emptyList())
                    runOnUiThread {
                        when {
                            found.isEmpty() -> rwSay("No place found for “$raw”. Try a fuller address, a ZIP / PIN code, or lat, lon.")
                            found.size == 1 -> applyLocation(found[0].lat, found[0].lon, found[0].label)
                            else -> android.app.AlertDialog.Builder(this)
                                .setTitle("Which one?")
                                .setItems(found.map { it.label }.toTypedArray()) { _, i -> applyLocation(found[i].lat, found[i].lon, found[i].label) }
                                .setNegativeButton("Cancel", null)
                                .show()
                        }
                    }
                }.start()
            }
        }
        out += smallButton("Use where I am now") {
            if (checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED) useMyLocation()
            else requestPermissions(arrayOf(android.Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOC)
        }
        out += note("Android asks first, and offers \"Only this time\". The app never reads your location in the background; the position is stored on this phone and sent only to the weather services as coordinates.")
        out += LiveLocUi.views(this)   // "Use live location now": a temporary override, also during a trip

        // ---- running hours
        // ---- location check when the app opens
        out += head("Ask to check location")
        val askRow = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(0, (8 * d).toInt(), 0, 0) }
        val askChips = AskMode.entries.map { TextView(this) }
        fun paintAsk() {
            val cur = LocState.mode(this)
            askChips.forEachIndexed { i, tv ->
                val sel = AskMode.entries[i] == cur
                tv.setBackgroundResource(if (sel) R.drawable.chip_on else R.drawable.chip_off)
                tv.setTextColor(if (sel) 0xFFF2F4F8.toInt() else 0xFF9AA3B2.toInt())
            }
        }
        askChips.forEachIndexed { i, tv ->
            tv.apply {
                text = AskMode.entries[i].label; textSize = 14f; gravity = android.view.Gravity.CENTER
                setPadding((8 * d).toInt(), (9 * d).toInt(), (8 * d).toInt(), (9 * d).toInt())
                setOnClickListener { LocState.setMode(this@SetupActivity, AskMode.entries[i]); paintAsk() }
            }
            askRow.addView(tv, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (i > 0) topMargin = (6 * d).toInt() })
        }
        paintAsk()
        out += askRow
        out += note("When you open the app it can ask to compare where you are with the saved location, so run windows follow you. It asks first (Android then gives a one-time permission), reads one approximate fix and never tracks you in the background. A new time zone makes it ask at once, in the first two modes.")

        out += head("Running hours")
        val modeRow = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; setPadding(0, (8 * d).toInt(), 0, 0) }
        val customBox = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        val modeChips = listOf("Auto (daylight)", "Custom").map { TextView(this) }
        fun timeChip(key: String, def: Int): TextView = TextView(this).apply {
            textSize = 14f; setTextColor(0xFF4EA1FF.toInt()); setBackgroundResource(R.drawable.chip_off); gravity = android.view.Gravity.CENTER
            setPadding((12 * d).toInt(), (6 * d).toInt(), (12 * d).toInt(), (6 * d).toInt())
            fun paint() { text = NotifySettings.fmt(getSharedPreferences("training_widget", MODE_PRIVATE).getInt(key, def)) }
            paint()
            setOnClickListener {
                val cur = getSharedPreferences("training_widget", MODE_PRIVATE).getInt(key, def)
                android.app.TimePickerDialog(this@SetupActivity, { _, h, m -> RwStore.putInt(this@SetupActivity, key, h * 60 + m); paint() }, cur / 60, cur % 60, true).show()
            }
        }
        fun hoursRow(title: String, kf: String, df: Int, kt: String, dt: Int) = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, (8 * d).toInt(), 0, 0)
            addView(TextView(this@SetupActivity).apply { text = title; setTextColor(0xFFF2F4F8.toInt()); textSize = 14.5f }, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(timeChip(kf, df))
            addView(TextView(this@SetupActivity).apply { text = "  –  "; setTextColor(0xFF9AA3B2.toInt()) })
            addView(timeChip(kt, dt))
        }
        val dflt = RwSettings()
        customBox.addView(hoursRow("Summer (Apr–Oct)", RwStore.K_S_FROM, dflt.summerFrom, RwStore.K_S_TO, dflt.summerTo))
        customBox.addView(hoursRow("Winter (Nov–Mar)", RwStore.K_W_FROM, dflt.winterFrom, RwStore.K_W_TO, dflt.winterTo))
        fun paintMode() {
            val auto = RwStore.loadHome(this).auto
            modeChips.forEachIndexed { i, tv ->
                val sel = (i == 0) == auto
                tv.setBackgroundResource(if (sel) R.drawable.chip_on else R.drawable.chip_off)
                tv.setTextColor(if (sel) 0xFFF2F4F8.toInt() else 0xFF9AA3B2.toInt())
            }
            customBox.visibility = if (auto) View.GONE else View.VISIBLE
        }
        modeChips.forEachIndexed { i, tv ->
            tv.apply {
                text = if (i == 0) "Auto (daylight)" else "Custom"; textSize = 14f; gravity = android.view.Gravity.CENTER
                setPadding((8 * d).toInt(), (9 * d).toInt(), (8 * d).toInt(), (9 * d).toInt())
                setOnClickListener { RwStore.putBool(this@SetupActivity, RwStore.K_AUTO, i == 0); paintMode() }
            }
            modeRow.addView(tv, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = (8 * d).toInt() })
        }
        paintMode()
        out += modeRow
        out += customBox
        out += note("Auto runs from 30 minutes before sunrise to 30 minutes after sunset. Night windows are only used when nothing fits in daylight.")

        // ---- rules
        out += head("Your rules")
        fun stepper(label: String, help: String, get: () -> Double, set: (Double) -> Unit, min: Double, max: Double, step: Double, unit: String, decimals: Int = 0, show: ((Double) -> String)? = null): View {
            val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(0, (10 * d).toInt(), 0, 0) }
            val row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            val value = TextView(this).apply { setTextColor(0xFFF2F4F8.toInt()); textSize = 16f; gravity = android.view.Gravity.CENTER; minWidth = (72 * d).toInt() }
            fun refresh() { value.text = show?.invoke(get()) ?: (String.format(java.util.Locale.US, "%.${decimals}f", get()) + unit) }
            fun btn(t: String, delta: Double) = TextView(this).apply {
                text = t; textSize = 18f; setTextColor(0xFF4EA1FF.toInt()); gravity = android.view.Gravity.CENTER
                setBackgroundResource(R.drawable.chip_off)
                setOnClickListener { set((Math.round((get() + delta) * 100.0) / 100.0).coerceIn(min, max)); refresh() }
            }
            row.addView(TextView(this).apply { text = label; setTextColor(0xFFF2F4F8.toInt()); textSize = 14.5f },
                android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(btn("−", -step), android.widget.LinearLayout.LayoutParams((40 * d).toInt(), (36 * d).toInt()))
            row.addView(value)
            row.addView(btn("+", step), android.widget.LinearLayout.LayoutParams((40 * d).toInt(), (36 * d).toInt()))
            refresh()
            box.addView(row)
            box.addView(note(help))
            return box
        }
        val c = this
        out += stepper("UV without cloud", "UV up to this is fine under any sky.",
            { RwStore.load(c).uvFree }, { RwStore.putFloat(c, RwStore.K_UV_FREE, it) }, 0.0, 3.0, 0.1, "", 1)
        out += stepper("Cloud needed above that", "Between that UV and the max below, an hour only counts as runnable with at least this much cloud.",
            { RwStore.load(c).uvCloud }, { RwStore.putFloat(c, RwStore.K_UV_CLOUD, it) }, 0.0, 100.0, 5.0, "%")
        out += stepper("Max UV (even under cloud)", "Above this UV an hour is never runnable, whatever the cloud.",
            { RwStore.load(c).uvLimit }, { RwStore.putFloat(c, RwStore.K_UV, it) }, 0.5, 11.0, 0.5, "", 1)
        // Temperatures are shown and stepped in whole °F (°C in brackets); the stored rule stays in °C.
        out += stepper("Hot (Nov–Mar)", "Colours an hour as hot. In March it also rules out SubT and TT; November to February, and on any trip, heat never does.",
            { Fmt.cToF(RwStore.load(c).hotWinter) }, { RwStore.putFloat(c, RwStore.K_HOT_W, Fmt.thresholdStoreC(it)) }, 46.0, 86.0, 1.0, "°F", show = Fmt::thresholdText)
        out += stepper("Hot (Apr–Oct)", "From this temperature an hour counts as hot, and SubT and TT are ruled out. Never on a trip.",
            { Fmt.cToF(RwStore.load(c).hotSummer) }, { RwStore.putFloat(c, RwStore.K_HOT_S, Fmt.thresholdStoreC(it)) }, 50.0, 95.0, 1.0, "°F", show = Fmt::thresholdText)
        out += stepper("Cold", "Below this an hour counts as cold (feels-like is used below 41°F (5°C) and above 77°F (25°C)).",
            { Fmt.cToF(RwStore.load(c).cold) }, { RwStore.putFloat(c, RwStore.K_COLD, Fmt.thresholdStoreC(it)) }, 14.0, 54.0, 1.0, "°F", show = Fmt::thresholdText)
        out += stepper("Humid (dew point)", "At or above this dew point the air counts as humid.",
            { Fmt.cToF(RwStore.load(c).humid) }, { RwStore.putFloat(c, RwStore.K_HUMID, Fmt.thresholdStoreC(it)) }, 46.0, 75.0, 1.0, "°F", show = Fmt::thresholdText)
        out += stepper("Buffer", "Added to the run's planned length: warm-up, getting ready, shoes on.",
            { RwStore.load(c).bufferMin.toDouble() }, { RwStore.putInt(c, RwStore.K_BUFFER, it.toInt()) }, 0.0, 90.0, 5.0, " min")

        // ---- Rainbow key
        out += head("Rainbow API key")
        rwKeyLabel = TextView(this).apply { setTextColor(0xFFF2F4F8.toInt()); textSize = 14.5f; setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt()) }
        out += rwKeyLabel!!
        val keyField = field("Paste your Rainbow key", true)
        out += keyField
        out += smallButton("Save key") {
            val v = SecureKey.clean(keyField.text.toString())
            if (v.isEmpty()) rwSay("Paste the key first.")
            else if (SecureKey.save(this, v)) {
                keyField.setText("")
                rwRefreshLabels(); rwSay("✓ Key saved (encrypted on this phone). Fetching…")
                RunWindows.refreshAsync(this, manual = true) { rep -> rwSay(if (rep.anyOk) "✓ Updated" + (if (rep.failed.isEmpty()) "" else "; skipped: " + rep.failed.joinToString(", ")) else "Couldn't load: " + rep.failed.joinToString(", ")); rwRefreshLabels() }
            } else rwSay("This phone couldn't store the key securely, so it was not saved.")
        }
        out += smallButton("Test key") {
            val typed = SecureKey.clean(keyField.text.toString())
            val k = typed.ifEmpty { SecureKey.load(this).orEmpty() }
            if (k.isEmpty()) rwSay("Paste or save a key first.")
            else {
                rwSay("Testing…")
                Thread {
                    val msg = WeatherApi.testKey(this, k)
                    runOnUiThread { rwSay(msg); rwRefreshLabels() }
                }.start()
            }
        }
        out += smallButton("Remove key") {
            SecureKey.remove(this)
            RwStore.drop(this, "rainbow"); RwStore.drop(this, "nowcast")
            keyField.setText("")
            rwRefreshLabels(); rwSay("Key removed.")
        }
        rwCalls = TextView(this).apply { setTextColor(0xFF9AA3B2.toInt()); textSize = 13f; setPadding(0, (8 * d).toInt(), 0, 0) }
        out += rwCalls!!
        out += note("The key is stored encrypted with an Android Keystore key, left out of backups and logs, and sent only to api.rainbow.ai. Rainbow's free plan allows 10,000 calls a month; the app uses about 2 per refresh.")
        out += rwStatus!!
        rwRefreshLabels()
        return out
    }

    override fun onResume() {
        super.onResume()
        showBatteryStatus()
    }

    /** Samsung/Android battery saving can stop the daily refresh; offer the one-tap exemption. */
    private fun showBatteryStatus() {
        val tv = findViewById<TextView>(R.id.battery_status)
        if (DailyRefresh.batteryUnrestricted(this)) {
            tv.text = "✓ Background refresh allowed: widgets update hourly and every morning"
            tv.setTextColor(0xFF3DD68C.toInt()); tv.setOnClickListener(null)
        } else {
            tv.text = "⚠ Battery saving may stop widgets refreshing on their own. Tap to allow background refresh."
            tv.setTextColor(0xFFFFC53D.toInt())
            tv.setOnClickListener {
                runCatching {
                    startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName")))
                }.onFailure { startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
        }
    }

    /** "Send to intervals.icu": one button per value you entered, each confirming before it writes. */
    private fun buildSyncButtons() {
        val box = findViewById<android.widget.LinearLayout>(R.id.sync_buttons)
        box.removeAllViews()
        val creds = Prefs.credentials(this)
        val snap = Prefs.snapshot(this)
        val today = java.time.LocalDate.now().toString()
        val todayIcu = snap?.days?.lastOrNull()?.takeIf { it.date == today }
        data class Item(val label: String, val mine: String?, val theirs: String, val send: (IcuApi) -> Unit)
        val items = listOf(
            Item("Weight", Prefs.weightOverride(this)?.let { String.format(java.util.Locale.US, "%.1f kg", it) }, snap?.weight?.let { "%.1f kg".format(it) } ?: "none") { api ->
                api.updateWellness(today, org.json.JSONObject().put("weight", Prefs.weightOverride(this))) },
            Item("Resting HR", Prefs.rhrOverride(this)?.let { "${it.roundToInt()} bpm" }, todayIcu?.rhr?.let { "${it.roundToInt()} bpm" } ?: "none") { api ->
                api.updateWellness(today, org.json.JSONObject().put("restingHR", Prefs.rhrOverride(this)!!.roundToInt())) },
            Item("HRV", Prefs.hrvOverride(this)?.let { "${it.roundToInt()} ms" }, todayIcu?.hrv?.let { "${it.roundToInt()} ms" } ?: "none") { api ->
                api.updateWellness(today, org.json.JSONObject().put("hrv", Prefs.hrvOverride(this)!!)) },
            Item("FTP", Prefs.cpOverride(this)?.let { "${it.roundToInt()} W" }, snap?.runFtp?.let { "${it.roundToInt()} W" } ?: "none") { api ->
                api.updateRunFtp(Prefs.cpOverride(this)!!.roundToInt()) },
        )
        for (it in items) {
            if (it.mine == null) continue
            val inSync = it.mine == it.theirs || sentToday["${today}|${it.label}"] == it.mine
            if (inSync) {
                box.addView(TextView(this).apply {
                    text = "✓ ${it.label} ${it.mine}: in sync with intervals.icu"
                    setTextColor(0xFF3DD68C.toInt()); textSize = 14f
                    setPadding(0, (8 * resources.displayMetrics.density).toInt(), 0, 0)
                })
                continue
            }
            val b = Button(this).apply {
                text = "Send ${it.label}: ${it.theirs} → ${it.mine}"
                isAllCaps = false
                setTextColor(0xFFF2F4F8.toInt())
                setBackgroundResource(R.drawable.input_bg)
            }
            b.setOnClickListener { _ ->
                if (creds == null) { findViewById<TextView>(R.id.status).text = "Connect intervals.icu first."; return@setOnClickListener }
                android.app.AlertDialog.Builder(this)
                    .setTitle("Change ${it.label} in intervals.icu?")
                    .setMessage("intervals.icu now: ${it.theirs}\nNew value: ${it.mine}" + if (it.label == "FTP") "\n\nThis changes your Run FTP setting and the power zones based on it." else "\n\nThis is written to today's wellness entry.")
                    .setPositiveButton("Send") { _, _ ->
                        Thread {
                            val r = runCatching { PreviewAsk.check(this); it.send(IcuApi(creds)) }
                            runOnUiThread {
                                findViewById<TextView>(R.id.status).text = r.fold({ _ -> "✓ ${it.label} updated in intervals.icu" }, { e -> "Couldn't update ${it.label}: ${ErrText.shown("SetupActivity", e)}" })
                                if (r.isSuccess) {
                                    sentToday["${today}|${it.label}"] = it.mine
                                    buildSyncButtons()
                                    Refresh.now(this, replace = true)
                                }
                            }
                        }.start()
                    }
                    .setNegativeButton("Cancel", null).show()
            }
            box.addView(b, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (6 * resources.displayMetrics.density).toInt() })
        }
        if (box.childCount == 0) box.addView(TextView(this).apply {
            text = "Enter a value under Your numbers to get a send button here."; setTextColor(0xFF6B7386.toInt()); textSize = 12.5f
        })
    }

    /** Parses and stores the "Your numbers" fields; blank = automatic, unparseable = left unchanged. */
    private fun saveNumbers() {
        fun txt(id: Int) = findViewById<EditText>(id).text.toString().trim()
        fun num(id: Int) = txt(id).replace(',', '.').toDoubleOrNull()
        fun time(id: Int): Double? {
            val p = txt(id).split(":").mapNotNull { it.trim().toIntOrNull() }
            return when (p.size) { 2 -> p[0] * 60.0 + p[1]; 3 -> p[0] * 3600.0 + p[1] * 60 + p[2]; else -> null }
        }
        if (txt(R.id.num_weight).isEmpty()) Prefs.setWeightOverride(this, null) else num(R.id.num_weight)?.takeIf { it in 30.0..200.0 }?.let { Prefs.setWeightOverride(this, it) }
        if (txt(R.id.num_cp).isEmpty()) Prefs.setCpOverride(this, null) else num(R.id.num_cp)?.takeIf { it in 80.0..700.0 }?.let { Prefs.setCpOverride(this, it) }
        if (txt(R.id.num_rhr).isEmpty()) Prefs.setRhrOverride(this, null) else num(R.id.num_rhr)?.takeIf { it in 25.0..120.0 }?.let { Prefs.setRhrOverride(this, it) }
        if (txt(R.id.num_hrv).isEmpty()) Prefs.setHrvOverride(this, null) else num(R.id.num_hrv)?.takeIf { it in 5.0..300.0 }?.let { Prefs.setHrvOverride(this, it) }
        if (txt(R.id.num_subt).isEmpty()) Prefs.setSubtOverride(this, null) else time(R.id.num_subt)?.takeIf { it in 150.0..480.0 }?.let { Prefs.setSubtOverride(this, it / 60) }
        for ((id, key) in listOf(R.id.num_pb5 to "5k", R.id.num_pb10 to "10k", R.id.num_pbhm to "hm")) {
            if (txt(id).isEmpty()) Prefs.setManualPb(this, key, null) else time(id)?.let { Prefs.setManualPb(this, key, it) }
        }
    }

    private fun radio(label: String) = RadioButton(this).apply {
        id = View.generateViewId()
        text = label
        setTextColor(0xFFF2F4F8.toInt())
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        val pad = (6 * resources.displayMetrics.density).roundToInt()
        setPadding(paddingLeft + pad, pad, pad, pad)
    }

    private fun resultIntent() = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
}
