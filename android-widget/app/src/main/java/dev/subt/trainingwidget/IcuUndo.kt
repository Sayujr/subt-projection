package dev.subt.trainingwidget

import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The Undo button on every notice that reports a change the app made to intervals.icu.
 * Kinds: "fix:<id,id,…>" (records in [FixLog]), "swap" or "swap:<set>" (the last or that swap / one-tap add, [SwapFlow.undo]), "bike" ([BikeDrop.restore]).
 */
object IcuUndo {
    const val RESULT_ID = 68
    const val CHANGES_ID = 69

    fun action(ctx: Context, undo: String): Notification.Action {
        val pi = PendingIntent.getBroadcast(ctx, 900 + (undo.hashCode() and 0xffff), Intent(ctx, IcuUndoReceiver::class.java).putExtra("undo", undo),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(null, if (undo == "bike") "Restore" else "Undo", pi).build()
    }

    /** Did [msg], what [run] said, leave nothing to undo? */
    fun worked(msg: String) = listOf("Couldn't", "couldn't", "the rest", "Connect", "again", "failed").none { it in msg }

    fun fix(ids: List<String>) = "fix:" + ids.joinToString(",")

    /** Automatic changes worth a notice: run-side changes the app writes on its own. Gym fixes, pairing, planned-load copies,
     *  Hevy and training-max updates stay silent (still undoable from the change log); "Gym moved" keeps its own notice. */
    private val AUTO = setOf(FixLog.Why.RUN_RATING, FixLog.Why.RUN_TARGETS)

    /** Fields that change the plan's numbers; renames, descriptions and pairing alone stay silent (still undoable from the change log). */
    private val MATTERS = setOf("icu_training_load", "moving_time", "start_date_local", "type")

    fun matters(r: FixLog.Rec) = r.kind == FixLog.Kind.EVENT_CREATED || r.kind == FixLog.Kind.ACTIVITY_CREATED ||
        r.after?.keys()?.asSequence()?.any { it in MATTERS } == true

    /** New undoable automatic changes since the last notice that change load, time, date or type. Pure, for tests. */
    fun pending(recs: List<FixLog.Rec>, since: Long): List<FixLog.Rec> =
        recs.filter { it.at > since && it.why in AUTO && it.undoable && it.batch == null && matters(it) }

    /** One notice per background run listing the new automatic changes, with Undo for all of them. */
    fun notifyChanges(ctx: Context) {
        val sp = ctx.getSharedPreferences("icu_undo", Context.MODE_PRIVATE)
        val since = sp.getLong("since", 0L).takeIf { it > 0 } ?: run { sp.edit().putLong("since", System.currentTimeMillis()).apply(); return }
        val recs = pending(FixLog.all(ctx), since)
        if (recs.isEmpty()) return
        sp.edit().putLong("since", recs.maxOf { it.at }).apply()
        val lines = recs.take(4).map { "• " + FixLog.line(it) } + (if (recs.size > 4) listOf("+ ${recs.size - 4} more") else emptyList())
        Notifier.post(ctx, Notifier.DAILY, CHANGES_ID, "intervals.icu updated · ${recs.size} change" + if (recs.size > 1) "s" else "",
            lines.joinToString("\n"), "HOME", undo = fix(recs.map { it.id }))
    }

    fun run(ctx: Context, undo: String): String = when {
        undo == "bike" -> BikeDrop.restore(ctx)
        undo == "swap" -> SwapFlow.undo(ctx)
        undo.startsWith("swap:") -> SwapFlow.undo(ctx, undo.removePrefix("swap:"))
        undo == "remove" -> DayRemove.restore(ctx)
        undo.startsWith("fix:") -> {
            val ids = undo.removePrefix("fix:").split(",").filter { it.isNotBlank() }.toSet()
            val recs = FixLog.newestFirst(ctx).filter { it.id in ids && it.undoable }
            var n = 0; var failed = 0
            for (r0 in recs) runCatching {
                val r = FixLog.all(ctx).firstOrNull { it.id == r0.id } ?: r0   // read again: a restored event may have a new id
                if (r.undoable) { FixLog.undo(ctx, r); n++ }
            }.onFailure { failed++ }
            runCatching { Refresh.now(ctx, replace = true) }
            when {
                recs.isEmpty() -> "Already undone"
                failed == 0 -> "Undone: $n change" + (if (n > 1) "s" else "") + " put back in intervals.icu"
                else -> "Undone $n of ${recs.size}; the rest can be undone from the change log"
            }
        }
        else -> "Nothing to undo"
    }
}

class IcuUndoReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val undo = intent.getStringExtra("undo") ?: return
        val pending = goAsync()
        Thread {
            PreviewAsk.agree()   // an Undo from a notification has no screen to ask on
            val msg = runCatching { IcuUndo.run(ctx.applicationContext, undo) }.getOrElse { "Couldn't undo: ${ErrText.shown("IcuUndo", it)}" }
            // it worked: nothing left to undo there. After a failure the notice stays, to try again
            if (IcuUndo.worked(msg)) NoticeOrder.undone(ctx.applicationContext, undo)
            Notifier.post(ctx.applicationContext, Notifier.DAILY, IcuUndo.RESULT_ID, "Undo", msg, "HOME")
            pending.finish()
        }.start()
    }
}
