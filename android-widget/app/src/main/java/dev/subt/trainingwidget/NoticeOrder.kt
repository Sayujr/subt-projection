package dev.subt.trainingwidget

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * The app's notices in order instead of newest first: what to do today, by what runs out first; then this week; then what can wait.
 * Urgent ones ([NOW_IDS]) stand on their own. Reports share one line from two on; the rest become one stack from four on.
 * A notice that no longer applies goes away by itself and is kept, with the reason, behind the bell. Live cards are never touched, and
 * nothing here makes a sound or looks by itself: it runs when a notice is sent, tapped or swiped, and after a refresh.
 */
object NoticeOrder {
    const val NOW_ID = 202
    const val LATER_ID = 203
    const val ASK_ID = 204
    const val NOW = "tt_now"
    const val LATER = "tt_later"
    const val STACK_AT = 4
    const val EXTRA = "tt_notice"
    private const val UNTIL = "tt_until"
    private const val UPDATE = 40

    enum class Rank { TODAY, WEEK, LATER }

    /** About to run out, or something failed: on its own unless you stack it, never held, never asked about. */
    val NOW_IDS = setOf(25, 62, 63, 65, DeviceNotify.STRAP_ID, BackupAuto.NOTIFY_ID, NavCheckIn.NOTE_ID)
    /** The answer to a button you tapped. */
    private val RESULTS = setOf(IcuUndo.RESULT_ID, PhaseNotify.LOAD_ADD_RESULT_ID, LongBoostNotify.RESULT_ID)
    /** Today's tasks: these get Later and Not today. */
    val TASKS = setOf(7, 8, 61, 64, 80, TravelNotify.LONG_ID, TravelNotify.STEPS_ID, TravelNotify.STEPS_RISK_ID, FoodAlerts.WEIGH_ID, FoodAlerts.CLOSE_ID, DeviceNotify.ID)

    /** Null: a live card, kept out of the order. */
    fun rank(id: Int): Rank? = when (id) {
        RaceNotify.PRICE_ID, RaceNotify.TAPER_ID, PriceWatch.ID -> Rank.WEEK
        else -> when (NotifyChannels.channelFor(id)) {
            NotifyChannels.NAV, NotifyChannels.NAV_ALERT, NotifyChannels.WATTSON_LIVE, NotifyChannels.WATTSON_END -> null
            NotifyChannels.RW_TODAY, NotifyChannels.GYM, NotifyChannels.WATCH, NotifyChannels.HEALTH, NotifyChannels.BEDTIME -> Rank.TODAY
            NotifyChannels.LOAD, NotifyChannels.RW_AHEAD, NotifyChannels.TRAVEL, NotifyChannels.CHANGES, NotifyChannels.RECOVERY -> Rank.WEEK
            else -> Rank.LATER
        }
    }

    /** Your choice's default: stacked, except what is urgent and app updates. */
    fun stacksByDefault(id: Int) = id !in NOW_IDS && id != UPDATE && id != ASK_ID && id != 60

    /** Which stack each of [ids] is in: null is on its own. [stacks]: may this one be stacked; [open]: the main stack is already there. */
    fun groups(ids: Collection<Int>, stacks: (Int) -> Boolean, open: Boolean): Map<Int, String?> {
        val may = ids.filter { rank(it) != null && stacks(it) }
        val later = may.filter { rank(it) == Rank.LATER }; val main = may - later.toSet()
        return ids.associateWith { when { it in later -> LATER; it in main && (open || main.size >= STACK_AT) -> NOW; else -> null } }
    }

    private const val MAX = 9_999_999_999_999L
    /** Sorts by rank, then by what runs out first ([until], ms; none: last), then newest first. */
    fun key(r: Rank, until: Long?, at: Long) = "%d-%013d-%013d".format(java.util.Locale.ROOT, r.ordinal, until ?: MAX, MAX - at)

    /** Only about today's run; gone once it is done. And the gym's. */
    val RUN = setOf(7, 8, 24, 25)
    val GYM = setOf(60, 61, 62, 63, 64, 80, 81)
    private val TOMORROW = setOf(20, 23, TravelNotify.PLAN_ID)
    private val TODAY_ONLY = RUN + GYM + setOf(1, 2, 21, 65, 66, 71, 82, 89, TravelNotify.LONG_ID, TravelNotify.STEPS_ID, TravelNotify.STEPS_RISK_ID, TravelNotify.UPNEXT_ID, BodyClockAlarm.NOTE_ID,
        PhaseNotify.RACE_MORNING_ID, 121, FoodAlerts.WEIGH_ID, FoodAlerts.CLOSE_ID, DeviceNotify.ID)
    private val WEEK_ONLY = setOf(70, 73, FoodAlerts.OVER_ID, HikeNotify.NOTIFY_ID)

