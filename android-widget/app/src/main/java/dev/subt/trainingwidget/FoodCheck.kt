package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Mass
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.time.LocalDate
import java.time.Period
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Food check, pure: per day, intervals.icu's food fields against Health Connect's nutrition total and Cadence's day totals.
 * No limits: any number (either way) can be used, or your own typed. What you confirm goes to intervals.icu and (when allowed) Health Connect.
 */
object FoodCheck {
    const val DAYS = 14
    const val DOUBLED_RATIO = 1.7

    enum class F(val label: String, val icu: String, val cad: String, val minDiff: Double) {
        KCAL("kcal", "kcalConsumed", "kcal", 100.0), CARBS("Carbs", "carbohydrates", "carbs_g", 5.0),
        PROTEIN("Protein", "protein", "protein_g", 5.0), FAT("Fat", "fatTotal", "fat_g", 5.0),
    }

    data class Day(val date: LocalDate, val icu: Map<F, Double>, val hc: Map<F, Double>, val cad: Map<F, Double>) {
        /** intervals.icu disagrees with Cadence or Health Connect (or is empty while one of them has food). */
        val off: Boolean get() = F.entries.any { f ->
            val i = icu[f]
            listOfNotNull(cad[f], hc[f]).any { o -> i == null || differs(i, o, f) }
        }
        /** Health Connect about twice Cadence: the same food counted twice. */
        val doubled: Boolean get() = (hc[F.KCAL] ?: 0.0) >= DOUBLED_RATIO * (cad[F.KCAL] ?: Double.MAX_VALUE)
    }

    fun differs(a: Double?, b: Double?, f: F): Boolean {
        if (a == null || b == null) return false
        val d = abs(a - b)
        return d >= f.minDiff && d >= 0.05 * maxOf(a, b)
    }

    fun fmt(f: F, v: Double?): String = when {
        v == null -> "—"
        f == F.KCAL -> String.format(Locale.US, "%,d", v.roundToInt())
        else -> "${v.roundToInt()} g"
    }

    fun ok(f: F, v: Double?): Boolean = v != null && v >= 0 && v <= if (f == F.KCAL) 20000.0 else 2000.0

    private fun r1(v: Double) = (v * 10).roundToInt() / 10.0

    /** The intervals.icu wellness body for [vals] (only those fields). */
    fun body(vals: Map<F, Double>): JSONObject = JSONObject().apply {
        for ((f, v) in vals) put(f.icu, if (f == F.KCAL) v.roundToInt() else r1(v))
    }

    /** The same fields as they are now in intervals.icu (null when empty), for Undo. */
    fun before(icu: Map<F, Double>, fields: Set<F>): JSONObject = JSONObject().apply {
        for (f in fields) put(f.icu, icu[f]?.let { if (f == F.KCAL) it.roundToInt() else r1(it) } ?: JSONObject.NULL)
    }

    fun fromIcu(o: JSONObject?): Map<F, Double> = F.entries.mapNotNull { f ->
        o?.takeIf { it.has(f.icu) && !it.isNull(f.icu) }?.optDouble(f.icu)?.takeUnless { it.isNaN() }?.let { f to it }
    }.toMap()

    fun fromCadence(food: JSONObject?): Map<F, Double> = F.entries.mapNotNull { f -> FoodData.total(food, f.cad)?.let { f to it } }.toMap()
}

/**
 * The day total you confirmed, into Health Connect: this app's Cadence records for the day are replaced by one NutritionRecord over the
 * day (`clientRecordId = tt-food-<date>`). Other apps' records can't be changed; with Training Today first in Health Connect's nutrition
 * priority its total follows. Undo deletes it and writes Cadence's records back. A new Cadence share for the day replaces it.
 */
object FoodCheckHc {
    fun cid(date: LocalDate) = "tt-food-$date"

