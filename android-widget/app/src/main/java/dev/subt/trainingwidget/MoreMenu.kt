package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * ☰ More: every other screen as a tile, in four groups, one tap each. With "Your four on top" (Settings › Home screen, off at first) the four
 * you choose sit in a row of their own above the groups; hold a tile to change them.
 */
object MoreMenu {
    enum class Group(val label: String, val color: Int) {
        TRAINING("TRAINING", 0xFF4EA1FF.toInt()), BODY("BODY", 0xFF3DD68C.toInt()), PLACES("PLACES", 0xFFFFB057.toInt()), APP("APP", 0xFF9AA3B2.toInt())
    }

    /** In the order shown. The names are saved: don't rename them. */
    enum class Item(val group: Group, val icon: String, val label: String) {
        GOALS(Group.TRAINING, "◎", "Goals"), SUBT(Group.TRAINING, "⏱", "SubT"), POWER(Group.TRAINING, "ϟ", "Power"), RACE(Group.TRAINING, "⚑", "Race"),
        TRENDS(Group.TRAINING, "📈", "Trends"), MECHANICS(Group.TRAINING, "◔", "Mechanics"), STREAKS(Group.TRAINING, "✦", "Streaks"), YEARS(Group.TRAINING, "▤", "Years"), REPORTS(Group.TRAINING, "✺", "Reports"),
        RECOVERY(Group.BODY, "♥", "Recovery"), FOOD(Group.BODY, "🍽", "Food"), GYM(Group.BODY, "🏋", "Gym"),
        ROUTES(Group.PLACES, "📍", "Routes"), HIKES(Group.PLACES, "⛰", "Hikes"), TRAVEL(Group.PLACES, "✈", "Travel"),
        NEEDS_LOOK(Group.APP, "⚠", "Needs a look"), REORDER(Group.APP, "↕", "Reorder Today"), WIDGETS(Group.APP, "▦", "Widgets"), SETTINGS(Group.APP, "⚙", "Settings"),
        INTERVALS(Group.APP, "↗", "intervals.icu"), DEVICES(Group.APP, "⌚", "Devices"),
    }

    const val COUNT = 4
    val DEFAULT = listOf(Item.ROUTES, Item.TRAVEL, Item.GOALS, Item.FOOD)

    // ---------------------------------------------------------------- pure

    /** The saved four; names no longer known are dropped and filled up from the first choice, so there are always [COUNT]. */
    fun parse(saved: String?): List<Item> {
        val l = saved.orEmpty().split(',').mapNotNull { n -> Item.entries.firstOrNull { it.name == n } }.distinct().take(COUNT)
        return (l + (DEFAULT + Item.entries).filter { it !in l }).distinct().take(COUNT)
    }

    /** [out] makes room for [into], in the same place. */
    fun swap(four: List<Item>, out: Item, into: Item): List<Item> = if (into in four) four else four.map { if (it == out) into else it }

    /** The groups under the row of four: what is in the row isn't said twice, an empty group isn't shown. */
    fun groups(top: List<Item>): List<Pair<Group, List<Item>>> =
        Group.entries.map { g -> g to Item.entries.filter { it.group == g && it !in top } }.filter { it.second.isNotEmpty() }

    // ---------------------------------------------------------------- on the phone

