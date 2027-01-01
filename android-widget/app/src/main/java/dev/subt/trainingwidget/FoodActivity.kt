package dev.subt.trainingwidget

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The Food screen (☰ More › Food) and where Cadence days arrive (shared text, "Training Today food"). A shared day is written to
 * Health Connect straight away (you confirmed it in Cadence); the page then shows what was written with Undo and Copy receipt.
 * The page is a list of sections ([sections]) so it can change easily; every figure on it is Cadence's, shown as sent.
 */
class FoodActivity : Activity() {
    companion object {
        const val EXTRA_TEXT_IN = "food_text"
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, FoodActivity::class.java).apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        fun openWith(ctx: Context, text: String) = ctx.startActivity(Intent(ctx, FoodActivity::class.java).putExtra(EXTRA_TEXT_IN, text)
            .apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        private const val EXTRA_DAY = "food_day"
        /** Opens with [date]'s foods showing. */
        fun openDay(ctx: Context, date: LocalDate) = ctx.startActivity(Intent(ctx, FoodActivity::class.java).putExtra(EXTRA_DAY, date.toString())
            .apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
    }

    private lateinit var col: LinearLayout
    private lateinit var ui: GymUi
    /** The last share's results, shown at the top with Undo / Copy receipt until closed. */
    private var results: List<FoodImport.Result> = emptyList()
    private var busy = false
    private var metric = FoodUi.Metric.KCAL
    private var others: Set<String> = emptySet()
    /** The last "Write all received days" run (batch id → each day's outcome), shown with Undo all until closed. */
    private var allRun: Pair<String, List<FoodIcu.Outcome>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col)
        setContentView(sv)
        handle(intent)
        render()
        if (DriveFood.on(this)) drive(quiet = true) { DriveFood.syncIfDue(it, 5 * 60_000L) }
        if (savedInstanceState == null) intent?.getStringExtra(EXTRA_DAY)?.let { d -> runCatching { showDay(LocalDate.parse(d)) } }
        val app = applicationContext
        Thread { val o = if (FoodHc.available(app) && FoodHc.granted(app)) FoodHc.otherWriters(app) else emptySet(); runOnUiThread { others = o; if (!isFinishing) render() } }.start()
    }

    override fun onNewIntent(intent: Intent?) { super.onNewIntent(intent); handle(intent) }

    private fun handle(i: Intent?) {
        val text = when {
            i?.action == Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)
            else -> i?.getStringExtra(EXTRA_TEXT_IN)
        } ?: return
        take(text)
    }

    private fun take(text: String) {
        busy = true; render()
        val app = applicationContext
        Thread {
            val r = FoodImport.take(app, text)
            runOnUiThread { results = r; busy = false; if (!isFinishing) { render(); if (r.any { it.waiting }) askHc() } }
        }.start()
    }

    private fun askHc() {
        if (!FoodHc.available(this)) { ui.toast("Health Connect isn't available on this phone"); return }
        if (!FoodHc.request(this)) ui.toast(HcAsk.failText())
    }

    private fun afterHc() {
        val app = applicationContext
        Thread {
            val r = if (FoodHc.granted(app)) FoodImport.writeWaiting(app) else emptyList()
            runOnUiThread { if (r.isNotEmpty()) results = r; if (!isFinishing) render() }
        }.start()
    }

    @Deprecated("Activity result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == FoodHc.REQ && !isFinishing) afterHc()
        if (requestCode == DriveFood.REQ_FILES && resultCode == RESULT_OK) DriveFood.picked(data).let { u -> if (u.isNotEmpty()) drive { DriveFood.read(it, u) } }
        if (requestCode == DriveFood.REQ_AUTH) { if (resultCode == RESULT_OK && DriveFood.answered(this, data)) drive { DriveFood.sync(it) } else render() }
    }

    /** Days from Drive or from picked files: read off the main thread, shown like a shared day. */
    private fun drive(quiet: Boolean = false, get: (Context) -> List<FoodImport.Result>) {
        if (!quiet) { busy = true; render() }
        val app = applicationContext
        Thread {
            val r = runCatching { get(app) }.getOrElse { DebugLog.error("food from drive", it); emptyList() }
            runOnUiThread { if (r.isNotEmpty()) results = r; if (!quiet) busy = false; if (!isFinishing) { if (!quiet || r.isNotEmpty()) render(); if (r.any { it.waiting }) askHc() } }
        }.start()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == FoodHc.REQ && !isFinishing) afterHc()
    }

    /** A day of the week shown on the calories card. */
    private var weekDay: LocalDate = LocalDate.now()

    /** The page, top to bottom. Reorder or drop sections here. */
    private val sections: List<(FoodUi.Data) -> Unit> get() = listOf(
        { d -> sharedCard() },
        { d -> allRunCard() },
        { d -> waitingCard(d) },
        { d -> FoodCheckUi.card(this, ui, col) { render() } },
        { d -> FoodWeeksUi.days(ui, col, d, weekDay, { weekDay = it; render() }) { showDay(it) } },
        { d -> FoodWeeksUi.weeks(ui, col, d) },
        { d -> FoodUi.goal(ui, col, d) },
        { d -> FoodUi.yesterday(ui, col, d) { showDay(it) } },
        { d -> FoodUi.week(ui, col, d) { showDay(it) } },
        { d -> FoodUi.chart(ui, col, d, metric) { metric = it; render() } },
        { d -> FoodUi.balance(ui, col, d) },
        { d -> FoodUi.trends(ui, col, d) },
        { d -> settingsCard() },
    )

    private fun render() {
        col.removeAllViews()
        ui.header(col, "Food", "From Cadence · shown as Cadence sends it")
        if (busy) ui.text(col, "Writing…", 14f, GymColors.DIM, top = 4)
        val d = FoodUi.load(this)
        for (s in sections) runCatching { s(d) }.onFailure { DebugLog.error("food section", it) }
    }

    private fun sharedCard() {
        if (results.isEmpty()) return
        val c = ui.card(col)
        ui.label(c, "Just received", right = "Close ✕").also { }
        (c.getChildAt(0) as? LinearLayout)?.getChildAt(1)?.setOnClickListener { results = emptyList(); render() }
        for (r in results) {
            val when_ = r.dateText?.let { FoodUi.dayName(it) } ?: "A file"
            when {
                r.rejected != null -> ui.text(c, "$when_: not taken, ${r.rejected}", 14f, GymColors.WARN, top = 6)
                r.error != null -> ui.text(c, "$when_: couldn't write (${r.error})", 14f, GymColors.BAD, top = 6)
                r.waiting -> ui.text(c, "$when_: waiting for Health Connect (tap Allow below)", 14f, GymColors.WARN, top = 6)
                r.skippedFor != null -> {
                    ui.text(c, "$when_: ${r.skippedFor} already has this day, so Health Connect keeps theirs" + (if (r.deleted > 0) " (${r.deleted} of ours removed)" else ""), 14f, GymColors.DIM, top = 6)
                    r.icu?.let { icuLines(c, it) }
                }
                r.action == FoodData.Action.NOTHING -> ui.text(c, "$when_: already written (v${r.day?.dayVersion})", 14f, GymColors.DIM, top = 6)
                r.action == FoodData.Action.FIGURES_ONLY -> { ui.text(c, "$when_: Cadence's figures updated, food unchanged", 14f, GymColors.DIM, top = 6); r.icu?.let { icuLines(c, it) } }
                else -> {
                    val day = r.day!!
                    val kcal = FoodData.total(day.raw, "kcal")
                    ui.text(c, "✓ Food for $when_ in Health Connect", 15f, GymColors.GOOD, bold = true, top = 6)
                    ui.text(c, "${r.written} foods" + (kcal?.let { " · ${FoodUi.n(it)} kcal" } ?: "") + (if (r.deleted > 0) " · ${r.deleted} removed" else "") + " · v${day.dayVersion}", 13f, GymColors.DIM)
                    r.icu?.let { icuLines(c, it) }
                    ui.smallButtons(c, listOf(
                        Triple("Undo", false) { undo(day.date) },
                        Triple("Copy receipt", false) { copy(FoodData.receipt(day, r.written, r.deleted, java.time.Instant.now()), "Receipt copied: paste it in Cadence") },
                    ))
                }
            }
        }
    }

    /** What went to intervals.icu for one day, and what was kept because another source wrote it. */
    private fun icuLines(c: LinearLayout, o: FoodIcu.Outcome) {
        when {
            o.off -> {}
            o.error != null -> ui.text(c, "intervals.icu: not written (${o.error})", 13f, GymColors.WARN, top = 2)
            o.rec != null -> ui.text(c, "✓ intervals.icu wellness: ${FoodIcu.describe(o.rec)}", 13f, GymColors.GOOD, top = 2)
            o.kept.isEmpty() -> ui.text(c, "intervals.icu: already up to date", 13f, GymColors.DIM, top = 2)
        }
        if (o.kept.isNotEmpty()) ui.text(c, "⚑ Kept in intervals.icu (another source wrote it): ${FoodIcu.describeKept(o.kept)}", 13f, GymColors.WARN, top = 2)
    }

    private fun allRunCard() {
        val (batch, outs) = allRun ?: return
        val c = ui.card(col)
        ui.label(c, "Written to intervals.icu", right = "Close ✕")
        (c.getChildAt(0) as? LinearLayout)?.getChildAt(1)?.setOnClickListener { allRun = null; render() }
        val wrote = outs.count { it.rec != null }; val kept = outs.filter { it.kept.isNotEmpty() }; val errs = outs.filter { it.error != null }
        ui.text(c, "$wrote of ${outs.size} days written" + (if (outs.size - wrote - errs.size > 0) " · ${outs.size - wrote - errs.size} already up to date" else ""), 15f, GymColors.GOOD, bold = true, top = 4)
        for (o in kept) ui.text(c, "⚑ ${FoodUi.dayName(o.date.toString())}: kept ${FoodIcu.describeKept(o.kept)} (another source)", 13f, GymColors.WARN, top = 2)
        for (o in errs) ui.text(c, "${FoodUi.dayName(o.date.toString())}: not written (${o.error})", 13f, GymColors.WARN, top = 2)
        if (wrote > 0) ui.smallButtons(c, listOf(Triple("Undo all", false) {
            android.app.AlertDialog.Builder(this).setTitle("Undo all $wrote days?")
                .setMessage("intervals.icu gets back the values it had before this run. Health Connect is not changed.")
                .setPositiveButton("Undo all") { _, _ ->
                    val app = applicationContext
                    Thread {
                        val n = runCatching { FoodIcu.undoBatch(app, batch) }.getOrElse { DebugLog.error("food icu undo all", it); -1 }
                        runOnUiThread { ui.toast(if (n < 0) "Couldn't undo" else "$n days put back"); if (n >= 0) allRun = null; render() }
                    }.start()
                }.setNegativeButton("Cancel", null).show()
            Unit
        }))
    }

    private fun writeAll() {
        val n = FoodStore.dates(this).size
        if (n == 0) { ui.toast("No Cadence days yet"); return }
        android.app.AlertDialog.Builder(this).setTitle("Write all $n received days to intervals.icu?")
            .setMessage("kcal, carbs, protein and fat" + (if (FoodIcu.weightOn(this)) ", and weight on weigh-in days" else "") +
                ". A value another source wrote stays as it is and is flagged. One Undo all takes it back.")
            .setPositiveButton("Write") { _, _ ->
                busy = true; render()
                val app = applicationContext
                Thread { PreviewAsk.refusal(app); val r = FoodIcu.syncAll(app); runOnUiThread { allRun = r; busy = false; if (!isFinishing) render() } }.start()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun switchRow(c: LinearLayout, title: String, sub: String, on: Boolean, set: (Boolean) -> Unit) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(6), 0, 0) }
        val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ui.text(t, title, 15f)
        ui.text(t, sub, 12.5f, GymColors.DIM)
        r.addView(t, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(Switch(this).apply { isChecked = on; setOnCheckedChangeListener { _, v -> set(v) } })
        c.addView(r)
    }

    private fun waitingCard(d: FoodUi.Data) {
        val waiting = d.kept.filter { it.value.waiting }.keys
        if (waiting.isEmpty()) return
        val c = ui.card(col)
        ui.text(c, "${waiting.size} day${if (waiting.size == 1) "" else "s"} waiting for Health Connect", 15f, GymColors.WARN, bold = true)
        ui.text(c, "Allow Training Today to write (and read) nutrition. Only food is written, never weight.", 13f, GymColors.DIM, top = 2)
        ui.smallButtons(c, listOf(Triple("Allow", true) { askHc() }))
    }

    private fun settingsCard() {
        val c = ui.card(col)
        ui.label(c, "Settings")
        switchRow(c, "Reminder at 11:00", "once, when yesterday's food isn't in yet", FoodStore.reminder(this)) { FoodStore.setReminder(this, it) }
        FoodWeeksUi.settings(ui, c) { render() }
        DriveFood.settings(ui, c, pick = { DriveFood.pick(this) }, connect = { DriveFood.connect(this) { ok -> if (ok) drive { DriveFood.sync(it) } else if (!isFinishing) render() } },
            check = { drive { DriveFood.sync(it) } }) { render() }
        switchRow(c, "Food into intervals.icu", "kcal, carbs, protein, fat; \"${FoodIcu.NOTE}\" on guess days", FoodIcu.foodOn(this)) { FoodIcu.setFoodOn(this, it) }
        switchRow(c, "Weigh-ins into intervals.icu", "only on days you weighed in; never over another source's weight", FoodIcu.weightOn(this)) { FoodIcu.setWeightOn(this, it) }
        val hc = when { !FoodHc.available(this) -> "Health Connect: not on this phone" ; FoodHc.granted(this) -> "Health Connect: nutrition write ✓"; else -> "Health Connect: not allowed yet" }
        ui.text(c, hc, 13f, if (hc.endsWith("✓")) GymColors.GOOD else GymColors.WARN, top = 8)
        if (others.isNotEmpty()) ui.text(c, "Also writing food: ${others.joinToString { StepsCheckRun.originLabel(it) }}. The same day could count twice; turn it off there.", 13f, GymColors.WARN, top = 4)
        dupLine(c)
        ui.text(c, "Times when a food has none: 08:00 · 13:00 · 16:00 · 20:00, in the day's own time zone.", 12.5f, GymColors.FAINT, top = 6)
        ui.smallButtons(c, listOf(
            Triple("Write all received days", false) { writeAll() },
            Triple("Paste from Cadence", false) {
                val clip = (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
                if (clip.isNullOrBlank() || !FoodData.looks(clip)) ui.toast("Copy the day in Cadence first") else take(clip)
            },
        ).let { if (!FoodHc.granted(this) && FoodHc.available(this)) it + Triple("Allow Health Connect", false) { askHc() } else it })
    }

    /** Days where our food sits next to another app's: found off the main thread, cleared on a tap (with Undo). */
    private var dupsLooked = false

    private fun dupLine(c: LinearLayout) {
        val app = applicationContext
        if (!dupsLooked && FoodHc.available(this) && FoodHc.granted(this)) {
            dupsLooked = true
            // found and cleared on its own (the other app's food stays); Undo puts ours back
            Thread {
                val n = runCatching { FoodImport.removeDuplicates(app, FoodImport.duplicates(app).also { if (it.isEmpty()) return@Thread }) }.getOrDefault(0)
                runOnUiThread { if (n > 0) ui.toast("Removed Training Today's copy on $n days that already had food"); if (!isFinishing) render() }
            }.start()
        }
        val last = FoodStore.lastCleanup(this)
        if (last.isNotEmpty()) {
            val who = last.mapNotNull { FoodStore.get(this, it)?.skippedFor }.distinct().joinToString().ifBlank { "another app" }
            ui.text(c, "✓ ${last.size} day${if (last.size == 1) "" else "s"} had food twice: kept $who's, removed ours", 13f, GymColors.DIM, top = 6)
            ui.smallButtons(c, listOf(Triple("Undo", false) {
                Thread { val n = FoodImport.undoCleanup(app); runOnUiThread { ui.toast("Put back on $n days"); render() } }.start()
            }))
        }
    }

    private fun copy(t: String, say: String) {
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Cadence receipt", t))
        ui.toast(say)
    }

    private fun undo(date: LocalDate) {
        android.app.AlertDialog.Builder(this).setTitle("Undo ${FoodUi.dayName(date.toString())}?")
            .setMessage("Health Connect goes back to the version before this one (or this day's food is removed if there was none). intervals.icu gets back the values it had before the last food write.")
            .setPositiveButton("Undo") { _, _ ->
                val app = applicationContext
                Thread { val ok = PreviewAsk.refusal(app, undo = true) == null && FoodImport.undo(app, date); runOnUiThread { ui.toast(if (ok) "Undone" else "Couldn't undo"); results = results.filter { it.day?.date != date }; render() } }.start()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun showDay(date: LocalDate) {
        val k = FoodStore.get(this, date) ?: return
        val food = k.food ?: return
        val day = (FoodData.one(food) as? FoodData.Parsed.Ok)?.day ?: return
        val sv = ScrollView(this)
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8)) }
        sv.addView(c)
        FoodUi.dayDetail(ui, c, day, FoodStore.figures(this, date))
        val last = FoodIcu.last(this, date)
        ui.text(c, if (last != null) "intervals.icu: ${FoodIcu.describe(last)}" else "intervals.icu: not written by Training Today", 13f, if (last != null) GymColors.GOOD else GymColors.DIM, top = 8)
        val b = android.app.AlertDialog.Builder(this).setTitle(FoodUi.dayName(date.toString()) + " · v${day.dayVersion}").setView(sv)
            .setPositiveButton("Close", null)
        if (k.prev != null || !k.waiting) b.setNeutralButton("Undo this day") { _, _ -> undo(date) }
        b.setNegativeButton("Write to intervals.icu") { _, _ ->
            val app = applicationContext
            Thread {
                PreviewAsk.refusal(app)   // asks; a no shows as "Not written"
                val o = FoodIcu.sync(app, date)
                runOnUiThread {
                    ui.toast(when {
                        o.off -> "Turned off in Settings"
                        o.error != null -> "Not written: ${o.error}"
                        o.kept.isNotEmpty() -> "Kept another source's ${FoodIcu.describeKept(o.kept)}" + (if (o.rec != null) "; the rest written" else "")
                        o.rec != null -> "Written to intervals.icu"
                        else -> "Already up to date"
                    })
                    if (!isFinishing) render()
                }
            }.start()
        }
        b.show()
    }
}