    fun write(ctx: Context, date: LocalDate, vals: Map<FoodCheck.F, Double>, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (!FoodHc.granted(ctx)) return false
        FoodHc.restore(ctx, date, null)
        runBlocking {
            val client = HealthConnectClient.getOrCreate(ctx)
            client.deleteRecords(NutritionRecord::class, recordIdsList = emptyList(), clientRecordIdsList = listOf(cid(date)))
            val start = date.atStartOfDay(zone); val end = date.plusDays(1).atStartOfDay(zone).minusSeconds(1)
            client.insertRecords(listOf(NutritionRecord(
                startTime = start.toInstant(), startZoneOffset = start.offset, endTime = end.toInstant(), endZoneOffset = end.offset,
                energy = vals[FoodCheck.F.KCAL]?.let { Energy.kilocalories(it) },
                totalCarbohydrate = vals[FoodCheck.F.CARBS]?.let { Mass.grams(it) },
                protein = vals[FoodCheck.F.PROTEIN]?.let { Mass.grams(it) },
                totalFat = vals[FoodCheck.F.FAT]?.let { Mass.grams(it) },
                name = "Day total (confirmed in Training Today)",
                metadata = Metadata(clientRecordId = cid(date), clientRecordVersion = System.currentTimeMillis(), recordingMethod = Metadata.RECORDING_METHOD_MANUAL_ENTRY),
            )))
        }
        return true
    }

    /** Deletes the confirmed total and puts Cadence's own records back (when the app had written them). */
    fun undo(ctx: Context, date: LocalDate) {
        if (!FoodHc.granted(ctx)) return
        runBlocking { HealthConnectClient.getOrCreate(ctx).deleteRecords(NutritionRecord::class, recordIdsList = emptyList(), clientRecordIdsList = listOf(cid(date))) }
        val k = FoodStore.get(ctx, date) ?: return
        val day = (k.food?.let { FoodData.one(it) } as? FoodData.Parsed.Ok)?.day ?: return
        if (k.ids.isNotEmpty() && k.skippedFor == null) FoodHc.write(ctx, day)
    }

    /** Health Connect's nutrition totals per day (all apps, its priority). */
    fun totals(ctx: Context, from: LocalDate, to: LocalDate): Map<LocalDate, Map<FoodCheck.F, Double>> = runBlocking {
        val client = HealthConnectClient.getOrCreate(ctx)
        val res = client.aggregateGroupByPeriod(AggregateGroupByPeriodRequest(
            setOf(NutritionRecord.ENERGY_TOTAL, NutritionRecord.TOTAL_CARBOHYDRATE_TOTAL, NutritionRecord.PROTEIN_TOTAL, NutritionRecord.TOTAL_FAT_TOTAL),
            TimeRangeFilter.between(from.atStartOfDay(), to.plusDays(1).atStartOfDay()), Period.ofDays(1)))
        res.associate { g ->
            g.startTime.toLocalDate() to listOfNotNull(
                g.result[NutritionRecord.ENERGY_TOTAL]?.let { FoodCheck.F.KCAL to it.inKilocalories },
                g.result[NutritionRecord.TOTAL_CARBOHYDRATE_TOTAL]?.let { FoodCheck.F.CARBS to it.inGrams },
                g.result[NutritionRecord.PROTEIN_TOTAL]?.let { FoodCheck.F.PROTEIN to it.inGrams },
                g.result[NutritionRecord.TOTAL_FAT_TOTAL]?.let { FoodCheck.F.FAT to it.inGrams },
            ).filter { it.second > 0 }.toMap()
        }.filterValues { it.isNotEmpty() }
    }
}

/** The food check on the phone: reads the three sources, writes what you confirm (your tap only), Undo. */
object FoodCheckRun {
    @Volatile var days: List<FoodCheck.Day> = emptyList()
    @Volatile var error: String? = null
    @Volatile private var loadedAt = 0L
    @Volatile private var busy = false