    private fun sp(ctx: Context) = ctx.getSharedPreferences("more_menu", Context.MODE_PRIVATE)
    fun fourOn(ctx: Context): Boolean = sp(ctx).getBoolean("four_on", false)
    fun setFourOn(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("four_on", on).apply()
    fun four(ctx: Context): List<Item> = parse(sp(ctx).getString("four", null))
    fun saveFour(ctx: Context, l: List<Item>) = sp(ctx).edit().putString("four", l.joinToString(",") { it.name }).apply()

    /** The sheet, just above the tab bar ([bar]). */
    fun open(a: Activity, bar: View, onPick: (Item) -> Unit) {
        val d = Dialog(a)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val ui = GymUi(a)
        val r = ui.dp(22).toFloat()
        val scroll = ScrollView(a).apply { isVerticalScrollBarEnabled = false }
        fun draw() { scroll.removeAllViews(); scroll.addView(view(a, { d.dismiss(); onPick(it) }) { draw() }) }
        draw()
        d.setContentView(scroll)
        d.setCanceledOnTouchOutside(true)
        d.window?.apply {
            setBackgroundDrawable(GradientDrawable().apply { setColor(0xFF1C212B.toInt()); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) })
            setGravity(Gravity.BOTTOM)
            attributes = attributes.apply { y = (bar.height - bar.paddingBottom).coerceAtLeast(0) }
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        d.show()
    }

    /** What the sheet shows. [onChange]: the four were changed, draw again. */
    fun view(a: Activity, onPick: (Item) -> Unit, onChange: () -> Unit): View {
        val ui = GymUi(a)
        val on = fourOn(a)
        val top = if (on) four(a) else emptyList()
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(14)) }
        col.addView(View(a).apply { background = GradientDrawable().apply { cornerRadius = ui.dp(2).toFloat(); setColor(0xFF4A5262.toInt()) } },
            LinearLayout.LayoutParams(ui.dp(38), ui.dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        fun head(t: String, color: Int, right: String? = null) {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(ui.dp(4), ui.dp(12), ui.dp(4), ui.dp(6)) }
            row.addView(TextView(a).apply { text = t; textSize = 12f; letterSpacing = 0.08f; setTextColor(color); typeface = android.graphics.Typeface.DEFAULT_BOLD },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            right?.let { row.addView(TextView(a).apply { text = it; textSize = 12f; setTextColor(GymColors.DIM) }) }
            col.addView(row)
        }
        fun tiles(l: List<Item>, bg: Int, hold: ((Item) -> Unit)?) = l.chunked(COUNT).forEachIndexed { n, part ->
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            for (k in 0 until COUNT) {
                val i = part.getOrNull(k)
                val t: View = if (i == null) View(a) else LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    minimumHeight = ui.dp(64)
                    setPadding(ui.dp(2), ui.dp(6), ui.dp(2), ui.dp(6))
                    background = GradientDrawable().apply { cornerRadius = ui.dp(13).toFloat(); setColor(bg) }
                    addView(TextView(a).apply { text = i.icon; textSize = 19f; gravity = Gravity.CENTER; setTextColor(i.group.color) })
                    addView(TextView(a).apply { text = i.label; textSize = 12.5f; gravity = Gravity.CENTER; maxLines = 2; setTextColor(GymColors.TEXT) })
                    contentDescription = i.label
                    setOnClickListener { onPick(i) }
                    // an amber dot while a battery is too low for the next run
                    if (i == Item.DEVICES && runCatching { DeviceData.low(a).isNotEmpty() }.getOrDefault(false)) {
                        contentDescription = "${i.label}, a battery is low"
                        foreground = android.graphics.drawable.LayerDrawable(arrayOf(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(GymColors.WARN) })).apply {
                            setLayerGravity(0, Gravity.TOP or Gravity.END); setLayerSize(0, ui.dp(8), ui.dp(8)); setLayerInsetEnd(0, ui.dp(9)); setLayerInsetTop(0, ui.dp(8)) }
                    }
                    if (hold != null) setOnLongClickListener { hold(i); true }
                }
                row.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (k > 0) marginStart = ui.dp(7) })
            }
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (n > 0) topMargin = ui.dp(7) })
        }
        fun choose(title: String, l: List<Item>, use: (Item) -> List<Item>) {
            AlertDialog.Builder(a).setTitle(title).setItems(l.map { "${it.icon}   ${it.label}" }.toTypedArray()) { _, n -> saveFour(a, use(l[n])); onChange() }
                .setNegativeButton("Cancel", null).show()
        }
        if (on) {
            head("★ YOUR FOUR", GymColors.TEXT, "hold a tile to change")
            tiles(top, 0xFF22344F.toInt()) { i -> choose("Instead of ${i.label}", Item.entries.filter { it !in top }) { swap(top, i, it) } }
        }
        for ((g, l) in groups(top)) {
            head(g.label, g.color)
            tiles(l, 0xFF262C38.toInt(), if (!on) null else { i -> choose("Put ${i.label} on top instead of", top) { swap(top, it, i) } })
        }
        return col
    }
}
