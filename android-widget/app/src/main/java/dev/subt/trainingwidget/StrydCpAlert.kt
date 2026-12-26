package dev.subt.trainingwidget

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale
import kotlin.math.roundToInt

/**
 * "Stryd CP is N W above yours": the latest run's Stryd CP (the custom activity field "StrydCP" in intervals.icu) against the CP
 * set in intervals.icu (the run FTP the app already reads). Only when Stryd is more than [GAP_W] W higher, once per new Stryd value,
 * never in quiet hours. Read only: it never writes to intervals.icu and never changes a setting.
 */
object StrydCpAlert {
    const val NOTIFY_ID = 191
    const val CAT = "stryd_cp"
    /** Stryd must be more than this many watts above your intervals.icu CP. */
    const val GAP_W = 10.0
    private const val CHECK_EVERY_MS = 60 * 60_000L
    private fun sp(ctx: Context) = ctx.getSharedPreferences("stryd_cp_alert", Context.MODE_PRIVATE)

    // ---- pure rules (tested)

    /** The key a Stryd CP value is remembered by (one decimal). */
    fun valueKey(stryd: Double): String = String.format(Locale.US, "%.1f", stryd)

    /** Watts Stryd is above [cp] (rounded) when the gap is over [GAP_W], else null. */
    fun gap(stryd: Double?, cp: Double?): Int? {
        if (stryd == null || cp == null || stryd <= 0 || cp <= 0) return null
        val d = stryd - cp
        return if (d > GAP_W) d.roundToInt() else null
    }

    /** The gap to alert about now, or null: over the threshold and not already alerted for this Stryd value. */
    fun toAlert(stryd: Double?, cp: Double?, lastAlerted: String?): Int? {
        val g = gap(stryd, cp) ?: return null
        return if (valueKey(stryd!!) == lastAlerted) null else g
    }

    /** The latest Stryd CP from (start time, value) pairs: the newest run that has one. */
    fun latest(rows: List<Pair<String, Double?>>): Double? =
        rows.filter { (it.second ?: 0.0) > 0 }.maxByOrNull { it.first }?.second

    /** Parses the field whether intervals.icu sends it as a number or as text. */
    fun parse(v: Any?): Double? = when (v) {
        null -> null
        is Number -> v.toDouble()
        is String -> v.trim().toDoubleOrNull()
        else -> null
    }?.takeIf { !it.isNaN() && it > 0 }

    fun title(gap: Int) = "Stryd CP is $gap W above yours"
    fun body(stryd: Double, cp: Double) = "Stryd ${stryd.roundToInt()} W · intervals.icu ${cp.roundToInt()} W.\nYour setting is not changed."

    // ---- background check

    /** From the background refresh, at most hourly. One read of the last 14 days of activities; no writes. */
    fun checkIfDue(ctx: Context) {
        if (!NotifySettings.isOn(ctx, NotifySettings.cat(CAT))) return
        if (QuietHours.isQuiet(LocalDateTime.now())) return
        val now = System.currentTimeMillis()
        if (now - sp(ctx).getLong("checked", 0L) < CHECK_EVERY_MS) return
        val creds = Prefs.credentials(ctx) ?: return
        sp(ctx).edit().putLong("checked", now).apply()
        val today = LocalDate.now()
        // the background refresh's own activity list when it covers these days, else one read
        val runs = (RefreshShared.activities(ctx, today.minusDays(14), today) ?: IcuApi(creds).fetchActivitiesRaw(today.minusDays(14), today))
            .filter { it.optString("type").contains("Run", ignoreCase = true) }
        val withStryd = runs.map { it.optString("start_date_local") to parse(if (it.has("StrydCP") && !it.isNull("StrydCP")) it.opt("StrydCP") else null) }
        val stryd = latest(withStryd) ?: return
        val run = runs.filter { parse(if (it.has("StrydCP") && !it.isNull("StrydCP")) it.opt("StrydCP") else null) != null }.maxByOrNull { it.optString("start_date_local") }
        // your intervals.icu CP: the run FTP set in intervals.icu, else the CP that run was analysed with
        val cp = Prefs.snapshot(ctx)?.runFtp
            ?: run?.let { r -> if (r.has("icu_ftp") && !r.isNull("icu_ftp")) r.optDouble("icu_ftp").takeIf { !it.isNaN() && it > 0 } else null }
            ?: return
        val key = "notified_value"
        val g = toAlert(stryd, cp, sp(ctx).getString(key, null)) ?: return
        if (post(ctx, title(g), body(stryd, cp))) {
            sp(ctx).edit().putString(key, valueKey(stryd)).apply()
            DebugLog.decision(ctx, "Stryd CP alert: Stryd ${valueKey(stryd)} W vs intervals.icu ${cp.roundToInt()} W")
        }
    }

    private fun post(ctx: Context, title: String, text: String): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        if (!runCatching { PhaseStore.notifyAllowed(ctx, NOTIFY_ID) }.getOrDefault(true)) return false
        val nm: NotificationManager = ctx.getSystemService(NotificationManager::class.java) ?: return false
        Notifier.ensureChannels(ctx)
        val ch = Notifier.channelFor(NOTIFY_ID)
        val fitness = Intent(ctx, FitnessActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val open = PendingIntent.getActivity(ctx, NOTIFY_ID * 10, fitness, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = android.app.Notification.Builder(ctx, ch)
            .setSmallIcon(R.drawable.ic_notify).setContentTitle(title).setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setContentIntent(open).setAutoCancel(true)
            .addAction(android.app.Notification.Action.Builder(null, "Open Fitness", open).build())
            .addAction(android.app.Notification.Action.Builder(null, "Dismiss", NotifyDismissReceiver.pending(ctx, NOTIFY_ID)).build())
            .build()
        return runCatching { nm.notify(NOTIFY_ID, n) }.onSuccess { NotifyLog.add(ctx, NOTIFY_ID, title, text, fitness) }.isSuccess
    }
}

/** A notification's "Dismiss" button: just removes the notification. */
class NotifyDismissReceiver : BroadcastReceiver() {
    companion object {
        const val EXTRA_ID = "notify_id"
        fun pending(ctx: Context, id: Int): PendingIntent = PendingIntent.getBroadcast(
            ctx, id * 10 + 9, Intent(ctx, NotifyDismissReceiver::class.java).putExtra(EXTRA_ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    override fun onReceive(ctx: Context, i: Intent) {
        val id = i.getIntExtra(EXTRA_ID, -1)
        if (id >= 0) runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(id) }
    }
}
