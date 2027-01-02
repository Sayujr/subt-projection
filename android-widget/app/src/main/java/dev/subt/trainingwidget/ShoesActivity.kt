package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** Your shoes and their runs as intervals.icu has them, read only, and the miles you want to be told at. */
object ShoesStore {
    private const val PREFS = "shoes"
    private const val K_CACHE = "cache"
    private const val K_AT = "read_at"
    private const val K_CHECKED = "checked"
    /** Followed by the gear id: your number, in miles. */
    const val LIMIT = "at_"
    /** Followed by the gear id: the number the notice went out for. */
    const val TOLD = "told_"

    class Data(val gear: List<Shoes.Gear>, val runs: List<Shoes.RunShoe>, val at: Long) { val pairs by lazy { Shoes.pairs(gear, runs) } }

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---- parsing (tested)

    fun gear(arr: JSONArray): List<Shoes.Gear> = (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        val id = o.optString("id").takeIf { it.isNotEmpty() && it != "null" } ?: return@mapNotNull null
        if (!o.optString("type").startsWith("Shoe", true) || o.optBoolean("component")) return@mapNotNull null
        // "retired" is null or a date
        val retired = !o.isNull("retired") && o.optString("retired").let { it.isNotEmpty() && it != "false" }
        Shoes.Gear(id, if (o.isNull("name")) null else o.optString("name"), if (o.isNull("distance")) null else o.optDouble("distance").takeUnless { it.isNaN() }, retired)
    }

    fun runs(arr: JSONArray): List<Shoes.RunShoe> = (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        if (!o.optString("type").contains("Run", true)) return@mapNotNull null
        val g = o.optJSONObject("gear")?.optString("id")?.takeIf { it.isNotEmpty() && it != "null" } ?: return@mapNotNull null
        val d = runCatching { LocalDate.parse(o.optString("start_date_local").take(10)) }.getOrNull() ?: return@mapNotNull null
        Shoes.RunShoe(o.optString("id"), d, o.optString("name"), g, o.optDouble("distance", 0.0).takeUnless { it.isNaN() } ?: 0.0,
            o.optBoolean("trainer") || o.optString("type").contains("Virtual", true) || o.optString("name").contains("treadmill", true))
    }

    // ---- reading

    fun load(ctx: Context): Data? = runCatching {
        val o = JSONObject(sp(ctx).getString(K_CACHE, null) ?: return@runCatching null)
        Data(gear(o.getJSONArray("gear")), runs(o.getJSONArray("runs")), sp(ctx).getLong(K_AT, 0L))
    }.onFailure { DebugLog.error("shoes: read cache", it) }.getOrNull()

    /** Reads the gear list and which pair each recent run used (about 40 KB). On a background thread. */
    fun fetch(ctx: Context, creds: Credentials): Data {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8"); val today = LocalDate.now()
        val g = JSONArray(IcuHttp.request(creds, "GET", "/athlete/$ath/gear"))
        val r = JSONArray(IcuHttp.request(creds, "GET", "/athlete/$ath/activities?oldest=${today.minusDays(Shoes.DAYS)}&newest=${today.plusDays(1)}" +
            "&fields=id,start_date_local,type,distance,gear,trainer,name"))
        return save(ctx, g, r)
    }

    internal fun save(ctx: Context, gear: JSONArray, runs: JSONArray): Data {
        sp(ctx).edit().putString(K_CACHE, JSONObject().put("gear", gear).put("runs", runs).toString()).putLong(K_AT, System.currentTimeMillis()).apply()
        return load(ctx)!!
    }

    fun limit(ctx: Context, id: String): Int? = sp(ctx).getInt(LIMIT + id, 0).takeIf { it > 0 }
    fun setLimit(ctx: Context, id: String, mi: Int?) = sp(ctx).edit().apply { if (mi == null) remove(LIMIT + id) else putInt(LIMIT + id, mi) }.apply()

    private fun ints(ctx: Context, prefix: String): Map<String, Int> =
        sp(ctx).all.entries.filter { it.key.startsWith(prefix) }.mapNotNull { (k, v) -> (v as? Int)?.let { k.removePrefix(prefix) to it } }.toMap()
    fun limits(ctx: Context) = ints(ctx, LIMIT)
    fun told(ctx: Context) = ints(ctx, TOLD)
    fun setTold(ctx: Context, id: String, mi: Int) = sp(ctx).edit().putInt(TOLD + id, mi).apply()

    fun checkedAt(ctx: Context) = sp(ctx).getLong(K_CHECKED, 0L)
    fun setChecked(ctx: Context, at: Long) = sp(ctx).edit().putLong(K_CHECKED, at).apply()
}

