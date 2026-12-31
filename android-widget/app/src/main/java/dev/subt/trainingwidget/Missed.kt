package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

/** Which missed sub-threshold sessions and long runs ask to be moved, and where to. Pure. */
object MissedRules {
    /** A missed session keeps asking for this many days after its own day. */
    const val DAYS = 2L
    /** After this time "move to today" makes no sense any more. */
    const val LATE_MIN = 20 * 60
    const val EVENING_MIN = 60

    data class Item(val w: Workout, val date: LocalDate) { fun today(now: LocalDate) = date == now }

    fun covers(k: Swaps.Kind) = k == Swaps.Kind.WORKOUT || k == Swaps.Kind.LONG
    private fun isRun(w: Workout) = w.type.contains("Run", ignoreCase = true)
    private fun day(w: Workout) = runCatching { LocalDate.parse(w.date) }.getOrNull()
    private fun secs(w: Workout) = w.plannedSeconds.takeIf { it > 0 } ?: w.seconds

    /**
     * Sub-threshold sessions and long runs of the last [DAYS] days still not done, newest first; today's only once no good time is left
     * ([todayGone]). A run done that day that isn't linked to the plan counts when it is at least 60% as long (a short easy run doesn't
     * replace the session), and so does the same session done on a later day.
     */
    fun find(all: List<Workout>, today: LocalDate, todayGone: Boolean, kind: (Workout) -> Swaps.Kind, hidden: (Workout) -> Boolean = { false }): List<Item> {
        val done = all.filter { isRun(it) && it.status == WorkoutStatus.DONE }
        return all.filter { isRun(it) && it.status == WorkoutStatus.PLANNED && it.eventId != null && covers(kind(it)) }
            .distinctBy { it.eventId }
            .mapNotNull { w -> day(w)?.let { Item(w, it) } }
            .filter { !it.date.isBefore(today.minusDays(DAYS)) && !it.date.isAfter(today) && (it.date != today || todayGone) }
            .filter { i -> done.none { d -> if (d.date == i.w.date) d.seconds >= secs(i.w) * 0.6 else d.date > i.w.date && (d.name == i.w.name || d.doneName == i.w.name) } }
            .filterNot { hidden(it.w) }
            .sortedByDescending { it.date }
    }

    private fun hard(k: Swaps.Kind) = k == Swaps.Kind.WORKOUT || k == Swaps.Kind.TT || k == Swaps.Kind.RACE

    /**
     * The first day from [from] (three days on at most) where it can go: never next to another hard session or a race; a long run not onto
     * another long run. Null when there is none ("Other day" still lists all seven).
     */
    /** The watch may not have synced since the run could have happened: its step counts last changed before [SYNC_BY] on the run's day. */
    const val SYNC_BY = 20
    fun notSynced(lastChange: java.time.LocalDateTime?, runDay: LocalDate): Boolean = lastChange != null && lastChange.isBefore(runDay.atTime(SYNC_BY, 0))

    fun target(missed: Swaps.Kind, from: LocalDate, plan: (LocalDate) -> List<Workout>, kind: (Workout) -> Swaps.Kind): LocalDate? =
        (0L..3L).map { from.plusDays(it) }.firstOrNull { d ->
            plan(d).filter { isRun(it) || it.status == WorkoutStatus.RACE }.none { w -> w.status == WorkoutStatus.RACE || kind(w).let { hard(it) || (missed == Swaps.Kind.LONG && it == Swaps.Kind.LONG) } }
        }

    /** The run already planned on that day (the longest one not done), which then needs an answer. */
    fun clash(day: List<Workout>, moved: Long?): Workout? =
        day.filter { isRun(it) && it.status == WorkoutStatus.PLANNED && it.eventId != null && it.eventId != moved }.maxByOrNull { secs(it) }

