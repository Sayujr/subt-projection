package dev.subt.trainingwidget

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate

/**
 * The library panel's Hevy tab: your Hevy routines by folder (Hevy's names and order, folders fold), favourites first, a search over
 * routines and exercises. Each card: name, ☆, when it was last done and the estimated load ("est"). Tap: the exercises and
 * Start now / Plan on a day / Edit in Hevy. Long-press to drag it onto a day (a planned WeightTraining workout, with Undo).
 */
class HevyLibPanel(
    private val a: Activity,
    private val ui: GymUi,
    private val startDrag: (View, CalDrag) -> Unit,
    private val write: (ok: String, work: () -> FixLog.Rec?, after: (FixLog.Rec?) -> Unit) -> Unit,
) {
    val view = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, ui.dp(40)) }
    private val scroll = ScrollView(a).apply { isVerticalScrollBarEnabled = false; addView(list) }
    private var lib: HevyLib.Lib? = HevyLib.cached(a)
    private var items: List<Workout> = emptyList()
    private val est = HashMap<String, HevyLib.Est>()
    private var q = ""
    private var status = ""
    private val open = HashSet<String>()
    private val shut = HashSet<String>()
    private var loading = false

    init {
        val search = CalSheet.input(a, ui, "", "Search routines and exercises")
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { q = s?.toString() ?: ""; draw() }
        })
        view.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(6); bottomMargin = ui.dp(6) })
        view.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        if (lib == null) status = "Loading…"
        estimates()
        draw()
    }

    /** Reads routines, folders and recent workouts from Hevy again (called each time the tab opens). */
    fun reload() {
        if (loading) return
        val key = SecureKey.loadHevy(a) ?: run { status = "Add your Hevy key in Settings to see your routines"; draw(); return }
        loading = true
        val app = a.applicationContext
        Thread {
            val r = runCatching { HevyLib.fetch(app, key) }
            a.runOnUiThread {
                loading = false
                r.onSuccess { lib = it; status = "" }.onFailure { e -> if (lib == null) status = "Couldn't load from Hevy: ${e.message ?: e.javaClass.simpleName}" }
                estimates()
                draw()
            }
        }.start()
    }

    /** Estimated loads for every routine, worked out off the main thread from the caches. */
    private fun estimates() {
        val l = lib ?: return
        val app = a.applicationContext
        Thread {
            val its = runCatching { GymStore.items(app) }.getOrDefault(emptyList())
            val m = l.routines.associate { it.id to HevyLib.estimate(app, l, it, its) }
            a.runOnUiThread { items = its; est.clear(); est.putAll(m); draw() }
        }.start()
    }

    private fun matches(r: HevyLib.Routine, folder: String): Boolean {
        val t = q.trim()
        if (t.isEmpty()) return true
        return r.title.contains(t, true) || folder.contains(t, true) || r.plan.any { it.title.contains(t, true) }
    }

    fun draw() {
        list.removeAllViews()
        if (status.isNotEmpty()) ui.text(list, status, 12f, GymColors.DIM, top = 6)
        val l = lib ?: return
        val fav = HevyLib.favourites(a)
        val known = l.folders.map { it.id }.toSet()
        val groups = l.folders.map { it.id to it.title } + listOf<Pair<String, String>>("" to "My routines")
        for ((fid, ftitle) in groups) {
            val rs = l.routines.filter { if (fid.isEmpty()) it.folderId == null || it.folderId !in known else it.folderId == fid }
                .filter { matches(it, ftitle) }.sortedByDescending { it.id in fav }
            if (rs.isEmpty()) continue
            val folded = fid in shut && q.isBlank()
            list.addView(TextView(a).apply {
                text = (if (folded) "▸ " else "▾ ") + ftitle + "  (${rs.size})"
                setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); setPadding(ui.dp(2), ui.dp(8), 0, ui.dp(4))
                setOnClickListener { if (fid in shut) shut -= fid else shut += fid; draw() }
            })
            if (!folded) for (r in rs) list.addView(card(r, r.id in fav), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(6) })
        }
        if (l.routines.isEmpty() && status.isEmpty()) ui.text(list, "No routines in Hevy yet", 12f, GymColors.DIM, top = 6)
    }

    private fun small(t: String, color: Int, sp: Float = 11f) = TextView(a).apply { text = t; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp) }

    private fun card(r: HevyLib.Routine, fav: Boolean): View {
        val c = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6))
            background = GradientDrawable().apply { cornerRadius = ui.dp(10).toFloat(); setColor(0xFF1E232E.toInt()) }
        }
        val h = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        h.addView(TextView(a).apply {
            text = r.title; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); maxLines = 2
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        h.addView(TextView(a).apply {
            text = if (fav) "★" else "☆"; setTextColor(if (fav) GymColors.WARN else GymColors.FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setPadding(ui.dp(8), 0, ui.dp(2), 0); contentDescription = "Favourite"
            setOnClickListener { HevyLib.toggleFavourite(a, r.id); draw() }
        })
        c.addView(h)
        lib?.let { l -> HevyLib.lastDoneText(l, r)?.let { c.addView(small(it, GymColors.DIM)) } }
        est[r.id]?.let { e -> if (e.load > 0) c.addView(small("est load ${e.load} (${e.how})", GymColors.FAINT)) }
        if (r.id in open) {
            c.addView(View(a).apply { setBackgroundColor(0xFF2C3240.toInt()) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { topMargin = ui.dp(6); bottomMargin = ui.dp(4) })
            if (r.plan.isEmpty()) c.addView(small("No exercises in this routine", GymColors.FAINT))
            for (p in r.plan) c.addView(small("${p.title} · ${GymLogCalc.setsText(p.sets, p.timed)}", GymColors.TEXT, 11.5f).apply { setPadding(0, ui.dp(2), 0, 0) })
            val acts = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(8), 0, 0) }
            fun act(t: String, color: Int, f: () -> Unit) = acts.addView(TextView(a).apply {
                text = t; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                background = GradientDrawable().apply { cornerRadius = ui.dp(8).toFloat(); setStroke(ui.dp(1), color) }
                setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6)); setOnClickListener { f() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(5) })
            act("▶ Start now", GymColors.GOOD) { GymLogActivity.open(a, r.id, null, false) }
            act("Plan on a day", GymColors.LINK) { CalSheet.pickDay(a, LocalDate.now()) { d -> planOn(r, d) } }
            act("Edit in Hevy", GymColors.DIM) { runCatching { a.startActivity(GymHevy.startIntent(a, r.id)) }.onFailure { Toast.makeText(a, "Couldn't open Hevy", Toast.LENGTH_SHORT).show() } }
            c.addView(acts)
        }
        c.setOnClickListener { if (r.id in open) open -= r.id else open += r.id; draw() }
        c.setOnLongClickListener { v -> startDrag(v, CalDrag.FromHevy(r)); true }
        return c
    }

    /** The same as dropping the routine on [date]: a planned WeightTraining workout in intervals.icu, with Undo. */
    fun planOn(r: HevyLib.Routine, date: LocalDate) {
        val app = a.applicationContext
        val l = lib; val its = items
        write("Planned Gym · ${r.title} on ${Gym.dayLabel(date)}", { HevyLib.planOnDay(app, r, date, est[r.id] ?: HevyLib.estimate(app, l, r, its)) }) { }
    }

    /** The panel's estimate for a routine dropped on the calendar (null until worked out; the drop works it out then). */
    fun estimateFor(r: HevyLib.Routine): HevyLib.Est? = est[r.id]
}
