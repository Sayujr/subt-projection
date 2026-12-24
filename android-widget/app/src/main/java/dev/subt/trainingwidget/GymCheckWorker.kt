package dev.subt.trainingwidget

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * The periodic gym check (every 60 minutes; the shortest WorkManager allows is 15): gym after the run, closing heads-up with
 * leave-by, last call, special days, motivation and load notices. It judges from the caches, so it needs no network; Hevy is
 * refreshed (read-only) when its cache is over 20 minutes old and the network is there.
 */
class GymCheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        if (!QuietHours.backgroundMayRun()) {
            DebugLog.decision(ctx, "worker: gym check skipped (quiet hours)")
            runCatching { BikeDrop.check(ctx) }   // the 19:00 bike rule is unaffected
            return@withContext Result.success()
        }
        if (WifiOnly.blocked(ctx)) {
            // Wi-Fi only: the gym check waits for Wi-Fi (its next run); the 19:00 bike rule still acts, as in quiet hours
            DebugLog.decision(ctx, "worker: gym check waits for Wi-Fi (Wi-Fi only is on)")
            runCatching { BikeDrop.check(ctx) }
            return@withContext Result.success()
        }
        // one gym check at a time: a second one started while it runs would judge the same caches again
        if (!running.compareAndSet(false, true)) {
            DebugLog.decision(ctx, "worker: gym check skipped (one is already running)")
            return@withContext Result.success()
        }
        try {
            DebugLog.decision(ctx, "worker: gym check")
            // once a day: sync, which also rolls missed gym sessions forward (moves them in the calendar and intervals.icu)
            if (Prefs.credentials(ctx) != null && java.time.LocalTime.now().hour >= 1) runCatching {
                Notifier.once(ctx, "gym_roll_check", java.time.LocalDate.now().toString()) { GymSync.refresh(ctx) }
            }
            runCatching { NotifyExtras.run(ctx) }
            runCatching { IcuUndo.notifyChanges(ctx) }
            // the closing heads-up and last call are short windows: one check on time for the next of them today
            runCatching { GymSchedule.chainClosing(ctx) }.onFailure { DebugLog.error("gym closing check not queued", it) }
        } finally {
            running.set(false)
        }
        Result.success()
    }

    private companion object {
        val running = java.util.concurrent.atomic.AtomicBoolean(false)
    }
}

object GymSchedule {
    /** The job's name is kept from when it ran every 30 minutes, so the existing job is updated, not doubled. */
    private const val PERIODIC = "gym-check-30m"
    /** Version of the job's rules: raised when they change (2: every 60 minutes), so an existing job is updated once. */
    private const val PERIODIC_VERSION = 2
    const val EVERY_MIN = 60L

    /** [update] = the [WifiOnly] setting changed: replace the job's network rule (otherwise an existing job is kept). */
    fun ensure(ctx: Context, update: Boolean = false) {
        val wm = WorkManager.getInstance(ctx)
        val any = NotifySettings.groupOn(ctx, NotifySettings.G_GYM) || NotifySettings.groupOn(ctx, NotifySettings.G_MOT) || NotifySettings.groupOn(ctx, NotifySettings.G_LOAD)
        if (!any) { wm.cancelUniqueWork(PERIODIC); return }
        val c = Constraints.Builder().setRequiresBatteryNotLow(true)
        if (WifiOnly.on(ctx)) c.setRequiredNetworkType(NetworkType.UNMETERED)
        val req = PeriodicWorkRequestBuilder<GymCheckWorker>(EVERY_MIN, TimeUnit.MINUTES).setConstraints(c.build()).build()
        val outdated = RefreshPrefs.workOutdated(ctx, PERIODIC, PERIODIC_VERSION)
        wm.enqueueUniquePeriodicWork(PERIODIC, if (update || outdated) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP, req)
        if (outdated) RefreshPrefs.markWork(ctx, PERIODIC, PERIODIC_VERSION)
    }

    private const val CLOSING = "gym-closing"

    /**
     * On a day with a gym session still to do: one check just after the next closing-notice time today ([GymClosing]), so the heads-up and
     * the last call land on time with the hourly check. Needs no network; a check already waiting for that time is left alone.
     */
    fun chainClosing(ctx: Context) {
        val now = java.time.LocalDateTime.now()
        val nowMin = now.hour * 60 + now.minute
        val next = GymClosing.nextAfter(GymClosing.times(ctx), nowMin) ?: return
        val atMs = now.toLocalDate().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() + next * 60_000L + 30_000L
        val nowMs = System.currentTimeMillis()
        val queued = RefreshPrefs.long(ctx, "gym_closing_at")
        if (queued > nowMs && Math.abs(queued - atMs) < 60_000L) return
        RefreshPrefs.setLong(ctx, "gym_closing_at", atMs)
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            CLOSING, ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<GymCheckWorker>().setInitialDelay((atMs - nowMs).coerceAtLeast(30_000L), TimeUnit.MILLISECONDS).build(),
        )
    }

    fun cancel(ctx: Context) {
        WorkManager.getInstance(ctx).cancelUniqueWork(PERIODIC)
        WorkManager.getInstance(ctx).cancelUniqueWork(CLOSING)
    }
}
