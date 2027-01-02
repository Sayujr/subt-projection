package dev.subt.trainingwidget

import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Long-run boost, the Android part: what is kept on the phone ([BoostStore]), reading the run from intervals.icu, writing the longer
 * workout (with Undo), the 18:00 question with its buttons ([LongBoostNotify], [BoostReceiver]) and the card on Today ([LongBoostUi]).
 */
object LongBoostRun {
    /** The planned run a question is about, as read from intervals.icu. [ctlOnDay]: intervals.icu's projected Fitness for that day. */
    class Offer(
        val date: LocalDate, val kind: LongBoost.Kind, val eventId: Long, val name: String, val desc: String, val load: Double,
        val ctlOnDay: Double?, val fetchedAt: Long,
    ) {
        val parsed: LongBoost.Parsed? get() = LongBoost.parse(desc)

        fun toJson(): JSONObject = JSONObject().put("d", date.toString()).put("k", kind.name).put("id", eventId).put("n", name).put("desc", desc)
            .put("l", load).putOpt("ctl", ctlOnDay).put("at", fetchedAt)

        companion object {
            fun fromJson(o: JSONObject): Offer? = runCatching {
                Offer(LocalDate.parse(o.getString("d")), LongBoost.Kind.valueOf(o.getString("k")), o.getLong("id"), o.optString("n"), o.optString("desc"),
                    o.optDouble("l", 0.0), if (o.has("ctl") && !o.isNull("ctl")) o.getDouble("ctl") else null, o.optLong("at"))
            }.getOrNull()
        }
    }

    /** One choice's figures: [add] minutes in all, each block [from] → [to], load +[load], fitness +[fit]. */
    class Choice(val add: Int, val from: List<Int>, val to: List<Int>, val load: Int, val fit: Double, val raw: Double)

    fun choices(o: Offer, ratio: Double): List<Choice> {
        val p = o.parsed ?: return emptyList()
        val factor = LoadFactors.fit("Run", 1.0)
        return LongBoost.CHOICES.map { add ->
            val raw = LongBoost.rawLoad(o.load, p.workTotal, add)
            val load = LongBoost.shownLoad(raw, ratio)
            Choice(add, p.workMinutes, p.workMinutes.map { it + add / 2 }, load, LongBoost.fitnessDelta(load.toDouble(), factor), raw)
        }
    }

    /** "50' → 55' each", or "45' + 50' → 50' + 55'" when the blocks differ. */
    fun blocksLine(c: Choice): String =
        if (c.from.distinct().size == 1) "${c.from[0]}' → ${c.to[0]}' each" else c.from.joinToString(" + ") { "$it'" } + " → " + c.to.joinToString(" + ") { "$it'" }

    private fun ctlOn(api: IcuApi, today: LocalDate, day: LocalDate): Double? =
        runCatching { api.fitnessDays(today, day).lastOrNull { it.first == day.toString() }?.second }.getOrNull()

    /**
     * Reads the run [today] asks about from intervals.icu and keeps it; null when today asks about nothing or that day has no long /
     * E-Steady run with two work blocks. Network: call off the main thread.
     */
    fun prepare(ctx: Context, today: LocalDate = LocalDate.now()): Offer? {
        val (day, kind) = LongBoost.target(today) ?: return null
        val creds = Prefs.credentials(ctx) ?: return null
        val api = IcuApi(creds)
        val ev = api.fetchEventsRaw(day, day).firstOrNull { e ->
            e.optString("category") == "WORKOUT" && LongBoost.isLongRun(e.optString("name"), e.optString("type")) &&
                LongBoost.parse(e.optString("description")) != null
        }
        if (ev == null) { BoostStore.saveOffer(ctx, null, day); return null }
        val o = Offer(day, kind, ev.getLong("id"), ev.optString("name"), ev.optString("description"),
            if (ev.isNull("icu_training_load")) 0.0 else ev.optDouble("icu_training_load", 0.0), ctlOn(api, today, day), System.currentTimeMillis())
        BoostStore.saveOffer(ctx, o, day)
        return o
    }

