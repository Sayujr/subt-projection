package dev.subt.trainingwidget

import android.app.Activity
import android.content.ClipData
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/** What is being dragged on the Calendar: a calendar tile, a workout from the library panel, or a Hevy routine from its Hevy tab. */
sealed class CalDrag {
    data class FromCal(val item: CalData.Item) : CalDrag()
    data class FromLib(val item: Library.Item) : CalDrag()
    data class FromHevy(val routine: HevyLib.Routine) : CalDrag()

    val name: String get() = when (this) { is FromCal -> item.name; is FromLib -> item.name; is FromHevy -> "Gym · " + routine.title }

    /** What you drag: a small pill with the name. */
    class Pill(v: View, private val label: String, private val d: Float) : View.DragShadowBuilder(v) {
        private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.TEXT; textSize = 14 * d; typeface = Typeface.DEFAULT_BOLD }
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2262C3A.toInt() }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 1.5f * d }
        private val text = "≡  " + if (label.length > 26) label.take(25) + "…" else label
        private val w get() = (txt.measureText(text) + 30 * d).toInt()
        private val h get() = (40 * d).toInt()
        override fun onProvideShadowMetrics(size: Point, touch: Point) { size.set(w, h); touch.set(w / 2, h / 2) }
        override fun onDrawShadow(c: Canvas) {
            val r = RectF(1f, 1f, w - 1f, h - 1f)
            c.drawRoundRect(r, h / 2f, h / 2f, bg); c.drawRoundRect(r, h / 2f, h / 2f, edge)
            c.drawText(text, 15 * d, h / 2f + 5 * d, txt)
        }
    }
}

/**
 * The Calendar's library panel (right side): your intervals.icu library by folder, each workout with its step shape.
 * Tap a workout: its steps; tap again: the full intervals.icu text with Edit / To Trash / Close. Long-press to drag it onto a day.
 * Drop a calendar tile on a folder to save it there (it opens right away). Nothing is ever deleted: To Trash moves it into the Trash folder.
 * "Send to Hevy" on a workout (or "→ Hevy" on a folder) makes it a Hevy routine in the Hevy folder of the same name ([HevySendSheet]).
 */
