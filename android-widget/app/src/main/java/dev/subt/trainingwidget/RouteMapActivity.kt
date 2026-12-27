package dev.subt.trainingwidget

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * One route on a map: altitude relief (hillshade + height colours + contours) under the OSM streets, paths and water; the route coloured
 * by surface; road-safety flags and ▲ on steep bits; Strava-style buttons (Layers, 3D, locate-me, north-up, ▶ flyover); the elevation
 * profile coloured by grade, which scrubs the map (one finger) or selects a stretch (two); "This route"; Start navigation and Send to
 * watch. Opens a GPX file (extra [EXTRA_GPX], an absolute path, and [EXTRA_TITLE]) or a pick from the route finder ([openPick]).
 * GPS only on locate-me: one fix, then off.
 */
class RouteMapActivity : Activity() {
    companion object {
        const val EXTRA_GPX = "gpx"
        const val EXTRA_TITLE = "title"
        /** Planned start (epoch ms), for the ETA, sun / shade and daylight; else the next quarter hour. */
        const val EXTRA_START = "startMs"
        /** Start the flyover as soon as the route is drawn. */
        const val EXTRA_FLYOVER = "flyover"
        /** Metres along the route to show first (a photo's "Show on map"). */
        const val EXTRA_ALONG = "along"
        /** Where to go to for the start when the course itself begins at your stay (a run-in): lat, lon. */
        private const val EXTRA_JOIN = "join"
        private const val EXTRA_DRIVE = "drive"
        /** Open with the map over the whole screen. */
        const val EXTRA_FULL = "full"
        private const val REQ_LOC = 0x5252
        private const val REQ_FAR = 0x5253
        private const val REQ_PHOTO = 0x5254
        private const val AT_START_M = 150.0
        /** Relief is painted at most this many cells across. */
        private const val RELIEF_PX = 1600
        private const val PREFS = "routemap"

        fun intent(ctx: Context, gpxPath: String, title: String, startMs: Long? = null, flyover: Boolean = false): Intent =
            Intent(ctx, RouteMapActivity::class.java).putExtra(EXTRA_GPX, gpxPath).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_FLYOVER, flyover)
                .apply { if (startMs != null) putExtra(EXTRA_START, startMs) }

        /** The course as a GPX file in filesDir/routes/ (kept on the phone). */
        fun writeRouteFile(ctx: Context, name: String, pts: List<LL>, ele: List<Double?>? = null, prefix: String = ""): File {
            val dir = File(ctx.filesDir, "routes").apply { mkdirs() }
            val f = File(dir, prefix + RouteGpx.fileName(name))
            f.writeText(RouteGpx.write(name, pts, ele))
            return f
        }

        /** Opens a route-finder pick on the map: its course (the run-in when run, out and back or the loop) written as GPX first. */
        fun openPick(a: Activity, o: RouteEngine.Output, pk: RouteFinder.Pick, flyover: Boolean = false, full: Boolean = false) {
            runCatching { a.startActivity(pickIntent(a, o, pk, flyover).putExtra(EXTRA_FULL, full)) }.onFailure { DebugLog.error("route map: open pick", it); android.widget.Toast.makeText(a, "Couldn't open the map: ${it.message}", android.widget.Toast.LENGTH_LONG).show() }
        }

        fun pickIntent(a: Context, o: RouteEngine.Output, pk: RouteFinder.Pick, flyover: Boolean = false): Intent {
            val f = writeRouteFile(a, pk.name, RouteNearStay.course(pk))
            val runIn = pk.access.mode == RouteFinder.Mode.RUN || pk.access.mode == RouteFinder.Mode.DOOR
            return intent(a, f.path, pk.name, o.input.startMs, flyover).putExtra(EXTRA_DRIVE, pk.access.mode == RouteFinder.Mode.DRIVE)
                .apply { if (runIn) putExtra(EXTRA_JOIN, doubleArrayOf(pk.join.lat, pk.join.lon)) }
        }

