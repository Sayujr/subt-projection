package dev.subt.trainingwidget

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/**
 * Staggering. Time-dependent notifications (run windows, gym hours, today's workout, the morning call, tap results) go
 * out at once. Everything else waits its turn: at most two notifications in any 10 minutes, queued ones at least
 * 20 minutes apart and never within 10 minutes of a time-dependent one. A newer notice with the same id replaces the
 * queued one. A queued notice that is still waiting the next day is sent if it still makes sense then ([LATE_OK], or it has an Undo);
 * the others are kept in the list behind the bell on Today, so none is lost without a word.
 */
object NotifyQueue {
    const val SLOT_MS = 10 * 60_000L
    const val GAP_MS = 20 * 60_000L
    private const val MAX_IN_SLOT = 2

    /** Ids that are tied to a time of day and are never held back (65 "Run, then gym", 114 a travel plan's "Up next", 74 the one-tap add result). */
    val URGENT = setOf(1, 7, 8, 20, 21, 22, 23, 24, 25, 60, 61, 62, 63, 64, 65, 66, 68, 71, PhaseNotify.LOAD_ADD_RESULT_ID, 114, PhaseNotify.RACE_MORNING_ID)

    data class Sent(val at: Long, val urgent: Boolean)
    data class Item(val channel: String, val id: Int, val title: String, val text: String, val tab: String, val day: String, val undo: String? = null)

    fun urgent(id: Int, hasAction: Boolean) = hasAction || id in URGENT

    /** Earliest time at or after [now] a queued notice may go out, given what was sent and the last queued send. */
    fun nextSlot(now: Long, sent: List<Sent>): Long {
        var t = now
        sent.filter { it.urgent }.maxOfOrNull { it.at }?.let { t = maxOf(t, it + SLOT_MS) }
        sent.filter { !it.urgent }.maxOfOrNull { it.at }?.let { t = maxOf(t, it + GAP_MS) }
        // at most MAX_IN_SLOT in any window of SLOT_MS ending at t
        val times = sent.map { it.at }.sortedDescending()
        if (times.size >= MAX_IN_SLOT) t = maxOf(t, times[MAX_IN_SLOT - 1] + SLOT_MS)
        return t
    }

    /** Adds [item] to [queue]; a queued notice with the same id is replaced by the newer one (in its place). */
    fun enqueue(queue: List<Item>, item: Item): List<Item> {
        val i = queue.indexOfFirst { it.id == item.id }
        return if (i >= 0) queue.toMutableList().also { it[i] = item } else queue + item
    }

    /** Not about one day, so still right the next morning: eFTP high, taper, streak, numbers differ, a new version, the Fitness trend, the month's recap, "Home again?", gym without load, backup. */
    val LATE_OK = setOf(3, 4, 5, 6, 40, 72, 88, TravelNotify.HOME_ID, GymLink.NO_LOAD_ID, BackupAuto.NOTIFY_ID)

    /** Queued notices still worth sending [today]: today's, and yesterday's that still make sense. */
    fun fresh(queue: List<Item>, today: String): List<Item> {
        val yesterday = runCatching { LocalDate.parse(today).minusDays(1).toString() }.getOrNull()
        return queue.filter { it.day == today || (it.day == yesterday && (it.undo != null || it.id in LATE_OK)) }
    }

    /** What the list says about a notice that came too late to send. Pure. */
    fun lateText(i: Item): String = "Not sent in time (${runCatching { Gym.dayLabel(LocalDate.parse(i.day)) }.getOrDefault(i.day)}). ${i.text}"

    /** Queued notices wait out quiet hours (23:00–06:00): null when they may go now, else when they may (06:00). */
    fun heldUntil(now: java.time.LocalDateTime): java.time.LocalDateTime? = if (QuietHours.isQuiet(now)) QuietHours.nextAllowed(now) else null

