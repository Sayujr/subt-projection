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
        /** A refresh after a change made in the app (not one you asked for): may be a fast one right after a full one. */
        const val LIGHT = "light"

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
            RefreshShared.end()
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
        val user = inputData.getBoolean(USER, false)
        val force = inputData.getBoolean(FORCE, false)
        val light = inputData.getBoolean(LIGHT, false)
        // A background refresh minutes after another (an alarm or a widget right after the hourly job): the data is fresh, so the network
        // part is skipped; Health Connect, the notifications and the widgets still run. Refreshes you start always run in full.
        val snap0 = if (user) null else runCatching { Prefs.snapshot(ctx) }.getOrNull()
        val nowMs = System.currentTimeMillis()
        val skip = creds != null && RefreshSplit.skipNetwork(user, snap0?.fetchedAt, snap0?.today, java.time.LocalDate.now().toString(), nowMs)
        if (skip) {
            DebugLog.decision(ctx, "worker: background refresh skipped the network (data ${(nowMs - (snap0?.fetchedAt ?: nowMs)) / 60_000} min old)")
            RefreshShared.start(null, fromDiskIfFresh = true)
            healthConnect(ctx, force)
        } else network(ctx, creds, user, force, light)
        if (!skip) runCatching { Updater.check(ctx, force = force) }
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
        runCatching { DriveFood.syncIfDue(ctx) }.onFailure { DebugLog.error("drive food failed", it) }
        runCatching { PhaseStore.withRunProfile(ctx) { FoodAlerts.run(ctx) } }.onFailure { DebugLog.error("food alerts failed", it) }
        runCatching { PhaseStore.withRunProfile(ctx) { FoodUi.notifyIfDue(ctx) } }.onFailure { DebugLog.error("food reminder failed", it) }
        runCatching { LtWatch.checkIfDue(ctx) }.onFailure { DebugLog.error("lt watch failed", it) }
        runCatching { LongRunNotify.checkIfDue(ctx) }.onFailure { DebugLog.error("long-run notice failed", it) }
        runCatching { StrydCpAlert.checkIfDue(ctx) }.onFailure { DebugLog.error("Stryd CP alert failed", it) }
        runCatching { ShoesNotify.checkIfDue(ctx) }.onFailure { DebugLog.error("shoe miles notice failed", it) }
        runCatching { HikeNotify.checkIfDue(ctx) }.onFailure { DebugLog.error("hikes reminder failed", it) }
        runCatching { MechMonthlyNotify.checkIfDue(ctx) }.onFailure { DebugLog.error("monthly mechanics notice failed", it) }
        runCatching { BackupAuto.notifyIfDue(ctx) }.onFailure { DebugLog.error("backup notice failed", it) }
        runCatching { RaceMorning.run(ctx) }.onFailure { DebugLog.error("race morning notification failed", it) }
        runCatching { WidgetNudge.run(ctx) }.onFailure { DebugLog.error("widget reminder failed", it) }
        runCatching { PriceWatch.run(ctx) }.onFailure { DebugLog.error("race price watch failed", it) }
        runCatching { DeviceNotify.run(ctx) }.onFailure { DebugLog.error("battery notice failed", it) }
        runCatching { LastNight.run(ctx) }.onFailure { DebugLog.error("last night notice failed", it) }
        runCatching { IcuUndo.notifyChanges(ctx) }
        runCatching { NoticeOrder.sweep(ctx) }.onFailure { DebugLog.error("notices not tidied", it) }
        runCatching { Awards.update(ctx) }.onFailure { DebugLog.error("awards not worked out", it) }
        runCatching { WatchGoals.sendIfChanged(ctx) }.onFailure { DebugLog.error("goals to the watch failed", it) }
        Result.success()
    }

    /** Health Connect's steps (read only, only when allowed): the walk from steps uses the lower number, and Check Steps compares them. */
    private fun healthConnect(ctx: Context, force: Boolean) {
        runCatching { if (StepsCheckRun.status(ctx) != HcStepsSource.Status.UNAVAILABLE || force) StepsCheckRun.refreshIfStale(ctx, 10 * 60_000L) }
        GoalsData.nightsIfDue(ctx)
    }

    /**
     * The network part: the snapshot (fast or full, [RefreshSplit]), then the other intervals.icu reads. The snapshot's activity and
     * calendar lists are shared with steps, walks, the long-run notice and the Stryd CP alert for the rest of this run ([RefreshShared]).
     */
    private fun network(ctx: Context, creds: Credentials?, user: Boolean, force: Boolean, light: Boolean = false) {
        DebugLog.decision(ctx, "worker: background refresh started (credentials ${if (creds != null) "set" else "missing"})")
        var newActivity = false
        if (creds != null) {
            try {
                val history = Prefs.historyNeeded(ctx)
                Prefs.buildHidden(ctx)   // originals a pending Build push replaced stay out of the planned totals
                val kept = RefreshRawStore.load(ctx)
                val nowMs = System.currentTimeMillis()
                val wantFast = RefreshSplit.wantFast(user, kept?.day, kept?.fullAt, java.time.LocalDate.now().toString(), nowMs, light)
                val r = IcuApi(creds).fetchSnapshotSplit(historyDays = history.toLong(), knownForms = Prefs.formCache(ctx), cached = kept, wantFast = wantFast, fullCalendar = user)
                Prefs.saveSnapshot(ctx, r.snapshot, history)
                RefreshRawStore.save(ctx, r.raw)
                RefreshShared.start(r.raw)
                newActivity = r.newActivity
                DebugLog.decision(ctx, "worker: snapshot ${if (r.fast) (if (user) "fast (recent days and the whole calendar, after a change in the app)" else "fast (recent days only)") else "full"}${if (r.newActivity) ", new activity" else ""}")
            } catch (e: AuthException) {
                DebugLog.error("worker refresh: API key rejected", e)
                Prefs.setError(ctx, "check API key")
            } catch (e: Exception) {
                ErrText.log("worker refresh failed", e)
                Prefs.setError(ctx, TodayRefresh.kind(e))
            }
        }
        // Travel mode (the itinerary note, the place run windows follow) and step counts: read-only on intervals.icu
        runCatching { TravelStore.sync(ctx, creds, force = force) }.onFailure { DebugLog.error("travel sync failed", it) }
        if (creds != null) runCatching { HikeStore.sync(ctx, creds, force) }.onFailure { DebugLog.error("hikes note not read", it) }
        if (creds != null) runCatching { HikeDone.sync(ctx, creds, force) }.onFailure { DebugLog.error("recorded hikes not read", it) }
        if (creds != null) runCatching { StepsStore.sync(ctx, creds) }.onFailure { DebugLog.error("steps sync failed", it) }
        runCatching { TripWrap.refresh(ctx) }
        // each run's laps (expected distance, SubT by target, reports): the last six weeks first, older months a few runs at a time
        if (creds != null) runCatching { RunStore.refresh(ctx, creds, force || newActivity, light) }.onFailure { DebugLog.error("run laps not read", it) }
        // battery levels out of each new run's own file
        if (creds != null && !light) runCatching { DeviceData.sync(ctx, creds)?.let { DeviceNotify.newRun(ctx, it) } }.onFailure { DebugLog.error("battery levels not read", it) }
        healthConnect(ctx, force)
        // walks from steps of the last 7 days: their activities and planned runs, read only, only while a day may be due
        if (creds != null) runCatching { PastWalksRun.syncIfDue(ctx, creds) }.onFailure { DebugLog.error("walks from steps: past days not read", it) }
        if (creds != null && Prefs.coachSync(ctx)) runCatching { CoachSync.run(ctx, creds) }
        // PBs change rarely: refresh daily, on a manual refresh, or when a new activity appeared
        if (creds != null) {
            val pb = Prefs.pbs(ctx)
            if (pb == null || System.currentTimeMillis() - pb.fetchedAt > 24 * 3600_000L || force || newActivity) {
                runCatching { IcuApi(creds).fetchPbs() }.onSuccess { Prefs.savePbs(ctx, it) }
            }
        }
        // Plan widgets' risk line: planned runs and run start times over the last 120 days (up to yesterday), read-only, daily
        if (creds != null) runCatching { PlanHistory.syncIfDue(ctx, creds, force) }.onFailure { DebugLog.error("plan widgets: run history not read", it) }
        // Seasons (SEASON_START events) change rarely: refresh daily
        if (creds != null) {
            val se = Prefs.seasons(ctx)
            if (se == null || System.currentTimeMillis() - se.first > 24 * 3600_000L || force) {
                runCatching { IcuApi(creds).fetchSeasons() }.onSuccess { Prefs.saveSeasons(ctx, it) }
            }
        }
        // SubT: the original rule (projection page data) before the switch month, your SubT workouts' reps after
        val page = Prefs.subtPage(ctx)
        if (page == null || System.currentTimeMillis() - page.fetchedAt > 6 * 3600_000L || force) {
            runCatching { SubtApi.fetch() }.onSuccess { Prefs.saveSubtPage(ctx, it) }
        }
        val reps = Prefs.subtReps(ctx)
        if (creds != null && (reps == null || System.currentTimeMillis() - reps.first > 6 * 3600_000L || force || Prefs.subtScanned(ctx).isEmpty())) {
            // after a full scan only the last 30 days are listed (the reps before them are kept); a full scan weekly, or when forced
            val scanned = Prefs.subtScanned(ctx)
            val full = SubtWorkouts.fullScanDue(force, reps != null, scanned.isNotEmpty(), RefreshPrefs.subtFullAt(ctx), System.currentTimeMillis())
            val at = System.currentTimeMillis()
            runCatching { IcuApi(creds).fetchSubtReps(cached = reps?.second.orEmpty(), scanned = scanned, windowDays = if (full) null else SubtWorkouts.SCAN_WINDOW_DAYS) }
                .onSuccess { Prefs.saveSubtReps(ctx, it.reps); Prefs.saveSubtScanned(ctx, it.scanned); if (full) RefreshPrefs.setSubtFullAt(ctx, at) }
        }
        SubtWorkouts.merge(Prefs.subtPage(ctx), Prefs.subtReps(ctx)?.second.orEmpty())?.let { Prefs.saveSubt(ctx, it) }
    }
}