    /** What a change left: the text for the card and the notice, and the change-log record for Undo. */
    class Done(val title: String, val line: String, val recId: String?)

    /**
     * Writes the longer workout: the description with [add] minutes split into the two work blocks, the name's minutes moved on and the
     * time, in one PUT recorded in the change log (Undo puts the old description, name and time back). Then reads the event and
     * intervals.icu's projected Fitness again, shows our figure next to the real one and tunes later figures. Network: off the main thread.
     */
    fun apply(ctx: Context, o: Offer, add: Int): Done {
        PreviewAsk.check(ctx)
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        val gym = GymIcu(creds)
        val icu = IcuApi(creds)
        val today = LocalDate.now()
        val ratio = BoostStore.ratio(ctx, o.kind)
        var oldLoad = 0.0
        var raw = 0.0
        var newTotal = 0
        var newBlocks = emptyList<Int>()
        val ctlBefore = ctlOn(icu, today, o.date)
        val rec: FixLog.Rec = IcuWriteLock.hold {
            val cur = gym.getEvent(o.eventId)
            val desc = if (cur.isNull("description")) "" else cur.optString("description")
            val p = LongBoost.parse(desc) ?: throw IllegalStateException("This run no longer has two work blocks")
            val newDesc = LongBoost.rewrite(desc, add) ?: throw IllegalStateException("Couldn't change the workout text")
            oldLoad = if (cur.isNull("icu_training_load")) 0.0 else cur.optDouble("icu_training_load", 0.0)
            raw = LongBoost.rawLoad(oldLoad, p.workTotal, add)
            newTotal = p.totalMinutes + add
            newBlocks = p.workMinutes.map { it + add / 2 }
            val body = JSONObject().put("description", newDesc)
            val name = cur.optString("name")
            LongBoost.renamed(name, add, p.totalMinutes, p.workTotal)?.let { body.put("name", it) }
            val mt = cur.optInt("moving_time", 0)
            if (mt > 0) body.put("moving_time", mt + add * 60)
            // the record this write made, so Undo goes to exactly this change
            FixWrite.event(ctx, gym, o.eventId, o.date.toString(), FixLog.Why.PLAN_CHANGE, "$name +$add min", body, byYou = true)
        }
        val ours = LongBoost.shownLoad(raw, ratio)
        val ourFit = LongBoost.fitnessDelta(ours.toDouble(), LoadFactors.fit("Run", 1.0))
        // intervals.icu works out the new planned load and its Fitness projection itself: give it a moment, then read both again
        runCatching { Thread.sleep(3000) }
        val after = runCatching { gym.getEvent(o.eventId) }.getOrNull()
        val newLoad = after?.let { if (it.isNull("icu_training_load")) null else it.optDouble("icu_training_load") }?.takeIf { !it.isNaN() }
        val realLoad = newLoad?.let { Math.round(it - oldLoad).toInt() }
        val ctlAfter = ctlOn(icu, today, o.date)
        val realFit = if (ctlBefore != null && ctlAfter != null) ctlAfter - ctlBefore else null
        if (realLoad != null) LongBoost.ratio(raw, realLoad.toDouble())?.let { BoostStore.addRatio(ctx, o.kind, it) }
        val dayName = o.date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
        val title = "$dayName is now $newTotal min (" + newBlocks.joinToString(" + ") { "$it'" } + ")"
        val line = LongBoost.learnLine(ours, realLoad, ourFit, realFit)
        BoostStore.setAnswer(ctx, o.date, add.toString(), rec.id, "$title\n$line")
        DebugLog.decision(ctx, "long-run boost: +$add min on ${o.date}, load ours $ours, real ${realLoad ?: "?"}")
        runCatching { prepare(ctx, today) }
        runCatching { Refresh.now(ctx, replace = false) }
        return Done(title, line, rec.id)
    }

