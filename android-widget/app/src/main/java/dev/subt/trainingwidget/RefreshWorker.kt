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
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class RefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    companion object {
        const val FORCE = "force"
        /** Set on refreshes the user asked for (they always run); everything else is background and sleeps in [QuietHours]. */
        const val USER = "user"

        /**
         * One refresh at a time in this process (the hourly job, the widget / alarm refreshes and the user's own can be started together):
         * a background refresh that finds one running skips, as that one is fetching the same data; one the user asked for waits for it
         * to finish and then runs in full.
         */
        private val running = Mutex()
    }

    override suspend fun doWork(): Result {
        if (inputData.getBoolean(USER, false)) running.lock()
        else if (!running.tryLock()) {
            DebugLog.decision(applicationContext, "worker: background refresh skipped (a refresh is already running)")
            return Result.success()
        }
        try {
            return refresh()
        } finally {
            running.unlock()
        }
    }

    private suspend fun refresh(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        if (!inputData.getBoolean(USER, false) && !QuietHours.backgroundMayRun()) {
            // quiet hours (23:00-06:00): no background refresh; only the 19:00 bike rule may still act
            DebugLog.decision(ctx, "worker: background refresh skipped (quiet hours)")
            runCatching { BikeDrop.check(ctx) }
            return@withContext Result.success()
        }
        if (!inputData.getBoolean(USER, false) && WifiOnly.blocked(ctx)) {
            // Wi-Fi only: no background refresh on mobile data; one waits for Wi-Fi. Only the 19:00 bike rule may still act, as in quiet hours.
            DebugLog.decision(ctx, "worker: background refresh waits for Wi-Fi (Wi-Fi only is on)")
            runCatching { BikeDrop.check(ctx) }
            runCatching { Refresh.queueForWifi(ctx) }
            return@withContext Result.success()
        }
        val creds = Prefs.credentials(ctx)
        DebugLog.decision(ctx, "worker: background refresh started (credentials ${if (creds != null) "set" else "missing"})")
        if (creds != null) {
            try {
                val history = Prefs.historyNeeded(ctx)
                Prefs.buildHidden(ctx)   // originals a pending Build push replaced stay out of the planned totals
                Prefs.saveSnapshot(ctx, IcuApi(creds).fetchSnapshot(historyDays = history.toLong(), knownForms = Prefs.formCache(ctx)), history)
            } catch (e: AuthException) {
                DebugLog.error("worker refresh: API key rejected", e)
                Prefs.setError(ctx, "check API key")
            } catch (e: Exception) {
                ErrText.log("worker refresh failed", e)
                Prefs.setError(ctx, "offline")
            }
        }
        // Travel mode (the itinerary note, the place run windows follow) and step counts: read-only on intervals.icu
        runCatching { TravelStore.sync(ctx, creds, force = inputData.getBoolean(FORCE, false)) }.onFailure { DebugLog.error("travel sync failed", it) }
        if (creds != null) runCatching { StepsStore.sync(ctx, creds) }.onFailure { DebugLog.error("steps sync failed", it) }
        // Health Connect's steps (read only, only when allowed): the walk from steps uses the lower number, and Check Steps compares them
        runCatching { if (StepsCheckRun.status(ctx) != HcStepsSource.Status.UNAVAILABLE || inputData.getBoolean(FORCE, false)) StepsCheckRun.refreshIfStale(ctx, 10 * 60_000L) }
        // walks from steps of the last 7 days: their activities and planned runs, read only, only while a day may be due
        if (creds != null) runCatching { PastWalksRun.syncIfDue(ctx, creds) }.onFailure { DebugLog.error("walks from steps: past days not read", it) }
        if (creds != null && Prefs.coachSync(ctx)) runCatching { CoachSync.run(ctx, creds) }
        // PBs change rarely: refresh daily (or on a manual refresh)
        if (creds != null) {
            val pb = Prefs.pbs(ctx)
            if (pb == null || System.currentTimeMillis() - pb.fetchedAt > 24 * 3600_000L || inputData.getBoolean(FORCE, false)) {
                runCatching { IcuApi(creds).fetchPbs() }.onSuccess { Prefs.savePbs(ctx, it) }
            }
        }
        // Plan widgets' risk line: planned runs and run start times over the last 120 days, read-only, daily
        if (creds != null) runCatching { PlanHistory.syncIfDue(ctx, creds, inputData.getBoolean(FORCE, false)) }.onFailure { DebugLog.error("plan widgets: run history not read", it) }
        // Seasons (SEASON_START events) change rarely: refresh daily
        if (creds != null) {
            val se = Prefs.seasons(ctx)
            if (se == null || System.currentTimeMillis() - se.first > 24 * 3600_000L || inputData.getBoolean(FORCE, false)) {
                runCatching { IcuApi(creds).fetchSeasons() }.onSuccess { Prefs.saveSeasons(ctx, it) }
            }
        }
        // SubT: the original rule (projection page data) before the switch month, your SubT workouts' reps after
        val force = inputData.getBoolean(FORCE, false)
        val page = Prefs.subtPage(ctx)
        if (page == null || System.currentTimeMillis() - page.fetchedAt > 6 * 3600_000L || force) {
            runCatching { SubtApi.fetch() }.onSuccess { Prefs.saveSubtPage(ctx, it) }
        }
        val reps = Prefs.subtReps(ctx)
        if (creds != null && (reps == null || System.currentTimeMillis() - reps.first > 6 * 3600_000L || force || Prefs.subtScanned(ctx).isEmpty())) {
            runCatching { IcuApi(creds).fetchSubtReps(cached = reps?.second.orEmpty(), scanned = Prefs.subtScanned(ctx)) }
                .onSuccess { Prefs.saveSubtReps(ctx, it.reps); Prefs.saveSubtScanned(ctx, it.scanned) }
        }
        SubtWorkouts.merge(Prefs.subtPage(ctx), Prefs.subtReps(ctx)?.second.orEmpty())?.let { Prefs.saveSubt(ctx, it) }
        runCatching { Updater.check(ctx, force = inputData.getBoolean(FORCE, false)) }
        Prefs.setRefreshing(ctx, false)
        WidgetRenderer.renderAll(ctx)
        // Run windows: refresh the forecast when it's over an hour old (not 22:00-05:00), then the evening notice
        runCatching { RunWindows.refreshIfDue(ctx, 60) }
        runCatching { Notifier.run(ctx) }
        runCatching { Notifier.runWindows(ctx) }
        runCatching { Notifier.swapPrompts(ctx) }
        runCatching { NotifyExtras.run(ctx) }
        runCatching { Notifier.updateReady(ctx) }
        runCatching { TravelNotify.run(ctx) }.onFailure { DebugLog.error("travel notifications failed", it) }
        runCatching { PhaseStore.withRunProfile(ctx) { StepsCheckRun.notifyIfDue(ctx) } }.onFailure { DebugLog.error("steps check notice failed", it) }
        runCatching { PhaseStore.withRunProfile(ctx) { FoodUi.notifyIfDue(ctx) } }.onFailure { DebugLog.error("food reminder failed", it) }
        runCatching { LtWatch.checkIfDue(ctx) }.onFailure { DebugLog.error("lt watch failed", it) }
        runCatching { LongRunNotify.checkIfDue(ctx) }.onFailure { DebugLog.error("long-run notice failed", it) }
        runCatching { StrydCpAlert.checkIfDue(ctx) }.onFailure { DebugLog.error("Stryd CP alert failed", it) }
        runCatching { MechMonthlyNotify.checkIfDue(ctx) }.onFailure { DebugLog.error("monthly mechanics notice failed", it) }
        runCatching { RaceMorning.run(ctx) }.onFailure { DebugLog.error("race morning notification failed", it) }
        runCatching { WidgetNudge.run(ctx) }.onFailure { DebugLog.error("widget reminder failed", it) }
        runCatching { IcuUndo.notifyChanges(ctx) }
        Result.success()
    }
}

