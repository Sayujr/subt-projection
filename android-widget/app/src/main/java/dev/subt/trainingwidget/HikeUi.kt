package dev.subt.trainingwidget

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.ConcurrentHashMap

/** The hike cards on Today, the trip view and the Routes page, and what they share with the Hikes page. */
object HikeUi {
    private val lists = ConcurrentHashMap<String, HikeFinder.Found>()
    private val wx = ConcurrentHashMap<String, List<Weather.Combined>>()

    private fun key(ctx: Context, b: HikeBase) = "${b.name}|${RGeo.fmt3(b.at.lat)}|${RGeo.fmt3(b.at.lon)}|${HikeStore.version(ctx)}"

    /**
     * The hikes for [b] from memory, or null while they are found in the background; [after] then runs on the screen's thread. What this
     * phone has comes first, then the network, at most once in 10 minutes per place, so a failed read never redraws in a loop.
     */
    fun list(a: Activity, b: HikeBase, after: () -> Unit): HikeFinder.Found? {
        val k = key(a, b)
        val have = lists[k]
        if (RouteStore.due("hikes|$k", 10 * 60_000L) || (have == null && RouteStore.due("hikes0|$k", 5_000L))) {
            val app = a.applicationContext
            fun tell() = a.runOnUiThread { if (!a.isDestroyed && !a.isFinishing) after() }
            Thread {
                if (have == null) runCatching { lists[k] = HikeFinder.load(app, b, false) }.onSuccess { tell() }.onFailure { DebugLog.error("hikes: list not made", it) }
                if (!Net.offline) {
                    runCatching { lists[k] = HikeFinder.load(app, b, true) }.onFailure { DebugLog.error("hikes: places not looked up", it) }
                    runCatching { wx[k] = HikeFinder.hours(app, b.at, true) }
                    tell()
                    // the places to eat the note names, put on the map once: the drive from each hike
                    runCatching {
                        val places = HikeStore.note(app).places
                        val new = lists[k]?.items.orEmpty().filter { i -> i.hike.eat != null && i.start != null && !i.approx }.count { i -> EatFinder.forHike(app, i, places)?.drive == null && EatFinder.forHike(app, i, places, true)?.drive != null }
                        if (new > 0) tell()
                    }.onFailure { DebugLog.error("hikes: places to eat not found on the map", it) }
                }
            }.start()
        }
        return lists[k]
    }

    fun hours(ctx: Context, b: HikeBase): List<Weather.Combined> = wx[key(ctx, b)] ?: runCatching { HikeFinder.hours(ctx, b.at, false) }.getOrDefault(emptyList())
    fun forget() { lists.clear(); wx.clear(); listOf("hikes|", "hikes0|", "foodtab|", "eatgyms|").forEach { RouteStore.dueAgain(it) } }

