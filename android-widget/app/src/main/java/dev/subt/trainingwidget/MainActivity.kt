package dev.subt.trainingwidget

import android.app.Activity
import android.app.DatePickerDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.content.SharedPreferences
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.ScrollView
import android.widget.TextView
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The app: a home screen showing the full widget at full-screen size, plus one screen each for
 * This week, Race, Recovery and SubT. Each screen is the matching widget rendered large, so the
 * app and the home-screen widgets always look the same. Today and Recovery get period chips;
 * Week can step through weeks / months or show 3 months, 6 months or a custom range.
 */
class MainActivity : Activity() {

    /** [inBar] tabs sit in the bottom bar (order: [TabBar.ORDER]); the others are in ☰ More. */
    private enum class Tab(val icon: String, val label: String, val title: String) {
        HOME("◉", "Today", "Training Today"),
        WEEK("▥", "Week", "Training load"),
        PLAN("☑", "Plan", "Plan"),
        COACH("◎", "Wattson", "Wattson"),
        STREAKS("✦", "Streaks", "Streaks"),
        SUBT("⏱", "SubT", "SubT & sub-3"),
        POWER("ϟ", "Power", "Power"),
        RACE("⚑", "Race", "Race"),
        RECOVERY("♥", "Recovery", "Recovery");
        val inBar: Boolean get() = TabBar.inBar(name)
    }

    private enum class RangeMode(val label: String) {
        WEEK("Week"), MONTH("Month"), M3("3 months"), M6("6 months"), CUSTOM("Custom…")
    }

    private var tab = Tab.HOME
    private var layoutRetries = 0
    /** Today's Fitness chart card: 0 = the chart itself, 1… = the what-if pages (swipe left). */
    private var whatIfPage = 0
    /** When each background load last failed: no automatic retry for 5 minutes (stops offline retry loops). */
    private val failedAt = mutableMapOf<String, Long>()
    private val ZC_SUBT = 0xFFFFC53D.toInt()
    private val ZC_EASY = 0xFF3DD68C.toInt()
    private val ZC_LONG = 0xFF4EA1FF.toInt()
    private val ZC_BAND = 0xFFFF9F5A.toInt()
    private var longBandsOpen = false
    /** Day (yyyy-MM-dd) picked by tapping the week chart; its category split shows under the chart. */
    private var selectedDay: String? = null
    /** Which Week-screen chart the selected day was tapped in ("load", "time" or "dist"): its detail panel sits under that chart. */
    private var selectedSrc = "load"
    private lateinit var content: FrameLayout
    private lateinit var controls: HorizontalScrollView
    private lateinit var chips: LinearLayout
    private val tabViews = mutableMapOf<Tab, TextView>()
    private var menuView: TextView? = null

    // Week screen state
    private var mode = RangeMode.WEEK
    private var offset = 0
    /** The Week tab's "Build" page (mileage steps) instead of a period chart. */
    private var buildOpen = false
    private val buildUi: BuildUi by lazy {
        BuildUi(this, { content.post { drawContent() } }, {
            rangeCache.clear()
            Refresh.now(this, replace = true)
        })
    }
    private var customStart: LocalDate? = null
    private var customEnd: LocalDate? = null
    private val rangeCache = mutableMapOf<String, List<Workout>>()
    private val loading = mutableSetOf<String>()
    private var rangeError: String? = null
    private var raceIndex = 0
    private var racePast = false
    private val zonesLoading = mutableSetOf<String>()
    private val zonesLoaded = mutableSetOf<String>()
    private var histLoading = false
    private var histError: String? = null

    // SubT sub-screens
    private enum class SubtView(val label: String) { GOAL("Goal"), PACE("Pace"), ANALYSIS("Analysis"), FORECAST("Sub-3 forecast"), PLAN("Sub-3 plan") }
    private var subtView = SubtView.PACE
    private var powerView = 0

