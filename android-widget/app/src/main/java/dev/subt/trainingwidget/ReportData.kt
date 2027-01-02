package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap

/** What the reports read: your runs, days and laps ([RunStore]), Hevy, the calendar's plan for the period, and when a report was last opened. Reads only. */
object ReportData {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("reports", Context.MODE_PRIVATE)
    /** The last month whose report was opened ("2026-12"): stops its reminders and the bar on Today. */
    fun opened(ctx: Context): String? = sp(ctx).getString("opened", null)
    /** Any report that holds the month just ended counts, so Q4 or the year opened on 1 January stops December's reminders. */
    fun markOpened(ctx: Context, s: Report.Span, today: LocalDate = LocalDate.now()) {
        val m = ReportNotice.month(today, 24 * 60) ?: return; if (m.from < s.from || m.to > s.to) return
        val k = m.from.toString().take(7); if ((opened(ctx) ?: "") < k) { sp(ctx).edit().putString("opened", k).apply(); ctx.getSystemService(android.app.NotificationManager::class.java)?.cancel(NOTE_ID) }
    }
    const val NOTE_ID = 88
    const val TAB = "REPORT"
    /** The report the bar on Today offers, or null. */
    fun waiting(ctx: Context, today: LocalDate = LocalDate.now(), minute: Int = java.time.LocalTime.now().let { it.hour * 60 + it.minute }): Report.Span? =
        ReportNotice.month(today, minute)?.takeIf { (opened(ctx) ?: "") < it.from.toString().take(7) && RunStore.acts(ctx).isNotEmpty() }

    /** Gym sessions a day, from Hevy. */
    fun gymDays(ctx: Context): Map<LocalDate, Int> = GymStore.hevyCached(ctx).mapNotNull { it.date() }.groupingBy { it }.eachCount()
    fun book(ctx: Context, today: LocalDate = LocalDate.now()): Report.Book = Report.book(RunStore.acts(ctx).values, RunStore.days(ctx), RunStore.subtMinutes(ctx), gymDays(ctx), today)

    // ---- the calendar's plan, by month
    class Month(val plan: List<Report.Plan>, val trip: String?)
    private fun key(m: LocalDate) = "rep_plan2_${m.toString().take(7)}"
    fun parse(events: List<JSONObject>): JSONObject = JSONObject().put("p", JSONArray().apply { events.filter { it.optString("category") == "WORKOUT" }.forEach { e ->
        put(JSONArray().put(e.optLong("id")).put(e.optString("start_date_local").take(10)).put(if (e.isNull("name")) "" else e.optString("name")).put(if (e.isNull("type")) "" else e.optString("type")).put(e.optInt("icu_training_load", 0))
            .put(e.optInt("moving_time", 0)).put(e.optDouble("distance", 0.0).takeUnless { it.isNaN() } ?: 0.0).put(if (e.optString("type").contains("Run", true)) ExpDist.encode(ExpDist.targets(e.optJSONObject("workout_doc"))) ?: "" else "")) } })
        .putOpt("t", events.firstOrNull { it.optString("name").trim().equals(TravelStore.NOTE_NAME, true) }?.optString("description")?.takeIf { it.isNotBlank() }
            // towns and dates only: an address never leaves the note
            ?.lines()?.joinToString("\n") { it.substringBefore(" @ ") })
    fun read(t: String): Month = JSONObject(t).let { o -> val a = o.getJSONArray("p"); Month((0 until a.length()).map { a.getJSONArray(it) }.map { Report.Plan(it.getLong(0), LocalDate.parse(it.getString(1)), it.getString(2), it.getString(3), it.getInt(4), it.optInt(5), it.optDouble(6, 0.0), it.optString(7).ifBlank { null }) }, o.optString("t").ifBlank { null }) }
    fun month(ctx: Context, m: LocalDate): Month? = PlannerStore.cached(ctx, key(m), 90L * 24 * 3600_000)?.let { runCatching { read(it) }.getOrNull() }
    fun plan(ctx: Context, s: Report.Span): List<Report.Plan>? = s.months().filter { it.from <= LocalDate.now().plusMonths(2) }.map { month(ctx, it.from) ?: return null }.flatMap { it.plan }

    private val busy = ConcurrentHashMap.newKeySet<String>()
    private val doneAt = ConcurrentHashMap<String, Long>()
    /** Anything for [s] still missing on the phone: far enough back for the same period a year earlier, this period's laps, its plan. */
    fun missing(ctx: Context, s: Report.Span, far: Boolean = false): Boolean = (doneAt["$s"] ?: 0L) < System.currentTimeMillis() - 30 * 60_000L || far && (doneAt["far"] ?: 0L) < System.currentTimeMillis() - 30 * 60_000L
    /** For tests: nothing left to read. */
    internal fun allRead(s: Report.Span) { doneAt["$s"] = System.currentTimeMillis(); doneAt["far"] = System.currentTimeMillis() }
    fun isBusy(s: Report.Span) = "$s" in busy