    /** One hike in a card: name and rating, the drive, then length, climb and time. [plain]: no tags or reasons. */
    fun hikeLines(ui: GymUi, box: LinearLayout, i: Hikes.Item, why: String?, plain: Boolean, drive: String? = null, eat: Eats.Near? = null, did: Eats.Did? = null, onTap: () -> Unit) {
        val h = i.hike
        val v = LinearLayout(ui.a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(8), 0, ui.dp(4)); setOnClickListener { onTap() } }
        val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        r.addView(TextView(ui.a).apply { text = h.name; textSize = Ui.HEAD; setTextColor(GymColors.TEXT); typeface = android.graphics.Typeface.create("sans-serif-medium", 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        r.addView(TextView(ui.a).apply { text = h.rating?.let { "★ $it" } ?: "no rating"; textSize = if (h.rating != null) Ui.HEAD else Ui.SMALL; setTextColor(if (h.rating != null) GymColors.WARN else GymColors.FAINT); setPadding(ui.dp(8), 0, 0, 0) })
        v.addView(r)
        ui.text(v, drive ?: i.drive?.let { Hikes.driveText(it) } ?: "Drive not known: open it in Google Maps", 13f, if (i.drive == null && drive == null) GymColors.DIM else GymColors.GOOD, top = 2)
        val facts = Hikes.facts(h)
        val tags = h.features.joinToString(" · ")
        if (plain) ui.text(v, listOf(facts, tags).filter { it.isNotEmpty() }.joinToString(" · "), 12.5f, GymColors.DIM, top = 2)
        else {
            if (facts.isNotEmpty()) ui.text(v, facts, 12.5f, GymColors.DIM, top = 2)
            if (tags.isNotEmpty()) ui.text(v, tags, 12.5f, GymColors.LINK, top = 4)
            if (why != null) ui.text(v, why, 12.5f, if (i.worth) GymColors.GOOD else GymColors.DIM, top = 2)
        }
        did?.let { ui.text(v, HikeDone.words(it), 13f, GymColors.GOOD, top = 2) }
        EatsUi.line(ui, v, eat)
        h.closed?.let { ui.text(v, "⚠ $it" + if (h.fullyClosed) "" else ": check first", 12.5f, if (h.fullyClosed) GymColors.BAD else GymColors.WARN, top = 2) }
        if (!plain && h.reviews != null) ui.text(v, "${Hikes.fmt(h.reviews)} reviews · AllTrails" + (HikeStore.note(ui.a).updated?.let { ", " + Hikes.ago(it, LocalDate.now()) } ?: ""), 11.5f, GymColors.FAINT, top = 2)
        box.addView(v)
    }

    private fun titled(ui: GymUi, box: LinearLayout, t: String, open: () -> Unit) {
        val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        r.addView(TextView(ui.a).apply { text = t; textSize = Ui.LEAD; setTextColor(GymColors.TEXT); typeface = android.graphics.Typeface.create("sans-serif-medium", 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        r.addView(TextView(ui.a).apply { text = "See all ›"; textSize = Ui.BODY_S; setTextColor(GymColors.LINK); setPadding(ui.dp(12), ui.dp(6), 0, ui.dp(6)); setOnClickListener { open() } })
        box.addView(r)
    }

    /** "Hikes" on Today and in the trip view, on the days [HikeStore.onToday] says. */
    fun todayCard(a: Activity, col: LinearLayout, onChange: () -> Unit) {
        val ui = GymUi(a)
        val today = LocalDate.now()
        val b = HikeFinder.baseOn(a, today)
        val c = ui.card(col)
        titled(ui, c, "Hikes today") { a.startActivity(HikesActivity.intent(a, b)) }
        // a plan you saved for today comes first
        for (p in HikeStore.plans(a).filter { it.date == today }) {
            val d = Hikes.day(p)
            ui.text(c, "Your plan: ${p.name}", Ui.BODY, bold = true, top = 4)
            ui.text(c, "Leave ${RGeo.hhmm(d.leave)} · hike ${RGeo.hhmm(p.start)} · back ${RGeo.hhmm(d.back)}", 13f, GymColors.GOOD, top = 2)
        }
        if (b == null) { ui.text(c, "Set where you live in Run windows, then hikes near you show here.", 13f, GymColors.DIM, top = 4); return }
        val f = list(a, b, onChange)
        if (f == null) { ui.text(c, "Looking for hikes near ${b.word}…", 13f, GymColors.DIM, top = 4); return }
        val best = best(f.items, 2)
        val places = HikeStore.note(a).places; val did = HikeDone.byHike(a)
        for (i in best) hikeLines(ui, c, i, null, true, eat = EatFinder.forHike(a, i, places), did = did[i.hike.id]) { a.startActivity(HikesActivity.intent(a, b, i.hike.id)) }
        if (best.isEmpty()) ui.text(c, if (f.rated) "No hike near ${b.word} passes your rule. See all shows the rest." else "No rated hikes for ${b.word} yet. See all shows the trails on the map.", 13f, GymColors.DIM, top = 4)
        val w = HikeFinder.day(a, today, b.at, hours(a, b), b.zone)
        ui.text(c, Hikes.dayText(w).replaceFirstChar { it.uppercase() }, 12.5f, GymColors.DIM, top = 6)
    }

    fun best(l: List<Hikes.Item>, n: Int): List<Hikes.Item> = Hikes.list(l, emptySet(), Hikes.Sort.WORTH).filter { it.worth }.take(n)

    /** "Worth a hike" on the Routes page: the best three for the place chosen there. */
    fun routesCard(a: Activity, col: LinearLayout, b: HikeBase, onChange: () -> Unit) {
        val ui = GymUi(a)
        val c = ui.card(col)
        titled(ui, c, "Worth a hike") { a.startActivity(HikesActivity.intent(a, b)) }
        ui.text(c, "Further away needs a better rating", 12.5f, GymColors.DIM)
        val f = list(a, b, onChange)
        if (f == null) { ui.text(c, "Looking for hikes near ${b.word}…", 13f, GymColors.DIM, top = 6); return }
        val best = best(f.items, 3)
        val places = HikeStore.note(a).places; val did = HikeDone.byHike(a)
        for (i in best) hikeLines(ui, c, i, null, true, eat = EatFinder.forHike(a, i, places), did = did[i.hike.id]) { a.startActivity(HikesActivity.intent(a, b, i.hike.id)) }
        if (best.isEmpty()) ui.text(c, if (f.rated) "None near ${b.word} passes your rule." else "No rated hikes for ${b.word} yet. Ask Claude for hikes there, or see the trails on the map.", 13f, GymColors.DIM, top = 6)
    }

    // ---------------------------------------------------------------- Google Maps

    fun open(a: Activity, url: String) {
        runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage("com.google.android.apps.maps")) }
            .onFailure { runCatching { a.startActivity(WidgetRenderer.browserIntent(a, url)) }.onFailure { GymUi(a).toast("No maps app found") } }
    }
    /** What Google Maps is asked for when the exact start isn't known. */
    fun mapsName(h: Hike): String = listOfNotNull(h.name, h.where ?: h.base.takeIf { it != Hikes.HOME }).joinToString(", ")

    fun switchRow(ui: GymUi, box: LinearLayout, t: String, sub: String?, on: Boolean, set: (Boolean) -> Unit): View {
        val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, ui.dp(8)); setOnClickListener { set(!on) } }
        val l = LinearLayout(ui.a).apply { orientation = LinearLayout.VERTICAL }
        ui.text(l, t, Ui.BODY); if (sub != null) ui.text(l, sub, Ui.SMALL, GymColors.DIM)
        r.addView(l, LinearLayout.LayoutParams(0, -2, 1f))
        r.addView(TextView(ui.a).apply { text = if (on) "on" else "off"; textSize = Ui.BODY; setTextColor(if (on) GymColors.GOOD else GymColors.FAINT); setPadding(ui.dp(12), 0, 0, 0) })
        box.addView(r)
        return r
    }
}

/** Friday: the best hike for the weekend, once, from what this phone already has. Off until you switch it on. */
object HikeNotify {
    const val NOTIFY_ID = 194
    const val CAT = "hikes_fri"