    // Streak calendar
    private var calendarOpen = false
    private var stepsOpen = false
    private var calendarMulti = true
    /** Hidden: long-press the Multi-year chip to cycle 1-, 2- and 5-year blocks. */
    private var calendarBlock = 1
    private var calendarYear = LocalDate.now().year
    private var histLongLoading = false
    private var histLongError: String? = null
    /** Years the last full-history load couldn't read (their cached days are kept). */
    private var histLongUnread: List<Int> = emptyList()
    private var repsLoading = false
    private var repsError: String? = null

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "snapshot") rangeCache.clear()
        if (key == "snapshot" || key == "subt" || key == "refreshing_since" || key == "error") {
            content.post { drawContent() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        content = findViewById(R.id.content)
        controls = findViewById(R.id.controls)
        chips = findViewById(R.id.chips)
        Prefs.buildHidden(this)
        // Wattson: extra data from a finished run still waiting to go to intervals.icu
        runCatching { if (WattsonUpload.waiting(this)) WattsonUpload.enqueue(this) }
        // bedtime reminders before an early run (21:00–01:00)
        runCatching { SleepNudge.schedule(this) }
        savedInstanceState?.let { b ->
            b.getString("tab")?.let { name -> Tab.entries.firstOrNull { it.name == name }?.let { tab = it } }
            b.getString("mode")?.let { name -> RangeMode.entries.firstOrNull { it.name == name }?.let { mode = it } }
            offset = b.getInt("offset")
            b.getString("race_course")?.let { RaceCourseStore.picking = it }
            b.getString("cs")?.let { customStart = LocalDate.parse(it) }
            b.getString("ce")?.let { customEnd = LocalDate.parse(it) }
        }
        if (savedInstanceState == null) selectFromIntent(intent)

        findViewById<View>(R.id.open_settings).setOnClickListener {
            startActivity(Intent(this, SetupActivity::class.java))
        }
        findViewById<View>(R.id.open_notices).setOnClickListener { startActivity(Intent(this, NoticesActivity::class.java)) }

        buildTabs()
        // the menu on the app's icon (Settings › Home screen)
        applicationContext.let { app -> Thread { IconMenu.publish(app) }.start() }

        if (Prefs.credentials(this) == null) {
            startActivity(Intent(this, SetupActivity::class.java))
        }
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
        }
    }

    /** A tap on a home-screen widget opens the app on that widget's screen. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (selectFromIntent(intent)) show()
    }

    private fun selectFromIntent(intent: Intent?): Boolean {
        val name = intent?.getStringExtra(EXTRA_TAB) ?: return false
        // Calendar sits in the bar but is its own screen
        if (TabBar.opensActivity(name)) { CalendarActivity.open(this); return false }
        val t = Tab.entries.firstOrNull { it.name == name } ?: return false
        tab = t
        pendingScroll = intent?.getStringExtra(EXTRA_SCROLL)
        if (t == Tab.WEEK && pendingScroll != null) { mode = RangeMode.WEEK; buildOpen = false
            // on a Monday this week has nothing earlier yet: last week's list
            offset = if (pendingScroll == SCROLL_LIST && LocalDate.now().dayOfWeek == DayOfWeek.MONDAY) -1 else 0
        }
        if (t == Tab.RACE) intent?.getStringExtra(EXTRA_RACE)?.let { d ->
            racePast = false
            raceIndex = Prefs.snapshot(this)?.races.orEmpty().filter { it.date >= LocalDate.now().toString() }.indexOfFirst { it.date == d }.coerceAtLeast(0)
        }
        if (pendingScroll == OPEN_WORKOUT) { openWorkout = true; pendingScroll = null }
        if (t == Tab.SUBT && pendingScroll == SUBT_GOAL) { subtView = SubtView.GOAL; pendingScroll = null }
        if (t == Tab.STREAKS && pendingScroll == SCROLL_STEPS) { stepsOpen = true; calendarOpen = false; pendingScroll = null }
        return true
    }

    companion object {
        const val EXTRA_TAB = "tab"
        /** With EXTRA_TAB = "WEEK": "rw7" scrolls to the "Run windows · 7 days" card. */
        const val EXTRA_SCROLL = "scroll"
        const val SCROLL_RW7 = "rw7"
        /** With EXTRA_TAB = "WEEK": scrolls to the list of workouts. */
        const val SCROLL_LIST = "list"
        /** With EXTRA_TAB = "STREAKS": opens Streaks › Steps. */
        const val SCROLL_STEPS = "steps"
        /** With EXTRA_TAB = "HOME": opens today's workout (the menu on the app's icon). */
        const val OPEN_WORKOUT = "workout"
        /** With EXTRA_TAB = "SUBT": opens its Goal page. */
        const val SUBT_GOAL = "goal"
        /** With EXTRA_TAB = "RACE": the race's date, to open that race. */
        const val EXTRA_RACE = "race_date"
    }

    private var pendingScroll: String? = null
    private var openWorkout = false

    /** Today's workout: the run still to do, else the one done, else the first session; done ones open their page, planned ones their sheet. */
    private fun openTodaysWorkout() {
        val l = Prefs.snapshot(this)?.workouts.orEmpty().filter { it.date.isEmpty() || it.date == LocalDate.now().toString() }
        val runs = l.filter { it.type.contains("Run", ignoreCase = true) }
        val w = runs.firstOrNull { it.activityId == null } ?: runs.firstOrNull() ?: l.firstOrNull()
        when {
            w == null -> android.widget.Toast.makeText(this, "No workout today", android.widget.Toast.LENGTH_LONG).show()
            w.activityId != null -> GymRoute.open(this, w)
            else -> SessionSheet.show(this, w) { content.post { drawContent() } }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("tab", tab.name)
        outState.putString("mode", mode.name)
        outState.putInt("offset", offset)
        customStart?.let { outState.putString("cs", it.toString()) }
        customEnd?.let { outState.putString("ce", it.toString()) }
        RaceCourseStore.picking?.let { outState.putString("race_course", it) }
    }

    @Deprecated("Activity result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        // the file picker for a race's course
        if (requestCode == RaceCourseStore.REQ) RaceCourseStore.onFile(this, resultCode, data)
        // Health Connect's Steps permission screen: read again and redraw the Steps page
        if (requestCode == HcPerms.REQ && !isFinishing) StepsCheckRun.refreshAsync(this, force = true) { drawContent() }
        if (requestCode == StepsCheckRun.REQ_STEPS && !isFinishing) StepsCheckRun.refreshAsync(this, force = true) { drawContent() }
    }

    override fun onResume() {
        super.onResume()
        getSharedPreferences("training_widget", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(prefsListener)
        QuietHours.load(this)   // a restored backup or a change in Settings
        DailyRefresh.ensure(this)
        runCatching { LtWatch.toastIfNew(this) }
        val snap = Prefs.snapshot(this)
        val stale = snap == null || System.currentTimeMillis() - snap.fetchedAt > 15 * 60_000 ||
            snap.today != LocalDate.now().toString()
        if ((stale && Prefs.credentials(this) != null) || Prefs.subt(this) == null) Refresh.now(this, replace = false)
        // Update check (every few hours) and "What's new" once after an update
        Thread { runCatching { Updater.check(this) }; runOnUiThread { if (tab == Tab.HOME) content.post { drawContent() } } }.start()
        var dialogShown = false
        if (Updater.takeWhatsNew(this)) {
            val notes = Updater.whatsNew(this)
            if (notes.isNotEmpty()) {
                dialogShown = true
                android.app.AlertDialog.Builder(this)
                    .setTitle("What's new in ${Updater.currentName(this)}")
                    .setMessage(notes.joinToString("\n\n") { "• $it" })
                    .setPositiveButton("OK", null).show()
            }
        }
        show()
        // Run windows: offer to check whether you've moved (not on top of the "What's new" dialog)
        if (!dialogShown) runCatching { LocPrompt.onOpen(this) { content.post { if (tab == Tab.HOME) drawContent() } } }
        // Food twice, Health Connect steps that look wrong, a workout in twice: one pop-up, each line opens its screen (food is cleaned up first)
        if (!dialogShown && runCatching { HcPerms.askOnOpen(this) }.getOrDefault(false)) dialogShown = true
        if (!dialogShown) runCatching { Issues.checkOnOpen(this) }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == LocPrompt.REQ) LocPrompt.onPermissionResult(this, grantResults)
        // Android 14+: Health Connect's Steps permission is answered here
        if (requestCode == HcPerms.REQ && !isFinishing) StepsCheckRun.refreshAsync(this, force = true) { drawContent() }
        if (requestCode == StepsCheckRun.REQ_STEPS && !isFinishing) StepsCheckRun.refreshAsync(this, force = true) { drawContent() }
    }

    override fun onPause() {
        getSharedPreferences("training_widget", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(prefsListener)
        super.onPause()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    /** The Plan tab's "Open": the Week tab's Build page. */
    private fun openBuildPage() {
        tab = Tab.WEEK; mode = RangeMode.WEEK; offset = 0
        if (!buildOpen) buildUi.reset()
        buildOpen = true
        show()
    }

    /** The Plan tab's What if: the Today chart card on that what-if page (1 = the first). */
    private fun openWhatIfPage(page: Int) {
        tab = Tab.HOME; whatIfPage = page.coerceAtLeast(0); show()
    }

    /** The faint "›" at the end of a row that does something when tapped. */
    private fun addChevron(row: View) {
        (row as? LinearLayout)?.addView(TextView(this).apply {
            text = "›"; setTextColor(0xFF6B7386.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.HEAD)
            setPadding(dp(6), 0, 0, 0)
        })
    }

    private fun buildTabs() {
        val bar = findViewById<LinearLayout>(R.id.tabs)
        // Today · Week · Plan · Wattson · Calendar · More
        for (name in TabBar.ORDER) {
            val t = Tab.entries.firstOrNull { it.name == name }
            val tv = TextView(this).apply {
                text = if (t != null) "${t.icon}\n${t.label}" else "${TabBar.CALENDAR_ICON}\n${TabBar.CALENDAR_LABEL}"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setLineSpacing(0f, 1.15f)
                setTextColor(0xFF6B7386.toInt())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                if (t != null) setOnClickListener { tab = t; show() }
                else setOnClickListener { CalendarActivity.open(this@MainActivity) }   // the Calendar screen is its own activity
            }
            if (t != null) tabViews[t] = tv
            bar.addView(tv)
        }
        // ☰ More: the other screens + Settings
        menuView = TextView(this).apply {
            text = "☰\nMore"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(0f, 1.15f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            setOnClickListener { v ->
                MoreMenu.open(this@MainActivity, v.parent as? View ?: v) { openMore(it) }
            }
        }
        bar.addView(menuView)
    }

    /** A tile of ☰ More. */
    private fun openMore(i: MoreMenu.Item) {
        fun go(t: Tab) { tab = t; show() }
        when (i) {
            MoreMenu.Item.STREAKS -> go(Tab.STREAKS)
            MoreMenu.Item.SUBT -> go(Tab.SUBT)
            MoreMenu.Item.POWER -> go(Tab.POWER)
            MoreMenu.Item.RACE -> go(Tab.RACE)
            MoreMenu.Item.RECOVERY -> go(Tab.RECOVERY)
            MoreMenu.Item.GOALS -> GoalsActivity.open(this)
            MoreMenu.Item.TRENDS -> TrendsActivity.open(this)
            MoreMenu.Item.MECHANICS -> MechanicsActivity.open(this)
            MoreMenu.Item.YEARS -> YearsActivity.open(this)
            MoreMenu.Item.REPORTS -> ReportActivity.open(this)
            MoreMenu.Item.FOOD -> FoodActivity.open(this)
            MoreMenu.Item.GYM -> startActivity(Intent(this, GymActivity::class.java))
            MoreMenu.Item.ROUTES -> startActivity(RoutesActivity.intent(this).putExtra(RoutesActivity.EXTRA_LIVE, true))   // near you (Live) without a trip; your trip's stops when travelling
            MoreMenu.Item.HIKES -> startActivity(HikesActivity.intent(this))
            MoreMenu.Item.TRAVEL -> startActivity(TravelActivity.intent(this, TravelActivity.MODE_TRIP))   // always opens the Travel page, trip or not
            MoreMenu.Item.NEEDS_LOOK -> Issues.openNow(this)
            MoreMenu.Item.REORDER -> HomeReorder.open(this) { if (tab == Tab.HOME) drawContent() }
            MoreMenu.Item.WIDGETS -> WidgetsActivity.open(this)
            MoreMenu.Item.DEVICES -> DevicesActivity.open(this)
            MoreMenu.Item.SETTINGS -> startActivity(Intent(this, SetupActivity::class.java))
            MoreMenu.Item.INTERVALS -> runCatching { startActivity(WidgetRenderer.browserIntent(this, "https://intervals.icu/")) }
                .onFailure { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://intervals.icu/"))) }
        }
    }

    /** Updates tabs, title and chips, then draws the screen once the layout has settled. */
    private fun show() {
        tabViews.forEach { (t, tv) -> tv.setTextColor(if (t == tab) 0xFF4EA1FF.toInt() else 0xFF6B7386.toInt()) }
        menuView?.setTextColor(if (!tab.inBar) 0xFF4EA1FF.toInt() else 0xFF6B7386.toInt())
        findViewById<TextView>(R.id.screen_title).text = tab.title
        buildChips()
        content.post { drawContent() }
        if (openWorkout) { openWorkout = false; content.post { if (!isFinishing) runCatching { openTodaysWorkout() }.onFailure { DebugLog.error("today's workout not opened", it) } } }
    }

    /** The bell on Today, and in the travel view the last update's time with ⟳ (tap: update; with ⚠: why it failed). */
    private fun drawTop(focus: Boolean) {
        findViewById<View>(R.id.open_notices).visibility = if (tab == Tab.HOME) View.VISIBLE else View.GONE
        val travel = tab == Tab.HOME && TravelSwitch.shown(this)
        findViewById<View>(R.id.travel_switch_row).visibility = if (travel) View.VISIBLE else View.GONE
        if (tab == Tab.HOME) findViewById<TextView>(R.id.screen_title).text = if (travel) "Today" else tab.title   // room for the switch
        findViewById<TextView>(R.id.travel_switch_label).text = TravelSwitch.label(resources.configuration.screenWidthDp)
        findViewById<android.widget.Switch>(R.id.travel_switch).apply {
            setOnCheckedChangeListener(null)
            isChecked = focus
            setOnCheckedChangeListener { _, on -> TravelSwitch.set(this@MainActivity, on) { if (!isFinishing && !isDestroyed) content.post { drawContent() } } }
        }
        findViewById<TextView>(R.id.update_now).apply {
            visibility = if (tab == Tab.HOME && focus && Prefs.credentials(this@MainActivity) != null) View.VISIBLE else View.GONE
            val failed = Prefs.error(this@MainActivity) != null && !Prefs.isRefreshing(this@MainActivity)
            val t = Prefs.snapshot(this@MainActivity)?.let { WidgetRenderer.time(this@MainActivity, it.fetchedAt) }
            // a narrow screen with the switch in the row has room for the sign only
            if (travel && resources.configuration.screenWidthDp < 400) text = if (Prefs.isRefreshing(this@MainActivity)) "…" else if (failed) "⚠" else "⟳"
            else text = when { Prefs.isRefreshing(this@MainActivity) -> "updating…"; failed -> "⚠ ${t ?: "not updated"}"; else -> "⟳ ${t ?: "update"}" }
            setTextColor(if (failed) GymColors.WARN else GymColors.DIM)
            contentDescription = if (failed) "Last update failed: why" else "Update now"
            setOnClickListener { if (failed) TodayRefresh.explain(this@MainActivity) else { TodayRefresh.start(this@MainActivity, false); redrawAfterRefresh() } }
        }
    }

    /** "Updating" ends by itself after a minute even if the update was killed: draw once more then. */
    private fun redrawAfterRefresh() { content.postDelayed({ if (tab == Tab.HOME) drawContent() }, 61_000) }

    // ---------------------------------------------------------------- chips

    private fun chip(label: String, selected: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(if (selected) 0xFFF2F4F8.toInt() else 0xFF9AA3B2.toInt())
        setBackgroundResource(if (selected) R.drawable.chip_on else R.drawable.chip_off)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { marginEnd = dp(6) }
        setOnClickListener { onClick() }
    }

    private fun buildChips() {
        chips.removeAllViews()
        when (tab) {
            Tab.HOME, Tab.RECOVERY -> {
                controls.visibility = View.VISIBLE
                val current = Prefs.period(this, WidgetRenderer.APP_ID)
                if (tab == Tab.HOME) chips.addView(chip("This week", current == Periods.THIS_WEEK) { setAppPeriod(Periods.THIS_WEEK) })
                for (days in Periods.ALL) {
                    chips.addView(chip(Periods.label(days), days == current) { setAppPeriod(days) })
                }
                val custom = current > 0 && current !in Periods.ALL
                val label = if (custom) "From ${LocalDate.now().minusDays(current - 1L).format(DateTimeFormatter.ofPattern("d MMM yy", Locale.getDefault()))}" else "Custom…"
                chips.addView(chip(label, custom) {
                    pickDate(LocalDate.now().minusDays(maxOf(current, 14) - 1L), max = LocalDate.now().minusDays(6)) { start ->
                        setAppPeriod((ChronoUnit.DAYS.between(start, LocalDate.now()) + 1).toInt().coerceIn(7, 1100))
                    }
                })
            }
            Tab.WEEK -> {
                controls.visibility = View.VISIBLE
                // Back / forward first, side by side, so both are always on screen
                if (!buildOpen) {
                    chips.addView(chip("‹", false) { offset -= 1; show() })
                    chips.addView(chip("›", false) { offset += 1; show() })
                    if (offset != 0) chips.addView(chip("Now", false) { offset = 0; show() })
                }
                for (m in RangeMode.entries) {
                    val label = if (m == RangeMode.CUSTOM && customStart != null && mode == m) {
                        val f = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
                        "${customStart!!.format(f)} – ${customEnd!!.format(f)}"
                    } else m.label
                    chips.addView(chip(label, m == mode && !buildOpen) {
                        if (m == RangeMode.CUSTOM) { buildOpen = false; pickCustomRange() } else { buildOpen = false; mode = m; offset = 0; show() }
                    })
                    // Mileage build sits after Month: Week · Month · Build · 3 months
                    if (m == RangeMode.MONTH) chips.addView(chip("Build", buildOpen) { if (!buildOpen) buildUi.reset(); buildOpen = true; show() })
                }
            }
            Tab.RACE -> {
                val races = Prefs.snapshot(this)?.races.orEmpty().filter { it.date >= LocalDate.now().toString() }
                controls.visibility = View.VISIBLE
                chips.addView(chip("‹ Past races", racePast) { racePast = true; show() })
                races.forEachIndexed { i, r ->
                    val name = if (r.name.length > 22) r.name.take(20) + "…" else r.name
                    chips.addView(chip(name, !racePast && i == raceIndex) { racePast = false; raceIndex = i; show() })
                }
                // Taper strictness for the formula targets
                if (!racePast) {
                    val p = Prefs.taperPreset(this)
                    listOf("Strict taper", "Standard taper", "Relaxed taper").forEachIndexed { i, l ->
                        chips.addView(chip(l, i == p) { Prefs.setTaperPreset(this, i); show() })
                    }
                }
            }
            Tab.PLAN -> {
                controls.visibility = View.VISIBLE
                chips.addView(chip("Build", false) { openBuildPage() })
                chips.addView(chip("What if", false) { openWhatIfPage(1) })
                chips.addView(chip("Changes", false) { FixedActivity.open(this) })
            }
            Tab.COACH -> { }
            Tab.SUBT -> {
                controls.visibility = View.VISIBLE
                for (v in SubtView.entries) chips.addView(chip(v.label, v == subtView) { subtView = v; show() })
            }
            Tab.POWER -> {
                controls.visibility = View.VISIBLE
                listOf("Dashboard", "Trends", "Zones", "Race model").forEachIndexed { i, l -> chips.addView(chip(l, i == powerView) { powerView = i; show() }) }
            }
            Tab.STREAKS -> {
                controls.visibility = View.VISIBLE
                if (!calendarOpen) {
                    chips.addView(chip("▦ Calendar", false) { calendarOpen = true; stepsOpen = false; show() })
                    chips.addView(chip("👟 Steps", stepsOpen) { stepsOpen = !stepsOpen; show() })
                } else {
                    chips.addView(chip("‹ Streaks", false) { calendarOpen = false; show() })
                    chips.addView(chip(if (calendarBlock == 1) "Multi-year" else "$calendarBlock-year", calendarMulti) { calendarMulti = true; show() }.apply {
                        setOnLongClickListener { calendarMulti = true; calendarBlock = when (calendarBlock) { 1 -> 2; 2 -> 5; else -> 1 }; show(); true }
                    })
                    chips.addView(chip("Year", !calendarMulti) { calendarMulti = false; show() })
                    if (!calendarMulti) {
                        chips.addView(chip("‹ ${calendarYear - 1}", false) { calendarYear--; show() })
                        if (calendarYear < LocalDate.now().year) chips.addView(chip("${calendarYear + 1} ›", false) { calendarYear++; show() })
                    }
                }
            }
        }
    }

    /** Past races feed the Past races screen and calibrate the Fatigue target; refreshed daily. */
    private fun loadHistory(force: Boolean) {
        val creds = Prefs.credentials(this) ?: return
        val cached = Prefs.raceHistory(this)
        if (histLoading) return
        if (!force && cached != null && System.currentTimeMillis() - cached.first < 24 * 3600_000L) return
        if (!force && System.currentTimeMillis() - failedAt.getOrDefault("hist", 0L) < 5 * 60_000L) return
        histLoading = true
        histError = null
        Thread {
            val r = runCatching { IcuApi(creds).fetchRaceHistory() }
            runOnUiThread {
                histLoading = false
                r.onSuccess { Prefs.saveRaceHistory(this, it) }.onFailure { histError = ErrText.shown("MainActivity", it); failedAt["hist"] = System.currentTimeMillis() }
                if (tab == Tab.RACE) drawContent()
            }
        }.start()
    }

    /** Time-in-target numbers for runs in [start]..[end]: fetched once per session per range, merged into the cache by id. */
    private fun loadZones(start: LocalDate, end: LocalDate) {
        val creds = Prefs.credentials(this) ?: return
        val last = minOf(end, LocalDate.now())
        if (last < start) return
        val key = "zones:$start..$last:${Prefs.lt1(this)}"
        if (key in zonesLoading || key in zonesLoaded) return
        if (System.currentTimeMillis() - failedAt.getOrDefault(key, 0L) < 5 * 60_000L) return
        zonesLoading += key
        // Runs cached before the training-mix / power-band updates lack them: fetch those again quietly, keep showing the rest
        val have = Prefs.zones(this).filter { it.complete }.map { it.id }.toSet()
        val lt1 = Prefs.lt1(this).toDouble()
        val ftp = Prefs.cpOverride(this) ?: Prefs.snapshot(this)?.runFtp
        Thread {
            val r = runCatching { IcuApi(creds).fetchZones(start, last, lt1, ftp, have, StepMarks.all(this)) }
            runOnUiThread {
                zonesLoading -= key
                r.onSuccess { got ->
                    zonesLoaded += key
                    if (got.isNotEmpty()) {
                        val byId = Prefs.zones(this).associateBy { it.id }.toMutableMap()
                        got.forEach { byId[it.id] = it }
                        Prefs.saveZones(this, byId.values.sortedBy { it.date })
                    }
                }.onFailure { failedAt[key] = System.currentTimeMillis() }
                if (tab == Tab.WEEK) drawContent()
            }
        }.start()
    }

    /** Multi-year Fitness history for the calendar: loaded only when the calendar is opened, cached for a day. */
    private fun loadLongHistory(force: Boolean) {
        val creds = Prefs.credentials(this) ?: return
        val cached = Prefs.longHistory(this)
        if (histLongLoading) return
        // also rebuilt when the load index is missing (it is versioned: intervals.icu's own week Load replaced the old activity sums)
        if (!force && cached != null && System.currentTimeMillis() - cached.first < 24 * 3600_000L && Prefs.loadIndex(this) != null) return
        if (!force && System.currentTimeMillis() - failedAt.getOrDefault("long", 0L) < 5 * 60_000L) return
        histLongLoading = true; histLongError = null; histLongUnread = emptyList()
        Thread {
            val api = IcuApi(creds)
            val today = LocalDate.now()
            // the whole history, a year at a time going back until a year has no Fitness (failed years keep their cached days)
            val r = runCatching { LongHistory.collect(today, cached?.second) { a, b -> api.fetchFitnessHistory(a, b) } }
            val from = (r.getOrNull()?.days?.firstOrNull() ?: cached?.second?.firstOrNull())?.date?.let { LocalDate.parse(it) }
                ?: today.minusYears(5).withDayOfYear(1).minusDays(130)
            val idxFailed = mutableListOf<Pair<LocalDate, LocalDate>>()
            val index = runCatching { api.fetchActivityIndex(from, today, idxFailed) }
            val planned = runCatching { api.fetchPlannedLoads(LocalDate.now().minusYears(2)) }
            runOnUiThread {
                histLongLoading = false
                val res = r.getOrNull()
                if (res != null && res.loadedAny) {
                    // some years unreadable: kept from the cache, and tried again in about an hour instead of a day
                    Prefs.saveLongHistory(this, res.days, if (res.failedYears.isEmpty()) System.currentTimeMillis() else System.currentTimeMillis() - 23 * 3600_000L)
                    histLongUnread = (res.failedYears + idxFailed.flatMap { listOf(it.first.year, it.second.year) }).distinct().sortedDescending()
                    if (histLongUnread.isNotEmpty()) failedAt["long"] = System.currentTimeMillis()
                } else {
                    histLongError = r.exceptionOrNull()?.let { ErrText.shown("MainActivity", it) } ?: "Couldn't read ${res?.failedYears?.joinToString().orEmpty()}"
                    failedAt["long"] = System.currentTimeMillis()
                }
                index.onSuccess { (tts, actual) ->
                    Prefs.saveTtDates(this, LongHistory.keepInRanges(tts.associateWith { true }, Prefs.ttDates(this)?.second?.associateWith { true }, idxFailed).keys.sorted())
                    if (planned.isSuccess) Prefs.saveLoadIndex(this, LongHistory.keepInRanges(actual, Prefs.loadIndex(this)?.first, idxFailed), planned.getOrThrow())
                }
                if (tab == Tab.STREAKS) drawContent()
            }
        }.start()
    }

    private fun loadReps(force: Boolean) {
        val creds = Prefs.credentials(this) ?: run { repsError = "Connect intervals.icu in ⚙ settings"; return }
        val cached = Prefs.subtReps(this)
        if (repsLoading) return
        if (!force && cached != null && System.currentTimeMillis() - cached.first < 6 * 3600_000L) return
        if (!force && System.currentTimeMillis() - failedAt.getOrDefault("reps", 0L) < 5 * 60_000L) return
        repsLoading = true
        repsError = null
        Thread {
            val scanned = Prefs.subtScanned(this)
            val r = runCatching { IcuApi(creds).fetchSubtReps(cached = cached?.second.orEmpty(), scanned = scanned) }
            runOnUiThread {
                repsLoading = false
                r.onSuccess { Prefs.saveSubtReps(this, it.reps); Prefs.saveSubtScanned(this, it.scanned); SubtWorkouts.merge(Prefs.subtPage(this), it.reps)?.let { d -> Prefs.saveSubt(this, d) } }.onFailure { repsError = ErrText.shown("MainActivity", it); failedAt["reps"] = System.currentTimeMillis() }
                if (tab == Tab.SUBT && subtView == SubtView.ANALYSIS) drawContent()
            }
        }.start()
    }

    /** Scrollable page; keeps the scroll position when the same screen is redrawn. */
    private fun scrollPage(key: String, fill: (LinearLayout) -> Unit): ScrollView {
        val prev = (content.getChildAt(0) as? ScrollView)?.takeIf { it.tag == key }?.scrollY ?: 0
        val pull = if (key == "home" && Prefs.credentials(this) != null) PullScroll(this) { TodayRefresh.start(this, true); redrawAfterRefresh() } else null
        val sv = (pull ?: ScrollView(this)).apply { isVerticalScrollBarEnabled = false; tag = key }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(16)) }
        sv.addView(col)
        pull?.busy = TodayRefresh.pulled(this)
        fill(col)
        if (prev > 0) sv.post { sv.scrollTo(0, prev) }
        return sv
    }

    private fun setAppPeriod(days: Int) {
        Prefs.saveWidget(this, WidgetRenderer.APP_ID, GraphStyle.AUTO, days)
        if (Prefs.historyNeeded(this) > Prefs.historyFetched(this)) {
            Prefs.setRefreshing(this, true)
            Refresh.now(this, replace = true, asked = true)
        }
        show()
    }

    private fun pickDate(initial: LocalDate, max: LocalDate? = null, min: LocalDate? = null, onPicked: (LocalDate) -> Unit) {
        val dlg = DatePickerDialog(this, { _, y, m, d -> onPicked(LocalDate.of(y, m + 1, d)) }, initial.year, initial.monthValue - 1, initial.dayOfMonth)
        fun millis(d: LocalDate) = d.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        max?.let { dlg.datePicker.maxDate = millis(it) }
        min?.let { dlg.datePicker.minDate = millis(it) }
        dlg.show()
    }

    private fun pickCustomRange() {
        val (s0, e0) = currentRange()
        pickDate(customStart ?: s0) { start ->
            pickDate(maxOf(customEnd ?: e0, start), min = start) { end ->
                customStart = start
                customEnd = if (ChronoUnit.DAYS.between(start, end) > 400) start.plusDays(400) else end
                mode = RangeMode.CUSTOM
                offset = 0
                show()
            }
        }
    }

    // ---------------------------------------------------------------- Week ranges

    private fun currentRange(): Pair<LocalDate, LocalDate> {
        val today = LocalDate.now()
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        return when (mode) {
            RangeMode.WEEK -> monday.plusWeeks(offset.toLong()).let { it to it.plusDays(6) }
            RangeMode.MONTH -> today.withDayOfMonth(1).plusMonths(offset.toLong()).let { it to it.plusMonths(1).minusDays(1) }
            // The current week plus the 12 (or 25) before it, stepping by the same length
            RangeMode.M3 -> monday.minusWeeks(12).plusWeeks(13L * offset).let { it to it.plusWeeks(13).minusDays(1) }
            RangeMode.M6 -> monday.minusWeeks(25).plusWeeks(26L * offset).let { it to it.plusWeeks(26).minusDays(1) }
            RangeMode.CUSTOM -> {
                val s = customStart ?: monday
                val e = customEnd ?: s.plusDays(6)
                val len = ChronoUnit.DAYS.between(s, e) + 1
                s.plusDays(len * offset) to e.plusDays(len * offset)
            }
        }
    }

    private fun rangeTitle(start: LocalDate, end: LocalDate): String {
        val loc = Locale.getDefault()
        val dm = DateTimeFormatter.ofPattern("d MMM", loc)
        val span = if (start.year == end.year && start.month == end.month) {
            "${start.dayOfMonth}–${end.format(dm)}"
        } else "${start.format(dm)} – ${end.format(dm)}"
        val yr = if (end.year != LocalDate.now().year || start.year != end.year) " ${end.year}" else ""
        return when (mode) {
            RangeMode.WEEK -> when (offset) {
                0 -> "THIS WEEK · $span"
                -1 -> "LAST WEEK · $span$yr"
                1 -> "NEXT WEEK · $span$yr"
                else -> "WEEK · $span$yr"
            }
            RangeMode.MONTH -> start.format(DateTimeFormatter.ofPattern("MMMM yyyy", loc))
            else -> "$span$yr"
        }.uppercase(loc)
    }

    private fun drawBuild(wDp: Int) {
        val page = scrollPage("build") { col -> buildUi.draw(col, wDp) }
        content.removeAllViews()
        content.addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun drawWeek(wDp: Int, hDp: Int) {
        val (start, end) = currentRange()
        val key = "$start..$end"
        val snap = Prefs.snapshot(this)
        val monday = LocalDate.now().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val isThisWeek = mode == RangeMode.WEEK && offset == 0
        var items = rangeCache[key]
        if (items == null && isThisWeek && snap != null && snap.today >= monday.toString()) items = snap.week
        val creds = Prefs.credentials(this)
        val recentlyFailed = System.currentTimeMillis() - failedAt.getOrDefault("range:$key", 0L) < 5 * 60_000L
        if (rangeCache[key] == null && key !in loading && creds != null && !recentlyFailed) {
            loading += key
            Thread {
                val r = runCatching { IcuApi(creds).fetchRange(start, end) }
                runOnUiThread {
                    loading -= key
                    r.onSuccess { rangeCache[key] = it; rangeError = null }
                        .onFailure { rangeError = ErrText.shown("MainActivity", it); failedAt["range:$key"] = System.currentTimeMillis() }
                    if (tab == Tab.WEEK) drawContent()
                }
            }.start()
        }

        if (isThisWeek) prefetchRange(monday.minusWeeks(1), monday.minusDays(1), creds)
        val today0 = LocalDate.now()
        loadZones(start, end)
        loadZones(monday.minusWeeks(11), today0)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val chartH = (hDp * 0.48).roundToInt().coerceAtLeast(200)
        val nDays = (ChronoUnit.DAYS.between(start, end) + 1).toInt()
        val zr = Prefs.zones(this)
        val split = if (nDays <= 35 && items != null) daySplit(items, zr) else null
        val range = WeekRange(
            start, end, items.orEmpty(), rangeTitle(start, end), loading = items == null,
            lastWeekLoad = if (isThisWeek) snap?.lastWeekLoad else null,
            split = split,
        )
        applyInto(col, ExtraWidgets.buildWeek(this, wDp, chartH, inApp = true, range = range), dp(chartH))
        if (split != null) {
            col.addView(TextView(this).apply {
                val sb = android.text.SpannableStringBuilder()
                listOf("Easy", "Steady", "SubT", "Other").forEachIndexed { k, name ->
                    val s0 = sb.length; sb.append("●"); sb.setSpan(android.text.style.ForegroundColorSpan(Charts.SPLIT_COLORS[k]), s0, sb.length, 0)
                    sb.append(" $name" + if (k < 3) "   " else "")
                }
                sb.append("  ·  tap a day")
                text = sb; setTextColor(0xFF9AA3B2.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setPadding(dp(8), dp(2), dp(4), dp(2))
            })
            col.findViewById<android.widget.ImageView>(R.id.week_chart)?.let { wc ->
                // a quick tap picks the day (as before); hold and slide reads each day
                Scrubber.attach(wc, hold = true, onTap = { x, _ ->
                    if (wc.width > 0) {
                        val day = start.plusDays(Charts.dayAt(x, wc.width.toFloat(), nDays).toLong()).toString()
                        selectedDay = if (selectedDay == day && selectedSrc == "load") null else day
                        selectedSrc = "load"
                        drawContent()
                    }
                }) { x, _ ->
                    if (wc.width <= 0) return@attach null
                    val i = Charts.dayAt(x, wc.width.toFloat(), nDays)
                    val date = start.plusDays(i.toLong())
                    val ds = date.toString()
                    val its = items.orEmpty().filter { it.date == ds }
                    val done = its.filter { it.status == WorkoutStatus.DONE }.sumOf { it.load }
                    val plan = its.filter { it.status != WorkoutStatus.DONE }.sumOf { it.plannedLoad.takeIf { p -> p > 0 } ?: it.load }
                    val lines = mutableListOf(Scrubber.Line(date.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.US)) + if (its.isEmpty()) " · rest" else ""))
                    if (done > 0) lines += Scrubber.Line("Load $done", Charts.SPLIT_COLORS[0])
                    split?.get(ds)?.let { sp ->
                        listOf("Easy", "Steady", "SubT", "Other").forEachIndexed { k, n -> if (k < sp.size && sp[k] > 0) lines += Scrubber.Line("● $n ${sp[k]}", Charts.SPLIT_COLORS[k]) }
                    }
                    if (plan > 0) lines += Scrubber.Line("Still to do · $plan", 0xFFFFC53D.toInt())
                    Scrubber.Info(wc.width * (i + 0.5f) / nDays, emptyList(), lines)
                }
            }
        }

        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(6), dp(4), dp(12)) }
        scroll.addView(list)
        col.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val legend = TextView(this).apply {
            val tol = Prefs.planTolerance(this@MainActivity)
            text = "Green bar = load done (number on top). Dashed outline = load planned: a gap above the bar is how far short you were (number inside). Amber = still to do.\n" +
                "✓ within ±$tol% of plan · ˄ more than planned · ˅ less than planned · no mark = nothing planned"
            setTextColor(0xFF9AA3B2.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(dp(4), dp(2), dp(4), dp(6))
            visibility = if (AppScreens.openInfo.contains("week-legend")) View.VISIBLE else View.GONE
        }
        list.addView(TextView(this).apply {
            text = "ⓘ  How to read the bars"
            setTextColor(0xFF6B7386.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            setOnClickListener {
                val open = legend.visibility != View.VISIBLE
                legend.visibility = if (open) View.VISIBLE else View.GONE
                if (open) AppScreens.openInfo += "week-legend" else AppScreens.openInfo -= "week-legend"
            }
        })
        list.addView(legend)
        val picked = selectedDay
        if (split != null && picked != null && selectedSrc == "load" && picked in start.toString()..end.toString()) list.addView(dayPanel(picked, zr))
        if (items != null) {
            val lastWeek = if (isThisWeek) rangeCache["${monday.minusWeeks(1)}..${monday.minusDays(1)}"] else null
            runCatching { addMetricChart(list, WeekMetrics.Metric.TIME, "time", items, lastWeek, zr, start, end, wDp) }.onFailure { DebugLog.error("week time chart", it) }
            runCatching { addMetricChart(list, WeekMetrics.Metric.DIST, "dist", items, lastWeek, zr, start, end, wDp) }.onFailure { DebugLog.error("week distance chart", it) }
        }
        if (isThisWeek) runCatching { AppScreens(this, wDp) { drawContent() }.runWindowsWeek(list, insetDp = 8) }
        list.addView(zonesCard(wDp, start, end, "zones:$start..${minOf(end, today0)}:${Prefs.lt1(this)}"))
        when {
            creds == null -> list.addView(note("Connect intervals.icu in ⚙ settings"))
            items == null && rangeError != null -> list.addView(note("Couldn't load: $rangeError"))
            items == null -> list.addView(note("Loading…"))
            items.isEmpty() -> list.addView(note("Nothing planned or done in this period."))
            else -> fillSessions(list, items)
        }
        content.removeAllViews()
        content.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (pendingScroll == SCROLL_RW7) {
            pendingScroll = null
            scroll.post { list.findViewWithTag<View>("rw7")?.let { scroll.scrollTo(0, it.top) } }
        }
        // the list may still be loading: kept until it is there
        if (pendingScroll == SCROLL_LIST && items != null) {
            pendingScroll = null
            scroll.post { list.findViewWithTag<View>("sessions")?.let { scroll.scrollTo(0, it.top) } }
        }
    }

    /** Loads [start]..[end] into [rangeCache] in the background (once; no retry for 5 minutes after a failure). */
    private fun prefetchRange(start: LocalDate, end: LocalDate, creds: Credentials?) {
        val key = "$start..$end"
        if (creds == null || rangeCache[key] != null || key in loading) return
        if (System.currentTimeMillis() - failedAt.getOrDefault("range:$key", 0L) < 5 * 60_000L) return
        loading += key
        Thread {
            val r = runCatching { IcuApi(creds).fetchRange(start, end) }
            runOnUiThread {
                loading -= key
                r.onSuccess { rangeCache[key] = it }.onFailure { failedAt["range:$key"] = System.currentTimeMillis() }
                if (tab == Tab.WEEK) drawContent()
            }
        }.start()
    }

    private fun splitLegend(tapDay: Boolean): TextView = TextView(this).apply {
        val sb = android.text.SpannableStringBuilder()
        listOf("Easy", "Steady", "SubT", "Other").forEachIndexed { k, name ->
            val s0 = sb.length; sb.append("●"); sb.setSpan(android.text.style.ForegroundColorSpan(Charts.SPLIT_COLORS[k]), s0, sb.length, 0)
            sb.append(" $name" + if (k < 3) "   " else "")
        }
        if (tapDay) sb.append("  ·  tap a day")
        text = sb; setTextColor(0xFF9AA3B2.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setPadding(dp(8), dp(2), dp(4), dp(2))
    }

    /**
     * Time or Distance chart under the load chart: same buckets, bands, colours and "tap a day" detail as the load chart
     * (see [WeekMetrics] for what is counted). [lastWeek] (current week only) gives the "Last week" figure.
     */
    private fun addMetricChart(
        list: LinearLayout, metric: WeekMetrics.Metric, src: String, items: List<Workout>, lastWeek: List<Workout>?,
        zr: List<Zones.Run>, start: LocalDate, end: LocalDate, wDp: Int,
    ) {
        val today0 = LocalDate.now()
        val agg = WeekMetrics.aggregate(metric, items, zr, start, end, today0) { RunStore.expected(this, it)?.metres }
        val dim = 0xFF9AA3B2.toInt(); val txt = 0xFFF2F4F8.toInt(); val up = 0xFF3DD68C.toInt()
        val sb = android.text.SpannableStringBuilder()
        fun add(t: String, color: Int) { val s0 = sb.length; sb.append(t); sb.setSpan(android.text.style.ForegroundColorSpan(color), s0, sb.length, 0) }
        add("Done ", dim); add(WeekMetrics.headerText(metric, agg.done), up)
        if (agg.planPast > 0) {
            add(" · Planned ", dim); add(WeekMetrics.headerText(metric, agg.planPast), txt)
            add(" (${(agg.donePast * 100.0 / agg.planPast).roundToInt()}%)", dim)
        }
        if (lastWeek != null) { add(" · Last week ", dim); add(WeekMetrics.headerText(metric, WeekMetrics.doneTotal(metric, lastWeek, zr)), txt) }
        list.addView(TextView(this).apply {
            text = if (metric == WeekMetrics.Metric.TIME) "TIME" else "DISTANCE · MI (KM)"
            setTextColor(txt); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            letterSpacing = 0.06f; setPadding(dp(4), dp(14), dp(4), 0)
        })
        list.addView(TextView(this).apply {
            text = sb; setTextColor(dim); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setPadding(dp(4), dp(2), dp(4), 0)
        })
        // planned runs whose event has no distance: the bars show the estimate, and say so
        if (metric == WeekMetrics.Metric.DIST && items.any { it.date >= today0.toString() && RunStore.expected(this, it) != null }) agg.todo.sum().takeIf { it > 0 }?.let { m ->
            list.addView(TextView(this).apply {
                text = ExpDist.total(m); setTextColor(dim); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setPadding(dp(4), dp(1), dp(4), 0)
            })
        }
        val widthPx = dp(wDp - 8).coerceAtLeast(dp(200))
        val bmp = Charts.metricBars(agg, metric, agg.anyZoned, today0, widthPx, dp(170), resources.displayMetrics.density, Prefs.planTolerance(this))
        val nDays = (ChronoUnit.DAYS.between(start, end) + 1).toInt()
        val iv = android.widget.ImageView(this).apply {
            setImageBitmap(bmp); scaleType = android.widget.ImageView.ScaleType.FIT_XY
            contentDescription = if (metric == WeekMetrics.Metric.TIME) "Time per day" else "Distance per day"
        }
        // a quick tap picks the day (daily view, as before); hold and slide reads each bar
        fun mv(v: Double) = if (metric == WeekMetrics.Metric.TIME) WeekMetrics.timeText(v) else Fmt.dist(v)
        Scrubber.attach(iv, hold = true, onTap = if (!agg.daily) null else { x: Float, _: Float ->
            if (iv.width > 0) {
                val day = start.plusDays(Charts.dayAt(x, iv.width.toFloat(), nDays).toLong()).toString()
                selectedDay = if (selectedDay == day && selectedSrc == src) null else day
                selectedSrc = src
                drawContent()
            }
        }) { x, _ ->
            val n = agg.starts.size
            if (iv.width <= 0 || n == 0) return@attach null
            val i = Charts.dayAt(x, iv.width.toFloat(), n)
            val s0 = agg.starts[i]
            val lines = mutableListOf(Scrubber.Line(if (agg.daily) s0.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.US)) else "Week of " + s0.format(DateTimeFormatter.ofPattern("d MMM", Locale.US))))
            val dn = agg.doneAt(i)
            if (dn > 0) lines += Scrubber.Line("Done ${mv(dn)}", 0xFF3DD68C.toInt())
            if (agg.planKnown[i] && agg.planned[i] > 0) lines += Scrubber.Line("Planned ${mv(agg.planned[i])}", 0xFF9AA3B2.toInt())
            if (agg.todo[i] > 0) lines += Scrubber.Line("Still to do ${mv(agg.todo[i])}", 0xFFFFC53D.toInt())
            if (agg.missed[i] > 0) lines += Scrubber.Line("Missed ${mv(agg.missed[i])}", 0xFF9AA3B2.toInt())
            if (lines.size == 1) lines += Scrubber.Line("Nothing", 0xFF6B7386.toInt())
            Scrubber.Info(iv.width * (i + 0.5f) / n, emptyList(), lines)
        }
        list.addView(iv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(170)).apply { topMargin = dp(6) })
        if (agg.anyZoned) list.addView(splitLegend(agg.daily))
        val picked = selectedDay
        if (agg.daily && picked != null && selectedSrc == src && picked in start.toString()..end.toString()) list.addView(dayPanel(picked, zr))
    }

    // ---------------------------------------------------------------- Load split by category

    /** Per finished day: the day's done load split into easy, steady, SubT and other (see [Zones.loadSplit]); null when no run has numbers yet. */
    private fun daySplit(items: List<Workout>, zr: List<Zones.Run>): Map<String, IntArray>? {
        val byId = zr.associateBy { it.id }
        val out = mutableMapOf<String, IntArray>()
        var any = false
        for ((date, ws) in items.filter { it.status == WorkoutStatus.DONE }.groupBy { it.date }) {
            val dayLoad = ws.sumOf { it.load }
            if (dayLoad <= 0) continue
            val runs = ws.mapNotNull { w -> w.activityId?.let { byId[it] } }
            if (runs.isNotEmpty()) any = true
            val zoned = ws.filter { w -> w.activityId?.let { byId.containsKey(it) } == true }.sumOf { it.load }
            out[date] = Zones.loadSplit(dayLoad, runs, dayLoad - zoned)
        }
        return if (any) out else null
    }

    /** Small panel for the tapped day: share of running time, time and distance in each category. */
    private fun dayPanel(day: String, zr: List<Zones.Run>): View {
        val runs = zr.filter { it.date == day }
        val sec = List(4) { k -> runs.sumOf { it.catSec[k] } }
        val m = List(4) { k -> runs.sumOf { it.catM[k] } }
        val total = sec.sum()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.tile_bg)
            setPadding(dp(14), dp(10), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4); bottomMargin = dp(4) }
        }
        val title = runCatching { LocalDate.parse(day).format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())) }.getOrDefault(day)
        BandViews.heading(this, card, title, "Load split is an estimate; time and distance are measured.", 0xFFF2F4F8.toInt(), 15f, spacing = 0f)
        if (total <= 0) {
            card.addView(TextView(this).apply { text = "No running time with numbers for this day."; setTextColor(0xFF9AA3B2.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setPadding(0, dp(4), 0, 0) })
        } else {
            val lt1 = Prefs.lt1(this)
            for ((k, name) in listOf(Zones.SUBT to "SubT", Zones.EASY to "Easy under ${Zones.EASY_HR.toInt()}", Zones.STEADY to "Steady ${Zones.EASY_HR.toInt()}–$lt1", Zones.OTHER to "Other")) {
                card.addView(BandViews.statRow(this, name, sec[k], sec[k] / total * 100, m[k]))
            }
        }
        return card
    }

    // ---------------------------------------------------------------- Time in target

    private fun zonesCard(wDp: Int, start: LocalDate, end: LocalDate, key: String): View {
        val all = Prefs.zones(this)
        val tot = Zones.total(all, start, end)
        val lt1 = Prefs.lt1(this)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.tile_bg)
            setPadding(dp(14), dp(12), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8); bottomMargin = dp(4) }
        }
        fun label(t: String, size: Float, color: Int, top: Int = 0) = TextView(this).apply {
            text = t; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, size); setPadding(0, dp(top), 0, 0)
        }
        BandViews.heading(this, card, "TIME IN TARGET", "SubT workouts only, work steps only. Power is compared with each step's planned range.", 0xFF6B7386.toInt(), 12f)
        if (key in zonesLoading && tot.runs == 0) {
            card.addView(label("Loading…", 14f, 0xFF9AA3B2.toInt(), 6))
        } else {
            fun km(m: Double) = if (m > 0) Fmt.dist(m) else "–"
            fun tm(sec: Double) = if (sec > 0) SubtModel.time(sec) else "–"
            fun row(title: String, value: String, color: Int) {
                card.addView(label(title, 12.5f, 0xFF9AA3B2.toInt(), 8))
                card.addView(label(value, 16f, color))
            }
            val pct = if (tot.subtWorkSec > 0) " · ${(tot.subtInSec / tot.subtWorkSec * 100).roundToInt()}% of work time" else ""
            row("SubT in power target", if (tot.subtInSec > 0) "${tm(tot.subtInSec)} · ${km(tot.subtInM)}$pct" else "–", ZC_SUBT)
            if (tot.subtWorkSec > 0) {
                val wk = tot.subtWorkSec
                card.addView(BandViews.stripView(this, listOf(tot.subtUnderSec, tot.subtInSec, tot.subtOverSec), listOf(0xFF6B7386.toInt(), 0xFF3DD68C.toInt(), 0xFF4EA1FF.toInt()), dp(wDp - 56)))
                card.addView(BandViews.statRow(this, "In target", tot.subtInSec, tot.subtInSec / wk * 100, tot.subtInM))
                card.addView(BandViews.statRow(this, "In or over target", tot.subtInSec + tot.subtOverSec, (tot.subtInSec + tot.subtOverSec) / wk * 100, tot.subtInM + tot.subtOverM, emphasised = true))
                card.addView(BandViews.statRow(this, "Under target", tot.subtUnderSec, tot.subtUnderSec / wk * 100, tot.subtUnderM))
            }
            BandViews.heading(this, card, "HEART RATE BANDS · ALL RUNS", "Every run counts here, including races and tests. Rows overlap on purpose; the coloured strip shows the four parts that add up to 100%.", 0xFF6B7386.toInt(), 12f, topDp = 16,
                action = "Calendar ›", onAction = { ZonesCalendarActivity.open(this, power = false) })
            card.addView(BandViews.build(this, tot.bandSec, tot.bandM, dp(wDp - 56)))
            row("Long-run aerobic · HR ${Zones.EASY_HR.toInt()}–$lt1", if (tot.longSec > 0) "${tm(tot.longSec)} · ${km(tot.longM)}" else "–", ZC_LONG)
            val longBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = if (longBandsOpen) View.VISIBLE else View.GONE }
            longBox.addView(BandViews.build(this, tot.longBandSec, tot.longBandM, dp(wDp - 56)))
            val toggle = label(if (longBandsOpen) "Long runs only: heart rate bands ▴" else "Long runs only: heart rate bands ▾", 13f, 0xFF4EA1FF.toInt(), 8)
            toggle.setOnClickListener {
                longBandsOpen = !longBandsOpen
                longBox.visibility = if (longBandsOpen) View.VISIBLE else View.GONE
                toggle.text = if (longBandsOpen) "Long runs only: heart rate bands ▴" else "Long runs only: heart rate bands ▾"
            }
            card.addView(toggle)
            card.addView(longBox)
            BandViews.heading(this, card, "POWER BANDS · ALL RUNS",
                "Time in % of your CP (the CP of each run's day): Easy under 75%, Steady 75–88%, SubT 88–98%, Threshold 98–105%, Above CP over 105%. " +
                    "Power is a 3-second average; walking and stops (slower than 16:06 /mi (10:00 /km)) are left out. Every run with power counts, including races and tests. " +
                    "The bar and the rows add up to 100%.", 0xFF6B7386.toInt(), 12f, topDp = 16,
                action = "Calendar ›", onAction = { ZonesCalendarActivity.open(this, power = true) })
            if (tot.pwSec.sum() > 0) card.addView(BandViews.buildPower(this, tot.pwSec, tot.pwM, dp(wDp - 56)))
            else card.addView(label(if (key in zonesLoading) "Loading…" else "No running power in this period.", 13f, 0xFF9AA3B2.toInt(), 6))
        }
        card.addView(label("LAST 12 WEEKS", 12f, 0xFF6B7386.toInt(), 14).apply { letterSpacing = 0.06f })
        val weeks = Zones.weekly(all, 12, LocalDate.now())
        val charts = listOf<Triple<String, Int, (Zones.Total) -> Double>>(
            Triple("SubT in target", ZC_SUBT, { t: Zones.Total -> t.subtInSec }),
            Triple("Under ${Zones.EASY_HR.toInt()}", ZC_EASY, { t: Zones.Total -> t.easySec }),
            Triple("Long-run aerobic", ZC_LONG, { t: Zones.Total -> t.longSec }),
        )
        val widthPx = dp(wDp - 56).coerceAtLeast(dp(200))
        for ((name, color, pick) in charts) {
            val mins = weeks.map { pick(it.second) / 60.0 }
            card.addView(label("$name · this week ${mins.last().roundToInt()}′", 12f, 0xFF9AA3B2.toInt(), 8))
            val bmp = trendBitmap(widthPx, dp(46), mins, weeks.map { it.first }, color)
            val tiv = android.widget.ImageView(this).apply {
                setImageBitmap(bmp); scaleType = android.widget.ImageView.ScaleType.FIT_XY
            }
            // hold and slide: the week and its minutes
            val wf = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
            Scrubber.attachImage(tiv, hold = true) { bx, _ ->
                if (mins.isEmpty()) return@attachImage null
                val slot = widthPx.toFloat() / mins.size
                val i = (bx / slot).toInt().coerceIn(0, mins.lastIndex)
                Scrubber.Info((i + 0.5f) * slot, emptyList(), listOf(
                    Scrubber.Line("Week of ${weeks[i].first.format(wf)}" + if (i == mins.lastIndex) " (so far)" else ""),
                    Scrubber.Line("$name ${mins[i].roundToInt()}′", color)))
            }
            card.addView(tiv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)))
        }
        addMixChart(card, weeks, widthPx)
        CoachSheet.attach(this, card) { Coach.week(this, start, end) }
        return card
    }

    private val MIX_COLORS = intArrayOf(BandViews.ORANGE, BandViews.RED, 0xFF5FA88A.toInt(), BandViews.GREY, BandViews.GREEN)
    private val MIX_NAMES = listOf("SubT", "Above SubT", "Long-run LT1", "In between", "Easy")

    /** "TRAINING MIX · WEEKLY": stacked minutes per week, tap a bar for that week's rows. */
    private fun addMixChart(card: LinearLayout, weeks: List<Pair<LocalDate, Zones.Total>>, widthPx: Int) {
        BandViews.heading(this, card, "TRAINING MIX · WEEKLY",
            "Runs only, every second in one band. SubT: work steps of SubT workouts, unless over the target range. Above SubT: over-target seconds, tests, races and 45/15-type reps. " +
                "Long-run LT1: long runs at HR ${Zones.MIX_LT1_LOW.toInt()}–${Prefs.lt1(this)}. Easy: easy runs, warm-ups and cool-downs under 65% CP and HR ${Zones.MIX_LT1_LOW.toInt()}. In between: the rest. " +
                "Orange numbers are SubT minutes; the white dot is the easy share of the week (0–100%).",
            0xFF6B7386.toInt(), 12f, topDp = 16)
        val totals = weeks.map { w -> w.second.mixSec.sum() }
        if ((totals.maxOrNull() ?: 0.0) <= 0.0) {
            card.addView(TextView(this).apply { text = if (zonesLoading.isNotEmpty()) "Working out your weekly mix in the background…" else "No runs with data yet."; setTextColor(0xFF9AA3B2.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setPadding(0, dp(6), 0, 0) })
            return
        }
        val h = dp(160)
        var sel = weeks.size - 1
        val iv = android.widget.ImageView(this).apply { scaleType = android.widget.ImageView.ScaleType.FIT_XY }
        val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun fill() {
            iv.setImageBitmap(mixBitmap(widthPx, h, weeks, sel))
            details.removeAllViews()
            val (monday, t) = weeks[sel]
            val total = t.mixSec.sum()
            details.addView(TextView(this).apply {
                text = "Week of ${monday.format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault()))} · ${if (total > 0) SubtModel.time(total) else "no runs"}"
                setTextColor(0xFFF2F4F8.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setPadding(0, dp(8), 0, dp(2))
            })
            if (total > 0) for (k in 4 downTo 0) details.addView(
                BandViews.statRow(this, MIX_NAMES[k], t.mixSec[k], t.mixSec[k] / total * 100, t.mixM[k], decimals = 1, pctColor = MIX_COLORS[k]))
            if (monday == Goals.monday(LocalDate.now())) WeekMetrics.subtBySunday(Prefs.snapshot(this)?.week.orEmpty(), t.mixSec[Zones.MIX_SUBT], total, LocalDate.now())?.let { (sub, pct) ->
                details.addView(BandViews.statRow(this, "SubT by Sunday, as planned", sub, pct, 0.0, decimals = 1, pctColor = MIX_COLORS[Zones.MIX_SUBT]).also { r -> (r.getChildAt(3) as? TextView)?.text = "" })
            }
        }
        // a quick tap picks the week (as before); hold and slide reads each week
        Scrubber.attach(iv, hold = true, onTap = { x, _ ->
            val i = (x / iv.width.coerceAtLeast(1) * weeks.size).toInt().coerceIn(0, weeks.size - 1)
            if (i != sel) { sel = i; fill() }
        }) { x, y ->
            if (iv.width <= 0) return@attach null
            val i = (x / iv.width * weeks.size).toInt().coerceIn(0, weeks.size - 1)
            val (monday, t) = weeks[i]
            val total = t.mixSec.sum()
            val lines = mutableListOf(Scrubber.Line("Week of ${monday.format(DateTimeFormatter.ofPattern("d MMM", Locale.US))} · ${if (total > 0) SubtModel.time(total) else "no runs"}"))
            val dots = ArrayList<Scrubber.Dot>()
            if (total > 0) {
                for (k in 0..4) if (t.mixSec[k] > 0) lines += Scrubber.Line(
                    if (k == Zones.MIX_EASY) "Easy ${(t.mixSec[k] / total * 100).roundToInt()}% (${SubtModel.time(t.mixSec[k])})" else "${MIX_NAMES[k]} ${(t.mixSec[k] / 60).roundToInt()}′", MIX_COLORS[k])
                val d = resources.displayMetrics.density; val top = 14f * d; val bottom = iv.height - 14f * d
                dots += Scrubber.Dot(bottom - (t.mixSec[Zones.MIX_EASY] / total * (bottom - top)).toFloat(), 0xFFFFFFFF.toInt())
            }
            Scrubber.Info(iv.width * (i + 0.5f) / weeks.size, dots, lines)
        }
        fill()
        card.addView(iv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h).apply { topMargin = dp(6) })
        for (grp in listOf(listOf(0, 1, 2), listOf(3, 4))) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, 0) }
            for (k in grp) {
                row.addView(View(this).apply { setBackgroundColor(MIX_COLORS[k]) }, LinearLayout.LayoutParams(dp(9), dp(9)).apply { gravity = Gravity.CENTER_VERTICAL; rightMargin = dp(4) })
                row.addView(TextView(this).apply { text = MIX_NAMES[k]; setTextColor(0xFF9AA3B2.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(12) })
            }
            if (grp.size == 2) {
                row.addView(View(this).apply { background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(0xFFFFFFFF.toInt()) } }, LinearLayout.LayoutParams(dp(7), dp(7)).apply { gravity = Gravity.CENTER_VERTICAL; rightMargin = dp(4) })
                row.addView(TextView(this).apply { text = "Easy share"; setTextColor(0xFF9AA3B2.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f) })
            }
            card.addView(row)
        }
        card.addView(details)
    }

    private fun mixBitmap(w: Int, h: Int, weeks: List<Pair<LocalDate, Zones.Total>>, sel: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val d = resources.displayMetrics.density
        val n = weeks.size
        val top = 14f * d; val bottom = h - 14f * d
        val slot = w.toFloat() / n
        val maxSec = weeks.maxOf { it.second.mixSec.sum() }.coerceAtLeast(1.0)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 8f * d; color = 0xFF6B7386.toInt(); textAlign = Paint.Align.CENTER }
        val orange = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9f * d; color = BandViews.ORANGE; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
        val fmt = DateTimeFormatter.ofPattern("d/M", Locale.getDefault())
        for (i in 0 until n) {
            val t = weeks[i].second
            val x0 = i * slot + slot * 0.15f; val x1 = (i + 1) * slot - slot * 0.15f
            val cx = (x0 + x1) / 2
            if (i == sel) { p.color = 0x22FFFFFF; c.drawRect(i * slot, 0f, (i + 1) * slot, h.toFloat(), p) }
            var y = bottom
            for (k in 0 until 5) {
                val bh = (t.mixSec[k] / maxSec * (bottom - top)).toFloat()
                if (bh <= 0f) continue
                p.color = MIX_COLORS[k]
                c.drawRect(x0, y - bh, x1, y, p)
                y -= bh
            }
            val subtMin = (t.mixSec[Zones.MIX_SUBT] / 60.0).roundToInt()
            if (subtMin > 0) c.drawText("$subtMin′", cx, y - 3f * d, orange)
            val total = t.mixSec.sum()
            if (total > 0) {
                val share = t.mixSec[Zones.MIX_EASY] / total
                val dy = bottom - (share * (bottom - top)).toFloat()
                p.color = 0xFF161A22.toInt(); c.drawCircle(cx, dy, 3.6f * d, p)
                p.color = 0xFFFFFFFF.toInt(); c.drawCircle(cx, dy, 2.6f * d, p)
            }
            c.drawText(weeks[i].first.format(fmt), cx, h - 3f * d, txt)
        }
        return bmp
    }

    /** Minutes per week as bars, the current (last) week bright, the max labelled top-left, month letters underneath. */
    private fun trendBitmap(w: Int, h: Int, mins: List<Double>, mondays: List<LocalDate>, barColor: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val d = resources.displayMetrics.density
        val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9f * d; this.color = 0xFF6B7386.toInt() }
        val top = 11f * d; val bottom = h - 12f * d
        val max = mins.maxOrNull() ?: 0.0
        val n = mins.size
        val slot = w.toFloat() / n
        val bar = Paint(Paint.ANTI_ALIAS_FLAG)
        for (i in 0 until n) {
            val x0 = i * slot + slot * 0.15f; val x1 = (i + 1) * slot - slot * 0.15f
            val last = i == n - 1
            bar.color = if (last) barColor else (barColor and 0x00FFFFFF) or 0x66000000
            val bh = if (max > 0) ((mins[i] / max) * (bottom - top)).toFloat() else 0f
            c.drawRoundRect(RectF(x0, bottom - maxOf(bh, if (mins[i] > 0) 1.5f * d else 0f), x1, bottom), 2f * d, 2f * d, bar)
            if (i == 0 || mondays[i].month != mondays[i - 1].month) {
                val letter = mondays[i].month.getDisplayName(java.time.format.TextStyle.NARROW, Locale.getDefault())
                c.drawText(letter, x0, h - 2f * d, txt)
            }
        }
        if (max > 0) c.drawText("${max.roundToInt()}′", 0f, 9f * d, txt)
        return bmp
    }

    private fun note(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(0xFF9AA3B2.toInt())
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setPadding(dp(8), dp(12), dp(8), dp(12))
    }

    /** Sessions grouped by day, newest first: today, then back day by day; what is still to come follows, in date order. */
    private fun fillSessions(list: LinearLayout, items: List<Workout>) {
        val today = LocalDate.now()
        val t = today.toString()
        val byDay = SessionOrder.newestFirst(items.groupBy { it.date }, t)
        val f = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())
        for ((date, sessions) in byDay) {
            val d = runCatching { LocalDate.parse(date) }.getOrNull()
            val load = LoadFactors.sum(sessions)
            list.addView(TextView(this).apply {
                if (date == byDay.first().first) tag = "sessions"
                text = (if (date == t) "Today · " else "") + (d?.format(f) ?: date) + if (load > 0) "  ·  $load" else ""
                setTextColor(if (date == t) 0xFF4EA1FF.toInt() else 0xFF6B7386.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                letterSpacing = 0.04f
                setPadding(dp(4), dp(12), dp(4), dp(2))
            })
            for (w in sessions) list.addView(sessionRow(list, w, missed = w.status != WorkoutStatus.DONE && date < t))
        }
    }

    private fun sessionRow(parent: ViewGroup, w: Workout, missed: Boolean): View {
        val row = layoutInflater.inflate(R.layout.widget_workout_row, parent, false)
        val status = row.findViewById<TextView>(R.id.row_status)
        val name = row.findViewById<TextView>(R.id.row_name)
        when {
            w.status == WorkoutStatus.DONE -> { status.text = "✓"; status.setTextColor(WidgetRenderer.UP); name.setTextColor(WidgetRenderer.DIM) }
            missed -> { status.text = "✕"; status.setTextColor(0xFF6B7386.toInt()); name.setTextColor(0xFF6B7386.toInt()) }
            w.status == WorkoutStatus.RACE -> { status.text = "★"; status.setTextColor(WidgetRenderer.PLANNED) }
            else -> { status.text = "○"; status.setTextColor(WidgetRenderer.PLANNED) }
        }
        row.findViewById<TextView>(R.id.row_sport).text = WidgetRenderer.sportIcon(w.type)
        name.text = w.name
        val zr = w.activityId?.let { aid -> Prefs.zones(this).firstOrNull { it.id == aid } }
        val inTarget = when {
            zr == null -> ""
            zr.subt && zr.subtWorkSec > 0 -> " · ${(zr.subtInSec / 60).roundToInt()}′ in target"
            zr.long && zr.longSec > 0 -> " · ${(zr.longSec / 60).roundToInt()}′ aerobic"
            !zr.subt && !zr.long && zr.bandSec.getOrElse(0) { 0.0 } + zr.bandSec.getOrElse(1) { 0.0 } > 0 ->
                " · ${((zr.bandSec[0] + zr.bandSec[1]) / 60).roundToInt()}′ under 135"
            else -> ""
        }
        row.findViewById<TextView>(R.id.row_meta).text = WidgetRenderer.meta(w) + inTarget + (if (missed) " · missed" else "") + (if (w.activityId != null) "  ›" else "")
        // Done workouts open the detail screen (steps against targets)
        if (w.activityId != null) row.setOnClickListener { GymRoute.open(this, w) }
        return row
    }

    // ---------------------------------------------------------------- drawing

    private fun applyInto(parent: ViewGroup, rv: RemoteViews, heightPx: Int) {
        try {
            parent.addView(rv.apply(this, parent), ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heightPx))
        } catch (e: Exception) {
            parent.addView(note("Couldn't draw this screen · try again").also { ErrText.log("draw screen", e) })
        }
    }

    /**
     * Press and drag on the Today chart to read any day: the numbers above switch to that day's
     * Fitness, Fatigue and Form and a crosshair marks it. Releasing returns to today.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun enableScrub(root: View, swipe: android.view.GestureDetector? = null) {
        val iv = root.findViewById<android.widget.ImageView>(R.id.trend_chart) ?: return
        val period = Prefs.period(this, WidgetRenderer.APP_ID)
        val snap = Prefs.snapshot(this) ?: return
        val (days, future) = WidgetRenderer.chartSeries(snap, period, snap.today == LocalDate.now().toString())
        if (days.size < 2) return
        val d = resources.displayMetrics.density
        val ctlV = root.findViewById<TextView>(R.id.ctl_value); val ctlD = root.findViewById<TextView>(R.id.ctl_delta)
        val atlV = root.findViewById<TextView>(R.id.atl_value); val atlD = root.findViewById<TextView>(R.id.atl_delta)
        val formV = root.findViewById<TextView>(R.id.form_value); val formZ = root.findViewById<TextView>(R.id.form_zone)
        // The scrubbed date goes on its own line: the card's title line (never squeezed next to Fitness), and Min shows after Form
        val titleV = root.findViewById<TextView>(R.id.title)
        val minCol = root.findViewById<View>(R.id.min_col); val minV = root.findViewById<TextView>(R.id.min_value)
        val minLine = if (snap.today == LocalDate.now().toString())
            runCatching { WhatIf.minFitness(snap, LocalDate.now(), java.time.LocalTime.now().hour >= 20) }.getOrNull() else null
        val df = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())
        // The chart draws history + only the future days after the last history day
        val chartDays = days + future.filter { it.date > days.last().date }
        var lastI = -1
        iv.setOnTouchListener { v, e ->
            swipe?.onTouchEvent(e)   // a fast horizontal fling moves to the what-if pages
            val labels = v.height / d >= 110
            if (v.width <= 0 || v.height <= 0) return@setOnTouchListener false
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_MOVE -> try {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    val i = Charts.combinedIndexAt(e.x, chartDays.size, v.width, d, labels)
                    if (i == lastI) return@setOnTouchListener true
                    lastI = i
                    val day = chartDays[i]
                    iv.setImageBitmap(Charts.combined(days, v.width, v.height, d, WidgetRenderer.TILE_BG, labels, highlight = i, future = future, minLine = minLine))
                    val z = FormZone.of(day.shownForm)
                    ctlV?.text = day.ctl.roundToInt().toString()
                    titleV?.text = (runCatching { LocalDate.parse(day.date).format(df) }.getOrDefault(day.date) + if (i > days.lastIndex) " · plan" else "")
                        .uppercase(Locale.getDefault())
                    ctlD?.text = ""
                    val mv = if (i > days.lastIndex) minLine?.get(day.date) else null
                    minCol?.visibility = if (mv != null) View.VISIBLE else View.GONE
                    if (mv != null) minV?.text = mv.roundToInt().toString()
                    atlV?.text = day.atl.roundToInt().toString(); atlD?.text = ""
                    formV?.text = FormCalc.fmt(day.shownForm); formV?.setTextColor(z.color)
                    formZ?.text = z.label; formZ?.setTextColor(z.color)
                    true
                } catch (t: Throwable) { true }
                // Rebuild after the touch has finished (removing views mid-touch crashes Android)
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> { lastI = -1; content.post { drawContent() }; true }
                else -> true
            }
        }
    }

    private fun drawContent() {
        // callbacks from background threads (network loads, the updater) can arrive after the screen is gone
        if (isFinishing || isDestroyed) return
        val d = resources.displayMetrics.density
        var wDp = ((content.width - content.paddingLeft - content.paddingRight) / d).roundToInt()
        var hDp = ((content.height - content.paddingBottom) / d).roundToInt()
        if (wDp <= 0 || hDp <= 0) {
            // Wait for layout, but not forever: fall back to the screen size
            if (layoutRetries++ < 20) { content.post { drawContent() }; return }
            wDp = (resources.displayMetrics.widthPixels / d).roundToInt() - 24
            hDp = (resources.displayMetrics.heightPixels / d).roundToInt() - 200
        }
        layoutRetries = 0
        drawTop(tab == Tab.HOME && TravelUi.focusActive(this))
        if (tab == Tab.WEEK) {
            if (buildOpen) drawBuild(wDp) else drawWeek(wDp, hDp)
            return
        }
        val full = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        // Build SubT sub-screens before clearing, so the scroll position can be kept
        val subtPage: View? = if (tab == Tab.SUBT && subtView != SubtView.PACE) {
            val screens = AppScreens(this, wDp) { drawContent() }
            when (subtView) {
                SubtView.GOAL -> scrollPage("goal") { screens.goal(it) }
                SubtView.ANALYSIS -> {
                    loadReps(force = false)
                    val cached = Prefs.subtReps(this)
                    scrollPage("analysis") { screens.subtAnalysis(it, cached?.second, cached?.first, repsLoading, repsError) { loadReps(force = true); drawContent() } }
                }
                SubtView.FORECAST -> scrollPage("forecast") { screens.sub3Forecast(it) }
                else -> scrollPage("plan") { screens.sub3Plan(it) }
            }
        } else null
        content.removeAllViews()
        try {
            when (tab) {
                Tab.WEEK -> Unit
                Tab.HOME -> content.addView(scrollPage("home") { col ->
                    // Verdict, the full view (chart scrubbable), today's power targets, the week checklist, streak
                    val screens = AppScreens(this, wDp) { drawContent() }
                    // Travel mode: on travel days with Focus on, the focus view replaces the cards; otherwise the ticker, steps pill and walk card on top
                    val focus = TravelUi.focusActive(this)
                    if (focus) runCatching { TravelUi.focus(this, col, wDp) { content.post { drawContent() } } }.onFailure { DebugLog.error("travel focus view", it) }
                    else {
                        runCatching { TravelUi.homeTop(this, col) { content.post { drawContent() } } }
                        runCatching { ReportData.bar(this, col) }.onFailure { DebugLog.error("report bar", it) }
                        runCatching { Missed.card(this, col) { content.post { drawContent() } } }.onFailure { DebugLog.error("missed card", it) }
                    }
                    // Cards in the order set in Settings → Home screen
                    val groups = LinkedHashMap<String, IntRange>()
                    if (!focus) for (key in HomeOrder.load(this)) { val from = col.childCount; when (key) {
                        "verdict" -> screens.verdictCard(col)
                        "tomorrow" -> runCatching { TomorrowLine.card(this, col) }.onFailure { DebugLog.error("tomorrow line", it) }
                        "habits" -> runCatching { HabitsUi.todayCard(this, col) { content.post { drawContent() } } }.onFailure { DebugLog.error("habits card", it) }
                        "window" -> {
                            runCatching { screens.runWindowCard(col) }
                            runCatching { BodyClockUi.card(this, col) { content.post { drawContent() } } }.onFailure { DebugLog.error("body clock card", it) }
                        }
                        "hikes" -> runCatching { HikeUi.todayCard(this, col) { content.post { drawContent() } } }.onFailure { DebugLog.error("hikes card", it) }
                        "busy" -> runCatching { BusyUi.todayCard(this, col) }.onFailure { DebugLog.error("busy today card", it) }
                        "coach" -> screens.coachRepliedCard(col)
                        "boost" -> runCatching { LongBoostUi.card(this, col) { content.post { drawContent() } } }.onFailure { DebugLog.error("long-run boost card", it) }
                        "gym" -> runCatching { GymCards.today(this, col) { drawContent() } }
                        "today" -> {
                            val chartH = (hDp * 0.6).roundToInt().coerceAtLeast(300)   // leave room so the next card peeks in
                            // What-if pages (Settings → What-if pages): page 0 is the chart below, exactly as it is
                            val wi = WhatIfUi(this) { p -> whatIfPage = p; content.post { drawContent() } }
                            val wiPages = runCatching { WhatIfUi.available(this) }.getOrDefault(emptyList())
                            if (whatIfPage > wiPages.size) whatIfPage = 0
                            // Round ‹ › buttons above the card (swiping and the dots stay)
                            if (wiPages.isNotEmpty()) wi.chips(col, whatIfPage, wiPages)
                            if (whatIfPage > 0) {
                                wi.build(col, wiPages[whatIfPage - 1], whatIfPage, wiPages.size, wDp)
                            } else {
                            applyInto(col, WidgetRenderer.buildFull(this, WidgetRenderer.APP_ID, wDp, chartH, inApp = true), dp(chartH))
                            col.getChildAt(col.childCount - 1)?.let { card ->
                                // ⚠ beside the time: tap for why the last update failed
                                if (Prefs.error(this) != null && !Prefs.isRefreshing(this)) card.findViewById<View>(R.id.updated)?.setOnClickListener { TodayRefresh.explain(this) }
                                enableScrub(card, if (wiPages.isNotEmpty()) wi.swipeDetector(0, wiPages.size) else null)
                                if (wiPages.isNotEmpty()) wi.dots(col, 0, wiPages.size)
                                // Today's done workouts open their detail screen
                                val rows = card.findViewById<ViewGroup>(R.id.workouts)
                                val todays = Prefs.snapshot(this)?.takeIf { it.today == LocalDate.now().toString() }?.workouts.orEmpty()   // an older day's rows aren't drawn
                                // workouts the build-in / build-out / taper picks changed or added carry a small tag (tap: Changes page)
                                val phaseTags = if (rows != null && todays.any { it.eventId != null }) runCatching { PhaseStore.tags(this) }.getOrDefault(emptyMap()) else emptyMap()
                                if (rows != null) for (i in 0 until minOf(rows.childCount, todays.size)) {
                                    val w = todays[i]
                                    val row = rows.getChildAt(i)
                                    w.eventId?.let { id -> phaseTags[id] }?.let { tag -> runCatching { PhaseUi.addTag(this, row, tag) } }
                                    if (w.activityId != null) { row.setOnClickListener { GymRoute.open(this, w) }; addChevron(row) }
                                    // a planned session not done: tap for its details; "Remove from intervals.icu" is inside (asked first, with Undo)
                                    else if (DayRemove.removable(w)) { row.setOnClickListener { SessionSheet.show(this, w) { content.post { drawContent() } } }; addChevron(row) }
                                }
                                // Long-press the chart card, or tap Coach › under it
                                CoachSheet.attachBelow(this, col, card) { Coach.load(this) }
                            }
                            }
                            col.addView(View(this), LinearLayout.LayoutParams(1, dp(10)))
                        }
                        "deviations" -> screens.deviationsCard(col)
                        "power" -> screens.todayPowerCard(col)
                        "recent" -> screens.recentWorkoutsCard(col)
                        "checklist" -> screens.weekChecklist(col)
                        "streak" -> screens.streakLine(col)
                    }; if (col.childCount > from) groups[key] = from until col.childCount }
                    // Long-press a card (where the card has no long-press of its own) and drag it up or down: the new order is saved
                    if (!focus) runCatching { HomeDrag.attach(this, col, groups) { content.post { drawContent() } } }.onFailure { DebugLog.error("home drag", it) }
                    if (!focus) runCatching { BodyClockUi.lines(this, col) { content.post { drawContent() } } }.onFailure { DebugLog.error("body clock lines", it) }
                    // Food from Cadence: one line at the very bottom (only once a day has come in)
                    runCatching { CoachUi.todayStrip(this, col) }.onFailure { DebugLog.error("coach today strip", it) }
                    runCatching { FoodUi.todayLine(this, col) }.onFailure { DebugLog.error("food today line", it) }
                }, full)
                Tab.COACH -> content.addView(scrollPage("coach") { col ->
                    runCatching { CoachUi.render(this, col) { content.post { drawContent() } } }.onFailure { DebugLog.error("coach tab", it) }
                }, full)
                Tab.PLAN -> content.addView(scrollPage("plan") { col ->
                    PlanUi(this, { content.post { drawContent() } }, { openBuildPage() }, { page -> openWhatIfPage(page) }).draw(col)
                }, full)
                Tab.STREAKS -> if (calendarOpen || run { loadLongHistory(force = false); false }) {
                    loadLongHistory(force = false)
                    content.addView(scrollPage("cal") {
                        AppScreens(this, wDp) { drawContent() }.streakCalendar(it, Prefs.longHistory(this)?.second, histLongLoading, histLongError,
                            calendarMulti, calendarYear, histLongUnread, calendarBlock) { loadLongHistory(force = true); drawContent() }
                    }, full)
                } else if (stepsOpen) content.addView(scrollPage("steps") { col ->
                    StepsUi.section(this, col, wDp, onChange = { content.post { drawContent() } }) { Prefs.credentials(this)?.let { cr -> Thread { runCatching { StepsStore.sync(this, cr, force = true) }; runOnUiThread { drawContent() } }.start() } }
                }, full)
                else content.addView(scrollPage("streaks") { AppScreens(this, wDp) { drawContent() }.streaks(it) }, full)
                Tab.POWER -> content.addView(scrollPage("power$powerView") { AppScreens(this, wDp) { drawContent() }.power(it, powerView) }, full)
                Tab.RACE -> {
                    loadHistory(force = false)
                    if (racePast) content.addView(scrollPage("past") {
                        AppScreens(this, wDp) { drawContent() }.pastRaces(it, histLoading, histError) { loadHistory(force = true); drawContent() }
                    }, full)
                    else content.addView(AppScreens(this, wDp).race(raceIndex), full)
                }
                Tab.RECOVERY -> content.addView(AppScreens(this, wDp).recovery(Prefs.period(this, WidgetRenderer.APP_ID).let { if (it < 14) 14 else it }), full)
                Tab.SUBT -> if (subtPage != null) content.addView(subtPage, full) else {
                    // SubT: the widget card at a comfortable height, then the goal projection below
                    val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
                    val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    sv.addView(col)
                    val cardH = minOf(hDp, 340)
                    applyInto(col, ExtraWidgets.buildSubt(this, wDp, cardH, inApp = true), dp(cardH))
                    // SubT pace chart: touch and drag to read each month
                    col.getChildAt(col.childCount - 1)?.findViewById<android.widget.ImageView>(R.id.subt_chart)?.let { iv ->
                        val bmp = (iv.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                        val hits = ChartHits.named("subt")
                        if (bmp != null && hits != null) Scrub.attach(iv, bmp, hits)
                    }
                    col.getChildAt(col.childCount - 1)?.let { card -> CoachSheet.attachBelow(this, col, card) { Coach.subt(this) } }
                    col.addView(View(this), LinearLayout.LayoutParams(1, dp(10)))
                    AppScreens(this, wDp).subtExtras(col)
                    content.addView(sv, full)
                }
            }
        } catch (e: Exception) {
            content.removeAllViews()
            content.addView(note("Couldn't draw this screen · try again").also { ErrText.log("draw screen", e) })
        }
    }
}
