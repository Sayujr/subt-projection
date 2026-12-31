package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.widget.LinearLayout
import java.time.LocalDate
import kotlin.math.roundToInt

/** The Fitness page's faster-session card: the three signs with their own numbers, and the swap once all of them say yes. Reads what the phone has. */
object XFactorCard {
    const val SCENARIO = "xfactor"
    const val MODE_BUILD = "xbuild"
    const val MODE_REVIEW = "xreview"

    fun stale(d: Planner.Data?, today: LocalDate = LocalDate.now()) = d == null || d.today != today

    fun aims(races: List<Race>): List<XFactor.Aim> = races.filter { it.type.isBlank() || it.type.contains("Run", true) }
        .mapNotNull { r -> runCatching { XFactor.Aim(LocalDate.parse(r.date), r.name, r.category.removePrefix("RACE_")) }.getOrNull() }

    fun state(s: Snapshot, today: LocalDate = LocalDate.now()): XFactor.State {
        val form = HashMap<LocalDate, Double>()
        for (d in s.proj + s.days) runCatching { form[LocalDate.parse(d.date)] = d.form }
        val runs = s.runs.mapNotNull { r -> runCatching { XFactor.Run(LocalDate.parse(r.date), r.name, r.powerHr, r.rpe) }.getOrNull() }
        return XFactor.state(runs, form, aims(s.races), today, FormCalc.unit)
    }

    fun scenario(d: Planner.Data) = Planner.Scenario(SCENARIO, "Faster session", setOf(Planner.Tool.XFACTOR), weeks = 12, xWork = listOfNotNull(XFactor.usual(d.lib)),
        xStart = if (XFactor.aim(XFactor.aims(d), d.today) != null) XFactor.START_RACE else XFactor.START_SIGNS)

    /** The next swap, and what it costs in Fitness on [on] (the race's morning, or the plan's last day). */
    class Next(val swap: Planner.Change.Swap, val cost: Double, val raceDay: Boolean)

    fun next(d: Planner.Data, aim: XFactor.Aim?): Next? {
        val ch = Planner.changes(d, scenario(d)).filterIsInstance<Planner.Change.Swap>().minByOrNull { it.date } ?: return null
        val base = Planner.project(d) ?: return null; val with = Planner.project(d, listOf(ch)) ?: return null
        val eve = aim?.date?.minusDays(1)?.takeIf { base.ctlOn(it) != null }
        val on = eve ?: base.dates.last()
        return Next(ch, (with.ctlOn(on) ?: return null) - (base.ctlOn(on) ?: return null), eve != null)
    }

    private fun load(l: Double) = l.roundToInt()

    fun words(n: Next): String = "${n.swap.ev.name} (load ${load(n.swap.ev.load)}) → ${n.swap.to.name} (load ${if (n.swap.estimate) "about " else ""}${load(n.swap.ev.load + n.swap.loadDelta)})\n" +
        "Fitness ${if (n.raceDay) "on race day" else "at the end of your plan"}: ${Planner.signed1(n.cost)}. Same day" +
        (n.swap.minutesDelta.let { if (it == 0) "." else ", ${Math.abs(it)} min ${if (it < 0) "shorter" else "longer"}." })

