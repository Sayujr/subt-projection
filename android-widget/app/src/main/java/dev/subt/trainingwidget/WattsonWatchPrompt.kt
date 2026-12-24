package dev.subt.trainingwidget

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * The watch prompt after every auto jump: a separate, non-ongoing, high-priority notification "Wattson: rep 1 started?" with exactly three
 * actions, Yes / Earlier / Later (Garmin Connect forwards normal notifications with actions to the watch).
 *  - Earlier / Later move one step at once and post the prompt again under the same id.
 *  - [ACCEPT_MS] with no press after the last Earlier / Later: accepted (dismissed; the coach hears a "confirmed" jump).
 *  - No press at all within [GUESS_MS]: the guess stands (dismissed).
 *  - Yes: accepted and dismissed.
 *  - The watch data field likely just buzzed (a step change in the last [BUZZ_MS]): the prompt waits [BUZZ_MS] before it goes out.
 * Runs on the service's thread; the service calls [tick] every second.
 */
class WattsonWatchPrompt(private val ctx: Context) {
    companion object {
        const val ID = 141
        /** The "Wattson run ended" channel ([WattsonService.END_CHANNEL]); the old "wattson_watch" channel is gone ([NotifyChannels]). */
        const val CHANNEL = WattsonService.END_CHANNEL
        const val ACCEPT_MS = 15_000L
        const val GUESS_MS = 60_000L
        const val BUZZ_MS = 3_000L
    }

    private var postAt = 0L          // when the pending post goes out (0 = none pending)
    private var shownAt = 0L         // first shown (0 = not showing)
    private var lastPressAt = 0L     // last Earlier / Later (0 = none)
    private var text = ""

    val active get() = postAt > 0 || shownAt > 0

    private fun nm(): NotificationManager? = ctx.getSystemService(NotificationManager::class.java)

    /** An auto jump happened; [question] e.g. "rep 1 started?"; [lastStepChangeMs]: when the step last changed by time. */
    fun onAutoJump(question: String, now: Long, lastStepChangeMs: Long) {
        text = question
        lastPressAt = 0L; shownAt = 0L
        postAt = if (now - lastStepChangeMs < BUZZ_MS) now + BUZZ_MS else now
        if (postAt <= now) show(now)
    }

    /** Earlier / Later were pressed and the engine moved; the prompt goes out again with the new guess. */
    fun onMoved(question: String, now: Long) {
        text = question
        lastPressAt = now
        if (shownAt == 0L) shownAt = now
        postAt = 0L
        show(now, keepShownAt = true)
    }

    /** Yes, or a snap back: dismissed. */
    fun dismiss() {
        postAt = 0L; shownAt = 0L; lastPressAt = 0L
        runCatching { nm()?.cancel(ID) }
    }

    /** Returns true when the guess is now accepted after Earlier / Later (the service tells the coach "confirmed"). */
    fun tick(now: Long): Boolean {
        if (postAt in 1..now) show(now)
        if (shownAt == 0L) return false
        if (lastPressAt > 0 && now - lastPressAt >= ACCEPT_MS) { dismiss(); return true }
        if (lastPressAt == 0L && now - shownAt >= GUESS_MS) { dismiss(); return false }
        return false
    }

    private fun allowed() = Build.VERSION.SDK_INT < 33 ||
        ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun action(title: String, act: String, req: Int): Notification.Action {
        val pi = PendingIntent.getService(ctx, req, Intent(ctx, WattsonService::class.java).setAction(act),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(null, title, pi).build()
    }

    private fun show(now: Long, keepShownAt: Boolean = false) {
        postAt = 0L
        if (!keepShownAt || shownAt == 0L) shownAt = now
        if (!allowed()) return
        runCatching {
            // the watch prompts share the "Wattson run ended" channel (one of the 15 categories); same id, name and importance as there
            nm()?.createNotificationChannel(NotificationChannel(CHANNEL, "Wattson run ended", NotificationManager.IMPORTANCE_HIGH))
            val n = Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("Wattson: $text")
                .setContentText("Yes, or Earlier / Later to move one step")
                .setCategory(Notification.CATEGORY_REMINDER)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .setOngoing(false)
                .setTimeoutAfter(GUESS_MS + 5_000)
                .addAction(action("Yes", WattsonLink.ACTION_WATCH_YES, 1411))
                .addAction(action("Earlier", WattsonLink.ACTION_WATCH_EARLIER, 1412))
                .addAction(action("Later", WattsonLink.ACTION_WATCH_LATER, 1413))
                .build()
            nm()?.notify(ID, n)
        }
    }
}
