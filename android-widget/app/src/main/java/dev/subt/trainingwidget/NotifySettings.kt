package dev.subt.trainingwidget

import android.content.Context
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/**
 * Notification categories, each with its own switch and (where it has one) its own time.
 * Recovery-type notifications pause from 2 days before a race through race day.
 */
object NotifySettings {
    /**
     * [defaultTime] in minutes after midnight; null = an alert that goes out when it happens (from the "not before" time).
     * [group] is the Settings section (one of [GROUPS]); [example] is what the ⓘ shows.
     */
    data class Cat(
        val key: String, val label: String, val help: String, val defaultOn: Boolean, val defaultTime: Int?, val recovery: Boolean = false,
        val group: String = "other", val example: String = "",
    )

    const val G_RW = "rw"
    const val G_LOAD = "load"
    const val G_GYM = "gym"
    const val G_MOT = "mot"
    const val G_BAT = "bat"
    const val G_OTHER = "other"
    /** Settings sections in order, each with a master switch. */
    val GROUPS = listOf(G_RW to "Run windows", G_LOAD to "Running load", G_GYM to "Gym", G_MOT to "Motivation", G_BAT to "Batteries", G_OTHER to "Other")

    val CATS = listOf(
        // ---- Run windows (keys kept from earlier versions so saved choices carry over)
        Cat("rw_tomorrow", "Tomorrow's run windows", "When you can run tomorrow (and the best part for workouts), the evening before", true, 20 * 60, group = G_RW,
            example = "Tomorrow you can run 07:00–15:00\n60m Easy · ☁ cloudy · UV ≤ 0.6 · 48–54°F (9–12°C)"),
        Cat("rw_today", "Today's run windows", "Added to the morning workout notification", true, null, group = G_RW,
            example = "Today: 07:00–14:00 · best for SubT 08:00–10:00"),
        Cat("rw_shift", "Run window changed", "Only when a window shrinks or grows by 30 min or more, splits, closes or a new one opens. Never while you're inside an open window", true, null, group = G_RW,
            example = "Window changed: now 08:00–12:00\nit now ends earlier (was 07:00–15:00)"),
        Cat("rw_missed", "Window closed, run not done", "One notice when a window closes with the run still to do (the last one: from 21:00; from 19:00 a “hope you're out running” nudge instead): next option and tomorrow", true, null, group = G_RW,
            example = "You missed today's window (07:00–14:00)\nNext option: 17:30–19:00 · or tomorrow 07:00–15:00"),
        // key kept from the old "45 min left" switch so saved choices carry over; now on by default
        Cat("rw_left", "Heads-up: 1h30 left in today's window", "Once per window, when 1h30 or less is left and today's run isn't done. Says when to start by (end − run − ready time)", true, null, group = G_RW,
            example = "67 min left (ends 14:00) · start by 12:55 for your 60 min"),
        Cat("rw_refire", "Heads-up again when a run becomes possible", "If a forecast shift turns a too-tight or impossible run into a possible one, the heads-up goes out again", true, null, group = G_RW,
            example = "Window changed: now 12:00–16:00 · start by 15:00 for your 60 min"),
        Cat("rw_fallback", "Missed run: night run or treadmill", "When today's run is missed: a night window if there is one, and the treadmill at the gym with when to leave home", true, null, group = G_RW,
            example = "Night run 20:00–21:30 · 48°F (9°C), dry\nTreadmill at Gym A · open till 22:30 · leave home by 21:10"),
        Cat("swap_missed", "Missed-session options", "When a planned run looks missed: ways to fit it back into the week (once per session)", true, null, group = G_RW,
            example = "Missed Easy 60? Options to fit it in"),
        Cat("swap_risk", "At-risk days (no good window)", "The evening before (or the morning of) a planned run with no good time to run it", true, null, group = G_RW,
            example = "No good time to run tomorrow\nEasy 60. Fit it in another day?"),
        // ---- Running load
        Cat("load_wed", "Wednesday load pace", "Midweek: your load so far against the plan for the same days", true, 12 * 60, group = G_LOAD,
            example = "Load pace: 118 of 130 planned so far (91%)\nOn track: the rest of the week is as planned."),
        Cat("load_gap", "Load gap by Friday", "Friday morning: if the week will end short of plan, with a one-tap easy run to add", true, 8 * 60 + 30, group = G_LOAD,
            example = "Week is 45 load short\nAdd an easy 40 min on Saturday? Tap Add."),
        Cat("load_trend", "Fitness trend", "Mondays: Fitness change over 28 days against the healthy +2 to +4", true, 9 * 60, group = G_LOAD,
            example = "Fitness +3.1 in 28 days: right in the +2…+4 range."),
        Cat("boost", "Long-run boost", "Fri and Sat evening for Sunday's long run, Tue for Wednesday's: add 10, 20 or 30 min to the two steady blocks (the card on Today has all three; Undo in the notice and on the card)", true, 18 * 60, group = G_LOAD,
            example = "Make Sunday longer?\nTomorrow 120m E-Steady.\n+10: load +9 · fitness +0.2\n+20: load +18 · fitness +0.4"),
        Cat("load_pick", "Yesterday's load: pick one", "The morning after a run with power, if its load is still intervals.icu's HR load: Typical, Power, or type your own. Once per run, after quiet hours; nothing changes unless you tap", true, 8 * 60 + 40, group = G_LOAD,
            example = "Yesterday's load: pick one?\nTempo 3×10 · HR 64 · Power 70 · Pace 61\nTypical 68. Keeping 64 (HR) unless you choose."),
        Cat("load_outlook", "Week outlook / at risk", "When this week is at risk of failing the load rules, with the smallest fix", true, 18 * 60, group = G_LOAD,
            example = "Week at risk: Fatigue would average 62% of Fitness\nFix: add an easy 30 min on Friday"),
        // ---- Gym
        Cat("gym_after", "After the run: gym next", "Once the run is logged (or today's run isn't possible): the gym session with its weights", true, null, group = G_GYM,
            example = "Run done ✓ Gym next: Squat 3×5 @ 145 lb\nGym A open till 22:30 · leave by 21:55"),
        Cat("gym_closing", "Closing heads-up", "On a gym day not logged in Hevy yet: when time before closing is down to session + travel + 15 min", true, null, group = G_GYM,
            example = "Gym A closes 21:00 · leave by 20:15 (20 min there + 25 min session)"),
        Cat("gym_last", "Last call", "At the latest time you can still leave and fit the session", true, null, group = G_GYM,
            example = "Last call: leave now to fit your session before Gym A closes at 21:00"),
        Cat("gym_special", "Special days (early closing, holidays, closed)", "Early in the morning, even if the run isn't done: plans the run window and the gym around the hours", true, 7 * 60 + 30, group = G_GYM,
            example = "Gym A closes 15:00 today (holiday hours) · run 11:00–12:00 window, then gym by 14:15"),
        Cat("gym_roll", "Missed gym session moved", "When a planned gym session wasn't logged by the end of its day and moved to the next available day (also in intervals.icu; Undo is in Fixed by Training Today)", true, null, group = G_GYM,
            example = "Monday's iso moved to Tuesday"),
        // ---- Motivation
        Cat("mot_streak", "Streak at stake", "When this week's gym sessions are all that stand between you and the streak", true, 17 * 60, group = G_MOT,
            example = "Gym streak at stake: 2 of 3 this week · 9 weeks running. One more by Sunday keeps it."),
        Cat("mot_lift", "Lift progress", "On a compound day: the next step on the lift and the date of the next milestone", true, 8 * 60, group = G_MOT,
            example = "Squat: hit 5s at 145 → 150 next week. Intermediate at this pace by Mar 2027."),
        Cat("mot_why", "Why it matters", "A short evidence-based reason for gym and running; the same line never repeats within 14 days", true, 8 * 60 + 15, group = G_MOT,
            example = "Strength work twice a week improves running economy by 2–8% in trained runners."),
        Cat("mot_wins", "Wins and back-to-best", "New bests, milestones, and when a lift is back to its best", true, null, group = G_MOT,
            example = "Back to best: Deadlift e1RM 215 lb, matching your peak."),
        Cat("mot_recap", "Your report", "20:00 on the last day of the month, then each morning to the 5th at the time set here, until you open it. Quarter and year ends come in the same notice", true, 9 * 60 + 30, group = G_MOT,
            example = "Your November report is ready\nSubT time rose to 4h10, from 3h20 in October. Sleep fell to 6h40 a night, from 7h05 in October."),
        Cat("mot_missed", "Missed-day recovery", "The morning after a missed gym day: no guilt, the simplest way back", true, 9 * 60 + 45, group = G_MOT,
            example = "One missed day changes nothing. A short iso session today puts you right back on track."),
        Cat("mot_usual", "Your usual gym time", "Learned from your Hevy start times: a nudge when you normally go", true, null, group = G_MOT,
            example = "Usually you lift around 17:30. Gym today: Squat 3×5 @ 145 lb."),
        // ---- Other
        Cat("workout", "Today's workout", "The day's session with its power targets", true, 4 * 60, group = G_OTHER, example = "Today: SubT 3×10′\n15′ easy · 3× (10′ @ 285–295 W)"),
        Cat("reminder", "Workout not done yet", "Only if today's session isn't done by then", false, 16 * 60, group = G_OTHER, example = "Workout waiting: Easy 60"),
        Cat("recovery", "Recovery check", "Today's call with resting HR, HRV, sleep and Form. Waits up to 2 h for today's resting HR", true, 9 * 60, recovery = true, group = G_OTHER,
            example = "Go: Good to train\n• HRV above your normal"),
        Cat("last_night", "Last night outside your usual", "In the morning, when two or more of resting HR, HRV, sleep and breathing are outside your usual range. One alone stays quiet", true, 8 * 60 + 20, recovery = true, group = G_OTHER,
            example = "Last night: 2 of 4 outside your usual\nResting HR 57 (usual 49–53) · HRV 48 (usual 55–71)\nToday: Easy 60, load 40. Keep it easy."),
        Cat("rhr", "Resting HR spike", "Resting HR 5+ bpm above your normal", true, null, recovery = true, group = G_OTHER, example = "Resting HR is up 6 bpm"),
        Cat("deviations", "Numbers differ from intervals.icu", "When your entered numbers and intervals.icu disagree", true, null, group = G_OTHER, example = "Your numbers differ from intervals.icu"),
        Cat("eftp", "New eFTP high", "intervals.icu estimates a new best", true, null, group = G_OTHER, example = "New eFTP high: 296 W"),
        Cat("taper", "Taper off target", "Race-morning Fatigue projected above your range (last 7 days)", true, null, group = G_OTHER, example = "Taper off target for the 10K"),
        Cat("streak", "Weekly streak result", "Mondays", true, null, group = G_OTHER, example = "Week passed: streak now 6 weeks."),
        Cat("update", "App update ready", "A new version is ready in Settings → App updates", true, null, group = G_OTHER, example = "Training Today 1.200 is ready"),
        Cat("stryd_cp", "Stryd CP above yours", "When the latest run's Stryd CP is more than 10 W above the CP set in intervals.icu; once per new Stryd CP. Only an alert: your setting is never changed", true, null, group = G_OTHER,
            example = "Stryd CP is 12 W above yours\nStryd 363 W · intervals.icu 351 W.\nYour setting is not changed."),
        Cat("mech_monthly", "Monthly mechanics report", "On the 1st of each month (never in quiet hours): last month's running mechanics in two lines, with Open report and Share", true, 9 * 60 + 10, group = G_OTHER,
            example = "December mechanics report\nSpring 39% → 45% · Hold 42% · form 31.3%\nBest: smoother form. Watch: slip point earlier."),
        Cat("shoe_miles", "Shoes past your miles", "One silent notice when a pair passes the miles you set for it in Mechanics › Shoes", true, null, group = G_OTHER,
            example = "Daily pair: past 400 mi\n402 mi (647 km) so far. You asked to be told."),
        // ---- Travel mode (only while a trip is on) and steps
        Cat("travel_plan", "Travel: plan for tomorrow", "The evening before each travel day: mark the busy parts, get run suggestions (nothing is written until you tap Save)", true, 20 * 60,
            group = G_OTHER, example = "What's the plan for tomorrow?"),
        Cat("travel_long", "Travel: long run due", "No run of 90 min or more in 5+ days while travelling", true, 7 * 60, group = G_OTHER,
            example = "Time for a long run\nNo run of 90 min or more in 6 days."),
        Cat("travel_steps", "Travel: steps to 20k", "Evening nudge on travel days while you're under 20,000 steps and 90 minutes of walking or less would get you there. When the count is over 2 hours old it asks for a watch sync instead", true, 19 * 60, group = G_OTHER,
            example = "6,200 steps to 20k"),
        Cat("travel_home", "Travel: home again?", "On the trip's last day and daily after it until you answer: ends travel mode and starts build-out (travel ends on its own 2 days after the last stop). Not silenced by the Other switch", true, 17 * 60, group = G_OTHER,
            example = "Home again?"),
        Cat("travel_upnext", "Travel: up next", "A run or session from your saved travel plan, up to an hour before it", true, null, group = G_OTHER,
            example = "Up next: Easy run 30m\nEarly · from 05:30"),
        Cat("travel_clock", "Travel: time zone plan", "On a trip of 3 or more time zones: when light time starts, and before the last coffee (also in Settings › Travel)", false, null,
            group = G_OTHER, example = "Get outside 07:00–10:00\nDay 1 of 3 · Your body is 3 h behind Town B"),
        Cat("hikes_fri", "Hikes for the weekend", "Friday: the best hike on your list for the weekend, with the drive and the better day. Off until you switch it on; only when there is a hike worth it", false, 17 * 60,
            group = G_OTHER, example = "A hike this weekend?\nLake Loop · ★ 4.7 · 35 min drive · 19 mi (31 km)\nSun looks better."),
        Cat("race_morning", "Race morning", "On race day, only when the conditions at the start are good: the weather and when to warm up. From 4 days before a race through race day only positive notices go out (and the notices of the app's own changes, with Undo); in the rest of the taper no \"more load\" pushes (load gap, week-at-risk fixes, missed-session fit-ins, steps)", true, null,
            group = G_OTHER, example = "Race day: Half\nCool and calm at the start, 48°F (9°C): great conditions. Start 08:00.\nWarm up 07:25–07:45: easy, a few strides. Enjoy it!"),
        Cat("widget_nudge", "Add-a-widget reminders", "Travel: when travel mode turns on, then once a day from this time while no travel widget is on your home screen (at most 3 a trip). Normal days: once, the day after the Widgets page arrived, if no plan widget is placed. Never on race day",
            true, 10 * 60, group = G_OTHER, example = "Add the travel widget\nYour run time, place and steps at a glance on your home screen."),
        Cat("steps_risk", "10k steps week at risk", "Evening, in the last days of a week whose average is under 10,000 steps", true, 19 * 60, group = G_OTHER,
            example = "10k steps week at risk\n11,800 a day for the rest of the week keeps it."),
        // ---- Food and weight (only once a day has come from Cadence)
        Cat("food_weigh", "Weigh in", "In the morning, when a weigh-in is due (how often: Food page › Settings). Never while you travel. Stops for the day once you tap Weighed in or Cadence sends one", true, 7 * 60 + 15, group = G_OTHER,
            example = "Your weight is a best guess\n78.3 kg, give or take 1.2. Step on the scale before your run and find out."),
        Cat("food_close", "Close the day in Cadence", "In the evening, while today hasn't come from Cadence; says which days of the last week are still open", true, 21 * 60, group = G_OTHER,
            example = "Close today in Cadence\nMon, Tue are still open too."),
        Cat("food_goal", "Goal no longer fits", "When Cadence says your weight goal can't be met by its date: the dates that do fit. Once, and again after two weeks; not around a race", true, 8 * 60, group = G_OTHER,
            example = "75 kg by 1 May no longer fits\nIt would need days under 1,700 kcal. Dates that fit: 20 May (1,850 a day). Pick a new date in Cadence."),
        Cat("food_week", "Last week's food", "Monday morning: days on target, average calories and how the weight moved", true, 8 * 60, group = G_OTHER,
            example = "Last week: 5 of 7 closed days on target\nAverage 2,210 kcal, target 2,240. Weight −0.4 kg."),
        Cat("food_one", "One thing for the week", "Added to Monday's food summary: one thing to do this week", true, null, group = G_OTHER,
            example = "This week: close every day."),
        Cat("food_scale", "Scale result", "After a real weigh-in reaches this phone from Cadence: what the scale says next to the best guess. Once per weigh-in", true, null, group = G_OTHER,
            example = "Scale says 77.9 kg\nThe guess was 78.3 kg, give or take 1.2. It held up. One reading also moves with water and salt."),
        Cat("food_over", "Week running over", "When this week's closed days are 500 kcal or more over: against maintenance, or against your own day targets while you travel or before the goal's food guide starts. At most twice a week, only if it grew; not around a race", true, 12 * 60, group = G_OTHER,
            example = "This week is over so far\nAbout 900 kcal over maintenance (to Wed). Eating to today's target stops it growing."),
        Cat("bat_after", "After a run", "2 hours after a run, only when something is low for the next one. At most one battery notice a day", true, null, group = G_BAT,
            example = "Charge your watch: about 27%\nSunday's 1h30 run would end near 11%."),
        Cat("bat_next", "Next day, if still low", "Skipped when you charged it or tapped Charged", true, 14 * 60, group = G_BAT,
            example = "Charge your watch: about 19%\nTomorrow's 1h30 run would end near 8%."),
        Cat("bat_eve", "Evening before a run", "Skipped when you were already told that day", true, 20 * 60, group = G_BAT,
            example = "Charge your watch: about 17%\nTomorrow's 2h00 run would end near 6%."),
        Cat("bat_strap", "Strap problems", "After a run: the strap's battery fell 30 points or more, or there was no strap although you usually wear one. Once per run", true, null, group = G_BAT,
            example = "Strap …123 is dying\nIt fell from 90% to 20% in one run. Change its battery."),
        Cat("goal_subt", "After SubT: towards sub-3", "Ahead of or behind the pace line to your goal dates, after each SubT run. Inside \"Run done\" when that goes out, else on its own", true, null, group = G_LOAD,
            example = "SubT done: 2 s/mi ahead of the Nov 2030 line\n6' reps at 8:31 /mi. 46 min of SubT left this week."),
        Cat("goal_5k", "After a 5K test or race", "Your time against the last one and against the 5K that equals sub-3. Once per 5K", true, null, group = G_LOAD,
            example = "5K 24:30: 23 s faster than last time\nSub-3 level is 18:48. Likely sub-3: Nov 2030."),
        Cat("goal_month", "Monthly sub-3 check", "On the 1st (or the first day it can, up to the 5th): which of SubT pace, CP and 5K improve fast enough for your goal dates", true, 9 * 60 + 20, group = G_LOAD,
            example = "Sub-3 check: 1 of 3 on pace for Nov 2030\nSubT ✓ on pace · CP stalled since Aug 2029 · 5K ! behind."),
        // ---- had no switch here before
        Cat("bedtime", "Bedtime before an early run", "From 21:00, when tomorrow's run needs an early night. In bed and Not tonight stop it for the night", true, null, group = G_OTHER, example = "Bed soon\nBed now gets you 8 h before tomorrow's 06:45 run."),
        Cat("long_run", "Long-run report and carbs", "After a long run: the report, and what you ate if it isn't filled in", true, null, group = G_LOAD, example = "Long run: steady\nHow much did you eat? How hard did it feel?"),
        Cat("taper_start", "Taper starts", "Once per race, up to 2 days before load comes down", true, null, group = G_LOAD, example = "Taper starts Mon 4 May\n14 days to Sample Half."),
        Cat("xfactor", "X-factor: good time", "Once per race, when all three signs say yes", true, null, group = G_LOAD, example = "X-factor: good time from this week"),
        Cat("race_price", "Race prices", "3 days before an entry price goes up, and when a price you watch changes", true, null, group = G_OTHER, example = "Sample Half: price goes up Mon 4 May\n$99 today, $110 from Mon 4 May, fees included."),
        Cat("icu_changes", "Changes the app made", "When it changed load, time, date or type in intervals.icu. Off: the changes still happen and stay in the change log, with Undo", true, null, group = G_OTHER, example = "intervals.icu updated · 2 changes"),
        Cat("walks_added", "Walks added on a trip", "From your steps, with Undo. Off: they are still added and stay in the change log", true, null, group = G_OTHER, example = "Added: walk 45 min · load 12"),
        Cat("bike_drop", "Bike ride removed", "At 19:00, when a planned ride wasn't done. Off: it is still removed and stays in the change log", true, null, group = G_OTHER, example = "Bike removed: not done by 7pm"),
        Cat("gym_noload", "Gym session without load", "When intervals.icu counts a session with load 0 that had one planned", true, null, group = G_GYM, example = "Gym on Mon has no load"),
        Cat("steps_check", "Steps that differ", "From 21:00, when Health Connect counts fewer steps than intervals.icu for a day", true, null, group = G_OTHER, example = "Steps differ for Monday"),
        Cat("food_missing", "Yesterday's food missing", "From 11:00, when it hasn't come from Cadence", true, null, group = G_OTHER, example = "Monday's food isn't in Health Connect"),
        Cat("backup", "Backup overdue", "At most once a week, when a backup didn't save or needs your tap", true, null, group = G_OTHER, example = "Backup hasn't saved for 9 days"),
        Cat("food_good", "Good week", "Once a week, not on Monday: when Cadence's trend moved towards your goal over the last full week", true, 8 * 60 + 30, group = G_OTHER,
            example = "0.4 kg towards your goal\nIn the week to Sun 11 May. What you ate worked: do the same this week."),
    )
    /** Kinds checked where the notice goes out ([NoticeState.allowed]); the others are checked before. */
    val OWN_GATE = setOf("bedtime", "long_run", "taper_start", "xfactor", "race_price", "icu_changes", "walks_added", "bike_drop", "gym_noload", "steps_check", "food_missing", "backup")
    /** Lines inside another notice, or another try of one: on or off only. */
    val PARTS = setOf("rw_today", "rw_refire", "rw_fallback", "food_one")