    /** Puts the run back as it was (the change-log record), then reads it again. Network: off the main thread. */
    fun undo(ctx: Context, recId: String): String {
        val rec = FixLog.all(ctx).firstOrNull { it.id == recId } ?: return "Nothing to undo"
        if (!rec.undoable) return "Already undone"
        IcuWriteLock.hold { FixLog.undo(ctx, rec) }
        // the answer is cleared for the run this change was for (its date), even outside an asking day
        val runDay = runCatching { LocalDate.parse(rec.date) }.getOrNull() ?: LongBoost.target(LocalDate.now())?.first
        if (runDay != null) BoostStore.setAnswer(ctx, runDay, BoostStore.UNDONE)
        runCatching { prepare(ctx) }
        runCatching { Refresh.now(ctx, replace = false) }
        return "Put back as it was"
    }
}

/** What the long-run boost keeps on this phone: the run being asked about, your answer per run and the learned load ratios. */
object BoostStore {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("long_boost", Context.MODE_PRIVATE)

    fun saveOffer(ctx: Context, o: LongBoostRun.Offer?, day: LocalDate) {
        sp(ctx).edit().putString("offer", o?.toJson()?.toString()).putString("checked", day.toString())
            .putLong("checked_at", System.currentTimeMillis()).apply()
    }

    fun offer(ctx: Context, day: LocalDate): LongBoostRun.Offer? =
        sp(ctx).getString("offer", null)?.let { runCatching { LongBoostRun.Offer.fromJson(JSONObject(it)) }.getOrNull() }?.takeIf { it.date == day }

    /** When [day] was last looked up (with or without a run found), ms; 0 when never. */
    fun checkedAt(ctx: Context, day: LocalDate): Long =
        if (sp(ctx).getString("checked", null) == day.toString()) sp(ctx).getLong("checked_at", 0L) else 0L

    /** Answer kept after a boost was undone: the card offers the choices again, the evening question doesn't come back. */
    const val UNDONE = "undone"

    /** The run is read again the next time the card is drawn. */
    fun markStale(ctx: Context) { sp(ctx).edit().putLong("checked_at", 0L).apply() }

    /** "10" / "20" / "30" / "no" / [UNDONE], or null when not answered. */
    fun answer(ctx: Context, day: LocalDate): String? = sp(ctx).getString("ans_$day", null)
    fun recId(ctx: Context, day: LocalDate): String? = sp(ctx).getString("rec_$day", null)
    fun result(ctx: Context, day: LocalDate): String? = sp(ctx).getString("res_$day", null)

    fun setAnswer(ctx: Context, day: LocalDate, answer: String?, recId: String? = null, result: String? = null) {
        sp(ctx).edit().putString("ans_$day", answer).putString("rec_$day", recId).putString("res_$day", result).apply()
    }

    fun ratio(ctx: Context, kind: LongBoost.Kind): Double = LongBoost.average(LongBoost.decode(sp(ctx).getString("ratios_${kind.name}", null)))

    fun addRatio(ctx: Context, kind: LongBoost.Kind, r: Double) {
        val h = LongBoost.addRatio(LongBoost.decode(sp(ctx).getString("ratios_${kind.name}", null)), r)
        sp(ctx).edit().putString("ratios_${kind.name}", LongBoost.encode(h)).apply()
    }
}

/** The evening question (18:00 by default, Settings → Running load): Fri and Sat for Sunday's long run, Tue for Wednesday's. */
object LongBoostNotify {
    const val ASK_ID = 75
    const val RESULT_ID = 76

