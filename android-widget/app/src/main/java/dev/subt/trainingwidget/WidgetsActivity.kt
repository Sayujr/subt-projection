package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.ScrollView
import android.widget.TextView
import java.time.LocalDate

/**
 * More → Widgets (and Settings → Widgets): every home-screen widget the app offers, grouped Normal days / Travel / Run windows & other,
 * each with a preview (the live widget where that's cheap, else its preview picture), name, size, what it shows, whether it's on the home
 * screen and a big "Add to home screen" (the launcher's own pin dialog). Read-only.
 */
class WidgetsActivity : Activity() {
    companion object {
        const val EXTRA_SECTION = "section"
        fun intent(ctx: Context, section: String? = null): Intent = Intent(ctx, WidgetsActivity::class.java).apply { if (section != null) putExtra(EXTRA_SECTION, section) }
        fun open(ctx: Context, section: String? = null) =
            ctx.startActivity(intent(ctx, section).apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
    }

    private lateinit var ui: GymUi
    private lateinit var sv: ScrollView
    private lateinit var col: LinearLayout
    private var scrolled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col)
        setContentView(sv)
    }

    override fun onResume() {
        super.onResume()
        render()
        // the launcher binds a pinned widget a moment after its dialog closes
        if (WidgetCatalog.takePinAsked()) sv.postDelayed({ if (!isFinishing) render() }, 1500)
    }

    private fun render() {
        if (isFinishing || isDestroyed) return
        val y = sv.scrollY
        col.removeAllViews()
        runCatching { draw() }.onFailure { DebugLog.error("widgets screen", it); ui.text(col, "Couldn't draw this screen: ${it.message}", 14f, GymColors.BAD) }
        if (scrolled) sv.post { sv.scrollTo(0, y) }
    }

    private fun draw() {
        val counts = WidgetCatalog.ENTRIES.associateWith { WidgetCatalog.placed(this, it) }
        val total = counts.values.sum()
        ui.header(col, "Widgets", if (total == 0) "None on your home screen yet" else "$total on your home screen")
        runCatching { PreviewUi.banner(this, col) { render() } }

        val intro = ui.card(col)
        ui.label(intro, "Add to your home screen", "Tap Add: your launcher asks where to put it. Long-press a widget on the home screen to resize or remove it.")
        if (WidgetCatalog.pinSupported(this)) ui.text(intro, "Pick one below and tap Add to home screen.", 13.5f, GymColors.DIM, top = 4)
        else ui.text(intro, "Your launcher can't add widgets from an app. " + WidgetCatalog.howTo("the widget"), 13.5f, GymColors.WARN, top = 4)
        link(intro, "Widget settings: what each widget shows ›") { startActivity(Intent(this, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_OPEN, "wid")) }

        val travelling = runCatching { TravelStore.uiPhase(this, LocalDate.now()).phase == TravelPhases.Phase.TRAVEL }.getOrDefault(false)   // display order only
        val want = intent?.getStringExtra(EXTRA_SECTION)
        val heads = HashMap<String, View>()
        // travelling: Travel first
        val order = if (travelling) listOf(WidgetCatalog.Group.TRAVEL, WidgetCatalog.Group.NORMAL, WidgetCatalog.Group.OTHER) else WidgetCatalog.Group.entries
        val live = ArrayList<Pair<WidgetCatalog.Entry, FrameLayout>>()
        for (g in order) {
            val h = ui.text(col, g.title, 17f, GymColors.TEXT, bold = true, top = 10)
            h.setPadding(ui.dp(4), ui.dp(10), 0, ui.dp(2))
            heads[g.key] = h
            ui.text(col, when (g) {
                WidgetCatalog.Group.NORMAL -> "Today's run: when to start, the best window and the risk of no run."
                WidgetCatalog.Group.TRAVEL -> "Show while travel mode is on; after the trip they read \"Trip over\". Training Today (under Normal days) switches by itself."
                WidgetCatalog.Group.OTHER -> "Run windows, workouts, Fitness and Form, races, recovery."
            }, 12.5f, GymColors.DIM).apply { setPadding(ui.dp(4), 0, 0, ui.dp(8)) }
            for (e in WidgetCatalog.inGroup(g)) entryCard(e, counts[e] ?: 0)?.let { live += e to it }
        }
        loadLive(live, travelling)

        if (!scrolled && want != null) {
            scrolled = true
            heads[want]?.let { v -> sv.post { sv.scrollTo(0, (v.top - ui.dp(8)).coerceAtLeast(0)) } }
        }
        scrolled = true
    }

    /** One widget: preview, name and size, what it shows, on-home-screen count, Add. Returns the preview frame (for the live render). */
    private fun entryCard(e: WidgetCatalog.Entry, n: Int): FrameLayout? {
        val c = ui.card(col)
        val frame = FrameLayout(this).apply {
            background = GradientDrawable().apply { setColor(0xFF0B0E13.toInt()); cornerRadius = ui.dp(12).toFloat() }
            setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8))
            setOnClickListener { WidgetCatalog.pin(this@WidgetsActivity, e) }
            contentDescription = "Preview of ${WidgetCatalog.name(this@WidgetsActivity, e)}"
        }
        frame.addView(WidgetsUi.previewImage(this, e, if (e.small) 120 else 150), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        c.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(10), 0, 0) }
        r.addView(TextView(this).apply {
            text = WidgetCatalog.name(this@WidgetsActivity, e); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setTextColor(GymColors.TEXT)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(this).apply { text = e.size; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setTextColor(GymColors.DIM) })
        c.addView(r)
        ui.text(c, getString(e.desc), 13f, GymColors.DIM, top = 2)
        if (n > 0) ui.text(c, "On home screen ✓" + if (n > 1) " ($n)" else "", 13.5f, GymColors.GOOD, bold = true, top = 6)
        ui.button(c, if (n > 0) "＋ Add another" else "＋ Add to home screen", primary = n == 0) { WidgetCatalog.pin(this, e) }
        return if (WidgetsUi.canLive(e)) frame else null
    }

    private fun link(parent: LinearLayout, t: String, onClick: () -> Unit) {
        parent.addView(TextView(this).apply {
            text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setTextColor(GymColors.LINK); setPadding(0, ui.dp(10), 0, ui.dp(2))
            setOnClickListener { onClick() }
        })
    }

    /** Live widgets (plan widgets; travel ones only while travelling; Run windows with a location), built off the UI thread. */
    private fun loadLive(frames: List<Pair<WidgetCatalog.Entry, FrameLayout>>, travelling: Boolean) {
        val todo = frames.filter { (e, _) -> e.plan?.travel != true || travelling }
        if (todo.isEmpty()) return
        Thread {
            val built = runCatching { WidgetsUi.buildLive(this, todo.map { it.first }) }.getOrDefault(emptyMap())
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                for ((e, f) in todo) built[e]?.let { rv -> WidgetsUi.showLive(this, f, rv, e) { WidgetCatalog.pin(this, e) } }
            }
        }.start()
    }
}