class CalLibraryPanel(
    private val a: Activity,
    private val ui: GymUi,
    private val ftpOf: () -> Double?,
    /** Starts a drag of a library workout (the activity opens the panel and starts it). */
    private val startDrag: (View, CalDrag) -> Unit,
    /** Runs a write and shows the Undo bar; [after] gets the record when it worked. */
    private val write: (ok: String, work: () -> FixLog.Rec?, after: (FixLog.Rec?) -> Unit) -> Unit,
) {
    val view = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF141820.toInt()); setPadding(ui.dp(8), ui.dp(8), ui.dp(8), 0) }
    private val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, ui.dp(40)) }
    val scroll = ScrollView(a).apply { isVerticalScrollBarEnabled = false; addView(list) }
    private var folders: List<Library.Folder> = emptyList()
    private var items: List<Library.Item> = emptyList()
    private var q = ""
    private var status = ""
    private val level = HashMap<Long, Int>()          // 0 closed, 1 steps, 2 full text
    private val shut = HashSet<Long>()                // folders folded up
    private var trashOpen = false
    private val prefs = a.getSharedPreferences("calendar", android.content.Context.MODE_PRIVATE)
    /** "icu" or "hevy": the tab shown (remembered). */
    private var tab: String
        get() = prefs.getString("lib_tab", "icu") ?: "icu"
        set(v) { prefs.edit().putString("lib_tab", v).apply() }
    /** The Hevy tab (made the first time it opens). */
    var hevy: HevyLibPanel? = null
        private set
    private val icuPart = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private val tabs = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, ui.dp(6)) }

    init {
        view.addView(tabs)
        view.addView(icuPart, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(a).apply { text = "LIBRARY"; letterSpacing = 0.08f; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(TextView(a).apply {
            text = "+ New"; setTextColor(GymColors.LINK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setPadding(ui.dp(8), ui.dp(4), ui.dp(2), ui.dp(4))
            setOnClickListener { WorkoutEditor.open(a, WorkoutEditor.Target.New, ftpOf()) { reload() } }
        })
        icuPart.addView(top)
        val search = CalSheet.input(a, ui, "", "Search")
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { q = s?.toString() ?: ""; draw() }
        })
        icuPart.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(6); bottomMargin = ui.dp(6) })
        icuPart.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        Library.cached(a)?.let { (f, i) -> folders = f; items = i }
        if (items.isEmpty()) status = "Loading…"
        draw()
        reload()
        showTab(tab)
    }

    /** "intervals.icu | Hevy" at the top of the panel; the Hevy tab reads Hevy again each time it opens. */
    private fun showTab(t: String) {
        tab = t
        tabs.removeAllViews()
        for ((k, label) in listOf("icu" to "intervals.icu", "hevy" to "Hevy")) tabs.addView(TextView(a).apply {
            text = label; gravity = Gravity.CENTER; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); maxLines = 1
            setTextColor(if (k == t) GymColors.TEXT else GymColors.DIM)
            typeface = if (k == t) Typeface.create("sans-serif-medium", Typeface.BOLD) else Typeface.DEFAULT
            background = GradientDrawable().apply { cornerRadius = ui.dp(8).toFloat(); if (k == t) setColor(0xFF283042.toInt()) else setStroke(ui.dp(1), 0xFF2C3240.toInt()) }
            setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6))
            setOnClickListener { if (k != tab) showTab(k) }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = ui.dp(4) })
        if (t == "hevy") {
            val h = hevy ?: HevyLibPanel(a, ui, startDrag, write).also { hevy = it; view.addView(it.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)) }
            icuPart.visibility = View.GONE; h.view.visibility = View.VISIBLE
            h.reload()
        } else {
            hevy?.view?.visibility = View.GONE; icuPart.visibility = View.VISIBLE
        }
    }

    /** Reads the library again from intervals.icu, then [then] (e.g. open the workout just saved). */
    fun reload(then: (() -> Unit)? = null) {
        val creds = Prefs.credentials(a) ?: run { status = "Connect intervals.icu first"; draw(); return }
        Thread {
            val r = runCatching { Library.fetch(a, creds) }
            a.runOnUiThread {
                r.onSuccess { (f, i) -> folders = f; items = i; status = "" }
                    .onFailure { e -> if (items.isEmpty()) status = "Couldn't load: ${e.message ?: e.javaClass.simpleName}" }
                draw(); then?.invoke()
            }
        }.start()
    }

    /** Opens one workout (its folder unfolded) to [lvl] and scrolls to it. */
    fun open(id: Long, lvl: Int = 2) {
        level[id] = lvl
        items.firstOrNull { it.id == id }?.let { it.folderId?.let { f -> shut -= f }; if (isTrash(it.folder)) trashOpen = true }
        draw()
        list.post { list.findViewWithTag<View>("w$id")?.let { v -> scroll.smoothScrollTo(0, (v.parent as View).top + v.top - ui.dp(8)) } }
    }

    private fun isTrash(name: String) = name.equals(Library.TRASH, true)

    fun draw() {
        list.removeAllViews()
        if (status.isNotEmpty()) ui.text(list, status, 12f, GymColors.DIM, top = 6)
        val shown = Library.filter(items, q, null)
        val byFolder = shown.groupBy { it.folderId }
        val order = folders.filter { !isTrash(it.name) } + folders.filter { isTrash(it.name) }
        for (f in order) {
            val its = byFolder[f.id].orEmpty()
            val trash = isTrash(f.name)
            if (q.isNotBlank() && its.isEmpty()) continue
            val block = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(2), ui.dp(4), ui.dp(2), ui.dp(6)) }
            val folded = if (trash) !trashOpen else f.id in shut
            val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(TextView(a).apply {
                text = (if (folded) "▸ " else "▾ ") + f.name + (if (trash) "  · restore in intervals.icu" else "") + "  (${its.size})"
                setTextColor(if (trash) GymColors.FAINT else GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); setPadding(ui.dp(2), ui.dp(6), 0, ui.dp(4))
                setOnClickListener { if (trash) trashOpen = !trashOpen else if (f.id in shut) shut -= f.id else shut += f.id; draw() }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            // Send to Hevy: every workout in the folder (not only those the search shows) into the Hevy folder of the same name
            val inFolder = items.filter { w -> w.folderId == f.id }
            if (!trash && inFolder.isNotEmpty()) head.addView(TextView(a).apply {
                text = "→ Hevy"; setTextColor(GymColors.LINK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); typeface = Typeface.DEFAULT_BOLD
                setPadding(ui.dp(8), ui.dp(6), ui.dp(2), ui.dp(4)); contentDescription = "Send ${f.name} to Hevy"
                setOnClickListener { HevySendSheet.open(a, f.name, inFolder) }
            })
            block.addView(head)
            if (!folded) for (it in its) block.addView(row(it, trash), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(6) })
            dropTarget(block, f)
            list.addView(block)
        }
        if (folders.isEmpty() && status.isEmpty()) ui.text(list, "No library folders in intervals.icu yet", 12f, GymColors.DIM, top = 6)
    }

    private fun box(hi: Boolean = false) = GradientDrawable().apply {
        cornerRadius = ui.dp(10).toFloat(); setColor(if (hi) 0xFF1E3428.toInt() else 0xFF1E232E.toInt())
        if (hi) setStroke(ui.dp(2), GymColors.GOOD)
    }

    private fun row(it: Library.Item, trash: Boolean): View {
        val lv = level[it.id] ?: 0
        val r = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; background = box(); setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6)); tag = "w${it.id}" }
        // short row: the full name (2 lines), then time · load with the step shape small on the right
        r.addView(TextView(a).apply {
            text = it.name; setTextColor(if (trash) GymColors.DIM else GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); maxLines = if (lv > 0) 4 else 2; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val ftp = ftpOf()
        val plan = runCatching { WorkoutDetail.flattenPlan(it.doc, ftp) }.getOrDefault(emptyList())
        val line = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        line.addView(TextView(a).apply {
            text = listOfNotNull(it.seconds.takeIf { s -> s > 0 }?.let { s -> Fmt.durSec(s) }, it.load?.let { l -> "$l" }).joinToString(" · ")
            setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (plan.isNotEmpty()) line.addView(PlanShapeView(a, plan, ftp, scrub = false), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f))
        r.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(2) })
        if (lv >= 1) {
            if (plan.isEmpty()) r.addView(TextView(a).apply { text = "No steps intervals.icu can read"; setTextColor(GymColors.FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f) })
            for (p in plan) {
                val tgt = when {
                    p.hrTarget && p.loW != null -> "${p.loW.roundToInt()}–${(p.hiW ?: p.loW).roundToInt()} bpm"
                    p.loW != null -> "${p.loW.roundToInt()}–${(p.hiW ?: p.loW).roundToInt()} W"
                    else -> ""
                }
                r.addView(TextView(a).apply {
                    text = "${p.kind.label} · ${if (p.seconds > 0) Fmt.durSec(p.seconds) else Fmt.dist(p.distance)}${if (tgt.isNotEmpty()) " · $tgt" else ""}"
                    setTextColor(if (p.kind == WorkoutDetail.Kind.WORK) GymColors.TEXT else GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); setPadding(0, ui.dp(2), 0, 0)
                })
            }
            if (lv == 1) r.addView(TextView(a).apply { text = "tap again for the full text ›"; setTextColor(GymColors.FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f); setPadding(0, ui.dp(4), 0, 0) })
        }
        if (lv >= 2) {
            r.addView(View(a).apply { setBackgroundColor(0xFF2C3240.toInt()) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { topMargin = ui.dp(6); bottomMargin = ui.dp(4) })
            r.addView(TextView(a).apply {
                text = it.description?.takeIf { d -> d.isNotBlank() } ?: "(no text)"
                setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); typeface = Typeface.MONOSPACE; setTextIsSelectable(false)
            })
            val acts = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(8), 0, 0) }
            fun act(t: String, c: Int, f: () -> Unit) = acts.addView(TextView(a).apply {
                text = t; setTextColor(c); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                background = GradientDrawable().apply { cornerRadius = ui.dp(8).toFloat(); setStroke(ui.dp(1), c) }
                setPadding(ui.dp(8), ui.dp(5), ui.dp(8), ui.dp(5)); setOnClickListener { f() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(6) })
            act("Edit", GymColors.LINK) { WorkoutEditor.open(a, WorkoutEditor.Target.Lib(it), ftp) { reload() } }
            if (!trash) act("To Trash", GymColors.BAD) {
                write("Moved to Trash in intervals.icu", { Library.toTrash(a, it) }) { _ -> level.remove(it.id); reload() }
            }
            act("Close", GymColors.DIM) { level[it.id] = 0; draw() }
            r.addView(acts)
            if (!trash) r.addView(TextView(a).apply {
                text = "Send to Hevy"; setTextColor(GymColors.LINK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                background = GradientDrawable().apply { cornerRadius = ui.dp(8).toFloat(); setStroke(ui.dp(1), GymColors.LINK) }
                setPadding(ui.dp(8), ui.dp(5), ui.dp(8), ui.dp(5)); setOnClickListener { _ -> HevySendSheet.open(a, it.folder.ifBlank { "intervals.icu" }, listOf(it)) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(6) })
        }
        r.setOnClickListener { _ -> level[it.id] = when (lv) { 0 -> 1; 1 -> 2; else -> 0 }; draw() }
        if (!trash) r.setOnLongClickListener { v -> startDrag(v, CalDrag.FromLib(it)); true }
        return r
    }

    /** A folder takes calendar tiles dropped on it: saved there in intervals.icu, then opened so you see what went in. */
    private fun dropTarget(block: LinearLayout, f: Library.Folder) {
        block.setOnDragListener { v, e ->
            val drag = e.localState as? CalDrag
            when (e.action) {
                DragEvent.ACTION_DRAG_STARTED -> drag is CalDrag.FromCal
                DragEvent.ACTION_DRAG_ENTERED -> { v.background = box(hi = true); true }
                DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> { v.background = null; true }
                DragEvent.ACTION_DRAG_LOCATION -> {
                    val inView = v.top + e.y - scroll.scrollY; val edge = 60 * ui.d
                    if (inView < edge) scroll.scrollBy(0, -(10 * ui.d).toInt()) else if (inView > scroll.height - edge) scroll.scrollBy(0, (10 * ui.d).toInt())
                    true
                }
                DragEvent.ACTION_DROP -> {
                    v.background = null
                    val it = (drag as? CalDrag.FromCal)?.item ?: return@setOnDragListener false
                    write("Saved “${it.name}” to ${f.name} in intervals.icu", { Library.create(a, f.id, it.name, it.type.ifBlank { "Run" }, it.description ?: "") }) { rec ->
                        shut -= f.id; if (isTrash(f.name)) trashOpen = true
                        val id = rec?.target?.toLongOrNull()
                        reload { if (id != null) open(id, 2) }
                    }
                    true
                }
                else -> true
            }
        }
    }
}