/** One silent notice when a pair passes the miles you set for it. Nothing is read from intervals.icu unless you set a number. */
object ShoesNotify {
    const val NOTIFY_ID = 193
    const val CAT = "shoe_miles"
    private const val EVERY_MS = 12 * 3600_000L

    fun checkIfDue(ctx: Context) {
        if (ShoesStore.limits(ctx).isEmpty() || !NotifySettings.isOn(ctx, NotifySettings.cat(CAT)) || QuietHours.isQuiet(LocalDateTime.now())) return
        val now = System.currentTimeMillis()
        if (now - ShoesStore.checkedAt(ctx) < EVERY_MS) return
        val creds = Prefs.credentials(ctx) ?: return
        ShoesStore.setChecked(ctx, now)
        tell(ctx, ShoesStore.fetch(ctx, creds).pairs)
    }

    /** Sends the notice for pairs newly past their number, once per number. */
    fun tell(ctx: Context, pairs: List<Shoes.Pair>) {
        val limits = ShoesStore.limits(ctx)
        val due = Shoes.toTell(pairs, limits, ShoesStore.told(ctx))
        if (due.isEmpty()) return
        val one = due.singleOrNull()
        val title = one?.let { "${it.name}: past ${limits[it.id]?.let { n -> Fmt.whole(n) }}" } ?: "${due.size} pairs of shoes past your miles"
        val text = one?.let { "${Shoes.miKm(it.meters ?: 0.0)} so far. You asked to be told." } ?: due.joinToString("\n") { "${it.name}: ${Shoes.miKm(it.meters ?: 0.0)}" }
        if (post(ctx, title, text, one?.id)) for (p in due) ShoesStore.setTold(ctx, p.id, limits.getValue(p.id))
    }

    private fun post(ctx: Context, title: String, text: String, gearId: String?): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        if (!runCatching { PhaseStore.notifyAllowed(ctx, NOTIFY_ID) }.getOrDefault(true)) return false
        Notifier.ensureChannels(ctx)
        val open = PendingIntent.getActivity(ctx, NOTIFY_ID * 10, ShoesActivity.intent(ctx, gearId).putExtra(NoticeOrder.EXTRA, NOTIFY_ID).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = android.app.Notification.Builder(ctx, Notifier.channelFor(NOTIFY_ID)).setSmallIcon(R.drawable.ic_notify).setContentTitle(title).setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true)
        return runCatching { if (!NoticeOrder.send(ctx, NOTIFY_ID, n)) return true }.onSuccess { NotifyLog.add(ctx, NOTIFY_ID, title, text, ShoesActivity.intent(ctx, gearId)) }.isSuccess
    }
}