        /**
         * "Send to watch": the course as a GPX file to the share sheet, so you can open it in Garmin Connect (it saves it as a course for the
         * watch). Heights included when known.
         */
        fun sendToWatch(a: Activity, name: String, pts: List<LL>, ele: List<Double?>? = null) {
            runCatching {
                val fn = RouteGpx.fileName(name)
                val dir = File(a.cacheDir, "shared").apply { mkdirs() }
                File(dir, fn).writeText(RouteGpx.write(name, pts, ele))
                val share = Intent(Intent.ACTION_SEND).setType("application/gpx+xml")
                    .putExtra(Intent.EXTRA_STREAM, LogFileProvider.uriFor(a, fn)).putExtra(Intent.EXTRA_SUBJECT, name)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                a.startActivity(Intent.createChooser(share, "Send to watch: pick Garmin Connect"))
            }.onFailure { android.widget.Toast.makeText(a, "Couldn't make the course file: ${ErrText.shown("RouteMapActivity", it)}", android.widget.Toast.LENGTH_LONG).show() }
        }
    }

    private lateinit var ui: GymUi
    private lateinit var col: LinearLayout
    private lateinit var map: ReliefMapView
    private lateinit var profile: RouteProfileView
    private lateinit var subT: TextView
    private lateinit var elevT: TextView
    private lateinit var hintT: TextView
    private lateinit var startT: TextView
    private lateinit var statusT: TextView
    private lateinit var summary: LinearLayout
    private lateinit var photosBox: LinearLayout
    private lateinit var startBox: LinearLayout
    private var photos: List<RoutePhoto> = emptyList()
    private var awayM: Double? = null
    private var drive: Boolean? = null
    /** No new relief until then, after tiles couldn't be loaded. */
    private var reliefPause = 0L
    private var reliefBusy = false
    private lateinit var layersBox: LinearLayout
    /** What was tapped: a street, a trail or a popular run (hidden until then). */
    private lateinit var infoBox: LinearLayout
    private lateinit var page: ScrollView
    private lateinit var frame: FrameLayout
    private lateinit var fullB: MapSizeButton
    /** The full-screen map while it is open; the page's own views move into it and back. */
    private var fullBox: LinearLayout? = null
    private var popBusy = false
    private lateinit var northB: TextView
    private lateinit var tiltB: TextView
    private lateinit var playB: TextView
    /** Under the map: which way to set off, and the places you pass. */
    private lateinit var wayBox: LinearLayout
    private var spots: List<MapPlaces.Place> = emptyList()

    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val handler = Handler(Looper.getMainLooper())
    private var title = "Route"
    private var src: List<LL> = emptyList()
    private var pts: List<RPoint> = emptyList()
    private var grades = DoubleArray(0)
    private var along: List<Along> = emptyList()
    private var data: Osm.Data? = null
    private var sun: Array<RouteProfile.Sun?>? = null
    private var shadeModel: ShadeModel? = null
    private var grid: ElevGrid? = null
    private var autoTurnM: Double? = null
    private var hours: List<Pair<String, String>> = emptyList()
    private var startMs = 0L
    private var speed: Double? = null
    private var cursor: Int? = null
    private var stretchSel: Pair<Int, Int>? = null
    private var fly: ValueAnimator? = null
    private var marks = Marks(null, emptyList(), emptyList())
    private var marksKey = ""
    /** Bumped by each load and by onDestroy: a background result for an older value is dropped. */
    @Volatile private var gen = 0
    @Volatile private var destroyed = false
    /** The locate-me one-fix request while it waits (removed in onDestroy, so it can't outlive the screen). */
    private var fixListener: LocationListener? = null

    /** Your marks on this route (distances along it only, on this phone): turnaround, bail-outs, notes. */
    private class Marks(val turnM: Double?, val bail: List<Double>, val notes: List<Pair<Double, String>>)

    private val turnM: Double? get() = marks.turnM ?: autoTurnM

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        scroll.addView(col)
        page = scroll
        setContentView(scroll)
        title = intent?.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: "Route"
        startMs = intent?.getLongExtra(EXTRA_START, 0L)?.takeIf { it > 0 } ?: nextQuarter()
        speed = runCatching { RoutePace.speed(this)?.first }.getOrNull()
        build()
        if (intent?.getBooleanExtra(EXTRA_FULL, false) == true) setFull(true)
        load()
    }

    override fun onDestroy() {
        destroyed = true
        gen++   // background work still running finds its result no longer wanted
        fly?.cancel(); handler.removeCallbacksAndMessages(null)
        fixListener?.let { l -> runCatching { getSystemService(LocationManager::class.java)?.removeUpdates(l) } }
        fixListener = null
        super.onDestroy()
    }

    /** Runs [block] on the UI thread if the load [my] is still the current one and the screen is still here. */
    private fun onUi(my: Int, block: () -> Unit) = runOnUiThread { if (my == gen && !destroyed && !isFinishing) block() }

    private fun nextQuarter(): Long { val q = 15 * 60_000L; return (System.currentTimeMillis() / q + 1) * q }

    // ================================================================ layout

    private fun build() {
        val hr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, ui.dp(8)) }
        hr.addView(TextView(this).apply { text = "‹"; textSize = 28f; setTextColor(GymColors.TEXT); setPadding(ui.dp(4), 0, ui.dp(14), 0); setOnClickListener { finish() } })
        val tc = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tc.addView(TextView(this).apply { text = title; textSize = Ui.BIG; setTextColor(GymColors.TEXT); typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); maxLines = 2 })
        subT = TextView(this).apply { text = "Loading the route…"; textSize = Ui.BODY_S; setTextColor(GymColors.DIM) }
        tc.addView(subT)
        hr.addView(tc, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(hr)

        // the map with the buttons on the right, Strava-style
        frame = FrameLayout(this)
        map = ReliefMapView(this)
        map.layers = loadLayers()
        map.clear = getSharedPreferences(PREFS, MODE_PRIVATE).getString("style", "clear") != "relief"
        frame.addView(map, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val btns = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        // Layers: a labelled pill (the round buttons below stay icons)
        btns.addView(roundButton("Layers", "Layers") { layersBox.visibility = if (layersBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE }.apply {
            textSize = 13.5f
            background = GradientDrawable().apply { cornerRadius = ui.dp(22).toFloat(); setColor(0xF0000000.toInt()); setStroke(ui.dp(1), 0xFF2A3040.toInt()) }
            setPadding(ui.dp(14), 0, ui.dp(14), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(44)).apply { bottomMargin = ui.dp(10) }
        })
        fullB = MapSizeButton(this) { setFull(fullBox == null) }
        fullB.layoutParams = LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)).apply { bottomMargin = ui.dp(10) }
        btns.addView(fullB)
        tiltB = roundButton("3D", "Tilt the map") { map.tilt = !map.tilt; tiltB.setTextColor(if (map.tilt) RouteColors.LINK else GymColors.TEXT) }
        btns.addView(tiltB)
        btns.addView(roundButton("◎", "Where am I (one GPS fix)") { locateOnce() })
        northB = roundButton("N", "North up") { map.northUp() }
        btns.addView(northB)
        frame.addView(btns, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { topMargin = ui.dp(10); rightMargin = ui.dp(10) })
        playB = roundButton("▶", "Flyover") { if (fly?.isRunning == true) stopFlyover() else flyover() }
        frame.addView(playB, FrameLayout.LayoutParams(ui.dp(44), ui.dp(44), Gravity.BOTTOM or Gravity.END).apply { bottomMargin = ui.dp(26); rightMargin = ui.dp(10) })
        frame.background = GradientDrawable().apply { cornerRadius = ui.dp(14).toFloat(); setColor(RouteColors.MAP_BG) }
        frame.clipToOutline = true
        col.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        map.onBearing = { b -> northB.rotation = -b }
        map.onRouteTap = { i -> stopFlyover(); setCursor(i) }
        map.onLabelTap = { labelActions() }
        map.onNameTap = { showName(it) }
        map.onPopularTap = { showPopular(it) }
        map.onPinTap = { i -> openPhoto(i) }
        map.onMoved = { handler.removeCallbacks(reliefLater); handler.postDelayed(reliefLater, 500) }
        wayBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; setPadding(ui.dp(4), 0, ui.dp(4), 0) }
        col.addView(wayBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
        statusT = ui.text(col, "", Ui.SMALL, GymColors.DIM, top = 6)

        // Layers
        layersBox = ui.card(col).also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(8) }
        layersBox.visibility = View.GONE
        drawLayers()
        infoBox = ui.card(col).also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(8) }
        infoBox.visibility = View.GONE

        // the profile
        val pc = ui.card(col).also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(8) }
        elevT = ui.text(pc, "Elevation", Ui.LEAD, GymColors.TEXT, bold = true)
        profile = RouteProfileView(this)
        ui.addView(pc, profile, top = 4)
        hintT = ui.text(pc, "Drag to scrub (the dot moves on the map) · two fingers select a stretch", Ui.SMALL, GymColors.FAINT, top = 2)
        profile.onCursor = { i -> stopFlyover(); setCursor(i, fromProfile = true) }
        profile.onStretch = { a, b -> stopFlyover(); setStretch(a, b) }
        startT = ui.text(pc, "", Ui.BODY_S, GymColors.LINK, top = 8).apply { setOnClickListener { pickStart() } }
        drawStart()

        // photos along the way (hidden until there are some), and getting to the start
        photosBox = ui.card(col).apply { visibility = View.GONE }
        startBox = ui.card(col).apply { visibility = View.GONE }

        // This route
        summary = ui.card(col)
        ui.text(summary, "This route", Ui.LEAD, GymColors.TEXT, bold = true)
        ui.text(summary, "Working it out…", Ui.BODY_S, GymColors.DIM, top = 6)

        // buttons
        val bc = ui.card(col)
        ui.button(bc, "Start navigation", primary = true) { startNavigation() }
        ui.button(bc, "→ Send to watch") { sendCourse() }
        ui.button(bc, "Open in…") { openIn() }
        ui.text(bc, "Send to watch opens the share list: pick Garmin Connect and it saves the route as a course; then send it to your watch.", Ui.SMALL, GymColors.DIM, top = 6)
        ui.text(col, "Map data © OpenStreetMap contributors · terrain: AWS Terrain Tiles (Mapzen, USGS and others) · sun: NOAA", Ui.LABEL, GymColors.FAINT, top = 4)
    }

    private fun roundButton(t: String, desc: String, onClick: () -> Unit) = TextView(this).apply {
        text = t; textSize = 15f; gravity = Gravity.CENTER; setTextColor(GymColors.TEXT); typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        contentDescription = desc
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xF0000000.toInt()); setStroke(ui.dp(1), 0xFF2A3040.toInt()) }
        layoutParams = LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)).apply { bottomMargin = ui.dp(10) }
        setOnClickListener { onClick() }
    }

    private fun drawLayers() {
        layersBox.removeAllViews()
        ui.text(layersBox, "Layers", Ui.HEAD, GymColors.TEXT, bold = true)
        val st = FlowRow(this, ui.dp(6))
        for ((clear, t) in listOf(true to "Clear map", false to "Relief map")) st.addView(ui.chip(t, map.clear == clear) {
            if (map.clear != clear) {
                map.clear = clear
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("style", if (clear) "clear" else "relief").apply()
                repaintRelief(); drawLayers()
            }
        })
        layersBox.addView(st, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
        val f = FlowRow(this, ui.dp(6))
        for (l in MapLayer.entries) {
            if (map.clear && l == MapLayer.RELIEF) continue   // height colours belong to the relief map
            val on = l in map.layers
            f.addView(ui.chip(l.label, on) {
                map.layers = if (on) map.layers - l else map.layers + l
                saveLayers(map.layers)
                if (l == MapLayer.RELIEF || l == MapLayer.CONTOURS) repaintRelief()
                if (l == MapLayer.POPULAR && !on) loadPopular()
                drawLayers()
            })
        }
        layersBox.addView(f, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
        if (map.clear) ui.text(layersBox, "Labels without room show when you zoom in; a coloured dot on the route is a sidewalk note: tap the route there. Shade is at the time you'd pass. Hills are faint here: Relief map has the height colours.", Ui.SMALL, GymColors.FAINT, top = 6)
        else ui.text(layersBox, "Relief: pale = high, green = low; off shows shading only. Shade is at the time you'd pass each point. Tap a name or a popular run for more.", Ui.SMALL, GymColors.FAINT, top = 6)
    }

    private fun loadLayers(): Set<MapLayer> {
        val s = getSharedPreferences(PREFS, MODE_PRIVATE).getStringSet("layers", null) ?: return MapLayer.entries.filter { it.default }.toSet()
        // names came later: on until you switch them off
        val seen = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("names_seen", false)
        return MapLayer.entries.filter { it.name in s || (it == MapLayer.NAMES && !seen) }.toSet()
    }

    private fun saveLayers(l: Set<MapLayer>) = getSharedPreferences(PREFS, MODE_PRIVATE).edit().putStringSet("layers", l.map { it.name }.toSet()).putBoolean("names_seen", true).apply()

    // ================================================================ full screen, names, popular runs

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (fullBox != null) setFull(false) else @Suppress("DEPRECATION") super.onBackPressed() }

    /** The map over the whole screen with a small profile under it, and back; nothing is loaded again. */
    private fun setFull(on: Boolean) {
        if (on == (fullBox != null)) return
        fun move(v: View, to: LinearLayout, lp: LinearLayout.LayoutParams, at: Int = -1) { (v.parent as? ViewGroup)?.removeView(v); to.addView(v, at, lp) }
        fun wide(h: Int, top: Int = 0) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h).apply { topMargin = ui.dp(top) }
        if (on) {
            places = listOf(frame, wayBox, layersBox, infoBox, profile).map { v -> Spot(v, v.parent as LinearLayout, (v.parent as LinearLayout).indexOfChild(v), v.layoutParams as LinearLayout.LayoutParams) }
            val b = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true }
            map.fillParent = true; profile.heightDp = 92
            move(frame, b, wide(0).apply { weight = 1f })
            (map.layoutParams as FrameLayout.LayoutParams).height = ViewGroup.LayoutParams.MATCH_PARENT
            move(wayBox, b, wide(ViewGroup.LayoutParams.WRAP_CONTENT, 6)); move(layersBox, b, wide(ViewGroup.LayoutParams.WRAP_CONTENT, 6)); move(infoBox, b, wide(ViewGroup.LayoutParams.WRAP_CONTENT, 6)); move(profile, b, wide(ViewGroup.LayoutParams.WRAP_CONTENT, 4))
            fullBox = b
            setContentView(b)
        } else {
            map.fillParent = false; profile.heightDp = 170
            (map.layoutParams as FrameLayout.LayoutParams).height = ViewGroup.LayoutParams.WRAP_CONTENT
            // in page order, so each goes back to its own place
            for (s in places) move(s.v, s.parent, s.lp, s.at)
            fullBox = null
            setContentView(page)
        }
        fullB.open = on
    }
    private class Spot(val v: View, val parent: LinearLayout, val at: Int, val lp: LinearLayout.LayoutParams)
    private var places: List<Spot> = emptyList()

    private fun showInfo(title: String, lines: List<String>, act: Pair<String, () -> Unit>? = null) {
        infoBox.removeAllViews(); infoBox.visibility = View.VISIBLE; layersBox.visibility = View.GONE
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        r.addView(TextView(this).apply { text = title; textSize = Ui.HEAD; setTextColor(GymColors.TEXT); typeface = Typeface.create("sans-serif-medium", Typeface.BOLD) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(this).apply { text = "✕"; textSize = 16f; setTextColor(GymColors.DIM); contentDescription = "Close"; setPadding(ui.dp(14), ui.dp(4), ui.dp(4), ui.dp(4)); setOnClickListener { infoBox.visibility = View.GONE } })
        infoBox.addView(r)
        for (l in lines) ui.text(infoBox, l, Ui.BODY_S, GymColors.DIM, top = 2)
        act?.let { (t, f) -> ui.text(infoBox, "$t ›", Ui.BODY, GymColors.LINK, top = 8).setOnClickListener { f() } }
    }

    private fun showName(l: RouteNames.Line) = showInfo(l.name, listOf("${RouteNames.kind(l)} · ${RouteNames.surface(l)}".replaceFirstChar { it.uppercase() }, RouteNames.onRoute(l.name, pts)))

    /** Strava's segments round the route, once per map (cached 14 days). */
    private fun loadPopular() {
        if (popBusy || map.popular.isNotEmpty() || src.isEmpty()) return
        if (!RouteApis.stravaConnected(this)) { statusT.text = "Popular runs need Strava: connect it on the Routes page."; return }
        if (Net.offline) return
        popBusy = true; statusT.text = "Loading popular runs…"
        val my = gen; val s = src
        Thread {
            val r = runCatching { RouteApis.stravaSegments(applicationContext, RGeo.BBox.of(s.map { it.lat to it.lon })!!.pad(1200.0), s.filterIndexed { i, _ -> i % (s.size / 40 + 1) == 0 }) }
            onUi(my) {
                popBusy = false
                r.onFailure { DebugLog.error("route map: popular runs", it); statusT.text = "Popular runs couldn't load: ${ErrText.plain(it)}" }
                    .onSuccess { l -> map.popular = l.orEmpty().filter { it.athletes > 0 && it.pts.size > 1 }; statusT.text = if (map.popular.isEmpty()) "No popular runs found round this route." else "Popular runs: Strava segments, by number of runners" }
            }
        }.start()
    }

    private fun showPopular(sg: RouteFinder.Segment) {
        val od = data
        fun show(surface: String) = showInfo(sg.name.ifBlank { "Popular run" }, listOf("${Hikes.fmt(sg.athletes)} runners · $surface", "${RouteProfile.miKm(RouteProfile.length(sg.pts))} · Strava segment"),
            "Make a route from this" to { useSegment(sg) })
        show("surface…")
        val my = gen
        Thread {
            val w = runCatching {
                val p = RouteMatch.points(sg.pts); if (od != null) RouteMatch.match(p, od)
                p.zipWithNext().groupBy({ it.first.surface }, { it.second.d - it.first.d }).maxByOrNull { it.value.sum() }?.key
            }.getOrNull() ?: Surface.UNKNOWN
            onUi(my) { if (infoBox.visibility == View.VISIBLE) show(w.word) }
        }.start()
    }

    /** The stretch as its own route on a new map: a loop as it is, else out and back. */
    private fun useSegment(sg: RouteFinder.Segment) {
        runCatching { startActivity(intent(this, writeRouteFile(this, sg.name.ifBlank { "Popular run" }, RouteNames.course(sg.pts)).path, sg.name.ifBlank { "Popular run" }, startMs)) }
            .onFailure { DebugLog.error("route map: popular run", it); ui.toast("Couldn't open that run") }
    }

    private fun drawStart() {
        startT.text = "Start ${RouteProfile.hhmm(startMs, zone)} · change ›" + if (speed == null) "  (easy pace unknown: no ETA)" else ""
    }

    private fun pickStart() {
        val t = Instant.ofEpochMilli(startMs).atZone(zone)
        TimePickerDialog(this, { _, h, m ->
            startMs = t.withHour(h).withMinute(m).withSecond(0).toInstant().toEpochMilli()
            drawStart(); computeSun(); cursor?.let { setCursor(it) }
        }, t.hour, t.minute, true).show()
    }

    // ================================================================ loading

    private fun load() {
        val path = intent?.getStringExtra(EXTRA_GPX)
        if (path.isNullOrBlank()) { subT.text = "No route given"; return }
        val my = ++gen
        reliefBusy = false
        val layers = map.layers
        Thread {
            // nothing in the background may crash the app (a big route can run out of memory): say so plainly instead
            try { loadWork(path, my, layers) } catch (t: Throwable) {
                DebugLog.error("route map: build", t)
                onUi(my) { subT.text = "Couldn't build this map"; statusT.text = "" }
            }
        }.start()
    }

    /** The background part of [load]: everything it needs comes in as locals; screen state is only touched on the UI thread. */
    private fun loadWork(path: String, my: Int, layers: Set<MapLayer>) {
        run {
            val parsed = runCatching { RouteGpx.parse(File(path).readText()) }.getOrNull()
            if (parsed == null || parsed.pts.size < 2) { onUi(my) { subT.text = "Couldn't read this route file" }; return }
            val s = parsed.pts
            val base = RouteMatch.points(s, parsed.ele)
            val autoIdx = RouteProfile.turnaround(s)
            val autoM = autoIdx?.let { RouteProfile.length(s.subList(0, it + 1)) }
            val b = RGeo.BBox.of(s.map { it.lat to it.lon })!!.pad(400.0).outward(3)
            val z = Terrain.zoomToFit(b.s, b.w, b.n, b.e, 1200).coerceIn(10, Terrain.MAX_Z)
            val out = autoIdx?.let { s.subList(0, it + 1) } ?: s
            onUi(my) {
                map.z = z; map.ox = Math.floor(Terrain.px(b.w, z)); map.oy = Math.floor(Terrain.py(b.n, z))
                src = s; pts = base; autoTurnM = autoM
                marksKey = "marks_" + sha1(title + "|" + s.size + "|" + RGeo.fmt3(s.first().lat) + RGeo.fmt3(s.last().lon))
                marks = loadMarks()
                setup()
                refreshModel()
                drawStartBox(); lastPlace()
                loadPhotos(out)
                intent?.getDoubleExtra(EXTRA_ALONG, -1.0)?.takeIf { it >= 0 }?.let { m -> handler.postDelayed({ showAlong(m) }, 300) }
                if (intent?.getBooleanExtra(EXTRA_FLYOVER, false) == true) handler.postDelayed({ flyover() }, 600)
            }
            val ctx = applicationContext
            // starting where you stay: say so
            val stay = runCatching { TravelStore.trip(ctx)?.stops.orEmpty().any { st -> Stays.saved(ctx, st)?.let { RGeo.dist(it.lat, it.lon, s[0].lat, s[0].lon) <= AT_START_M } == true } }.getOrDefault(false)
            if (stay) onUi(my) { map.startWord = "Your stay"; drawWay() }
            // heights: the file's own, else terrain tiles at zoom 14 (about 7 m), else the map's grid
            if (destroyed) return
            val g = runCatching { TerrainTiles.grid(ctx, b, z, allowNet = true, maxTiles = 49) }.getOrNull()
            onUi(my) { grid = g; map.onMoved?.invoke() }
            if (destroyed) return
            val ll = base.map { LL(it.lat, it.lon) }
            val haveEle = base.count { it.ele != null } >= base.size * 0.8
            if (!haveEle) {
                var hs = runCatching { TerrainTiles.heights(ctx, ll, 14, true) }.getOrDefault(ll.map { null })
                if (hs.none { it != null } && g != null) hs = ll.map { g.at(it.lat, it.lon) }
                val sm = RouteProfile.smooth(hs, 2)
                onUi(my) { pts.forEachIndexed { k, p -> p.ele = sm.getOrNull(k) }; refreshModel() }
            } else {
                val sm = RouteProfile.smooth(base.map { it.ele }, 1)
                onUi(my) { pts.forEachIndexed { k, p -> p.ele = sm.getOrNull(k) }; refreshModel() }
            }
            if (destroyed) return
            if (g != null) paintRelief(g, my, s.first().lat, layers) else onUi(my) { statusT.text = "Relief: terrain tiles couldn't be loaded (offline?)" }
            // the OSM data around the route (cached 14 days)
            onUi(my) { statusT.text = "Loading streets, paths and surfaces…" }
            val osm = runCatching {
                val key = "rmap|" + b.key
                val text = RouteStore.cacheGet(ctx, key) ?: RouteApis.overpass(RouteMapReq.query(b), deadlineMs = 60_000L).also { RouteStore.cachePut(ctx, key, it) }
                RouteApis.parse(text)
            }
            osm.onFailure { e -> DebugLog.error("route map: map data", e); onUi(my) { statusT.text = "Streets and surfaces couldn't load: ${e.message ?: e.javaClass.simpleName}" } }
            val od = osm.getOrNull() ?: return
            if (destroyed) return
            val res = RouteMatch.match(base, od)
            val sm = buildShade(od, base)
            onUi(my) {
                data = od; hours = res.hours; shadeModel = sm
                along = (res.along + res.peaks + RouteProfile.turns(pts)).sortedBy { it.d }
                statusT.text = ""
                refreshModel(); computeSun()
                if (MapLayer.POPULAR in map.layers) loadPopular()
            }
            if (destroyed) return
            // area names and landmarks: their own small request, so the map doesn't wait for them or fail with them
            runCatching {
                val key = "rland|" + b.key
                MapPlaces.parse(RouteStore.cacheGet(ctx, key) ?: RouteApis.overpass(MapPlaces.query(b), deadlineMs = 40_000L).also { RouteStore.cachePut(ctx, key, it) })
            }.onFailure { DebugLog.error("route map: place names", it) }.onSuccess { l -> onUi(my) { spots = l; map.spots = l; drawWay() } }
        }
    }

    /** Shade from woods, tree rows, trees and buildings (in the route's own metre projection). */
    private fun buildShade(d: Osm.Data, p: List<RPoint>): ShadeModel? {
        if (p.isEmpty()) return null
        val proj = RGeo.Proj(p[0].lat, p[0].lon)
        val m = ShadeModel(proj)
        for (a in d.areas) {
            val k = Osm.kind(a)
            for ((la, lo) in a.rings) {
                val xs = DoubleArray(lo.size) { proj.x(lo[it]) }; val ys = DoubleArray(la.size) { proj.y(la[it]) }
                if (k == Osm.Kind.WOOD) m.addWood(xs, ys) else if (k == Osm.Kind.BUILDING) m.addBuilding(xs, ys, Osm.buildingHeight(a.tags))
            }
        }
        for (w in d.ways) if (w.tags["natural"] == "tree_row") m.addTreeRow(DoubleArray(w.lon.size) { proj.x(w.lon[it]) }, DoubleArray(w.lat.size) { proj.y(w.lat[it]) })
        for (n in d.nodes) if (n.tags["natural"] == "tree") m.addTree(proj.x(n.lon), proj.y(n.lat))
        return m
    }

    private fun etaMs(i: Int): Long? = speed?.let { sp -> startMs + (pts[i].d / sp * 1000).toLong() }

    /** Sun, shade or dark at each point at the time you'd pass it (at the start time when the pace is unknown). */
    private fun computeSun() {
        val m = shadeModel ?: return
        val p = pts; val st = startMs; val sp = speed
        val my = gen
        Thread {
            val out = arrayOfNulls<RouteProfile.Sun>(p.size)
            runCatching {
                for ((k, q) in p.withIndex()) {
                    val t = if (sp != null) st + (q.d / sp * 1000).toLong() else st
                    val pos = SolarPos.at(t, q.lat, q.lon)
                    out[k] = if (pos.elevation <= -0.833) RouteProfile.Sun.DARK
                    else if (m.shaded(m.proj.x(q.lon), m.proj.y(q.lat), pos.azimuth, pos.elevation)) RouteProfile.Sun.SHADE else RouteProfile.Sun.SUN
                }
            }.onFailure { DebugLog.error("route map: shade", it) }
            onUi(my) { sun = out; refreshModel(); cursor?.let { setCursor(it) } }
        }.start()
    }

    /** Background: the relief bitmap for [layers] (read on the UI thread by the caller); a layer change meanwhile paints again. */
    private fun paintRelief(g: ElevGrid, my: Int, lat: Double, layers: Set<MapLayer>) {
        val clear = map.clear
        val px = runCatching { ReliefPaint.pixels(g, lat, MapLayer.RELIEF in layers && !clear, MapLayer.CONTOURS in layers) }.getOrNull() ?: return
        val bm = runCatching { Bitmap.createBitmap(px, g.w, g.h, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return
        // a wider picture may have come in the meantime: that one stays
        onUi(my) { if (grid === g) { map.setRelief(bm, g); if (map.layers != layers || map.clear != clear) repaintRelief() } }
    }

    private fun repaintRelief() {
        val g = grid ?: return
        val my = gen; val lat = pts.firstOrNull()?.lat ?: 0.0; val layers = map.layers
        Thread { try { paintRelief(g, my, lat, layers) } catch (t: Throwable) { DebugLog.error("route map: relief", t) } }.start()
    }

    private val reliefLater = Runnable { coverView() }

    /** Relief for the whole visible map, not just round the route: loads it when the view rests outside what is painted. */
    private fun coverView() {
        val g = grid ?: return
        val v = map.visible() ?: return
        if (reliefBusy || destroyed || fly?.isRunning == true || System.currentTimeMillis() < reliefPause) return
        fun lon(x: Int) = Terrain.lonOf(x.toDouble(), g.z)
        fun lat(y: Int) = Terrain.latOf(y.toDouble(), g.z)
        val have = RGeo.BBox(lat(g.y0 + g.h), lon(g.x0), lat(g.y0), lon(g.x0 + g.w))
        val vz = Terrain.zoomToFit(v.s, v.w, v.n, v.e, RELIEF_PX * 2 / 3)
        if (have.covers(v) && g.z >= minOf(vz, 13) - 1) return
        // a margin round it, so a small drag doesn't load again
        val dLat = (v.n - v.s) * 0.2; val dLon = (v.e - v.w) * 0.2
        val b = RGeo.BBox((v.s - dLat).coerceAtLeast(-85.0), (v.w - dLon).coerceAtLeast(-180.0), (v.n + dLat).coerceAtMost(85.0), (v.e + dLon).coerceAtMost(180.0))
        val z = Terrain.zoomToFit(b.s, b.w, b.n, b.e, RELIEF_PX).coerceIn(5, Terrain.MAX_Z)
        val my = gen; val layers = map.layers; val lat0 = pts.firstOrNull()?.lat ?: 0.0
        reliefBusy = true
        Thread {
            val w = try { TerrainTiles.grid(applicationContext, b, z, allowNet = true, maxTiles = 64) } catch (t: Throwable) { DebugLog.error("route map: wider relief", t); null }
            val whole = w != null && w.e.none { it.isNaN() }
            onUi(my) { reliefBusy = false; if (w != null) grid = w; if (!whole) reliefPause = System.currentTimeMillis() + 60_000L }
            if (w != null) try { paintRelief(w, my, lat0, layers) } catch (t: Throwable) { DebugLog.error("route map: relief", t) }
            // moved on while it loaded
            onUi(my) { handler.removeCallbacks(reliefLater); handler.postDelayed(reliefLater, 500) }
        }.start()
    }

    // ================================================================ photos and the start

    /** Where the route's top is, when it climbs enough to have one. */
    private fun topM(): Double? {
        val e = pts.filter { it.ele != null }
        val hi = e.maxByOrNull { it.ele!! } ?: return null
        return hi.d.takeIf { hi.ele!! - e.minOf { p -> p.ele!! } > 30 }
    }

    private fun loadPhotos(out: List<LL>) {
        val my = gen
        RoutePhotos.load(this, out, PhotoRules.MAX_PHOTOS) { l ->
            if (my != gen || destroyed || isFinishing) return@load
            photos = l.map { it.first }
            map.pins = photos.map { it.on }
            RoutePhotoUi.grid(ui, photosBox, l, topM()) { openPhoto(it) }
        }
    }

    @Suppress("DEPRECATION")
    private fun openPhoto(i: Int) {
        val mo = map.model ?: return
        startActivityForResult(RoutePhotoActivity.intent(this, photos, i, photos.map { p -> pts.getOrNull(mo.indexAt(p.alongM))?.ele }), REQ_PHOTO)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PHOTO) return
        // one was hidden: the list again, from what is on the phone
        if (photos.any { it.id in RoutePhotos.hidden(this) }) {
            photos = emptyList(); map.pins = emptyList(); photosBox.visibility = View.GONE
            loadPhotos(turnaroundOut())
        }
        data?.getDoubleExtra(RoutePhotoActivity.RESULT_ALONG, -1.0)?.takeIf { it >= 0 }?.let { showAlong(it) }
    }

    private fun turnaroundOut(): List<LL> = RouteProfile.turnaround(src)?.let { src.subList(0, it + 1) } ?: src

    private fun showAlong(m: Double) {
        val i = map.model?.indexAt(m) ?: return
        stopFlyover(); setCursor(i)
        map.centerOn(pts[i].lat, pts[i].lon)
        (col.parent as? ScrollView)?.smoothScrollTo(0, 0)
    }

    private fun startAt(): LL? = intent?.getDoubleArrayExtra(EXTRA_JOIN)?.let { LL(it[0], it[1]) } ?: src.firstOrNull()

    /** "The start is 1.2 mi (1.9 km) away": Go to start, by car or on foot. The distance needs a location: the last one the phone has, or one fix when you ask. */
    private fun drawStartBox() {
        val at = startAt() ?: return
        startBox.removeAllViews(); startBox.visibility = View.VISIBLE
        val fromDoor = intent?.hasExtra(EXTRA_JOIN) == true
        val what = if (fromDoor) "The trail" else "The start"
        val m = awayM
        val here = m != null && m <= AT_START_M
        ui.text(startBox, when { here -> if (fromDoor) "You're at the trail" else "You're at the start"; m != null -> "$what is ${RouteProfile.miKm(m)} away"; else -> "Get to ${what.lowercase()}" },
            Ui.LEAD, GymColors.TEXT, bold = true)
        if (fromDoor) ui.text(startBox, "This route is run from your stay; this takes you to where the trail begins.", Ui.SMALL, GymColors.DIM, top = 2)
        if (here) return
        if (m == null) ui.text(startBox, "How far is it? ›", Ui.BODY_S, GymColors.LINK).apply { setPadding(0, ui.dp(6), ui.dp(16), ui.dp(6)); setOnClickListener { askFar() } }
        val byCar = drive ?: intent?.takeIf { it.hasExtra(EXTRA_DRIVE) }?.getBooleanExtra(EXTRA_DRIVE, false)?.takeIf { it || m == null } ?: (m == null || m > 2_000)
        ui.button(startBox, "Go to start", primary = true) { RouteOut.toStart(this, at, byCar) }
        ui.chipRow(startBox, listOf(ui.chip("Drive", byCar) { drive = true; drawStartBox() }, ui.chip("Walk", !byCar) { drive = false; drawStartBox() }))
    }

    private fun setAway(ll: LL?) { val at = startAt(); if (ll != null && at != null) { awayM = RGeo.dist(ll.lat, ll.lon, at.lat, at.lon); drawStartBox() } }

    /** The last place the phone already knows (under 15 minutes old); nothing is switched on for it. */
    @Suppress("MissingPermission")
    private fun lastPlace() {
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val lm = getSystemService(LocationManager::class.java) ?: return
        val l = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER).mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < 15 * 60_000L }.maxByOrNull { it.time } ?: return
        setAway(LL(l.latitude, l.longitude))
    }

    private fun askFar() {
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) { requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_FAR); return }
        ui.toast("Getting one location fix…")
        fun got(ll: LL?) { if (destroyed) return; if (ll == null) ui.toast("No location fix. Turn location on and try again.") else setAway(ll) }
        if (fine) oneFix { got(it) } else LocPrompt.coarseFix(this) { l -> got(l?.let { LL(it.latitude, it.longitude) }) }
    }

    private fun openIn() {
        if (src.size < 2) { ui.toast("The route isn't loaded yet"); return }
        val (c, e) = courseWithHeights()
        val i = RouteProfile.turnaround(c)
        RouteOut.show(this, RouteOut.Course(title, c, e, i?.let { c.subList(0, it + 1) }))
    }

    // ================================================================ model and screen

    private fun setup() {
        map.turnM = turnM; profile.turnM = turnM
    }

    private fun refreshModel() {
        if (pts.isEmpty()) return
        grades = RouteProfile.grades(pts)
        val mo = RouteMapModel(title, pts, grades, along, data, sun)
        // run from your stay: how far it is to where the path begins
        map.thereM = intent?.getDoubleArrayExtra(EXTRA_JOIN)?.let { j ->
            pts.filter { it.d <= mo.total / 2 }.minByOrNull { RGeo.dist(it.lat, it.lon, j[0], j[1]) }?.d?.takeIf { it > 60 }
        }
        map.avoid = SafeAreas.of(this).areas
        map.model = mo; profile.model = mo
        map.turnM = turnM; profile.turnM = turnM
        map.marks = marks.bail.map { Along(it, "bail", "bail-out") } + marks.notes.map { Along(it.first, "note", it.second) }
        val total = mo.total
        val (up, _) = RouteProfile.climbDrop(pts.map { it.ele })
        val dur = speed?.let { " · " + PlanCalc.dur((total / it / 60).roundToInt()) } ?: ""
        val kind = when { marks.turnM != null -> "out & back (your turnaround)"; autoTurnM != null -> "out & back"; RouteProfile.isLoop(src) -> "loop"; else -> "one way" }
        subT.text = kind.replaceFirstChar { it.uppercase() } + " · " + RouteProfile.miKm(courseLength()) + dur
        elevT.text = if (pts.any { it.ele != null }) "Elevation · " + RouteProfile.upFtM(up) else "Elevation"
        drawSummary(); drawWay()
        val st = stretchSel
        if (st != null) setStretch(st.first, st.second) else cursor?.let { setCursor(it) }
    }

    /** "Start: head north on …", and the places on the way out with their distance; a tap shows one on the map. */
    private fun drawWay() {
        wayBox.removeAllViews()
        if (pts.size < 2) { wayBox.visibility = View.GONE; return }
        MapPlaces.start(pts, along, spots)?.let { (t, more) ->
            ui.text(wayBox, t, Ui.BODY, GymColors.TEXT, bold = true)
            if (more != null) ui.text(wayBox, more, Ui.BODY_S, GymColors.DIM, top = 1)
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        MapPlaces.strip(pts, turnM, along, spots, data, map.startWord).forEachIndexed { i, s ->
            if (i > 0) row.addView(TextView(this).apply { text = "›"; textSize = 15f; setTextColor(GymColors.FAINT); setPadding(ui.dp(7), ui.dp(4), ui.dp(7), 0) })
            row.addView(TextView(this).apply {
                text = "${s.icon} ${s.name}\n${RouteProfile.mi(s.d)}"; textSize = 12.5f; setTextColor(GymColors.TEXT); setPadding(0, ui.dp(4), 0, ui.dp(4)); minHeight = ui.dp(44)
                setOnClickListener { showAlong(s.d) }
            })
        }
        wayBox.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) })
        wayBox.visibility = View.VISIBLE
    }

    /** The length you'd run: with your own turnaround, out to it and back. */
    private fun courseLength(): Double = marks.turnM?.let { 2 * it } ?: (pts.lastOrNull()?.d ?: 0.0)

    private fun setCursor(i: Int, fromProfile: Boolean = false) {
        if (pts.isEmpty()) return
        val k = i.coerceIn(0, pts.lastIndex)
        cursor = k; stretchSel = null
        map.cursor = k; map.stretch = null
        if (!fromProfile) { profile.cursor = k; profile.stretch = null }
        val lines = RouteProfile.scrubLines(pts, grades, k, turnM, etaMs(k), sun?.getOrNull(k), along + noteAlong(), zone)
        val cols = lines.mapIndexed { n, t ->
            when {
                n == 0 -> GymColors.TEXT
                n == 1 -> GymColors.TEXT
                n == 2 -> if (sun?.getOrNull(k) == RouteProfile.Sun.DARK) GymColors.WARN else GymColors.GOOD
                t.startsWith("Street:") -> when (pts[k].safety) { Safety.SIDEWALK -> GymColors.GOOD; Safety.UNKNOWN -> GymColors.WARN; else -> GymColors.BAD }
                else -> GymColors.DIM
            }
        }
        val near = noteAt(pts[k].d)
        map.label = lines.zip(cols) + listOfNotNull(near?.let { "Note: $it" to RouteColors.PURPLE }) + ("Tap: set turnaround · bail-out · note" to RouteColors.LINK)
    }

    private fun noteAlong(): List<Along> = marks.bail.map { Along(it, "bail", "bail-out") }
    private fun noteAt(d: Double): String? = marks.notes.firstOrNull { kotlin.math.abs(it.first - d) < 40 }?.second

    private fun setStretch(a: Int, b: Int) {
        if (pts.isEmpty()) return
        stretchSel = a to b; cursor = null
        map.cursor = null; map.stretch = a to b
        val s = RouteProfile.stretch(pts, a, b)
        map.label = listOf(RouteProfile.stretchText(s) to RouteColors.LINK, "Two fingers on the profile to change it · one finger to scrub" to GymColors.DIM)
    }

    // ================================================================ marks

    private fun labelActions() {
        val k = cursor ?: return
        val d = pts[k].d
        val items = arrayListOf("Set turnaround here (${RouteProfile.mi(d)})", "Mark bail-out here", "Add a note here")
        if (marks.turnM != null) items += "Clear my turnaround"
        val nearBail = marks.bail.firstOrNull { kotlin.math.abs(it - d) < 60 }
        if (nearBail != null) items += "Remove this bail-out"
        val nearNote = marks.notes.firstOrNull { kotlin.math.abs(it.first - d) < 60 }
        if (nearNote != null) items += "Remove this note"
        AlertDialog.Builder(this).setTitle(RouteProfile.mi(d) + " from start").setItems(items.toTypedArray()) { _, w ->
            when (items[w]) {
                items[0] -> saveMarks(Marks(d.takeIf { it > 50 }, marks.bail, marks.notes))
                items[1] -> saveMarks(Marks(marks.turnM, (marks.bail + d).sorted(), marks.notes))
                items[2] -> addNote(d)
                "Clear my turnaround" -> saveMarks(Marks(null, marks.bail, marks.notes))
                "Remove this bail-out" -> saveMarks(Marks(marks.turnM, marks.bail - nearBail!!, marks.notes))
                "Remove this note" -> saveMarks(Marks(marks.turnM, marks.bail, marks.notes - nearNote!!))
            }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun addNote(d: Double) {
        val et = EditText(this).apply {
            hint = "e.g. fill bottle here"; setTextColor(GymColors.TEXT); setHintTextColor(GymColors.FAINT); isSingleLine = true
            setBackgroundResource(R.drawable.input_bg); setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0); addView(et) }
        AlertDialog.Builder(this).setTitle("Note at ${RouteProfile.mi(d)}").setView(box)
            .setPositiveButton("Save") { _, _ -> val t = et.text.toString().trim().take(80); if (t.isNotEmpty()) saveMarks(Marks(marks.turnM, marks.bail, (marks.notes + (d to t)).sortedBy { it.first })) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun loadMarks(): Marks = runCatching {
        val o = JSONObject(getSharedPreferences(PREFS, MODE_PRIVATE).getString(marksKey, null) ?: return Marks(null, emptyList(), emptyList()))
        val b = o.optJSONArray("b") ?: JSONArray(); val n = o.optJSONArray("n") ?: JSONArray()
        Marks(if (o.has("t")) o.getDouble("t") else null, (0 until b.length()).map { b.getDouble(it) },
            (0 until n.length()).map { n.getJSONObject(it).let { x -> x.getDouble("d") to x.getString("s") } })
    }.getOrDefault(Marks(null, emptyList(), emptyList()))

    private fun saveMarks(m: Marks) {
        marks = m
        val o = JSONObject().apply {
            m.turnM?.let { put("t", it) }
            put("b", JSONArray().apply { m.bail.forEach { put(it) } })
            put("n", JSONArray().apply { m.notes.forEach { (d, s) -> put(JSONObject().put("d", d).put("s", s)) } })
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(marksKey, o.toString()).apply()
        refreshModel()
    }

    private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)

    // ================================================================ This route

    private fun drawSummary() {
        summary.removeAllViews()
        ui.text(summary, "This route", Ui.LEAD, GymColors.TEXT, bold = true)
        if (pts.size < 2) return
        fun row(k: String, v: String, color: Int = GymColors.DIM) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(7), 0, 0) }
            r.addView(TextView(this).apply { text = k; textSize = Ui.BODY_S; setTextColor(GymColors.DIM) }, LinearLayout.LayoutParams(ui.dp(104), ViewGroup.LayoutParams.WRAP_CONTENT))
            r.addView(TextView(this).apply { text = v; textSize = Ui.BODY_S; setTextColor(color) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            summary.addView(r)
        }
        val outEnd = turnM
        val oneWay = if (outEnd != null) pts.filter { it.d <= outEnd + 1 } else pts
        val t = RouteProfile.totals(oneWay)
        val each = if (outEnd != null) " each way" else ""
        if (data == null) {
            ui.text(summary, "Surfaces, sidewalks, crossings and water load with the map data.", Ui.BODY_S, GymColors.DIM, top = 6)
        } else {
            row("Off-road", "${(t.offroadFrac * 100).roundToInt()}% (${RouteProfile.mi(t.offroadM)} off streets$each)", RouteEngine.tone(t.offroadFrac))
            row("Paved", "${RouteProfile.mi(t.pavedPathM)} paved path · ${RouteProfile.mi(t.streetM)} street · ${RouteProfile.mi(t.unpavedM)} trail" +
                if (t.unknownSurfM >= 100) " · ${RouteProfile.mi(t.unknownSurfM)} unknown" else "")
            row("Road safety", if (t.streetM < 30) "no streets" else RouteProfile.safetyLine(t), RouteProfile.streetTone(t))
            val litTagged = t.litM + t.unlitM
            if (litTagged > 100) row("Lights", "${(t.litM / t.totalM * 100).roundToInt()}% mapped lit")
            val cr = along.filter { it.kind == "crossing" && (outEnd == null || it.d <= outEnd + 5) }
            val sig = cr.count { it.text.contains("signal") }
            row("Crossings", if (cr.isEmpty()) "none mapped" else "${cr.size}" + (if (sig > 0) " ($sig with signals)" else "") + each, if (cr.size <= 2) GymColors.GOOD else GymColors.WARN)
            val oh = hours
            row("Open", if (oh.isEmpty()) "no hours posted (OSM)" else oh.take(2).joinToString("; ") { "${it.first}: ${it.second}" } + " (tagged)")
            val wa = along.filter { (it.kind == "water" || it.kind == "toilets") && (outEnd == null || it.d <= outEnd + 5) }
            row("Water/WC", if (wa.isEmpty()) "none mapped" else wa.take(4).joinToString(" · ") { "${it.text} at ${RouteProfile.mi(it.d)}" }, if (wa.isEmpty()) GymColors.WARN else GymColors.GOOD)
            along.filter { it.kind == "peak" }.takeIf { it.isNotEmpty() }?.let { pk -> row("Summit", pk.joinToString(" · ") { "${it.text} at ${RouteProfile.mi(it.d)}" }, GymColors.GOOD) }
        }
        val sn = sun
        if (sn != null) {
            val day = sn.count { it == RouteProfile.Sun.SHADE || it == RouteProfile.Sun.SUN }
            val sh = sn.count { it == RouteProfile.Sun.SHADE }
            if (day > 0) { val f = sh.toDouble() / day; row("Shade", "~${(f * 100).roundToInt()}% at ${RouteProfile.hhmm(startMs, zone)}" + if (speed != null) " (as you pass)" else "", RouteEngine.tone(f)) }
            else row("Shade", "dark for the whole run", GymColors.WARN)
        }
        // daylight and posted hours
        val p0 = pts[0]
        val date = Instant.ofEpochMilli(startMs).atZone(zone).toLocalDate()
        val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val rs = SolarPos.riseSet(dayStart, p0.lat, p0.lon)
        val rise = rs?.let { ((it.first - dayStart) / 60_000L).toInt() }; val set = rs?.let { ((it.second - dayStart) / 60_000L).toInt() }
        val startMin = ((startMs - dayStart) / 60_000L).toInt()
        val sp = speed
        if (sp == null) row("Daylight", "needs your easy pace (from recent easy runs in intervals.icu)" + (set?.let { " · sunset ${RGeo.hhmm(it)}" } ?: ""))
        else {
            val finishMin = startMin + (courseLength() / sp / 60).roundToInt()
            val closes = hours.mapNotNull { RouteProfile.closingAfter(it.second, startMin, rise, set) }.minOrNull()
            val warn = RouteProfile.daylightWarning(finishMin, set, closes, startMin, rise)
            row("Daylight", warn ?: ("Finish ~${RGeo.hhmm(finishMin)}" + (set?.let { ", before sunset (${RGeo.hhmm(it)})" } ?: "")), if (warn != null) GymColors.BAD else GymColors.GOOD)
        }
        row("Bail-out", if (marks.bail.isEmpty()) "none marked · scrub, then tap the label" else "at " + marks.bail.joinToString(", ") { String.format(java.util.Locale.US, "%.1f", it / RGeo.M_PER_MI) } + " mi",
            if (marks.bail.isEmpty()) GymColors.DIM else GymColors.TEXT)
        if (marks.notes.isNotEmpty()) row("Notes", marks.notes.joinToString(" · ") { "${RouteProfile.mi(it.first)}: ${it.second}" }, RouteColors.PURPLE)
    }

    // ================================================================ flyover

    private fun flyover() {
        if (pts.size < 2) return
        stopFlyover()
        val total = courseLength()
        val dur = (total / 1000.0 * 2500).toLong().coerceIn(12_000L, 40_000L)
        val tm = marks.turnM
        val a = ValueAnimator.ofFloat(0f, 1f).setDuration(dur)
        a.interpolator = LinearInterpolator()
        a.addUpdateListener { v ->
            val dd = v.animatedFraction * total
            // your own turnaround: out to it, then back
            val at = if (tm != null && dd > tm) (2 * tm - dd).coerceAtLeast(0.0) else dd
            val i = map.model?.indexAt(at) ?: return@addUpdateListener
            setCursor(i)
            map.centerOn(pts[i].lat, pts[i].lon)
        }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) { playB.text = "▶" }
            override fun onAnimationCancel(animation: Animator) { playB.text = "▶" }
        })
        fly = a
        playB.text = "■"
        a.start()
    }

    private fun stopFlyover() { fly?.cancel(); fly = null }

    // ================================================================ navigation and the watch

    /** What you'd run: the route, or out to your turnaround and back; with heights. */
    private fun course(): Pair<List<LL>, List<Double?>> {
        val tm = marks.turnM
        if (tm == null || pts.isEmpty()) return src to src.map { null }
        val i = map.model?.indexAt(tm) ?: pts.lastIndex
        val outPts = pts.subList(0, i + 1)
        val all = outPts + outPts.dropLast(1).reversed()
        return all.map { LL(it.lat, it.lon) } to all.map { it.ele }
    }

    /** The course with heights where they are known (the resampled points when the file had none). */
    private fun courseWithHeights(): Pair<List<LL>, List<Double?>> {
        if (marks.turnM != null) return course()
        if (pts.isEmpty() || pts.none { it.ele != null }) return src to src.map { null }
        return pts.map { LL(it.lat, it.lon) } to pts.map { it.ele }
    }

    private fun startNavigation() {
        if (src.size < 2) { ui.toast("The route isn't loaded yet"); return }
        val (c, e) = courseWithHeights()
        runCatching {
            val f = writeRouteFile(this, title, c, e, prefix = "nav-")
            startActivity(NavRunActivity.intent(this, f.path, title))
        }.onFailure { DebugLog.error("route map: start navigation", it); ui.toast("Couldn't start navigation: ${it.message}") }
    }

    private fun sendCourse() {
        if (src.size < 2) { ui.toast("The route isn't loaded yet"); return }
        val (c, e) = courseWithHeights()
        sendToWatch(this, title, c, e)
    }

    // ================================================================ locate me: one GPS fix, then off

    private fun locateOnce() {
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) { requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOC); return }
        ui.toast("Getting one location fix…")
        if (fine) oneFix { showFix(it) } else LocPrompt.coarseFix(this) { l -> showFix(l?.let { LL(it.latitude, it.longitude) }) }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOC && grantResults.any { it == PackageManager.PERMISSION_GRANTED }) locateOnce()
        if (requestCode == REQ_FAR && grantResults.any { it == PackageManager.PERMISSION_GRANTED }) askFar()
    }

    private fun showFix(ll: LL?) {
        if (ll == null) { ui.toast("No location fix. Turn location on and try again."); return }
        map.fix = ll
        setAway(ll)
        val near = pts.minOfOrNull { RGeo.dist(it.lat, it.lon, ll.lat, ll.lon) } ?: 0.0
        if (near < 8000) map.centerOn(ll.lat, ll.lon) else ui.toast("You're ${RouteProfile.mi(near)} from this route")
    }

    /** A single fix (GPS when on, else network), then the listener is removed; 20 s at most. GPS is never left running. */
    @Suppress("MissingPermission", "DEPRECATION")
    private fun oneFix(cb: (LL?) -> Unit) {
        val lm = getSystemService(LocationManager::class.java) ?: run { cb(null); return }
        val recent = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < 60_000L && it.accuracy < 50 }.minByOrNull { it.accuracy }
        if (recent != null) { cb(LL(recent.latitude, recent.longitude)); return }
        fixListener?.let { old -> runCatching { lm.removeUpdates(old) } }
        var done = false
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (!done) { done = true; runCatching { lm.removeUpdates(this) }; if (fixListener === this) fixListener = null; cb(LL(location.latitude, location.longitude)) }
            }
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Deprecated in Java") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        val provider = if (runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) LocationManager.GPS_PROVIDER else LocationManager.NETWORK_PROVIDER
        if (runCatching { lm.requestSingleUpdate(provider, listener, Looper.getMainLooper()) }.isFailure) { cb(null); return }
        fixListener = listener
        handler.postDelayed({ if (!done) { done = true; runCatching { lm.removeUpdates(listener) }; if (fixListener === listener) fixListener = null; cb(null) } }, 20_000L)
    }
}

/** The round button that opens and closes the full-screen map: four corners, or a cross. */
class MapSizeButton(ctx: Context, tap: () -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    var open = false
        set(v) { field = v; contentDescription = if (v) "Close full screen" else "Full screen"; invalidate() }
    init {
        contentDescription = "Full screen"
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xF0000000.toInt()); setStroke((1 * d).toInt().coerceAtLeast(1), 0xFF2A3040.toInt()) }
        setOnClickListener { tap() }
    }
    override fun onDraw(c: android.graphics.Canvas) {
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.TEXT; style = android.graphics.Paint.Style.STROKE; strokeWidth = 2 * d; strokeCap = android.graphics.Paint.Cap.ROUND }
        val x = width / 2f; val y = height / 2f; val r = 7 * d
        if (open) { c.drawLine(x - r, y - r, x + r, y + r, p); c.drawLine(x - r, y + r, x + r, y - r, p); return }
        for (sx in listOf(-1, 1)) for (sy in listOf(-1, 1)) {
            c.drawLine(x + sx * r, y + sy * r, x + sx * (r - 5 * d), y + sy * r, p); c.drawLine(x + sx * r, y + sy * r, x + sx * r, y + sy * (r - 5 * d), p)
        }
    }
}
