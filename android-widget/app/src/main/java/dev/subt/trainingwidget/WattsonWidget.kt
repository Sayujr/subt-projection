package dev.subt.trainingwidget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import org.json.JSONObject

/**
 * The thin Wattson widget (4×1): "▶ 4×8 SubT · 6:45" (tap: the pre-run screen) and, while a run is on, "Rep 3/4 ·" with the step's
 * time left counting down on its own (a Chronometer, so the widget is only redrawn when the step changes).
 */
class WattsonWidget : BaseWidgetProvider() {
    override fun render(ctx: Context, mgr: AppWidgetManager, id: Int) = Companion.render(ctx, mgr, id, WattsonLive.current())

    companion object {
        fun ids(ctx: Context): IntArray = AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, WattsonWidget::class.java))

        fun renderAll(ctx: Context, live: WattsonSnapshot? = WattsonLive.current()) {
            val mgr = AppWidgetManager.getInstance(ctx)
            ids(ctx).forEach { render(ctx, mgr, it, live) }
        }

        /** "Rep 3/4" / "Warm-up" / "Rest · rep 2 next" for a running snapshot. */
        fun stepTitle(s: WattsonSnapshot): String {
            val steps = s.plan?.steps.orEmpty()
            val st = steps.getOrNull(s.step)
            val reps = steps.count { it.kind.isWork }
            val n = steps.take(s.step + 1).count { it.kind.isWork }
            return when {
                !s.running -> "Waiting for you to start"
                s.paused -> "Paused"
                st == null -> s.plan?.name ?: "Run"
                st.kind.isWork && reps > 1 -> "Rep $n/$reps"
                st.kind.isWork -> "Main part"
                st.kind == WStepKind.WARMUP -> "Warm-up"
                st.kind == WStepKind.COOLDOWN -> "Cool-down"
                st.kind == WStepKind.REST -> if (n < reps) "Rest · rep ${n + 1} next" else "Rest"
                else -> st.label.ifBlank { "Step ${s.step + 1}" }
            }
        }

        /** "Rep 3/4 · 4:12 left" (for the Today strip). */
        fun liveLine(s: WattsonSnapshot): String = stepTitle(s) + " · " + WattsonLiveActivity.clock(s.stepLeft) + " left"

        fun render(ctx: Context, mgr: AppWidgetManager, id: Int, live: WattsonSnapshot?) {
            val v = RemoteViews(ctx.packageName, R.layout.widget_wattson)
            val running = live != null && live.mode == "run" && (live.running || live.plan != null)
            if (running) {
                val s = live!!
                v.setTextViewText(R.id.wt_text, stepTitle(s) + if (s.running && !s.paused) " ·" else "")
                if (s.running && !s.paused) {
                    v.setViewVisibility(R.id.wt_chrono, View.VISIBLE)
                    v.setChronometer(R.id.wt_chrono, SystemClock.elapsedRealtime() + s.stepLeft * 1000L, "%s left", true)
                    v.setChronometerCountDown(R.id.wt_chrono, true)
                } else {
                    v.setViewVisibility(R.id.wt_chrono, View.GONE)
                    v.setChronometer(R.id.wt_chrono, SystemClock.elapsedRealtime(), null, false)
                }
                v.setTextViewText(R.id.wt_sub, s.lastLine ?: "")
                v.setOnClickPendingIntent(R.id.wt_root, PendingIntent.getActivity(ctx, 7411,
                    Intent(ctx, WattsonLiveActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            } else {
                val w = WattsonPlanner.today(Prefs.snapshot(ctx)).first.firstOrNull()
                v.setViewVisibility(R.id.wt_chrono, View.GONE)
                v.setChronometer(R.id.wt_chrono, SystemClock.elapsedRealtime(), null, false)
                v.setTextViewText(R.id.wt_text, if (w != null) "▶ " + WattsonPlanner.shortLabel(w) else "No run left today")
                v.setTextViewText(R.id.wt_sub, if (w != null) WattsonPlanner.runType(w).label else "")
                val i = if (w != null) Intent(ctx, WattsonPreRunActivity::class.java).putExtra(WattsonPreRunActivity.EXTRA_EVENT, w.eventId ?: -1L)
                    else Intent(ctx, MainActivity::class.java)
                v.setOnClickPendingIntent(R.id.wt_root, PendingIntent.getActivity(ctx, 7410, i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            runCatching { mgr.updateAppWidget(id, v) }
        }
    }
}

/**
 * The service's state broadcast in the main process (registered in the manifest, package-only): keeps [WattsonLive] current and
 * redraws the widget when the step, pause or run state changes (the countdown runs on its own in between). The service sends this
 * receiver a state only on such a change or every 30 s ([WattsonBroadcastPlan]); its per-second copies skip manifest receivers.
 */
class WattsonStateReceiver : BroadcastReceiver() {
    companion object {
        @Volatile private var lastKey: String? = null
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != WattsonLink.ACTION_STATE) return
        val s = runCatching { WattsonSnapshot.fromJson(JSONObject(intent.getStringExtra("json") ?: return)) }.getOrNull() ?: return
        WattsonLive.update(s)
        // redraw on a step change, pause/resume, start/end, or when the countdown drifts by more than 3 s from the planned step time
        val key = "${s.running}|${s.paused}|${s.step}|${s.mode}|${s.lastLine}|${(s.stepLeft + s.stepElapsed) / 3}"
        if (key == lastKey) return
        lastKey = key
        if (WattsonWidget.ids(ctx).isNotEmpty()) WattsonWidget.renderAll(ctx, s.takeIf { it.mode != "idle" })
    }
}