/** A pair's runs as a line: by miles on the pair, or evenly spaced when the miles aren't known. [small]: the list's version, no axes or touch. */
class ShoeLine(ctx: Context, private val pts: List<Shoes.Pt>, private val metric: Shoes.Metric, private val color: Int, private val small: Boolean,
               private val open: (Shoes.RunShoe) -> Unit = {}) : View(ctx) {
    private val dp = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, Ui.XS, resources.displayMetrics); color = GymColors.DIM }
    private val byMiles = pts.isNotEmpty() && pts.all { it.mi != null }
    private val x0 = if (byMiles) pts.first().mi!! else 0.0
    private val x1 = (if (byMiles) pts.last().mi!! else (pts.size - 1).toDouble()).let { if (it <= x0) x0 + 1 else it }
    private val pad = if (pts.isEmpty()) 1.0 else ((pts.maxOf { it.v } - pts.minOf { it.v }) * 0.12).coerceAtLeast(if (metric.decimals == 0) 1.0 else 0.1)
    private val lo = (pts.minOfOrNull { it.v } ?: 0.0) - pad
    private val hi = (pts.maxOfOrNull { it.v } ?: 1.0) + pad
    private val gl get() = if (small) 5 * dp else 38 * dp
    private val gr get() = width - 8 * dp
    private val gt get() = 8 * dp
    private val gb get() = height - if (small) 5 * dp else 18 * dp

    init {
        contentDescription = "${metric.label} at the same power, ${pts.size} runs"
        if (!small) Scrubber.attach(this, hold = true) { x, _ -> scrub(x) }
    }

    private fun x(i: Int) = (gl + (gr - gl) * ((if (byMiles) pts[i].mi!! else i.toDouble()) - x0) / (x1 - x0)).toFloat()
    private fun y(v: Double) = (gb - (gb - gt) * (v - lo) / (hi - lo)).toFloat()
    private fun f(v: Double) = String.format(Locale.US, "%.${metric.decimals}f", v)

    private fun scrub(xf: Float): Scrubber.Info? {
        if (width <= 0 || pts.isEmpty()) return null
        val i = pts.indices.minByOrNull { kotlin.math.abs(x(it) - xf) } ?: return null
        val q = pts[i]
        val day = q.run.date.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.US))
        return Scrubber.Info(x(i), listOf(Scrubber.Dot(y(q.v), color)), listOf(
            Scrubber.Line((q.mi?.let { "${Fmt.whole(it.roundToInt())} · " } ?: "") + "${f(q.v)} ${metric.unit}", color),
            Scrubber.Line("$day · ${q.run.name.take(24)}", GymColors.DIM),
        )) { open(q.run) }
    }

    override fun onDraw(c: Canvas) {
        if (width <= 0 || pts.isEmpty()) return
        if (!small) {
            p.style = Paint.Style.STROKE; p.strokeWidth = 1f; p.color = 0x339AA3B2
            for (k in 0..3) { val v = lo + (hi - lo) * k / 3; c.drawLine(gl, y(v), gr, y(v), p); c.drawText(f(v), 2 * dp, y(v) + 3.5f * dp, t) }
            val a = if (byMiles) Fmt.whole(x0.roundToInt()) else "first runs"; val b = if (byMiles) Fmt.whole(x1.roundToInt()) else "latest runs"
            c.drawText(a, gl, height - 4 * dp, t); c.drawText(b, gr - t.measureText(b), height - 4 * dp, t)
        }
        val path = Path(); pts.indices.forEach { i -> if (i == 0) path.moveTo(x(i), y(pts[i].v)) else path.lineTo(x(i), y(pts[i].v)) }
        p.style = Paint.Style.STROKE; p.color = color; p.strokeWidth = 1.8f * dp; c.drawPath(path, p)
        p.style = Paint.Style.FILL
        for (i in pts.indices) c.drawCircle(x(i), y(pts[i].v), (if (pts.size > 30) 2f else 3f) * dp, p)
    }
}

/** Mechanics › Shoes: every pair with intervals.icu's miles and how your ground time has changed in it; tap one for its graph and "Tell me at". */
class ShoesActivity : Activity() {
    companion object {
        private const val EXTRA_ID = "gear"
        private const val STALE_MS = 10 * 60_000L
        fun intent(ctx: Context, gearId: String? = null): Intent = Intent(ctx, ShoesActivity::class.java).apply { if (gearId != null) putExtra(EXTRA_ID, gearId) }
        fun open(ctx: Context, gearId: String? = null) = ctx.startActivity(intent(ctx, gearId))
        const val ICU_SETTINGS = "https://intervals.icu/settings"
        const val MISSING = "New pairs don't reach intervals.icu on their own. On its connections page, tap \"update gear from Strava\"."
    }

