package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Looper
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * While the travel preview is on, a change you tap still works, but asks first: the preview is only a view, the change is real.
 * [check] goes at the start of a tapped change, on its background thread; one answer covers that whole tap.
 */
object PreviewAsk {
    const val TITLE = "You're in travel preview"
    const val TEXT = "The preview is only a view, but this change is real: it goes to your own data (intervals.icu, Hevy or this phone). Make it?"
    const val NO = "Nothing was changed. Travel preview is on, so changes wait for your yes in the app"
    private const val WAIT_SEC = 60L
    private const val ANSWER_MS = 120_000L

    @Volatile private var top = WeakReference<Activity>(null)
    private class Said(val yes: Boolean, val at: Long)
    private val said = ThreadLocal<Said?>()

    fun install(app: Application) = app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(a: Activity) { top = WeakReference(a) }
        override fun onActivityPaused(a: Activity) { if (top.get() === a) top = WeakReference(null) }
        override fun onActivityCreated(a: Activity, b: Bundle?) {}
        override fun onActivityStarted(a: Activity) {}
        override fun onActivityStopped(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
        override fun onActivityDestroyed(a: Activity) {}
    })

    private fun answer(): Said? = said.get()?.takeIf { System.currentTimeMillis() - it.at < ANSWER_MS }

    /** Already agreed for this tap (this thread). */
    fun agree() = said.set(Said(true, System.currentTimeMillis()))

    /** A tap on a notification has no screen to ask on: the change is refused while previewing. */
    fun cannotAsk() = said.set(Said(false, System.currentTimeMillis()))

    /** For writers that also run by themselves: blocked while previewing, unless you just agreed on this thread. Never asks. */
    fun blocked(ctx: Context): Boolean = PreviewStore.active(ctx) && answer()?.yes != true

    /** Returns when the change may go ahead; throws [NO] when you say no. [undo]: an Undo from a notification has no screen to ask on and goes ahead. */
    fun check(ctx: Context, undo: Boolean = false) {
        if (!PreviewStore.active(ctx)) return
        answer()?.let { if (it.yes) return else throw IllegalStateException(NO) }
        val a = top.get()
        if (a == null || a.isFinishing || a.isDestroyed) { if (undo) return; throw IllegalStateException(NO) }
        if (Looper.myLooper() == Looper.getMainLooper()) throw IllegalStateException(NO)   // can't wait for an answer here
        val done = CountDownLatch(1)
        var yes = false
        var dialog: AlertDialog? = null
        a.runOnUiThread {
            if (a.isFinishing || a.isDestroyed) { done.countDown(); return@runOnUiThread }
            dialog = AlertDialog.Builder(a).setTitle(TITLE).setMessage(TEXT)
                .setPositiveButton("Make the change") { _, _ -> yes = true }
                .setNegativeButton("Cancel", null)
                .setOnDismissListener { done.countDown() }.show()
        }
        if (!done.await(WAIT_SEC, TimeUnit.SECONDS)) a.runOnUiThread { runCatching { dialog?.dismiss() } }
        said.set(Said(yes, System.currentTimeMillis()))
        if (!yes) throw IllegalStateException(NO)
    }

    /** For functions that answer with a message instead of throwing: null = go ahead. */
    fun refusal(ctx: Context, undo: Boolean = false): String? = runCatching { check(ctx, undo) }.exceptionOrNull()?.message

    /** The same question from a tap on the screen, for changes kept on this phone. */
    fun gate(a: Activity, go: () -> Unit) {
        if (!PreviewStore.active(a)) { go(); return }
        AlertDialog.Builder(a).setTitle(TITLE).setMessage(TEXT).setPositiveButton("Make the change") { _, _ -> go() }.setNegativeButton("Cancel", null).show()
    }
}
