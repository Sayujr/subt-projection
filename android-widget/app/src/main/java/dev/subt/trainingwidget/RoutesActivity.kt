package dev.subt.trainingwidget

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * Where to run (travel mode): stop chips and Live ◎, getting there, All times / Day / Night, the top three picks with tags, and per pick the
 * detail (a map drawn from the OSM data, shade by start hour with confidence, Make it fit, Directions, GPX → watch, Save for trip,
 * Heatmap ›). Also receives Strava's OAuth callback (trainingtoday://localhost/strava).
 */
class RoutesActivity : Activity() {
    companion object {
        const val EXTRA_KEY = "place"
        /** More › Routes: with no trip stop to show, start from where you are now (Live). */
        const val EXTRA_LIVE = "live_if_no_stop"
        private const val REQ_LOC = 0x5251
        private const val WATCHDOG_MS = 90_000L
        fun intent(ctx: Context, key: String? = null): Intent = Intent(ctx, RoutesActivity::class.java).apply { if (key != null) putExtra(EXTRA_KEY, key) }

        /** Live location for this session only (never stored). */
        @Volatile private var liveFix: LL? = null
        private const val HOME = "home"
        private const val OTHER = "other"
        /** "Other place…", for this session only: its name and where it is. */
        @Volatile private var otherAt: Pair<String, LL>? = null
    }