    fun hardNext(target: LocalDate, plan: (LocalDate) -> List<Workout>, kind: (Workout) -> Swaps.Kind): Boolean =
        plan(target.plusDays(1)).any { isRun(it) && it.status != WorkoutStatus.DONE && hard(kind(it)) }

    /** The suggested answer for a run that was already on the day: a long run goes a day on, an easy one can go, a hard session stays. */
    enum class Answer { NEXT, KEEP, SKIP }
    fun answer(k: Swaps.Kind) = when { k == Swaps.Kind.LONG -> Answer.NEXT; hard(k) -> Answer.KEEP; else -> Answer.SKIP }
    fun hardOn(day: List<Workout>, kind: (Workout) -> Swaps.Kind): Workout? = day.firstOrNull { isRun(it) && it.status != WorkoutStatus.DONE && hard(kind(it)) }

    fun word(d: LocalDate, today: LocalDate) = when (d) { today -> "today"; today.plusDays(1) -> "tomorrow"; else -> Gym.dayLabel(d) }
    fun load(w: Workout) = w.plannedLoad.takeIf { it > 0 } ?: w.load
    fun meta(w: Workout) = listOfNotNull(secs(w).takeIf { it > 0 }?.let { Fmt.dur(it / 60) }, load(w).takeIf { it > 0 }?.let { "load $it" }).joinToString(" · ")
    fun minutes(w: Workout) = secs(w) / 60
}

/**
 * The card on top of Today (at home and travelling) for a missed sub-threshold session or long run: it stays until you answer, for two
 * days. Move changes only the event's date; when that day already has a run it then asks what to do with it (move it to the next
 * day, keep or skip; a long run also 60 min in the evening). Every write is on your tap, in the change log with Undo; skipping writes nothing and deletes nothing.
 */
object Missed {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- what you answered

    fun skipped(ctx: Context, id: Long) = sp(ctx).contains("swap_skip_$id")
    private fun skip(ctx: Context, w: Workout) { w.eventId?.let { sp(ctx).edit().putString("swap_skip_$it", w.date).apply() } }
    private fun unskip(ctx: Context, id: Long) { sp(ctx).edit().remove("swap_skip_$id").apply() }

    private fun hidden(ctx: Context, w: Workout): Boolean {
        val id = w.eventId ?: return true
        val p = sp(ctx)
        if (p.getString("swap_skip_$id", null) == w.date || p.getString("swap_later_$id", null) == LocalDate.now().toString()) return true
        // moved a moment ago: the plan on the phone still has the old day until it has refreshed
        if (p.getString("swap_moved_$id", null) == w.date) return true
        // fitted in on the options page: only when it was missed again on its new day
        return SwapFlow.state(ctx, id) == "applied" && SwapFlow.undoRecs(ctx).flatMap { it.moves }.none { it.id == id && it.to == w.date }
    }

    /** The question left after a move: what to do with the run already planned that day. Kept until answered, or until that day is over. */
    private class Ask(val rec: String, val movedId: Long, val movedName: String, val movedMin: Int, val movedLoad: Int, val day: LocalDate, val id: Long, val name: String, val min: Int, val load: Int,
        val kind: Swaps.Kind, val time: String, /** The question before this one, for Undo. */ val prev: String? = null)

    private fun ask(ctx: Context): Ask? = runCatching {
        val o = JSONObject(sp(ctx).getString("missed_ask", null) ?: return null)
        Ask(o.getString("rec"), o.getLong("movedId"), o.getString("movedName"), o.getInt("movedMin"), o.getInt("movedLoad"), LocalDate.parse(o.getString("day")), o.getLong("id"), o.getString("name"), o.getInt("min"), o.getInt("load"),
            Swaps.Kind.entries.firstOrNull { it.name == o.optString("kind") } ?: if (o.optBoolean("long")) Swaps.Kind.LONG else Swaps.Kind.EASY, o.optString("time").ifEmpty { "00:00:00" }, o.optString("prev").ifEmpty { null })
    }.getOrNull()?.takeIf { !it.day.isBefore(LocalDate.now()) }