    /** Which kind a notice is; null for live cards and answers to your taps. */
    fun kind(id: Int): String? = when (id) {
        LastNight.ID -> "last_night"; 1 -> "recovery"; 2 -> "rhr"; 3 -> "eftp"; 4 -> "taper"; 5 -> "streak"; 6 -> "deviations"; 7 -> "reminder"; 8 -> "workout"
        20 -> "rw_tomorrow"; 21 -> "rw_shift"; 22 -> "swap_missed"; 23 -> "swap_risk"; 24 -> "rw_missed"; 25 -> "rw_left"; 40 -> "update"
        60 -> "gym_special"; 61 -> "gym_after"; 62, 65 -> "gym_closing"; 63 -> "gym_last"; 64 -> "mot_usual"; 66 -> "bike_drop"; 67 -> "gym_roll"; 69 -> "icu_changes"
        70 -> "load_wed"; 71 -> "load_gap"; 72 -> "load_trend"; 73 -> "load_outlook"; 75 -> "boost"
        80 -> "mot_streak"; 81 -> "mot_lift"; 82 -> "mot_why"; in 83..87 -> "mot_wins"; 88 -> "mot_recap"; 89 -> "mot_missed"
        109 -> "travel_clock"; 110 -> "travel_plan"; 111 -> "travel_long"; 112 -> "travel_steps"; 113 -> "travel_home"; 114 -> "travel_upnext"; 115, 117, 119 -> "walks_added"; 116 -> "steps_risk"; 118 -> "steps_check"
        120 -> "race_morning"; 121 -> "food_missing"; 122 -> "gym_noload"; 123 -> "food_weigh"; 124 -> "food_close"; 125 -> "food_week"; 126 -> "food_goal"; 127 -> "food_scale"; 128 -> "food_over"; 129 -> "food_good"
        130, 131 -> "widget_nudge"; 150 -> "bedtime"; in LoadPickNotify.IDS -> "load_pick"; 177, 178 -> "long_run"
        191 -> "stryd_cp"; 192 -> "mech_monthly"; 193 -> "shoe_miles"; 194 -> "hikes_fri"; 195 -> "backup"; 196 -> "xfactor"; 197 -> "taper_start"; 198, 199 -> "race_price"
        GoalNotify.SUBT_ID -> "goal_subt"; GoalNotify.TEST_ID -> "goal_5k"; GoalNotify.MONTH_ID -> "goal_month"
        DeviceNotify.ID -> DeviceNotify.kind; DeviceNotify.STRAP_ID -> "bat_strap"
        else -> null
    }
    /** Kinds that stand on their own unless you stack them. */
    private val ALONE = setOf("rw_left", "gym_special", "gym_closing", "gym_last", "bat_strap", "backup", "update")
    fun stacked(ctx: Context, key: String, def: Boolean = key !in ALONE): Boolean = sp(ctx).getBoolean("nstack_$key", def)
    fun setStacked(ctx: Context, key: String, on: Boolean) = sp(ctx).edit().putBoolean("nstack_$key", on).apply()
    fun weekly(ctx: Context, key: String): Boolean = sp(ctx).getBoolean("nweekly_$key", false)
    fun setWeekly(ctx: Context, key: String, on: Boolean) = sp(ctx).edit().putBoolean("nweekly_$key", on).apply()
    /** The first few words of the help, for the page; the rest is behind the i. */
    fun short(c: Cat): String = Regex("[;(]|: |\\. ").findAll(c.help).firstOrNull { it.range.first > 20 }.let { if (it == null) c.help else c.help.take(it.range.first) }.trim()