    /** Milliseconds after which a notice no longer applies, or null when it stays until you deal with it. */
    fun life(id: Int, now: LocalDateTime): Long? {
        fun to(d: LocalDate) = Duration.between(now, d.atTime(23, 59)).toMillis().coerceAtLeast(60_000L)
        val d = now.toLocalDate()
        return when (id) { 25 -> 90 * 60_000L; in TODAY_ONLY -> to(d); in TOMORROW -> to(d.plusDays(1)); in WEEK_ONLY -> to(d.with(java.time.temporal.TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))); else -> null }
    }

    /** Why a notice whose time is up went away. */
    fun expired(id: Int) = when (id) { 25 -> "the window is over"; 62, 63, 65 -> "too late to leave for the gym"; DeviceNotify.ID -> "that day or run is over"; in WEEK_ONLY -> "the week is over"; else -> "its day is over" }

    fun more(titles: List<String>): Pair<String, String> = (if (titles.size == 1) titles[0] else "${titles.size} more to read") to titles.joinToString(" · ") { it.take(40) }

    /** What to take away, and why. */
    data class Facts(val runDone: Boolean = false, val gymDone: Boolean = false, val batteryLow: Boolean = true, val update: Boolean = true, val weighed: Boolean = false, val dayClosed: Boolean = false,
                     val foodArrived: Boolean = false, val carbsLogged: Boolean = false)
    fun over(shown: Collection<Int>, f: Facts): Map<Int, String> = shown.mapNotNull { id -> when {
        f.runDone && id in RUN -> id to "the run is done"
        f.gymDone && (id in GYM || id == 65) -> id to "the gym session is done"
        !f.batteryLow && id == DeviceNotify.ID -> id to "nothing is low any more"
        !f.update && id == UPDATE -> id to "the update is installed"
        f.weighed && id == FoodAlerts.WEIGH_ID -> id to "you weighed in"
        f.dayClosed && id == FoodAlerts.CLOSE_ID -> id to "the day came from Cadence"
        f.foodArrived && id == 121 -> id to "the food arrived"
        f.carbsLogged && (id == LongRunNotify.ASK_ID || id == LongRunNotify.REPORT_ID) -> id to "you answered it"
        else -> null } }.toMap()

    /** When Later brings a notice back: in 2 hours, or just before quiet hours; null when today has no room for that. */
    fun laterAt(now: LocalDateTime): LocalDateTime? {
        fun ok(t: LocalDateTime) = t.toLocalDate() == now.toLocalDate() && !QuietHours.isQuiet(t)
        if (QuietHours.isQuiet(now)) return null
        now.plusHours(2).takeIf { ok(it) }?.let { return it }
        val end = if (QuietHours.none || QuietHours.from <= now.hour * 60 + now.minute) now.toLocalDate().atTime(23, 45) else now.toLocalDate().atTime(QuietHours.from / 60, QuietHours.from % 60).minusMinutes(10)
        return end.takeIf { ok(it) && Duration.between(now, it).toMinutes() >= 15 }
    }

    // ---------------------------------------------------------------- sending

    private fun nm(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)
    private fun ms(t: LocalDateTime) = t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    /** Notices waiting here with their buttons; the stored copy is for when the app was closed meanwhile. */
    private val kept = ConcurrentHashMap<Int, Notification>()

    /**
     * Every notice except the live cards goes out here. False when it is switched off or you said not today. During a run with Wattson or
     * navigation, everything that isn't urgent or an answer to your tap waits until the run ends.
     */
    fun send(ctx: Context, id: Int, b: Notification.Builder, until: Long? = null): Boolean {
        val r = rank(id); val at = System.currentTimeMillis(); val kind = NotifySettings.kind(id)
        if (kind != null && !NoticeState.allowed(ctx, kind, id in NOW_IDS, at)) { DebugLog.decision(ctx, "notice $id not shown: $kind is off, hidden today or already shown this week"); return false }
        val now = LocalDateTime.now(); val end = until?.takeIf { it > at } ?: life(id, now)?.let { at + it }
        if (r != null) {
            b.setSortKey(key(r, end, at)).setGroup(if (r == Rank.LATER && stacks(ctx, id)) LATER else "tt_$id").addExtras(Bundle().apply { putLong(UNTIL, end ?: 0L) })
                .setDeleteIntent(pending(ctx, NoticeReceiver.GONE, id))
            end?.let { b.setTimeoutAfter((it - at).coerceAtLeast(60_000L)) }
            buttons(ctx, id, b, now)
        }
        val n = b.build(); kind?.let { NoticeState.shown(ctx, it, at) }
        if (r != null && id !in NOW_IDS && id !in RESULTS && live(ctx)) { keep(ctx, id, n, 0L); DebugLog.decision(ctx, "notice $id waits until the run ends"); return true }
        nm(ctx)?.notify(id, n); fold(ctx, id to n)
        return true
    }

    /** Later and Not today on today's tasks. Android shows three buttons at most. */
    private fun buttons(ctx: Context, id: Int, b: Notification.Builder, now: LocalDateTime) {
        if (id !in TASKS) return
        val n = b.build().actions?.size ?: 0
        if (n < 3 && laterAt(now) != null) b.addAction(Notification.Action.Builder(null, "Later", pending(ctx, NoticeReceiver.LATER, id)).build())
        if (n < 2) b.addAction(Notification.Action.Builder(null, "Not today", pending(ctx, NoticeReceiver.NOT_TODAY, id)).build())
    }

    private fun pending(ctx: Context, action: String, id: Int) = PendingIntent.getBroadcast(ctx, id, Intent(ctx, NoticeReceiver::class.java).setAction(action).putExtra(EXTRA, id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun stacks(ctx: Context, id: Int) = NotifySettings.kind(id)?.let { NotifySettings.stacked(ctx, it, stacksByDefault(id)) } ?: stacksByDefault(id)
    private fun active(ctx: Context): List<Pair<Int, Notification>> = runCatching { nm(ctx)?.activeNotifications?.map { it.id to it.notification } }.getOrNull().orEmpty()

    /** A run is being coached or navigated: one of the two live cards is up. */
    fun live(ctx: Context) = active(ctx).any { (id, n) -> (id == WattsonService.NOTE_ID || id == NavService.NOTE_ID) && n.flags and Notification.FLAG_ONGOING_EVENT != 0 }

    private fun title(n: Notification) = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
    private fun until(n: Notification) = n.extras.getLong(UNTIL, 0L).takeIf { it > 0 }

    /** Puts what is shown into its stack. [just]: sent a moment ago, Android may not list it yet. A stack stays until it is empty. */
    internal fun fold(ctx: Context, just: Pair<Int, Notification>? = null) {
        val nm = nm(ctx) ?: return; val all = active(ctx)
        val on = (all.filter { it.first != just?.first } + listOfNotNull(just)).filter { (id, _) -> id != NOW_ID && id != LATER_ID && rank(id) != null }.toMap()
        val g = groups(on.keys, { stacks(ctx, it) }, on.values.any { it.group == NOW })
        for ((group, id) in listOf(NOW to NOW_ID, LATER to LATER_ID)) {
            val l = on.filter { g[it.key] == group }
            if (l.isEmpty()) { if (all.any { it.first == id }) nm.cancel(id); continue }   // nothing left under it, so nothing goes with it
            for ((i, n) in l) if (n.group != group) runCatching {
                val b = Notification.Builder.recoverBuilder(ctx, n).setGroup(group).setOnlyAlertOnce(true)
                until(n)?.let { b.setTimeoutAfter((it - System.currentTimeMillis()).coerceAtLeast(60_000L)) }
                nm.notify(i, b.build())
            }
            if (l.size < 2) continue
            val s = l.values.sortedBy { it.sortKey }; val t = s.map { title(it) }
            val (title, text) = if (group == LATER) more(t) else t[0] to t.drop(1).joinToString(" · ") { it.take(40) }
            val open = PendingIntent.getActivity(ctx, id, Intent(ctx, NoticesActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val b = Notification.Builder(ctx, s[0].channelId).setSmallIcon(R.drawable.ic_notify).setContentTitle(title).setContentText(text)
                .setStyle(Notification.InboxStyle().also { x -> t.take(6).forEach { x.addLine(it) } })
                .setGroup(group).setGroupSummary(true).setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN).setOnlyAlertOnce(true).setContentIntent(open).setAutoCancel(false)
            // never outlives what is in it
            s.map { until(it) }.takeIf { null !in it }?.maxOf { it!! }?.let { b.setTimeoutAfter((it - System.currentTimeMillis()).coerceAtLeast(60_000L)) }
            runCatching { nm.notify(id, b.build()) }
        }
    }

    /** Takes a notice away and keeps why. */
    fun clear(ctx: Context, id: Int, why: String) { nm(ctx)?.cancel(id); NotifyLog.gone(ctx, id, why) }

    /** An Undo or Restore that worked: every notice still offering it goes. */
    fun undone(ctx: Context, undo: String) = runCatching {
        val a = IcuUndo.action(ctx, undo).actionIntent
        for ((id, n) in active(ctx)) if (n.actions?.any { it.actionIntent == a } == true) { NotifySettings.kind(id)?.let { NoticeState.answered(ctx, it) }; clear(ctx, id, "you undid it") }
        fold(ctx)
    }.onFailure { DebugLog.error("undone notice not cleared", it) }

    /** Of [ids], what you already did, and why it can go. */
    private fun done(ctx: Context, ids: Set<Int>): Map<Int, String> {
        val today = LocalDate.now(); val s = Prefs.snapshot(ctx)?.takeIf { it.today == today.toString() }
        val runs = s?.workouts.orEmpty().filter { it.type.contains("Run", true) }
        fun ask(vararg i: Int, f: () -> Boolean) = i.any { it in ids } && runCatching(f).getOrDefault(false)
        return over(ids, Facts(runs.any { it.status == WorkoutStatus.DONE } && runs.none { it.status != WorkoutStatus.DONE }, GymStore.isDone(ctx, today),
            !ask(DeviceNotify.ID) { DeviceData.low(ctx).isEmpty() }, !ask(UPDATE) { Updater.available(ctx) == null },
            ask(FoodAlerts.WEIGH_ID) { FoodAlerts.weighedOn(ctx, today) }, ask(FoodAlerts.CLOSE_ID) { FoodAlerts.closed(ctx, today) }, ask(121) { FoodStore.get(ctx, today.minusDays(1)) != null },
            ask(LongRunNotify.ASK_ID, LongRunNotify.REPORT_ID) { LongRunNotify.answered(ctx) }))
    }

    /** After a refresh. */
    fun sweep(ctx: Context) {
        if (!live(ctx)) release(ctx)
        val ids = active(ctx).map { it.first }.toSet(); if (ids.isEmpty()) return
        val gone = done(ctx, ids)
        for ((i, why) in gone) clear(ctx, i, why)
        if (gone.isNotEmpty()) DebugLog.decision(ctx, "notices taken away: $gone")
        fold(ctx)
    }

    // ---------------------------------------------------------------- Later, and waiting for the end of a run

    private fun keep(ctx: Context, id: Int, n: Notification, at: Long) { kept[id] = n
        NoticeState.keep(ctx, NoticeState.Kept(id, title(n), n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty(), at, until(n) ?: 0L, NotifyLog.all(ctx).firstOrNull { it.id == id }?.open)) }

    /** False when today has no room for it. */
    fun later(ctx: Context, id: Int, now: LocalDateTime = LocalDateTime.now()): Boolean {
        val n = active(ctx).firstOrNull { it.first == id }?.second; val at = laterAt(now)
        if (n == null || at == null) return false
        keep(ctx, id, n, ms(at)); nm(ctx)?.cancel(id); fold(ctx)
        WorkManager.getInstance(ctx).enqueueUniqueWork("notice-later-$id", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<NoticeLaterWorker>().setInitialDelay(Duration.between(now, at).toMillis(), TimeUnit.MILLISECONDS).build())
        return true
    }

    /** Shows what waited, most important first; what is out of date by now only goes to the list behind the bell. */
    @Synchronized fun release(ctx: Context) {
        val now = System.currentTimeMillis(); val due = NoticeState.kept(ctx).filter { it.at <= now + 30_000L }; if (due.isEmpty() || live(ctx)) return
        NoticeState.drop(ctx, due.map { it.id }.toSet())
        val gone = runCatching { done(ctx, due.map { it.id }.toSet()) }.getOrDefault(emptyMap())
        for (k in due.sortedBy { rank(it.id) }) runCatching {
            val n = kept.remove(k.id)
            if (k.until in 1..now) { NotifyLog.gone(ctx, k.id, expired(k.id)); return@runCatching }
            gone[k.id]?.let { NotifyLog.gone(ctx, k.id, it); return@runCatching }
            val b = if (n != null) Notification.Builder.recoverBuilder(ctx, n) else Notifier.plain(ctx, k.id, k.title, k.text, k.open?.let { NotifyLog.intent(ctx, NotifyLog.Note(0, k.id, "", "", it)) } ?: Intent(ctx, NoticesActivity::class.java), FoodAlerts.actions(ctx, k.id) + DeviceNotify.actions(ctx, k.id)).also { buttons(ctx, k.id, it, LocalDateTime.now()) }
            b.setSortKey(key(rank(k.id) ?: Rank.LATER, k.until.takeIf { it > 0 }, now)).setGroup("tt_${k.id}").setDeleteIntent(pending(ctx, NoticeReceiver.GONE, k.id)).addExtras(Bundle().apply { putLong(UNTIL, k.until) })
            if (k.until > 0) b.setTimeoutAfter((k.until - now).coerceAtLeast(60_000L))
            val out = b.build(); nm(ctx)?.notify(k.id, out); fold(ctx, k.id to out)
        }.onFailure { DebugLog.error("waiting notice ${k.id} not shown", it) }
    }

    // ---------------------------------------------------------------- "less often?"

    /** One question per kind, after five swipes in a row: here as a notice, and as a card behind the bell until you answer. */
    internal fun ask(ctx: Context, kind: String) {
        fun a(label: String, what: String, n: Int) = Notification.Action.Builder(null, label, PendingIntent.getBroadcast(ctx, ASK_ID * 10 + n, Intent(ctx, NoticeReceiver::class.java).setAction(what).putExtra("kind", kind),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()
        val c = NotifySettings.cat(kind)
        Notifier.show(ctx, NotifyChannels.APP, ASK_ID, "Show \"${c.label}\" less often?", ASK_TEXT, "NOTICES", a("Once a week", NoticeReceiver.WEEKLY, 1), listOf(a("Keep", NoticeReceiver.KEEP, 2), a("Off", NoticeReceiver.OFF, 3)))
    }
    const val ASK_TEXT = "You swiped it away five times in a row. Nothing changes unless you choose."

    /** A page opened from a notice: that kind isn't being ignored. */
    fun watchOpens(app: Application) = app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(a: Activity) { runCatching { val id = a.intent?.getIntExtra(EXTRA, 0) ?: 0; if (id != 0) { a.intent.removeExtra(EXTRA); NotifySettings.kind(id)?.let { NoticeState.answered(a, it) }; fold(a) } } }
        override fun onActivityCreated(a: Activity, b: Bundle?) {}
        override fun onActivityStarted(a: Activity) {}
        override fun onActivityPaused(a: Activity) {}
        override fun onActivityStopped(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
        override fun onActivityDestroyed(a: Activity) {}
    })
}

/** What each kind of notice did lately on this phone: swipes in a row, hidden today, last shown, and notices that wait. */
object NoticeState {
    const val ASK_AFTER = 5
    private const val WEEK_MS = 6 * 86_400_000L + 12 * 3_600_000L
    data class Kept(val id: Int, val title: String, val text: String, /** When it comes back; 0: when the run ends. */ val at: Long, val until: Long, val open: String?)

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("notice_state", Context.MODE_PRIVATE)

    fun allowed(ctx: Context, kind: String, urgent: Boolean, at: Long = System.currentTimeMillis()): Boolean = when {
        kind in NotifySettings.OWN_GATE && !NotifySettings.isOn(ctx, NotifySettings.cat(kind)) -> false
        urgent -> true
        sp(ctx).getString("hid_$kind", null) == LocalDate.now().toString() -> false
        else -> !(NotifySettings.weekly(ctx, kind) && at - sp(ctx).getLong("shown_$kind", 0L) < WEEK_MS)
    }
    fun shown(ctx: Context, kind: String, at: Long) = sp(ctx).edit().putLong("shown_$kind", at).apply()
    fun hideToday(ctx: Context, kind: String) = sp(ctx).edit().putString("hid_$kind", LocalDate.now().toString()).apply()
    fun answered(ctx: Context, kind: String) = sp(ctx).edit().remove("ign_$kind").apply()

    /** Counts a swipe; true the one time it reaches five in a row. */
    fun swiped(ctx: Context, kind: String): Boolean {
        val n = sp(ctx).getInt("ign_$kind", 0) + 1; sp(ctx).edit().putInt("ign_$kind", n).apply()
        if (n < ASK_AFTER || sp(ctx).getBoolean("asked_$kind", false) || NotifySettings.weekly(ctx, kind)) return false
        sp(ctx).edit().putBoolean("asked_$kind", true).putStringSet("open", open(ctx) + kind).apply(); return true
    }
    /** Kinds whose question you haven't answered. */
    fun open(ctx: Context): Set<String> = sp(ctx).getStringSet("open", emptySet()).orEmpty().toSet()
    fun answer(ctx: Context, kind: String, weekly: Boolean, off: Boolean = false) { NotifySettings.setWeekly(ctx, kind, weekly); if (off) { NotifySettings.setOn(ctx, NotifySettings.cat(kind), false); DailyRefresh.ensure(ctx) }; sp(ctx).edit().putStringSet("open", open(ctx) - kind).remove("ign_$kind").apply() }

    fun toJson(l: List<Kept>): String = JSONArray().apply { l.forEach { put(JSONObject().put("i", it.id).put("t", it.title).put("x", it.text).put("a", it.at).put("u", it.until).putOpt("o", it.open)) } }.toString()
    fun fromJson(s: String?): List<Kept> = runCatching { val a = JSONArray(s ?: return emptyList()); (0 until a.length()).map { a.getJSONObject(it) }.map { Kept(it.getInt("i"), it.optString("t"), it.optString("x"), it.optLong("a"), it.optLong("u"), it.optString("o").ifEmpty { null }) } }.getOrDefault(emptyList())
    fun kept(ctx: Context) = fromJson(sp(ctx).getString("kept", null))
    @Synchronized fun keep(ctx: Context, k: Kept) = sp(ctx).edit().putString("kept", toJson(kept(ctx).filter { it.id != k.id } + k)).apply()
    @Synchronized fun drop(ctx: Context, ids: Set<Int>) = sp(ctx).edit().putString("kept", toJson(kept(ctx).filter { it.id !in ids })).apply()
}

class NoticeLaterWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result { runCatching { NoticeOrder.release(applicationContext); NoticeOrder.sweep(applicationContext) }; return Result.success() }
}

/** Swiped or timed out, Later, Not today, the end of a run, and the answers to "less often?". */
class NoticeReceiver : BroadcastReceiver() {
    companion object { const val GONE = "gone"; const val LATER = "later"; const val NOT_TODAY = "not_today"; const val RELEASE = "release"; const val WEEKLY = "weekly"; const val KEEP = "keep"; const val OFF = "off"
        /** The run ended. Wattson has its own process, so the waiting is done in the receiver. */
        fun runEnded(ctx: Context) { runCatching { ctx.sendBroadcast(Intent(ctx, NoticeReceiver::class.java).setAction(RELEASE)) } } }

    override fun onReceive(ctx: Context, i: Intent) {
        runCatching {
            val id = i.getIntExtra(NoticeOrder.EXTRA, 0); val kind = NotifySettings.kind(id)
            when (i.action) {
                GONE -> {
                    val end = NotifyLog.all(ctx).firstOrNull { it.id == id }?.until ?: 0L
                    if (end > 0 && System.currentTimeMillis() >= end - 5_000L) NotifyLog.gone(ctx, id, NoticeOrder.expired(id))
                    else if (kind != null && id !in NoticeOrder.NOW_IDS && NoticeState.swiped(ctx, kind)) NoticeOrder.ask(ctx, kind)
                    NoticeOrder.fold(ctx)
                }
                LATER -> { kind?.let { NoticeState.answered(ctx, it) }; if (!NoticeOrder.later(ctx, id)) NoticeOrder.clear(ctx, id, "no time left today to show it again") }
                NOT_TODAY -> { kind?.let { NoticeState.hideToday(ctx, it); NoticeState.answered(ctx, it) }; NoticeOrder.clear(ctx, id, "you said not today"); NoticeOrder.fold(ctx) }
                // the live card needs a moment to go
                RELEASE -> { val p = goAsync(); android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ runCatching { NoticeOrder.release(ctx) }; runCatching { p?.finish() } }, 3_000L) }
                WEEKLY, KEEP, OFF -> { NoticeState.answer(ctx, i.getStringExtra("kind") ?: return, i.action == WEEKLY, i.action == OFF); ctx.getSystemService(NotificationManager::class.java)?.cancel(NoticeOrder.ASK_ID) }
            }
        }.onFailure { DebugLog.error("notice ${i.action}", it) }
    }
}
