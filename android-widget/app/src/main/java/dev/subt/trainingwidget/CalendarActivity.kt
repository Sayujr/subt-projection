package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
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
        private val details = ConcurrentHashMap<String, WorkoutDetail.Detail>()
        private val failed = ConcurrentHashMap.newKeySet<String>()
    }

    private enum class Mode { CARDS, LIST }

    private lateinit var col: LinearLayout
    private lateinit var sv: ScrollView
    private lateinit var ui: GymUi
    private val weeks = ArrayList<CalData.Week>()
    private var oldest: LocalDate? = null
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(10), ui.dp(12), ui.dp(10), ui.dp(24)) }
        sv.addView(col); setContentView(sv)
        sv.setOnScrollChangeListener { _, _, y, _, _ ->
            val child = sv.getChildAt(0) ?: return@setOnScrollChangeListener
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
        val newest = if (reload || oldest == null) CalData.monday(LocalDate.now()).plusWeeks(1) else oldest!!.minusWeeks(1)
        val count = if (reload) maxOf(CHUNK, weeks.size) else CHUNK
        val mondays = (0 until count).map { newest.minusWeeks(it.toLong()) }
        val from = mondays.last(); val to = newest.plusDays(6)
        Thread {
            val r = runCatching {
                val api = IcuApi(creds)
                val ev = api.fetchEventsRaw(from, to)
                val today = LocalDate.now()
                val acts = if (from.isAfter(today)) emptyList() else api.fetchActivitiesRaw(from, minOf(to, today))
                val well = runCatching { api.fetchWellnessRange(from, minOf(to, today)) }.getOrDefault(emptyList())
                val sum = runCatching { api.fetchSummaryWeeks(from, minOf(to, today)) }.getOrDefault(emptyList())
                CalData.build(mondays, ev, acts, well, sum)
            }
            runOnUiThread {
                loading = false
                r.onSuccess { w -> if (reload) weeks.clear(); weeks += w; oldest = from; error = null }
                    .onFailure { error = it.message ?: it.javaClass.simpleName }
                if (!isFinishing) render()
            }
        }.start()
    }

    private fun reload() { loadMore(reload = true) }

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
        ui.header(col, "Calendar", "intervals.icu · newest first")
        val chips = mutableListOf(
            ui.chip("Cards", mode == Mode.CARDS) { mode = Mode.CARDS; render() },
            ui.chip("List", mode == Mode.LIST) { mode = Mode.LIST; render() },
        )
        if (mode == Mode.CARDS) {
            chips += ui.chip(if (dots) "Dots" else "Curves", true) { dots = !dots; render() }
            if (!dots) chips += ui.chip("Fit bars", fit) { fit = !fit; render() }
        }
        chips += ui.chip("Library ◧", false) { LibraryPane.open(this, ftp) { reload() } }
        chips += ui.chip("↗", false) { openIcu(null) }
        ui.chipRow(col, chips)
        error?.let { ui.text(col, "Couldn't load: $it", 13f, GymColors.WARN, top = 6) }
        val ids = ArrayList<String>()
        for (w in weeks) {
            weekCard(w)
            for (d in w.days) if (mode == Mode.CARDS) dayCards(d, ids) else dayList(d)
        }
        ui.text(col, if (loading) "Loading…" else "Scroll for older weeks", 13f, GymColors.FAINT, top = 10).apply { gravity = Gravity.CENTER }
            .setOnClickListener { loadMore() }
        sv.post { sv.scrollTo(0, y) }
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
        if (d.notes.isNotEmpty()) l.addView(tv("✎", 15f, GymColors.WARN).apply { setOnClickListener { showNotes(d) } })
        l.setOnClickListener { showWellness(d) }
        return l
    }

    private fun dayCards(d: CalData.Day, ids: MutableList<String>) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(4), 0, ui.dp(4)) }
        row.addView(leftColumn(d), LinearLayout.LayoutParams(ui.dp(52), ViewGroup.LayoutParams.WRAP_CONTENT))
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val main = d.items.take(2)
        if (main.isNotEmpty()) {
            val pair = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((i, it) in main.withIndex()) {
                pair.addView(tile(it, ids), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i == 0 && main.size > 1) marginEnd = ui.dp(6) })
            }
            if (main.size == 1) pair.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            right.addView(pair)
        }
        for (it in d.items.drop(2)) right.addView(strip(it), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(4) })
        if (d.items.isEmpty()) right.addView(View(this), LinearLayout.LayoutParams(1, ui.dp(24)))
        row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(row)
        col.addView(View(this).apply { setBackgroundColor(0xFF232833.toInt()) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
    }

    private fun box(planned: Boolean) = GradientDrawable().apply {
        cornerRadius = ui.dp(10).toFloat(); setColor(0xFF181C25.toInt())
        if (planned) setStroke(ui.dp(1), 0xFF3A4150.toInt())
    }

    private fun tile(it: CalData.Item, ids: MutableList<String>): View {
        val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = box(!it.done) }
        val head = tv(listOfNotNull(Fmt.durSec(it.seconds).takeIf { _ -> it.seconds > 0 }, it.distanceM?.takeIf { m -> m > 0 && it.done }?.let { m -> "${miles(m)} mi" })
            .joinToString(" · ").ifEmpty { it.type }, 14f, if (it.done) GymColors.GOOD else GymColors.TEXT, bold = true).apply {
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
        } else {
            val plan = runCatching { WorkoutDetail.flattenPlan(it.doc, ftp) }.getOrDefault(emptyList())
            val tgt = plan.firstOrNull { p -> p.kind == WorkoutDetail.Kind.WORK && !p.hrTarget && p.loW != null }
            inner.addView(tv(listOfNotNull(tgt?.let { p -> val lo = p.loW!!; "${lo.roundToInt()}–${(p.hiW ?: lo).roundToInt()} W" }, it.load?.let { l -> "Plan $l" })
                .joinToString(" · "), 11f, GymColors.DIM).apply { gravity = Gravity.CENTER })
            inner.addView(PlanShapeView(this, plan, ftp), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(4) })
            t.setOnClickListener { _ -> plannedSheet(it) }
            t.setOnLongClickListener { _ -> MoveDay.open(this, it.toWorkout()) { reload() }; true }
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
        if (!it.done) setOnLongClickListener { _ -> MoveDay.open(this@CalendarActivity, it.toWorkout()) { reload() }; true }
    }

    private fun dayList(d: CalData.Day) {
        if (d.items.isEmpty() && d.notes.isEmpty()) return
        val h = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(8), 0, ui.dp(2)) }
        h.addView(tv("${dayName(d.date)} ${d.date.dayOfMonth}", 13f, if (d.date == LocalDate.now()) GymColors.LINK else GymColors.DIM, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (d.load > 0) h.addView(tv("Load ${d.load}", 12f, GymColors.FAINT))
        if (d.notes.isNotEmpty()) h.addView(tv("  ✎", 13f, GymColors.WARN).apply { setOnClickListener { showNotes(d) } })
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
            box.addView(PlanShapeView(this, plan, ftp), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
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
        it.description?.takeIf { d -> d.isNotBlank() }?.let { d -> box.addView(tv(d, 12.5f, GymColors.FAINT, lines = 12).apply { setPadding(0, ui.dp(8), 0, 0) }) }
        val sc = ScrollView(this).apply { addView(box) }
        val dlg = AlertDialog.Builder(this).setTitle(it.name).setView(sc).setNegativeButton("Close", null).create()
        val acts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(10), 0, 0) }
        fun act(t: String, f: () -> Unit) = acts.addView(tv(t, 15f, GymColors.LINK, bold = true).apply { setPadding(0, ui.dp(8), 0, ui.dp(8)); setOnClickListener { dlg.dismiss(); f() } })
        act("Move to another day ›") { MoveDay.open(this, it.toWorkout()) { reload() } }
        if (it.eventId != null) act("Edit ›") { WorkoutEditor.open(this, WorkoutEditor.Target.Planned(it), ftp, it.date.plusDays(1)) { reload() } }
        act("Copy to a day ›") { copyTo(it) }
        act("Save to library ›") { toLibrary(it) }
        act("Remove ›") { DayRemove.ask(this, it.toWorkout()) { reload() } }
        act("↗ Open in intervals.icu") { openIcu(it.date) }
        box.addView(acts)
        dlg.show()
    }

    private fun copyTo(it: CalData.Item) {
        if (PreviewStore.active(this)) { Toast.makeText(this, PreviewStore.NOTHING_SAVED, Toast.LENGTH_SHORT).show(); return }
        val start = it.date.plusDays(1)
        DatePickerDialog(this, { _, y, m, dd ->
            val date = LocalDate.of(y, m + 1, dd)
            write("Copied to ${dayName(date)} ${date.dayOfMonth} · Undo in Changes") { Library.addToDay(this, it.name, it.type, it.description, it.seconds, date) }
        }, start.year, start.monthValue - 1, start.dayOfMonth).show()
    }

    private fun toLibrary(it: CalData.Item) {
        if (PreviewStore.active(this)) { Toast.makeText(this, PreviewStore.NOTHING_SAVED, Toast.LENGTH_SHORT).show(); return }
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
            val r = runCatching { work() }
            runOnUiThread {
                Toast.makeText(this, r.exceptionOrNull()?.let { e -> "Not written: ${e.message ?: e.javaClass.simpleName}" } ?: ok, Toast.LENGTH_LONG).show()
                if (r.isSuccess) { Refresh.now(applicationContext, replace = false); reload() }
            }
        }.start()
    }

    private fun openIcu(date: LocalDate?) {
        val url = "https://intervals.icu/calendar" + (date?.let { "/$it" } ?: "")
        runCatching { startActivity(WidgetRenderer.browserIntent(this, url)) }
            .onFailure { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
    }
}