    /** Reads what [s] needs ([far]: every month this phone may keep, for the SubT page); [step] after each part, so the page fills as it comes. Call off the main thread. */
    fun load(ctx: Context, s: Report.Span, force: Boolean, far: Boolean = false, step: () -> Unit): Boolean {
        if (!busy.add("$s")) return true
        try {
            val cr = Prefs.credentials(ctx) ?: return false; val today = LocalDate.now(); var ok = true
            fun part(f: () -> Unit) { runCatching(f).onSuccess { step() }.onFailure { ok = false; DebugLog.error("report: couldn't read a part", it) } }
            val plans = (s.months() + Report.span(Report.Kind.MONTH, minOf(s.to, today)).move(1)).filter { it.from <= today.plusMonths(2) }.distinct()
            part { val api = IcuApi(cr); for (m in plans) { val fresh = if (m.to >= today) 3600_000L else 24 * 3600_000L
                if (force || PlannerStore.cached(ctx, key(m.from), fresh) == null) PlannerStore.cache(ctx, key(m.from), parse(api.fetchEventsRaw(m.from, m.to, resolve = true)).toString()) } }
            val want = if (far) RunStore.KEEP_DAYS - 5 else java.time.temporal.ChronoUnit.DAYS.between(minOf(s.yearAgo().from, Report.span(Report.Kind.MONTH, s.to).move(-11).from), today).coerceIn(45, RunStore.KEEP_DAYS - 5)
            part { RunStore.sync(ctx, cr, want, 0, force) }
            var left = Int.MAX_VALUE; var n = 0
            while (left > 0 && n++ < 20 && ok) part { val l = RunStore.sync(ctx, cr, want, 40); if (l >= left) n = 99; left = l }
            if (ok) { doneAt["$s"] = System.currentTimeMillis(); if (far) doneAt["far"] = System.currentTimeMillis() }
            return ok
        } finally { busy.remove("$s") }
    }

    // ---- notices
    fun lines(ctx: Context, m: Report.Span): List<Report.Finding> = runCatching { Report.short(book(ctx), m) }.onFailure { DebugLog.error("report notice: no findings", it) }.getOrDefault(emptyList())

    /** Asked on every background refresh. Without your runs on the phone yet, the old one-line recap goes out on the 1st. */
    fun notice(ctx: Context, today: LocalDate = LocalDate.now(), now: java.time.LocalTime = java.time.LocalTime.now()) {
        val N = NotifySettings; val c = N.cat("mot_recap"); if (!N.isOn(ctx, c) || Weather.quiet(now.hour)) return
        val minute = now.hour * 60 + now.minute; val m = ReportNotice.month(today, minute) ?: return
        val n = ReportNotice.due(today, minute, N.time(ctx, c), opened(ctx), lines(ctx, m)) ?: return
        val text = if (RunStore.acts(ctx).isNotEmpty()) n.text else if (today.dayOfMonth == 1) recap(ctx, m) else return
        Notifier.once(ctx, "mot_recap", n.key) { Notifier.post(ctx, Notifier.DAILY, NOTE_ID, n.title, text, "$TAB:${m.from}") }
    }
    private fun recap(ctx: Context, m: Report.Span): String {
        val s = Prefs.snapshot(ctx); val k = m.from.toString().take(7)
        return Motivation.recap(m.name, s?.runs.orEmpty().count { it.date.startsWith(k) }, gymDays(ctx).keys.count { it.toString().startsWith(k) }, s?.days.orEmpty().filter { it.date.startsWith(k) }.sumOf { it.load ?: 0.0 }.toInt(),
            Streaks.compute(ctx)?.months?.firstOrNull { it.month.toString().startsWith(k) }?.passed)
    }

    /** Today's bar: the report is ready, until you open it or the 5th has passed. */
    fun bar(a: android.app.Activity, col: android.widget.LinearLayout) {
        val m = waiting(a) ?: return; val ui = GymUi(a); val c = ui.card(col); c.setPadding(ui.dp(14), ui.dp(4), ui.dp(6), ui.dp(4))
        val r = android.widget.LinearLayout(a).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }; val open = { ReportActivity.open(a, m) }
        r.addView(android.widget.TextView(a).apply { text = "${m.name} report is ready"; textSize = 15f; setTextColor(GymColors.TEXT) }, android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(android.widget.TextView(a).apply { text = "Open"; textSize = 15f; setTextColor(GymColors.LINK); gravity = android.view.Gravity.CENTER; minHeight = ui.dp(44); setPadding(ui.dp(14), 0, ui.dp(10), 0) }); c.addView(r); c.setOnClickListener { open(); col.removeView(c) }
    }
}