    private val BAT_KEYS = setOf("bat_after", "bat_next", "bat_eve", "bat_strap")
    private val NEW_KEYS = setOf("load_wed", "load_gap", "load_trend", "load_outlook", "gym_after", "gym_closing", "gym_last", "gym_special", "gym_roll",
        "mot_streak", "mot_lift", "mot_why", "mot_wins", "mot_recap", "mot_missed", "mot_usual",
        "travel_plan", "travel_long", "travel_steps", "travel_home", "travel_upnext", "travel_clock", "steps_risk", "hikes_fri", "race_morning", "widget_nudge", "food_weigh", "food_close", "food_goal", "food_week",
        "food_scale", "food_over", "food_good", "food_one", "last_night")
    /** Added later (default on); kept apart from [NEW_KEYS] so other additions merge cleanly. */
    private val BOOST_KEYS = setOf("boost")
    /** Stryd CP alert and monthly mechanics report (default on). */
    private val MECH_NOTIFY_KEYS = setOf("stryd_cp", "mech_monthly", "shoe_miles", "goal_subt", "goal_5k", "goal_month")
    /** The load chooser's reminder (default on); its own set so other additions merge cleanly. */
    private val LOAD_PICK_KEYS = setOf("load_pick")

    const val ALERTS_FROM_DEFAULT = 9 * 60

