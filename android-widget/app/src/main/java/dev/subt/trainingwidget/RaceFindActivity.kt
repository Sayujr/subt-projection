package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Find a race near a ZIP code: distance, area, months, price and day, with how each fits your plan. Reads RunSignup; adding asks first. */
class RaceFindActivity : Activity() {
    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, RaceFindActivity::class.java))
        private val MONTH = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH)
        private val FULL = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)
        /** The last answer, so coming back from a race's details keeps the list. */
        internal var last: Pair<String, List<RaceFind.Found>>? = null
        private val TEST = Regex("""\bTT\b|time trial""", RegexOption.IGNORE_CASE)

        fun fit(ctx: Context, f: RaceFind.Found, today: LocalDate): RaceFind.Fit = RaceFind.fit(f.date, f.metres,
            XFactorCard.aims(Prefs.snapshot(ctx)?.races.orEmpty().filter { r -> !(r.date == f.date.toString() && r.name.trim().equals(f.race.trim(), true)) }),
            PlannerStore.data(ctx)?.events.orEmpty().filter { !it.race && TEST.containsMatchIn(it.name) }, today)
        fun onCalendar(ctx: Context, f: RaceFind.Found) = Prefs.snapshot(ctx)?.races.orEmpty().any { it.date == f.date.toString() && it.name.trim().equals(f.race.trim(), true) }
    }

    private lateinit var ui: GymUi
    private lateinit var col: LinearLayout
    private var dist = 2; private var zip = ""; private var radius = 50
    private val months = sortedSetOf<YearMonth>()
    private var climbUnder = 0
    private var under = 0; private var day: DayOfWeek? = null; private var sort = RaceFind.Sort.FIT
    private var busy = false
    private var status: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        zip = PlannerStore.text(this, "findZip").orEmpty()
        months += YearMonth.now().plusMonths(3); months += YearMonth.now().plusMonths(4)
        savedInstanceState?.getStringArrayList("f")?.let { f -> runCatching {
            dist = f[0].toInt(); zip = f[1]; radius = f[2].toInt(); under = f[3].toInt(); day = f[4].takeIf { it.isNotEmpty() }?.let { DayOfWeek.valueOf(it) }; sort = RaceFind.Sort.valueOf(f[5])
            climbUnder = savedInstanceState.getInt("climb"); months.clear(); f.drop(6).forEach { months += YearMonth.parse(it) }
        } }
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col); setContentView(sv)
        render()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out); out.putInt("climb", climbUnder)
        out.putStringArrayList("f", arrayListOf("$dist", zip, "$radius", "$under", day?.name.orEmpty(), sort.name).apply { addAll(months.map { it.toString() }) })
    }

    private fun key() = "$dist|${zip.trim()}|$radius|${months.joinToString(",")}"
    private fun small(c: LinearLayout, t: String) = ui.text(c, t, 13f, GymColors.DIM, top = 10)

    private fun render() {
        col.removeAllViews()
        val today = LocalDate.now()
        ui.header(col, "Find a race", "Races on RunSignup, US only")
        val c = ui.card(col)
        ui.label(c, "Search", "RunSignup lists many US road races, not all of them: some big ones sign up elsewhere. Add those with \"Add a race I know\". Only the ZIP code, distance and dates are sent. Virtual races are left out.")
        small(c, "Distance")
        ui.chipRow(c, RaceFind.DISTS.mapIndexed { i, d -> ui.chip(d.label, i == dist) { dist = i; render() } })
        small(c, "Near ZIP code")
        c.addView(EditText(this).apply {
            setText(zip); hint = "ZIP code"; setTextColor(GymColors.TEXT); setHintTextColor(GymColors.FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); setSingleLine(); inputType = InputType.TYPE_CLASS_NUMBER
            setBackgroundResource(R.drawable.input_bg); setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(e: android.text.Editable?) { zip = e?.toString().orEmpty() }
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            })
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(6) })
        Rep.chips(ui, c, RaceFind.RADII.map { r -> Triple(Fmt.whole(r), r == radius) { radius = r; render() } }, 2)
        small(c, "Months")
        val from = YearMonth.now()
        for (row in (0L..11L).map { from.plusMonths(it) }.chunked(4)) ui.chipRow(c, row.map { m -> ui.chip(m.format(MONTH) + if (m.monthValue == 1 || m == from) " ’${m.year % 100}" else "", m in months) { if (!months.remove(m)) months += m; render() } })
        status?.let { ui.text(c, it, 13.5f, GymColors.WARN, top = 8) }
        ui.button(c, if (busy) "Searching…" else "Search", primary = true, enabled = !busy) { search(today) }

        val l = last?.takeIf { it.first == key() }?.second ?: return
        val now = LocalDateTime.now()
        val r = ui.card(col)
        val rows = l.filter { YearMonth.from(it.date) in months }.map { RaceFind.Row(it, fit(this, it, today), it.now(now)?.total) }
        val shown = RaceFind.shown(rows, under, day, sort).filter { climbUnder == 0 || RaceMap.under(RaceMapStore.cached(it.f.eventId)?.up, climbUnder) }
        climbs(rows.map { it.f })
        ui.label(r, if (shown.size == rows.size) "${rows.size} race${if (rows.size == 1) "" else "s"}" else "${shown.size} of ${rows.size} races", "Price is what the race charges today with the sign-up fee. The fit is a rule of thumb: weeks to build and taper, and other races or tests close by.")
        small(r, "Price today, with fees")
        ui.chipRow(r, RaceFind.PRICES.map { p -> ui.chip(if (p == 0) "Any" else "Under \$$p", p == under) { under = p; render() } })
        small(r, "Day")
        ui.chipRow(r, listOf(null to "Any", DayOfWeek.SATURDAY to "Sat", DayOfWeek.SUNDAY to "Sun").map { (d, t) -> ui.chip(t, d == day) { day = d; render() } })
        small(r, "Climb")
        ui.chipRow(r, RaceMap.CLIMBS.map { n -> ui.chip(if (n == 0) "Any" else "Under $n ft", n == climbUnder) { climbUnder = n; render() } })
        val left = rows.count { RaceMapStore.cached(it.f.eventId) == null }
        if (climbUnder > 0) ui.text(r, "Only races whose organiser posted a course map." + if (reading && left > 0) " Still reading $left." else "", 12.5f, GymColors.DIM, top = 4)
        small(r, "Sort by")
        ui.chipRow(r, RaceFind.Sort.values().map { s -> ui.chip(s.label, s == sort) { sort = s; render() } })
        if (shown.isEmpty()) ui.text(r, if (rows.isEmpty()) "Nothing found. Try a wider area or more months." else "None match those filters.", 14f, GymColors.DIM, top = 12)
        for (x in shown) row(x, now)
        if (l.size >= RaceFind.PER_PAGE) ui.text(ui.card(col), "RunSignup gives the first ${RaceFind.PER_PAGE}. Pick fewer months or a smaller area to see the rest.", 13f, GymColors.DIM)
    }

    private fun row(x: RaceFind.Row, now: LocalDateTime) {
        val f = x.f
        val c = ui.card(col)
        c.setOnClickListener { RaceInfoActivity.open(this, f) }
        ui.text(c, f.race, 16f, bold = true)
        ui.text(c, listOfNotNull(f.date.format(FULL), f.startMin?.let { RaceInfo.hm(it) }, f.town).joinToString(" · "), 13f, GymColors.DIM, top = 2)
        val next = f.next(now)
        ui.row(c, "Entry today", x.price?.let { RaceFind.usd(it) } ?: if (next != null) "opens ${next.from.format(RaceInfo.DAY)}" else if (f.periods.isEmpty()) "not listed" else "closed",
            sub = if (x.price != null && next != null && next.total > x.price) "${RaceFind.usd(next.total)} from ${next.from.format(RaceInfo.DAY)}" else null)
        RaceMapStore.cached(f.eventId)?.up?.let { ui.row(c, "Climb", RaceMap.climbText(it)) }
        if (f.charity) ui.text(c, "Charity entry", 13f, GymColors.WARN, top = 4)
        ui.text(c, x.fit.title, 14f, if (x.fit.score >= 3) GymColors.GOOD else GymColors.WARN, bold = true, top = 6)
        ui.text(c, x.fit.text, 13f, GymColors.DIM, top = 1)
        ui.text(c, if (onCalendar(this, f)) "On your calendar · details ›" else "Details, or add it ›", 14f, GymColors.LINK, top = 8)
    }

    @Volatile private var reading = false
    private val asked = HashSet<Long>()
    /** Reads the organisers' maps of the races found, two at a time; the list fills in as they come. */
    private fun climbs(l: List<RaceFind.Found>) {
        val want = l.filter { RaceMapStore.cached(it.eventId) == null && asked.add(it.eventId) }
        if (want.isEmpty()) return
        reading = true
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2); val left = java.util.concurrent.atomic.AtomicInteger(want.size); val app = applicationContext
        for (f in want) pool.execute {
            if (!isDestroyed) runCatching { RaceMapStore.load(app, f.raceId, f.eventId, f.metres, f.url) }
            val n = left.decrementAndGet(); if (n == 0) reading = false
            if (n % 4 == 0 || RaceMapStore.cached(f.eventId)?.up != null) runOnUiThread { if (!isFinishing && !busy) render() }
        }
        pool.shutdown()
    }

    private fun search(today: LocalDate) {
        if (busy) return
        if (!RaceFind.zipOk(zip)) { ui.toast("Type a five-digit ZIP code"); return }
        if (months.isEmpty()) { ui.toast("Pick a month"); return }
        PlannerStore.saveText(this, "findZip", zip.trim())
        val k = key(); val d = RaceFind.DISTS[dist]; val z = zip; val r = radius
        val from = maxOf(today, months.first().atDay(1)); val to = months.last().atEndOfMonth()
        busy = true; status = null; render()
        Thread {
            val l = runCatching { RaceNet.search(z, r, d, from, to) }
            runOnUiThread {
                busy = false
                l.onSuccess { last = k to it }.onFailure { status = "Couldn't search: ${ErrText.shown("RaceFindActivity", it)}" }
                if (!isFinishing) render()
            }
        }.start()
    }
}