object Refresh {
    private const val PERIODIC = "training-widget-periodic"
    private const val NOW = "training-widget-now"
    /** A background refresh waiting for Wi-Fi ([WifiOnly]); kept apart from [NOW] so it never holds back one the user asks for. */
    private const val WIFI = "training-widget-wifi"

    /** [update] = the [WifiOnly] setting changed: replace the job's network rule (otherwise an existing job is kept). */
    fun schedulePeriodic(ctx: Context, update: Boolean = false) {
        val req = PeriodicWorkRequestBuilder<RefreshWorker>(1, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(WifiOnly.networkType(ctx)).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(PERIODIC, if (update) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** One background refresh that runs once the phone is on Wi-Fi (one at a time). */
    fun queueForWifi(ctx: Context) {
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            WIFI, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<RefreshWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
                .setInputData(workDataOf(RefreshWorker.FORCE to false, RefreshWorker.USER to false))
                .build(),
        )
    }

    /** [background] = started by the system on a schedule (alarm, widget update), not by the user: it sleeps in [QuietHours]. */
    fun now(ctx: Context, replace: Boolean, background: Boolean = false) {
        if (background && !QuietHours.backgroundMayRun()) return
        if (background && WifiOnly.on(ctx)) { queueForWifi(ctx); return }
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            NOW,
            if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<RefreshWorker>()
                .setInputData(workDataOf(RefreshWorker.FORCE to replace, RefreshWorker.USER to !background))
                .build(),
        )
    }

    fun cancel(ctx: Context) {
        WorkManager.getInstance(ctx).cancelUniqueWork(PERIODIC)
        WorkManager.getInstance(ctx).cancelUniqueWork(NOW)
        WorkManager.getInstance(ctx).cancelUniqueWork(WIFI)
    }
}
