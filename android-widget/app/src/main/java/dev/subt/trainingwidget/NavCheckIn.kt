package dev.subt.trainingwidget

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * "Share run" check-in: if you're not back by the expected finish + 30 min, a reminder to send your contact a check-in (one tap opens the
 * share sheet with "All OK, still out on my run"). Cancelled when phone navigation reaches the end, or with "I'm back".
 */
object NavCheckIn {
    const val LATE_MIN = 30
    const val ACTION_FIRE = "dev.subt.trainingwidget.nav.CHECKIN"
    const val ACTION_BACK = "dev.subt.trainingwidget.nav.BACK"
    private const val REQ = 0x4E50
    private const val NOTE_ID = 0x4E51
    private const val K_AT = "checkin_at"
    private const val K_FINISH = "checkin_finish"

    private fun pi(ctx: Context): PendingIntent = PendingIntent.getBroadcast(ctx, REQ,
        Intent(ctx, NavCheckInReceiver::class.java).setAction(ACTION_FIRE), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Reminder at [atMs] (finish + 30 min); [finishClock] ("16:58") is shown in it. */
    fun arm(ctx: Context, atMs: Long, finishClock: String) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi(ctx))
        NavStore.prefs(ctx).edit().putLong(K_AT, atMs).putString(K_FINISH, finishClock).apply()
    }

    fun cancel(ctx: Context) {
        runCatching { ctx.getSystemService(AlarmManager::class.java)?.cancel(pi(ctx)) }
        runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTE_ID) }
        NavStore.prefs(ctx).edit().remove(K_AT).remove(K_FINISH).apply()
    }

    /** When the reminder is set for, or 0. */
    fun armedAt(ctx: Context): Long = NavStore.prefs(ctx).getLong(K_AT, 0L).takeIf { it > System.currentTimeMillis() - 6 * 3_600_000L } ?: 0L

    fun post(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        NavService.ensureChannel(ctx)
        val finish = NavStore.prefs(ctx).getString(K_FINISH, null)
        val send = Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, NavShare.CHECK_IN_TEXT), "Send a check-in")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val open = PendingIntent.getActivity(ctx, REQ + 1, send, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val back = PendingIntent.getBroadcast(ctx, REQ + 2, Intent(ctx, NavCheckInReceiver::class.java).setAction(ACTION_BACK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, NavService.NAV_CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("Not back yet?")
            .setContentText((if (finish != null) "You planned to be back by $finish. " else "") + "Tap to send a check-in.")
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Send check-in", open).build())
            .addAction(Notification.Action.Builder(null, "I'm back", back).build())
            .build()
        runCatching { ctx.getSystemService(NotificationManager::class.java)?.notify(NOTE_ID, n) }
    }
}

class NavCheckInReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        runCatching {
            when (intent.action) {
                NavCheckIn.ACTION_FIRE -> NavCheckIn.post(ctx)
                NavCheckIn.ACTION_BACK -> NavCheckIn.cancel(ctx)
            }
        }.onFailure { DebugLog.error("nav: check-in reminder failed", it) }
    }
}