    fun check(ctx: Context) {
        val N = NotifySettings
        val cat = N.cat("boost")
        if (!N.isOn(ctx, cat)) return
        val now = LocalTime.now()
        if (Weather.quiet(now.hour) || !N.inWindow(now, N.time(ctx, cat), 4)) return
        val today = LocalDate.now()
        val (day, _) = LongBoost.target(today) ?: return
        if (Prefs.lastNotified(ctx, "boost_ask") == today.toString()) return
        if (Prefs.credentials(ctx) == null) return
        val answered = BoostStore.answer(ctx, day) != null
        if (answered) return
        // looked up at most once an hour while no run is found
        if (BoostStore.offer(ctx, day) == null && System.currentTimeMillis() - BoostStore.checkedAt(ctx, day) < 3_600_000L) return
        val o = LongBoostRun.prepare(ctx, today)
        if (!LongBoost.shouldAsk(today, o != null, answered) || o == null) return
        if (!runCatching { PhaseStore.notifyAllowed(ctx, ASK_ID) }.getOrDefault(true)) return
        val cs = LongBoostRun.choices(o, BoostStore.ratio(ctx, o.kind))
        if (cs.isEmpty()) return
        val p = o.parsed ?: return
        val body = if (o.kind == LongBoost.Kind.SUN) "${LongBoost.whenLabel(today, o.date)} ${o.name}."
            else "Wed ${o.name} (${p.totalMinutes} min)."
        val lines = listOf(body) + cs.take(2).map { "+${it.add}: ${LongBoost.figures(it.load, it.fit)}" }
        Notifier.once(ctx, "boost_ask", today.toString()) { show(ctx, LongBoost.question(o.kind), lines.joinToString("\n"), o.date) }
    }

    private fun action(ctx: Context, label: String, day: LocalDate, add: Int): Notification.Action {
        val pi = PendingIntent.getBroadcast(ctx, 760 + add, Intent(ctx, BoostReceiver::class.java).putExtra("date", day.toString()).putExtra("add", add),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(null, label, pi).build()
    }

    private fun allowed(ctx: Context) = Build.VERSION.SDK_INT < 33 ||
        ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** The question with three buttons (+10, +20, Not this week); they are plain notification actions, so they also work from a watch. */
    private fun show(ctx: Context, title: String, text: String, day: LocalDate) {
        if (!allowed(ctx)) return
        Notifier.ensureChannels(ctx)
        val channel = Notifier.channelFor(ASK_ID)
        val open = PendingIntent.getActivity(ctx, ASK_ID,
            Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "HOME").putExtra(NoticeOrder.EXTRA, ASK_ID).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .addAction(action(ctx, "+10", day, 10))
            .addAction(action(ctx, "+20", day, 20))
            .addAction(action(ctx, "Not this week", day, 0))
        if (!NoticeOrder.send(ctx, ASK_ID, n)) return
        NotifyLog.add(ctx, ASK_ID, title, text, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "HOME"))
        runCatching { NotifyQueue.noteSent(ctx, urgent = true) }
    }
}

/** A button of the evening question: +10 / +20 writes the longer run (result notice with Undo); "Not this week" just stops the asking. */
class BoostReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val day = runCatching { LocalDate.parse(intent.getStringExtra("date")) }.getOrNull() ?: return
        val add = intent.getIntExtra("add", 0)
        val app = ctx.applicationContext
        NoticeState.answered(app, "boost"); app.getSystemService(NotificationManager::class.java).cancel(LongBoostNotify.ASK_ID); NoticeOrder.fold(app)
        if (add <= 0) { BoostStore.setAnswer(app, day, "no"); return }
        val pending = goAsync()
        Thread {
            try {
                val r = runCatching {
                    val o = BoostStore.offer(app, day) ?: LongBoostRun.prepare(app)?.takeIf { it.date == day } ?: throw IllegalStateException("the run isn't in intervals.icu any more")
                    PreviewAsk.cannotAsk()
                    LongBoostRun.apply(app, o, add)
                }
                r.onSuccess { d -> Notifier.show(app, Notifier.DAILY, LongBoostNotify.RESULT_ID, d.title, d.line, "HOME", d.recId?.let { IcuUndo.action(app, IcuUndo.fix(listOf(it))) }) }
                r.onFailure { Notifier.show(app, Notifier.DAILY, LongBoostNotify.RESULT_ID, "Long run not changed", it.message ?: "network error", "HOME", null) }
            } finally { pending.finish() }
        }.start()
    }
}

/** The card on Today (Fri, Sat and Tue): the same choice as the notification, with all three options, then the result and Undo. */
object LongBoostUi {
    @Volatile private var loading = false
    @Volatile private var failedAt = 0L