/** The Food screen's sections; each takes [Data] and draws one card. Numbers are Cadence's own. */
object FoodUi {
    enum class Metric(val label: String, val key: String, val unit: String) {
        KCAL("kcal", "kcal", "kcal"), PROTEIN("Protein", "protein_g", "g"), FIBRE("Fibre", "fiber_g", "g"),
        SATFAT("Sat fat", "satFat_g", "g"), SUGAR("Sugar", "sugar_g", "g"), BALANCE("Balance", "balance", "kcal"),
    }

    data class Data(val today: LocalDate, val kept: Map<LocalDate, FoodStore.Kept>, val figures: Map<LocalDate, JSONObject>, val load: Map<LocalDate, Double>)

    fun load(ctx: Context): Data {
        val dates = FoodStore.dates(ctx)
        val kept = dates.mapNotNull { d -> FoodStore.get(ctx, d)?.let { d to it } }.toMap()
        val figs = kept.mapNotNull { (d, k) -> (k.figures ?: k.food)?.let { d to it } }.toMap()
        val load = runCatching { Prefs.snapshot(ctx)?.days.orEmpty().mapNotNull { day -> day.load?.let { LocalDate.parse(day.date) to it } }.toMap() }.getOrDefault(emptyMap())
        return Data(LocalDate.now(), kept, figs, load)
    }

