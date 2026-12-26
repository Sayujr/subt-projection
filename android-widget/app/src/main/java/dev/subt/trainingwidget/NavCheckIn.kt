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
 * share sheet with "All OK, still out on my run"). Set when you share; timed again from the real start once phone navigation starts
 * (start + planned time + 30 min). Kept in prefs and set again after a reboot ([rearm], from [DailyRefreshReceiver]). Cancelled when
 * phone navigation reaches the end, or with "I'm back". It goes out on "Health alerts", so silencing the navigation card doesn't silence it.
 */
object NavCheckIn {
    const val LATE_MIN = 30
    const val ACTION_FIRE = "dev.subt.trainingwidget.nav.CHECKIN"
    const val ACTION_BACK = "dev.subt.trainingwidget.nav.BACK"
    private const val REQ = 0x4E50
    const val NOTE_ID = 0x4E51
    private const val K_AT = "checkin_at"
    private const val K_FINISH = "checkin_finish"
    private const val K_FIRED = "checkin_fired"

    private fun pi(ctx: Context): PendingIntent = PendingIntent.getBroadcast(ctx, REQ,
        Intent(ctx, NavCheckInReceiver::class.java).setAction(ACTION_FIRE), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Reminder at [atMs] (finish + 30 min); [finishClock] ("16:58") is shown in it. */
    fun arm(ctx: Context, atMs: Long, finishClock: String) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi(ctx))
        NavStore.prefs(ctx).edit().putLong(K_AT, atMs).putString(K_FINISH, finishClock).putBoolean(K_FIRED, false).apply()
    }

    /** "16:58" for an epoch ms, in this phone's time zone. */
    fun clock(ms: Long): String {
        val t = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
        return RGeo.hhmm(t.hour * 60 + t.minute)
    }

    /**
     * Phone navigation has started: a reminder set by "Share run" (and not yet gone off) is timed again from now: start + [planMin] + 30
     * min. Nothing when no reminder was set. Returns the new time, or 0.
     */
    fun retime(ctx: Context, startMs: Long, planMin: Int): Long {
        val sp = NavStore.prefs(ctx)
        if (sp.getLong(K_AT, 0L) <= 0L || sp.getBoolean(K_FIRED, false)) return 0L
        val at = NavCheckInTime.dueAt(startMs, planMin)
        arm(ctx, at, clock(NavCheckInTime.finishAt(startMs, planMin)))
        runCatching { DebugLog.log(ctx, DebugLog.DEC, "nav: check-in reminder timed from the start, due in ${planMin + LATE_MIN} min") }
        return at
    }

    /** After a reboot or an app update (alarms are lost): sets the saved reminder again, or posts it now if it fell due meanwhile. */
    fun rearm(ctx: Context) {
        val sp = NavStore.prefs(ctx)
        val at = sp.getLong(K_AT, 0L)
        when (NavCheckInTime.rearm(at, sp.getBoolean(K_FIRED, false), System.currentTimeMillis())) {
            NavCheckInTime.Rearm.ALARM -> ctx.getSystemService(AlarmManager::class.java)?.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx))
            NavCheckInTime.Rearm.POST_NOW -> post(ctx)
            NavCheckInTime.Rearm.NONE -> {}
        }
    }

    /** The reminder has gone off (shown, or due while the phone was off). */
    fun fired(ctx: Context): Boolean = NavStore.prefs(ctx).getBoolean(K_FIRED, false)

    fun cancel(ctx: Context) {
        runCatching { ctx.getSystemService(AlarmManager::class.java)?.cancel(pi(ctx)) }
        runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTE_ID) }
        NavStore.prefs(ctx).edit().remove(K_AT).remove(K_FINISH).remove(K_FIRED).apply()
    }

    /** When the reminder is set for, or 0. */
    fun armedAt(ctx: Context): Long = NavStore.prefs(ctx).getLong(K_AT, 0L).takeIf { it > System.currentTimeMillis() - 6 * 3_600_000L } ?: 0L

    fun post(ctx: Context) {
        NavStore.prefs(ctx).edit().putBoolean(K_FIRED, true).apply()
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        runCatching { Notifier.ensureChannels(ctx) }
        val finish = NavStore.prefs(ctx).getString(K_FINISH, null)
        val send = Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, NavShare.CHECK_IN_TEXT), "Send a check-in")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val open = PendingIntent.getActivity(ctx, REQ + 1, send, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val back = PendingIntent.getBroadcast(ctx, REQ + 2, Intent(ctx, NavCheckInReceiver::class.java).setAction(ACTION_BACK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, NotifyChannels.HEALTH)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("Not back yet?")
            .setContentText((if (finish != null) "You planned to be back by $finish. " else "") + "Tap to send a check-in.")
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Send check-in", open).build())
            .addAction(Notification.Action.Builder(null, "I'm back", back).build())
            .build()
        runCatching { ctx.getSystemService(NotificationManager::class.java)?.notify(NOTE_ID, n) }
            .onSuccess { NotifyLog.add(ctx, NOTE_ID, "Not back yet?", if (finish != null) "You planned to be back by $finish." else "The reminder to send a check-in.", Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "HOME")) }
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
