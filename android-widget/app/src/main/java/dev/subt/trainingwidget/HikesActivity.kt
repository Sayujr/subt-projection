package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.time.LocalDate

/**
 * Hikes (☰ › Hikes): this weekend, your trip, and saved. Tap one for the day: when to leave, start and be back, the total distance, the car
 * route, shade by hour and places for kids. Ratings come from your "Hikes" note; the only thing ever written is a Hike you add to your plan.
 */
class HikesActivity : Activity() {
    enum class Tab(val label: String) { WEEKEND("This weekend"), TRIP("My trip"), SAVED("Saved"), FOOD("Food") }

    companion object {
        private const val REQ_LOC = 0x5253
        fun intent(ctx: Context, base: HikeBase? = null, hikeId: String? = null): Intent = Intent(ctx, HikesActivity::class.java).apply {
            base?.let { putExtra("n", it.name).putExtra("la", it.at.lat).putExtra("lo", it.at.lon).putExtra("e", it.exact).putExtra("h", it.home).putExtra("f", it.from?.toString()).putExtra("t", it.to?.toString()).putExtra("z", it.zoneId) }
            hikeId?.let { putExtra("id", it) }
        }
    }

    private lateinit var ui: GymUi
    private lateinit var scroll: ScrollView
    private lateinit var col: LinearLayout
    private var tab = Tab.WEEKEND
    /** A place chosen here instead of the weekend's own (home, or the trip's stop that Saturday). */
    private var other: HikeBase? = null

    // the open hike
    private var item: Hikes.Item? = null
    private var base: HikeBase? = null
    private var date: LocalDate = LocalDate.now()
    private var start = 9 * 60 + 30
    private var backBy: Int? = null
    private var stop: Hikes.Fun? = null
    private var stopMin = 45
    private var funs: List<Hikes.Fun>? = null
    private var around: HikeFinder.Around? = null
    private var asked: String? = null
    private var foods: List<Eats.Near>? = null
    private var foodsError: String? = null
    /** Kind of food on the open hike's page (your usual one first). */
    private var foodKind = Eats.Kind.INDIAN

