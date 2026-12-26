package dev.subt.trainingwidget

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.roundToInt

/**
 * The load chooser's storage and its one write. Every number comes from intervals.icu at runtime (hr_load, power_load,
 * pace_load, icu_training_load); nothing of yours is stored in the app's code. The only field ever written is
 * icu_training_load, through [FixWrite.activity], so the old value is kept and Undo is in Changes.
 */
object LoadPickStore {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("load_pick", Context.MODE_PRIVATE)

    private fun int(o: JSONObject, k: String): Int? =
        if (!o.has(k) || o.isNull(k)) null else o.optDouble(k).takeUnless { it.isNaN() }?.roundToInt()

    /** The three loads and the one used, from an intervals.icu activity (list row or single activity). */
    fun loadsOf(o: JSONObject): LoadPick.Loads =
        LoadPick.Loads(int(o, "hr_load"), int(o, "power_load"), int(o, "pace_load"), int(o, "icu_training_load"))

    /** A run with power: a run type with a power load above 0 and an HR load. */
    fun eligible(o: JSONObject): Boolean {
        val l = loadsOf(o)
        return o.optString("type").contains("Run", ignoreCase = true) && (l.power ?: 0) > 0 && l.hr != null && o.opt("id") != null
    }

    /** The cached offset and how many picks it came from (0.0, 0 before the first read). */
    fun cachedOffset(ctx: Context): Pair<Double, Int> = sp(ctx).getFloat("off", 0f).toDouble() to sp(ctx).getInt("off_n", 0)

    /** The learned offset, read from your last year of runs at most once a day (the cached one when the read fails). */
    fun offset(ctx: Context, creds: Credentials, force: Boolean = false): Pair<Double, Int> {
        val today = LocalDate.now().toString()
        if (!force && sp(ctx).getString("off_day", null) == today) return cachedOffset(ctx)
        val r = runCatching {
            val rows = IcuApi(creds).fetchActivitiesRaw(LocalDate.now().minusDays(365), LocalDate.now())
                .filter { it.optString("type").contains("Run", ignoreCase = true) }
                .sortedByDescending { it.optString("start_date_local") }
                .map { loadsOf(it) }
            LoadPick.offset(rows)
        }.onFailure { DebugLog.error("load chooser: offset not read", it) }.getOrNull() ?: return cachedOffset(ctx)
        sp(ctx).edit().putFloat("off", r.first.toFloat()).putInt("off_n", r.second).putString("off_day", today).apply()
        return r
    }

    /** The reminder went out for this run (or you already chose on the card): never again. */
    fun asked(ctx: Context, actId: String): Boolean = sp(ctx).getBoolean("asked_$actId", false)
    fun setAsked(ctx: Context, actId: String) = sp(ctx).edit().putBoolean("asked_$actId", true).apply()

    fun scannedDay(ctx: Context): String? = sp(ctx).getString("scan_day", null)
    fun setScannedDay(ctx: Context, day: String) = sp(ctx).edit().putString("scan_day", day).apply()

    /**
     * [saved]: the load intervals.icu has after the write (read again), [already]: the load found when [onlyIfUntouched] stopped the write,
     * [was]: the load before, [recId]: the change-log record (null when nothing was written).
     */
    class Result(val saved: Int?, val already: Int?, val was: Int?, val recId: String?, val name: String)

    /**
     * Reads the activity again, then writes icu_training_load = [value] (and nothing else) through the logged write. With
     * [onlyIfUntouched] it writes only while the load is still the HR load. The value is read back after the write.
     */
    fun write(ctx: Context, creds: Credentials, actId: String, value: Int, onlyIfUntouched: Boolean): Result {
        val api = GymIcu(creds)
        val cur = api.getActivity(actId)
        val l = loadsOf(cur)
        val name = cur.optString("name").ifBlank { "Run" }
        setAsked(ctx, actId)
        if (onlyIfUntouched && !LoadPick.untouched(l)) return Result(null, l.current, l.current, null, name)
        if (l.current == value) return Result(value, null, l.current, null, name)
        val date = cur.optString("start_date_local").take(10).ifBlank { LocalDate.now().toString() }
        val before = JSONObject().put("icu_training_load", if (cur.has("icu_training_load") && !cur.isNull("icu_training_load")) cur.get("icu_training_load") else JSONObject.NULL)
        val rec = FixWrite.activity(ctx, api, actId, date, FixLog.Why.OTHER, "Load for $name",
            JSONObject().put("icu_training_load", value), knownBefore = before)
        val back = runCatching { loadsOf(api.getActivity(actId)).current }.getOrNull()
        return Result(back ?: value, null, l.current, rec.id, name)
    }
}