    // ---- storage
    private fun sp(ctx: Context) = ctx.getSharedPreferences("notify_queue", Context.MODE_PRIVATE)

    internal fun sent(ctx: Context): List<Sent> = runCatching {
        val a = JSONArray(sp(ctx).getString("sent", "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Sent(o.getLong("at"), o.getBoolean("u")) } }
    }.getOrDefault(emptyList())

    private fun record(ctx: Context, s: Sent) {
        val keep = (sent(ctx) + s).filter { it.at > s.at - 2 * 3_600_000L }.takeLast(20)
        val a = JSONArray(); keep.forEach { a.put(JSONObject().put("at", it.at).put("u", it.urgent)) }
        sp(ctx).edit().putString("sent", a.toString()).apply()
    }

    internal fun queue(ctx: Context): List<Item> = runCatching {
        val a = JSONArray(sp(ctx).getString("queue", "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { o ->
            Item(o.getString("ch"), o.getInt("id"), o.getString("title"), o.getString("text"), o.getString("tab"), o.getString("day"),
                o.optString("undo").ifBlank { null }) } }
    }.getOrDefault(emptyList())

    private fun save(ctx: Context, q: List<Item>) {
        val a = JSONArray()
        q.forEach { a.put(JSONObject().put("ch", it.channel).put("id", it.id).put("title", it.title).put("text", it.text).put("tab", it.tab).put("day", it.day).putOpt("undo", it.undo)) }
        sp(ctx).edit().putString("queue", a.toString()).apply()
    }

    /** Called by [Notifier.post] after an immediate send. */
    @Synchronized fun noteSent(ctx: Context, urgent: Boolean) = record(ctx, Sent(System.currentTimeMillis(), urgent))

    /** Queues a non-urgent notice and sends whatever is due. */
    @Synchronized fun add(ctx: Context, item: Item) {
        save(ctx, enqueue(queue(ctx), item))
        drain(ctx)
    }

    /** Sends queued notices that are due now, then schedules the next check. */
    @Synchronized fun drain(ctx: Context) {
        val all = queue(ctx)
        var q = fresh(all, LocalDate.now().toString())
        val late = all.filter { it !in q }
        if (late.isNotEmpty()) {
            save(ctx, q)
            for (i in late) NotifyLog.add(ctx, i.id, i.title, lateText(i), Notifier.target(ctx, i.tab))
        }
        // quiet hours: nothing queued goes out; look again at 06:00
        val now0 = java.time.LocalDateTime.now()
        heldUntil(now0)?.let { until ->
            save(ctx, q)
            if (q.isNotEmpty()) {
                val delay = java.time.Duration.between(now0, until).toMillis().coerceAtLeast(60_000L)
                runCatching {
                    WorkManager.getInstance(ctx).enqueueUniqueWork("notify-queue", ExistingWorkPolicy.REPLACE,
                        OneTimeWorkRequestBuilder<NotifyQueueWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).build())
                }
            }
            return
        }
        while (q.isNotEmpty()) {
            val now = System.currentTimeMillis()
            if (nextSlot(now, sent(ctx)) > now) break
            val it = q.first()
            Notifier.show(ctx, it.channel, it.id, it.title, it.text, it.tab, it.undo?.let { u -> IcuUndo.action(ctx, u) })
            record(ctx, Sent(now, false))
            q = q.drop(1)
        }
        save(ctx, q)
        if (q.isNotEmpty()) {
            val delay = (nextSlot(System.currentTimeMillis(), sent(ctx)) - System.currentTimeMillis()).coerceAtLeast(60_000L)
            runCatching {
                WorkManager.getInstance(ctx).enqueueUniqueWork("notify-queue", ExistingWorkPolicy.REPLACE,
                    OneTimeWorkRequestBuilder<NotifyQueueWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).build())
            }
        }
    }
}

class NotifyQueueWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result { runCatching { NotifyQueue.drain(applicationContext) }; return Result.success() }
}