    fun checkIfDue(ctx: Context) {
        val c = NotifySettings.cat(CAT)
        val today = LocalDate.now()
        if (today.dayOfWeek != DayOfWeek.FRIDAY || !NotifySettings.isOn(ctx, c) || QuietHours.isQuiet(LocalDateTime.now()) || !NotifySettings.inWindow(LocalTime.now(), NotifySettings.time(ctx, c), 4)) return
        val (sat, sun) = Hikes.weekend(today)
        val b = HikeFinder.baseOn(ctx, sat) ?: return
        // the places may never have been looked up: this runs in the background, once
        Notifier.once(ctx, CAT, today.toString()) {
            val i = HikeUi.best(HikeFinder.load(ctx, b, true).items, 1).firstOrNull() ?: return@once
            val h = HikeFinder.hours(ctx, b.at, true)
            post(ctx, b, i, Hikes.better(listOf(sat, sun).map { HikeFinder.day(ctx, it, b.at, h, b.zone) }))
        }
    }

    private fun post(ctx: Context, b: HikeBase, i: Hikes.Item, better: Hikes.DayWx?) {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        if (!runCatching { PhaseStore.notifyAllowed(ctx, NOTIFY_ID) }.getOrDefault(true)) return
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java) ?: return
        Notifier.ensureChannels(ctx)
        val text = listOfNotNull("${i.hike.name} · ★ ${i.hike.rating} · ${i.drive?.let { Hikes.driveText(it) } ?: ""}", better?.let { "${Hikes.dayName(it.date)} looks better: ${Hikes.dayText(it)}." }).joinToString("\n")
        val page = HikesActivity.intent(ctx, b, i.hike.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val open = PendingIntent.getActivity(ctx, NOTIFY_ID * 10, page, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        runCatching {
            nm.notify(NOTIFY_ID, android.app.Notification.Builder(ctx, Notifier.channelFor(NOTIFY_ID)).setSmallIcon(R.drawable.ic_notify).setContentTitle("A hike this weekend?").setContentText(text)
                .setStyle(android.app.Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build())
        }.onSuccess { NotifyLog.add(ctx, NOTIFY_ID, "A hike this weekend?", text, page) }
    }
}