/** The next-morning reminder for yesterday's runs with power whose load is still the HR load (Settings → Running load). */
object LoadPickNotify {
    /** One id per run (at most two runs a day); the result of a tap replaces the reminder on the same id. */
    val IDS = listOf(160, 161)
    const val KEY_CUSTOM = "load_custom"

    private fun allowed(ctx: Context) = Build.VERSION.SDK_INT < 33 ||
        ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Called from the background checks: once a day, after quiet hours and from the set time. */
    fun check(ctx: Context) {
        val N = NotifySettings
        val cat = N.cat("load_pick")
        if (!N.isOn(ctx, cat)) return
        val now = LocalDateTime.now()
        if (QuietHours.isQuiet(now) || !N.inWindow(now.toLocalTime(), N.time(ctx, cat), 14)) return
        val today = LocalDate.now()
        if (LoadPickStore.scannedDay(ctx) == today.toString()) return
        val creds = Prefs.credentials(ctx) ?: return
        val y = today.minusDays(1)
        val acts = IcuApi(creds).fetchActivitiesRaw(y, y)   // throws when offline: tried again on the next check
        LoadPickStore.setScannedDay(ctx, today.toString())
        val cands = acts.filter { LoadPickStore.eligible(it) && LoadPick.untouched(LoadPickStore.loadsOf(it)) && !LoadPickStore.asked(ctx, it.opt("id").toString()) }
            .sortedBy { it.optString("start_date_local") }.take(IDS.size)
        if (cands.isEmpty()) return
        val (off, _) = LoadPickStore.offset(ctx, creds)
        cands.forEachIndexed { i, a ->
            val nid = IDS[i]
            if (!runCatching { PhaseStore.notifyAllowed(ctx, nid) }.getOrDefault(true)) return@forEachIndexed
            val id = a.opt("id").toString()
            val l = LoadPickStore.loadsOf(a)
            val name = a.optString("name").ifBlank { "Run" }
            showAsk(ctx, nid, id, name, l, LoadPick.typical(l, off))
            LoadPickStore.setAsked(ctx, id)
            DebugLog.decision(ctx, "load chooser: reminder for $id")
        }
    }

    private fun channel(ctx: Context, nid: Int): String {
        Notifier.ensureChannels(ctx)
        return Notifier.channelFor(nid)
    }

    /** Opens the run's workout page, scrolled to the load card. */
    private fun runPage(ctx: Context, actId: String) = Intent(ctx, WorkoutActivity::class.java).putExtra(WorkoutActivity.EXTRA_ID, actId).putExtra(LoadPickCard.EXTRA_SCROLL, true)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    private fun openRun(ctx: Context, nid: Int, actId: String): PendingIntent =
        PendingIntent.getActivity(ctx, nid, runPage(ctx, actId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun tapIntent(ctx: Context, nid: Int, actId: String, name: String, l: LoadPick.Loads, typical: Int?, value: Int): Intent =
        Intent(ctx, LoadPickReceiver::class.java).putExtra("nid", nid).putExtra("act", actId).putExtra("name", name)
            .putExtra("hr", l.hr ?: -1).putExtra("pow", l.power ?: -1).putExtra("pace", l.pace ?: -1).putExtra("cur", l.current ?: -1)
            .putExtra("typ", typical ?: -1).putExtra("value", value)

    private fun action(ctx: Context, label: String, req: Int, i: Intent): Notification.Action =
        Notification.Action.Builder(null, label, PendingIntent.getBroadcast(ctx, req, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()

    /** "Yesterday's load: pick one?" with Typical, Power and a typed Custom (inline reply). */
    fun showAsk(ctx: Context, nid: Int, actId: String, name: String, l: LoadPick.Loads, typical: Int?, extra: String? = null) {
        if (!allowed(ctx)) return
        val text = LoadPick.noticeText(name, l, typical) + (extra?.let { "\n$it" } ?: "")
        val b = Notification.Builder(ctx, channel(ctx, nid))
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("Yesterday's load: pick one?")
            .setContentText(LoadPick.noticeLine(name, l))
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openRun(ctx, nid, actId))
            .setAutoCancel(true)
        val base = 1600 + (nid - IDS[0]) * 10
        if (typical != null) b.addAction(action(ctx, "Typical $typical", base + 1, tapIntent(ctx, nid, actId, name, l, typical, typical)))
        l.power?.let { p -> b.addAction(action(ctx, "Power $p", base + 2, tapIntent(ctx, nid, actId, name, l, typical, p))) }
        // the typed load: an inline reply, so its PendingIntent has to be mutable (Android fills in the text)
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val customPi = PendingIntent.getBroadcast(ctx, base + 3, tapIntent(ctx, nid, actId, name, l, typical, -1), mutable or PendingIntent.FLAG_UPDATE_CURRENT)
        b.addAction(Notification.Action.Builder(null, "Custom ✎", customPi)
            .addRemoteInput(RemoteInput.Builder(KEY_CUSTOM).setLabel("Load, e.g. ${typical ?: l.hr ?: 60}").build()).build())
        ctx.getSystemService(NotificationManager::class.java).notify(nid, b.build())
        NotifyLog.add(ctx, nid, "Yesterday's load: pick one?", text, runPage(ctx, actId))
        runCatching { NotifyQueue.noteSent(ctx, urgent = true) }
    }

    /** A plain result on the reminder's id (tap opens the run), with Undo when there is a change-log record. */
    fun showResult(ctx: Context, nid: Int, actId: String, title: String, text: String, recId: String?) {
        if (!allowed(ctx)) return
        val b = Notification.Builder(ctx, channel(ctx, nid))
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openRun(ctx, nid, actId))
            .setAutoCancel(true)
        if (recId != null) b.addAction(IcuUndo.action(ctx, IcuUndo.fix(listOf(recId))))
        ctx.getSystemService(NotificationManager::class.java).notify(nid, b.build())
        NotifyLog.add(ctx, nid, title, text, runPage(ctx, actId))
    }
}

/** A button of the reminder: re-reads the run, writes only while its load is still the HR load, then shows the result with Undo. */
class LoadPickReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val app = ctx.applicationContext
        val nid = intent.getIntExtra("nid", LoadPickNotify.IDS[0])
        val actId = intent.getStringExtra("act") ?: return
        val name = intent.getStringExtra("name") ?: "Run"
        fun opt(k: String) = intent.getIntExtra(k, -1).takeIf { it >= 0 }
        val l = LoadPick.Loads(opt("hr"), opt("pow"), opt("pace"), opt("cur"))
        val typical = opt("typ")
        var value = intent.getIntExtra("value", -1)
        if (value < 0) {
            val typed = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(LoadPickNotify.KEY_CUSTOM)
            value = LoadPick.parseLoad(typed) ?: run {
                // not a number: ask again, nothing written
                LoadPickNotify.showAsk(app, nid, actId, name, l, typical, "Type a number, like ${typical ?: l.hr ?: 60}. Nothing changed.")
                return
            }
        }
        if (Prefs.credentials(app) == null) {
            LoadPickNotify.showResult(app, nid, actId, "Load not changed", "Connect intervals.icu first.", null); return
        }
        // the read, write and re-read run in WorkManager, not in this broadcast (which Android may stop after a few seconds)
        LoadPickWorker.enqueue(app, nid, actId, value)
    }
}

