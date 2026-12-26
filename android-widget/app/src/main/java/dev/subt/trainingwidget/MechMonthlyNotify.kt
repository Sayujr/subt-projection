package dev.subt.trainingwidget

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

/**
 * "<Month> mechanics report" on the 1st of each month (or the first day it can, up to the 5th), from the set time (default 09:10) and never in quiet hours: a two-line
 * summary from [MechReport.lastMonthSummary], with "Open report" (the Mechanics page) and "Share" (share-sheet text).
 * Once per month; nothing when there is no summary.
 */
object MechMonthlyNotify {
    const val NOTIFY_ID = 192
    const val CAT = "mech_monthly"
    private fun sp(ctx: Context) = ctx.getSharedPreferences("mech_monthly", Context.MODE_PRIVATE)

    // ---- pure rules (tested)

    /** The last day of the month the notice can still go out (a phone that was off or asleep on the 1st catches up). */
    const val LAST_DAY = 5

    /**
     * True on days 1–[LAST_DAY] of the month, from [atMin] (minutes after midnight), outside quiet hours, when this month's notice
     * hasn't gone out.
     */
    fun due(today: LocalDate, now: LocalTime, atMin: Int, lastSentMonth: String?): Boolean {
        if (today.dayOfMonth > LAST_DAY) return false
        if (QuietHours.isQuiet(now)) return false
        if (now.hour * 60 + now.minute < atMin) return false
        return lastSentMonth != YearMonth.from(today).toString()
    }

    /** "December mechanics report" for the month before [today]. */
    fun defaultTitle(today: LocalDate): String =
        today.minusMonths(1).month.getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " mechanics report"

    fun shareText(title: String, body: String) = "$title\n$body"

    // ---- background check

    fun checkIfDue(ctx: Context) {
        val N = NotifySettings
        val c = N.cat(CAT)
        if (!N.isOn(ctx, c)) return
        val today = LocalDate.now()
        if (!due(today, LocalTime.now(), N.time(ctx, c), sp(ctx).getString("sent_month", null))) return
        val (t, body) = MechReport.lastMonthSummary(ctx) ?: return
        val title = t.ifBlank { defaultTitle(today) }
        if (post(ctx, title, body)) {
            sp(ctx).edit().putString("sent_month", YearMonth.from(today).toString()).apply()
            DebugLog.decision(ctx, "monthly mechanics report notice: $title")
        }
    }

    private fun post(ctx: Context, title: String, text: String): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        if (!runCatching { PhaseStore.notifyAllowed(ctx, NOTIFY_ID) }.getOrDefault(true)) return false
        val nm: NotificationManager = ctx.getSystemService(NotificationManager::class.java) ?: return false
        Notifier.ensureChannels(ctx)
        val ch = Notifier.channelFor(NOTIFY_ID)
        val report = Intent(ctx, MechanicsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val open = PendingIntent.getActivity(ctx, NOTIFY_ID * 10, report, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, shareText(title, text))
        val chooser = Intent.createChooser(send, "Share report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val share = PendingIntent.getActivity(ctx, NOTIFY_ID * 10 + 1, chooser, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = android.app.Notification.Builder(ctx, ch)
            .setSmallIcon(R.drawable.ic_notify).setContentTitle(title).setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setContentIntent(open).setAutoCancel(true)
            .addAction(android.app.Notification.Action.Builder(null, "Open report", open).build())
            .addAction(android.app.Notification.Action.Builder(null, "Share", share).build())
            .build()
        return runCatching { nm.notify(NOTIFY_ID, n) }.onSuccess { NotifyLog.add(ctx, NOTIFY_ID, title, text, report) }.isSuccess
    }
}