    private fun setAsk(ctx: Context, a: Ask?) {
        val e = sp(ctx).edit()
        if (a == null) e.remove("missed_ask") else e.putString("missed_ask", JSONObject().put("rec", a.rec).put("movedId", a.movedId).put("movedName", a.movedName).put("movedMin", a.movedMin)
            .put("movedLoad", a.movedLoad).put("day", a.day.toString()).put("id", a.id).put("name", a.name).put("min", a.min).put("load", a.load).put("kind", a.kind.name).put("time", a.time).put("prev", a.prev ?: "").toString())
        e.apply()
    }

    // ---------------------------------------------------------------- the last days, also across Monday

    /** Last week's end, read once per half hour on Monday and Tuesday (the plan on the phone starts on Monday). */
    @Volatile private var before: Pair<LocalDate, List<Workout>>? = null
    @Volatile private var readAt = 0L

    private fun lastWeek(ctx: Context, today: LocalDate, onChange: () -> Unit): List<Workout> {
        val from = today.minusDays(MissedRules.DAYS)
        val monday = today.with(DayOfWeek.MONDAY)
        if (!from.isBefore(monday)) return emptyList()
        val creds = Prefs.credentials(ctx)
        val now = System.currentTimeMillis()
        if (creds != null && !Net.offline && (now - readAt > 30 * 60_000L || before?.first != today)) {
            readAt = now
            val app = ctx.applicationContext
            Thread {
                runCatching { IcuApi(creds).fetchRange(from, monday.minusDays(1)) }
                    .onSuccess { l -> val old = before; before = today to l; if (old?.first != today || old.second != l) android.os.Handler(android.os.Looper.getMainLooper()).post(onChange) }
                    .onFailure { DebugLog.error("missed sessions: last week", it); DebugLog.log(app, DebugLog.ERR, "missed sessions: last week couldn't be read") }
            }.start()
        }
        return before?.takeIf { it.first == today }?.second.orEmpty()
    }

    private fun todayGone(ctx: Context): Boolean {
        val now = LocalTime.now().let { it.hour * 60 + it.minute }
        val p = runCatching { RunWindows.plans(ctx, LocalDate.now(), 1, travelHours = TravelUi.focusActive(ctx)).firstOrNull() }.getOrNull()
        return if (p == null || p.noData) now >= 21 * 60 else Swaps.isMissedNow(p, now)
    }

    /** Whether this card, not the older line on the run-window card, speaks for [w]. */
    fun covers(w: Workout) = MissedRules.covers(SwapFlow.kindOf(w))

    // ---------------------------------------------------------------- the card

    fun card(a: Activity, col: LinearLayout, onChange: () -> Unit) {
        if (PreviewStore.active(a) || Prefs.credentials(a) == null) return
        val today = LocalDate.now()
        ask(a)?.let { askCard(a, col, it, today, onChange) }
        val week = RunWindows.weekRuns(a)
        val items = MissedRules.find(week + lastWeek(a, today, onChange), today, todayGone(a), { SwapFlow.kindOf(it) }) { hidden(a, it) }
        val last = runCatching { StepsStore.lastChange(a) }.getOrNull()
        for (i in items.take(2)) {
            val id = i.w.eventId
            // no run, and no new step count since before the run could have been: ask first, the run may only be waiting on the watch
            if (id != null && MissedRules.notSynced(last, i.date) && !StepsStore.sure(a, id)) syncCard(a, col, i, last!!, today, onChange)
            else one(a, col, i, week, today, onChange)
        }
    }