    fun add(a: Activity, col: LinearLayout, s: Snapshot, today: LocalDate = LocalDate.now()) {
        val ui = GymUi(a)
        val st = runCatching { state(s, today) }.getOrNull() ?: return
        val d = PlannerStore.data(a)?.takeIf { !stale(it, today) }
        val c = ui.card(col)
        ui.label(c, "Faster session (X-factor)", "Hills or short fast reps, in place of one SubT. SubT builds the engine; this sharpens it before a race. The card waits for three signs: " +
            "SubT controlled in ${XFactor.WEEKS_NEEDED} of the last ${XFactor.WEEKS_SEEN} weeks (intervals.icu's power to heart rate within 3% of your last six weeks, and your own rating 6 or lower), " +
            "Form level week on week and in the plan ahead, and an A or B race. It suggests; nothing changes until you confirm.")
        ui.text(c, if (st.good) "Good time to add one" else "Not yet", 19f, if (st.good) GymColors.GOOD else GymColors.TEXT, bold = true, top = 4)
        ui.text(c, XFactor.line(st), 13.5f, GymColors.DIM, top = 2)
        for (g in st.signs) {
            ui.text(c, (if (g.ok) "✓  " else "✕  ") + g.title, 14.5f, if (g.ok) GymColors.GOOD else GymColors.TEXT, bold = true, top = 10)
            ui.text(c, g.text, 13f, GymColors.DIM, top = 1)
            g.note?.let { ui.text(c, it, 13f, GymColors.WARN, top = 2) }
        }
        d?.events?.filter { !it.paired && it.isRun && !it.date.isBefore(today) && it.date.isBefore(today.plusDays(31)) && (it.race || XFactor.isFast(it.name)) }?.minByOrNull { it.date }
            ?.let { ui.text(c, "Already planned: ${it.name}, ${Swaps.dayLabel(it.date)}. That counts as a fast day.", 13f, GymColors.DIM, top = 10) }
        if (!st.race.ok) ui.text(c, "Add a race ›", 14f, GymColors.LINK, top = 10).setOnClickListener { RacesActivity.open(a, add = true) }
        if (st.good) {
            val n = d?.let { x -> runCatching { next(x, st.aim) }.getOrNull() }
            if (n != null) {
                ui.text(c, "Suggested swap, ${Swaps.dayLabel(n.swap.date)}", 14.5f, GymColors.TEXT, bold = true, top = 12)
                ui.text(c, words(n), 13f, GymColors.DIM, top = 1)
            }
            ui.button(c, "Review swap ›", primary = true) { PlannerActivity.open(a, MODE_REVIEW) }
            ui.button(c, "Pick a different session ›") { PlannerActivity.open(a, MODE_BUILD) }
            ui.text(c, "Written to intervals.icu only after you confirm. Undo for ${UndoWindow.DAYS} days.", 12.5f, GymColors.DIM, top = 6)
        } else ui.text(c, "See what it would do in Plan ahead ›", 14f, GymColors.LINK, top = 10).setOnClickListener { PlannerActivity.open(a, MODE_BUILD) }
    }
}

/** One notice, the first time all three signs say yes for a race. Never while you travel, and never again for that race. */
object XFactorNotify {
    const val ID = 196
    const val TAB = "XFACTOR"

    fun text(st: XFactor.State, n: XFactorCard.Next?, today: LocalDate): String =
        "SubT steady, Form level, ${st.aim!!.name.take(30)} in ${java.time.temporal.ChronoUnit.DAYS.between(today, st.aim.date) / 7} weeks. " +
            if (n != null) "Swap ${n.swap.ev.name} on ${Swaps.dayLabel(n.swap.date)}? Fitness ${if (n.raceDay) "on race day " else ""}${Planner.signed1(n.cost)}." else "Swap one Thursday SubT every second week?"

    fun check(ctx: Context, today: LocalDate = LocalDate.now()) {
        val s = Prefs.snapshot(ctx) ?: return
        val st = XFactorCard.state(s, today)
        val aim = st.aim ?: return
        if (!st.good || TravelStore.isTravelling(ctx, today)) return
        if (!PlannerStore.tellX(ctx, "${aim.date} ${aim.name}")) return
        val n = PlannerStore.data(ctx)?.takeIf { !XFactorCard.stale(it, today) }?.let { runCatching { XFactorCard.next(it, aim) }.getOrNull() }
        Notifier.post(ctx, NotifyChannels.LOAD, ID, "X-factor: good time from this week", text(st, n, today), TAB)
        DebugLog.decision(ctx, "x-factor: all three signs, notice sent")
    }
}