    private fun px(a: Activity, v: Int) = (v * a.resources.displayMetrics.density).toInt()

    fun card(a: Activity, col: LinearLayout, onChange: () -> Unit) {
        val today = LocalDate.now()
        // the run day itself: a boost chosen for today stays as its one line until the day ends
        val (day, kind) = LongBoost.target(today) ?: run { boostedLine(a, col, today, onChange); return }
        if (Prefs.credentials(a) == null) return
        // after a choice: one line ("Sunday +20 (140 min) · Undo", "Sunday: not this week · Change") until the run day ends
        if (boostedLine(a, col, day, onChange)) return
        // a boost undone from the notice's Undo (or the change log): the choices come back, read from the restored run
        val ans0 = BoostStore.answer(a, day)
        if (ans0 != null && ans0 != "no" && ans0 != BoostStore.UNDONE) {
            val r0 = BoostStore.recId(a, day)?.let { id -> FixLog.all(a).firstOrNull { it.id == id } }
            if (r0 == null || r0.undone) { BoostStore.setAnswer(a, day, BoostStore.UNDONE); BoostStore.markStale(a) }
        }
        val o = BoostStore.offer(a, day)
        // looked up again after 3 h (checkedAt 0 = never looked up, so stale)
        val stale = System.currentTimeMillis() - BoostStore.checkedAt(a, day) > 3 * 3_600_000L
        if (o == null || stale) {
            // read the run in the background once (the snapshot says whether that day has a long run at all), then draw again
            val planned = Prefs.snapshot(a)?.week.orEmpty().any { it.date == day.toString() && it.status == WorkoutStatus.PLANNED && LongBoost.isLongRun(it.name, it.type) }
            // after a failed read (no signal) it waits before the next try: the redraw below would otherwise start it again at once
            if ((planned || o != null) && !loading && GymSync.autoDue(stale, failedAt, System.currentTimeMillis())) {
                loading = true
                Thread {
                    runCatching { LongBoostRun.prepare(a.applicationContext, today) }
                    val still = System.currentTimeMillis() - BoostStore.checkedAt(a, day) > 3 * 3_600_000L
                    failedAt = if (still) System.currentTimeMillis() else 0L
                    loading = false
                    a.runOnUiThread { if (!a.isFinishing) onChange() }
                }.start()
            }
        }
        if (o == null) return
        val p = o.parsed ?: return
        val ui = GymUi(a)
        val c = ui.card(col)
        val dateLabel = (if (day == today.plusDays(1)) "TOMORROW · " else "") + day.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)).uppercase(Locale.ENGLISH)
        c.addView(TextView(a).apply { text = dateLabel; letterSpacing = 0.04f; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) })
        ui.text(c, o.name, 20f, GymColors.TEXT, bold = true, top = 2)
        ui.text(c, LongBoost.summary(p), 13f, GymColors.DIM, top = 2)
        c.addView(View(a).apply { setBackgroundColor(GymColors.TRACK) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(a, 1)).apply { topMargin = px(a, 10); bottomMargin = px(a, 8) })

        val ans = BoostStore.answer(a, day)
        val recId = BoostStore.recId(a, day)
        val rec = recId?.let { id -> FixLog.all(a).firstOrNull { it.id == id } }
        val boosted = ans != null && ans != "no" && rec != null && !rec.undone
        val dayName = day.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
        when {
            boosted -> {
                val res = BoostStore.result(a, day).orEmpty().split("\n")
                ui.text(c, res.getOrNull(0) ?: "Long run changed", 15f, GymColors.TEXT, bold = true)
                res.getOrNull(1)?.let { ui.text(c, it, 13f, GymColors.DIM, top = 4) }
                ui.smallButtons(c, listOf(Triple("Undo", false) { undo(a, recId!!, onChange) }))
            }
            ans == "no" -> {
                ui.text(c, "Not this week", 15f, GymColors.DIM)
                ui.smallButtons(c, listOf(Triple("Change", false) { BoostStore.setAnswer(a, day, null); onChange() }))
            }
            else -> {
                ui.text(c, if (kind == LongBoost.Kind.SUN) "Make $dayName longer?" else LongBoost.question(kind), 17f, GymColors.TEXT, bold = true)
                ui.text(c, "Extra time is split across the two blocks.", 13f, GymColors.FAINT, top = 2)
                for (ch in LongBoostRun.choices(o, BoostStore.ratio(a, kind))) choiceRow(a, c, ch) { pick(a, o, ch.add, onChange) }
            }
        }
        val fitNow = o.ctlOnDay?.let { String.format(Locale.US, "%.0f", it) } ?: "—"
        ui.text(c, "Fitness by $dayName · intervals.icu now: $fitNow", 12f, GymColors.FAINT, top = 8)
    }

    /** Draws the one-line card for [day] when a choice was made for it (a boost still in place, or "not this week"); true when drawn. */
    private fun boostedLine(a: Activity, col: LinearLayout, day: LocalDate, onChange: () -> Unit): Boolean {
        val ans = BoostStore.answer(a, day) ?: return false
        val dayName = day.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
        if (ans == "no") {
            CardLines.add(a, col, "$dayName: not this week", listOf(CardLines.Action("Change") { BoostStore.setAnswer(a, day, null); onChange() }))
            return true
        }
        val add = ans.toIntOrNull() ?: return false
        val recId = BoostStore.recId(a, day) ?: return false
        val rec = FixLog.all(a).firstOrNull { it.id == recId }
        if (rec == null || rec.undone) return false
        val total = CardLines.totalFromResult(BoostStore.result(a, day)) ?: BoostStore.offer(a, day)?.parsed?.totalMinutes
        CardLines.add(a, col, CardLines.boostLine(dayName, add, total), listOf(CardLines.Action("Undo") { undo(a, recId, onChange) }))
        return true
    }

    private fun choiceRow(a: Activity, parent: LinearLayout, ch: LongBoostRun.Choice, onClick: () -> Unit) {
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(0xFF15171C.toInt()); cornerRadius = px(a, 12).toFloat() }
            setPadding(px(a, 14), px(a, 10), px(a, 14), px(a, 10))
            isClickable = true
            setOnClickListener {
                background = GradientDrawable().apply { setColor(0xFF243A60.toInt()); cornerRadius = px(a, 12).toFloat(); setStroke(px(a, 2), GymColors.LINK) }
                onClick()
            }
        }
        row.addView(TextView(a).apply {
            text = "+${ch.add} min"; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        row.addView(TextView(a).apply {
            text = LongBoostRun.blocksLine(ch) + "   " + LongBoost.figures(ch.load, ch.fit)
            setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        })
        parent.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(a, 8) })
    }

    private fun pick(a: Activity, o: LongBoostRun.Offer, add: Int, onChange: () -> Unit) {
        val ctx = a.applicationContext
        Toast.makeText(a, "Adding $add min…", Toast.LENGTH_SHORT).show()
        Thread {
            val r = runCatching { LongBoostRun.apply(ctx, o, add) }
            a.runOnUiThread {
                r.onSuccess { d -> Toast.makeText(a, d.title + "\n" + d.line, Toast.LENGTH_LONG).show() }
                r.onFailure { Toast.makeText(a, "Not changed: ${ErrText.shown("LongBoostRun", it)}", Toast.LENGTH_LONG).show() }
                if (!a.isFinishing) onChange()
            }
        }.start()
    }

    private fun undo(a: Activity, recId: String, onChange: () -> Unit) {
        val ctx = a.applicationContext
        Thread {
            val r = runCatching { LongBoostRun.undo(ctx, recId) }
            a.runOnUiThread {
                Toast.makeText(a, r.getOrElse { "Undo failed: ${ErrText.shown("LongBoostRun", it)}" }, Toast.LENGTH_LONG).show()
                if (!a.isFinishing) onChange()
            }
        }.start()
    }
}