    private lateinit var ui: GymUi
    private lateinit var col: LinearLayout
    private lateinit var scroll: ScrollView
    private var places: List<RouteInputs.Place> = emptyList()
    private var sel: String? = null
    /** All times (the travel default), Day or Night. */
    private var timeMode = TimeMode.ALL
    private enum class TimeMode(val label: String) { ALL("All times"), DAY("Day"), NIGHT("Night") }
    private val nightOverride: Boolean? get() = when (timeMode) { TimeMode.ALL -> null; TimeMode.DAY -> false; TimeMode.NIGHT -> true }
    /** True while building shade, Strava and OpenRouteService are still being added to picks already shown. */
    private var refining = false
    /** "Too short for this run" at the bottom is open. */
    private var showShort = false
    private val handler = Handler(Looper.getMainLooper())
    private var runMin: Int? = null
    private var out: RouteEngine.Output? = null
    /** Police reports near the picks after dark, once read ([Incidents]); [incFor]: the picks they are for. */
    private var inc: Incidents.Found? = null
    private var incFor = ""
    private var loading = false
    private var error: String? = null
    private var detail: String? = null
    private var gen = 0
    private var afterFix: ((LL?) -> Unit)? = null
    /** "Routes near your stay" (categories): its chip and the measured routes. */
    private val near = RouteNearStay.State()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        scroll.addView(col)
        setContentView(scroll)
        places = RouteInputs.places(this)
        sel = intent?.getStringExtra(EXTRA_KEY)?.takeIf { k -> places.any { it.key == k } } ?: RouteInputs.today(this)?.key?.takeIf { k -> places.any { it.key == k } }
            ?: places.firstOrNull()?.key ?: if (liveFix != null) RouteInputs.LIVE else null
        // previewing at the current location: the approximate place it was started with (this session only, never saved as a stay)
        if (PreviewStore.active(this) && PreviewStore.isLive(this)) PreviewStore.stop(this)?.let { s ->
            val la = s.lat; val lo = s.lon
            if (la != null && lo != null) { liveFix = LL(la, lo); sel = RouteInputs.LIVE }
        }
        handleCallback(intent)
        render()
        // an address in the trip note that isn't used yet: look it up now, then work the routes out from there
        Thread {
            val got = runCatching { NoteStay.apply(applicationContext) }.onFailure { DebugLog.log(null, DebugLog.NET, "routes: address in the note not looked up (${it.javaClass.simpleName})") }.getOrDefault(false)
            runOnUiThread { if (!isFinishing && !isDestroyed) { if (got && sel != null) { out = null; compute() } else if (place()?.stop?.let { NoteStay.notFound(it) } == true) render() } }
        }.start()
        if (sel != null) compute()
        else if (intent?.getBooleanExtra(EXTRA_LIVE, false) == true) useLive()
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handleCallback(intent) }

    private fun handleCallback(i: Intent?) {
        val u = i?.data ?: return
        if (u.scheme != "trainingtoday" || u.host != "localhost" || u.path != "/strava") return
        val code = u.getQueryParameter("code"); val state = u.getQueryParameter("state"); val err = u.getQueryParameter("error")
        val scope = u.getQueryParameter("scope")
        // the code is used once: don't run it again on rotation
        setIntent(Intent(this, RoutesActivity::class.java))
        Thread {
            val msg = runCatching { StravaRoutes.finish(applicationContext, code, state, err, scope) }.getOrElse { "Strava: ${ErrText.shown("RoutesActivity strava", it, "couldn't connect · try again")}" }
            runOnUiThread { ui.toast(msg); if (sel != null) compute() }
        }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (detail != null) { detail = null; render(); return }
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun place(): RouteInputs.Place? = when (val s = sel) {
        null -> null
        RouteInputs.LIVE -> liveFix?.let { RouteInputs.Place(RouteInputs.liveKey(it), "Live", null, LocalDate.now()) }
        // home (about 1 km, as in Run windows) or a place you looked up: worked out like Live, from their own point
        HOME -> HikeFinder.home(this)?.let { RouteInputs.Place(RouteInputs.liveKey(it.at), "Home", null, LocalDate.now()) }
        OTHER -> otherAt?.let { RouteInputs.Place(RouteInputs.liveKey(it.second), it.first, null, LocalDate.now()) }
        else -> places.firstOrNull { it.key == s }
    }

    /** Where a place without a trip stop starts from. */
    private fun fixFor(): LL? = when (sel) { HOME -> HikeFinder.home(this)?.at; OTHER -> otherAt?.second; else -> liveFix }

    /** The input for [p]; the words under "From" say home or the place's name instead of "Live location". */
    private fun inputFor(ctx: Context, p: RouteInputs.Place): RouteEngine.Input? = RouteInputs.build(ctx, p, fixFor(), nightOverride, runMin, allTimes = timeMode == TimeMode.ALL)

    /** Where hikes are looked for: the place chosen here, else where you are on your trip, else home. */
    private fun hikeBase(): HikeBase? {
        val p = place()
        return when {
            p == null -> HikeFinder.baseOn(this, LocalDate.now())
            p.stop != null -> HikeFinder.stop(this, p.stop)
            sel == HOME -> HikeFinder.home(this)
            else -> fixFor()?.let { HikeBase(if (sel == OTHER) p.label else "Where you are", it, false) }
        }
    }

    private fun hikes() {
        val b = runCatching { hikeBase() }.getOrNull() ?: return
        runCatching { HikeUi.routesCard(this, col, b) { if (detail == null) render() } }.onFailure { DebugLog.error("routes: hikes", it) }
    }

    /** "Other place…": a town or address, for this session only. */
    private fun otherPlace() {
        val et = EditText(this).apply {
            hint = "Town, park or address"; setTextColor(GymColors.TEXT); setHintTextColor(GymColors.FAINT); isSingleLine = true
            setBackgroundResource(R.drawable.input_bg); setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0); addView(et) }
        AlertDialog.Builder(this).setTitle("Routes near").setView(box).setNegativeButton("Cancel", null).setPositiveButton("Search") { _, _ ->
            val q = et.text.toString().trim()
            if (q.isEmpty()) return@setPositiveButton
            ui.toast("Searching…")
            Thread {
                val l = runCatching { LocPrompt.search(this, q) }.getOrDefault(emptyList()).take(6)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    fun use(x: LocPrompt.Place) { otherAt = x.label.substringBefore(',').trim() to LL(x.lat, x.lon); sel = OTHER; out = null; runMin = null; compute() }
                    when (l.size) { 0 -> ui.toast("Nothing found for \"$q\""); 1 -> use(l[0]); else -> AlertDialog.Builder(this).setTitle("Which one?").setItems(l.map { it.label }.toTypedArray()) { _, i -> use(l[i]) }.show() }
                }
            }.start()
        }.show()
    }

    /**
     * Works it out again (a new place, limits, time of day or run length). The picks show as soon as they are ranked; shade from
     * buildings and the rest fill in after. It always ends in picks or a message with Try again: a watchdog stops the spinner after
     * [WATCHDOG_MS] even if a server never answers.
     */
    private fun compute() {
        val p = place() ?: run { render(); return }
        val input = inputFor(this, p) ?: run { error = "This stop has no place yet"; render(); return }
        val my = ++gen
        loading = true; refining = false; error = null
        render()
        handler.postDelayed({
            if (my == gen && loading && !isFinishing) {
                loading = false
                error = "No answer from the map data servers after ${WATCHDOG_MS / 1000}s. They may be busy; try again in a minute."
                DebugLog.log(null, "ERR", "routes: watchdog stopped the spinner after ${WATCHDOG_MS / 1000}s")
                render()
            }
        }, WATCHDOG_MS)
        Thread {
            val r = runCatching {
                val o = RouteEngine.run(applicationContext, input) { first ->
                    runOnUiThread { if (my == gen && !isFinishing) { out = first; loading = false; refining = true; error = null; render() } }
                }
                // the easy-pace fallback (read-only) after the routes, never before: with a new pace, again from the cached map data
                if (o.speed == null) {
                    runCatching { RoutePace.fetchFallback(applicationContext) }
                    if (RoutePace.speed(applicationContext) != null)
                        inputFor(applicationContext, p)?.let { RouteEngine.run(applicationContext, it) } ?: o
                    else o
                } else o
            }
            runOnUiThread {
                if (my != gen || isFinishing) return@runOnUiThread
                loading = false; refining = false
                r.onSuccess { out = it; error = null; loadIncidents(it) }.onFailure {
                    DebugLog.error("routes", it)
                    // picks already shown: keep them, say the extras didn't load
                    if (out?.input?.key == input.key && out?.partial == true) ui.toast("Shade from buildings couldn't be added: ${ErrText.plain(it)}")
                    else error = ErrText.plain(it)
                    out?.let { o -> loadIncidents(o) }
                }
                render()
            }
        }.start()
    }

    /** Reads the after-dark reports for the picks on the screen, once per set of picks; the page is drawn again when they are in. */
    private fun loadIncidents(o: RouteEngine.Output) {
        val picks = (o.picks + o.otherPicks + o.short).distinctBy { it.id }
        val key = o.input.key + picks.joinToString("|") { it.id }
        if (key == incFor && inc?.failed != true) return
        incFor = key; inc = null
        Thread {
            val f = Incidents.forPicks(applicationContext, picks)
            runOnUiThread { if (key == incFor && !isFinishing && !isDestroyed) { inc = f; render() } }
        }.start()
    }

    override fun onDestroy() { handler.removeCallbacksAndMessages(null); super.onDestroy() }

    private fun render() {
        if (isFinishing || isDestroyed) return
        col.removeAllViews()
        runCatching { PreviewUi.banner(this, col) { render() } }
        runCatching { val d = detail; val o = out; val pk = o?.picks?.firstOrNull { it.id == d } ?: o?.otherPicks?.firstOrNull { it.id == d } ?: o?.short?.firstOrNull { it.id == d }; if (d != null && o != null && pk != null) detailPage(o, pk) else listPage() }
            .onFailure { DebugLog.error("routes screen", it); ui.text(col, "Couldn't draw this screen: ${it.message}", 14f, GymColors.BAD) }
    }

    private fun box(parent: LinearLayout, bg: Int, stroke: Int? = null): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = ui.dp(14).toFloat(); setColor(bg); stroke?.let { setStroke(ui.dp(1), it) } }
            setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
        }
        parent.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(10) })
        return c
    }

    private fun flow(parent: LinearLayout, top: Int = 8): FlowRow {
        val f = FlowRow(this, ui.dp(6))
        parent.addView(f, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(top) })
        return f
    }

    // ================================================================ list

    private fun listPage() {
        val p = place()
        val o = out?.takeIf { p != null && it.input.key == p.key }
        ui.header(col, "Routes", "Paths, parks and creeks near where you stay", onBack = { finish() })

        // stop chips + Live
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (pl in places) row.addView(ui.chip(pl.label, sel == pl.key) { if (sel != pl.key) { sel = pl.key; out = null; runMin = null; compute() } },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(6) })
        row.addView(ui.chip("Live ◎", sel == RouteInputs.LIVE) { useLive() })
        fun gap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(6) }
        if (HikeFinder.home(this) != null) row.addView(ui.chip("Home", sel == HOME) { if (sel != HOME) { sel = HOME; out = null; runMin = null; compute() } }, gap())
        otherAt?.let { (n, _) -> row.addView(ui.chip(n, sel == OTHER) { if (sel != OTHER) { sel = OTHER; out = null; runMin = null; compute() } }, gap()) }
        row.addView(ui.chip("Other place…", false) { otherPlace() }, gap())
        col.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row); setPadding(0, 0, 0, ui.dp(6)) })
        ui.text(col, "My Strava routes ›", 13.5f, GymColors.LINK).apply { setPadding(ui.dp(4), 0, 0, ui.dp(8)); setOnClickListener { StravaRoutesActivity.open(this@RoutesActivity) } }

        if (p == null) {
            ui.text(ui.card(col), if (places.isEmpty()) "No trip stop with a place yet. Tap Home, Live ◎ (where you are now) or Other place…" else "Pick a stop above.", 14f, GymColors.DIM)
            hikes()
            return
        }
        val input = o?.input ?: inputFor(this, p)
        if (input != null) {
            val win = if (input.windowKnown) RGeo.hhmm(minOfDay(input.startMs)) + "–" + RGeo.hhmm(minOfDay(input.endMs)) else "no window yet (07:00 shown)"
            val cloud = o?.cloudPct?.let { if (it >= 80) "cloudy $it%" else if (it <= 25) "clear" else "cloud $it%" }
            ui.text(col, listOfNotNull(p.label, if (input.date == LocalDate.now()) null else Gym.dayLabel(input.date), "${PlanCalc.dur(input.runMin)} ${if (input.runPlanned) input.runName.lowercase().take(24) else "(no run planned)"}", win, cloud).joinToString(" · "),
                12.5f, GymColors.DIM).apply { setPadding(ui.dp(4), 0, 0, ui.dp(8)) }
        }

        // from
        val fb = box(col, RouteColors.BLUE_BG, RouteColors.LINK)
        val fr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fr.addView(TextView(this).apply { text = "From: ${if (sel == HOME) "home (about 1 km)" else if (sel == OTHER) "${p.label} (approximate)" else input?.from ?: "—"}"; textSize = 14.5f; setTextColor(GymColors.TEXT) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (p.stop != null) fr.addView(TextView(this).apply { text = "Set stay ›"; textSize = 13.5f; setTextColor(GymColors.LINK); setPadding(ui.dp(8), ui.dp(4), 0, ui.dp(4)); setOnClickListener { setStay(p) } })
        fb.addView(fr)
        if (sel != RouteInputs.LIVE) ui.text(fb, "use live location ›", 13f, GymColors.LINK, top = 4).setOnClickListener { useLive() }
        val status = when {
            loading -> "Finding routes… (OpenStreetMap data near ${input?.place ?: p.label}, cached for 14 days)"
            error != null -> "Couldn't work it out: $error"
            o != null && refining -> "Picks ready · adding shade from buildings…"
            o != null -> "Updated ${ago(o.at)} for this spot · area data for ${RGeo.mi(o.radiusM)} around" + if (input?.exact == false) (if (p.stop?.let { NoteStay.notFound(it) } == true) " · the address in your trip note wasn't found on the map: tap Set stay" else " · set your stay for better picks") else ""
            else -> ""
        }
        ui.text(fb, status, 12f, if (error != null) GymColors.BAD else GymColors.DIM, top = 4)
        if (error != null) ui.button(fb, "Try again") { compute() }

        gettingThere(p)

        // time of day: All times (default), Day, Night
        val night = o?.night ?: false
        val rk = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        for (m in TimeMode.entries) {
            rk.addView(ui.chip(m.label, timeMode == m) { if (timeMode != m) { timeMode = m; compute() } })
            rk.addView(View(this), LinearLayout.LayoutParams(ui.dp(6), 1))
        }
        col.addView(rk)
        val dayOrder = RouteStore.order(this, false).joinToString(" ▸ ") { it.word }
        val nightOrder = RouteStore.order(this, true).joinToString(" ▸ ") { it.word }
        val rankText = when (timeMode) {
            TimeMode.ALL -> "Ranking: All times — good by day ($dayOrder) and at night ($nightOrder), each tagged with when it's best"
            TimeMode.DAY -> "Ranking: Day — $dayOrder" + if (o?.heavyCloud == true && !night) " · clouds: shade matters less" else ""
            TimeMode.NIGHT -> "Ranking: Night — $nightOrder"
        }
        ui.text(col, "$rankText  (i)", 12.5f, GymColors.DIM, top = 6).apply {
            setPadding(ui.dp(4), ui.dp(6), 0, ui.dp(8))
            setOnClickListener { AlertDialog.Builder(this@RoutesActivity).setTitle("How routes are ranked").setMessage(
                "All times (default while travelling): each route is scored for the day and for the night and ranked on both, so the top picks work " +
                    "whenever you go. Tags say when each is best: \"best by day · shaded until 10:00\", \"OK at night · lit\", or \"day only · unlit\".\n\n" +
                    "Day: shade at your start time ▸ nature (near water, woods, parks) ▸ out & back that fits ▸ few road crossings.\n\n" +
                    "Night: lit ▸ popular (Strava, when connected) ▸ crossings ▸ traffic beside it. " +
                    "Only lit main streets count: parks, unlit paths, quiet back streets and routes nobody runs are left out, and a run that starts or ends in the dark shows no others. " +
                    "Areas to avoid in your trip note are never crossed.\n\nChange the order in Settings → Routes.").setPositiveButton("OK", null).show() }
        }

        if (o == null) { hikes(); return }
        o.note?.takeIf { o.picks.isNotEmpty() }?.let { ui.text(ui.card(col), it, 13.5f, GymColors.DIM) }
        if (o.speed == null) ui.text(col, "Easy pace unknown: no recent easy runs in intervals.icu, so turn distances and run-in aren't shown.", 12.5f, GymColors.WARN).apply { setPadding(ui.dp(4), 0, 0, ui.dp(8)) }
        RouteSafetyUi.unplaced(ui, col, o.avoid)
        if (o.picks.isEmpty()) { if ((o.night || o.dark) && o.excluded.isNotEmpty()) darkCard(o, p) else emptyCard(p, o.note) }
        if (o.picks.isNotEmpty()) {
            runCatching { RouteNearStay.section(this, ui, col, o, near) { render() } }.onFailure { DebugLog.error("routes: categories section", it) }
            ui.text(col, "Best overall", Ui.TITLE, GymColors.TEXT, bold = true, top = 6).apply { setPadding(ui.dp(4), ui.dp(6), 0, ui.dp(6)) }
        }
        for ((i, pk) in o.picks.take(3).withIndex()) pickCard(o, pk, i + 1)

        // dawn / night box (Day only: All times already counts the night)
        if (!o.night && !o.allTimes && o.otherPicks.isNotEmpty()) {
            val b = box(col, RouteColors.PURPLE_BG)
            ui.text(b, "Dawn / night", 14.5f, RouteColors.PURPLE, bold = true)
            val closed = o.otherExcluded.filter { it.second == "closed after dark" }.map { it.first.name }
            ui.text(b, "In the dark: " + o.otherPicks.take(2).joinToString(" or ") { it.name } + (if (closed.isNotEmpty()) " · ${closed.take(2).joinToString(", ")} close${if (closed.size == 1) "s" else ""} at night" else ""), 13f, GymColors.TEXT, top = 2)
            b.setOnClickListener { timeMode = TimeMode.NIGHT; compute() }
        }
        if ((o.night || o.dark) && o.excluded.isNotEmpty()) {
            val b = box(col, RouteColors.RED_BG)
            val why = o.excluded.groupBy { it.second }.entries.joinToString("; ") { (w, l) -> "$w: " + l.take(2).joinToString(", ") { it.first.name } }
            ui.text(b, "Not shown after dark — $why. In daylight they come back.", 13f, GymColors.BAD)
        }
        if (o.picks.none { it.kind != RouteFinder.Kind.DOOR } && o.short.isNotEmpty() && RouteStore.limits(this, p.date).drive == null)
            ui.button(col, "Longer paths a short drive away (≤ 15 min) ${dayWord(p)}") { RouteStore.setDayLimit(this, p.date, RouteStore.Lim.DRIVE, 15); compute() }
                .also { (it.layoutParams as? LinearLayout.LayoutParams)?.bottomMargin = ui.dp(12) }
        hikes()
        if (o.short.isNotEmpty()) {
            ui.text(col, "Too short for this run (${o.short.size}) ${if (showShort) "▴" else "›"}", 14f, GymColors.DIM, top = 6).apply {
                setPadding(ui.dp(4), ui.dp(10), ui.dp(4), ui.dp(10)); setOnClickListener { showShort = !showShort; render() }
            }
            if (showShort) {
                ui.text(col, "You'd have to repeat these more than ${RouteFinder.MAX_REPS} times.", 12.5f, GymColors.FAINT).apply { setPadding(ui.dp(4), 0, 0, ui.dp(8)) }
                for (pk in o.short) {
                    val c = ui.card(col)
                    ui.text(c, pk.name, 15f, GymColors.TEXT, bold = true)
                    ui.text(c, RouteEngine.accessText(pk.access) + " · path goes on for ${RGeo.mi(pk.availM)} · ${pk.reps} times", 13f, GymColors.DIM, top = 3)
                    c.setOnClickListener { detail = pk.id; render(); scroll.scrollTo(0, 0) }
                }
            }
        }
        ui.text(col, "Map data © OpenStreetMap contributors" + (if (o.popularityKnown) " · popularity: Strava segments" else "") + (if (o.orsUsed) " · access: openrouteservice.org" else "") +
            (o.paceFrom?.let { " · pace: $it" } ?: ""), 11.5f, GymColors.FAINT, top = 4).apply { setPadding(ui.dp(4), 0, 0, 0) }
    }

    /** Nothing within the limits: what to try, with one-tap fixes for this day. */
    /** In the dark and nothing good enough: says so, with what to do instead. */
    private fun darkCard(o: RouteEngine.Output, p: RouteInputs.Place) {
        val c = ui.card(col)
        ui.text(c, "Nothing safe enough after dark", 15.5f, GymColors.TEXT, bold = true)
        ui.text(c, "No route here is lit and on main streets for the whole run. Use the hotel treadmill" + (o.sunrise?.let { ", or wait for daylight (sunrise ${RGeo.hhmm(it)})" } ?: "") + ".", 13.5f, GymColors.DIM, top = 4)
        if (RouteStore.limits(this, p.date).drive == null) ui.button(c, "Look a short drive away (≤ 15 min) ${dayWord(p)}") { RouteStore.setDayLimit(this, p.date, RouteStore.Lim.DRIVE, 15); compute() }
    }

    private fun emptyCard(p: RouteInputs.Place, note: String? = null) {
        val c = ui.card(col)
        val lim = RouteStore.limits(this, p.date)
        ui.text(c, note ?: RouteFinder.emptyMessage(lim), 14f, GymColors.TEXT)
        val next = lim.walk?.let { w -> RouteFinder.Limits.WALK_CHOICES.firstOrNull { it > w } } ?: if (lim.walk == null) 10 else null
        if (next != null) ui.button(c, "Walk ≤ $next min ${dayWord(p)}") { RouteStore.setDayLimit(this, p.date, RouteStore.Lim.WALK, next); compute() }
        if (lim.drive == null) ui.button(c, "Turn on Drive (≤ 15 min) ${dayWord(p)}") { RouteStore.setDayLimit(this, p.date, RouteStore.Lim.DRIVE, 15); compute() }
        ui.button(c, "Try again") { compute() }
    }

    private fun dayWord(p: RouteInputs.Place) = if (p.date == LocalDate.now()) "today" else "on ${Gym.dayLabel(p.date)}"

    private fun minOfDay(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalTime().let { it.hour * 60 + it.minute }

    private fun ago(at: Long): String { val m = ((System.currentTimeMillis() - at) / 60_000).toInt(); return if (m < 2) "just now" else if (m < 60) "$m min ago" else "${m / 60} h ago" }

    /** Run in / Walk / Drive with today's limits; tap one to change it for that day. */
    private fun gettingThere(p: RouteInputs.Place) {
        val c = ui.card(col)
        ui.label(c, "Getting there", "You run there from where you stay, and it counts in the run (there and back). Walk and drive don't. Join the trail at the nearest good point, not the trailhead.")
        val lim = RouteStore.limits(this, p.date)
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(8), 0, 0) }
        for (l in RouteStore.Lim.entries) {
            val v = when (l) { RouteStore.Lim.RUN -> lim.runInM?.let { (it / 160.9344).roundToInt() }; RouteStore.Lim.WALK -> lim.walk; RouteStore.Lim.DRIVE -> lim.drive }
            val b = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(ui.dp(10), ui.dp(8), ui.dp(8), ui.dp(8))
                setBackgroundResource(if (v != null) R.drawable.chip_on else R.drawable.chip_off)
                setOnClickListener { pickLimit(p, l) }
            }
            b.addView(TextView(this).apply { text = l.label; textSize = 14.5f; setTextColor(if (v != null) GymColors.TEXT else GymColors.FAINT); typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) })
            b.addView(TextView(this).apply { text = v?.let { RouteStore.limitWord(l, it) } ?: "off today"; textSize = 12f; setTextColor(if (v != null) GymColors.DIM else GymColors.FAINT) })
            r.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = ui.dp(6) })
        }
        c.addView(r)
        ui.text(c, "Tap one to change it for ${if (p.date == LocalDate.now()) "today" else Gym.dayLabel(p.date)}; defaults in Settings → Routes.", 11.5f, GymColors.FAINT, top = 6)
    }

    private fun pickLimit(p: RouteInputs.Place, l: RouteStore.Lim) {
        val ch = RouteStore.choices(l)
        val items = listOf("Off") + ch.map { RouteStore.limitWord(l, it) }
        AlertDialog.Builder(this).setTitle("${l.label} · ${if (p.date == LocalDate.now()) "today" else Gym.dayLabel(p.date)}")
            .setItems(items.toTypedArray()) { _, i -> RouteStore.setDayLimit(this, p.date, l, if (i == 0) null else ch[i - 1]); compute() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun pickCard(o: RouteEngine.Output, pk: RouteFinder.Pick, n: Int) {
        val c = ui.card(col)
        val hr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        hr.addView(TextView(this).apply {
            text = n.toString(); textSize = 14f; gravity = Gravity.CENTER; setTextColor(if (n == 1) 0xFF0B0E13.toInt() else GymColors.TEXT)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (n == 1) GymColors.GOOD else 0xFF3A4150.toInt()) }
        }, LinearLayout.LayoutParams(ui.dp(26), ui.dp(26)).apply { marginEnd = ui.dp(10) })
        hr.addView(TextView(this).apply { text = pk.name; textSize = 16.5f; setTextColor(GymColors.TEXT); typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (RouteStore.savedPick(this, o.input.key) == pk.name) hr.addView(TextView(this).apply { text = "saved"; textSize = 11.5f; setTextColor(GymColors.GOOD) })
        c.addView(hr)
        ui.text(c, RouteEngine.describe(pk), 13f, GymColors.DIM, top = 6)
        val acc = RouteEngine.accessText(pk.access) + (pk.joinWhere?.takeIf { pk.access.mode != RouteFinder.Mode.DOOR }?.let { " · join at $it" } ?: "") +
            (if (pk.access.mode == RouteFinder.Mode.RUN) " · ${RouteFinder.minutes(RouteFinder.Mode.WALK, pk.access.meters, null)} min walk" else "") +
            (pk.alt?.takeIf { it.mode != RouteFinder.Mode.WALK }?.let { " · or " + RouteEngine.accessText(it).replaceFirstChar { ch -> ch.lowercase() } } ?: "")
        ui.text(c, acc, 14f, RouteColors.WATER, bold = true, top = 4)
        val f = flow(c)
        for ((t, color) in RouteEngine.tags(pk, o)) f.addView(FlowRow.tag(this, t, color))
        RouteSplitUi.small(ui, c, pk, o.speed != null, o.input)
        RouteSafetyUi.small(ui, c, pk, o, inc)
        val b = flow(c, 10)
        b.addView(FlowRow.tag(this, "Map & shade ›", GymColors.LINK) { detail = pk.id; render(); scroll.scrollTo(0, 0) })
        b.addView(FlowRow.tag(this, "Route map ›", GymColors.LINK) { RouteMapActivity.openPick(this, o, pk) })
        b.addView(FlowRow.tag(this, "Directions", GymColors.LINK) { directions(pk) })
        b.addView(FlowRow.tag(this, "GPX → watch", GymColors.LINK) { gpx(o, pk) })
        b.addView(FlowRow.tag(this, "Heatmap ›", GymColors.LINK) { heatmap(pk) })
        c.setOnClickListener { detail = pk.id; render(); scroll.scrollTo(0, 0) }
    }

    // ================================================================ detail

    private fun detailPage(o: RouteEngine.Output, pk: RouteFinder.Pick) {
        ui.header(col, pk.name, RouteEngine.describe(pk), onBack = { detail = null; render() })
        val ch = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, ui.dp(8)) }
        ch.addView(ui.chip("‹ Routes", false) { detail = null; render() })
        ch.addView(View(this), LinearLayout.LayoutParams(ui.dp(6), 1))
        for (m in TimeMode.entries) {
            ch.addView(ui.chip(m.label, timeMode == m) { if (timeMode != m) { timeMode = m; compute() } })
            ch.addView(View(this), LinearLayout.LayoutParams(ui.dp(6), 1))
        }
        col.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(ch) })
        // two fingers zoom; the button opens the full-screen map
        val mf = android.widget.FrameLayout(this)
        mf.addView(RouteMapView(this, o, pk), android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        mf.addView(MapSizeButton(this) { RouteMapActivity.openPick(this, o, pk, full = true) },
            android.widget.FrameLayout.LayoutParams(ui.dp(44), ui.dp(44), Gravity.TOP or Gravity.END).apply { topMargin = ui.dp(10); rightMargin = ui.dp(10) })
        ui.addView(col, mf, top = 0)
        ui.text(col, "Two fingers zoom · double tap: whole route · " + (if (pk.access.mode == RouteFinder.Mode.DOOR) "" else "dashed: getting there · ") +
            "green: the path · dark green: trees" + (if (pk.crossings.isNotEmpty()) " · red □: road crossing" else "") + (if (SafeAreas.near(o.avoid.areas, pk.bbox).isNotEmpty()) " · red area: avoid" else ""), 12f, GymColors.DIM, top = 6)
        if (o.speed != null) RouteSplitUi.card(ui, col, pk, o.input.runMin, o.input)
        RouteSafetyUi.card(ui, col, pk, o, inc)

        // for the planned run
        val win = if (o.input.windowKnown) RouteEngine.window(o) else "07:00 (no window yet)"
        val c = ui.card(col).also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(10) }
        ui.text(c, "For ${if (o.input.date == LocalDate.now()) "today's" else Gym.dayLabel(o.input.date) + "'s"} ${PlanCalc.dur(o.input.runMin)} · $win", 15.5f, GymColors.TEXT, bold = true)
        fun line(dot: Int, k: String, v: String) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(8), 0, 0) }
            r.addView(TextView(this).apply { text = "●"; textSize = 11f; setTextColor(dot); setPadding(0, ui.dp(2), ui.dp(8), 0) })
            r.addView(TextView(this).apply { text = k; textSize = 14f; setTextColor(GymColors.TEXT); typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) },
                LinearLayout.LayoutParams(ui.dp(92), ViewGroup.LayoutParams.WRAP_CONTENT))
            r.addView(TextView(this).apply { text = v; textSize = 13f; setTextColor(GymColors.DIM) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            c.addView(r)
        }
        val shade = pk.shadeAt
        val loses = pk.shade?.byHour?.entries?.firstOrNull { it.key > o.startMin / 60 && it.value < 0.4 }?.key
        if (shade != null) line(RouteEngine.tone(shade), "Shade", "~${(shade * 100).roundToInt()}% of the run in shade at your start" + (loses?.let { "; sun on it from ~${RGeo.hhmm(it * 60)}" } ?: ""))
        val nat = listOfNotNull(pk.water?.let { "along a $it" }, if (pk.greenFrac >= 0.3) "${(pk.greenFrac * 100).roundToInt()}% through parks / trees" else null, pk.surface?.replace('_', ' '))
        line(if (maxOf(pk.waterFrac, pk.greenFrac) >= 0.5) GymColors.GOOD else GymColors.WARN, "Nature", nat.joinToString(" · ").ifBlank { "mostly built-up" })
        val sig = pk.crossings.count { it.signal }
        line(if (pk.crossings.size <= 2) GymColors.GOOD else GymColors.WARN, "Traffic",
            (if (pk.crossings.isEmpty()) "no road crossings" else "${pk.crossings.size} road crossing${if (pk.crossings.size == 1) "" else "s"}" + (if (sig > 0) ", $sig with signals" else "")) +
                (pk.crossings.mapNotNull { it.road }.distinct().take(3).takeIf { it.isNotEmpty() }?.let { " (${it.joinToString(", ")})" } ?: "") +
                if (pk.trafficIdx < 0.15) "; otherwise off-street" else if (pk.trafficIdx > 0.5) "; next to a busy road" else "")
        line(if (pk.litFrac >= 0.8) GymColors.GOOD else GymColors.WARN, "Lights", "${(pk.litFrac * 100).roundToInt()}% lit" + if (pk.unlitFrac > 0.2) " · ${(pk.unlitFrac * 100).roundToInt()}% mapped unlit" else "")
        if (o.popularityKnown) line(if ((pk.popularity ?: 0) > 0) GymColors.GOOD else GymColors.WARN, "Popular",
            pk.popularity?.takeIf { it > 0 }?.let { "Strava: ${pk.segments} running segment${if (pk.segments == 1) "" else "s"} on it, $it athletes" } ?: "no Strava running segments on it")
        val am = pk.amenities
        line(if (am.isNotEmpty()) GymColors.GOOD else GymColors.WARN, "Water/WC",
            if (am.isEmpty()) "none mapped on the way (OSM)" else am.take(3).joinToString("; ") { (if (it.kind == "toilets") "toilets" else "water") + " at " + if (it.alongM < 150) "the start" else RGeo.mi(it.alongM) } + " (OSM)")
        pk.gainM?.let { line(GymColors.WARN, "Hills", "${RGeo.ftM(it)} each way (spot heights, OSM)") }

        // shade by start hour
        pk.shade?.let { sh ->
            val s = ui.card(col)
            val cloudWord = o.cloudPct?.let { if (it >= 80) "clouds $it%" else "cloud $it%" } ?: "clear sky"
            ui.text(s, "Shade on this route by start time (${if (o.input.date == LocalDate.now()) "today" else Gym.dayLabel(o.input.date)}, $cloudWord)", 13.5f, GymColors.TEXT, bold = true)
            val h0 = o.startMin / 60; val h1 = minOfDay(o.input.endMs) / 60
            ui.addView(s, ShadeBarsView(this, sh.byHour, sh.darkByHour, h0, maxOf(h0, h1 - if (minOfDay(o.input.endMs) % 60 == 0) 1 else 0)), top = 8)
            val pct = ((pk.shadeAt ?: 0.0) * 100).roundToInt()
            ui.text(s, "Your window $win  →  ~$pct% shaded", 15.5f, RouteEngine.tone(pct / 100.0), bold = true, top = 6)
            val sun0 = SolarPos.at(o.input.startMs, pk.join.lat, pk.join.lon)
            val sun1 = SolarPos.at(o.input.startMs + o.input.runMin * 60_000L, pk.join.lat, pk.join.lon)
            fun kv(k: String, v: String, color: Int = GymColors.DIM) {
                val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(6), 0, 0) }
                r.addView(TextView(this).apply { text = k; textSize = 13.5f; setTextColor(GymColors.TEXT); typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) },
                    LinearLayout.LayoutParams(ui.dp(98), ViewGroup.LayoutParams.WRAP_CONTENT))
                r.addView(TextView(this).apply { text = v; textSize = 13f; setTextColor(color) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                s.addView(r)
            }
            kv("Sun", if (sun0.elevation <= 0 && sun1.elevation <= 0) "below the horizon (dark)" else
                "${if (sun0.elevation < 25) "low" else "high"} in the ${RGeo.compass(sun0.azimuth)}, ${maxOf(0, sun0.elevation.roundToInt())}–${maxOf(0, sun1.elevation.roundToInt())}° up")
            kv("Buildings", if (sh.buildingsNear == 0) "none mapped beside it" else "${sh.buildingsNear} beside it, ${sh.buildingsKnown} with mapped heights · block ~${(sh.buildingFrac * 100).roundToInt()}% at ${RGeo.hhmm(minOf(18, maxOf(6, h0)) * 60)}")
            kv("Trees", if (!sh.treesMapped) "no trees mapped near it" else "canopy over ~${(sh.treeFrac * 100).roundToInt()}% of the way at ${RGeo.hhmm(minOf(18, maxOf(6, h0)) * 60)}")
            val conf = sh.confidence
            kv("Confidence", conf.word + " · " + when (conf) {
                RouteShade.Confidence.HIGH -> "building heights and trees known here"
                RouteShade.Confidence.MEDIUM -> "some building heights estimated (9 m)"
                RouteShade.Confidence.LOW -> "no buildings or trees mapped near it"
            }, if (conf == RouteShade.Confidence.HIGH) GymColors.GOOD else GymColors.WARN)
        }
        if (o.heavyCloud && !o.night) ui.text(box(col, RouteColors.BLUE_BG), "Clouds forecast ${o.cloudPct}% at ${RGeo.hhmm(o.startMin / 60 * 60)} → shade matters less today; later starts are fine on this route.", 13f, RouteColors.WATER)

        // make it fit
        val m = ui.card(col)
        ui.text(m, "Make it fit", 15.5f, GymColors.TEXT, bold = true)
        val f = flow(m)
        val mins = (listOf(o.input.runMin) + listOf(30, 40, 45, 60, 75, 90)).distinct().sorted().filter { it in 20..150 }
        for (mm in mins) {
            val t = RouteEngine.fitText(pk, mm, if (mm == o.input.runMin) o.speed else RoutePace.speed(this)?.first ?: o.speed) ?: continue
            f.addView(FlowRow.tag(this, t, if (mm == o.input.runMin) GymColors.GOOD else GymColors.LINK) { if (mm != o.input.runMin) { runMin = mm; compute() } })
        }
        if (o.speed == null) ui.text(m, "Turn distances need your easy pace (from recent easy runs in intervals.icu).", 12.5f, GymColors.WARN, top = 4)
        val b = flow(m, 10)
        b.addView(FlowRow.tag(this, if (pk.access.mode == RouteFinder.Mode.DRIVE) "Directions to start (drive)" else "Directions to start", GymColors.LINK) { directions(pk) })
        b.addView(FlowRow.tag(this, "GPX → watch", GymColors.LINK) { gpx(o, pk) })
        b.addView(FlowRow.tag(this, "Route map ›", GymColors.LINK) { RouteMapActivity.openPick(this, o, pk) })
        val saved = RouteStore.savedPick(this, o.input.key) == pk.name
        b.addView(FlowRow.tag(this, if (saved) "Saved for trip ✓" else "Save for trip", if (saved) GymColors.GOOD else GymColors.LINK) {
            RouteStore.savePick(this, o.input.key, if (saved) null else pk.name); runCatching { PlanWidgets.renderAll(this) }; render()
        })
        b.addView(FlowRow.tag(this, "Heatmap ›", GymColors.LINK) { heatmap(pk) })
        ui.text(col, "Map data © OpenStreetMap contributors · shade from mapped buildings and trees, the sun's position (NOAA) and the hourly cloud forecast.", 11.5f, GymColors.FAINT, top = 4)
    }

    // ================================================================ actions

    private fun directions(pk: RouteFinder.Pick) {
        val drive = pk.access.mode == RouteFinder.Mode.DRIVE
        val nav = Intent(Intent.ACTION_VIEW, Uri.parse(RGeo.mapsNavUri(pk.join.lat, pk.join.lon, drive))).setPackage("com.google.android.apps.maps")
        runCatching { startActivity(nav) }.onFailure {
            runCatching { startActivity(WidgetRenderer.browserIntent(this, RGeo.mapsWebUrl(pk.join.lat, pk.join.lon, drive))) }.onFailure { ui.toast("No maps app found") }
        }
    }

    private fun heatmap(pk: RouteFinder.Pick) {
        val c = RouteEngine.center(pk)
        runCatching { startActivity(WidgetRenderer.browserIntent(this, RGeo.heatmapUrl(c.lat, c.lon, RouteEngine.zoom(pk)))) }.onFailure { ui.toast("No browser found") }
    }

    /** The out-and-back (with the run-in when it's run) as a GPX track, to the share sheet (watch apps, Garmin Connect…). */
    private fun gpx(o: RouteEngine.Output, pk: RouteFinder.Pick) {
        val runIn = if (pk.access.mode == RouteFinder.Mode.RUN || pk.access.mode == RouteFinder.Mode.DOOR) pk.access.path else emptyList()
        val pts = if (pk.kind == RouteFinder.Kind.LOOP) runIn + pk.trail + runIn.reversed() else runIn + pk.trail + pk.trail.reversed() + runIn.reversed()
        val name = "${pk.name} ${PlanCalc.dur(o.input.runMin)}"
        val fn = "route-" + pk.name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifBlank { "run" } + ".gpx"
        runCatching {
            val dir = File(cacheDir, "shared").apply { mkdirs() }
            File(dir, fn).writeText(RGeo.gpx(name, pts.map { it.lat to it.lon }))
            val share = Intent(Intent.ACTION_SEND).setType("application/gpx+xml")
                .putExtra(Intent.EXTRA_STREAM, LogFileProvider.uriFor(this, fn)).putExtra(Intent.EXTRA_SUBJECT, name)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(share, "GPX → watch"))
        }.onFailure { ui.toast("Couldn't make the GPX: ${ErrText.shown("RoutesActivity", it)}") }
    }

    private fun useLive() {
        withFix { ll ->
            if (ll == null) { ui.toast("No location fix. Turn location on and try again."); return@withFix }
            liveFix = ll; sel = RouteInputs.LIVE; out = null; runMin = null
            compute()
        }
    }

    /** "Set stay": search an address (the phone's geocoder), or use where you are now. Saved on this phone only. */
    private fun setStay(p: RouteInputs.Place) {
        val et = EditText(this).apply {
            hint = "Hotel or address"; setTextColor(GymColors.TEXT); setHintTextColor(GymColors.FAINT); isSingleLine = true
            setBackgroundResource(R.drawable.input_bg); setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0); addView(et) }
        box.addView(TextView(this).apply { text = "Kept on this phone only; only the approximate area is ever sent anywhere."; textSize = 12f; setTextColor(GymColors.DIM); setPadding(0, ui.dp(8), 0, 0) })
        val b = AlertDialog.Builder(this).setTitle("Where you stay in ${p.label}").setView(box)
            .setPositiveButton("Search") { _, _ -> search(p, et.text.toString().trim()) }
            .setNeutralButton("Where I am now") { _, _ -> withFix { ll -> if (ll == null) ui.toast("No location fix") else { RouteStore.saveStay(this, p.key, ll, "Saved spot"); compute() } } }
        // its own stay or one reused from an earlier stop in the same city: either can go back to the city centre
        val stop = p.stop
        val hasStay = RouteStore.stay(this, p.key) != null || (stop != null && runCatching { Stays.saved(this, stop) }.getOrNull() != null)
        if (hasStay) b.setNegativeButton("Use city centre") { _, _ ->
            if (stop != null) Stays.clear(this, stop) else RouteStore.clearStay(this, p.key)
            compute()
        }
        b.show()
    }

    private fun search(p: RouteInputs.Place, q: String) {
        if (q.isBlank()) return
        ui.toast("Searching…")
        Thread {
            val found = runCatching { LocPrompt.search(this, if (q.contains(',')) q else "$q, ${p.stop?.city ?: ""}") }.getOrDefault(emptyList())
            runOnUiThread {
                if (found.isEmpty()) { ui.toast("Nothing found for “$q”"); return@runOnUiThread }
                AlertDialog.Builder(this).setTitle("Pick your stay").setItems(found.map { it.label }.toTypedArray()) { _, i ->
                    val f = found[i]
                    RouteStore.saveStay(this, p.key, LL(f.lat, f.lon), f.label.substringBefore(',').take(30).ifBlank { "Your stay" })
                    compute()
                }.setNegativeButton("Cancel", null).show()
            }
        }.start()
    }

    // ================================================================ location (precise, foreground, only when you tap)

    private fun withFix(cb: (LL?) -> Unit) {
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            afterFix = cb
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOC)
            return
        }
        ui.toast("Getting your location…")
        if (fine) gpsFix(cb) else LocPrompt.coarseFix(this) { l -> cb(l?.let { LL(it.latitude, it.longitude) }) }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_LOC) return
        val cb = afterFix ?: return
        afterFix = null
        if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) withFix(cb) else ui.toast("No location permission: set your stay by address instead")
    }

    @Suppress("MissingPermission", "DEPRECATION")
    private fun gpsFix(cb: (LL?) -> Unit) {
        val lm = getSystemService(LocationManager::class.java) ?: run { cb(null); return }
        val recent = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < 2 * 60_000L && it.accuracy < 60 }.minByOrNull { it.accuracy }
        if (recent != null) { cb(LL(recent.latitude, recent.longitude)); return }
        val handler = Handler(Looper.getMainLooper())
        var done = false
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) { if (!done) { done = true; handler.removeCallbacksAndMessages(null); runCatching { lm.removeUpdates(this) }; cb(LL(location.latitude, location.longitude)) } }
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Deprecated in Java") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        val provider = if (runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) LocationManager.GPS_PROVIDER else LocationManager.NETWORK_PROVIDER
        if (runCatching { lm.requestSingleUpdate(provider, listener, Looper.getMainLooper()) }.isFailure) { LocPrompt.coarseFix(this) { l -> cb(l?.let { LL(it.latitude, it.longitude) }) }; return }
        handler.postDelayed({
            if (!done) { done = true; runCatching { lm.removeUpdates(listener) }; LocPrompt.coarseFix(this) { l -> cb(l?.let { LL(it.latitude, it.longitude) }) } }
        }, 20_000L)
    }
}
