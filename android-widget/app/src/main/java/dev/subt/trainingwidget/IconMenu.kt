package dev.subt.trainingwidget

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Icon
import android.os.Build

/** The menu when you hold the app's icon: up to four pages, chosen in Settings › Home screen. */
object IconMenu {
    const val MAX = 4
    private const val K = "icon_menu"

    enum class Item(val key: String, val label: String, val glyph: String) {
        WORKOUT("workout", "Today's workout", "◉"), GYM("gym", "Gym", "🏋"), CALENDAR("calendar", "Calendar", "▦"), WEEK("week", "Week", "▥"),
        PLAN("plan", "Plan", "☑"), WATTSON("wattson", "Wattson", "◎"), HIKES("hikes", "Hikes", "⛰"), ROUTES("routes", "Routes", "📍"),
        TRAVEL("travel", "Travel", "✈"), FOOD("food", "Food", "🍽"), WINDOW("window", "Run window", "☀"), BUSY("busy", "Busy times", "⏱"),
        TRENDS("trends", "Trends", "📈"), STEPS("steps", "Steps", "✦"), GOALS("goals", "Goals", "◎"),
    }

    val DEFAULT = listOf(Item.WORKOUT, Item.GYM, Item.CALENDAR, Item.WEEK)

    /** Stored text to items, in order; unknown ones dropped. Null = never chosen. Pure. */
    fun parse(s: String?): List<Item> = if (s == null) DEFAULT else s.split(',').mapNotNull { k -> Item.entries.firstOrNull { it.key == k.trim() } }.distinct().take(MAX)

    /** [l] with [i] switched on or off; null when all [MAX] places are taken. Pure. */
    fun toggle(l: List<Item>, i: Item): List<Item>? = if (i in l) l - i else if (l.size >= MAX) null else l + i

    private fun sp(ctx: Context) = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)
    fun chosen(ctx: Context): List<Item> = parse(sp(ctx).getString(K, null))
    fun save(ctx: Context, l: List<Item>) { sp(ctx).edit().putString(K, l.joinToString(",") { it.key }).apply(); publish(ctx) }

    fun intent(ctx: Context, i: Item): Intent {
        fun main(tab: String) = Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, tab)
        return when (i) {
            Item.WORKOUT -> main("HOME").putExtra(MainActivity.EXTRA_SCROLL, MainActivity.OPEN_WORKOUT)
            Item.GYM -> Intent(ctx, GymActivity::class.java)
            Item.CALENDAR -> Intent(ctx, CalendarActivity::class.java)
            Item.WEEK -> main("WEEK")
            Item.PLAN -> main("PLAN")
            Item.WATTSON -> main("COACH")
            Item.HIKES -> HikesActivity.intent(ctx)
            Item.ROUTES -> RoutesActivity.intent(ctx).putExtra(RoutesActivity.EXTRA_LIVE, true)
            Item.TRAVEL -> TravelActivity.intent(ctx, TravelActivity.MODE_TRIP)
            Item.FOOD -> Intent(ctx, FoodActivity::class.java)
            Item.WINDOW -> Intent(ctx, RunWindowActivity::class.java)
            Item.BUSY -> Intent(ctx, BusyActivity::class.java)
            Item.TRENDS -> Intent(ctx, TrendsActivity::class.java)
            Item.GOALS -> Intent(ctx, GoalsActivity::class.java)
            Item.STEPS -> main("STREAKS").putExtra(MainActivity.EXTRA_SCROLL, MainActivity.SCROLL_STEPS)
        }.setAction(Intent.ACTION_VIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

    private fun icon(glyph: String): Icon {
        val s = 96
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888); val c = Canvas(b)
        c.drawCircle(s / 2f, s / 2f, s / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1E2330.toInt() })
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.LINK; textSize = 46f; textAlign = Paint.Align.CENTER }
        c.drawText(glyph, s / 2f, s / 2f - (p.descent() + p.ascent()) / 2, p)
        return Icon.createWithBitmap(b)
    }

    /** Puts the chosen pages in the icon's menu. */
    fun publish(ctx: Context) {
        if (Build.VERSION.SDK_INT < 25) return
        runCatching {
            val sm = ctx.getSystemService(ShortcutManager::class.java) ?: return
            sm.dynamicShortcuts = chosen(ctx).mapIndexed { n, i ->
                ShortcutInfo.Builder(ctx, i.key).setShortLabel(i.label).setIcon(icon(i.glyph)).setIntent(intent(ctx, i)).setRank(n).build()
            }
        }.onFailure { DebugLog.error("icon menu not set", it) }
    }
}