    fun load(ctx: Context, today: LocalDate = LocalDate.now()): List<FoodCheck.Day> {
        val from = today.minusDays(FoodCheck.DAYS.toLong() - 1)
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        val icu = IcuApi(creds).fetchWellnessRange(from, today).associate { it.optString("id") to FoodCheck.fromIcu(it) }
        val hc = if (FoodHc.granted(ctx)) runCatching { FoodCheckHc.totals(ctx, from, today) }.getOrDefault(emptyMap()) else emptyMap()
        val out = ArrayList<FoodCheck.Day>()
        var d = today
        while (!d.isBefore(from)) {
            val cad = FoodCheck.fromCadence(FoodStore.get(ctx, d)?.food)
            val day = FoodCheck.Day(d, icu[d.toString()].orEmpty(), hc[d].orEmpty(), cad)
            if (day.icu.isNotEmpty() || day.hc.isNotEmpty() || day.cad.isNotEmpty()) out += day
            d = d.minusDays(1)
        }
        return out
    }

    fun refreshAsync(a: Activity, force: Boolean = false, done: () -> Unit) {
        if (busy || (!force && System.currentTimeMillis() - loadedAt < 5 * 60_000L)) return
        busy = true
        val app = a.applicationContext
        Thread {
            try { days = load(app); error = null } catch (e: Exception) { error = ErrText.shown("FoodCheck", e) } finally { busy = false; loadedAt = System.currentTimeMillis() }
            a.runOnUiThread { if (!a.isFinishing) done() }
        }.start()
    }

    /** The food check's standing write for [date], if any. */
    fun fix(ctx: Context, date: LocalDate): FixLog.Rec? = FixLog.all(ctx).lastOrNull {
        it.why == FixLog.Why.FOOD && it.kind == FixLog.Kind.WELLNESS && it.date == date.toString() && !it.undone && !it.pending && it.batch == "foodcheck"
    }

    /** Writes [vals] for [date] to intervals.icu (only those fields, old values kept), then Health Connect when allowed. Blocking; on a tap only. */
    fun use(ctx: Context, day: FoodCheck.Day, vals: Map<FoodCheck.F, Double>, source: String): Boolean {
        if (PreviewStore.active(ctx)) throw IllegalStateException(PreviewStore.NOTHING_SAVED)
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        val date = day.date
        IcuWriteLock.hold {
            val api = IcuApi(creds)
            val cur = FoodCheck.fromIcu(api.fetchWellnessDay(date.toString()))
            val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date.toString(), FixLog.Why.FOOD, FixLog.Kind.WELLNESS, date.toString(),
                "Food check · $source · ${Gym.dayLabel(date)}", FoodCheck.before(cur, vals.keys), FoodCheck.body(vals), batch = "foodcheck")
            FixWrite.recorded(ctx, rec) { api.updateWellness(date.toString(), FoodCheck.body(vals)) }
            DebugLog.decision(ctx, "food check: $date ${vals.keys} from $source (tap)")
        }
        // Health Connect gets the whole day: what you confirmed, the rest from intervals.icu as it now stands
        val full = FoodCheck.F.entries.mapNotNull { f -> (vals[f] ?: day.icu[f])?.let { f to it } }.toMap()
        return runCatching { FoodCheckHc.write(ctx, date, full) }.onFailure { DebugLog.error("food check: Health Connect $date", it) }.getOrDefault(false)
    }

    fun undo(ctx: Context, rec: FixLog.Rec) {
        if (PreviewStore.active(ctx)) throw IllegalStateException(PreviewStore.NOTHING_SAVED)
        IcuWriteLock.hold { FixLog.undo(ctx, rec) }
        runCatching { FoodCheckHc.undo(ctx, LocalDate.parse(rec.date)) }.onFailure { DebugLog.error("food check: Health Connect undo ${rec.date}", it) }
    }
}

/** The food check card (a section of the Food page). */
object FoodCheckUi {
    @Volatile var showAll = false