/** Shared pieces: preview pictures, the live render, and the travel carousel ("Add a travel widget") on the travel Focus view and trip screen. */
object WidgetsUi {
    /** Widget size in dp used for the live render (as the providers' own defaults). */
    private fun sizeDp(e: WidgetCatalog.Entry): Pair<Int, Int> = when {
        e.small -> 150 to 150
        e.plan == PlanWidgets.Kind.TRAVEL_FOCUS -> 300 to 220
        e.slim -> 300 to 80
        else -> 300 to 150
    }

    fun canLive(e: WidgetCatalog.Entry) = e.plan != null || e.key == "runwindows"

    /** Builds the live RemoteViews for [entries] (plan widgets share one data read). Anything that fails is left out (its picture stays). */
    fun buildLive(ctx: Context, entries: List<WidgetCatalog.Entry>): Map<WidgetCatalog.Entry, RemoteViews> {
        val out = HashMap<WidgetCatalog.Entry, RemoteViews>()
        val data by lazy { PlanWidgets.Data(ctx) }
        for (e in entries) runCatching {
            val (w, h) = sizeDp(e)
            val rv = when {
                e.plan != null -> PlanWidgets.build(ctx, e.plan, w, h, data)
                e.key == "runwindows" && RunWindows.hasLocation(ctx) -> RwWidgets.build(ctx, w, h)
                else -> null
            }
            if (rv != null) out[e] = rv
        }.onFailure { DebugLog.error("widgets gallery: live ${e.key}", it) }
        return out
    }

