package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The last 30 notifications this app showed, on this phone only: time, words and the page each one opens. */
object NotifyLog {
    const val MAX = 30
    private const val K = "list"

    data class Note(val at: Long, val id: Int, val title: String, val text: String, val open: String?,
                    /** When it stops applying; when and why the app took it away. */ val until: Long = 0L, val goneAt: Long = 0L, val why: String? = null)

    /** [list] with [n] in front, at most [MAX]; the same notice shown again within an hour only gets the new time. Pure. */
    fun put(list: List<Note>, n: Note): List<Note> =
        (listOf(n) + list.filterNot { it.id == n.id && it.title == n.title && it.text == n.text && n.at - it.at < 3_600_000L }).take(MAX)

    fun toJson(l: List<Note>): String = JSONArray().apply { l.forEach { put(JSONObject().put("a", it.at).put("i", it.id).put("t", it.title).put("x", it.text).putOpt("o", it.open).put("u", it.until).put("g", it.goneAt).putOpt("w", it.why)) } }.toString()
    fun fromJson(s: String?): List<Note> = runCatching {
        val a = JSONArray(s ?: return emptyList())
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Note(it.getLong("a"), it.optInt("i"), it.optString("t"), it.optString("x"), it.optString("o").ifEmpty { null }, it.optLong("u"), it.optLong("g"), it.optString("w").ifEmpty { null }) }
    }.getOrDefault(emptyList())

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("notify_log", Context.MODE_PRIVATE)
    fun all(ctx: Context): List<Note> = fromJson(sp(ctx).getString(K, null))
    fun clear(ctx: Context) = sp(ctx).edit().remove(K).apply()

    /** Keeps a notice that was just shown; [open] is the page it opens. Never throws: a notice must not fail over its copy. */
    @Synchronized fun add(ctx: Context, id: Int, title: String, text: String, open: Intent?, until: Long? = null) {
        runCatching { sp(ctx).edit().putString(K, toJson(put(all(ctx), Note(System.currentTimeMillis(), id, title, text, open?.toUri(Intent.URI_INTENT_SCHEME), until ?: NoticeOrder.life(id, java.time.LocalDateTime.now())?.let { System.currentTimeMillis() + it } ?: 0L)))).apply() }
            .onFailure { DebugLog.error("notice not kept in the list", it) }
    }

    /** The newest notice [id] was taken away by the app, and why. */
    @Synchronized fun gone(ctx: Context, id: Int, why: String, at: Long = System.currentTimeMillis()) { runCatching {
        val l = all(ctx); val i = l.indexOfFirst { it.id == id }; if (i < 0 || l[i].goneAt > 0) return
        sp(ctx).edit().putString(K, toJson(l.toMutableList().also { it[i] = it[i].copy(goneAt = at, why = why) })).apply()
    } }
    /** What the app took away on [today], last one first. Pure. */
    fun cleared(l: List<Note>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()) = l.filter { it.goneAt > 0 && Instant.ofEpochMilli(it.goneAt).atZone(zone).toLocalDate() == today }.sortedByDescending { it.goneAt }

    /** The page [n] opens; only this app's own pages. */
    fun intent(ctx: Context, n: Note): Intent? = n.open?.let { runCatching { Intent.parseUri(it, Intent.URI_INTENT_SCHEME) }.getOrNull() }?.takeIf { it.component?.packageName == ctx.packageName }
        ?.apply { selector = null; flags = 0 }

    /** "Today 14:32", "Yesterday 09:10" or "Thu 17 Dec 09:10". Pure. */
    fun time(at: Long, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String {
        val t = Instant.ofEpochMilli(at).atZone(zone)
        val day = when (t.toLocalDate()) { today -> "Today"; today.minusDays(1) -> "Yesterday"; else -> Gym.dayLabel(t.toLocalDate()) }
        return "$day %02d:%02d".format(t.hour, t.minute)
    }
}

