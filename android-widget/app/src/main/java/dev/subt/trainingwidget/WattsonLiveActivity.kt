package dev.subt.trainingwidget

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * The live screen: glanceable while running, shown over the lock screen. Huge real-time power, the band, time left, HR / cadence /
 * pace, the step strip (tap a block: "Where are you?"), ◀ Step / Talk / Step ▶, the auto-jump banner with Undo, and the last coach line.
 * Everything comes from the service's state broadcast; buttons send intents back to it.
 *
 * Battery: the screen stays on only for 60 s after the last touch (any touch keeps it on again); while open, the screen asks the service
 * for per-second updates ([WattsonService.view]) and stops asking when it closes.
 */
class WattsonLiveActivity : Activity() {
    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, WattsonLiveActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP); if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        private const val AMBER = 0xFFFFC53D.toInt()
        private const val BG = 0xFF0E1117.toInt()
        /** The screen may sleep this long after the last touch. */
        const val AWAKE_MS = 60_000L
        private const val WHO = "live"
        private const val PREFS = "wattson_live"
        private const val K_HINT = "screen_hint_shown"

        fun pace(mps: Double?): String {
            if (mps == null || mps < 0.5) return "–"
            val s = (Fmt.M_PER_MI / mps).roundToInt()
            return "${s / 60}:${"%02d".format(s % 60)}"
        }
        fun clock(sec: Int): String { val s = sec.coerceAtLeast(0); return if (s >= 3600) "${s / 3600}:${"%02d".format(s % 3600 / 60)}:${"%02d".format(s % 60)}" else "${s / 60}:${"%02d".format(s % 60)}" }
    }

    private lateinit var ui: GymUi
    private lateinit var title: TextView
    private lateinit var strip: StepStrip
    private lateinit var power: TextView
    private lateinit var powerCap: TextView
    private lateinit var band: BandBar
    private lateinit var left: TextView
    private lateinit var stats: LinearLayout
    private lateinit var raceInfo: TextView
    private lateinit var banner: LinearLayout
    private lateinit var bannerText: TextView
    private lateinit var line: TextView
    private lateinit var talkBtn: TextView
    private var snap: WattsonSnapshot? = null
    private var bannerFor: WJump? = null
    private var dismissedJump: WJump? = null
    private var talkIdle = false
    private var lastRecvAt = 0L
    private var hint: TextView? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val sleepR = Runnable { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val s = runCatching { WattsonSnapshot.fromJson(JSONObject(i.getStringExtra("json") ?: return)) }.getOrNull() ?: return
            WattsonLive.update(s)
            talkIdle = i.getBooleanExtra(WattsonService.EXTRA_TALK_IDLE, false)
            // per-second updates stopped (the service restarted, or the screen opened before the run's first state): ask again
            val now = System.currentTimeMillis()
            if (lastRecvAt == 0L || now - lastRecvAt > 3_000L) WattsonService.view(this@WattsonLiveActivity, WHO, true)
            lastRecvAt = now
            show(s)
        }
    }

    /** Keeps the screen on for [AWAKE_MS] from now. */
    private fun stayAwake() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        main.removeCallbacks(sleepR)
        main.postDelayed(sleepR, AWAKE_MS)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) stayAwake()
        return super.dispatchTouchEvent(ev)
    }

    /** Once ever: "Screen sleeps after 60 s · tap to keep on" (gone after 10 s). */
    private fun showHintOnce() {
        val sp = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (sp.getBoolean(K_HINT, false)) return
        sp.edit().putBoolean(K_HINT, true).apply()
        hint?.visibility = View.VISIBLE
        main.postDelayed({ hint?.visibility = View.GONE }, 10_000L)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        ui = GymUi(this)
        build()
        WattsonLive.current()?.let { show(it) }
        showHintOnce()
    }

    override fun onStart() {
        super.onStart()
        stayAwake()
        lastRecvAt = 0L
        ContextCompat.registerReceiver(this, receiver, IntentFilter(WattsonLink.ACTION_STATE), ContextCompat.RECEIVER_NOT_EXPORTED)
        WattsonService.view(this, WHO, true)
    }

    override fun onStop() {
        super.onStop()
        main.removeCallbacks(sleepR)
        runCatching { unregisterReceiver(receiver) }
        WattsonService.view(this, WHO, false)
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun tv(sp: Float, color: Int = GymColors.TEXT, bold: Boolean = false) = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color); if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun build() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG); setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(14)); fitsSystemWindows = true }
        // top: step title and End
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        title = tv(18f, bold = true).apply { maxLines = 1 }
        top.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(tv(15f, GymColors.BAD, bold = true).apply {
            text = "End"; setPadding(ui.dp(14), ui.dp(8), ui.dp(4), ui.dp(8))
            setOnClickListener { confirmEnd() }
        })
        root.addView(top)
        hint = tv(12f, GymColors.DIM).apply { text = "Screen sleeps after 60 s · tap to keep on"; gravity = Gravity.CENTER; visibility = View.GONE }
        root.addView(hint, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(2) })
        strip = StepStrip(this) { i -> whereAreYou(i) }
        root.addView(strip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(34)).apply { topMargin = ui.dp(8) })
        // auto-jump banner
        banner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE; setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8))
            background = GradientDrawable().apply { cornerRadius = ui.dp(10).toFloat(); setColor(0xFF3A2E10.toInt()); setStroke(ui.dp(1), AMBER) }
        }
        bannerText = tv(14f, AMBER)
        banner.addView(bannerText)
        val bb = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(6), 0, 0) }
        bb.addView(tv(15f, GymColors.TEXT, bold = true).apply { text = "Undo"; setPadding(0, ui.dp(4), ui.dp(24), ui.dp(4)); setOnClickListener { send(WattsonLink.ACTION_UNDO_JUMP); hideBanner() } })
        bb.addView(tv(15f, GymColors.LINK).apply { text = "Fix manually"; setPadding(0, ui.dp(4), 0, ui.dp(4)); setOnClickListener { hideBanner(); whereAreYou(snap?.step ?: 0) } })
        banner.addView(bb)
        root.addView(banner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
        // power
        power = tv(110f, GymColors.TEXT, bold = true).apply { gravity = Gravity.CENTER; text = "–"; includeFontPadding = false }
        root.addView(power, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        powerCap = tv(14f, GymColors.DIM).apply { gravity = Gravity.CENTER; text = "W real-time" }
        root.addView(powerCap)
        band = BandBar(this)
        root.addView(band, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(26)).apply { topMargin = ui.dp(8) })
        left = tv(44f, GymColors.TEXT, bold = true).apply { gravity = Gravity.CENTER; text = "–" }
        root.addView(left, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(6) })
        raceInfo = tv(14f, GymColors.DIM).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        root.addView(raceInfo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(4) })
        stats = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(stats, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(6) })
        line = tv(15f, GymColors.DIM).apply { gravity = Gravity.CENTER; maxLines = 2 }
        root.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
        // buttons
        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun big(t: String, onClick: () -> Unit) = tv(17f, GymColors.TEXT, bold = true).apply {
            text = t; gravity = Gravity.CENTER; setPadding(0, ui.dp(16), 0, ui.dp(16)); setBackgroundResource(R.drawable.input_bg); setOnClickListener { onClick() }
        }
        val lp = { LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(4); marginEnd = ui.dp(4) } }
        btns.addView(big("◀ Step") { send(WattsonLink.ACTION_STEP_BACK) }, lp())
        talkBtn = big("Talk") { talk() }
        btns.addView(talkBtn, lp())
        btns.addView(big("Step ▶") { send(WattsonLink.ACTION_STEP_NEXT) }, lp())
        root.addView(btns, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(10) })
        setContentView(root)
    }

    /** Race mode: race clock big, distance, projected finish against A and B, this km's pace (per km and mile), splits. */
    private fun showRace(s: WattsonSnapshot) {
        val r = s.race
        if (r == null || (!r.active && r.finishedSec == null)) { raceInfo.visibility = View.GONE; band.visibility = View.VISIBLE; return }
        val km = r.distM / 1000.0
        val kmN = (r.distM / 1000).toInt() + 1
        title.text = if (r.finishedSec != null) "Finished" else "Kilometre $kmN · " + String.format(java.util.Locale.US, "%.2f mi (%.2f km)", km / 1.609344, km)
        power.text = WattsonRace.clock(r.finishedSec ?: r.elapsedSec)
        power.setTextColor(GymColors.TEXT)
        val w = s.sample?.powerW?.roundToInt()
        powerCap.text = (if (r.finishedSec != null) "final time" else "race time") + (w?.let { " · $it W" } ?: "")
        band.visibility = View.GONE
        fun gap(t: Int?, name: String): String? { val p = r.projectedSec ?: return null; t ?: return null; val g = p - t; return "$name ${if (g <= 0) "−" else "+"}${kotlin.math.abs(g)} s" }
        left.text = r.projectedSec?.let { "→ " + WattsonRace.clock(it) } ?: "→ –:–"
        val gaps = listOfNotNull(gap(r.targetASec, "A"), gap(r.targetBSec, "B")).joinToString("   ")
        val pace = r.paceSecPerKm?.let { p -> "${WattsonRace.clock((p * 1.609344).roundToInt())} /mi (${WattsonRace.clock(p)} /km)" } ?: "–"
        val splits = r.splits.mapIndexed { i, v -> "km ${i + 1} ${WattsonRace.clock(v)}" }.joinToString(" · ")
        raceInfo.text = listOf("projected finish   $gaps", "this km $pace", splits).filter { it.isNotBlank() }.joinToString("\n")
        raceInfo.visibility = View.VISIBLE
    }

    private fun stat(label: String, value: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        addView(tv(30f, GymColors.TEXT, bold = true).apply { text = value; gravity = Gravity.CENTER })
        addView(tv(12f, GymColors.DIM).apply { text = label; gravity = Gravity.CENTER })
    }

    private fun show(s: WattsonSnapshot) {
        snap = s
        if (!s.running && s.mode == "idle") { title.text = "Run ended"; power.text = "–"; left.text = ""; return }
        val steps = s.plan?.steps.orEmpty()
        val st = steps.getOrNull(s.step)
        val reps = steps.count { it.kind.isWork }
        val repN = steps.take(s.step + 1).count { it.kind.isWork }
        title.text = when {
            !s.running -> "Waiting for you to start running…"
            s.paused -> "Paused"
            st == null -> s.plan?.name ?: "Run"
            st.kind.isWork && reps > 1 -> "Rep $repN/$reps"
            st.kind == WStepKind.WARMUP -> "Warm-up"
            st.kind == WStepKind.COOLDOWN -> "Cool-down"
            st.kind == WStepKind.REST -> "Rest" + if (repN < reps) " · rep ${repN + 1} next" else ""
            else -> st.label.ifBlank { "Step ${s.step + 1}" }
        }
        strip.set(steps, s.step)
        val x = s.sample
        val w = x?.powerW
        power.text = w?.roundToInt()?.toString() ?: "–"
        val bandColor = when (s.inBand) { 0 -> GymColors.GOOD; -1 -> GymColors.LINK; 1 -> GymColors.ORANGE; else -> GymColors.TEXT }
        power.setTextColor(bandColor)
        powerCap.text = "W real-time" + when (s.inBand) { 0 -> " · in band"; -1 -> " · under"; 1 -> " · over"; else -> "" }
        band.set(st?.loW, st?.hiW, w)
        left.text = clock(s.stepLeft) + " left"
        // the numbers this run type shows
        val type = s.plan?.type ?: WRunType.OTHER
        val on = (if (type in CoachPrefs.TYPES) CoachPrefs.metrics(this, type) else setOf("cadence", "dfa")) + "hr"
        stats.removeAllViews()
        fun add(k: String, label: String, v: String, big: Boolean = false) { if (k in on) stats.addView(stat(label, v).apply {
            if (big) (getChildAt(0) as? TextView)?.setTextSize(TypedValue.COMPLEX_UNIT_SP, 44f) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, if (big) 1.4f else 1f)) }
        // power (above) and heart rate are what you run by: heart rate is always shown, larger than the extras
        add("hr", "bpm", x?.hr?.toString() ?: "–", big = true)
        add("cadence", "spm", x?.cadenceSpm?.roundToInt()?.toString() ?: "–")
        add("dfa", "α1", x?.dfaA1?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "–")
        add("gct", "GCT ms", x?.gctMsChest?.roundToInt()?.toString() ?: "–")
        add("fp", "form %", x?.strydExtra?.get("formPower")?.let { fp -> w?.takeIf { it > 0 }?.let { (fp / it * 100).roundToInt().toString() } } ?: "–")
        line.text = s.lastLine?.let { "“$it”" } ?: ""
        showRace(s)
        // Talk turned itself off after 3 min without a command
        talkBtn.text = if (s.talkOn) "Talk ●" else if (talkIdle) "Talk off (idle)" else "Talk"
        talkBtn.setTextColor(if (s.talkOn) GymColors.GOOD else GymColors.TEXT)
        // auto-jump banner
        val j = s.lastJump
        if (j != null && j.auto && j != dismissedJump && s.totalSec - j.atSec < 60) {
            if (j != bannerFor) {
                bannerFor = j
                val to = steps.getOrNull(j.toStep)
                val name = if (to?.kind?.isWork == true) "rep ${steps.take(j.toStep + 1).count { it.kind.isWork }}" else stepName(steps, j.toStep)
                bannerText.text = "Moved to $name · ${j.reason}"
            }
            banner.visibility = View.VISIBLE
        } else banner.visibility = View.GONE
    }

    private fun hideBanner() { dismissedJump = snap?.lastJump; banner.visibility = View.GONE }

    private fun stepName(steps: List<WStep>, i: Int): String {
        val st = steps.getOrNull(i) ?: return "step ${i + 1}"
        return when (st.kind) {
            WStepKind.WORK -> "rep ${steps.take(i + 1).count { it.kind.isWork }}"
            WStepKind.REST -> "rest"
            WStepKind.WARMUP -> "warm-up"
            WStepKind.COOLDOWN -> "cool-down"
            WStepKind.OTHER -> st.label.ifBlank { "step ${i + 1}" }
        }
    }

    private fun send(action: String, extras: Bundle? = null) { runCatching { WattsonLink.send(this, action, extras) } }

    private fun talk() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), CoachUi.REQ_MIC); return
        }
        send(WattsonLink.ACTION_TALK)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CoachUi.REQ_MIC && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) send(WattsonLink.ACTION_TALK)
    }

    private fun confirmEnd() {
        AlertDialog.Builder(this).setTitle("End the run?").setMessage("Wattson stops and saves what it recorded. Stop your watch too.")
            .setPositiveButton("End") { _, _ -> send(WattsonLink.ACTION_END); finish() }
            .setNegativeButton("Keep going", null).show()
    }

    /** The "Where are you?" sheet: pick the step you're really on and the time left on your watch, then "I'm here". */
    private fun whereAreYou(picked0: Int) {
        val s = snap ?: return
        val steps = s.plan?.steps.orEmpty()
        if (steps.isEmpty()) return
        var picked = picked0.coerceIn(0, steps.lastIndex)
        var leftSec = if (picked == s.step) s.stepLeft else steps[picked].seconds
        val d = Dialog(this)
        val sv = ScrollView(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(16)); setBackgroundColor(0xFF181C25.toInt()) }
        sv.addView(col)
        fun render() {
            col.removeAllViews()
            col.addView(tv(18f, bold = true).apply { text = "Where are you?" })
            steps.forEachIndexed { i, st ->
                val on = i == picked
                col.addView(tv(15f, if (on) GymColors.TEXT else GymColors.DIM, bold = on).apply {
                    text = (if (i == s.step) "● " else "   ") + stepName(steps, i).replaceFirstChar { it.uppercase() } + " · " + clock(st.seconds) +
                        (st.loW?.let { lo -> " · ${lo.roundToInt()}–${st.hiW?.roundToInt()} W" } ?: "")
                    setPadding(ui.dp(10), ui.dp(9), ui.dp(10), ui.dp(9))
                    if (on) background = GradientDrawable().apply { cornerRadius = ui.dp(8).toFloat(); setColor(0xFF22324A.toInt()) }
                    setOnClickListener { picked = i; leftSec = if (i == s.step) s.stepLeft else st.seconds; render() }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(2) })
            }
            col.addView(tv(13f, GymColors.DIM).apply { text = "Time left (match your watch)"; setPadding(0, ui.dp(12), 0, 0) })
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            fun adj(t: String, dlt: Int) = tv(18f, bold = true).apply {
                text = t; setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8)); setBackgroundResource(R.drawable.input_bg)
                setOnClickListener { leftSec = (leftSec + dlt).coerceIn(0, maxOf(steps[picked].seconds, 1)); render() }
            }
            r.addView(adj("−10", -10))
            r.addView(tv(26f, bold = true).apply { text = clock(leftSec); gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(adj("+10", 10))
            col.addView(r)
            col.addView(tv(17f, 0xFF0B0E13.toInt(), bold = true).apply {
                text = "I'm here"; gravity = Gravity.CENTER; setPadding(0, ui.dp(14), 0, ui.dp(14))
                background = GradientDrawable().apply { setColor(GymColors.GOOD); cornerRadius = ui.dp(12).toFloat() }
                setOnClickListener {
                    send(WattsonLink.ACTION_JUMP, Bundle().apply { putInt("step", picked); putInt("leftSec", leftSec) })
                    d.dismiss()
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(14) })
        }
        render()
        d.setContentView(sv)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        d.show()
    }

    /** One block per step (width by time), the current one highlighted; tap a block to fix where you are. */
    class StepStrip(ctx: Context, private val onTap: (Int) -> Unit) : View(ctx) {
        private var steps: List<WStep> = emptyList()
        private var cur = 0
        private val d = ctx.resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rects = ArrayList<RectF>()

        fun set(s: List<WStep>, current: Int) { if (s != steps || current != cur) { steps = s; cur = current; invalidate() } }

        override fun onDraw(c: Canvas) {
            rects.clear()
            if (steps.isEmpty()) return
            val gap = 3 * d
            val total = steps.sumOf { it.seconds.coerceAtLeast(60) }.toFloat()
            val avail = width - gap * (steps.size - 1)
            var x = 0f
            steps.forEachIndexed { i, st ->
                val w = (avail * st.seconds.coerceAtLeast(60) / total).coerceAtLeast(4 * d)
                val r = RectF(x, if (st.kind.isWork) 0f else height * 0.35f, x + w, height.toFloat())
                paint.color = when {
                    i == cur -> 0xFFFFFFFF.toInt()
                    i < cur -> 0xFF3A4150.toInt()
                    st.kind.isWork -> GymColors.GOOD
                    else -> 0xFF4A5468.toInt()
                }
                c.drawRoundRect(r, 3 * d, 3 * d, paint)
                rects += r
                x += w + gap
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.action == MotionEvent.ACTION_UP) {
                val i = rects.indexOfFirst { e.x >= it.left - 2 * d && e.x <= it.right + 2 * d }
                if (i >= 0) { performClick(); onTap(i) }
            }
            return true
        }

        override fun performClick(): Boolean { super.performClick(); return true }
    }

    /** The target band with a marker for real-time power. */
    class BandBar(ctx: Context) : View(ctx) {
        private var lo: Double? = null; private var hi: Double? = null; private var w: Double? = null
        private val d = ctx.resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        fun set(lo: Double?, hi: Double?, w: Double?) { this.lo = lo; this.hi = hi; this.w = w; invalidate() }

        override fun onDraw(c: Canvas) {
            val l = lo; val h = hi
            val mid = height / 2f
            paint.color = GymColors.TRACK
            c.drawRoundRect(RectF(0f, mid - 4 * d, width.toFloat(), mid + 4 * d), 4 * d, 4 * d, paint)
            if (l == null || h == null || h <= l) return
            val span = (h - l)
            val min = l - span * 1.2; val max = h + span * 1.2
            fun x(v: Double) = (((v - min) / (max - min)).coerceIn(0.0, 1.0) * width).toFloat()
            paint.color = 0xFF2E7D57.toInt()
            c.drawRoundRect(RectF(x(l), mid - 7 * d, x(h), mid + 7 * d), 4 * d, 4 * d, paint)
            paint.color = GymColors.DIM; paint.textSize = 11 * d
            c.drawText(l.roundToInt().toString(), x(l) - 26 * d, mid + 4 * d, paint)
            c.drawText(h.roundToInt().toString(), x(h) + 4 * d, mid + 4 * d, paint)
            w?.let { v ->
                paint.color = 0xFFFFFFFF.toInt()
                val px = x(v)
                c.drawRoundRect(RectF(px - 3 * d, 0f, px + 3 * d, height.toFloat()), 2 * d, 2 * d, paint)
            }
        }
    }
}