    private lateinit var col: LinearLayout
    private lateinit var ui: GymUi
    private var data: ShoesStore.Data? = null
    private var mech: Map<String, MechMath.Run> = emptyMap()
    private var p0: Double? = null
    private var metric = Shoes.Metric.GROUND
    private var status: String? = null
    private var loading = false
    private var showIdle = false
    private var showRetired = false
    private val gearId get() = intent?.getStringExtra(EXTRA_ID)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col); setContentView(sv)
        data = ShoesStore.load(this)
        useMech(MechStore.load(this))
        // once per opening, never from a redraw
        if (System.currentTimeMillis() - (data?.at ?: 0L) > STALE_MS) refresh()
        render()
    }

    override fun onResume() { super.onResume(); render() }   // "Tell me at" may have changed on the pair's page

    /** The same reference power as the Mechanics page. */
    private fun useMech(d: MechStore.Data?) {
        val all = d?.runs.orEmpty(); val today = LocalDate.now()
        mech = all.associateBy { it.id }
        val recent = MechMath.between(all, today.minusDays(MechMath.BASE_DAYS), today.plusDays(1))
        p0 = MechMath.refPower(recent.filter { it.hasStryd }) ?: MechMath.refPower(recent)
    }

    private fun refresh() {
        if (loading) return
        val creds = Prefs.credentials(this)
        val app = applicationContext
        loading = true; status = "Updating…"
        Thread {
            val r = runCatching { ShoesStore.fetch(app, creds ?: throw IllegalStateException("Connect intervals.icu in Settings.")) }
            runOnUiThread {
                loading = false
                r.onSuccess { data = it; status = null }.onFailure {
                    status = (if (data != null) "Showing saved miles. " else "") + "Couldn't update: ${ErrText.plain(it)}"; DebugLog.error("shoes: read", it) }
                if (!isFinishing) render()
            }
        }.start()
    }

    private fun render() {
        Scrubber.clearSticky()
        col.removeAllViews()
        val pairs = data?.pairs.orEmpty()
        val one = gearId?.let { id -> pairs.firstOrNull { it.id == id } }
        if (one != null) pair(one) else list(pairs)
    }

    private fun statusRow() {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, ui.dp(8)) }
        r.addView(tv(status ?: "Distances are intervals.icu's.", GymColors.DIM, Ui.NOTE), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(tv("⟳ Refresh", GymColors.LINK, Ui.BODY_S).apply {
            minHeight = ui.dp(CardLines.TAP_DP); gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(12), 0, 0, 0); setOnClickListener { refresh(); render() } })
        col.addView(r)
    }

    private fun tv(t: String, color: Int, sp: Float, bold: Boolean = false) = TextView(this).apply {
        text = t; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }

    private fun two(c: LinearLayout, a: TextView, b: TextView, top: Int = 0) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(top), 0, 0) }
        r.addView(a, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(b.apply { setPadding(ui.dp(10), 0, 0, 0) })
        c.addView(r)
    }

    private fun colorOf(k: Shoes.Change.Kind) = when (k) {
        Shoes.Change.Kind.WORSE -> GymColors.WARN; Shoes.Change.Kind.FEW -> GymColors.DIM; else -> GymColors.GOOD }

    // ---------------------------------------------------------------- all pairs

    private fun list(pairs: List<Shoes.Pair>) {
        ui.header(col, "Shoes", "Mechanics › Shoes")
        statusRow()
        if (pairs.isEmpty()) {
            val c = ui.card(col)
            ui.text(c, if (loading) "Reading intervals.icu…" else "No shoes in intervals.icu yet.")
            return
        }
        for (p in Shoes.inUse(pairs)) card(p)
        fold("Not used in the last 5 months", Shoes.idle(pairs), showIdle) { showIdle = !showIdle; render() }
        fold("Retired pairs", Shoes.retired(pairs), showRetired) { showRetired = !showRetired; render() }
    }

    private fun card(p: Shoes.Pair) {
        val c = ui.card(col)
        c.setOnClickListener { open(this, p.id) }
        two(c, tv(p.name, GymColors.TEXT, Ui.LEAD, bold = true), tv(p.miles?.let { "${it.roundToInt()} mi" } ?: "no miles yet", if (p.miles != null) GymColors.TEXT else GymColors.DIM, if (p.miles != null) Ui.TITLE else Ui.BODY_S, bold = p.miles != null))
        two(c, tv(Shoes.runsLine(p, LocalDate.now()), GymColors.DIM, Ui.BODY_S), tv(p.meters?.let { "(${(it / 1000).roundToInt()} km)" } ?: "", GymColors.DIM, Ui.BODY_S), 2)
        val at = ShoesStore.limit(this, p.id)
        if (Shoes.past(p, at)) ui.text(c, "Past your ${Fmt.whole(at!!)}", Ui.BODY_S, GymColors.WARN, bold = true, top = 4)
        val pts = Shoes.points(p, Shoes.Metric.GROUND, mech, p0)
        if (pts.size >= 2) {
            val ch = Shoes.change(p, pts, Shoes.Metric.GROUND)
            two(c, tv("Ground time at the same power", GymColors.DIM, Ui.BODY_S), tv(ch.text, colorOf(ch.kind), Ui.BODY_S, bold = true), 8)
            ui.addView(c, ShoeLine(this, pts, Shoes.Metric.GROUND, colorOf(ch.kind), small = true), ui.dp(52), top = 4)
            two(c, tv("first runs", GymColors.DIM, Ui.LABEL), tv("latest runs", GymColors.DIM, Ui.LABEL))
        }
        if (!p.listed) missing(c)
    }

    /** A pair the runs use but intervals.icu's gear list doesn't have: no name and no miles until it's brought over there. */
    private fun missing(c: LinearLayout) {
        ui.text(c, MISSING, Ui.BODY_S, GymColors.DIM, top = 8)
        ui.text(c, "Open intervals.icu settings ›", Ui.BODY, GymColors.LINK, top = 6).setOnClickListener {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ICU_SETTINGS))) }.onFailure { ui.toast("No browser found") } }
    }

    private fun fold(title: String, l: List<Shoes.Pair>, open: Boolean, toggle: () -> Unit) {
        if (l.isEmpty()) return
        ui.text(col, "$title (${l.size}) ${if (open) "▴" else "▾"}", Ui.BODY, GymColors.LINK, top = 6).apply {
            minHeight = ui.dp(CardLines.TAP_DP); gravity = Gravity.CENTER_VERTICAL; setOnClickListener { toggle() } }
        if (!open) return
        val c = ui.card(col)
        for (p in l) ui.row(c, p.name, p.meters?.let { Shoes.miKm(it) } ?: "no miles", GymColors.TEXT)
    }

    // ---------------------------------------------------------------- one pair

    private fun pair(p: Shoes.Pair) {
        ui.header(col, p.name, listOfNotNull(p.meters?.let { Shoes.miKm(it) }, Shoes.runsLine(p, LocalDate.now())).joinToString(" · "))
        statusRow()
        if (!p.listed) missing(ui.card(col))
        val c = ui.card(col)
        ui.text(c, "${metric.label} at the same power" + if (p.odometer() != null) ", by miles" else "", Ui.LEAD, bold = true)
        ui.chipRow(c, Shoes.Metric.entries.map { m -> ui.chip(m.label, m == metric) { metric = m; render() } })
        val pts = Shoes.points(p, metric, mech, p0)
        val w = p0?.roundToInt()
        if (pts.size < 2) ui.text(c, if (mech.isEmpty()) "Open Mechanics once to read your runs' Stryd data." else "Fewer than 2 runs in this pair have it at $w W yet.", Ui.BODY_S, GymColors.DIM, top = 8)
        else {
            val ch = Shoes.change(p, pts, metric)
            ui.text(c, ch.text.replaceFirstChar { it.uppercase() }, Ui.BODY, colorOf(ch.kind), bold = true, top = 8)
            ui.addView(c, ShoeLine(this, pts, metric, colorOf(ch.kind), small = false) { WorkoutActivity.open(this, it.id, it.name) }, ui.dp(180), top = 6)
            ui.text(c, "Each dot is a run at about $w W. Hold and slide to pick one, tap its label to open the run.", Ui.NOTE, GymColors.DIM, top = 4)
        }
        tellMe(p)
        val k = ui.card(col)
        ui.text(k, "What this can and can't say", Ui.LEAD, bold = true)
        ui.text(k, "A slow change can also come from tired legs, hills or heat. Compare it with your other pairs over the same weeks.", Ui.BODY_S, GymColors.DIM, top = 2)
        ui.text(k, "The change compares the first 5 runs here with the last 5.", Ui.BODY_S, GymColors.DIM, top = 4)
    }

    private fun tellMe(p: Shoes.Pair) {
        val c = ui.card(col)
        ui.text(c, "Tell me at", Ui.LEAD, bold = true)
        if (p.miles == null) { ui.text(c, "Works once intervals.icu has this pair's miles.", Ui.BODY_S, GymColors.DIM, top = 2); return }
        val at = ShoesStore.limit(this, p.id)
        fun set(mi: Int?) { ShoesStore.setLimit(this, p.id, mi); render() }
        val f = FlowRow(this, ui.dp(6))
        ui.addView(c, f, top = 8)
        f.addView(ui.chip("Off", at == null) { set(null) })
        for (n in Shoes.LIMITS) f.addView(ui.chip(Fmt.whole(n), at == n) { set(n) })
        f.addView(ui.chip(if (at != null && at !in Shoes.LIMITS) Fmt.whole(at) else "Other", at != null && at !in Shoes.LIMITS) { askMiles(at) { set(it) } })
        ui.text(c, if (Shoes.past(p, at)) "Past your ${Fmt.whole(at!!)}." else "Your own number, for this pair. One silent notice, then one line on its card.", Ui.BODY_S,
            if (Shoes.past(p, at)) GymColors.WARN else GymColors.DIM, top = 8)
    }

    private fun askMiles(now: Int?, onMiles: (Int) -> Unit) {
        val et = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; isSingleLine = true; hint = "Miles, e.g. 350"; now?.let { setText(it.toString()); setSelection(text.length) } }
        val box = LinearLayout(this).apply { setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0); addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        AlertDialog.Builder(this).setTitle("Tell me at (miles)").setView(box)
            .setPositiveButton("Save") { _, _ -> et.text.toString().toIntOrNull()?.takeIf { it in 1..3000 }?.let(onMiles) ?: ui.toast("Type miles from 1 to 3000") }
            .setNegativeButton("Cancel", null).show()
    }
}
