package dev.subt.trainingwidget

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * Navigation run screen (opened from the route map with a GPX file). First a chooser: "Watch navigates" (the route goes to Garmin Connect as
 * a course; the phone uses no GPS) or "Phone navigates" (live turn cues, off-route alerts, turnaround and end, in Wattson's voice with the book
 * paused first). Also: share the run with a contact plus a check-in reminder, an offline copy, a GPS and battery check, and "Get to the start".
 * The phone's GPS is only on while navigating (or for the one fix of the check / the arrow to the start, while this screen is open).
 */
class NavRunActivity : Activity(), LocationListener {
    companion object {
        const val EXTRA_GPX = "gpx"
        const val EXTRA_TITLE = "title"
        private const val REQ_LOC = 0x4E60
        private const val REQ_NOTE = 0x4E61
        /** Farther than this from the start: offer directions to it. */
        const val START_NEAR_M = 100.0
        private const val AT_START_M = 30.0
        private const val FIX_TIMEOUT_MS = 30_000L
        /** When your easy pace isn't known yet. */
        private const val DEFAULT_SPEED = 2.7
        private const val K_CHECKIN = "checkin_on"
        private const val K_OFFLINE = "offline_on"

        fun intent(ctx: Context, gpx: String, title: String): Intent =
            Intent(ctx, NavRunActivity::class.java).putExtra(EXTRA_GPX, gpx).putExtra(EXTRA_TITLE, title)
    }

    private enum class Mode { LOADING, PICK, CHOOSE, CHECK, TO_START, LIVE }
    private enum class Ta { ROUTE, HALF, TIME }

    private lateinit var ui: GymUi
    private lateinit var col: LinearLayout
    private val main = Handler(Looper.getMainLooper())
    private var mode = Mode.LOADING
    private var plan: NavPlan? = null
    private var gpxPath: String? = null
    private var titleIn: String? = null
    private var speed = DEFAULT_SPEED
    private var speedKnown = false
    private var ta = Ta.ROUTE
    private var planMin: Int? = null
    private var offlineSaved = false

    // the check / the arrow (activity GPS; off whenever this screen is paused)
    private var lm: LocationManager? = null
    private var listening = false
    private var fix: Location? = null
    private var fixTimedOut = false
    private var battery: Int? = null
    private var arrow: NavArrowView? = null
    private var arrowText: TextView? = null
    private var arrowSub: TextView? = null

    // live views
    private var map: NavMapView? = null
    private var bGlyph: TextView? = null
    private var b1: TextView? = null
    private var b2: TextView? = null
    private var b3: TextView? = null
    private var sDone: TextView? = null
    private var sTarget: TextView? = null
    private var sTargetLabel: TextView? = null
    private var sTime: TextView? = null
    private var sNext: TextView? = null
    private var sWarn: TextView? = null
    private var offCard: LinearLayout? = null
    private var offTitle: TextView? = null
    private var offBody: TextView? = null
    private var gpsWarn: TextView? = null
    private var ciLine: TextView? = null