/**
 * The write for a tapped load: re-reads the run, writes only while its load is still the HR load ([LoadPickStore.write], recorded in the
 * change log), then shows the result with Undo. Expedited where Android allows it without a foreground notice (12+), else normal work.
 * The key is never put in the work data: the worker reads it from the app's settings.
 */
class LoadPickWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        val nid = inputData.getInt("nid", LoadPickNotify.IDS[0])
        val actId = inputData.getString("act") ?: return@withContext Result.success()
        val value = inputData.getInt("value", -1)
        if (value < 0) return@withContext Result.success()
        val creds = Prefs.credentials(app)
        if (creds == null) {
            LoadPickNotify.showResult(app, nid, actId, "Load not changed", "Connect intervals.icu first.", null)
            return@withContext Result.success()
        }
        val r = runCatching { LoadPickStore.write(app, creds, actId, value, onlyIfUntouched = true) }
        r.onSuccess { res ->
            when {
                res.saved == null ->
                    LoadPickNotify.showResult(app, nid, actId, "Already set to ${res.already ?: "–"} in intervals.icu", "${res.name}: nothing changed.", null)
                res.recId == null ->
                    LoadPickNotify.showResult(app, nid, actId, "Load ${res.saved} kept", "${res.name}: it already was ${res.saved}.", null)
                else ->
                    LoadPickNotify.showResult(app, nid, actId, "Load ${res.saved} saved · Undo",
                        "${res.name}: was ${res.was ?: "–"} (HR). Undo puts it back; also in Changes.", res.recId)
            }
        }
        r.onFailure { LoadPickNotify.showResult(app, nid, actId, "Load not changed", ErrText.of(it), null) }
        Result.success()
    }

    companion object {
        fun enqueue(ctx: Context, nid: Int, actId: String, value: Int) {
            val data = Data.Builder().putInt("nid", nid).putString("act", actId).putInt("value", value).build()
            val b = OneTimeWorkRequestBuilder<LoadPickWorker>().setInputData(data)
            // below Android 12 expedited work needs a foreground notice (getForegroundInfo), so it runs as normal work there
            if (Build.VERSION.SDK_INT >= 31) b.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            // one run at a time per activity: a second tap waits for the first instead of racing it
            WorkManager.getInstance(ctx).enqueueUniqueWork("load_pick_$actId", ExistingWorkPolicy.APPEND_OR_REPLACE, b.build())
        }
    }
}