object Refresh {
    private const val PERIODIC = "training-widget-periodic"
    private const val NOW = "training-widget-now"
    /** A background refresh waiting for Wi-Fi ([WifiOnly]); kept apart from [NOW] so it never holds back one the user asks for. */
    private const val WIFI = "training-widget-wifi"

    /** [update] = the [WifiOnly] setting changed: replace the job's network rule (otherwise an existing job is kept). */
    /** Version of the periodic job's rules: raised when they change (2: battery not low), so existing jobs are updated once. */
    private const val PERIODIC_VERSION = 2

    fun schedulePeriodic(ctx: Context, update: Boolean = false) {
        val req = PeriodicWorkRequestBuilder<RefreshWorker>(1, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(WifiOnly.networkType(ctx)).setRequiresBatteryNotLow(true).build())
            .build()
        val outdated = RefreshPrefs.workOutdated(ctx, PERIODIC, PERIODIC_VERSION)
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(PERIODIC, if (update || outdated) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP, req)
        if (outdated) RefreshPrefs.markWork(ctx, PERIODIC, PERIODIC_VERSION)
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

    /**
     * [background] = started by the system on a schedule (alarm, widget update), not by the user: it sleeps in [QuietHours].
     * [asked] = you asked for it yourself (pull-down, the widget's refresh): always a full read. Any other refresh follows a change made in
     * the app and may be a fast one right after a full one ([RefreshSplit.wantFast]).
     */
    fun now(ctx: Context, replace: Boolean, background: Boolean = false, asked: Boolean = false) {
        DebugLog.decision(ctx, "refresh asked by ${caller()}${if (background) " (background)" else if (asked) " (you asked)" else ""}")
        if (background && !QuietHours.backgroundMayRun()) return
        if (background && WifiOnly.on(ctx)) { queueForWifi(ctx); return }
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            NOW,
            if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<RefreshWorker>()
                .setInputData(workDataOf(RefreshWorker.FORCE to replace, RefreshWorker.USER to !background, RefreshWorker.LIGHT to (!background && !asked)))
                .build(),
        )
    }

    /** The screen or job that asked, for the debug log. */
    private fun caller(): String = Throwable().stackTrace.firstOrNull { !it.className.contains(".Refresh") }?.let { it.className.substringAfterLast('.').substringBefore('$') } ?: "?"

    fun cancel(ctx: Context) {
        WorkManager.getInstance(ctx).cancelUniqueWork(PERIODIC)
        WorkManager.getInstance(ctx).cancelUniqueWork(NOW)
        WorkManager.getInstance(ctx).cancelUniqueWork(WIFI)
    }
}