    private val tick = object : Runnable {
        override fun run() { if (mode == Mode.LIVE) updateTime(); main.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        scroll.addView(col)
        setContentView(scroll)
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handle(intent) }

    private fun handle(i: Intent?) {
        if (NavService.running) { plan = NavService.plan ?: plan; mode = Mode.LIVE; render(); return }
        val g = i?.getStringExtra(EXTRA_GPX)
        if (g == null) { if (plan == null) { mode = Mode.PICK; render() }; return }
        load(g, i?.getStringExtra(EXTRA_TITLE))
    }

    private fun load(path: String, title: String?) {
        gpxPath = path; titleIn = title
        mode = Mode.LOADING; render()
        Thread {
            val p = runCatching { NavStore.load(applicationContext, path, title) }.onFailure { DebugLog.error("nav: load failed", it) }.getOrNull()
            val sp = runCatching { RoutePace.speed(applicationContext)?.first }.getOrNull()
            var saved = false
            if (p != null && NavStore.prefs(applicationContext).getBoolean(K_OFFLINE, true)) {
                saved = runCatching { NavStore.saveOffline(applicationContext, p); true }.getOrDefault(false)
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (p == null) { ui.toast("Couldn't read that route (no track in the GPX)"); mode = Mode.PICK; render(); return@runOnUiThread }
                plan = p; offlineSaved = saved || NavStore.hasOffline(this, p.title)
                if (sp != null) { speed = sp; speedKnown = true }
                ta = if (p.naturalTurnaround != null) Ta.ROUTE else Ta.HALF
                planMin = routeMin(p)
                mode = Mode.CHOOSE; render()
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        NavService.listener = { runOnUiThread { onNavChanged() } }
        if (NavService.running && mode != Mode.LIVE) { plan = NavService.plan ?: plan; mode = Mode.LIVE; render() }
        // navigation stopped by itself while this screen was away (screen off): say so now
        else if (!NavService.running && mode == Mode.LIVE) onNavChanged()
        if (mode == Mode.TO_START) startGps()
        // back on the GPS check with no fix (the GPS went off when the screen was left): get the one fix again
        if (mode == Mode.CHECK && fix == null) { fixTimedOut = false; render(); startGps(oneFix = true) }
        main.removeCallbacks(tick); main.post(tick)
    }

    override fun onPause() {
        super.onPause()
        NavService.listener = null
        stopGps()   // GPS is off whenever this screen isn't navigating
        main.removeCallbacks(tick)
    }

    override fun onDestroy() { stopGps(); main.removeCallbacksAndMessages(null); super.onDestroy() }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when (mode) {
            Mode.CHECK, Mode.TO_START -> { stopGps(); mode = Mode.CHOOSE; render() }
            else -> { @Suppress("DEPRECATION") super.onBackPressed() }
        }
    }

    private fun onNavChanged() {
        if (mode == Mode.LIVE && !NavService.running) {
            mode = if (plan != null) Mode.CHOOSE else Mode.PICK
            render(); ui.toast(NavService.stopReason?.let { "Navigation stopped: $it · GPS off" } ?: "Navigation stopped · GPS off")
            return
        }
        if (NavService.running && mode != Mode.LIVE) { plan = NavService.plan ?: plan; mode = Mode.LIVE; render(); return }
        if (mode == Mode.LIVE) { if (map == null && NavService.plan != null) { plan = NavService.plan; render() } else updateLive() }
    }

    // ================================================================ maths for the screen

    /** Planned time for the route at your easy pace, a metre of climb costing 8 m of flat. */
    private fun routeMin(p: NavPlan): Int = ((p.line.total + NavTime.K_CLIMB * p.climbM) / speed / 60.0).toInt().coerceAtLeast(5)

    private fun kind(p: NavPlan): String = when {
        p.outAndBack -> "Out & back"
        RGeo.dist(p.start.lat, p.start.lon, p.line.pts.last().lat, p.line.pts.last().lon) < 150 -> "Loop"
        else -> "One way"
    }

    private fun clock(ms: Long): String { val t = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime(); return RGeo.hhmm(t.hour * 60 + t.minute) }

    /** The turnaround to navigate to: none on a loop or one-way route without a turnaround waypoint. */
    private fun turnM(p: NavPlan): Double? = if (!p.outAndBack && p.turnaroundGpx == null) null else when (ta) {
        Ta.ROUTE -> p.naturalTurnaround
        Ta.HALF -> p.line.total / 2
        Ta.TIME -> p.naturalTurnaround ?: p.line.total / 2
    }

    private fun batteryPct(): Int? = runCatching {
        getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
    }.getOrNull()

    private fun distToStart(p: NavPlan): Double? = fix?.let { RGeo.dist(it.latitude, it.longitude, p.start.lat, p.start.lon) }

    // ================================================================ screens

    private fun render() {
        col.removeAllViews()
        map = null; arrow = null; arrowText = null; arrowSub = null; gpsWarn = null; ciLine = null
        when (mode) {
            Mode.LOADING -> { ui.header(col, titleIn ?: "Navigation", "Reading the route…"); return }
            Mode.PICK -> renderPick()
            Mode.CHOOSE -> renderChoose()
            Mode.CHECK -> renderCheck()
            Mode.TO_START -> renderToStart()
            Mode.LIVE -> renderLive()
        }
    }

    private fun sub(p: NavPlan): String = "${kind(p)} · ${RGeo.miKm(p.line.total)} · ${Fmt.dur(planMin ?: routeMin(p))}"

    private fun renderPick() {
        ui.header(col, "Navigate a route", "Routes kept on this phone")
        val list = NavStore.offline(this)
        val c = ui.card(col)
        if (list.isEmpty()) ui.text(c, "No routes kept on this phone yet. Open a route on the route map and tap Navigate.", 13f, GymColors.DIM)
        for ((t, f) in list) {
            val tv = ui.text(c, "$t ›", 15f, GymColors.LINK, top = 6)
            tv.setPadding(0, ui.dp(8), 0, ui.dp(8))
            tv.setOnClickListener { load(f.absolutePath, t) }
        }
    }

    private fun renderChoose() {
        val p = plan ?: return
        ui.header(col, p.title, sub(p))
        val m = NavMapView(this).apply {
            line = p.line; unpaved = p.unpaved; turnaround = turnM(p); endAlong = p.endAlong
            stretches = p.stretches; turnMarks = p.turns.map { it.along }
            caption = if (offlineSaved) "Offline copy saved" else ""
        }
        ui.addView(col, m, ui.dp(220))

        val nav = ui.card(col).also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(10) }
        ui.label(nav, "Navigate with")
        ui.button(nav, "⌚  Watch navigates · battery saver", primary = true) { watchNavigates(p) }
        ui.text(nav, "Sends the route to Garmin Connect as a course. On the watch: Run › Navigation › Courses › pick it. The phone uses no GPS during the run.", 12f, GymColors.DIM, top = 4)
        ui.button(nav, "📱  Phone navigates") { phoneNavigates() }
        ui.text(nav, "Spoken turns and off-route alerts in Wattson's voice, book paused first. Uses the phone's GPS only while navigating.", 12f, GymColors.DIM, top = 4)

        val t = ui.card(col)
        if (p.outAndBack || p.naturalTurnaround != null) {
            ui.label(t, "Turnaround", note = "Route point: the GPX's turnaround (or the farthest point). By time: worked out again as you run, from your pace and the climb, so you're back at the planned time.")
            val chips = ArrayList<TextView>()
            if (p.naturalTurnaround != null) chips += ui.chip("Route point", ta == Ta.ROUTE) { ta = Ta.ROUTE; render() }
            chips += ui.chip("Halfway", ta == Ta.HALF) { ta = Ta.HALF; render() }
            if (p.outAndBack) chips += ui.chip("By time", ta == Ta.TIME) { ta = Ta.TIME; render() }
            ui.chipRow(t, chips)
            if (ta == Ta.TIME) {
                val opts = listOf(30, 45, 60, 75, 90, 120)
                ui.chipRow(t, opts.map { mn -> ui.chip(Fmt.dur(mn), planMin == mn) { planMin = mn; render() } })
                ui.text(t, "Back by ${Fmt.dur(planMin ?: routeMin(p))} after you start" + (if (!speedKnown) " (pace estimated until you've run 2 minutes)" else ""), 12f, GymColors.DIM, top = 6)
            } else turnM(p)?.let { ui.text(t, "Turnaround at ${RGeo.mi(it)} · end at ${RGeo.mi(p.endAlong)}", 12f, GymColors.DIM, top = 6) }
        } else {
            ui.label(t, "Route")
            ui.text(t, "End at ${RGeo.mi(p.endAlong)} · ${p.turns.size} turns" + (if (p.climbM > 5) " · " + RGeo.ftM(p.climbM) else ""), 13f, GymColors.DIM, top = 4)
        }
        if (p.stretches.isNotEmpty()) ui.text(t, "⚠ " + p.stretches.size + " stretch" + (if (p.stretches.size > 1) "es" else "") + " with no sidewalk: warned as you get near", 12f, GymColors.WARN, top = 6)

        val b = ui.card(col)
        ui.label(b, "Before you go")
        val checkOn = NavStore.prefs(this).getBoolean(K_CHECKIN, true)
        ui.button(b, "Share run") { shareRun(p) }
        ui.text(b, "A text with a map link and when you expect to be back, to a contact you pick.", 12f, GymColors.DIM, top = 4)
        ui.chipRow(b, listOf(ui.chip(if (checkOn) "✓ Check-in reminder" else "Check-in reminder", checkOn) {
            NavStore.prefs(this).edit().putBoolean(K_CHECKIN, !checkOn).apply(); render()
        }))
        ui.text(b, "If you're not back by the finish + ${NavCheckIn.LATE_MIN} min, a reminder to send them a check-in.", 12f, GymColors.DIM, top = 4)
        val at = NavCheckIn.armedAt(this)
        if (at > 0) {
            val went = NavCheckIn.fired(this) || at <= System.currentTimeMillis()
            ui.text(b, if (went) "Check-in reminder went off at ${clock(at)}" else "Check-in reminder set for ${clock(at)} (timed again from your start when phone navigation starts)",
                13f, if (went) GymColors.WARN else GymColors.GOOD, top = 8)
            ui.smallButtons(b, listOf(Triple("I'm back", false) { NavCheckIn.cancel(this); render() }))
        }
        val offOn = NavStore.prefs(this).getBoolean(K_OFFLINE, true)
        ui.chipRow(b, listOf(ui.chip(if (offlineSaved) "✓ Offline copy saved" else "Keep offline copy", offlineSaved) {
            if (offlineSaved) return@chip
            NavStore.prefs(this).edit().putBoolean(K_OFFLINE, true).apply()
            offlineSaved = runCatching { NavStore.saveOffline(this, p); true }.getOrDefault(false); render()
        }))
        ui.text(b, if (offOn || offlineSaved) "The route and its street names, surfaces and sidewalk notes are kept on this phone, so navigation works with no signal."
            else "Keep the route on this phone for navigation with no signal.", 12f, GymColors.DIM, top = 4)
    }

    private fun renderCheck() {
        val p = plan ?: return
        ui.header(col, p.title, "Phone navigation", onBack = { stopGps(); mode = Mode.CHOOSE; render() })
        val c = ui.card(col)
        ui.label(c, "GPS and battery")
        battery = batteryPct()
        val acc = fix?.accuracy
        if (fix == null && !fixTimedOut) ui.text(c, "Getting GPS… · battery ${battery?.let { "$it%" } ?: "unknown"}", 15f, GymColors.DIM, top = 6)
        else {
            val (line, ok) = NavBattery.check(battery, acc, planMin ?: routeMin(p))
            ui.text(c, line, 15f, if (ok) GymColors.GOOD else GymColors.WARN, top = 6)
            if (battery != null && NavBattery.hoursLeft(battery!!) * 60 < (planMin ?: routeMin(p)))
                ui.text(c, "Low for phone navigation: charge first, or use Watch navigates (the phone then uses no GPS).", 12f, GymColors.DIM, top = 4)
            if (fix == null) ui.text(c, "No GPS fix yet. Step outside, away from tall buildings; navigation keeps trying once started.", 12f, GymColors.DIM, top = 4)
        }

        val d = distToStart(p)
        if (d != null && d > START_NEAR_M) {
            val g = ui.card(col)
            ui.label(g, "Get to the start")
            val f = fix!!
            val brg = bearingTo(f, p.start)
            ui.text(g, "Start is ${NavText.short(d)} away · ${RGeo.compass(brg)}", 15f, top = 6)
            ui.button(g, "Walking directions (Google Maps)") { walkTo(p.start) }
            ui.button(g, "Arrow and distance in the app") { mode = Mode.TO_START; render(); startGps() }
        }
        ui.button(col, "Start navigation", primary = true) { startNav(p) }
        ui.text(col, "Voice: book paused first, never over it", 12f, GymColors.FAINT, top = 10)
    }

    private fun bearingTo(f: Location, to: LL): Double {
        val pr = RGeo.Proj(f.latitude, f.longitude)
        return NavAngles.bearing(pr.x(to.lon), pr.y(to.lat))
    }

    private fun renderToStart() {
        val p = plan ?: return
        ui.header(col, "Get to the start", p.title, onBack = { stopGps(); mode = Mode.CHECK; render() })
        val a = NavArrowView(this)
        arrow = a
        ui.addView(col, a, ui.dp(240), top = 6)
        arrowText = ui.text(col, "Finding you…", 22f, bold = true, top = 10).apply { gravity = Gravity.CENTER }
        arrowSub = ui.text(col, "", 13f, GymColors.DIM, top = 2).apply { gravity = Gravity.CENTER }
        ui.button(col, "Walking directions (Google Maps)") { walkTo(p.start) }
        ui.button(col, "Start navigation now", primary = true) { startNav(p) }
        updateArrow()
    }

    private fun updateArrow() {
        val p = plan ?: return
        val f = fix ?: return
        val d = RGeo.dist(f.latitude, f.longitude, p.start.lat, p.start.lon)
        val brg = bearingTo(f, p.start)
        val heading = if (f.hasBearing() && f.hasSpeed() && f.speed > 0.8f) f.bearing.toDouble() else null
        arrow?.let { if (heading != null) { it.northUp = false; it.angle = NavAngles.norm(brg - heading) } else { it.northUp = true; it.angle = brg } }
        arrowText?.text = NavText.short(d)
        arrowSub?.text = "to the start · head ${RGeo.compass(brg)}" + (if (heading == null) " (arrow points north-up until you move)" else "")
    }

    private fun renderLive() {
        val p = plan ?: NavService.plan
        if (p == null) { ui.header(col, "Navigation", "Starting…"); return }
        plan = p
        // banner
        val ban = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { setColor(0xFF143C28.toInt()); cornerRadius = ui.dpf(22f) }
            setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14))
        }
        bGlyph = TextView(this).apply { text = "↑"; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 44f); typeface = Typeface.DEFAULT_BOLD; setPadding(0, 0, ui.dp(16), 0) }
        ban.addView(bGlyph)
        val bt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        b1 = TextView(this).apply { text = "Getting GPS…"; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f); typeface = Typeface.DEFAULT_BOLD }
        b2 = TextView(this).apply { text = p.title; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f) }
        b3 = TextView(this).apply { setTextColor(GymColors.WARN); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); visibility = View.GONE }
        bt.addView(b1); bt.addView(b2); bt.addView(b3)
        ban.addView(bt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(ban)
        // "Weak GPS · last fix 40 s ago" / "GPS is off": the banner keeps the last cue, this says why it isn't moving
        gpsWarn = ui.text(col, "", 14f, GymColors.WARN, bold = true, top = 8).apply { visibility = View.GONE }

        val t = NavService.tracker
        val m = NavMapView(this).apply {
            line = p.line; unpaved = p.unpaved; turnaround = t?.turnaround; endAlong = p.endAlong; stretches = p.stretches
            turnMarks = t?.turnMarks() ?: p.turns.map { it.along }
            caption = "Map rotates with you" + (if (offlineSaved || NavStore.hasOffline(this@NavRunActivity, p.title)) " · offline copy saved" else "")
        }
        map = m
        ui.addView(col, m, ui.dp(330), top = 10)

        val s = ui.card(col).also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(10) }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun stat(label: String): Pair<TextView, TextView> {
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val v = TextView(this).apply { text = "–"; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f); typeface = Typeface.DEFAULT_BOLD }
            val l = TextView(this).apply { text = label; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) }
            box.addView(v); box.addView(l)
            row.addView(box, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            return v to l
        }
        sDone = stat("done").first
        stat("to turnaround").let { sTarget = it.first; sTargetLabel = it.second }
        sTime = stat("time").first
        s.addView(row)
        sNext = ui.text(s, "", 13f, GymColors.WARN, top = 10)
        sWarn = ui.text(s, "", 13f, GymColors.BAD, top = 4).apply { visibility = View.GONE }

        val oc = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            background = GradientDrawable().apply { setColor(0xFF461818.toInt()); cornerRadius = ui.dpf(22f) }
            setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(14))
        }
        offTitle = TextView(this).apply { setTextColor(GymColors.BAD); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); typeface = Typeface.DEFAULT_BOLD }
        offBody = TextView(this).apply { setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setPadding(0, ui.dp(4), 0, 0) }
        oc.addView(offTitle); oc.addView(offBody)
        offCard = oc
        col.addView(oc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(10) })

        ui.text(col, "Voice: book paused first, never over it", 12f, GymColors.FAINT, top = 2)
        val btns = ArrayList<Triple<String, Boolean, () -> Unit>>()
        btns += Triple("Set turnaround here", false) {
            val tr = NavService.tracker
            if (tr != null) { tr.setTurnaround(tr.currentAlong()); map?.turnaround = tr.turnaround; map?.invalidate(); ui.toast("Turnaround set here") }
        }
        btns += Triple("Stop navigation", true) { confirmStop() }
        val ci = NavCheckIn.armedAt(this)
        if (ci > 0) btns += Triple("I'm back", false) { NavCheckIn.cancel(this); ui.toast("Check-in reminder off"); render() }
        ui.smallButtons(col, btns)
        ciLine = ui.text(col, "", 12f, GymColors.DIM, top = 6)
        updateLive()
    }

    private fun confirmStop() {
        AlertDialog.Builder(this).setTitle("Stop navigation?").setMessage("GPS turns off. The route stays on this phone.")
            .setPositiveButton("Stop") { _, _ -> NavService.stop(this); mode = Mode.CHOOSE; render() }
            .setNegativeButton("Keep going", null).show()
    }

    /** The check-in reminder's real time (navigation times it again from its start, after this screen was drawn). */
    private fun checkInLine(): String? {
        val at = NavCheckIn.armedAt(this).takeIf { it > 0 } ?: return null
        return (if (NavCheckIn.fired(this) || at <= System.currentTimeMillis()) "Check-in reminder went off at " else "Check-in reminder at ") + clock(at)
    }

    private fun updateLive() {
        ciLine?.let { v -> val c = checkInLine(); v.text = c ?: ""; v.visibility = if (c != null) View.VISIBLE else View.GONE }
        gpsWarn?.let { v -> val g = NavService.gpsLine; v.text = g ?: ""; v.visibility = if (g != null && NavService.state != null) View.VISIBLE else View.GONE }
        val st = NavService.state ?: run { NavService.gpsLine?.let { b1?.text = it }; updateTime(); return }
        bGlyph?.text = st.glyph
        b1?.text = st.banner.first
        b2?.text = st.banner.second
        b3?.let { v -> val t3 = st.banner.third; v.text = t3 ?: ""; v.visibility = if (t3 != null) View.VISIBLE else View.GONE }
        sDone?.text = Ui.smallKm(RGeo.mi(st.doneM))
        sTarget?.text = st.targetM?.let { Ui.smallKm(RGeo.mi(it)) } ?: "–"
        sTargetLabel?.text = st.targetLabel
        sNext?.text = (st.nextLine ?: "") + (st.nextEtaS?.let { if (st.nextLine != null) " · ETA " + clock(System.currentTimeMillis() + (it * 1000).toLong()) else "" } ?: "")
        sWarn?.let { v -> v.text = st.warn ?: ""; v.visibility = if (st.warn != null) View.VISIBLE else View.GONE }
        offCard?.visibility = if (st.offRoute) View.VISIBLE else View.GONE
        offTitle?.text = st.offTitle ?: ""
        offBody?.text = st.offBody ?: ""
        if (!st.joined && !st.offRoute && st.offM > NavTracker.OFF_M) {
            offCard?.visibility = View.VISIBLE
            offTitle?.text = "Route is ${NavText.short(st.offM)} away"
            offBody?.text = "Head to the start; cues begin once you're on the route"
        }
        map?.let { m -> m.turnaround = NavService.tracker?.turnaround ?: m.turnaround; m.setPos(st.x, st.y, st.heading, st.alongM) }
        updateTime()
    }

    private fun updateTime() {
        val t = NavService.tracker ?: return
        val s = ((System.currentTimeMillis() - t.startMs) / 1000).coerceAtLeast(0)
        sTime?.text = if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60) else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }

    // ================================================================ actions

    /** Watch navigates: the route as a GPX course to Garmin Connect (share sheet). No phone GPS at all. */
    private fun watchNavigates(p: NavPlan) {
        AlertDialog.Builder(this).setTitle("Watch navigates")
            .setMessage("The route goes to Garmin Connect as a course (pick Garmin Connect in the share sheet, then send it to your watch).\n\nOn the watch: Run › Navigation › Courses › pick it.\n\nThe phone uses no GPS during the run.")
            .setPositiveButton("Open share sheet") { _, _ ->
                runCatching {
                    val fn = NavStore.courseFile(this, p, turnM(p))
                    val share = Intent(Intent.ACTION_SEND).setType("application/gpx+xml")
                        .putExtra(Intent.EXTRA_STREAM, LogFileProvider.uriFor(this, fn)).putExtra(Intent.EXTRA_SUBJECT, p.title)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    startActivity(Intent.createChooser(share, "Send the course to Garmin Connect"))
                }.onFailure { ui.toast("Couldn't make the course: ${ErrText.shown("NavRunActivity", it)}") }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun phoneNavigates() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOC)
            return
        }
        fix = null; fixTimedOut = false
        mode = Mode.CHECK; render()
        startGps(oneFix = true)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOC) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) phoneNavigates()
            else ui.toast("Phone navigation needs precise location. Watch navigates works without it.")
        }
    }

    private fun startNav(p: NavPlan) {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) { phoneNavigates(); return }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTE)
        stopGps()
        val planS = if (ta == Ta.TIME && p.outAndBack) (planMin ?: routeMin(p)) * 60 else null
        NavService.start(this, p.file.absolutePath, p.title, turnM(p), planS, planMin ?: routeMin(p))
        mode = Mode.LIVE; render()
    }

    private fun walkTo(to: LL) {
        val nav = Intent(Intent.ACTION_VIEW, Uri.parse(RGeo.mapsNavUri(to.lat, to.lon, false))).setPackage("com.google.android.apps.maps")
        runCatching { startActivity(nav) }.onFailure {
            runCatching { startActivity(WidgetRenderer.browserIntent(this, RGeo.mapsWebUrl(to.lat, to.lon, false))) }.onFailure { ui.toast("No maps app found") }
        }
    }

    /** Share run: a text with a map link and the expected finish to a contact (share sheet); the check-in reminder at finish + 30 min. */
    private fun shareRun(p: NavPlan) {
        val now = System.currentTimeMillis()
        val finish = now + (planMin ?: routeMin(p)) * 60_000L
        val checkOn = NavStore.prefs(this).getBoolean(K_CHECKIN, true)
        val late = finish + NavCheckIn.LATE_MIN * 60_000L
        val mid = turnM(p)?.let { p.line.llAt(it) }
        val text = NavShare.text(p.title, p.line.total, clock(finish), NavShare.mapLink(p.start, mid, p.end), if (checkOn) clock(late) else null)
        if (checkOn) NavCheckIn.arm(this, late, clock(finish))
        runCatching {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share run"))
        }.onFailure { ui.toast("No app to share with") }
        if (checkOn) render()
    }

    // ================================================================ activity GPS (the check and the arrow only)

    private var oneFix = false
    private val fixTimeout = Runnable { if (oneFix && listening) { stopGps(); fixTimedOut = true; if (mode == Mode.CHECK) render() } }

    private fun startGps(oneFix: Boolean = false) {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        if (listening) return
        val m = getSystemService(LocationManager::class.java) ?: return
        lm = m
        this.oneFix = oneFix
        runCatching {
            m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
            listening = true
        }.onFailure { ui.toast("GPS isn't available") }
        if (oneFix) { main.removeCallbacks(fixTimeout); main.postDelayed(fixTimeout, FIX_TIMEOUT_MS) }
    }

    private fun stopGps() {
        main.removeCallbacks(fixTimeout)
        if (listening) runCatching { lm?.removeUpdates(this) }
        listening = false
    }

    override fun onLocationChanged(location: Location) {
        fix = location
        when (mode) {
            Mode.CHECK -> {
                // one good fix, then GPS off again
                if (location.accuracy <= 15f || oneFix && fixTimedOut) stopGps()
                render()
            }
            Mode.TO_START -> {
                val p = plan ?: return
                updateArrow()
                if (RGeo.dist(location.latitude, location.longitude, p.start.lat, p.start.lon) <= AT_START_M) {
                    stopGps(); ui.toast("You're at the start"); mode = Mode.CHECK; render()
                }
            }
            else -> stopGps()
        }
    }

    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
    @Deprecated("Deprecated in Java") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
}