/** Bell on Today: the last 30 notifications; tap one for the page it was about. */
class NoticesActivity : Activity() {
    private var showCleared = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ui = GymUi(this)
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col); setContentView(sv)
        draw(ui, col)
    }

    private fun draw(ui: GymUi, col: LinearLayout) {
        col.removeAllViews()
        val l = NotifyLog.all(this)
        ui.header(col, "Notifications", if (l.isEmpty()) "The last ${NotifyLog.MAX} show here" else "The last ${l.size} · on this phone only")
        // the one-time question about a kind you keep swiping away
        for (k in NoticeState.open(this).sorted()) runCatching {
            val kind = NotifySettings.cat(k); val c = ui.card(col)
            ui.text(c, "Show \"${kind.label}\" less often?", 15f, GymColors.TEXT, bold = true); ui.text(c, NoticeOrder.ASK_TEXT, 13.5f, GymColors.DIM, top = 2)
            fun answer(weekly: Boolean, off: Boolean = false) { NoticeState.answer(this, k, weekly, off); getSystemService(android.app.NotificationManager::class.java)?.cancel(NoticeOrder.ASK_ID); draw(ui, col) }
            ui.smallButtons(c, listOf(Triple("Once a week", false) { answer(true) }, Triple("Keep", false) { answer(false) }, Triple("Off", false) { answer(false, true) }))
        }
        if (l.isEmpty()) { ui.text(ui.card(col), "Nothing yet. From this version on, every notification this app shows is kept here.", 14f, GymColors.DIM); return }
        val today = LocalDate.now()
        val gone = NotifyLog.cleared(l, today)
        // the question has its own card above; what was cleared today is in the closed line at the bottom
        for (n in l - gone.toSet()) {
            if (n.id == NoticeOrder.ASK_ID) continue
            val c = ui.card(col)
            val open = NotifyLog.intent(this, n)
            ui.text(c, NotifyLog.time(n.at, today), 12f, GymColors.FAINT)
            ui.text(c, n.title, 15f, GymColors.TEXT, bold = true, top = 2)
            if (n.text.isNotBlank()) ui.text(c, n.text, 13.5f, GymColors.DIM, top = 2)
            if (open != null) {
                ui.text(c, "Open ›", 13f, GymColors.LINK, top = 6)
                c.setOnClickListener { runCatching { startActivity(open) }.onFailure { ui.toast("That page can't be opened any more") } }
            }
        }
        val old = l
        ui.text(col, "Clear the list", 14f, GymColors.LINK, top = 6).apply { setPadding(ui.dp(4), ui.dp(12), ui.dp(12), ui.dp(12)) }.setOnClickListener {
            NotifyLog.clear(this); draw(ui, col)
            UndoBar.show(this, "List cleared") { getSharedPreferences("notify_log", MODE_PRIVATE).edit().putString("list", NotifyLog.toJson(old)).apply(); draw(ui, col) }
        }
        if (gone.isNotEmpty()) {
            ui.text(col, "Cleared today · ${gone.size} " + if (showCleared) "▾" else "›", 14f, GymColors.DIM).apply { setPadding(ui.dp(4), ui.dp(8), ui.dp(12), ui.dp(12)) }.setOnClickListener { showCleared = !showCleared; draw(ui, col) }
            if (showCleared) for (n in gone) {
                val c = ui.card(col); val open = NotifyLog.intent(this, n)
                ui.text(c, "Came " + NotifyLog.time(n.at, today).replaceFirstChar { it.lowercase() }.removePrefix("today "), 12f, GymColors.FAINT); ui.text(c, n.title, 15f, GymColors.TEXT, bold = true, top = 2)
                ui.text(c, "Cleared ${NotifyLog.time(n.goneAt, today).removePrefix("Today ")} · ${n.why}", 13.5f, GymColors.DIM, top = 2)
                if (open != null) { ui.text(c, "Open ›", 13f, GymColors.LINK, top = 6); c.setOnClickListener { runCatching { startActivity(open) }.onFailure { ui.toast("That page can't be opened any more") } } }
            }
        }
    }
}