    fun n(v: Double): String = String.format(Locale.US, "%,d", v.roundToInt())
    fun signed(v: Double): String = (if (v < 0) "−" else "+") + n(abs(v))
    fun dayName(date: String): String = runCatching { LocalDate.parse(date).format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())) }.getOrDefault(date)

    private fun latest(d: Data): Pair<LocalDate, JSONObject>? = d.figures.entries.filter { it.key <= d.today }.maxByOrNull { it.key }?.let { it.key to it.value }

    /** Cadence's current goal: the newest goal block across all days (by its own trend_at, else when the day was sent). */
    fun currentGoal(d: Data): JSONObject? = d.figures.values.mapNotNull { f -> FoodData.obj(f, "goal")?.let { g ->
        g to (runCatching { java.time.Instant.parse(FoodData.str(g, "trend_at") ?: f.optString("sentAt")) }.getOrDefault(java.time.Instant.EPOCH)) } }.maxByOrNull { it.second }?.first

    fun goal(ui: GymUi, col: LinearLayout, d: Data) {
        val (_, f) = latest(d) ?: return
        val g = currentGoal(d) ?: return
        val c = ui.card(col)
        val status = FoodData.str(g, "status")
        ui.label(c, "Goal · from Cadence", right = status, rightColor = if (status?.startsWith("On track") == true) GymColors.GOOD else GymColors.WARN,
            note = "White: Cadence's trend weight. Dots: your weigh-ins. Green: the straight line to the goal. Every number here is Cadence's.")
        fun g1(k: String) = FoodData.num(g, k)
        fun f1(v: Double) = String.format(Locale.US, "%.1f", v)
        val trend = g1("trend_kg") ?: FoodData.num(FoodData.obj(f, "body"), "trend_kg")
        val target = g1("weight_kg"); val by = FoodData.str(g, "by")
        ui.text(c, listOfNotNull(trend?.let { "${f1(it)} kg trend" },
            target?.let { String.format(Locale.US, "%.0f kg", it) + (by?.let { b -> " by " + dayName(b).substringAfter(' ') } ?: "") }).joinToString(" → "), 18f, bold = true, top = 4)
        val last = Goals.weightOf(d.figures, g).lastWeighIn
        if (g.optBoolean("trend_estimated")) ui.text(c, "Best guess" + (g1("trend_pm_kg")?.let { " ±${f1(it)} kg" } ?: "") + (last?.let { ", last weigh-in ${dayName(it.toString())}" } ?: ""), 13.5f, GymColors.WARN, top = 2)
        val need = g1("pace_needed_kg_per_week")
        fun f2(v: Double) = String.format(Locale.US, "%.2f", v)
        if (g1("to_go_kg") != null) ui.text(c, "${f1(g1("to_go_kg")!!)} kg to go" + (need?.let { " · needs ${f2(it)} kg a week" + (g1("pace_start_kg_per_week")?.let { s -> " (${f2(s)} at the start)" } ?: "") } ?: ""), 14f, top = 4)
        g1("lost_kg")?.let { l ->
            val start = if (Goals.weightOf(d.figures, g).dir < 0) "above" else "below"
            ui.text(c, (if (l < -0.04) "${f1(-l)} kg $start the start" else "${f1(l)} kg done" + (g1("progress_pct")?.let { " (${it.roundToInt()} %)" } ?: "")) + (g1("time_pct")?.let { " · ${it.roundToInt()} % of the time gone" } ?: ""), 14f, if (l < -0.04) GymColors.WARN else GymColors.GOOD, top = 2)
        }
        trendChart(ui, c, d)
        val rate = g1("rate_kg_per_week")
        ui.text(c, listOfNotNull(rate?.takeIf { need == null }?.let { String.format(Locale.US, "Needs %+.2f kg/wk", it) }, FoodData.str(g, "text")).joinToString(" · "), 13f, GymColors.DIM, top = 4)
        val wd = g1("weekday_kcal"); val we = g1("weekend_kcal")
        if (wd != null && we != null) ui.text(c, "Food guide" + (FoodData.str(g, "kcal_from")?.let { " from ${dayName(it).substringAfter(' ')}" } ?: "") + ": ${n(wd)} on normal days, ${n(we)} at weekends", 13.5f, top = 4)
        if (!g.optBoolean("trend_estimated")) last?.let { ui.text(c, "Last weigh-in ${dayName(it.toString())}", 12f, GymColors.FAINT) }
        FoodWeeks.noFit(g)?.let { (t, _, _) ->
            ui.text(c, t, 15f, GymColors.WARN, bold = true, top = 10)
            for (o in FoodWeeks.options(g)) ui.row(c, dayName(o.by.toString()).substringAfter(' ') + (if (o.by.year != d.today.year) " ${o.by.year}" else ""), listOfNotNull(o.weekday?.let { n(it) }, o.weekend?.let { "weekend ${n(it)}" }).joinToString(" · "))
            ui.text(c, "Pick the new date in Cadence; it comes back here with the next closed day.", 12.5f, GymColors.DIM, top = 4)
            FoodAlerts.link(ui.a)?.let { l -> ui.smallButtons(c, listOf(Triple("Open Cadence", true) { runCatching { ui.a.startActivity(FoodAlerts.openIntent(l)) }.onFailure { ui.toast("No app can open the link") }; Unit })) }
        }
    }

    /** Weigh-ins by day: from the days, and from the goal's own list. */
    internal fun weighIns(d: Data): Map<LocalDate, Double> = d.figures.mapNotNull { (t, o) -> FoodData.num(FoodData.obj(o, "body"), "weight_kg")?.let { t to it } }.toMap() +
        (currentGoal(d)?.optJSONArray("weigh_ins")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
            .mapNotNull { o -> FoodData.num(o, "kg")?.let { v -> runCatching { LocalDate.parse(o.optString("date")) }.getOrNull()?.to(v) } }.toMap())

    /** Cadence's trend weight per day (white), weigh-ins (dots) and the straight line from start to goal (green). */
    private fun trendChart(ui: GymUi, c: LinearLayout, d: Data) {
        val g = currentGoal(d) ?: return
        val start = runCatching { LocalDate.parse(FoodData.str(g, "start")) }.getOrNull()
        val by = runCatching { LocalDate.parse(FoodData.str(g, "by")) }.getOrNull()
        val sw = FoodData.num(g, "start_weight_kg"); val gw = FoodData.num(g, "weight_kg")
        val pts = Goals.weightOf(d.figures, g).trend.toSortedMap().map { it.key to it.value }; val scale = weighIns(d)
        if (start == null || by == null || sw == null || gw == null || !by.isAfter(start)) return
        val w = c.resources.displayMetrics.widthPixels - ui.dp(60); val h = ui.dp(90)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val cv = Canvas(bmp)
        val all = pts.map { it.second } + scale.filterKeys { !it.isBefore(start) }.values + listOf(sw, gw)
        val lo = all.min() - 0.5; val hi = all.max() + 0.5
        val span = (by.toEpochDay() - start.toEpochDay()).toFloat()
        fun x(t: LocalDate) = ((t.toEpochDay() - start.toEpochDay()) / span * w).coerceIn(0f, w.toFloat())
        fun y(v: Double) = (h * (1 - (v - lo) / (hi - lo))).toFloat()
        cv.drawLine(x(start), y(sw), x(by), y(gw), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.GOOD; strokeWidth = ui.dpf(1.5f) })
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.TEXT; strokeWidth = ui.dpf(2.5f) }
        for (i in 1 until pts.size) cv.drawLine(x(pts[i - 1].first), y(pts[i - 1].second), x(pts[i].first), y(pts[i].second), p)
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.LINK; style = Paint.Style.STROKE; strokeWidth = ui.dpf(1.5f) }
        scale.forEach { (t, v) -> if (!t.isBefore(start)) cv.drawCircle(x(t), y(v), ui.dpf(3f), dot) }
        val iv = ImageView(ui.a).apply { setImageBitmap(bmp) }
        // hold and slide: the day's trend weight, weigh-in and where the straight line to the goal is
        Scrubber.attachImage(iv, hold = true) { bx, _ ->
            val day = start.plusDays((bx / w * span).roundToInt().coerceIn(0, span.toInt()).toLong())
            val dots = ArrayList<Scrubber.Dot>(); val lines = mutableListOf(Scrubber.Line(dayName(day.toString())))
            val k = pts.indexOfFirst { !it.first.isBefore(day) }
            val tr = when {
                k < 0 -> null
                pts[k].first == day -> pts[k].second
                k == 0 -> null
                else -> { val (d0, v0) = pts[k - 1]; val (d1, v1) = pts[k]; v0 + (v1 - v0) * (day.toEpochDay() - d0.toEpochDay()) / (d1.toEpochDay() - d0.toEpochDay()).toDouble() }
            }
            tr?.let { dots += Scrubber.Dot(y(it), GymColors.TEXT); lines += Scrubber.Line(String.format(Locale.US, "Trend %.1f kg", it), GymColors.TEXT) }
            scale[day]?.let { dots += Scrubber.Dot(y(it), GymColors.LINK); lines += Scrubber.Line(String.format(Locale.US, "Weigh-in %.1f kg", it), GymColors.LINK) }
            val gl = sw + (gw - sw) * (day.toEpochDay() - start.toEpochDay()) / span.toDouble()
            dots += Scrubber.Dot(y(gl), GymColors.GOOD); lines += Scrubber.Line(String.format(Locale.US, "Goal line %.1f kg", gl), GymColors.GOOD)
            Scrubber.Info(x(day), dots, lines)
        }
        ui.addView(c, iv, top = 8)
    }

    fun yesterday(ui: GymUi, col: LinearLayout, d: Data, open: (LocalDate) -> Unit) {
        val y = d.today.minusDays(1)
        val f = d.figures[y]
        val c = ui.card(col)
        ui.label(c, "Yesterday · ${dayName(y.toString())}" + (FoodData.str(f, "day_type")?.let { " · $it day" } ?: ""))
        if (f == null) { ui.text(c, "Not in yet: close the day in Cadence to send it", 14f, GymColors.WARN, top = 4); return }
        c.setOnClickListener { open(y) }
        val e = FoodData.obj(f, "energy")
        ui.text(c, (FoodData.total(f, "kcal")?.let { n(it) + " kcal" } ?: "— kcal") + (FoodData.num(e, "target_kcal")?.let { "   guide ${n(it)}" } ?: ""), 22f, bold = true, top = 4)
        val bal = FoodData.num(e, "balance_kcal"); val m = FoodData.num(e, "maintenance_kcal"); val pm = FoodData.num(e, "maintenance_pm")
        if (bal != null) ui.text(c, signed(bal) + (m?.let { " vs maintenance ${n(it)}" + (pm?.let { p -> " (±${n(p)})" } ?: "") } ?: ""), 14f, if (bal <= 0) GymColors.GOOD else GymColors.WARN, top = 2)
        FoodData.num(e, "week_balance_kcal")?.let { ui.text(c, "Week so far: ${signed(it)}", 13f, GymColors.DIM) }
        metChips(ui, c, f)
        if (f.optString("estimate") == "guess") ui.text(c, "Est: some foods are Cadence's guesses", 12f, GymColors.WARN, top = 4)
    }

    private val MET_KEYS = listOf("kcal" to "kcal", "protein_g" to "protein", "fiber_g" to "fibre", "satFat_g" to "sat fat", "sugar_g" to "sugar", "chol_mg" to "chol")

    fun metChips(ui: GymUi, c: LinearLayout, f: JSONObject) {
        val partial = FoodData.partial(f)
        val chips = MET_KEYS.mapNotNull { (k, label) ->
            val ok = FoodData.met(f, k) ?: return@mapNotNull null
            val v = if (k == "kcal") null else FoodData.total(f, k)?.let { (if (k in partial) "≥" else "") + it.roundToInt() }
            (if (ok) "✓ " else "✗ ") + label + (v?.let { " $it" } ?: "") to ok
        }
        if (chips.isEmpty()) return
        val flow = android.widget.LinearLayout(ui.a).apply { orientation = LinearLayout.VERTICAL }
        chips.chunked(3).forEach { row ->
            val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(6), 0, 0) }
            row.forEach { (t, ok) -> r.addView(android.widget.TextView(ui.a).apply {
                text = t; textSize = 12.5f; setTextColor(if (ok) GymColors.GOOD else GymColors.BAD)
                background = android.graphics.drawable.GradientDrawable().apply { setStroke(ui.dp(1), if (ok) GymColors.GOOD else GymColors.BAD); cornerRadius = ui.dpf(12f) }
                setPadding(ui.dp(9), ui.dp(3), ui.dp(9), ui.dp(3))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(6) }) }
            flow.addView(r)
        }
        c.addView(flow)
    }

    fun week(ui: GymUi, col: LinearLayout, d: Data, open: (LocalDate) -> Unit) {
        if (d.figures.isEmpty()) return
        val c = ui.card(col)
        ui.label(c, "Last 7 days", note = "Balance is against Cadence's maintenance. Load is intervals.icu's. Met counts Cadence's own pass / fail. ↑ a higher-food day, Est a day with guessed foods. Tap a day for its foods.")
        // one line per day at phone width: short columns, the same format for the heading
        val fmt = "%-4s %6s %6s %4s %4s %4s"
        ui.text(c, String.format(Locale.US, fmt, "Day", "kcal", "Bal", "Prot", "Load", "Met"), 12f, GymColors.FAINT, top = 6).apply { typeface = android.graphics.Typeface.MONOSPACE; maxLines = 1 }
        for (i in 0 until 7) {
            val day = d.today.minusDays(i.toLong())
            val f = d.figures[day]
            val e = FoodData.obj(f, "energy")
            val met = MET_KEYS.mapNotNull { (k, _) -> f?.let { FoodData.met(it, k) } }
            val dn = day.format(DateTimeFormatter.ofPattern("EEE", Locale.getDefault())).take(3) + (if (FoodData.str(f, "day_type") == "higher") "↑" else "")
            val row = String.format(Locale.US, fmt, dn,
                FoodData.total(f, "kcal")?.let { n(it) + (if (f?.optString("estimate") == "guess") "*" else "") } ?: "—",
                FoodData.num(e, "balance_kcal")?.let { signed(it) } ?: "—",
                FoodData.total(f, "protein_g")?.roundToInt()?.toString() ?: "—",
                d.load[day]?.roundToInt()?.toString() ?: "—",
                if (met.isEmpty()) "" else "${met.count { it }}/${met.size}")
            val color = when { f == null -> GymColors.FAINT; met.isEmpty() -> GymColors.TEXT; met.count { it } * 6 >= met.size * 5 -> GymColors.GOOD; met.count { it } * 2 >= met.size -> GymColors.WARN; else -> GymColors.BAD }
            ui.text(c, row, 12.5f, color, top = 4).apply { typeface = android.graphics.Typeface.MONOSPACE; maxLines = 1; if (f != null) setOnClickListener { open(day) } }
        }
        ui.text(c, "* Est day (guessed foods) · ↑ higher-food day", 11.5f, GymColors.FAINT, top = 6)
    }

    fun chart(ui: GymUi, col: LinearLayout, d: Data, m: Metric, pick: (Metric) -> Unit) {
        if (d.figures.isEmpty()) return
        val c = ui.card(col)
        ui.label(c, "30 days · ${m.label}", note = "Bars: each closed day (blue = Cadence says met, red = not met, amber edge = guessed foods). White line: Cadence's maintenance (kcal) or the minimum / limit line. Purple: intervals.icu load.")
        val days = (29 downTo 0).map { d.today.minusDays(it.toLong()) }
        fun value(f: JSONObject?): Double? = if (m == Metric.BALANCE) FoodData.num(FoodData.obj(f, "energy"), "balance_kcal") else FoodData.total(f, m.key)
        fun line(f: JSONObject?): Double? = when (m) {
            Metric.KCAL -> FoodData.num(FoodData.obj(f, "energy"), "maintenance_kcal")
            Metric.PROTEIN -> FoodData.num(FoodData.obj(f, "targets"), "protein_g_min")
            Metric.FIBRE -> FoodData.num(FoodData.obj(f, "targets"), "fiber_g_min")
            Metric.SATFAT -> FoodData.num(FoodData.obj(f, "targets"), "satFat_g_max")
            Metric.SUGAR -> FoodData.num(FoodData.obj(f, "targets"), "sugar_g_max")
            Metric.BALANCE -> 0.0
        }
        fun guide(f: JSONObject?): Double? = if (m == Metric.KCAL) FoodData.num(FoodData.obj(f, "energy"), "target_kcal") else null
        val vals = days.map { value(d.figures[it]) }
        val lines = days.map { line(d.figures[it]) }
        val guides = days.map { guide(d.figures[it]) }
        val all = (vals + lines + guides).filterNotNull()
        if (all.isEmpty()) { ui.text(c, "No ${m.label.lowercase()} figures yet", 13f, GymColors.DIM, top = 4) } else {
            val w = c.resources.displayMetrics.widthPixels - ui.dp(60); val h = ui.dp(170)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val cv = Canvas(bmp)
            var lo = if (m == Metric.BALANCE) all.min() else 0.0; val hi = all.max() * 1.05 + 1
            if (m == Metric.KCAL) lo = (all.min() * 0.6)
            fun y(v: Double) = (h * (1 - (v - lo) / (hi - lo))).toFloat().coerceIn(0f, h.toFloat())
            val bw = w / 30f
            val bar = Paint()
            val edge = Paint().apply { style = Paint.Style.STROKE; strokeWidth = ui.dpf(1.5f); color = GymColors.WARN }
            val base = if (m == Metric.BALANCE) y(0.0) else h.toFloat()
            days.forEachIndexed { i, t ->
                val v = vals[i] ?: return@forEachIndexed
                val f = d.figures[t]
                val metKey = when (m) { Metric.KCAL, Metric.BALANCE -> "kcal"; else -> m.key }
                val ok = FoodData.met(f, metKey)
                bar.color = when (ok) { true -> 0xFF4677AA.toInt(); false -> 0xFF9A5A5A.toInt(); null -> 0xFF4A5263.toInt() }
                val top = minOf(y(v), base); val bot = maxOf(y(v), base)
                cv.drawRect(i * bw + 2, top, (i + 1) * bw - 2, bot, bar)
                if (f?.optString("estimate") == "guess") cv.drawRect(i * bw + 2, top, (i + 1) * bw - 2, bot, edge)
            }
            val lp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.TEXT; strokeWidth = ui.dpf(2f) }
            for (i in 1 until 30) { val a = lines[i - 1] ?: continue; val b = lines[i] ?: continue; cv.drawLine((i - 0.5f) * bw, y(a), (i + 0.5f) * bw, y(b), lp) }
            val gp = Paint().apply { color = GymColors.GOOD; strokeWidth = ui.dpf(2.5f) }
            guides.forEachIndexed { i, g -> if (g != null) cv.drawLine(i * bw + 1, y(g), (i + 1) * bw - 1, y(g), gp) }
            // intervals.icu load on its own scale (purple)
            val loads = days.map { d.load[it] }
            val lmax = loads.filterNotNull().maxOrNull()
            if (lmax != null && lmax > 0) {
                val pp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFAA8CFF.toInt(); strokeWidth = ui.dpf(1.5f) }
                fun yl(v: Double) = (h * (1 - 0.85 * v / lmax)).toFloat()
                for (i in 1 until 30) { val a = loads[i - 1] ?: continue; val b = loads[i] ?: continue; cv.drawLine((i - 0.5f) * bw, yl(a), (i + 0.5f) * bw, yl(b), pp) }
            }
            val iv = ImageView(ui.a).apply { setImageBitmap(bmp) }
            // hold and slide: the day's figure (bar), its line (maintenance / minimum / limit), the guide and the load
            Scrubber.attachImage(iv, hold = true) { bx, _ ->
                val i = (bx / bw).toInt().coerceIn(0, 29)
                val f = d.figures[days[i]]
                val dots = ArrayList<Scrubber.Dot>(); val out = mutableListOf(Scrubber.Line(dayName(days[i].toString())))
                val metKey = when (m) { Metric.KCAL, Metric.BALANCE -> "kcal"; else -> m.key }
                val barCol = when (FoodData.met(f, metKey)) { true -> 0xFF6A9BD0.toInt(); false -> 0xFFC07A7A.toInt(); null -> GymColors.DIM }
                val v = vals[i]
                out += Scrubber.Line(if (v == null) "no figure" else (if (m == Metric.BALANCE) signed(v) else n(v)) + " ${m.unit}" +
                    (if (f?.optString("estimate") == "guess") " (Est)" else ""), if (v == null) GymColors.FAINT else barCol)
                lines[i]?.let { lv ->
                    if (m != Metric.BALANCE) { dots += Scrubber.Dot(y(lv), GymColors.TEXT); out += Scrubber.Line(when (m) { Metric.KCAL -> "maintenance"; Metric.PROTEIN, Metric.FIBRE -> "minimum"; else -> "limit" } + " ${n(lv)} ${m.unit}", GymColors.TEXT) }
                }
                guides[i]?.let { gv -> out += Scrubber.Line("guide ${n(gv)} ${m.unit}", GymColors.GOOD) }
                val lmx = loads.filterNotNull().maxOrNull()
                loads[i]?.let { lv -> if (lmx != null && lmx > 0) { dots += Scrubber.Dot((h * (1 - 0.85 * lv / lmx)).toFloat(), 0xFFAA8CFF.toInt()); out += Scrubber.Line("load ${lv.roundToInt()}", 0xFFAA8CFF.toInt()) } }
                Scrubber.Info((i + 0.5f) * bw, dots, out)
            }
            ui.addView(c, iv, top = 8)
            val key = when (m) { Metric.KCAL -> "white: maintenance · green: daily guide · purple: load"; Metric.BALANCE -> "vs Cadence's maintenance · purple: load"
                Metric.PROTEIN, Metric.FIBRE -> "white: Cadence's minimum · purple: load"; else -> "white: Cadence's limit · purple: load" }
            ui.text(c, key, 11.5f, GymColors.FAINT, top = 4)
            val bars = android.text.SpannableStringBuilder()
            fun part(t: String, col: Int) { val st = bars.length; bars.append(t); bars.setSpan(android.text.style.ForegroundColorSpan(col), st, bars.length, 0) }
            part("blue: target met", 0xFF6A9BD0.toInt()); bars.append(" · "); part("red: not met", 0xFFC07A7A.toInt())
            bars.append(" · "); part("amber edge: Est day", GymColors.WARN)
            ui.text(c, "", 11.5f, GymColors.FAINT, top = 2).text = bars
        }
        ui.chipRow(c, Metric.entries.map { ui.chip(it.label, it == m) { pick(it) } }.take(3))
        ui.chipRow(c, Metric.entries.map { ui.chip(it.label, it == m) { pick(it) } }.drop(3))
    }

    fun balance(ui: GymUi, col: LinearLayout, d: Data) {
        val (date, f) = latest(d) ?: return
        val e = FoodData.obj(f, "energy") ?: return
        val c = ui.card(col)
        ui.label(c, "Balance · from Cadence")
        FoodData.num(e, "week_balance_kcal")?.let { ui.row(c, "This week (to ${dayName(date.toString())})", signed(it), if (it <= 0) GymColors.GOOD else GymColors.WARN) }
        val lastWeekEnd = date.minusDays((date.dayOfWeek.value).toLong())
        d.figures[lastWeekEnd]?.let { FoodData.num(FoodData.obj(it, "energy"), "week_balance_kcal") }?.let { ui.row(c, "Last week", signed(it), if (it <= 0) GymColors.GOOD else GymColors.WARN) }
        FoodData.num(e, "month_balance_kcal")?.let { ui.row(c, "This month", signed(it), if (it <= 0) GymColors.GOOD else GymColors.WARN) }
        val ms = d.figures.entries.sortedBy { it.key }.filter { it.key >= d.today.minusDays(30) }.mapNotNull { x -> FoodData.num(FoodData.obj(x.value, "energy"), "maintenance_kcal") }
        if (ms.size >= 2 && ms.first().roundToInt() != ms.last().roundToInt()) ui.text(c, "Maintenance moved ${n(ms.first())} → ${n(ms.last())} in 30 days", 13f, GymColors.DIM, top = 6)
    }

    /** Counts of Cadence's own met / not met: the last 7 days against the 30 before. No new maths. */
    fun trends(ui: GymUi, col: LinearLayout, d: Data) {
        val y = d.today.minusDays(1)
        val recent = (0 until 7).mapNotNull { d.figures[y.minusDays(it.toLong())] }
        val before = (7 until 37).mapNotNull { d.figures[y.minusDays(it.toLong())] }
        if (recent.size < 3) return
        val c = ui.card(col)
        ui.label(c, "Trends · last 7 days", note = "Counts of Cadence's own met / not met for each closed day, the last 7 days against the 30 before.")
        for ((k, label) in listOf("kcal" to "Guide", "protein_g" to "Protein", "fiber_g" to "Fibre", "sugar_g" to "Sugar", "satFat_g" to "Sat fat")) {
            val r = recent.mapNotNull { FoodData.met(it, k) }
            if (r.isEmpty()) continue
            val b = before.mapNotNull { FoodData.met(it, k) }
            val was = if (b.size >= 5) " (was ${(b.count { it } * 7.0 / b.size).roundToInt()} of 7)" else ""
            val share = r.count { it }.toDouble() / r.size
            ui.text(c, "$label met ${r.count { it }} of ${r.size} days$was", 14f, if (share >= 0.8) GymColors.GOOD else if (share >= 0.5) GymColors.WARN else GymColors.BAD, top = 6)
        }
        val hi = recent.filter { FoodData.str(it, "day_type") == "higher" }.mapNotNull { FoodData.total(it, "kcal") }
        val no = recent.filter { FoodData.str(it, "day_type") == "normal" }.mapNotNull { FoodData.total(it, "kcal") }
        if (hi.isNotEmpty() && no.isNotEmpty()) ui.text(c, "Higher-food days ${n(hi.average())} kcal · normal days ${n(no.average())}", 13f, GymColors.DIM, top = 6)
    }

    fun dayDetail(ui: GymUi, c: LinearLayout, day: FoodData.Day, figs: JSONObject?) {
        val f = figs ?: day.raw
        val e = FoodData.obj(f, "energy")
        ui.text(c, listOfNotNull(FoodData.total(f, "kcal")?.let { n(it) + " kcal" }, FoodData.num(e, "target_kcal")?.let { "guide ${n(it)}" },
            FoodData.num(e, "balance_kcal")?.let { signed(it) }, FoodData.str(f, "day_type")).joinToString(" · "), 14f, GymColors.DIM)
        for (meal in FoodData.MEALS) {
            val items = day.entries.filter { it.meal == meal }
            if (items.isEmpty()) continue
            ui.row(c, meal.replaceFirstChar { it.uppercase() } + "  " + day.timeOf(items.first()).toString(), items.sumOf { it.kcal ?: 0.0 }.let { n(it) + " kcal" })
            for (it in items) ui.row(c, "   " + it.hcName, it.kcal?.let { k -> n(k) } ?: "—", GymColors.DIM).also { }
        }
        val partial = FoodData.partial(f)
        if (partial.isNotEmpty()) ui.text(c, "“At least” for ${partial.joinToString { it.substringBefore('_') }}: some foods had no value", 12f, GymColors.FAINT, top = 6)
        metChips(ui, c, f)
    }

    /** The one line at the very bottom of Today (only once Cadence has sent a day). */
    fun todayLine(a: Activity, col: LinearLayout) {
        if (!FoodStore.ever(a)) return
        val y = LocalDate.now().minusDays(1)
        val f = FoodStore.figures(a, y)
        val tv = android.widget.TextView(a).apply {
            textSize = 13f
            val d = a.resources.displayMetrics.density
            setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
            if (f == null) { text = "Food yesterday: not in yet ›"; setTextColor(GymColors.WARN) }
            else {
                val e = FoodData.obj(f, "energy")
                val parts = mutableListOf<String>()
                parts += "Food yesterday " + (FoodData.total(f, "kcal")?.let { n(it) } ?: "—") + (FoodData.num(e, "target_kcal")?.let { " / ${n(it)}" } ?: "")
                FoodData.num(e, "balance_kcal")?.let { parts += signed(it) }
                FoodData.total(f, "protein_g")?.let { p -> parts += "protein ${p.roundToInt()}" + when (FoodData.met(f, "protein_g")) { true -> " ✓"; false -> " ✗"; null -> "" } }
                FoodUi.currentGoal(FoodUi.load(a))?.let { FoodData.str(it, "status") }?.let { parts += "goal: $it" }
                text = parts.joinToString(" · ") + (if (f.optString("estimate") == "guess") " · Est" else "") + " ›"
                setTextColor(GymColors.DIM)
            }
            setOnClickListener { FoodActivity.open(a) }
        }
        col.addView(tv)
    }

    /** From 11:00 (not in quiet hours): one notice when yesterday's food hasn't come from Cadence. */
    fun notifyIfDue(ctx: Context) {
        if (!FoodStore.ever(ctx) || !FoodStore.reminder(ctx)) return
        val now = java.time.LocalTime.now()
        if (now.hour < 11 || QuietHours.isQuiet(now)) return
        val y = LocalDate.now().minusDays(1)
        if (FoodStore.get(ctx, y) != null || FoodStore.reminded(ctx, y)) return
        Notifier.post(ctx, Notifier.DAILY, 121, "${y.format(DateTimeFormatter.ofPattern("EEEE", Locale.getDefault()))}'s food isn't in Health Connect",
            "Close the day in Cadence to send it.", "FOOD")
        FoodStore.markReminded(ctx, y)
    }
}