    private fun cell(ui: GymUi, t: String, color: Int, bold: Boolean = false, sp: Float = 14f) = TextView(ui.a).apply {
        text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color); maxLines = 1; gravity = Gravity.END
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun tap(ui: GymUi, t: String, color: Int, onClick: () -> Unit) = cell(ui, t, color).apply {
        paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG; setOnClickListener { onClick() }
    }

    private fun pill(ui: GymUi, t: String, onClick: () -> Unit) = LinearLayout(ui.a).apply {
        gravity = Gravity.END
        addView(TextView(ui.a).apply {
            text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(GymColors.GOOD); maxLines = 1
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable().apply { cornerRadius = ui.dp(14).toFloat(); setColor(0xFF163C2A.toInt()); setStroke(ui.dp(1), GymColors.GOOD) }
            setPadding(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3)); setOnClickListener { onClick() }
        })
    }

    private fun line(parent: LinearLayout, ui: GymUi, vararg v: Pair<View, Float>) {
        val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(4), 0, ui.dp(4)) }
        for ((view, w) in v) r.addView(view, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w))
        parent.addView(r)
    }

    private fun left(ui: GymUi, t: String, color: Int, sp: Float = 14f) = cell(ui, t, color, sp = sp).apply { gravity = Gravity.START }

    fun card(a: Activity, ui: GymUi, col: LinearLayout, onChange: () -> Unit) {
        FoodCheckRun.refreshAsync(a) { onChange() }
        val days = FoodCheckRun.days
        val c = ui.card(col)
        ui.label(c, "Food check · 3 sources", "intervals.icu's food fields against Health Connect's nutrition total (all apps) and Cadence's day totals, last " +
            "${FoodCheck.DAYS} days. A day is off when kcal differs by 100+ and 5%+ (grams: 5+ and 5%+). Tap any number to use it, or intervals.icu's to type your own: " +
            "higher or lower, your call. What you confirm goes to intervals.icu and, when allowed, to Health Connect as this app's day total " +
            "(put Training Today first in Health Connect › Nutrition › App priority so its total follows).")
        FoodCheckRun.error?.let { ui.text(c, "Couldn't read: $it", 13f, GymColors.WARN, top = 4) }
        if (days.isEmpty()) { ui.text(c, if (FoodCheckRun.error == null) "Reading…" else "Nothing to compare yet.", 13.5f, GymColors.DIM, top = 4); return }
        val off = days.filter { it.off && FoodCheckRun.fix(a, it.date) == null }
        ui.text(c, when (off.size) { 0 -> "All match ✓"; 1 -> "1 day doesn't match"; else -> "${off.size} days don't match" }, 20f,
            if (off.isEmpty()) GymColors.GOOD else GymColors.WARN, bold = true, top = 4)
        ui.text(c, "Tap a number to use it, or intervals.icu's to type your own. Undo any time.", 12.5f, GymColors.FAINT, top = 2)
        line(c, ui, left(ui, "Day", GymColors.FAINT, 12f) to 1.25f, cell(ui, "intervals.icu", GymColors.FAINT, sp = 12f) to 1f,
            cell(ui, "Health C.", GymColors.FAINT, sp = 12f) to 1f, cell(ui, "Cadence", GymColors.FAINT, sp = 12f) to 1f)
        var folded = 0
        for (d in days) {
            val fix = FoodCheckRun.fix(a, d.date)
            if (!showAll && !d.off && fix == null) { folded++; continue }
            c.addView(View(a).apply { setBackgroundColor(0xFF2C3240.toInt()) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
            day(a, ui, c, d, fix, onChange)
        }
        if (folded > 0 || showAll) ui.text(c, if (showAll) "Show fewer ‹" else "… $folded more day${if (folded == 1) "" else "s"} that match · Show all ›", 13f, GymColors.DIM, top = 8)
            .setOnClickListener { showAll = !showAll; onChange() }
    }

    private fun day(a: Activity, ui: GymUi, c: LinearLayout, d: FoodCheck.Day, fix: FixLog.Rec?, onChange: () -> Unit) {
        val name = FoodUi.dayName(d.date.toString())
        if (fix != null) {
            val was = fix.before?.optDouble(FoodCheck.F.KCAL.icu)?.takeUnless { it.isNaN() }
            line(c, ui, left(ui, "$name kcal", GymColors.TEXT) to 1.25f,
                cell(ui, FoodCheck.fmt(FoodCheck.F.KCAL, was), GymColors.FAINT).apply { paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG } to 1f,
                cell(ui, FoodCheck.fmt(FoodCheck.F.KCAL, d.hc[FoodCheck.F.KCAL]), GymColors.DIM) to 1f,
                cell(ui, "${FoodCheck.fmt(FoodCheck.F.KCAL, d.icu[FoodCheck.F.KCAL])} ✓", GymColors.GOOD, true) to 1f)
            val src = fix.title.removePrefix("Food check · ").substringBefore(" · ")
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, ui.dp(6)) }
            r.addView(left(ui, "Set from $src · ", GymColors.FAINT, 12f))
            r.addView(left(ui, "Undo", GymColors.LINK, 12.5f).apply { setOnClickListener { undo(a, ui, fix, onChange) } })
            c.addView(r)
            val hcK = d.hc[FoodCheck.F.KCAL]; val icuK = d.icu[FoodCheck.F.KCAL]
            if (hcK != null && icuK != null && FoodCheck.differs(hcK, icuK, FoodCheck.F.KCAL) && FoodHc.granted(a))
                ui.text(c, "Health Connect still shows ${FoodCheck.fmt(FoodCheck.F.KCAL, hcK)}: put Training Today first in Health Connect › Nutrition › App priority", 12f, GymColors.WARN)
            return
        }
        val fields = if (d.off) FoodCheck.F.entries else listOf(FoodCheck.F.KCAL)
        for ((i, f) in fields.withIndex()) {
            val iv = d.icu[f]; val hv = d.hc[f]; val cv = d.cad[f]
            val dayCell = left(ui, if (i == 0) "$name  ${f.label}" else "   ${f.label}", if (i == 0) GymColors.TEXT else GymColors.DIM, if (i == 0) 14f else 13f)
            val icuCell = tap(ui, FoodCheck.fmt(f, iv), if (d.off) GymColors.TEXT else GymColors.DIM) { type(a, ui, d, onChange) }
            val hcCell: View = when {
                hv == null -> cell(ui, "—", GymColors.FAINT)
                !d.off -> cell(ui, FoodCheck.fmt(f, hv), GymColors.DIM)
                else -> tap(ui, FoodCheck.fmt(f, hv), if (d.doubled) GymColors.BAD else GymColors.TEXT) { confirm(a, ui, d, mapOf(f to hv), "Health Connect", onChange) }
            }
            val cadCell: View = when {
                cv == null -> cell(ui, if (i == 0) "none" else "", GymColors.WARN, sp = 13f)
                !d.off -> cell(ui, FoodCheck.fmt(f, cv), GymColors.DIM)
                else -> pill(ui, FoodCheck.fmt(f, cv)) { confirm(a, ui, d, mapOf(f to cv), "Cadence", onChange) }
            }
            line(c, ui, dayCell to 1.25f, icuCell to 1f, hcCell to 1f, cadCell to 1f)
        }
        if (!d.off) return
        if (d.doubled) ui.text(c, "Health Connect ≈ 2× Cadence: food counted twice", 12f, GymColors.BAD)
        val links = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(2), 0, ui.dp(8)) }
        if (d.cad.isNotEmpty()) links.addView(left(ui, "Use all Cadence ›   ", GymColors.LINK, 13f).apply { setOnClickListener { confirm(a, ui, d, d.cad, "Cadence", onChange) } })
        if (d.hc.isNotEmpty()) links.addView(left(ui, "Use all Health Connect ›", GymColors.LINK, 13f).apply { setOnClickListener { confirm(a, ui, d, d.hc, "Health Connect", onChange) } })
        c.addView(links)
    }

    private fun confirm(a: Activity, ui: GymUi, d: FoodCheck.Day, vals: Map<FoodCheck.F, Double>, source: String, onChange: () -> Unit) {
        if (PreviewStore.active(a)) { ui.toast(PreviewStore.NOTHING_SAVED); return }
        AlertDialog.Builder(a).setTitle("Use $source for ${FoodUi.dayName(d.date.toString())}?")
            .setMessage(vals.entries.joinToString("\n") { (f, v) -> "${f.label}: ${FoodCheck.fmt(f, d.icu[f])} → ${FoodCheck.fmt(f, v)}" } +
                "\n\nWrites only these fields in intervals.icu" + (if (FoodHc.granted(a)) " and the day's total in Health Connect" else "") + ". Undo puts the old numbers back.")
            .setPositiveButton("Write") { _, _ -> run(a, ui, onChange) { FoodCheckRun.use(a, d, vals, source) } }
            .setNegativeButton("Cancel", null).show()
    }

    /** Type your own day: the four fields, prefilled with Cadence's (else intervals.icu's). Any numbers. */
    private fun type(a: Activity, ui: GymUi, d: FoodCheck.Day, onChange: () -> Unit) {
        if (PreviewStore.active(a)) { ui.toast(PreviewStore.NOTHING_SAVED); return }
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0) }
        val ets = FoodCheck.F.entries.associateWith { f ->
            val et = EditText(a).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL; setTextColor(GymColors.TEXT)
                hint = if (f == FoodCheck.F.KCAL) "kcal" else "${f.label} g"
                (d.cad[f] ?: d.icu[f])?.let { setText(it.roundToInt().toString()) }
            }
            box.addView(left(ui, if (f == FoodCheck.F.KCAL) "kcal" else "${f.label} (g)", GymColors.DIM, 12.5f))
            box.addView(et); et
        }
        AlertDialog.Builder(a).setTitle("Food for ${FoodUi.dayName(d.date.toString())}")
            .setMessage("Type the right numbers for that day. They go to intervals.icu (and Health Connect when allowed). Undo puts the old ones back.")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val vals = ets.mapNotNull { (f, et) -> et.text.toString().trim().replace(",", "").toDoubleOrNull()?.let { f to it } }.toMap()
                if (vals.isEmpty() || vals.any { (f, v) -> !FoodCheck.ok(f, v) }) ui.toast("Type real numbers")
                else run(a, ui, onChange) { FoodCheckRun.use(a, d, vals, "you") }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun undo(a: Activity, ui: GymUi, rec: FixLog.Rec, onChange: () -> Unit) {
        if (PreviewStore.active(a)) { ui.toast(PreviewStore.NOTHING_SAVED); return }
        Thread {
            val r = runCatching { FoodCheckRun.undo(a, rec) }
            a.runOnUiThread {
                ui.toast(r.exceptionOrNull()?.let { "Not undone: ${ErrText.shown("FoodCheck", it)}" } ?: "Old numbers put back")
                FoodCheckRun.refreshAsync(a, force = true) { onChange() }; onChange()
            }
        }.start()
    }

    private fun run(a: Activity, ui: GymUi, onChange: () -> Unit, work: () -> Boolean) {
        Thread {
            val r = runCatching { work() }
            a.runOnUiThread {
                ui.toast(r.exceptionOrNull()?.let { "Not written: ${ErrText.shown("FoodCheck", it)}" }
                    ?: if (r.getOrDefault(false)) "Written to intervals.icu and Health Connect · Undo any time" else "Written to intervals.icu · Undo any time")
                FoodCheckRun.refreshAsync(a, force = true) { onChange() }; onChange()
            }
        }.start()
    }
}