    private fun sp(ctx: Context) = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)

    /** The section's master switch (on by default); off silences everything in it. */
    fun groupOn(ctx: Context, group: String): Boolean = sp(ctx).getBoolean("nmaster_$group", true)
    fun setGroupOn(ctx: Context, group: String, on: Boolean) = sp(ctx).edit().putBoolean("nmaster_$group", on).apply()

    fun isOn(ctx: Context, c: Cat): Boolean = groupOn(ctx, c.group) && ownOn(ctx, c)

    /** The category's own switch, ignoring its section's master. */
    fun ownOn(ctx: Context, c: Cat): Boolean {
        if (c.key == "food_missing") return FoodStore.reminder(ctx)
        if (c.key == "steps_check") return StepsCheckRun.dailyCheck(ctx)
        val p = sp(ctx)
        if (p.contains("ncat_${c.key}")) return p.getBoolean("ncat_${c.key}", c.defaultOn)
        // Earlier versions had three switches: carry them over
        return when (c.key) {
            "recovery" -> p.getBoolean("notify_morning", c.defaultOn)
            "workout", "reminder", "rw_tomorrow", "rw_today", "rw_shift", "rw_missed", "rw_left", "rw_refire", "rw_fallback", "swap_missed", "swap_risk" -> c.defaultOn
            in NEW_KEYS -> c.defaultOn
            in BAT_KEYS, in OWN_GATE -> c.defaultOn
            in BOOST_KEYS -> c.defaultOn
            in MECH_NOTIFY_KEYS -> c.defaultOn
            in LOAD_PICK_KEYS -> c.defaultOn
            else -> p.getBoolean("notify_alerts", c.defaultOn)
        }
    }
    fun catsIn(group: String) = CATS.filter { it.group == group }
    fun setOn(ctx: Context, c: Cat, on: Boolean) = if (c.key == "food_missing") FoodStore.setReminder(ctx, on) else if (c.key == "steps_check") StepsCheckRun.setDailyCheck(ctx, on) else sp(ctx).edit().putBoolean("ncat_${c.key}", on).apply()
    fun time(ctx: Context, c: Cat): Int = sp(ctx).getInt("ntime_${c.key}", c.defaultTime ?: ALERTS_FROM_DEFAULT)
    fun setTime(ctx: Context, c: Cat, min: Int) = sp(ctx).edit().putInt("ntime_${c.key}", min).apply()
    fun alertsFrom(ctx: Context): Int = sp(ctx).getInt("ntime_alerts_from", ALERTS_FROM_DEFAULT)
    fun setAlertsFrom(ctx: Context, min: Int) = sp(ctx).edit().putInt("ntime_alerts_from", min).apply()
    fun pauseNearRace(ctx: Context): Boolean = sp(ctx).getBoolean("npause_race", true)
    fun setPauseNearRace(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("npause_race", on).apply()

    /** Minutes you need to get ready before a run (or before leaving for the gym): the heads-up's "start by" allows for it. */
    const val READY_DEFAULT = 5
    fun readyMin(ctx: Context): Int = sp(ctx).getInt("nready_min", READY_DEFAULT)
    fun setReadyMin(ctx: Context, min: Int) = sp(ctx).edit().putInt("nready_min", min.coerceIn(0, 60)).apply()

    fun cat(key: String) = CATS.first { it.key == key }

    /** Times the app should wake to send notifications (enabled timed categories + the alerts time). */
    fun wakeTimes(ctx: Context): List<LocalTime> =
        (CATS.filter { it.defaultTime != null && isOn(ctx, it) }.map { time(ctx, it) } + alertsFrom(ctx))
            .distinct().map { LocalTime.of(it / 60, it % 60) }

    // ---- pure rules (tested)

    /** True from [atMin] for [hours] hours (no wrap past midnight). */
    fun inWindow(now: LocalTime, atMin: Int, hours: Int = 6): Boolean {
        val m = now.hour * 60 + now.minute
        return m >= atMin && m < atMin + hours * 60
    }

    /** The race that pauses recovery notifications today: 2 days before through race day. */
    fun pausingRace(today: LocalDate, races: List<Race>): Race? =
        races.firstOrNull { r -> runCatching { ChronoUnit.DAYS.between(today, LocalDate.parse(r.date)) }.getOrNull() in 0L..2L }

    fun fmt(min: Int) = "%02d:%02d".format(min / 60, min % 60)
}