    private fun syncCard(a: Activity, col: LinearLayout, i: MissedRules.Item, last: java.time.LocalDateTime, today: LocalDate, onChange: () -> Unit) {
        val (ui, c) = box(a, col)
        val day = if (last.toLocalDate() == today) "" else Gym.dayLabel(last.toLocalDate()) + " "
        ui.text(c, "WATCH NOT SYNCED?", 11.5f, GymColors.WARN, bold = true).letterSpacing = 0.08f
        ui.text(c, i.w.name, 18f, GymColors.TEXT, bold = true, top = 2)
        ui.text(c, "No run for ${MissedRules.word(i.date, today)} yet, and your steps last changed $day${last.toLocalTime().let { "%02d:%02d".format(it.hour, it.minute) }}.", 14f, GymColors.TEXT, top = 4)
        ui.text(c, "If you ran, sync in Garmin Connect first.", 13f, GymColors.DIM, top = 4)
        buttons(ui, c, listOf(
            Btn("I synced, refresh", true) { TodayRefresh.start(a.applicationContext, pulled = true); onChange() },
            Btn("I missed the run", false) { i.w.eventId?.let { StepsStore.setSure(a, it) }; onChange() },
        ))
    }

    private fun box(a: Activity, col: LinearLayout): Pair<GymUi, LinearLayout> {
        val ui = GymUi(a)
        val c = ui.card(col)
        c.background = GradientDrawable().apply { cornerRadius = ui.dp(14).toFloat(); setColor(0xFF27231A.toInt()); setStroke(ui.dp(1), 0xFFB98F2C.toInt()) }
        return ui to c
    }

    private fun one(a: Activity, col: LinearLayout, i: MissedRules.Item, week: List<Workout>, today: LocalDate, onChange: () -> Unit) {
        val (ui, c) = box(a, col)
        val w = i.w
        val tonight = i.today(today)
        val nowMin = LocalTime.now().let { it.hour * 60 + it.minute }
        val from = if (tonight || nowMin >= MissedRules.LATE_MIN) today.plusDays(1) else today
        val plan = { d: LocalDate -> week.filter { it.date == d.toString() && it.eventId != w.eventId } }
        val kind = { x: Workout -> SwapFlow.kindOf(x) }
        val to = MissedRules.target(kind(w), from, plan, kind)
        ui.text(c, if (tonight) "NOT DONE YET · TODAY" else "MISSED · ${Gym.dayLabel(i.date).uppercase()}", 11.5f, GymColors.WARN, bold = true).letterSpacing = 0.08f
        ui.text(c, w.name, 18f, GymColors.TEXT, bold = true, top = 2)
        ui.text(c, listOfNotNull("No good time left today".takeIf { tonight }, MissedRules.meta(w).ifEmpty { null }).joinToString(" · "), 13f, GymColors.DIM, top = 1)
        if (to != null && MissedRules.hardNext(to, plan, kind)) ui.text(c, "⚠ There is a hard session the day after ${MissedRules.word(to, today)}", 13f, GymColors.WARN, top = 4)
        val b = ArrayList<Btn>()
        if (to != null) b += Btn("Move to ${MissedRules.word(to, today)}", true) { move(a, w, i.date, to, MissedRules.clash(plan(to), w.eventId), onChange) }
        b += Btn("Other day", to == null) { MoveDay.open(a, w, start = today.minusDays(if (tonight || nowMin >= MissedRules.LATE_MIN) 0 else 1), onMoved = { moved(a, w) }, onChange = onChange) }
        b += if (tonight) Btn("Later", false) { w.eventId?.let { sp(a).edit().putString("swap_later_$it", today.toString()).apply() }; onChange() }
            else Btn("Skip it", false) { skip(a, w); onChange(); skippedNote(a, w.eventId ?: return@Btn, w.name, onChange) }
        buttons(ui, c, b)
        if (!i.date.isBefore(today.minusDays(1))) ui.text(c, "More ways to fit it in ›", 13f, GymColors.LINK, top = 10).setOnClickListener {
            SwapActivity.open(a, i.date, w.eventId, if (tonight) Swaps.Trigger.MISSED_LATE else Swaps.Trigger.MISSED_YESTERDAY)
        }
        if (tonight) ui.text(c, "Later: asks again tomorrow morning.", 12.5f, GymColors.DIM, top = 6)
    }

