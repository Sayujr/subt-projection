package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Calendar: a small intervals.icu inside the app. Weeks newest first (scroll down for older, endless), each with intervals.icu's own week numbers,
 * then its days: wellness on the left, workouts as tiles (two side by side, a third as a thin strip). Planned tiles show the step shape; tap one
 * for its steps and Move / Copy / To library / Remove / ↗ (long-press: Move). Done runs show the graph (curves or dots); tap one for the workout page.
 * Writes only on your tap, each with Undo.
 */
class CalendarActivity : Activity() {
    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, CalendarActivity::class.java).apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        private const val CHUNK = 4
        /** Weeks of plan shown after this one. */
        const val AHEAD = 4

        /** The newest week to load: [AHEAD] weeks after this one, or the week after a date you jumped to. Pure. */
        fun newestWeek(today: LocalDate, jump: LocalDate?): LocalDate =
            if (jump == null) CalData.monday(today).plusWeeks(AHEAD.toLong()) else CalData.monday(jump).plusWeeks(1)

        /** Weeks in the first load: up to the newest, and [CHUNK] - 1 older than the one you look at. Pure. */
        fun firstCount(jump: LocalDate?): Int = CHUNK + (if (jump == null) AHEAD else 1)
        private val details = ConcurrentHashMap<String, WorkoutDetail.Detail>()
        private val failed = ConcurrentHashMap.newKeySet<String>()
        /** Forgets a run's drawn steps (a step was marked or laps joined on the workout page), so the calendar reads it again. */
        fun forget(id: String) { details.remove(id); failed.remove(id) }
    }

    private enum class Mode { CARDS, LIST }

    private lateinit var col: LinearLayout
    private lateinit var sv: ScrollView
    private lateinit var ui: GymUi
    private val weeks = ArrayList<CalData.Week>()
    private var oldest: LocalDate? = null
    /** A date you jumped to (null: today); [goTo]: the week to scroll to once it is drawn. */
    private var jump: LocalDate? = null
    private var goTo: LocalDate? = CalData.monday(LocalDate.now())
    private val weekViews = ArrayList<Pair<LocalDate, View>>()
    private lateinit var top: LinearLayout
    private var monthView: TextView? = null
    @Volatile private var loading = false
    private var error: String? = null
    private val sp by lazy { getSharedPreferences("calendar", MODE_PRIVATE) }
    private var mode: Mode
        get() = if (sp.getString("mode", "CARDS") == "LIST") Mode.LIST else Mode.CARDS
        set(v) { sp.edit().putString("mode", v.name).apply() }
    private var dots: Boolean
        get() = sp.getBoolean("dots", false)
        set(v) { sp.edit().putBoolean("dots", v).apply() }
    private var fit: Boolean
        get() = sp.getBoolean("fit", false)
        set(v) { sp.edit().putBoolean("fit", v).apply() }
    private val ftp get() = Prefs.cpOverride(this) ?: Prefs.snapshot(this)?.runFtp
    private val lt1 get() = Prefs.lt1(this).toDouble()
    private var queued = false
    private lateinit var root: android.widget.FrameLayout
    private lateinit var handle: View
    private lateinit var panel: CalLibraryPanel
    private var panelPx = 0
    private val openDays = HashSet<LocalDate>()
    private val panelOpen get() = panelPx > 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(24)) }
        sv.addView(col)
        // the month and the buttons stay on top while the weeks scroll
        top = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(8)) }
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(top); page.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // calendar on the left, the library panel on the right (a thin strip until you tap it or start a drag), an Undo bar at the bottom
        panel = CalLibraryPanel(this, ui, { ftp }, { v, drag -> startDrag(v, drag) }) { ok, work, after -> act(ok, work, after) }
        handle = View(this).apply {
            background = GradientDrawable().apply { setColor(0xFF1B202B.toInt()) }
            contentDescription = "Library"
        }
        val split = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        split.addView(page, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        split.addView(handle, LinearLayout.LayoutParams(ui.dp(16), ViewGroup.LayoutParams.MATCH_PARENT))
        split.addView(panel.view, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))
        root = android.widget.FrameLayout(this).apply { fitsSystemWindows = true; setBackgroundColor(0xFF0E1118.toInt()) }
        root.addView(split)
        setContentView(root)
        wireHandle()
        sv.setOnScrollChangeListener { _, _, y, _, _ ->
            val child = sv.getChildAt(0) ?: return@setOnScrollChangeListener
            monthView?.text = monthText()
            if (!loading && y + sv.height >= child.height - ui.dp(900)) loadMore()
        }
        render()
        loadMore()
    }

    // ---------------------------------------------------------------- loading

    private fun loadMore(reload: Boolean = false) {
        val creds = Prefs.credentials(this) ?: run { error = "Connect intervals.icu first"; render(); return }
        if (loading) return
        loading = true
        val first = reload || oldest == null
        val at = jump
        val newest = if (first) newestWeek(LocalDate.now(), at) else oldest!!.minusWeeks(1)
        val count = if (first) maxOf(firstCount(at), if (reload && goTo == null) weeks.size else 0) else CHUNK
        val mondays = (0 until count).map { newest.minusWeeks(it.toLong()) }
        val from = mondays.last(); val to = newest.plusDays(6)
        Thread {
            val r = runCatching {
                val api = IcuApi(creds)
                val ev = api.fetchEventsRaw(from, to)
                val today = LocalDate.now()
                val acts = if (from.isAfter(today)) emptyList() else api.fetchActivitiesRaw(from, minOf(to, today))
                val well = if (from.isAfter(today)) emptyList() else runCatching { api.fetchWellnessRange(from, minOf(to, today)) }.getOrDefault(emptyList())
                val sum = if (from.isAfter(today)) emptyList() else runCatching { api.fetchSummaryWeeks(from, minOf(to, today)) }.getOrDefault(emptyList())
                val filled = if (acts.isEmpty()) acts else runCatching { api.fillHidden(ev, acts, from, minOf(to, today), GymStore.hevyCached(applicationContext)) }.getOrDefault(acts)
                // the planned runs' targets in watts / bpm, read apart so the events themselves stay as they are
                val targets = if (to.isBefore(today)) emptyMap() else runCatching { api.fetchEventsRaw(maxOf(from, today), to, resolve = true) }.getOrDefault(emptyList())
                    .filter { it.optString("type").contains("Run", true) }.mapNotNull { o -> ExpDist.encode(ExpDist.targets(o.optJSONObject("workout_doc")))?.let { o.optLong("id") to it } }.toMap()
                CalData.withTargets(CalData.build(mondays, ev, filled, well, sum), targets)
            }
            runOnUiThread {
                loading = false
                // jumped somewhere else meanwhile: that date is loaded instead
                if (at != jump) { if (!isFinishing) loadMore(reload = true); return@runOnUiThread }
                r.onSuccess { w -> if (reload) weeks.clear(); weeks += w; oldest = from; error = null }
                    .onFailure { error = ErrText.shown("CalendarActivity", it) }
                if (!isFinishing) render()
            }
        }.start()
    }

    private fun reload() { loadMore(reload = true) }

    /** Shows the week of [d] (null: this week): scrolls there when it is loaded, else loads the weeks around it. */
    private fun goTo(d: LocalDate?) {
        val m = CalData.monday(d ?: LocalDate.now())
        goTo = m
        if (weeks.any { it.monday == m }) { render(); return }
        jump = d; weeks.clear(); oldest = null; render()
        if (!loading) loadMore(reload = true)
    }

    /** The week at the top of the screen. */
    private fun weekOnTop(): LocalDate? = weekViews.lastOrNull { it.second.top <= sv.scrollY + ui.dp(40) }?.first ?: weekViews.firstOrNull()?.first

    private fun monthText(): String {
        val d = (weekOnTop() ?: goTo ?: CalData.monday(jump ?: LocalDate.now())).plusDays(3)
        return d.month.getDisplayName(TextStyle.FULL, Locale.US) + " ${d.year} ▾"
    }

    private fun pickDate() {
        val d = weekOnTop() ?: jump ?: LocalDate.now()
        android.app.DatePickerDialog(this, { _, y, m, day -> goTo(LocalDate.of(y, m + 1, day)) }, d.year, d.monthValue - 1, d.dayOfMonth).show()
    }

    private fun drawTop(chips: List<TextView>) {
        top.removeAllViews()
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        r.addView(tv("‹", 28f, GymColors.TEXT).apply { setPadding(ui.dp(4), 0, ui.dp(14), 0); setOnClickListener { finish() } })
        val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; contentDescription = "Go to a date"; setOnClickListener { pickDate() } }
        t.addView(tv("Calendar · newest first", 12f, GymColors.DIM))
        monthView = tv(monthText(), 20f, GymColors.TEXT, bold = true).also { t.addView(it) }
        r.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(ui.chip("Today", false) { goTo(null) })
        top.addView(r)
        ui.chipRow(top, chips)
    }

    /** Fetches done runs' streams one at a time (cached on the phone), then redraws once. */
    private fun fetchDetails(ids: List<String>) {
        val want = ids.filter { !details.containsKey(it) && it !in failed }
        if (want.isEmpty() || queued) return
        queued = true
        val creds = Prefs.credentials(this) ?: return
        val app = applicationContext
        val cp = ftp
        Thread {
            for (id in want) {
                runCatching {
                    val raw = WorkoutDetail.cached(app, id) ?: IcuApi(creds).fetchWorkoutRaw(id).also { WorkoutDetail.save(app, id, it) }
                    details[id] = WorkoutDetail.fromRaw(raw, cp, overrides = StepMarks.forRaw(app, raw))
                }.onFailure { failed += id }
            }
            runOnUiThread { queued = false; if (!isFinishing) render() }
        }.start()
    }

    // ---------------------------------------------------------------- page

    private fun render() {
        val y = sv.scrollY
        col.removeAllViews()
        weekViews.clear()
        val chips = mutableListOf(
            ui.chip("Cards", mode == Mode.CARDS) { mode = Mode.CARDS; render() },
            ui.chip("List", mode == Mode.LIST) { mode = Mode.LIST; render() },
        )
        if (mode == Mode.CARDS) {
            chips += ui.chip(if (dots) "Dots" else "Curves", true) { dots = !dots; render() }
            if (!dots) chips += ui.chip("Fit bars", fit) { fit = !fit; render() }
        }
        chips += ui.chip("◨ Library", panelOpen) { setPanel(if (panelOpen) 0 else defaultPanel()) }
        chips += ui.chip("↗", false) { openIcu(null) }
        drawTop(chips)
        error?.let { ui.text(col, "Couldn't load: $it", 13f, GymColors.WARN, top = 6) }
        val ids = ArrayList<String>()
        for (w in weeks) {
            val at = col.childCount
            weekCard(w)
            col.getChildAt(at)?.let { weekViews += w.monday to it }
            for (d in w.days) if (mode == Mode.CARDS) dayCards(d, ids) else dayList(d)
        }
        ui.text(col, if (loading) "Loading…" else "Scroll for older weeks", 13f, GymColors.FAINT, top = 10).apply { gravity = Gravity.CENTER }
            .setOnClickListener { loadMore() }
        val to = goTo?.takeIf { g -> weekViews.any { it.first == g } }
        if (to != null) goTo = null
        sv.post {
            sv.scrollTo(0, to?.let { g -> weekViews.firstOrNull { it.first == g }?.second?.let { it.top - ui.dp(4) } } ?: y)
            monthView?.text = monthText()
        }
        if (mode == Mode.CARDS) fetchDetails(ids)
    }

    private fun tv(t: CharSequence, sp: Float, color: Int, bold: Boolean = false, lines: Int = 1) = TextView(this).apply {
        text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color); maxLines = lines; ellipsize = android.text.TextUtils.TruncateAt.END
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private fun dayName(d: LocalDate) = d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)
    private fun miles(m: Double) = Fmt.mi(m / 1609.344)

    // ---------------------------------------------------------------- week card

    private val zoneColors = intArrayOf(0xFF8A94A6.toInt(), 0xFF4EA1FF.toInt(), 0xFF3DD68C.toInt(), 0xFFFFC53D.toInt(), 0xFFF5A04A.toInt(), 0xFFFF7A7A.toInt(), 0xFFB07CFF.toInt(), 0xFF2FB5A5.toInt())

    /** "6.8 mi (10.9 km)" on a done run, "~6.4 mi (10.3 km)" on a planned run's tile; null without an estimate. */
    private fun distance(it: CalData.Item): String? = it.distanceM?.takeIf { m -> m > 0 && it.done }?.let { m -> Fmt.dist(m) } ?: estimate(it)?.let { e -> ExpDist.both(e.metres) }
    private fun estimate(it: CalData.Item): ExpDist.Result? = if (it.done || !it.isRun) null else RunStore.expected(this, it.toWorkout())

    /** What is still to run this week, when at least one run's distance is an estimate. */
    private fun toRun(w: CalData.Week): String? {
        val runs = w.days.flatMap { d -> d.items.filter { it.isRun && !it.done && !it.date.isBefore(LocalDate.now()) } }
        val est = runs.map { it.distanceM?.takeIf { m -> m > 0 } to estimate(it) }
        if (est.none { it.first == null && it.second != null }) return null
        return ExpDist.total(est.sumOf { it.first ?: it.second?.metres ?: 0.0 })
    }

    private fun weekCard(w: CalData.Week) {
        val c = ui.card(col)
        val s = w.sum
        val sunday = w.monday.plusDays(6)
        ui.label(c, "Week of ${dayName(w.monday)} ${w.monday.dayOfMonth} ${w.monday.month.getDisplayName(TextStyle.SHORT, Locale.US)}",
            "intervals.icu's own week numbers (athlete-summary): time, load, ramp, distance, Fitness / Fatigue / Form and time in zones. Planned: the load of sessions still planned this week.")
        val parts = mutableListOf<String>()
        s?.timeSec?.let { parts += Fmt.durSec(it) }
        s?.load?.let { parts += "Load $it" + if (w.plannedLoad > 0) " · +${w.plannedLoad} planned" else "" } ?: run { if (w.plannedLoad > 0) parts += "Planned load ${w.plannedLoad}" }
        s?.ramp?.let { parts += "Ramp " + (if (it >= 0) "+" else "−") + String.format(Locale.US, "%.1f", kotlin.math.abs(it)) }
        if (parts.isNotEmpty()) ui.text(c, parts.joinToString(" · "), 15f, GymColors.TEXT, bold = true, top = 4)
        val l2 = mutableListOf<String>()
        s?.distanceM?.takeIf { it > 0 }?.let { l2 += Fmt.dist(it) }
        if (s?.fitness != null && s.fatigue != null && s.formPts != null)
            l2 += "Fitness ${s.fitness.roundToInt()} · Fatigue ${s.fatigue.roundToInt()} · Form ${FormCalc.fmt(FormCalc.shown(s.fitness, s.fatigue, s.formPts))}"
        if (l2.isNotEmpty()) ui.text(c, l2.joinToString(" · "), 13f, GymColors.DIM, top = 2)
        toRun(w)?.let { ui.text(c, it, 13f, GymColors.DIM, top = 2) }
        val z = s?.zones.orEmpty()
        if (z.sum() > 0) {
            val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            z.forEachIndexed { i, v -> if (v > 0) bar.addView(View(this).apply { setBackgroundColor(zoneColors[i % zoneColors.size]) }, LinearLayout.LayoutParams(0, ui.dp(8), v.toFloat())) }
            c.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(8)).apply { topMargin = ui.dp(8) })
            bar.setOnClickListener {
                val names = listOf("Z1", "Z2", "Z3", "Z4", "Z5", "Z6", "Z7", "SS")
                AlertDialog.Builder(this).setTitle("Time in zones").setMessage(z.withIndex().filter { it.value > 0 }
                    .joinToString("\n") { iv -> "${names.getOrElse(iv.index) { n -> "Z${n + 1}" }}  ${Fmt.durSec(iv.value)}" }).setPositiveButton("OK", null).show()
            }
        }
        val l3 = listOfNotNull(s?.calories?.takeIf { it > 0 }?.let { "${it.roundToInt()} kcal" }, s?.elevation?.takeIf { it > 0 }?.let { "↑ ${(it * 3.28084).roundToInt()} ft (${it.roundToInt()} m)" })
        if (l3.isNotEmpty()) ui.text(c, l3.joinToString(" · "), 12f, GymColors.FAINT, top = 6)
        if (s == null && w.days.none { it.items.isNotEmpty() }) ui.text(c, "Nothing this week", 12.5f, GymColors.FAINT, top = 2)
        if (LocalDate.now() in w.monday..sunday) c.background = (c.background?.mutate() as? GradientDrawable)?.apply { setStroke(ui.dp(1), GymColors.LINK) } ?: c.background
    }

    // ---------------------------------------------------------------- days

    private fun leftColumn(d: CalData.Day): LinearLayout {
        val today = d.date == LocalDate.now()
        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(2), ui.dp(6), 0) }
        l.addView(tv(dayName(d.date), 12f, if (today) GymColors.LINK else GymColors.DIM, bold = today))
        l.addView(tv("${d.date.dayOfMonth}", 17f, if (today) GymColors.LINK else GymColors.TEXT, bold = true))
        if (d.load > 0) l.addView(tv("L ${d.load}", 11f, GymColors.DIM))
        d.well?.sleepSec?.let { l.addView(tv("☾ ${it / 3600}h${String.format(Locale.US, "%02d", it % 3600 / 60)}", 11f, GymColors.FAINT)) }
        d.well?.rhr?.let { l.addView(tv("♥ $it", 11f, GymColors.FAINT)) }
        d.well?.steps?.let { l.addView(tv("👣 ${String.format(Locale.US, "%.1f", it / 1000.0)}k", 11f, GymColors.FAINT)) }
        if (d.notes.isNotEmpty()) l.addView(tv("📄", 15f, GymColors.WARN).apply { setOnClickListener { showNotes(d) } })
        l.setOnClickListener { showWellness(d) }
        return l
    }

    /** "+2 more · Gym 13m, Walk 9m ▾" (or just "Gym 20m · Walk 40m ▾" when nothing else shows that day). */
    private fun foldText(rest: List<CalData.Item>, any: Boolean): String {
        val what = rest.joinToString(if (any) ", " else " · ") { x -> CalData.kindWord(x) + (if (x.seconds > 0) " " + Fmt.durSec(x.seconds) else "") }
        return (if (any) "+${rest.size} more · " else "") + what + " ▾"
    }

    private fun foldLink(d: CalData.Day, text: String, sp: Float = 12.5f) = tv(text, sp, GymColors.LINK, bold = true).apply {
        setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(4))
        setOnClickListener { if (d.date in openDays) openDays -= d.date else openDays += d.date; render() }
    }

    private fun mp(top: Int = 0) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = top }

    /** Tiles in rows of two; a lone tile fills the row (no blank space). */
    private fun tileRows(parent: LinearLayout, items: List<CalData.Item>, ids: MutableList<String>) {
        for (pairItems in items.chunked(2)) {
            if (pairItems.size == 1) { parent.addView(tile(pairItems[0], ids), mp(if (parent.childCount > 0) ui.dp(6) else 0)); continue }
            val pair = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((i, it) in pairItems.withIndex())
                pair.addView(tile(it, ids), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i == 0) marginEnd = ui.dp(6) })
            parent.addView(pair, mp(if (parent.childCount > 0) ui.dp(6) else 0))
        }
    }

    private fun dayCards(d: CalData.Day, ids: MutableList<String>) {
        if (panelOpen) { compactDay(d); return }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(4), 0, ui.dp(4)) }
        row.addView(leftColumn(d), LinearLayout.LayoutParams(ui.dp(52), ViewGroup.LayoutParams.WRAP_CONTENT))
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // only the main run shows (a done one fills the row; planned, it sits beside the next planned item); walks, gym and the rest
        // fold into one line that opens them below as full tiles, draggable too
        val open = d.date in openDays
        val main = CalData.shown(d.items)
        val rest = d.items.filter { x -> main.none { it === x } }
        tileRows(right, main, ids)
        if (rest.isNotEmpty()) {
            if (open) {
                val more = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                tileRows(more, rest, ids)
                right.addView(more, mp(if (right.childCount > 0) ui.dp(6) else 0))
                right.addView(foldLink(d, "Show less ▴"))
            } else right.addView(foldLink(d, foldText(rest, main.isNotEmpty())))
        }
        if (d.items.isEmpty()) right.addView(View(this), LinearLayout.LayoutParams(1, ui.dp(24)))
        row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        dayDrop(row, d.date)
        col.addView(row)
        col.addView(View(this).apply { setBackgroundColor(0xFF232833.toInt()) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
    }

    /** With the library open: the day name on top, then short tiles (name, time · load, the step shape small on the right). */
    private fun compactDay(d: CalData.Day) {
        val today = d.date == LocalDate.now()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(8), 0, ui.dp(4)) }
        val h = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        h.addView(tv("${dayName(d.date)} ${d.date.dayOfMonth}" + (if (d.load > 0) " · L ${d.load}" else ""), 12.5f, if (today) GymColors.LINK else GymColors.DIM, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (d.notes.isNotEmpty()) h.addView(tv("📄", 13f, GymColors.WARN).apply { setPadding(ui.dp(4), 0, ui.dp(4), 0); setOnClickListener { showNotes(d) } })
        val open = d.date in openDays
        val main = CalData.shown(d.items)
        val rest = d.items.filter { x -> main.none { it === x } }
        if (rest.isNotEmpty()) h.addView(tv(if (open) "less ▴" else "+${rest.size} · " + rest.joinToString(", ") { CalData.kindWord(it) }, 11.5f, GymColors.LINK).apply {
            setPadding(ui.dp(4), ui.dp(2), 0, ui.dp(2))
            setOnClickListener { if (open) openDays -= d.date else openDays += d.date; render() }
        })
        h.setOnClickListener { showWellness(d) }
        box.addView(h)
        for (it in if (open) main + rest else main) box.addView(compactTile(it), mp(ui.dp(5)))
        dayDrop(box, d.date)
        col.addView(box)
    }

    private fun compactTile(it: CalData.Item): View {
        val t = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6))
            background = GradientDrawable().apply { cornerRadius = ui.dp(10).toFloat(); setColor(0xFF1E2330.toInt()); setStroke(ui.dp(1), if (it.done) GymColors.GOOD else 0xFF3A4150.toInt()) }
        }
        t.addView(tv((if (it.done) "✓ " else "") + it.name, 13f, GymColors.TEXT, bold = true, lines = 2))
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        val sub = listOfNotNull(Fmt.durSec(it.seconds).takeIf { _ -> it.seconds > 0 }, distance(it), it.load?.let { l -> "$l" })
        r.addView(tv(sub.joinToString(" · "), 11.5f, GymColors.DIM), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (!it.done) {
            val plan = runCatching { WorkoutDetail.flattenPlan(it.doc, ftp) }.getOrDefault(emptyList())
            if (plan.isNotEmpty()) r.addView(PlanShapeView(this, plan, ftp, scrub = false), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f))
        }
        t.addView(r, mp(ui.dp(2)))
        t.setOnClickListener { _ -> if (it.done) it.activityId?.let { a -> WorkoutActivity.open(this, a, it.name) } else plannedSheet(it) }
        t.setOnLongClickListener { v -> startDrag(v, CalDrag.FromCal(it)); true }
        return t
    }

    private fun box(planned: Boolean) = GradientDrawable().apply {
        cornerRadius = ui.dp(10).toFloat(); setColor(0xFF181C25.toInt())
        if (planned) setStroke(ui.dp(1), 0xFF3A4150.toInt())
    }

    private fun tile(it: CalData.Item, ids: MutableList<String>): View {
        val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = box(!it.done) }
        // two tiles share the width, so the distance gets its own line
        val head = tv(listOfNotNull(Fmt.durSec(it.seconds).takeIf { _ -> it.seconds > 0 }, distance(it))
            .joinToString("\n").ifEmpty { it.type }, 14f, if (it.done) GymColors.GOOD else GymColors.TEXT, bold = true).apply {
            gravity = Gravity.CENTER; setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4))
            if (it.done) background = GradientDrawable().apply { cornerRadii = FloatArray(8) { i -> if (i < 4) ui.dp(10).toFloat() else 0f }; setColor(0xFF11422A.toInt()) }
        }
        t.addView(head)
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(6), ui.dp(3), ui.dp(6), ui.dp(6)) }
        t.addView(inner)
        if (it.done) {
            val l1 = listOfNotNull(it.avgHr?.let { h -> "${h.roundToInt()} bpm" }, it.avgW?.let { w -> "${w.roundToInt()} W" },
                it.speed?.takeIf { v -> v > 0 && it.isRun }?.let { v -> pace(v) })
            if (l1.isNotEmpty()) inner.addView(tv(l1.joinToString(" · "), 11f, 0xFFFF7A8A.toInt()).apply { gravity = Gravity.CENTER })
            val comp = it.compliance
            val l2 = listOfNotNull(it.load?.let { l -> "Load $l" }, it.rpe?.let { r -> "RPE $r" }).joinToString(" · ")
            val compText = comp?.let { c -> " ✓ ${c.roundToInt()}%" } ?: ""
            inner.addView(TextView(this).apply {
                val sb = android.text.SpannableStringBuilder(l2 + compText)
                if (compText.isNotEmpty()) sb.setSpan(android.text.style.ForegroundColorSpan(when (CalData.complianceTone(comp)) { 1 -> GymColors.GOOD; 2 -> GymColors.WARN; else -> GymColors.BAD }),
                    l2.length, sb.length, 0)
                text = sb; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); setTextColor(GymColors.TEXT); gravity = Gravity.CENTER; maxLines = 1
            })
            val id = it.activityId
            if (it.isRun && id != null) {
                val det = details[id]
                if (det != null && det.watts.size > 3) inner.addView(DoneGraphView(this, det, lt1, fit, dots), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(4) })
                else if (id !in failed) { ids += id; inner.addView(tv("…", 11f, GymColors.FAINT).apply { gravity = Gravity.CENTER }) }
            }
            t.setOnClickListener { _ -> id?.let { a -> WorkoutActivity.open(this, a, it.name) } }
            t.setOnLongClickListener { v -> startDrag(v, CalDrag.FromCal(it)); true }   // done runs: only into the library
        } else {
            val plan = runCatching { WorkoutDetail.flattenPlan(it.doc, ftp) }.getOrDefault(emptyList())
            val tgt = plan.firstOrNull { p -> p.kind == WorkoutDetail.Kind.WORK && !p.hrTarget && p.loW != null }
            inner.addView(tv(listOfNotNull(tgt?.let { p -> val lo = p.loW!!; "${lo.roundToInt()}–${(p.hiW ?: lo).roundToInt()} W" }, it.load?.let { l -> "Plan $l" })
                .joinToString(" · "), 11f, GymColors.DIM).apply { gravity = Gravity.CENTER })
            inner.addView(PlanShapeView(this, plan, ftp, scrub = false), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(4) })
            t.setOnClickListener { _ -> plannedSheet(it) }
            t.setOnLongClickListener { v -> startDrag(v, CalDrag.FromCal(it)); true }
        }
        inner.addView(tv(it.name, 12f, GymColors.TEXT, lines = 2).apply { gravity = Gravity.CENTER; setPadding(0, ui.dp(3), 0, 0) })
        return t
    }

    private fun pace(mps: Double): String {
        val s = (1609.344 / mps).roundToInt()
        return "${s / 60}:${String.format(Locale.US, "%02d", s % 60)}/mi"
    }

    private fun strip(it: CalData.Item): View = tv("${if (it.done) "✓" else "○"}  ${Fmt.durSec(it.seconds)} · ${it.load?.let { l -> "Load $l · " } ?: ""}${it.name}", 12f,
        if (it.done) GymColors.TEXT else GymColors.DIM).apply {
        background = box(!it.done); setPadding(ui.dp(8), ui.dp(5), ui.dp(8), ui.dp(5))
        setOnClickListener { _ -> if (it.done) it.activityId?.let { a -> WorkoutActivity.open(this@CalendarActivity, a, it.name) } else plannedSheet(it) }
        setOnLongClickListener { v -> startDrag(v, CalDrag.FromCal(it)); true }
    }

    private fun dayList(d: CalData.Day) {
        if (d.items.isEmpty() && d.notes.isEmpty()) return
        val h = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(8), 0, ui.dp(2)) }
        h.addView(tv("${dayName(d.date)} ${d.date.dayOfMonth}", 13f, if (d.date == LocalDate.now()) GymColors.LINK else GymColors.DIM, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (d.load > 0) h.addView(tv("Load ${d.load}", 12f, GymColors.FAINT))
        if (d.notes.isNotEmpty()) h.addView(tv("  📄", 13f, GymColors.WARN).apply { setOnClickListener { showNotes(d) } })
        dayDrop(h, d.date)
        h.setOnClickListener { showWellness(d) }
        col.addView(h)
        for (it in d.items) col.addView(strip(it), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(3) })
    }

    // ---------------------------------------------------------------- pop-ups

    private fun showNotes(d: CalData.Day) {
        AlertDialog.Builder(this).setTitle("Notes · ${dayName(d.date)} ${d.date.dayOfMonth}")
            .setMessage(d.notes.joinToString("\n\n") { n -> n.name + if (n.text.isNotBlank()) "\n" + n.text else "" }).setPositiveButton("OK", null).show()
    }

    private fun showWellness(d: CalData.Day) {
        val w = d.well ?: run { Toast.makeText(this, "No wellness for this day in intervals.icu", Toast.LENGTH_SHORT).show(); return }
        val lines = listOfNotNull(
            w.ctl?.let { "Fitness ${it.roundToInt()}" }, w.atl?.let { "Fatigue ${it.roundToInt()}" },
            w.ramp?.let { "Ramp " + String.format(Locale.US, "%+.1f", it) }, w.hrv?.let { "HRV ${it.roundToInt()}" },
            w.rhr?.let { "Resting HR $it" }, w.sleepSec?.let { "Sleep ${Fmt.durSec(it)}" }, w.steps?.let { "Steps ${Steps.fmt(it)}" },
        )
        AlertDialog.Builder(this).setTitle("${dayName(d.date)} ${d.date.dayOfMonth} · intervals.icu").setMessage(lines.joinToString("\n")).setPositiveButton("OK", null).show()
    }

    private fun plannedSheet(it: CalData.Item) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0) }
        box.addView(tv("${dayName(it.date)} ${it.date.dayOfMonth} · ${Fmt.durSec(it.seconds)}" + (it.load?.let { l -> " · Plan $l" } ?: ""), 14f, GymColors.DIM))
        val plan = runCatching { WorkoutDetail.flattenPlan(it.doc, ftp) }.getOrDefault(emptyList())
        if (plan.isNotEmpty()) {
            box.addView(PlanShapeView(this, plan, ftp, scrub = false), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
            for (p in plan) {
                val tgt = when {
                    p.hrTarget && p.loW != null -> "${p.loW.roundToInt()}–${(p.hiW ?: p.loW).roundToInt()} bpm"
                    p.loW != null -> "${p.loW.roundToInt()}–${(p.hiW ?: p.loW).roundToInt()} W" + (if (p.hrLo != null && p.hrHi != null) " · ${p.hrLo.roundToInt()}–${p.hrHi.roundToInt()} bpm" else "")
                    else -> ""
                }
                box.addView(tv("${p.kind.label} · ${if (p.seconds > 0) Fmt.durSec(p.seconds) else Fmt.dist(p.distance)}${if (tgt.isNotEmpty()) " · $tgt" else ""}", 13f,
                    if (p.kind == WorkoutDetail.Kind.WORK) GymColors.TEXT else GymColors.DIM).apply { setPadding(0, ui.dp(3), 0, 0) })
            }
        }
        estimate(it)?.let { e -> runCatching { ExpDistUi.block(this, box, e) } }
        it.description?.takeIf { d -> d.isNotBlank() }?.let { d -> box.addView(tv(d, 12.5f, GymColors.FAINT, lines = 12).apply { setPadding(0, ui.dp(8), 0, 0) }) }
        val sc = ScrollView(this).apply { addView(box) }
        val dlg = AlertDialog.Builder(this).setTitle(it.name).setView(sc).setNegativeButton("Close", null).create()
        val acts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(10), 0, 0) }
        fun act(t: String, f: () -> Unit) = acts.addView(tv(t, 15f, GymColors.LINK, bold = true).apply { setPadding(0, ui.dp(8), 0, ui.dp(8)); setOnClickListener { dlg.dismiss(); f() } })
        // a gym session planned for today: log it here (the routine comes from its hevy-routine line, or its name)
        if (it.date == LocalDate.now() && (it.type.contains("Weight", true) || it.name.startsWith("Gym", true)))
            act("▶ Start here") { GymLogActivity.open(this, GymLogCalc.routineIdIn(it.description), it.eventId, false) }
        if (it.eventId != null && !it.date.isBefore(LocalDate.now()) && (it.type.contains("Weight", true) || it.name.startsWith("Gym", true)))
            act("Warm-up sets ›") { GymDetailActivity.open(this, it.date, it.eventId) }
        act("Move to another day ›") { MoveDay.open(this, it.toWorkout()) { reload() } }
        if (it.eventId != null) act("Edit ›") { WorkoutEditor.open(this, WorkoutEditor.Target.Planned(it), ftp, it.date.plusDays(1)) { reload() } }
        act("Copy to a day ›") { copyTo(it) }
        act("Save to library ›") { toLibrary(it) }
        act("Remove ›") { removeToTrash(it) }
        act("↗ Open in intervals.icu") { openIcu(it.date) }
        box.addView(acts)
        dlg.show()
    }

    private fun copyTo(it: CalData.Item) {
        val start = it.date.plusDays(1)
        DatePickerDialog(this, { _, y, m, dd ->
            val date = LocalDate.of(y, m + 1, dd)
            write("Copied to ${dayName(date)} ${date.dayOfMonth} · Undo in Changes") { Library.addToDay(this, it.name, it.type, it.description, it.seconds, date) }
        }, start.year, start.monthValue - 1, start.dayOfMonth).show()
    }

    private fun toLibrary(it: CalData.Item) {
        val creds = Prefs.credentials(this) ?: return
        Thread {
            val folders = runCatching { Library.cached(this)?.first?.takeIf { f -> f.isNotEmpty() } ?: Library.fetch(this, creds).first }.getOrDefault(emptyList())
            runOnUiThread {
                if (folders.isEmpty()) { Toast.makeText(this, "No library folders in intervals.icu yet", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                AlertDialog.Builder(this).setTitle("Save “${it.name}” to").setItems(folders.map { f -> f.name }.toTypedArray()) { _, i ->
                    write("Saved to ${folders[i].name} · Undo in Changes") { Library.create(this, folders[i].id, it.name, it.type, it.description ?: "") }
                }.setNegativeButton("Cancel", null).show()
            }
        }.start()
    }

    private fun write(ok: String, work: () -> Any) {
        Thread {
            val r = runCatching { PreviewAsk.check(this); work() }
            runOnUiThread {
                Toast.makeText(this, r.exceptionOrNull()?.let { e -> "Not written: ${ErrText.shown("CalendarActivity", e)}" } ?: ok, Toast.LENGTH_LONG).show()
                if (r.isSuccess) { Refresh.now(applicationContext, replace = false); reload() }
            }
        }.start()
    }

    // ---------------------------------------------------------------- library panel, drag and drop

    private fun defaultPanel(): Int {
        val w = resources.displayMetrics.widthPixels
        return sp.getInt("panel_px", (w * 0.4f).toInt()).coerceIn((w * 0.25f).toInt(), (w * 0.75f).toInt())
    }

    private fun setPanel(px: Int) {
        panelPx = px
        (panel.view.layoutParams as LinearLayout.LayoutParams).width = px
        panel.view.requestLayout()
        if (px > 0) sp.edit().putInt("panel_px", px).apply()
        render()
    }

    /** The strip between calendar and library: tap opens it to 40% (or closes it); drag it to resize. */
    private fun wireHandle() {
        val grip = object : android.graphics.drawable.Drawable() {
            val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.DIM }
            override fun draw(c: android.graphics.Canvas) {
                val b = bounds; val cx = b.exactCenterX(); val cy = b.exactCenterY()
                c.drawRoundRect(cx - ui.dp(2), cy - ui.dp(36), cx + ui.dp(2), cy + ui.dp(36), ui.dp(2).toFloat(), ui.dp(2).toFloat(), p)
            }
            override fun setAlpha(alpha: Int) {}
            override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
            @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
        }
        handle.background = android.graphics.drawable.LayerDrawable(arrayOf(GradientDrawable().apply { setColor(0xFF1B202B.toInt()) }, grip))
        var downX = 0f; var moved = false; var startPx = 0
        handle.setOnTouchListener { v, e ->
            val w = resources.displayMetrics.widthPixels
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downX = e.rawX; moved = false; startPx = panelPx; v.parent?.requestDisallowInterceptTouchEvent(true) }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (kotlin.math.abs(e.rawX - downX) > ui.dp(6)) moved = true
                    if (moved) {
                        val px = (startPx + (downX - e.rawX)).toInt().coerceIn(0, (w * 0.75f).toInt())
                        panelPx = px; (panel.view.layoutParams as LinearLayout.LayoutParams).width = px; panel.view.requestLayout()
                    }
                }
                android.view.MotionEvent.ACTION_UP -> {
                    if (!moved) setPanel(if (panelOpen) 0 else defaultPanel())
                    else setPanel(if (panelPx < w * 0.15f) 0 else panelPx)
                }
            }
            true
        }
    }

    /** Long-press drag of a tile or a library workout; the library opens first so its folders can take the drop. */
    private fun startDrag(v: View, drag: CalDrag) {
        if (!panelOpen) {
            panelPx = defaultPanel(); (panel.view.layoutParams as LinearLayout.LayoutParams).width = panelPx; panel.view.requestLayout()
        }
        v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        v.startDragAndDrop(ClipData.newPlainText("workout", drag.name), CalDrag.Pill(v, drag.name, ui.d), drag, 0)
    }

    private fun dropBox() = GradientDrawable().apply { cornerRadius = ui.dp(10).toFloat(); setColor(0xFF1E3428.toInt()); setStroke(ui.dp(2), GymColors.GOOD) }

    /** A day takes library workouts (added) and planned tiles from another day (Move or Copy). */
    private fun dayDrop(v: View, date: LocalDate) {
        val before = v.background
        v.setOnDragListener { view, e ->
            val drag = e.localState as? CalDrag
            when (e.action) {
                DragEvent.ACTION_DRAG_STARTED -> drag is CalDrag.FromLib || drag is CalDrag.FromHevy || (drag is CalDrag.FromCal && !drag.item.done && drag.item.date != date)
                DragEvent.ACTION_DRAG_ENTERED -> { view.background = dropBox(); true }
                DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> { view.background = before; true }
                DragEvent.ACTION_DRAG_LOCATION -> {
                    // near the top or bottom: scroll so you can reach other weeks
                    val inView = view.top + e.y - sv.scrollY; val edge = 80 * ui.d
                    if (inView < edge) sv.scrollBy(0, -(14 * ui.d).toInt()) else if (inView > sv.height - edge) sv.scrollBy(0, (14 * ui.d).toInt())
                    true
                }
                DragEvent.ACTION_DROP -> {
                    view.background = before
                    when (drag) {
                        is CalDrag.FromLib -> act("Added ${drag.item.name} on ${dayName(date)} ${date.dayOfMonth}", { Library.addToDay(this, drag.item, date) }) { }
                        is CalDrag.FromCal -> moveOrCopy(drag.item, date)
                        is CalDrag.FromHevy -> {
                            // a Hevy routine: a planned WeightTraining workout "Gym · <routine>" with the estimated load, Undo removes it
                            val r = drag.routine
                            val est = panel.hevy?.estimateFor(r)
                            val app = applicationContext
                            act("Planned Gym · ${r.title} on ${dayName(date)} ${date.dayOfMonth}", {
                                HevyLib.planOnDay(app, r, date, est ?: HevyLib.estimate(app, HevyLib.cached(app), r, GymStore.items(app)))
                            }) { }
                        }
                        else -> return@setOnDragListener false
                    }
                    true
                }
                else -> true
            }
        }
    }

    /** Dropped on another day: a bar from the bottom asks Move, Copy or Cancel. */
    private fun moveOrCopy(it: CalData.Item, to: LocalDate) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(18)) }
        box.addView(tv("${it.name} · ${dayName(it.date)} ${it.date.dayOfMonth} → ${dayName(to)} ${to.dayOfMonth}", 15f, GymColors.TEXT, bold = true, lines = 2))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(14), 0, 0) }
        box.addView(row)
        lateinit var dlg: AlertDialog
        fun btn(t: String, bg: Int, f: () -> Unit) = row.addView(tv(t, 16f, GymColors.TEXT, bold = true).apply {
            gravity = Gravity.CENTER; setPadding(0, ui.dp(14), 0, ui.dp(14))
            background = GradientDrawable().apply { cornerRadius = ui.dp(12).toFloat(); setColor(bg) }
            setOnClickListener { dlg.dismiss(); f() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = ui.dp(8) })
        btn("Move", 0xFF283C5A.toInt()) {
            val id = it.eventId ?: return@btn
            val creds = Prefs.credentials(this) ?: return@btn
            act("Moved ${it.name} to ${dayName(to)} ${to.dayOfMonth}", {
                IcuWriteLock.hold {
                    val time = it.startLocal?.takeIf { s -> s.length > 11 && s[10] == 'T' }?.substring(11) ?: "00:00:00"
                    FixWrite.event(applicationContext, GymIcu(creds), id, it.date.toString(), FixLog.Why.MOVED, "${it.name} → ${Gym.dayLabel(to)}",
                        org.json.JSONObject().put("start_date_local", "${to}T$time"))
                }
                FixLog.all(applicationContext).lastOrNull { r -> r.why == FixLog.Why.MOVED && r.target == id.toString() && !r.undone }
            }) { }
        }
        btn("Copy", 0xFF1E3428.toInt()) {
            act("Copied ${it.name} to ${dayName(to)} ${to.dayOfMonth}", { Library.addToDay(this, it.name, it.type, it.description, it.seconds, to) }) { }
        }
        btn("Cancel", 0xFF2A2F3B.toInt()) { }
        dlg = CalSheet.show(this, ui, box)
    }

    /** Remove: a copy goes into the library's Trash first (nothing is lost), then it comes off the calendar. Undo puts it back. */
    private fun removeToTrash(it: CalData.Item) {
        val id = it.eventId ?: return
        AlertDialog.Builder(this).setTitle("Remove “${it.name}”?")
            .setMessage("It comes off ${dayName(it.date)} ${it.date.dayOfMonth} in intervals.icu. A copy goes into your library's Trash folder first. You can undo it.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Remove") { _, _ ->
                val ctx = applicationContext
                Thread {
                    var rid: String? = null
                    val r = runCatching {
                        PreviewAsk.check(ctx)
                        runCatching { Library.trashCopy(ctx, it.name, it.type.ifBlank { "Run" }, it.description ?: "") }
                        rid = DayRemove.remove(ctx, id).id
                    }
                    runOnUiThread {
                        r.onFailure { e -> Toast.makeText(this, "Not removed: ${ErrText.shown("CalendarActivity", e)}", Toast.LENGTH_LONG).show() }
                        r.onSuccess { _ ->
                            Refresh.now(ctx, replace = false); reload(); panel.reload()
                            undoBar("Removed ${it.name} · copy in Trash") { DayRemove.restore(ctx, rid) }
                        }
                    }
                }.start()
            }.show()
    }

    /** Runs an intervals.icu write off the main thread, then the Undo bar (or why it failed). */
    private fun act(ok: String, work: () -> FixLog.Rec?, after: (FixLog.Rec?) -> Unit) {
        val ctx = applicationContext
        Thread {
            val r = runCatching { PreviewAsk.check(ctx); work() }
            runOnUiThread {
                r.onFailure { e -> Toast.makeText(this, "Not written: ${ErrText.shown("CalendarActivity", e)}", Toast.LENGTH_LONG).show() }
                r.onSuccess { rec ->
                    Refresh.now(ctx, replace = false); reload(); after(rec)
                    undoBar(ok, if (rec == null) null else { -> IcuWriteLock.hold { FixLog.undo(ctx, rec) }; "Put back" })
                }
            }
        }.start()
    }

    private var undoView: View? = null

    /** A bar at the bottom for a few seconds: what happened, and Undo. */
    private fun undoBar(text: String, undo: (() -> String)?) {
        undoView?.let { root.removeView(it) }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(16), ui.dp(12), ui.dp(12), ui.dp(12))
            background = GradientDrawable().apply { cornerRadius = ui.dp(12).toFloat(); setColor(0xF2262C3A.toInt()); setStroke(ui.dp(1), 0xFF464E60.toInt()) }
        }
        bar.addView(tv(text, 13.5f, GymColors.TEXT, lines = 2), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (undo != null) bar.addView(tv("UNDO", 14f, GymColors.LINK, bold = true).apply {
            setPadding(ui.dp(14), ui.dp(6), ui.dp(6), ui.dp(6))
            setOnClickListener {
                root.removeView(bar); undoView = null
                val ctx = applicationContext
                Thread {
                    val m = runCatching { undo() }.fold({ it }, { e -> "Undo failed: ${ErrText.shown("CalendarActivity", e)}" })
                    runOnUiThread { Toast.makeText(this@CalendarActivity, m.toString(), Toast.LENGTH_LONG).show(); Refresh.now(ctx, replace = false); reload(); panel.reload() }
                }.start()
            }
        })
        root.addView(bar, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            setMargins(ui.dp(10), 0, ui.dp(10), ui.dp(14))
        })
        undoView = bar
        bar.postDelayed({ if (undoView === bar) { root.removeView(bar); undoView = null } }, 8000)
    }

    private fun openIcu(date: LocalDate?) {
        val url = "https://intervals.icu/calendar" + (date?.let { "/$it" } ?: "")
        runCatching { startActivity(WidgetRenderer.browserIntent(this, url)) }
            .onFailure { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
    }
}