    // the Food tab: where, what, and what the map answered per place and kind
    private var foodAt: HikeBase? = null
    private var foodHike: Hikes.Item? = null
    private var tabKind = Eats.Kind.INDIAN
    private var allPicks = false
    private val onMap = HashMap<String, List<Eats.Near>>()
    private val mapError = HashMap<String, String>()
    private var detailError: String? = null
    // the open hike's photos, map and the way picked on it
    private var photos: List<Pair<RoutePhoto, android.graphics.Bitmap>> = emptyList()
    private var ground: HikeGround? = null
    private var way: HikeGround.To? = null
    private var wayModel: RouteMapModel? = null
    private var wayAt: Int? = null
    private var wantId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(32)) }
        scroll.addView(col); setContentView(scroll)
        foodKind = HikeStore.food(this); tabKind = foodKind
        if (intent.hasExtra("n")) {
            fun d(k: String) = intent.getStringExtra(k)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            val b = HikeBase(intent.getStringExtra("n")!!, LL(intent.getDoubleExtra("la", 0.0), intent.getDoubleExtra("lo", 0.0)), intent.getBooleanExtra("e", false), d("f"), d("t"), intent.getBooleanExtra("h", false), intent.getStringExtra("z"))
            if (b.from != null) { tab = Tab.TRIP; base = b } else { other = b; base = b }
            wantId = intent.getStringExtra("id")
        }
        draw()
        // the note, in the background, with its own gap between reads
        if (!Net.offline) Thread {
            val v = HikeStore.version(this)
            val before = HikeDone.all(this)
            Prefs.credentials(this)?.let { c ->
                runCatching { HikeStore.sync(applicationContext, c) }.onFailure { DebugLog.error("hikes note not read", it) }
                runCatching { HikeDone.sync(applicationContext, c) }.onFailure { DebugLog.error("recorded hikes not read", it) }
            }
            if (HikeStore.version(this) != v || HikeDone.all(this) != before) runOnUiThread { if (!isDestroyed) draw() }
        }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (item != null) close() else @Suppress("DEPRECATION") super.onBackPressed() }

    private fun close() { item = null; wantId = null; draw(); scroll.scrollTo(0, 0) }

    private fun draw() {
        col.removeAllViews()
        // opened from a card: straight to that hike once the list is here
        val id = wantId; val b = base
        if (id != null && b != null && item == null) {
            val i = HikeUi.list(this, b) { if (item == null) draw() }?.items?.firstOrNull { it.hike.id == id }
            if (i != null) { wantId = null; open(i, b); return }
        }
        if (item != null) detail() else list()
    }

    // ================================================================ the list

    private fun list() {
        ui.header(col, "Hikes", when (tab) { Tab.WEEKEND -> weekendBase()?.let { "From ${it.word}" } ?: "" ; Tab.TRIP -> "My trip"; Tab.SAVED -> "Saved"; Tab.FOOD -> "Food" }, debug = null)
        ui.chipRow(col, Tab.entries.map { t -> ui.chip(t.label, t == tab) { tab = t; wantId = null; draw() } })
        when (tab) { Tab.WEEKEND -> weekend(); Tab.TRIP -> trip(); Tab.SAVED -> saved(); Tab.FOOD -> food() }
    }

    private fun weekendBase(): HikeBase? = other ?: HikeFinder.baseOn(this, Hikes.weekend(LocalDate.now()).first)

    private fun weekend() {
        val b = weekendBase()
        val home = HikeFinder.home(this)
        val own = HikeFinder.baseOn(this, Hikes.weekend(LocalDate.now()).first)
        val places = listOfNotNull(own, home).distinctBy { it.name }
        flow((places.map { p -> ui.chip(if (p.home) "Home" else p.name, b?.name == p.name) { other = p; draw() } }) +
            listOfNotNull(b?.takeIf { x -> places.none { it.name == x.name } }?.let { x -> ui.chip(x.name, true) {} }) +
            ui.chip("Live ◎", false) { live() } + ui.chip("Other place…", false) { otherPlace() })
        if (b == null) { ui.text(ui.card(col), "Set where you live in Run windows, or choose Other place…", 14f, GymColors.DIM); settings(); return }
        better(b)
        filters()
        val f = HikeUi.list(this, b) { if (item == null) draw() }
        if (f == null) ui.text(ui.card(col), "Looking for hikes near ${b.word}…", 14f, GymColors.DIM)
        else hikes(f, b)
        settings()
    }

    /** Saturday or Sunday: weather, sunset and the run planned that day. */
    private fun better(b: HikeBase) {
        val h = HikeUi.hours(this, b)
        val (sat, sun) = Hikes.weekend(LocalDate.now())
        val days = listOf(sat, sun).filter { !it.isBefore(LocalDate.now()) }.map { HikeFinder.day(this, it, b.at, h, b.zone) }
        val best = Hikes.better(days)
        val c = ui.card(col)
        for (d in days) ui.row(c, "${Hikes.dayName(d.date)}  ${Hikes.dayText(d)}", if (d === best) "better day" else "", GymColors.GOOD)
        val runs = days.filter { it.runName != null }.joinToString(" · ") { "${Hikes.dayName(it.date)}: ${it.runName}" }
        ui.text(c, if (runs.isEmpty()) "No run planned on ${if (days.size == 2) "either day" else Hikes.dayName(days[0].date)}." else "Your runs: $runs", 12.5f, GymColors.DIM, top = 4)
    }

    private fun flow(chips: List<TextView>) {
        val f = FlowRow(this, ui.dp(6))
        for (c in chips) f.addView(c)
        ui.addView(col, f, top = 8)
    }

    private fun filters() {
        val on = HikeStore.filters(this)
        flow(Hikes.Filter.entries.map { x -> ui.chip(x.label, x in on) { HikeStore.setFilters(this, if (x in on) on - x else on + x); draw() } })
        ui.text(col, "Sort: ${HikeStore.sort(this).label} ▾", 14f, GymColors.LINK, bold = true, top = 10).setOnClickListener {
            val all = Hikes.Sort.entries
            AlertDialog.Builder(this).setTitle("Sort by").setSingleChoiceItems(all.map { it.label }.toTypedArray(), all.indexOf(HikeStore.sort(this))) { d, i -> HikeStore.setSort(this, all[i]); d.dismiss(); draw() }.show()
        }
    }

    private fun hikes(f: HikeFinder.Found, b: HikeBase) {
        val did = HikeDone.byHike(this); val places = HikeStore.note(this).places
        // the ones you did go below the new ones
        val l = Hikes.list(f.items, HikeStore.filters(this), HikeStore.sort(this)).sortedBy { it.hike.id in did }
        val far = f.items.count { it.drive != null && it.drive.minutes > Hikes.MAX_DRIVE_MIN }
        if (!f.rated) ui.text(ui.card(col), "No rated hikes for ${b.word} yet. Ask Claude for hikes there: they come in through a note called \"Hikes\" in intervals.icu." +
            (if (f.items.isNotEmpty()) " Below: named trails on OpenStreetMap, without ratings." else "") + (f.error?.let { "\n$it" } ?: ""), 13f, GymColors.DIM)
        else if (l.isEmpty()) ui.text(ui.card(col), "None of the ${f.items.size} hikes fits all your filters.", 14f, GymColors.DIM)
        for (i in l) {
            val c = ui.card(col)
            HikeUi.hikeLines(ui, c, i, Hikes.why(i, f.items), false, eat = EatFinder.forHike(this, i, places), did = did[i.hike.id]) { open(i, b) }
        }
        if (far > 0) ui.text(col, "$far more than 2 hours away not shown.", 12f, GymColors.FAINT, top = 6)
        credit(f.rated)
    }

    private fun credit(rated: Boolean) {
        ui.text(col, (if (rated) "Ratings and times: AllTrails" + (HikeStore.note(this).updated?.let { ", looked up " + Hikes.ago(it, LocalDate.now()) } ?: "") + ". " else "") +
            "Drive times are without live traffic; \"about\" is worked out from the straight line. Places: © OpenStreetMap contributors.", 11.5f, GymColors.FAINT, top = 8)
    }

    // ---------------------------------------------------------------- trip

    private fun trip() {
        val stops = HikeFinder.stops(this)
        if (stops.isEmpty()) { ui.text(ui.card(col), "No trip ahead. Towns and dates come from your Travel itinerary note in intervals.icu.", 14f, GymColors.DIM); return }
        filters()
        val on = HikeStore.filters(this); val sort = HikeStore.sort(this)
        val did = HikeDone.byHike(this); val places = HikeStore.note(this).places
        var rated = false
        for ((n, s) in stops.withIndex()) {
            // only the next few towns look things up at once
            val f = if (n < 4) HikeUi.list(this, s) { if (item == null) draw() } else null
            val c = ui.card(col)
            ui.text(c, s.name, Ui.LEAD, bold = true)
            ui.text(c, listOfNotNull(s.from?.let { a -> Gym.dayLabel(a) + (s.to?.takeIf { it != a }?.let { " – " + Gym.dayLabel(it) } ?: "") }, if (s.exact) "from your stay" else "from the town centre").joinToString(" · "), 12.5f, GymColors.DIM)
            val l = f?.let { Hikes.list(it.items, on, sort) }.orEmpty().sortedBy { it.hike.id in did }
            if (f?.rated == true) rated = true
            when {
                f == null -> ui.text(c, if (n < 4) "Looking for hikes…" else "Looked up closer to the date.", 13f, GymColors.DIM, top = 6)
                l.isEmpty() -> ui.text(c, if (f.items.isEmpty()) "No hikes found here yet." else "None fits your filters.", 13f, GymColors.DIM, top = 6)
                else -> {
                    if (!f.rated) ui.text(c, "No ratings here yet: trails on OpenStreetMap.", 12.5f, GymColors.DIM, top = 4)
                    for (i in l.take(4)) HikeUi.hikeLines(ui, c, i, null, true, eat = EatFinder.forHike(this, i, places), did = did[i.hike.id]) { open(i, s) }
                    if (l.size > 4) ui.text(c, "All ${l.size} ›", 13f, GymColors.LINK, top = 6).setOnClickListener { tab = Tab.WEEKEND; other = s; draw() }
                }
            }
            val next = stops.getOrNull(n + 1) ?: continue
            val way = HikeFinder.between(this, s, next).filter { x -> on.all { it.ok(x.item) } }.take(3)
            if (way.isEmpty()) continue
            val w = ui.card(col)
            ui.text(w, "On the way: ${s.name} → ${next.name}", Ui.LEAD, bold = true)
            ui.text(w, listOfNotNull(next.from?.let { Gym.dayLabel(it) }, "about ${Hikes.dur(Hikes.about(s.at, next.at).minutes)} drive").joinToString(" · "), 12.5f, GymColors.DIM)
            for (x in way) HikeUi.hikeLines(ui, w, x.item, null, true, "about +${x.extraMin} min on the drive · ${Hikes.alongWord(x.along)}") { open(x.item, s) }
        }
        ui.text(col, "Towns and dates come from your trip note. Nothing to type.", 12f, GymColors.FAINT, top = 8)
        credit(rated)
    }

    // ---------------------------------------------------------------- saved

    private fun saved() {
        val plans = HikeStore.plans(this); val hikes = HikeStore.saved(this)
        if (plans.isEmpty() && hikes.isEmpty()) { ui.text(ui.card(col), "Nothing saved yet. Open a hike and tap Save, or Save this plan.", 14f, GymColors.DIM); return }
        if (plans.isNotEmpty()) ui.label(col, "Plans")
        for (p in plans) {
            val d = Hikes.day(p); val c = ui.card(col)
            ui.text(c, "${p.name} · ${Gym.dayLabel(p.date)}", Ui.HEAD, bold = true)
            ui.text(c, "Leave ${RGeo.hhmm(d.leave)} · start ${RGeo.hhmm(p.start)} · back ${RGeo.hhmm(d.back)}", 13f, GymColors.GOOD, top = 2)
            ui.text(c, "Hike ${RouteProfile.miKm(p.hikeM)} · drive ${if (p.about) "about " else ""}${RouteProfile.miKm(d.driveM)}", 13f, GymColors.DIM, top = 2)
            ui.smallButtons(c, listOf(Triple("Drive there", true, { HikeUi.open(this, Hikes.mapsUrl(p.at, p.name, null, null)) }),
                Triple("Remove", false, { HikeStore.removePlan(this, p); draw(); ui.toast("Removed ${p.name} from your saved plans") })))
        }
        if (plans.size > 1) Hikes.totals(plans).let { (h, m) -> ui.text(col, "All saved plans: hike ${RouteProfile.miKm(h)} · drive ${RouteProfile.miKm(m)}", 13f, GymColors.DIM, top = 6) }
        if (hikes.isNotEmpty()) ui.label(col, "Hikes")
        val b = weekendBase()
        for (h in hikes) {
            val c = ui.card(col)
            // the note's newer version of it (rating, closure) when it is still there
            val now = HikeStore.note(this).hikes.firstOrNull { it.id == h.id } ?: h
            val i = Hikes.Item(now, now.start, if (b != null && now.start != null) Hikes.about(b.at, now.start) else null, true)
            HikeUi.hikeLines(ui, c, i, null, false, i.drive?.let { "${Hikes.driveText(it)} from ${b!!.word}" }, did = HikeDone.of(this, h.id)) { if (b != null) open(i, b) }
            ui.text(c, "Remove", 13f, GymColors.LINK, top = 4).setOnClickListener { HikeStore.setSaved(this, h, false); draw() }
        }
    }

    // ---------------------------------------------------------------- rule, Today, Friday

    private fun settings() {
        ui.label(col, "How far is worth it?")
        val c = ui.card(col)
        val tiers = HikeStore.tiers(this)
        for ((n, t) in tiers.withIndex()) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setOnClickListener { chooseTier(n) } }
            ui.row(r, t.label, "${t.need} ›", GymColors.LINK)
            c.addView(r)
        }
        ui.label(col, "Hikes on Today")
        val d = ui.card(col)
        val r = HikeStore.todayRule(this); val today = LocalDate.now()
        val a = Hikes.weekend(today).first; val b = Hikes.weekend(today, 1).first
        HikeUi.switchRow(ui, d, "On a trip", null, r.trip) { HikeStore.setTrip(this, it); draw() }
        HikeUi.switchRow(ui, d, "This weekend", Gym.dayLabel(a) + " and Sun", a in r.once || r.every) { HikeStore.setOnce(this, a, it); if (r.every) ui.toast("Every weekend is on: switch that off first") ; draw() }
        HikeUi.switchRow(ui, d, "Next weekend", Gym.dayLabel(b) + " and Sun", b in r.once || r.every) { HikeStore.setOnce(this, b, it); if (r.every) ui.toast("Every weekend is on: switch that off first"); draw() }
        HikeUi.switchRow(ui, d, "Every weekend", null, r.every) { HikeStore.setEvery(this, it); draw() }
        r.note.filter { !it.second.isBefore(today) }.forEach { ui.text(d, "From your note: ${Gym.dayLabel(it.first)}" + if (it.second != it.first) " – ${Gym.dayLabel(it.second)}" else "", 12.5f, GymColors.DIM, top = 2) }
        ui.text(d, "Or tell Claude: \"show hikes on Today next weekend\".", 12.5f, GymColors.DIM, top = 4)
        val cat = NotifySettings.cat(HikeNotify.CAT)
        HikeUi.switchRow(ui, d, "Friday reminder", "Friday at ${RGeo.hhmm(NotifySettings.time(this, cat))}: the best hike for the weekend", NotifySettings.isOn(this, cat)) { NotifySettings.setOn(this, cat, it); draw() }
    }

    private fun chooseTier(n: Int) {
        val t = HikeStore.tiers(this)
        val ch = Hikes.CHOICES.map { (r, v) -> t[n].copy(rating = r, reviews = v) }
        AlertDialog.Builder(this).setTitle("${t[n].label}: worth it from").setSingleChoiceItems(ch.map { it.need }.toTypedArray(), ch.indexOf(t[n])) { d, i ->
            HikeStore.setTiers(this, t.mapIndexed { k, x -> if (k == n) ch[i] else x }); d.dismiss(); draw()
        }.setNeutralButton("All back to default") { _, _ -> HikeStore.setTiers(this, Hikes.TIERS); draw() }.show()
    }

    // ---------------------------------------------------------------- another place

    private fun otherPlace() {
        val et = EditText(this).apply { hint = "Town or park"; setTextColor(GymColors.TEXT); setHintTextColor(GymColors.FAINT); isSingleLine = true; setBackgroundResource(R.drawable.input_bg); setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10)) }
        val box = LinearLayout(this).apply { setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0); addView(et, LinearLayout.LayoutParams(-1, -2)) }
        AlertDialog.Builder(this).setTitle(if (tab == Tab.FOOD) "Food near" else "Hikes near").setView(box).setNegativeButton("Cancel", null).setPositiveButton("Search") { _, _ ->
            val q = et.text.toString().trim()
            if (q.isEmpty()) return@setPositiveButton
            ui.toast("Searching…")
            Thread {
                val l = runCatching { LocPrompt.search(this, q) }.getOrDefault(emptyList()).take(6)
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    fun use(p: LocPrompt.Place) { val x = HikeBase(p.label.substringBefore(',').trim(), LL(p.lat, p.lon), false); if (tab == Tab.FOOD) { foodAt = x; foodHike = null } else other = x; draw() }
                    when (l.size) { 0 -> ui.toast("Nothing found for \"$q\""); 1 -> use(l[0]); else -> AlertDialog.Builder(this).setTitle("Which one?").setItems(l.map { it.label }.toTypedArray()) { _, i -> use(l[i]) }.show() }
                }
            }.start()
        }.show()
    }

    private fun live() {
        val p = android.Manifest.permission.ACCESS_COARSE_LOCATION
        if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) { requestPermissions(arrayOf(p), REQ_LOC); return }
        ui.toast("Getting your location…")
        LocPrompt.coarseFix(this) { l ->
            if (isDestroyed) return@coarseFix
            if (l == null) ui.toast("No location fix. Turn location on and try again.") else { val x = HikeBase("Where you are", LL(l.latitude, l.longitude), false); if (tab == Tab.FOOD) { foodAt = x; foodHike = null } else other = x; draw() }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_LOC) return
        if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) live() else ui.toast("No location permission: use Other place… instead")
    }

    // ================================================================ one hike

    private fun open(i: Hikes.Item, b: HikeBase) {
        item = i; base = b
        funs = null; around = null; detailError = null; photos = emptyList(); ground = null; way = null; wayModel = null; wayAt = null; stop = null; foods = null; foodsError = null; foodKind = HikeStore.food(this)
        val old = HikeStore.plans(this).firstOrNull { it.hikeId == i.hike.id && !it.date.isBefore(LocalDate.now()) }
        date = old?.date ?: days(b).let { l -> val h = HikeUi.hours(this, b); Hikes.better(l.take(2).map { HikeFinder.day(this, it, b.at, h, b.zone) })?.date?.takeIf { l.size >= 2 } ?: l.first() }
        start = old?.start ?: (9 * 60 + 30); backBy = old?.backBy; stop = old?.stop; stopMin = old?.stopMin ?: 45
        draw(); scroll.scrollTo(0, 0)
        loadDetail(); loadFoods(); loadPhotos()
    }

    private fun loadPhotos() {
        val i = item ?: return; val at = i.start?.takeIf { !i.approx } ?: return
        RoutePhotos.loadNear(this, at, 6) { l -> if (!isDestroyed && item === i) { photos = l; draw() } }
    }

    /** The way to the spot tapped on the map; its heights come after it. */
    private fun choose(t: HikeGround.To?) {
        val i = item ?: return
        if (t == null) { ui.toast("No path to that spot on the map"); return }
        way = t; wayModel = null; wayAt = null; draw()
        val app = applicationContext
        Thread {
            val m = runCatching { HikeGround.model(i.hike.name, t) { l -> runCatching { TerrainTiles.heights(app, l, 14, !Net.offline) }.getOrDefault(l.map { null }) } }.onFailure { DebugLog.error("hike: heights not read", it) }.getOrNull()
            runOnUiThread { if (!isDestroyed && item === i && way === t && m != null) { wayModel = m; draw() } }
        }.start()
    }

    private fun loadFoods() {
        val i = item ?: return; val k = foodKind
        foods = null; foodsError = null
        Thread {
            for (net in listOf(false, true)) {
                if (net && Net.offline) break
                val r = runCatching { EatFinder.near(applicationContext, i, k, net) }
                val e = r.exceptionOrNull()?.let { DebugLog.error("hike: places to eat not read", it); ErrText.plain(it) }
                runOnUiThread { if (!isDestroyed && item === i && foodKind == k) { r.getOrNull()?.let { foods = it }; foodsError = e; draw() } }
                // once more with the network when a place of the note isn't on the map yet
                if (r.getOrNull()?.all { it.drive != null } == true) break
            }
        }.start()
    }

    /** The days to choose from: the stop's own on a trip, else this weekend's and the next one's, and today. */
    private fun days(b: HikeBase): List<LocalDate> {
        val today = LocalDate.now()
        if (b.from != null && b.to != null) {
            val f = maxOf(b.from, today)
            return generateSequence(f) { it.plusDays(1) }.takeWhile { !it.isAfter(b.to) }.take(8).toList().ifEmpty { listOf(today) }
        }
        return (0..1).flatMap { w -> Hikes.weekend(today, w).let { listOf(it.first, it.second) } }.filter { !it.isBefore(today) } + listOf(today).filter { it.dayOfWeek.value < 6 }
    }

    private fun loadDetail() {
        val i = item ?: return; val at = i.start ?: return
        val k = "${i.hike.id}|$date"
        if (asked == k && around != null) return
        asked = k
        val d = date; val z = base?.zone ?: java.time.ZoneId.systemDefault()
        Thread {
            for (net in listOf(false, true)) {
                if (net && Net.offline) break
                val s = runCatching { HikeFinder.around(applicationContext, i.hike, at, d, net, z) }
                val f = runCatching { HikeFinder.pair(applicationContext, at, net) }
                val g = if (ground == null && !i.approx && s.getOrNull() != null) runCatching { HikeFinder.ground(applicationContext, i.hike, at) }.onFailure { DebugLog.error("hike: map not drawn", it) }.getOrNull() else null
                val own = g?.own
                val e = (s.exceptionOrNull() ?: f.exceptionOrNull())?.let { DebugLog.error("hike: map data not read", it); ErrText.plain(it) }
                runOnUiThread { if (!isDestroyed && item === i && asked == k) { s.getOrNull()?.let { around = it }; f.getOrNull()?.let { funs = it }; detailError = e; if (g != null) ground = g; draw(); if (own != null && way == null) choose(own) } }
                if (s.getOrNull() != null && f.getOrNull() != null) break
            }
        }.start()
    }

    private fun plan(i: Hikes.Item, b: HikeBase): Hikes.Plan? {
        val d = i.drive ?: return null
        return Hikes.Plan(i.hike.id, i.hike.name, date, start, backBy, HikeStore.extra(this), stop, stopMin, d.minutes, d.meters, i.hike.timeMin ?: 90, i.hike.lengthM ?: 0.0, i.start.takeIf { !i.approx }, b.word, d.about)
    }

    private fun detail() {
        val i = item ?: return; val b = base ?: return; val h = i.hike
        ui.header(col, h.name, listOfNotNull(h.rating?.let { "★ $it" } ?: "No rating", h.reviews?.let { "${Hikes.fmt(it)} reviews" }, h.type).joinToString(" · "), onBack = { close() })
        // the note's newest lines about it, also for a hike saved before they were there
        val info = HikeStore.note(this).hikes.firstOrNull { it.id == h.id }?.info ?: h.info ?: HikeInfo.NONE
        photoStrip(h)
        whyCard(i, info)
        thereCard(i, b, info)
        routeCard(i, info)
        foodCard(i)
        day(i, b)
        shade(i)
        pairs(i)
        HikeDone.card(this, col, h) { draw() }
        i.start?.takeIf { !i.approx }?.let { at ->
            ui.text(col, "Where people hike: Strava heatmap ›", 13f, GymColors.LINK, top = 10).setOnClickListener {
                runCatching { startActivity(WidgetRenderer.browserIntent(this, RGeo.heatmapUrl(at.lat, at.lon, 14, "Hike"))) }.onFailure { ui.toast("No browser found") }
            }
        }
        credit(h.rating != null)
    }

    /** Free photos taken near the start; a tap opens one large. */
    private fun photoStrip(h: Hike) {
        if (photos.isEmpty()) return
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((n, p) in photos.withIndex()) r.addView(RoutePhotoUi.photo(ui, p.second, HikeInfoUi.near(p.first), p.first.caption) { startActivity(RoutePhotoActivity.intent(this, photos.map { it.first }, n)) },
            LinearLayout.LayoutParams(ui.dp(168), ui.dp(116)).apply { if (n > 0) marginStart = ui.dp(8) })
        ui.addView(col, android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(r) }, top = 10)
        ui.text(col, "Free photos taken near the start (Wikimedia Commons)." + if (h.link?.contains("alltrails", true) == true) " More on AllTrails." else "", 12f, GymColors.FAINT, top = 4).setPadding(0, 0, 0, ui.dp(8))
    }

    /** Why it's worth it, in lines you can send to others. */
    private fun whyCard(i: Hikes.Item, info: HikeInfo) {
        val h = i.hike; val c = ui.card(col)
        ui.text(c, "Why it's worth it", Ui.LEAD, bold = true)
        info.why.forEach { ui.text(c, "•  $it", 14f, top = 4) }
        h.rating?.let { r -> ui.text(c, "•  ★ $r" + (h.reviews?.let { " from ${Hikes.fmt(it)} reviews" } ?: ""), 14f, top = 4) }
        if (h.features.isNotEmpty()) ui.text(c, h.features.joinToString(" · "), 13f, GymColors.LINK, top = 6)
        EatsUi.line(ui, c, EatFinder.forHike(this, i, HikeStore.note(this).places))
        ui.smallButtons(c, listOf(Triple("Share with others", false, { HikeInfoUi.share(this, h, info, i.start.takeIf { h.start != null }, photos.firstOrNull()) })))
        ui.text(c, "Sends these lines, where it starts and a photo. Never where you stay.", 12f, GymColors.FAINT, top = 4)
    }

    /** The drive, whether the start was checked, where to meet, parking, hours and the latest start. */
    private fun thereCard(i: Hikes.Item, b: HikeBase, info: HikeInfo) {
        val h = i.hike; val c = ui.card(col)
        ui.text(c, "Getting there", Ui.LEAD, bold = true)
        h.closed?.let { ui.text(c, "⚠ $it. Check before you go.", 13f, if (h.fullyClosed) GymColors.BAD else GymColors.WARN, top = 4) }
        when {
            i.start == null -> ui.text(c, "Its start isn't on the map yet, so no drive time. Google Maps finds it by name.", 14f, GymColors.DIM, top = 4)
            i.approx -> ui.text(c, "⚠ The exact start isn't known: measured to about there. Look it up before you drive.", 13.5f, GymColors.WARN, top = 4)
            info.checked != null && h.start != null -> ui.text(c, "✓ Start checked: ${info.checked}", 14f, GymColors.GOOD, bold = true, top = 4)
            h.start != null -> ui.text(c, "⚠ Start from your note, not confirmed. Compare it with AllTrails before you drive.", 13.5f, GymColors.WARN, top = 4)
            else -> ui.text(c, "⚠ Best guess: the start was found by name. Compare it with AllTrails before you drive.", 13.5f, GymColors.WARN, top = 4)
        }
        i.drive?.let { HikeInfoUi.fact(ui, c, "Drive", "${Hikes.driveText(it)} from ${b.word}") }
        info.meet?.let { HikeInfoUi.fact(ui, c, "Meet at", it) }
        if (info.parking.isNotEmpty()) HikeInfoUi.fact(ui, c, "Parking", info.parking.joinToString("\n") { if (info.parking.size > 1) "• $it" else it })
        info.hours?.let { HikeInfoUi.fact(ui, c, "Open", it) }
        i.start?.let { at ->
            val sunset = runCatching { HikeFinder.sunset(date, at, b.zone) }.getOrNull()
            HikeInfo.latest(sunset, info.hours, (h.timeMin ?: 90) + HikeStore.extra(this))?.let { (t, why) ->
                HikeInfoUi.fact(ui, c, "Latest start", "${RGeo.hhmm(t)} $why", if (start > t) GymColors.WARN else GymColors.TEXT)
            }
            HikeInfo.open(info.hours)?.first?.let { if (start < it) ui.text(c, "It opens at ${RGeo.hhmm(it)}, after your start (${RGeo.hhmm(start)}).", 13f, GymColors.WARN, top = 4) }
        }
        ui.smallButtons(c, listOfNotNull(Triple("Drive to the start", true, { HikeUi.open(this, Hikes.mapsUrl(i.start.takeIf { !i.approx }, HikeUi.mapsName(h), null, null)) }),
            HikeStore.isSaved(this, h).let { s -> Triple(if (s) "Saved ✓" else "Save", false, { HikeStore.setSaved(this, h.copy(start = i.start ?: h.start), !s); draw() }) },
            h.link?.let { l -> Triple(if (l.contains("alltrails", true)) "AllTrails" else "Link", false, { runCatching { startActivity(WidgetRenderer.browserIntent(this, l)) }.onFailure { ui.toast("No browser found") } }) }))
    }

    /** What it is like, and a map of the start: a tap shows the way to that spot with its climb, to scrub. */
    private fun routeCard(i: Hikes.Item, info: HikeInfo) {
        val h = i.hike; val c = ui.card(col)
        ui.text(c, "The route", Ui.LEAD, bold = true)
        Hikes.facts(h).takeIf { it.isNotEmpty() }?.let { ui.text(c, it, 13.5f, top = 4) }
        info.about?.let { ui.text(c, it, 14f, top = 6) }
        info.careful.forEach { ui.text(c, "⚠ $it", 13.5f, GymColors.WARN, top = 4) }
        val g = ground
        when {
            i.start == null || i.approx -> ui.text(c, "No map: its exact start isn't known.", 13f, GymColors.DIM, top = 6)
            g == null -> ui.text(c, detailError?.let { "Couldn't read the map: $it" } ?: if (Net.offline && around == null) "No connection, and this map isn't on this phone yet." else "Reading the map…", 13f, GymColors.DIM, top = 6)
            else -> HikeInfoUi.map(this, ui, c, g, way, wayModel, wayAt, h, onAt = { wayAt = it }) { choose(it) }
        }
    }

    // ================================================================ food

    private fun asStop(n: Eats.Near) = n.eat.at?.let { Hikes.Fun(n.eat.name, "Food", it, n.drive?.meters ?: 0.0) }

    /** Near the end of the hike: a tap puts a place in your day, holding opens it. */
    private fun foodCard(i: Hikes.Item) {
        val c = ui.card(col)
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        r.addView(TextView(this).apply { text = "Food after the hike"; textSize = Ui.LEAD; setTextColor(GymColors.TEXT); typeface = android.graphics.Typeface.create("sans-serif-medium", 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        r.addView(TextView(this).apply { text = "See all ›"; textSize = Ui.BODY_S; setTextColor(GymColors.LINK); setPadding(ui.dp(12), ui.dp(6), 0, ui.dp(6)); setOnClickListener { foodHike = i; foodAt = null; tabKind = foodKind; tab = Tab.FOOD; close() } })
        c.addView(r)
        val f = FlowRow(this, ui.dp(6)); for (k in Eats.Kind.entries) f.addView(ui.chip(k.label, k == foodKind) { foodKind = k; loadFoods(); draw() })
        ui.addView(c, f, top = 6)
        val l = foods
        when {
            i.start == null || i.approx -> { ui.text(c, "Its exact start isn't on the map, so only the place from your note can show.", 13f, GymColors.DIM, top = 6); l.orEmpty().forEach { n -> EatsUi.row(ui, c, n, null, 0) { EatsUi.sheet(this, n, null) } } }
            l == null -> ui.text(c, foodsError?.let { "Couldn't read the map: $it" } ?: if (Net.offline) "No connection, and these places aren't on this phone yet." else "Reading the map…", 13f, GymColors.DIM, top = 6)
            l.isEmpty() -> ui.text(c, "No ${foodKind.label.lowercase().replace("indian", "Indian").let { if (foodKind == Eats.Kind.ANY) "" else "$it " }}places on the map within ${RouteProfile.miKm(foodKind.radiusM.toDouble())}. Try another kind.", 13f, GymColors.DIM, top = 6)
            else -> {
                for (n in l.take(4)) {
                    val s = asStop(n); val on = s != null && stop?.name == s.name
                    EatsUi.row(ui, c, n, if (on) "in your day ✓" else if (s != null) "add ›" else "open ›", if (on) GymColors.GOOD else GymColors.LINK) {
                        if (s == null) EatsUi.sheet(this, n, null) else { if (on) stop = null else { stop = s; stopMin = 60 }; draw() }
                    }.setOnLongClickListener { EatsUi.sheet(this, n, null); true }
                }
                ui.text(c, "Tap to add it to your day (one stop per day). Hold for its phone, hours and reviews. Places without ★ are from OpenStreetMap.", 12f, GymColors.FAINT, top = 6)
            }
        }
    }

    /** Food (the tab): near you, in a trip town, at a hike or anywhere; the note's picks with ratings, then more from the map. */
    private fun food() {
        val now = HikeFinder.baseOn(this, LocalDate.now()); val home = HikeFinder.home(this)
        val h = foodHike
        val b = if (h != null) null else foodAt ?: now
        ui.text(col, "Where", 12.5f, GymColors.DIM, top = 10)
        val towns = (listOfNotNull(now) + HikeFinder.stops(this) + listOfNotNull(home)).distinctBy { it.name }
        flow(listOf(ui.chip("Near me ◎", b?.name == "Where you are") { live() }) +
            towns.map { t -> ui.chip((if (t.home) "Home" else t.name) + if (t.name == now?.name && !t.home) " · now" else "", b?.name == t.name) { foodAt = t; foodHike = null; allPicks = false; draw() } } +
            listOfNotNull(b?.takeIf { x -> x.name != "Where you are" && towns.none { it.name == x.name } }?.let { x -> ui.chip(x.name, true) {} }) +
            ui.chip(h?.hike?.name ?: "A hike…", h != null) { pickHike() } + ui.chip("Other place…", false) { otherPlace() })
        flow(Eats.Kind.entries.map { k -> ui.chip(k.label, k == tabKind) { tabKind = k; draw() } })
        val sort = HikeStore.foodSort(this)
        ui.text(col, "Sort: ${sort.label} ▾", 14f, GymColors.LINK, bold = true, top = 10).setOnClickListener {
            val all = Eats.Sort.entries
            AlertDialog.Builder(this).setTitle("Sort by").setSingleChoiceItems(all.map { it.label }.toTypedArray(), all.indexOf(sort)) { d, n -> HikeStore.setFoodSort(this, all[n]); d.dismiss(); draw() }.show()
        }
        val at = h?.start ?: b?.at
        if (at == null) { ui.text(ui.card(col), if (h != null) "This hike's start isn't on the map yet. Choose another place." else "Choose a place above.", 14f, GymColors.DIM); usual(); return }
        val places = HikeStore.note(this).places.filter { !it.gym }
        val from = if (h != null) Eats.forTown(places, h.hike.base, false) else if (b?.name == "Where you are" || b?.exact == false && towns.none { it.name == b.name }) places else Eats.forTown(places, b!!.name, false)
        val key = "${tabKind.name}|${RGeo.fmt3(at.lat)}|${RGeo.fmt3(at.lon)}"
        val far = from === places || h != null
        val picks = Eats.sort((listOfNotNull(h?.let { EatFinder.forHike(this, it, places) }) + EatFinder.placed(this, from.filter { tabKind.ok(it) }, at, false)).distinctBy { it.eat.name + it.eat.area }
            .filter { !far || (it.drive?.minutes ?: if (h != null) 0 else 99) <= 45 }, sort)
        val add: (Eats.Near) -> (() -> Unit)? = { n -> val s = asStop(n); if (h == null || s == null) null else ({ open(h, base ?: now ?: home!!); stop = s; stopMin = 60; draw(); ui.toast("${s.name} is in your day") }) }
        val c = ui.card(col)
        ui.text(c, "Picked for you", Ui.LEAD, bold = true)
        ui.text(c, "From your Hikes note, with ratings", 12.5f, GymColors.FAINT)
        if (picks.isEmpty()) ui.text(c, "None listed here for ${tabKind.label}. Ask Claude to look some up for this place.", 13f, GymColors.DIM, top = 6)
        for (n in if (allPicks) picks else picks.take(3)) EatsUi.row(ui, c, n, null, 0) { EatsUi.sheet(this, n, add(n)) }
        if (picks.size > 3) ui.text(c, if (allPicks) "Fewer ›" else "All ${picks.size} ›", 14f, GymColors.LINK, top = 6).setOnClickListener { allPicks = !allPicks; draw() }
        val m = ui.card(col)
        ui.text(m, "More on the map", Ui.LEAD, bold = true)
        ui.text(m, "From OpenStreetMap, no ratings · within ${RouteProfile.miKm(tabKind.radiusM.toDouble())}", 12.5f, GymColors.FAINT)
        val more = onMap[key]?.filter { x -> picks.none { Eats.same(it.eat, x.eat) } }?.sortedBy { it.drive?.meters ?: 1e9 }
        when {
            more == null && mapError[key] != null -> { ui.text(m, "Couldn't read the map: ${mapError[key]}", 13f, GymColors.WARN, top = 6); ui.button(m, "Try again") { mapError.remove(key); draw() } }
            more == null -> ui.text(m, if (Net.offline) "No connection, and this place isn't on this phone yet." else "Reading the map…", 13f, GymColors.DIM, top = 6)
            more.isEmpty() -> ui.text(m, "Nothing more here.", 13f, GymColors.DIM, top = 6)
            else -> for (n in more.take(15)) EatsUi.row(ui, m, n, "Maps ›", GymColors.LINK) { EatsUi.sheet(this, n, add(n)) }
        }
        ui.text(col, "Tap a place to " + (if (h != null) "call, drive there or add it to your day" else "call or drive there") + ". Check opening hours in Google Maps. Drive times are about, without traffic. Places: © OpenStreetMap contributors.", 12f, GymColors.FAINT, top = 8)
        usual()
        if (mapError[key] == null && (onMap[key] == null || picks.any { it.drive == null }) && RouteStore.due("foodtab|$key", if (onMap[key] == null) 3_000L else 60_000L)) loadMap(key, at, from.filter { tabKind.ok(it) })
    }

    private fun loadMap(key: String, at: LL, own: List<Eat>) {
        val k = tabKind; val app = applicationContext
        Thread {
            var err: String? = null; var got: List<Eats.Near>? = null
            for (net in listOf(false, true)) {
                if (net && Net.offline) break
                got = runCatching { EatFinder.onMap(app, at, k, net) }.onFailure { DebugLog.error("food: map not read", it); err = ErrText.plain(it) }.getOrNull()
                if (got != null) break
            }
            fun tell() = runOnUiThread { if (!isDestroyed && item == null && tab == Tab.FOOD) draw() }
            runOnUiThread { if (got != null) onMap[key] = got else err?.let { mapError[key] = it } }
            tell()
            if (!Net.offline && runCatching { EatFinder.placed(app, own, at, false).any { it.drive == null } && EatFinder.placed(app, own, at, true).any { it.drive != null } }.getOrDefault(false)) tell()
        }.start()
    }

    /** "Your usual food: Indian first · change ›". */
    private fun usual() {
        val k = HikeStore.food(this)
        ui.text(col, "Your usual food: ${k.label} first · change ›", 14f, GymColors.LINK, top = 10).setOnClickListener {
            val all = Eats.Kind.entries
            AlertDialog.Builder(this).setTitle("Your usual food").setSingleChoiceItems(all.map { it.label }.toTypedArray(), all.indexOf(k)) { d, n -> HikeStore.setFood(this, all[n]); tabKind = all[n]; d.dismiss(); draw() }.show()
        }
        ui.text(col, "Set once: every hike's food starts with it.", 12f, GymColors.FAINT, top = 2)
    }

    /** Food at a hike: your saved ones and the ones listed for this weekend and your trip, when their start is known. */
    private fun pickHike() {
        val b = weekendBase()
        val l = (HikeStore.saved(this) + HikeStore.note(this).hikes).distinctBy { it.id }.mapNotNull { h ->
            val at = HikeFinder.locate(this, h, null, false) ?: return@mapNotNull null
            Hikes.Item(h, at.first, b?.let { Hikes.about(it.at, at.first) }, true, at.second)
        }.filter { !it.approx }.sortedBy { it.drive?.meters ?: 1e9 }
        if (l.isEmpty()) { ui.toast("No hike with a known start yet"); return }
        AlertDialog.Builder(this).setTitle("Food near which hike?").setItems(l.map { it.hike.name + (it.hike.where ?: it.hike.base).let { w -> if (w == Hikes.HOME) "" else " · $w" } }.toTypedArray()) { _, n ->
            foodHike = l[n]; foodAt = null; base = b; allPicks = false; draw()
        }.show()
    }

    private fun setRow(box: LinearLayout, t: String, v: String, tap: () -> Unit) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setOnClickListener { tap() } }
        ui.row(r, t, "$v ›", GymColors.LINK)
        box.addView(r)
    }

    private fun day(i: Hikes.Item, b: HikeBase) {
        val c = ui.card(col)
        ui.text(c, "Your day", Ui.LEAD, bold = true)
        val l = days(b).let { if (date in it) it else (it + date).sorted() }
        val f = FlowRow(this, ui.dp(6)); for (d in l) f.addView(ui.chip(Gym.dayLabel(d), d == date) { date = d; around = null; draw(); loadDetail() })
        ui.addView(c, f, top = 6)
        val w = HikeFinder.day(this, date, i.start ?: b.at, HikeUi.hours(this, b), b.zone)
        ui.text(c, listOfNotNull(Hikes.dayText(w).replaceFirstChar { it.uppercase() }, w.runName?.let { "run planned: $it" }).joinToString(" · "), 12.5f, GymColors.DIM, top = 6)
        setRow(c, "Start hike", RGeo.hhmm(start)) { TimePickerDialog(this, { _, h, m -> start = h * 60 + m; draw() }, start / 60, start % 60, true).show() }
        setRow(c, "Back by", backBy?.let { RGeo.hhmm(it) } ?: "not set") {
            val v = backBy ?: (14 * 60)
            TimePickerDialog(this, { _, h, m -> backBy = h * 60 + m; draw() }, v / 60, v % 60, true).apply {
                if (backBy != null) setButton(TimePickerDialog.BUTTON_NEUTRAL, "Clear") { _, _ -> backBy = null; draw() }
            }.show()
        }
        setRow(c, "Extra time with kids", Hikes.dur(HikeStore.extra(this)).let { if (HikeStore.extra(this) == 0) "none" else it }) {
            val o = listOf(0, 15, 30, 45, 60, 90)
            AlertDialog.Builder(this).setTitle("Extra time with kids").setSingleChoiceItems(o.map { if (it == 0) "None" else Hikes.dur(it) }.toTypedArray(), o.indexOf(HikeStore.extra(this))) { d, n -> HikeStore.setExtra(this, o[n]); d.dismiss(); draw() }.show()
        }
        stop?.let { s ->
            setRow(c, "Then ${s.name}", Hikes.dur(stopMin)) {
                val o = listOf(20, 30, 45, 60, 90, 120)
                AlertDialog.Builder(this).setTitle("Time at ${s.name}").setSingleChoiceItems(o.map { Hikes.dur(it) }.toTypedArray(), o.indexOf(stopMin)) { d, n -> stopMin = o[n]; d.dismiss(); draw() }
                    .setNeutralButton("Leave it out") { _, _ -> stop = null; draw() }.show()
            }
        }
        val p = plan(i, b)
        if (p == null) { ui.text(c, "Leaving and return times need the drive time.", 12.5f, GymColors.DIM, top = 6); return }
        val d = Hikes.day(p)
        for ((n, s) in d.steps.withIndex()) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(if (n == 0) 12 else 5), 0, 0) }
            r.addView(TextView(this).apply { text = RGeo.hhmm(s.at); textSize = Ui.BODY; setTextColor(GymColors.GOOD); minWidth = ui.dp(56) })
            r.addView(TextView(this).apply { text = s.text; textSize = Ui.BODY; setTextColor(if (s.main) GymColors.TEXT else GymColors.DIM) }, LinearLayout.LayoutParams(0, -2, 1f))
            c.addView(r)
        }
        if (i.hike.timeMin == null) ui.text(c, "The hike's own time isn't known: 1h30 is used.", 12.5f, GymColors.WARN, top = 4)
        d.spare?.let { s ->
            ui.text(c, if (s >= 0) "${Hikes.dur(s)} to spare before ${RGeo.hhmm(p.backBy!!)}" else "${Hikes.dur(-s)} late for ${RGeo.hhmm(p.backBy!!)}: start by ${RGeo.hhmm(d.latestStart!!)}", 14f, if (s >= 0) GymColors.GOOD else GymColors.BAD, bold = true, top = 8)
        }
        w.sunset?.let { if (d.hikeEnd > it - 20) ui.text(c, "The hike ends ${if (d.hikeEnd > it) "after" else "close to"} sunset (${RGeo.hhmm(it)}). Start earlier or take a light.", 13f, GymColors.WARN, top = 4) }
        ui.text(c, "Total: " + listOfNotNull(i.hike.lengthM?.let { "hike ${RouteProfile.miKm(it)}" }, "drive ${if (p.about) "about " else ""}${RouteProfile.miKm(d.driveM)}").joinToString(" · "), 14f, bold = true, top = 6)
        val exact = b.at.takeIf { b.exact }
        ui.smallButtons(c, listOfNotNull(Triple("Save this plan", true, { HikeStore.savePlan(this, p); ui.toast("Saved. It's under Saved, and on Today that day when hikes show there."); draw() }),
            if (stop != null || exact != null) Triple("Whole day in Maps", false, { HikeUi.open(this, Hikes.mapsUrl(i.start.takeIf { !i.approx }, HikeUi.mapsName(i.hike), stop?.at, exact)) }) else null))
        ui.smallButtons(c, listOf(Triple("Add to plan", false, { addToPlan(p) })))
        ui.text(c, "Add to plan puts a Hike in intervals.icu. It asks first, and you can undo it.", 12f, GymColors.FAINT, top = 4)
    }

    private fun shade(i: Hikes.Item) {
        val c = ui.card(col)
        ui.text(c, "Shade through the day", Ui.LEAD, bold = true)
        val a = around
        when {
            i.start == null || i.approx -> ui.text(c, if (i.hike.shade) "Listed as shaded or in the forest. By the hour isn't known: its exact start isn't on the map." else "Not known: its exact start isn't on the map.", 13f, GymColors.DIM, top = 4)
            a == null -> ui.text(c, detailError ?: "Reading the map…", 13f, GymColors.DIM, top = 4)
            a.byHour.isEmpty() -> ui.text(c, "No trees are mapped near the start, so shade isn't known." + if (i.hike.shade) " It is listed as shaded or in the forest." else "", 13f, GymColors.DIM, top = 4)
            else -> {
                val from = start / 60
                ui.addView(c, ShadeBarsView(this, a.byHour, emptyMap(), from, (start + (i.hike.timeMin ?: 90) - 1).coerceAtLeast(start) / 60), top = 6)
                a.byHour[from]?.let { ui.text(c, "${Math.round(it * 100)}% shaded at ${RGeo.hhmm(from * 60)}. The box is your hike.", 13f, top = 2) }
                ui.text(c, if (a.named) "This trail near its start, from trees and buildings on the map." else "All trails near the start, from trees and buildings on the map. Hills aren't counted.", 12f, GymColors.FAINT, top = 2)
            }
        }
        if (a != null && (a.toilets || a.water)) ui.text(c, listOfNotNull("Toilets".takeIf { a.toilets }, (if (a.toilets) "water" else "Water").takeIf { a.water }).joinToString(" and ") + " near the start.", 13f, top = 6)
    }

    private fun pairs(i: Hikes.Item) {
        val c = ui.card(col)
        ui.text(c, "Fun for kids nearby", Ui.LEAD, bold = true)
        val f = funs
        when {
            i.start == null -> ui.text(c, "Its start isn't on the map yet.", 13f, GymColors.DIM, top = 4)
            f == null -> ui.text(c, detailError ?: "Reading the map…", 13f, GymColors.DIM, top = 4)
            f.isEmpty() -> ui.text(c, "Nothing on the map within 5 mi (8 km).", 13f, GymColors.DIM, top = 4)
            else -> {
                for (x in f) {
                    val on = stop?.name == x.name
                    val r = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setOnClickListener { stop = if (on) null else x; draw() } }
                    ui.row(r, x.name, if (on) "in your day ✓" else "add ›", if (on) GymColors.GOOD else GymColors.LINK, "${x.kind} · ${RouteProfile.miKm(x.meters)} in a straight line")
                    r.setOnLongClickListener { HikeUi.open(this, "https://www.google.com/maps/search/?api=1&query=" + android.net.Uri.encode("${x.name} ${RGeo.fmt3(x.at.lat)},${RGeo.fmt3(x.at.lon)}")); true }
                    c.addView(r)
                }
                ui.text(c, "Tap to add it to your day. Hold to open it in Google Maps: check the opening hours there.", 12f, GymColors.FAINT, top = 6)
            }
        }
    }

    /** The only write: one Hike on your calendar, after a yes, with undo. */
    private fun addToPlan(p: Hikes.Plan) {
        AlertDialog.Builder(this).setTitle("Add to your plan?").setMessage("${p.name} on ${Gym.dayLabel(p.date)} at ${RGeo.hhmm(p.start)}, ${Hikes.dur(p.hikeMin)}, as a Hike in intervals.icu.")
            .setNegativeButton("Cancel", null).setPositiveButton("Add") { _, _ ->
                val creds = Prefs.credentials(this) ?: run { ui.toast("Connect intervals.icu first"); return@setPositiveButton }
                val app = applicationContext
                Thread {
                    runCatching {
                        PreviewAsk.check(app)
                        IcuWriteLock.hold {
                            val id = IcuApi(creds).createWalkEvent(p.date.toString(), p.start, p.name, p.hikeMin, SwapFlow.walkDoc(p.hikeMin, true, "Added by Training Today from Hikes"), "Hike")
                            FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), p.date.toString(), FixLog.Why.PLAN_CHANGE, FixLog.Kind.EVENT_CREATED, id.toString(), "Hike added: ${p.name}", null, JSONObject().put("name", p.name)).also { FixLog.add(app, it) }
                        }
                    }.onSuccess { rec -> runOnUiThread { SessionFlow.done(this, "${p.name} is on ${Gym.dayLabel(p.date)}.", { FixLog.undo(app, rec); "Undone: the hike is off your plan." }) { if (!isDestroyed) draw() } } }
                        .onFailure { e -> runOnUiThread { SessionFlow.fail(this, e) } }
                }.start()
            }.show()
    }
}