    /** Swaps the picture in [frame] for the live widget; taps go to [onTap] (the widget's own buttons don't fire in the gallery). */
    fun showLive(a: Activity, frame: FrameLayout, rv: RemoteViews, e: WidgetCatalog.Entry, onTap: () -> Unit) {
        val (w, h) = sizeDp(e)
        val d = a.resources.displayMetrics.density
        val v = runCatching { rv.apply(a, frame) }.getOrNull() ?: return
        frame.removeAllViews()
        frame.addView(v, FrameLayout.LayoutParams((w * d).toInt(), (h * d).toInt(), Gravity.CENTER_HORIZONTAL))
        frame.addView(View(a).apply { setOnClickListener { onTap() } }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** The widget's preview picture (or, for one without, its name on a plain tile), at most [maxHdp] tall. */
    fun previewImage(a: Activity, e: WidgetCatalog.Entry, maxHdp: Int): View {
        val d = a.resources.displayMetrics.density
        val res = e.preview
        if (res != null) return ImageView(a).apply {
            setImageResource(res); adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER
            maxHeight = (maxHdp * d).toInt()
        }
        return TextView(a).apply {
            text = "🏃 ${WidgetCatalog.name(a, e)}"; gravity = Gravity.CENTER; setTextColor(GymColors.DIM); textSize = 14f
            minHeight = ((maxHdp * 0.7f) * d).toInt()
        }
    }

    private fun travelPlaced(a: Activity) = WidgetCatalog.anyPlaced(a, WidgetCatalog.Group.TRAVEL)

    /**
     * Travel: the "Add a travel widget" card with E, F, G and H side by side, each with Add, while no travel widget is on the home screen and
     * it wasn't put off today ("Not now"). Returns true when shown; otherwise the caller shows [widgetsLink].
     */
    fun travelCarousel(a: Activity, col: LinearLayout, onChange: () -> Unit): Boolean {
        if (travelPlaced(a) || WidgetNudge.snoozedToday(a)) return false
        val ui = GymUi(a)
        val c = ui.card(col)
        ui.label(c, "Home-screen widget", "Travel widgets show while travel mode is on. After the trip they read \"Trip over\": long-press to remove.")
        ui.text(c, "Add a travel widget", 17f, GymColors.TEXT, bold = true, top = 2)
        ui.text(c, "Your run time, place and steps at a glance, without opening the app.", 13f, GymColors.DIM, top = 2)
        val hs = HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false }
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(10), 0, 0) }
        for (e in WidgetCatalog.TRAVEL) {
            val t = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply { setColor(0xFF0B0E13.toInt()); cornerRadius = ui.dp(12).toFloat() }
                setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8))
            }
            val img = previewImage(a, e, 96)
            img.setOnClickListener { WidgetCatalog.pin(a, e) }
            t.addView(img, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(96)))
            t.addView(TextView(a).apply {
                text = WidgetCatalog.name(a, e); setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); maxLines = 1
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL); setPadding(0, ui.dp(6), 0, 0)
            })
            t.addView(TextView(a).apply { text = e.size; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) })
            ui.button(t, "＋ Add", primary = true) { WidgetCatalog.pin(a, e) }
            row.addView(t, LinearLayout.LayoutParams(ui.dp(156), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(8) })
        }
        hs.addView(row)
        c.addView(hs)
        val foot = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(10), 0, 0) }
        foot.addView(TextView(a).apply {
            text = "All widgets ›"; setTextColor(GymColors.LINK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setPadding(0, ui.dp(4), ui.dp(8), ui.dp(4))
            setOnClickListener { WidgetsActivity.open(a, WidgetCatalog.Group.TRAVEL.key) }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        foot.addView(TextView(a).apply {
            text = "Not now"; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setPadding(ui.dp(8), ui.dp(4), 0, ui.dp(4))
            setOnClickListener { WidgetNudge.snooze(a); ui.toast("Hidden for today · More › Widgets any time"); onChange() }
        })
        c.addView(foot)
        return true
    }

    /** The small "Widgets ›" link (bottom of the travel Focus view, once a travel widget is placed or the card was put off today). */
    fun widgetsLink(a: Activity, col: LinearLayout, section: String = WidgetCatalog.Group.TRAVEL.key) {
        val ui = GymUi(a)
        val placed = travelPlaced(a)
        col.addView(TextView(a).apply {
            text = if (placed) "Widgets ›  (travel widget on home screen ✓)" else "Widgets ›"
            setTextColor(GymColors.LINK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setPadding(ui.dp(4), ui.dp(10), ui.dp(4), ui.dp(6))
            setOnClickListener { WidgetsActivity.open(a, section) }
        })
    }
}