    private fun askCard(a: Activity, col: LinearLayout, q: Ask, today: LocalDate, onChange: () -> Unit) {
        val (ui, c) = box(a, col)
        val day = MissedRules.word(q.day, today)
        val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        c.addView(head)
        ui.text(head, (if (q.prev != null) "${q.movedName.uppercase()} " else "") + "MOVED TO ${day.uppercase()} ✓", 11.5f, GymColors.GOOD, bold = true).apply { letterSpacing = 0.08f; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        ui.text(head, "Undo", 14f, GymColors.LINK).apply { setPadding(ui.dp(16), ui.dp(4), 0, ui.dp(4)); setOnClickListener { undoMove(a, q, onChange) } }
        ui.text(c, "And the ${q.name}?", 18f, GymColors.TEXT, bold = true, top = 2)
        ui.text(c, "Both ${day}: " + listOfNotNull((q.movedLoad + q.load).takeIf { q.movedLoad > 0 && q.load > 0 }?.let { "load $it" }, "about ${Fmt.dur(q.movedMin + q.min)}").joinToString(", "), 13f, GymColors.DIM, top = 1)
        val week = RunWindows.weekRuns(a)
        val next = q.day.plusDays(1)
        val plan = { d: LocalDate -> week.filter { it.date == d.toString() && it.eventId != q.id && it.eventId != q.movedId } }
        val kind = { x: Workout -> SwapFlow.kindOf(x) }
        val main = MissedRules.answer(q.kind)
        val b = ArrayList<Btn>()
        // a race day takes nothing extra
        if (plan(next).none { it.status == WorkoutStatus.RACE }) b += Btn("Move to ${MissedRules.word(next, today)}", main == MissedRules.Answer.NEXT) { moveOn(a, q, next, MissedRules.clash(plan(next), q.id), onChange) }
        // no doubles on a trip, and one a week: no evening run then
        val evening = q.kind == Swaps.Kind.LONG && Doubles.blocked(a, q.day, except = q.day) == null
        if (evening) b += Btn(if (q.day == today) "${MissedRules.EVENING_MIN}m this evening" else "${MissedRules.EVENING_MIN}m evening", false) { evening(a, q, onChange) }
        b += Btn(if (q.day == today) "Keep it today" else "Keep it", main == MissedRules.Answer.KEEP) { setAsk(a, null); onChange() }
        b += Btn("Skip it", main == MissedRules.Answer.SKIP) { sp(a).edit().putString("swap_skip_${q.id}", q.day.toString()).apply(); setAsk(a, null); onChange(); skippedNote(a, q.id, q.name, onChange) }
        // the suggested answer first, two in a row
        b.sortedByDescending { it.primary }.chunked(2).forEach { buttons(ui, c, it, pad = it.size == 1) }
        MissedRules.hardOn(plan(next), kind)?.let { ui.text(c, "⚠ ${it.name} is ${MissedRules.word(next, today)} too", 13f, GymColors.WARN, top = 8) }
        if (MissedRules.hardNext(next, plan, kind)) ui.text(c, "⚠ There is a hard session the day after ${MissedRules.word(next, today)}", 13f, GymColors.WARN, top = 8)
        ui.text(c, (if (evening) "${MissedRules.EVENING_MIN}m evening: this run becomes ${MissedRules.EVENING_MIN} min easy at 18:00. " else "") + "Skip it: it stays in your calendar, not done.", 12.5f, GymColors.DIM, top = 8)
    }

    private class Btn(val t: String, val primary: Boolean, val run: () -> Unit)

    private fun buttons(ui: GymUi, c: LinearLayout, bs: List<Btn>, pad: Boolean = false) {
        val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL }
        bs.forEachIndexed { n, b ->
            r.addView(TextView(ui.a).apply {
                text = b.t; textSize = 14f; gravity = Gravity.CENTER; maxLines = 2; minHeight = ui.dp(46)
                setTextColor(if (b.primary) 0xFF0B0E13.toInt() else GymColors.TEXT)
                if (b.primary) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                background = GradientDrawable().apply { cornerRadius = ui.dp(11).toFloat(); setColor(if (b.primary) GymColors.LINK else 0xFF343947.toInt()) }
                setPadding(ui.dp(6), ui.dp(8), ui.dp(6), ui.dp(8))
                setOnClickListener { v -> v.isEnabled = false; v.postDelayed({ v.isEnabled = true }, 3000); b.run() }
            }, LinearLayout.LayoutParams(0, if (pad) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT, if (b.primary && bs.size > 2) 1.4f else 1f).apply { if (n > 0) leftMargin = ui.dp(8) })
        }
        if (pad) r.addView(android.view.View(ui.a), LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = ui.dp(8) })
        c.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(if (pad) 8 else 11) })
    }

    // ---------------------------------------------------------------- the answers

    private fun skippedNote(a: Activity, id: Long, name: String, onChange: () -> Unit) {
        if (!SessionFlow.gone(a)) AlertDialog.Builder(a).setMessage("$name stays in your calendar as not done. Nothing was deleted or changed in intervals.icu.")
            .setPositiveButton("OK", null).setNeutralButton("Undo") { _, _ -> unskip(a, id); onChange() }.show()
    }

    /** The card for [w] stays away while the phone's plan still shows its old day. */
    private fun moved(ctx: Context, w: Workout) { w.eventId?.let { sp(ctx).edit().putString("swap_moved_$it", w.date).apply() } }

    private fun move(a: Activity, w: Workout, from: LocalDate, to: LocalDate, clash: Workout?, onChange: () -> Unit) {
        val id = w.eventId ?: return
        val creds = Prefs.credentials(a) ?: return
        val app = a.applicationContext
        Thread {
            try {
                PreviewAsk.check(app)
                val time = timeOf(w)
                val rec = IcuWriteLock.hold {
                    FixWrite.event(app, GymIcu(creds), id, w.date, FixLog.Why.MOVED, "${w.name} → ${Gym.dayLabel(to)}", JSONObject().put("start_date_local", "${to}T$time"))
                }
                moved(app, w)
                DebugLog.decision(app, "missed card: event $id moved $from -> $to")
                val c = clash?.eventId
                if (c != null) {
                    setAsk(app, Ask(rec.id, id, w.name, MissedRules.minutes(w), MissedRules.load(w), to, c, clash.name, MissedRules.minutes(clash), MissedRules.load(clash), SwapFlow.kindOf(clash), timeOf(clash)))
                    a.runOnUiThread { Refresh.now(app, replace = true); if (!SessionFlow.gone(a)) onChange() }
                } else SessionFlow.done(a, "Moved ${w.name} to ${MissedRules.word(to, LocalDate.now())} in intervals.icu.", { putBack(app, rec, id); "Put back on ${Gym.dayLabel(from)}" }, onChange)
            } catch (e: Exception) { SessionFlow.fail(a, e) }
        }.start()
    }

    private fun timeOf(w: Workout) = w.startLocal?.takeIf { it.length > 11 && it[10] == 'T' }?.substring(11) ?: "00:00:00"

    /** The run that was already there goes on to [to]; when that day has a run as well, the same question follows for it. */
    private fun moveOn(a: Activity, q: Ask, to: LocalDate, clash: Workout?, onChange: () -> Unit) {
        val creds = Prefs.credentials(a) ?: return
        val app = a.applicationContext
        Thread {
            try {
                PreviewAsk.check(app)
                val rec = IcuWriteLock.hold {
                    FixWrite.event(app, GymIcu(creds), q.id, q.day.toString(), FixLog.Why.MOVED, "${q.name} → ${Gym.dayLabel(to)}", JSONObject().put("start_date_local", "${to}T${q.time}"))
                }
                val before = sp(app).getString("missed_ask", null)
                sp(app).edit().putString("swap_moved_${q.id}", q.day.toString()).apply()
                DebugLog.decision(app, "missed card: event ${q.id} moved ${q.day} -> $to")
                val c = clash?.eventId
                if (c != null) {
                    setAsk(app, Ask(rec.id, q.id, q.name, q.min, q.load, to, c, clash.name, MissedRules.minutes(clash), MissedRules.load(clash), SwapFlow.kindOf(clash), timeOf(clash), before))
                    a.runOnUiThread { Refresh.now(app, replace = true); if (!SessionFlow.gone(a)) onChange() }
                } else {
                    setAsk(app, null)
                    SessionFlow.done(a, "Moved ${q.name} to ${MissedRules.word(to, LocalDate.now())} in intervals.icu.", { putBack(app, rec, q.id); "Put back on ${Gym.dayLabel(q.day)}" }, onChange)
                }
            } catch (e: Exception) { SessionFlow.fail(a, e) }
        }.start()
    }

    private fun putBack(ctx: Context, rec: FixLog.Rec, id: Long) {
        FixLog.undo(ctx, rec)
        sp(ctx).edit().remove("swap_moved_$id").apply()
    }

    private fun undoMove(a: Activity, q: Ask, onChange: () -> Unit) {
        val app = a.applicationContext
        Thread {
            try {
                val rec = FixLog.all(app).lastOrNull { it.id == q.rec && !it.undone }
                if (rec != null) IcuWriteLock.hold { putBack(app, rec, q.movedId) }
                sp(app).edit().apply { if (q.prev != null) putString("missed_ask", q.prev) else remove("missed_ask") }.apply()   // the question before this one comes back
                a.runOnUiThread { Refresh.now(app, replace = true); if (!SessionFlow.gone(a)) { android.widget.Toast.makeText(a, "Put back", android.widget.Toast.LENGTH_SHORT).show(); onChange() } }
            } catch (e: Exception) { SessionFlow.fail(a, e) }
        }.start()
    }

    /** The long run becomes a 60-minute easy run at 18:00; the old name, text, length and time are in the change log first. */
    private fun evening(a: Activity, q: Ask, onChange: () -> Unit) {
        val creds = Prefs.credentials(a) ?: return
        val app = a.applicationContext
        Thread {
            try {
                PreviewAsk.check(app)
                val rec = IcuWriteLock.hold {
                    Doubles.check(app, IcuApi(creds), q.day, except = q.day)
                    val pct = SwapFlow.weekEasyPct(app, IcuApi(creds))
                    val m = MissedRules.EVENING_MIN
                    FixWrite.event(app, GymIcu(creds), q.id, q.day.toString(), FixLog.Why.PLAN_CHANGE, "${q.name} → ${m}m Easy (double)", JSONObject()
                        .put("name", "${m}m Easy (double)").put("moving_time", m * 60).put("start_date_local", "${q.day}T${Swaps.hhmm(SessionRules.DOUBLE_START_MIN)}:00")
                        .put("description", SwapFlow.easyDocText(app, m, pct, "Changed by Training Today (${q.name}, after ${q.movedName} moved to this day)")), byYou = true)
                }
                setAsk(app, null)
                DebugLog.decision(app, "missed card: event ${q.id} on ${q.day} is now ${MissedRules.EVENING_MIN} min easy in the evening")
                SessionFlow.done(a, "${q.name} is now ${MissedRules.EVENING_MIN} min easy at 18:00 ${MissedRules.word(q.day, LocalDate.now())}.", { FixLog.undo(app, rec); "Undone: ${q.name} is back as it was" }, onChange)
            } catch (e: Exception) { SessionFlow.fail(a, e) }
        }.start()
    }
}
