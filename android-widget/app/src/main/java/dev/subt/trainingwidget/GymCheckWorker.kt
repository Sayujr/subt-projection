package dev.subt.trainingwidget

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * The periodic gym check (every 30 minutes, the shortest WorkManager allows is 15): gym after the run, closing heads-up with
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
    private const val PERIODIC = "gym-check-30m"

    /** [update] = the [WifiOnly] setting changed: replace the job's network rule (otherwise an existing job is kept). */
    fun ensure(ctx: Context, update: Boolean = false) {
        val wm = WorkManager.getInstance(ctx)
        val any = NotifySettings.groupOn(ctx, NotifySettings.G_GYM) || NotifySettings.groupOn(ctx, NotifySettings.G_MOT) || NotifySettings.groupOn(ctx, NotifySettings.G_LOAD)
        if (!any) { wm.cancelUniqueWork(PERIODIC); return }
        val c = Constraints.Builder().setRequiresBatteryNotLow(true)
        if (WifiOnly.on(ctx)) c.setRequiredNetworkType(NetworkType.UNMETERED)
        val req = PeriodicWorkRequestBuilder<GymCheckWorker>(30, TimeUnit.MINUTES).setConstraints(c.build()).build()
        wm.enqueueUniquePeriodicWork(PERIODIC, if (update) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP, req)
    }

    fun cancel(ctx: Context) = WorkManager.getInstance(ctx).cancelUniqueWork(PERIODIC)
}
