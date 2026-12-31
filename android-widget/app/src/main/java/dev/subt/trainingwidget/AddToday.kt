package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime

/**
 * "+ Add gym today" (Gym card) and "+ Add a workout" (Today's targets) on a day with nothing planned. Each tap only opens a choice and
 * a confirm dialog showing what will be written; intervals.icu changes after the confirm, under [IcuWriteLock]. A gym session is written
 * through [GymFlow.apply] (gym undo stack, Plan tab log) and an easy run like [SessionFlow]'s "Add a double" ([FixLog]); both offer
 * Undo right after. Nothing else on the calendar is read for writing, changed or deleted. The rules are in [SessionRules].
 */
object AddToday {
    private fun gone(a: Activity) = SessionFlow.gone(a)

    /** Today's targets: an easy run of 30 / 45 / 60 min, or gym. */
    fun addWorkout(a: Activity, onChange: () -> Unit) {
        val today = LocalDate.now()
        val runOpts = SessionRules.ADD_RUN_MINUTES.map { LoadImpactUi.item(a, "Easy run, ${Fmt.dur(it)}", LoadImpact.add(today, LoadImpact.easyRunLoad(LoadImpactUi.snapshot(a), it), "Run", true)) }
        val bikeOpts = SessionRules.ADD_BIKE_MINUTES.map { LoadImpactUi.item(a, "Indoor bike, ${Fmt.dur(it)} (${SessionRules.bikeReps(it).let { (l, n) -> "$l'x$n" }})", LoadImpact.add(today, LoadImpact.rideLoad(it), "Ride", true)) }
        val opts: List<CharSequence> = runOpts + bikeOpts + ("Gym" as CharSequence)
        AlertDialog.Builder(a).setTitle("Add a workout").setItems(opts.toTypedArray()) { _, i ->
            val nr = SessionRules.ADD_RUN_MINUTES.size
            when {
                i < nr -> addRun(a, SessionRules.ADD_RUN_MINUTES[i], onChange)
                i < nr + SessionRules.ADD_BIKE_MINUTES.size -> addBike(a, SessionRules.ADD_BIKE_MINUTES[i - nr], onChange)
                else -> addGym(a, onChange)
            }
        }.setNegativeButton("Cancel", null).show()
    }

    // ---------------------------------------------------------------- gym

    /** Isometric or Compound for today; asks first with the session's own workout text. */
    fun addGym(a: Activity, onChange: () -> Unit) {
        val kinds = SessionRules.addGymKinds()
        val names = kinds.map { if (it == Gym.Kind.COMPOUND) "Compound" else "Isometric" }
        val app = a.applicationContext
        Thread {
            // planned load of each kind as the plan would write it (the median gym load, double for compound); no impact line when the plan can't be read
            val impacts: List<String?> = try {
                val b = GymPlan.build(app)
                val med = Gym.medianLoad(b.items.filter { GymPlan.isGym(it) && it.plannedLoad > 0 }.map { it.plannedLoad }).takeIf { it > 0 } ?: 30
                val lw = GymStore.lightWeek(app)
                val light = lw != null && !b.today.isBefore(lw.first) && !b.today.isAfter(lw.second)
                kinds.map { k ->
                    val l = Gym.loadFor(Gym.Session(b.today, k).copy(light = light), med)
                    LoadImpactUi.line(app, LoadImpact.add(b.today, l.toDouble(), "WeightTraining"))
                }
            } catch (e: Exception) { kinds.map { null } }
            a.runOnUiThread {
                if (gone(a)) return@runOnUiThread
                val items: List<CharSequence> = names.mapIndexed { i, n -> LoadImpactUi.item(n, impacts[i]) }
                AlertDialog.Builder(a).setTitle("Add gym today").setItems(items.toTypedArray()) { _, i -> prepareGym(a, kinds[i], onChange) }
                    .setNegativeButton("Cancel", null).show()
            }
        }.start()
    }

    private fun prepareGym(a: Activity, kind: Gym.Kind, onChange: () -> Unit) {
        val app = a.applicationContext
        Thread {
            try {
                val b = GymPlan.build(app)
                val date = b.today
                if (b.gymItems(date).isNotEmpty() || b.logged.contains(date)) throw IllegalStateException("Today already has a gym session on the calendar or logged")
                val avoid = GymStore.avoid(app, date)
                val lw = GymStore.lightWeek(app)
                val light = lw != null && !date.isBefore(lw.first) && !date.isAfter(lw.second)
                fun shaped(s0: Gym.Session): Gym.Session {
                    var r = s0.copy(light = light)
                    for (p in avoid) r = Gym.afterFeel(r, p)
                    return r
                }
                val s: Gym.Session = if (kind == Gym.Kind.COMPOUND) {
                    val nextPlanned = b.sessions.values.filter { it.kind == Gym.Kind.COMPOUND && it.date.isAfter(date) }.minByOrNull { it.date }?.lift
                    val picked = SessionFlow.pickLift(b, date, light, avoid)
                    val lift = SessionRules.defaultAddLift(nextPlanned, picked?.lift)
                    val first = lift?.let { shaped(Gym.compoundSession(date, it, b.byDate)) }
                    if (first != null && first.kind == Gym.Kind.COMPOUND) first
                    else picked ?: throw IllegalStateException("Your note about something hurting rules out every compound lift today")
                } else shaped(Gym.Session(date, Gym.Kind.ISO))
                val ch = GymFlow.createFor(b, s)
                val warns = if (s.kind == Gym.Kind.COMPOUND) SessionRules.addGymWarnings(date, b.byDate) else emptyList()
                val target = if (s.kind == Gym.Kind.COMPOUND) "Compound · ${s.lift!!.label}" else "Isometric"
                val msg = "Adds “${ch.name}” today at ${GymPlan.hhmm(ch.startMin)} (25 min, planned load ${ch.load}) to your intervals.icu calendar.\n\n" +
                    (if (warns.isEmpty()) "" else warns.joinToString("\n") { "⚠ $it" } + "\nIt is allowed; the warning is only a reminder.\n\n") +
                    "What the session contains:\n${ch.desc}\n\nNothing else is changed. Undo takes it off again."
                val impact = LoadImpactUi.line(app, LoadImpact.add(date, ch.load.toDouble(), "WeightTraining"))
                a.runOnUiThread {
                    if (gone(a)) return@runOnUiThread
                    AlertDialog.Builder(a).setTitle("Add $target today?").setMessage(LoadImpactUi.message(msg, impact)).setNegativeButton("Cancel", null)
                        .setPositiveButton("Add") { _, _ -> applyGym(a, "Add gym ${Gym.dayLabel(date)}: ${target.lowercase()}", ch, onChange) }.show()
                }
            } catch (e: Exception) { SessionFlow.fail(a, e) }
        }.start()
    }

    private fun applyGym(a: Activity, label: String, ch: GymFlow.Change.Create, onChange: () -> Unit) {
        val app = a.applicationContext
        Thread {
            try {
                PreviewAsk.check(app)
                val res = IcuWriteLock.hold { GymFlow.apply(app, label, listOf(ch)) }
                runCatching { GymSync.refreshAsync(app) { a.runOnUiThread { if (!gone(a)) onChange() } } }
                DebugLog.decision(app, "add gym today: '${ch.name}' on ${ch.date}")
                SessionFlow.done(a, "$res\n“${ch.name}”, planned load ${ch.load}.", {
                    if (GymFlow.lastUndo(app)?.label != label) throw IllegalStateException("A newer gym change is on top; undo it from the Plan tab first")
                    GymFlow.undo(app).also { runCatching { GymSync.refreshAsync(app) } }
                }, onChange)
            } catch (e: Exception) { SessionFlow.fail(a, e) }
        }.start()
    }

    // ---------------------------------------------------------------- easy run

    /** An easy run of [minutes] as today's only run (the same event the "Add a double" action writes, without the double wording). */
    fun addRun(a: Activity, minutes: Int, onChange: () -> Unit) {
        val app = a.applicationContext
        Thread {
            try {
                val creds = Prefs.credentials(app) ?: throw IllegalStateException("Connect intervals.icu first")
                val api = IcuApi(creds)
                val date = LocalDate.now()
                val now = LocalTime.now()
                val start = SessionRules.addRunStartMin(now.hour * 60 + now.minute)
                val pct = SwapFlow.weekEasyPct(app, api)
                val text = SwapFlow.easyDocText(app, minutes, pct, "Added by Training Today (easy run for today, added by you)")
                val impact = LoadImpactUi.line(app, LoadImpact.add(date, LoadImpact.easyRunLoad(LoadImpactUi.snapshot(app), minutes), "Run", true))
                a.runOnUiThread {
                    if (gone(a)) return@runOnUiThread
                    AlertDialog.Builder(a).setTitle("Add an easy run?")
                        .setMessage(LoadImpactUi.message("An easy run, ${Fmt.dur(minutes)}, at ${Swaps.hhmm(start)} today (${Gym.dayLabel(date)}).\n\n" +
                            "Power: $pct, the same easy range as this week's easy run.\n\nNothing else is changed. Undo takes it off again.", impact))
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Add") { _, _ -> createRun(a, date, start, minutes, text, onChange) }.show()
                }
            } catch (e: Exception) { SessionFlow.fail(a, e) }
        }.start()
    }

    private fun createRun(a: Activity, date: LocalDate, start: Int, minutes: Int, text: String, onChange: () -> Unit) {
        val app = a.applicationContext
        Thread {
            try {
                val api = IcuApi(Prefs.credentials(app) ?: throw IllegalStateException("Connect intervals.icu first"))
                PreviewAsk.check(app)
                val name = "Easy run"
                val rec = IcuWriteLock.hold {
                    // the calendar is read again: a run may have been added since the card was drawn
                    val runs = api.fetchBuildEvents(date, date).filter { it.optString("type").contains("Run", ignoreCase = true) && it.optString("start_date_local").startsWith(date.toString()) }
                    if (runs.isNotEmpty()) throw IllegalStateException("Today already has a run on the calendar")
                    val id = api.createRunEvent(date.toString(), start, name, minutes, text)
                    val r = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date.toString(), FixLog.Why.PLAN_CHANGE, FixLog.Kind.EVENT_CREATED, id.toString(),
                        "Added on ${Gym.dayLabel(date)}: $name", null, JSONObject().put("name", name))
                    FixLog.add(app, r)
                    r
                }
                DebugLog.decision(app, "add workout today: easy run ${rec.target} on $date ($minutes min)")
                SessionFlow.done(a, "Added “$name”: ${Fmt.dur(minutes)} at ${Swaps.hhmm(start)} today (${Gym.dayLabel(date)}).", {
                    FixLog.undo(app, rec)
                    "Undone: the run is off the calendar"
                }, onChange)
            } catch (e: Exception) { SessionFlow.fail(a, e) }
        }.start()
    }

    // ---------------------------------------------------------------- indoor bike

    /** An indoor ride of [minutes] today (the event the app writes for an indoor ride, flagged indoor). */
    fun addBike(a: Activity, minutes: Int, onChange: () -> Unit) {
        val date = LocalDate.now()
        val now = LocalTime.now()
        val start = SessionRules.addRunStartMin(now.hour * 60 + now.minute)
        AlertDialog.Builder(a).setTitle("Add an indoor ride?")
            .setMessage(LoadImpactUi.message("${SessionRules.bikeName(minutes)}, indoor, at ${Swaps.hhmm(start)} today (${Gym.dayLabel(date)}).\n\n" +
                "Target: 38–65% HR (74–125 bpm), as your Easy Bike templates.\n\nNothing else is changed. Undo takes it off again.",
                LoadImpactUi.line(a, LoadImpact.add(date, LoadImpact.rideLoad(minutes), "Ride", true))))
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Add") { _, _ -> createBike(a, date, start, minutes, onChange) }.show()
    }

    private fun createBike(a: Activity, date: LocalDate, start: Int, minutes: Int, onChange: () -> Unit) {
        val app = a.applicationContext
        Thread {
            try {
                val api = IcuApi(Prefs.credentials(app) ?: throw IllegalStateException("Connect intervals.icu first"))
                PreviewAsk.check(app)
                val name = SessionRules.bikeName(minutes)
                val text = SessionRules.bikeDoc(minutes, "Added by Training Today (indoor ride for today, added by you)")
                val rec = IcuWriteLock.hold {
                    val rides = api.fetchBuildEvents(date, date).filter { it.optString("type").contains("Ride", ignoreCase = true) && it.optString("start_date_local").startsWith(date.toString()) }
                    if (rides.isNotEmpty()) throw IllegalStateException("Today already has a ride on the calendar")
                    val id = api.createRideEvent(date.toString(), start, name, minutes, text, "Ride", true)
                    val r = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date.toString(), FixLog.Why.PLAN_CHANGE, FixLog.Kind.EVENT_CREATED, id.toString(),
                        "Added on ${Gym.dayLabel(date)}: $name", null, JSONObject().put("name", name))
                    FixLog.add(app, r)
                    r
                }
                DebugLog.decision(app, "add workout today: indoor ride ${rec.target} on $date ($minutes min)")
                SessionFlow.done(a, "Added “$name”: ${Fmt.dur(minutes)} at ${Swaps.hhmm(start)} today (${Gym.dayLabel(date)}).", {
                    FixLog.undo(app, rec)
                    "Undone: the ride is off the calendar"
                }, onChange)
            } catch (e: Exception) { SessionFlow.fail(a, e) }
        }.start()
    }
}
