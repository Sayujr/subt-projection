# Queued feedback (not built yet)

## Queue for the next build
Nothing approved is waiting. Everything else needs a mockup and the user's go.

Ideas asked 2 Jan:
- Wattson's audio is buggy (reported 2 Jan); needs the details and a debug log.
- Widget ideas from r/Garmin screenshots: sleep week (bed and wake times with phases), readiness tiles.
- Approved 2 Jan, not built yet (one build, once the move display is picked): watch face A (rings show today, live bars, alert slot, no phone notice for moving), sleep week (page and widget), last night against the usual range, awards, hours moved.
- Move display picked: both rows (hours outside, Garmin's move bar inside, filling from the first minute by our own count). Watch: six rings with brighter empty tracks, no Move ring. App: Move ring in white (#B9C3D6 to #FFFFFF, furthest from the other six in normal sight) as ring 3, between Steps and SubT. Approved.
- Move aim: fixed 12 hours. Long sits have no aim; counted and compared with last week. An hour with a gym session or a ride counts.
- Alert slot, one message at a time, "+1" only when the waiting one is about something else. Order: leave by / charge before a run; run window and gym closing (first to run out); bed by (big nights only, 30 min before); walk soon, weigh in, close the day; hours to go (evening, only while 12 is possible); today's run or gym. The phone sends the day's messages ahead with their times; the watch hides the run ones once a run is recorded.
- Glance: second line shows the message only in its last hour, else the first goal as now. Watch app: opens on Today, then the week pages. No Move ring on the watch.
- Fair days: flight hours and the day before a race are not judged, no walk nudges the day before a race.
- Built 2 Jan in one build (Move ring, hours and sitting card, fair days, sleep week and widget, last night, awards, watch face, Goals watch app, glance). To confirm on the watch: whether the face gets phone messages; if not, through the Goals watch app (Complications), after showing it first.
- Later: does moving help (Habits page); Move and bedtime in the monthly report.
- Sleep source picked: Garmin, then Sleep as Android for missing nights.
- Sleep: any app that writes sleep to Health Connect can be read (Garmin, Sleep as Android); phases to be checked on the phone. Pick one source a night, never add two.
- To test on the watch: whether a face gets phone messages in the background. A face can't vibrate (Garmin forum).

## Released after 1.395 (approved 2 Jan)
1. Goal page (`GoalMath`, `GoalData`, `GoalUi`): own rate against the needed rate for SubT pace, CP and 5K; two goal dates; CP path; weekly work; race equivalents. The "endurance" line was dropped. The line to each date is kept in prefs (`goal_line_0/1`) and drawn again when the date changes.
2. "Towards sub-3" card on SubT runs. 3. Notices 205 to 207 (`GoalNotify`).
4. `SubtModel`: the threshold-pace column was 14 to 26 s/km slower than the VDOT formula from 5:00 /km and faster. Table and "11% gap" replaced by the formula and the user's own ratio (SubT around the basis 5K). Basis: 12-month best, or the fastest 5K of the last 6 months when that best is older. Rebuild rate removed.
5. Both units everywhere; weekly estimate on the Plan page.
Not done: `index.html` has the same wrong column (needs its own go). Not picked: the line between reps in Wattson.

## Released after 1.392 (approved 2 Jan: "build it all together")
1. Race price tracker (`RacePrice`, `RacePriceUi`): weekly and on the 1st.
2. Devices page with watch and strap pages, battery warnings (`Battery`, `DeviceData`, `DevicesActivity`). Forecast = last level, minus the drop per idle day, minus the drop per hour times the planned hours; warns under 20%. Watch level: FIT message 104 field 2 (undocumented). Strap: lowest `battery_level` of the run, by serial. Stryd: 0 in the file, read over Bluetooth, untested on the phone.
3. Notices (`NoticeOrder`): order by what runs out first; reports stack from 2, others from 4; cleared with a reason; Later / Not today; held during a Wattson or navigation run; three choices per kind; asks once after five swipes.
4. Lighter week is only highlighted when it helps.
To check on the phone: Stryd and headphone %, live watch level (needs the new watch app), stacking and timeouts as Android shows them.

## Released in 1.392 (approved 2 Jan: "build all 10 now")
1. Trip wrap-up card (`TripWrap`): row "Back to your pre-trip N"; new row "Without the trip, that day: about N" (estimate: average daily load of the 4 weeks before, then the same plan); planned runs of past days with no activity don't count in load, Fitness or the back date, with an amber line naming the day; a run done on the day but not linked to its plan counts as done, with its SubT minutes; the card works its numbers out again after each sync instead of keeping them from "Home again?".
2. Today: "Updating…" is drawn over the steps bar; give it its own line above (mockup shown 2 Jan).
3. Report: one switch at the top, "Compare everything with": Plan or goal (opens on this) / Best / the period before. Steps goal in reports stays 10k.
4. Report SubT charts: swipe sideways to older months and years, with year labels.
5. Report "How far from target": months with heart rate targets get their own bpm strip under the watts one.
6. Reports: explanation lines under the charts move under the i; colour keys stay visible.
7. Log automatic changes: only the Coach notes note (`CoachSync`) is still written without a record; run ratings are already in the change list (`FixedActivity`). Mockup shown 2 Jan, waiting for a yes. Also not listed, but started by a tap: race priority, sleep set to 8h, ride added from race week, numbers sent from Settings.
8. Report wheel and balance, approved 2 Jan from the mockup: wheel = W2 + W3 + W5 (steps and sleep fill up, full and bright = reached; runs full colour = plan reached, duller = shorter than planned, dashed yellow = missed; counts for all three under it). Balance = spider with plan and best lines; "All 8 numbers" opens colour tiles under it; a tapped tile opens plan, best and the period before. A run counts as full at 90% or more of its planned load (report only). The top switch replaces the spider's own month buttons; choosing the period before adds its line.
9. Build-out / build-in picks (asked 2 Jan, mockup shown, waiting for a yes): `BuildKit.buildPicks` only reads runs. Count rides, walks and gym too: a chart of each day's planned minutes, a "Most training in a day" limit (run + gym + bike; walks shown but not counted, user 2 Jan) that turns a pick amber, bike rows (4 x 10m weekdays, 1 x 10m weekends) and walk rows (3 a week) that fill gaps only and say "Full" when there is none.
10. Before a planned TT or CP test (asked 2 Jan, mockup shown, waiting for a yes): on the Test page, a first card "Good day for a PB?" comparing the Form planned for that morning with the Form before the runner's fastest past tests, then options (lighter week, another date, keep) each with Form and Fitness. Words, no made-up percentage chance. Writes only on a tap, with Undo.
Not chosen: link from the wheel to the steps and sleep pages; Wattson next-rep cue; ask before hotel lookup.

## Released (approved 1 Jan, built, in 1.390)
Mockups always show the real screen as it is now next to the same screen with the change.
1. Expected distance on Today's run line ("· ~6.4 mi (10.2 km)"). Each step's intervals.icu target → the runner's own median speed at that power (or heart rate, for HR steps) over the last 6 weeks → added up. No number when there's too little running near a target. Tap: a sheet with each step's speed and distance.
2. Routes: on days with work steps, size the route and the "turn at" line from that sum, plus where in the session the turn falls ("Just after rep 3").
3. Treadmill: no page of its own; the sheet in 1 shows the speeds, with "go by watts".
4. Week › Training mix: one row, "SubT by Sunday, as planned" (time and share). No warnings or notices.
5. Week › Distance chart: fill the planned bars from 1 when the event has no distance, and add "To run ~N mi (N km), estimated". A distance from intervals.icu always wins.
6. Race course: read the organiser's map (RunSignup's RaceJoy KML, else a Google My Maps link on the race page), heights from terrain tiles. Course map, climb graph, climb and steepest part on Race details; a Climb line and filter (Any / under 200 ft / under 500 ft) in Find a race. Warn when the plotted length doesn't match the race. Nothing found: say so and link to the page. A course the runner added always wins.
7. Races page: fix the missing gap between "Find a race" and "Start point for drives".
8. SubT page, Pace tab: pace and power card. Automatic, from the best race, time trial or CP test of the last 8 weeks. Switch "Pace (VDOT)" / "Power (CP)": training paces, race predictions, and the list of results used. Power side uses intervals.icu's own eFTP and run power zones. Reference only; the plan stays on watts and heart rate.
9. Test page, opened from a card at the top of Races when a CP test or time trial is planned (`\bTT\b|time trial|CPT|CP test`). Cards in order: power to hold to raise Stryd CP; every watt (3 min to 5K); does the gain last (test day and two weeks on, as old bests leave the 90-day window); cheapest way to gain; all tests grid; two efforts in one test; folded: what a higher CP gives, past tests, how sure. CP model is an estimate fitted to the runner's own Stryd CP readings: say so, and show its error. Real races still get no power target.
10. SubT counted from each workout's own target on that day, everywhere it is shown (Goals ring included; it is a flat 84% of CP today). Power or heart rate target, % resolved with that activity's FTP / max HR, never today's. No saved target: rep length from the name and that day's CP. Time in target uses the existing second-by-second scoring (WorkoutDetail). Past ring totals may change: say so in What's new.
11. Reports (More > Training > Reports tile). Switch Month / Quarter / Half / Year with arrows; levels year > month > area > week > day (the day opens the existing workout page).
    - Colours are the Goals ring colours on every chart; text stays in the normal ink.
    - Month: In short (went well, slipped, why Fitness moved); month wheel (a slice per day: run load, steps, sleep, gym); totals with a 12-month trend; balance spider against the period before; day-by-day strips on one axis; side by side (last month / same month last year / usual); planned and done; next month's plan; calendar; bests; areas.
    - Quarter and half: the same, plus weekly miles by run type, 12-week grid, up-or-down chart, year grid, tests and races.
    - Areas: Running, Gym (muscle spider, sets, lifts), Body, SubT against target, Food and weight, Goals and streaks, Hikes and travel.
    - Finished months are saved on the phone; the first load reads old laps once.
    - Share as a picture.
12. Report notice at 20:00 on the last day of the month, then 09:30 each day from the 1st to the 5th about the month just ended, in place of the recap on the 1st. It stops for that month once the notice is tapped or that report is opened. Each day leads with a different finding. One notice also covers a quarter, half or year end. Respects quiet hours and the existing switch. In-app bar "<Month> report is ready · Open", same stop rule. Until the 5th, Reports opens on the month just ended; from the 6th, on the current month. The report refreshes overnight so the last evening counts.
13. Calendar: expected distance on planned run tiles and "To run ~N mi (N km), estimated" on the week card; the steps and speeds in the planned sheet. A standing rest with no target counts as zero distance (also for 1).
14. Report area pages: Food and weight (logged and guessed days drawn differently, goals by day, average against target, weight with its range), Goals and streaks (days reached, four-part day rings, streak timeline, month grid, load-balance weeks from Streaks), Hikes and travel (town-level map, trip by day, home against trip, walked by month; trip cards only when there was a trip).

Order: 1-7 and 13, then 10, 8, 9, then 11, 12, 14. All of it ships in one build (decided 1 Jan).

## Load-balance streak card: week at risk + how to salvage
- Under "5 weeks · 0 months", add a status line for the current week: **On track** (green) · **At risk** (amber) · **Lost** (red).
- Judge it by projecting the rest of the week with the remaining planned workouts (same projection as the Fitness page) and running the week's streak rules on the result: average Form in the grey zone (−10..+5), average Fatigue ≥ fatigueMin × Fitness, Fitness at exit ≥ (1 − band) × peak, and exit Form in the grey zone.
- At risk: name the failing rule in plain words ("Form will average +7: too fresh") and give **one** salvage action, picked by trying options against the projection:
  - do the remaining plan as is
  - add N min easy to a named day (a double or an extension on an easy day, never on the long-run day)
  - move a workout earlier
  - make a day easier or rest (when too tired)
  Show the action that fixes it with the smallest change, e.g. "Run Sun long run as planned + 30 min easy Sat → Form −4 ✓". Apply/Undo like swaps, and the ⓘ explains the rules.
- Lost: say so, plus what keeps the monthly streak alive.

## Spotted in the same screenshot (to check)
- Gym strip reads "0 gym · streak needs 3+ · · 0 wk": stray separator dots.
- "Strength 0 / 6" in This week: should count gym sessions done (Hevy/intervals) and use the gym plan's target.
- "• Activity Mon" in Done this week: an unnamed activity, probably the gym session; show it as Gym with its type.

## Bug: SubT run shows "No planned power targets found" (built)
Seen on the 28 Nov "10'x3 SubT Repeats @30KW" run, which intervals.icu has paired with its planned event (event 100000007, paired_activity_id i100000006, power steps in %FTP).
Likely cause: the workout detail caches the raw activity JSON forever (`WorkoutDetail.save/cached`). If the first fetch happened before intervals.icu paired the activity, or the event GET failed (it's wrapped in runCatching), the cache has no planned event ("e") and never gets one. Since 1.175, run ratings fetch on refresh right after the run syncs, which makes the too-early fetch much more likely.
Fix:
- Never treat a cached raw without "e" as final: re-fetch the event when the activity now has paired_event_id, on open and on refresh.
- If the activity has no paired_event_id, fall back to that day's planned workout event of the same sport (closest start time) for the targets.
- Don't write the run rating to intervals.icu until the planned event is known (otherwise it rates against nothing).
- Recoveries without a plan show as "Work 3/5/7": when there are no targets, label steps under 60% of CP as Recovery.
- Test: cached raw without "e" + paired id → refetch; no pairing → same-day event used.

## Bug: tapping a gym session opens the run workout page (built)
"Done this week" (AppScreens.kt ~1659) and the week list (~1609) always call WorkoutActivity.open(activityId). For the Hevy gym activity
this shows an empty run page ("0:00 · 0.00 km · intervals.icu has no steps"). Expected: the gym detail for that day, judged against the
targets the app set (training max / weights, compound RPE 8–10, iso and accessory RPE 7–8.5, RPE 7 when missing, avg + max markers),
with Hevy's sets, duration and load.
Fix: if the item is a gym session (GymPlan.isGym, or gymLabel matches, or a Hevy workout exists that day), open GymDetailActivity.open(ctx, date)
instead; the run page stays for runs/rides. Same rule anywhere else an activity row is tapped (widgets, calendar, Fitness lists).
Test: unnamed "Intervals.icu Activity" on a Hevy day routes to the gym detail.

## Feature: debug log (built)
Settings → Debug log (off by default; auto-off after 24 h). When on, the app records, in a rolling file (~2 MB, newest kept):
- every intervals.icu / Hevy / weather request: method, path, HTTP status, time taken, response size. Never keys, auth headers or tokens (redacted).
- decisions with their inputs: why a workout has/doesn't have planned targets (paired_event_id, event fetched or not, cache used), gym linking (which activity matched which Hevy workout, why skipped), history-fill skips/duplicates, run-window picks, swap suggestions, verdict.
- cache hits and their age; background worker runs; errors with stack traces (reuse CrashLog).
Screen: "Debug log" with filter chips (All · Network · Decisions · Errors), Copy, Share (as .txt, so it can be sent to Claude), Clear.
Each detail page (workout, gym day, run window) gets an overflow "Copy debug info" that copies that screen's inputs (ids, cached/fresh, targets found) plus the last 50 log lines.
Test: redaction of api-key / Authorization / Ocp-Apim-Subscription-Key; size cap; off = nothing written.

## Queued 29 Nov (built)
1. **Step without a band (long run cut short):** 120m E-Steady planned 10′ / 60′ @64–67% / 60′ @67–70% / 10′. Done 10:01 / 37:11 / 28:27 / 6:03. The third step showed as a plain "Step" with no target: matching gives up when a step is shorter than planned. Fix: match laps to plan steps in order, allowing short steps (a lap that ends early still takes that step's target); the last lap before a long gap maps to cool-down.
2. **Completed vs plan** (mockup docs/mockups/dur.png): on SubT, TT and long-run days a card at the top shows run time done vs planned and work time done vs planned (reps x/y on rep workouts), with load done vs planned. Each step shows "done / planned" with ✓ when ≥ 90%, else an amber % pill and a thin bar.
3. **Gym session stuck at 0 s / no load:** the activity Hevy made (id 20000000007, no "i" prefix) comes via Strava. intervals.icu keeps Strava activities read-only through its API, so the app's writes fail silently. Fix: on a Hevy day where the only gym activity is a Strava placeholder, create a manual intervals.icu activity "Gym · Isometric" (type WeightTraining, Hevy's start and duration, load 5/10, ratings description, paired with the plan) and hide the Strava placeholder in the app's lists. Log it in Fixed by Training Today; Undo deletes the manual activity. The history fill already skips Strava stubs.
4. **Week won't pass → suggest walks and hikes:** when the outlook is At risk or Won't pass for "too fresh" / low fatigue, and the plan has no room for more running (rest of week is long-run or race only), propose walks or hikes that close the gap (e.g. "Walk 60 min Sun → Form 4 ✓"), allowed on any day including the long-run day, with "Add to intervals.icu" (planned Walk event with HR steps so its load counts) and Undo. Try a walk first (load ~0.3/min), then a hike (~0.5/min), then a combination.
## Post-race week resets the streak (built)
Streaks.kt: only the 3 days after a race are EXEMPT, and a week is skipped only when ≥4 of its days are taper/race/exempt.
A race on a weekend leaves the following week with ≤3 exempt days, so it is judged as a normal week; it fails "too fresh"
and resets the week streak (5 → 0, as on 30 Nov).
Fix: a recovery window after each race (A 7 days, B 5, C 3). A week that overlaps it and fails becomes passed = null:
"Recovery week after <race>: doesn't count, doesn't break the streak". If it passes anyway, it counts as normal.
Same for months: a recovery week isn't one of the month's failed weeks. The outlook line says "Recovery week · streak safe"
instead of "Won't pass". Test: race Sat, the next Mon–Sun is fresh → streak continues, not +1.
## Queued 30 Nov (after 1.187) (built)
1. Run window that has already started is offered from its old start (11:45–14:00 shown at 12:54 after a Sky-now tap).
   Fix: clip a started window to now, rounded up to the next 15 min. Keep it only if what's left is at least the run plus a 30 min
   buffer; otherwise it's "missed" and the next window leads. Same in the headline, chart pills, hour list, notifications and widgets.
   Test: 11:45–14:00 at 12:54 with a 60 min run → dropped (66 min left < 90).
2. Hour-by-hour redesign (mockup scratchpad/mock/hours.png): compact rows on one card instead of big blue tiles.
   Each row: time · icon · condition with a "UV · cloud%" line and a thin cloud bar · temp with feels-like · wind with gusts.
   Windows: green left edge and tint, with a "Window … · passed / from now" label. Past hours faded. "Now" as a red line.
   Rain hours show mm and % in blue. Observed or reported cloud keeps its small "(your report)" note.
3. Sky-now chips: the Cloudy and Partly chips lost their text labels (icon only); show "☁ Cloudy" and "⛅ Partly" like Clear and Rain.

## Queued 30 Nov — notifications (built)
4. Run-window heads-up: add a "start by" time. At most 1h30 left: "67 min left (ends 14:00) · start by 12:55 for your 60 min".
   Start by = window end − run length − ready time (Settings, default 5 min). If it can no longer fit: "Too tight now · next 15:00–20:00"
   (ties in with fix 1). Still once per window.
5. Gym closing heads-up: Settings → Gym gets opening hours per gym (Gym A, Gym B; per weekday) and travel time (default 20 min, editable).
   On a gym day not yet logged in Hevy, notify once when the time left before closing reaches session + travel + 15 min:
   "Gym A closes 21:00 · leave by 20:15 (20 min there + 25 min session)". Uses the gym chosen on the Today card.
   Skipped when the gym is already logged. Category in Settings → Notifications, on by default.

## Queued 30 Nov — gym hours, ordering, motivation (ideas pending user pick) (built)
- Window heads-up re-fires when a shift turns a run from impossible or tight into possible (new or longer window ≥ run + buffer).
- Editable gym hours, kept only on the phone (Settings → Gym → Gyms; the code ships made-up placeholders). Example:
  Gym A: Mon–Thu 06:30–22:30, Fri 06:30–21:00, Sat–Sun 09:00–19:00.
  Break hours: Mon–Fri 07:00–20:00, Sat–Sun 09:00–17:00. Holiday hours: 10:00–15:00.
  Dates, e.g.: 3–5 Mar break; 10 Mar closed; 11 Mar 08:00–12:00.
  A gym-only closure (e.g. "Gym B 2027-03-01..2027-03-20 closed") → auto-pick the other gym and its routine until then.
- Order rule: gym is suggested only after the run is done, or when today's run is impossible (no window, or swapped away).
  No gym nudges while the run is pending.

## Notification plan (approved 30 Nov) — build all (built)
Rules:
- Run first: no gym nudges while today's run is pending, except the early special-day notice below. Gym nudges start when the run is logged,
  or today's run is impossible (no usable window left or swapped away).
- Special days (early closing, holiday hours, closed): notify EARLY in the morning (with the morning summary, ~07:30 or the first notification of
  the day), even if the run isn't done, planning both: "Gym A closes 15:00 today (holiday hours) · run 11:00–12:00 window, then gym by 14:15".
  Closed: "Gym A closed today. Iso session at home, or move gym to tomorrow?"
- Gym hours editable on the phone (see the gym hours section above); a closure of one gym → the other one automatically.
- Window heads-up re-fires when a shift turns a run from impossible or tight into possible.
Gym day: (1) after the run is logged: next gym with weights; (2) closing heads-up with leave-by (travel default 20 min, editable per gym);
(3) last call at the latest feasible time if not logged in Hevy; (4) special-day notices.
Motivation (coach-style, rotating, short): streak at stake; next step on the lift ("hit 5s at 145 → 150 next week"; milestone date);
why-it-matters lines for gym AND running (evidence-based, rotate, no repeats within 2 weeks); back-to-best; wins and milestones;
monthly recap; missed-day recovery with no guilt; learn the usual gym time from Hevy start times and nudge then.
Running (load-focused): Wednesday load pace vs plan; load gap by Friday with a one-tap easy add (existing SwapFlow); fitness trend vs +2..+4 per 4 weeks.
Settings → Notifications reorganised into clear sections with a master toggle each and per-item toggles plus timing where it applies:
  1. Run windows (evening plan, morning, heads-up 1h30, closed/missed, boundary changes, re-fire when possible)
  2. Running load (Wednesday pace, load gap, fitness trend, week outlook/at risk)
  3. Gym (after-run, closing heads-up, last call, special days, travel time, ready time)
  4. Motivation (streak, lift progress, why-it-matters, wins/recaps, missed-day)
  5. Other existing categories (coach, verdict, streak results…)
Keep existing saved choices (same keys). Each toggle has a one-line description; ⓘ shows an example notification.
Tests: rule "run first" gating, special-day early notice, closure parsing for the dated list, re-fire on shift, settings defaults.

Built notes: started windows keep their original span (passed part dotted, usable remainder solid, "missed" when it no longer fits);
missed-run fallbacks (night window, treadmill with leave-by, "then gym after") under Run windows; each gym has its own
(editable) hours; a gym can have a separate "name in notifications" next to its short chip name.

## Backlog: principle lines with substance (queued 1 Dec, not built)
Coaching principles like "consistency beats heroics" are fine when backed by something concrete: a named study, or your own data.
Example with your data: "Consistency beats heroics: your 6 steadiest weeks (load within ±10% of plan) added +5 fitness; your 2 biggest
single weeks were followed by a −8 Form dip and lighter weeks." Or with a study: "Consistency: in Kenneally et al. 2018, ... (verify before use)."
Rules: every principle line carries one number from your history or one cited study (author + year, checked); no bare slogans.
Candidates: consistency vs big weeks (from your weekly loads and fitness changes), easy days protect the hard ones (your SubT rep quality
after easy vs moderate days), sleep and adaptation (your HRV/RHR trend vs load), gym frequency vs lift progress (your e1RM change in
3+/week vs <3/week blocks).
## Queued 2 Dec (not committed, per user) (built)
1. Missed gym sessions roll forward automatically. A planned gym session (iso or compound) not logged by the end of its day moves to
   the next available day, in both the app calendar and intervals.icu (a move, never a delete).
   - "Available" means: no gym session there yet, the gym is open (hours), and for compounds only SubT/TT/long days. An iso can go on any day.
   - When the target day already has an iso, a missed compound replaces that iso (the iso is dropped from that day: the moved compound counts).
     A missed iso sits on the next free day; if the week has none, it's skipped for the week (the gym streak shows it).
   - Runs first: the move never puts gym on a race day or the day before a race.
   - Logged in Fixed by Training Today with Undo (moves back). A notification says "Monday's iso moved to Tuesday".
2. "Couldn't apply: intervals.icu returned HTTP 429" (too many requests). Writes need to pace themselves: retry after the Retry-After
   time with backoff, and space bulk writes (e.g. ≤ 2 requests per second). The applied part is kept and the rest resumes, never half-done
   without saying so.
3. 6-month mix shows Squat 45% (target 50%), Deadlift 18% (25%), Press 18% (15%), Bench 18% (10%) over 11 sessions; the planner should keep
   the ratio closer (pick the lift furthest below its share each time). Check it with the real calendar.
   Extra rules (2 Dec): no compound in the 7 days before a race (iso only); no compound in the 3 days before a planned TT or CPT.
   These apply both to the planner and to roll-forward moves. No gym at all on race day or the day before.

## Queued 3 Dec — power bars on HR-targeted runs (built)
When a run's plan has HR targets only, the app still judges and draws the step bars against power targets derived from the run type
(CP from the day): Easy and long: the target comes from the run's own note (e.g. 60-75%FMP); with no note, the approved Easy band (<75% of CP).
SubT, TT and CPT: their own planned power targets (already exact), never a derived band. A step with both HR and power uses the power.
The HR target stays shown as a second line ("HR 120–145 · in range 82%").
   Power for the bars may sit in bracketed step text, not as an intervals target: e.g. "- 60m 57-75% HR (60-75%FMP)" or
   "(Med Int 91-94%SSp)". The app parses any "a-b%" inside brackets (any label right after %, e.g. %FMP or %SSp, so intervals doesn't read it as a target) as % of CP for that step; it takes precedence over the derived
   run-type band. intervals.icu only uses the HR as the target.
   Bars for all run types (mockup scratchpad/mock/pw.png): one scale per step with NO new reference bands: the background uses the app's approved power bands
   (Easy <75%, Steady 75–88%, SubT 88–98%, Threshold 98–105%, Above CP >105%, same colours as the Power bands card); the step target as a green outline; your average as a white tick; watts above the target edges; HR as a second line.
   Rewrite format (pending "go"): Easy runs split in 2 for out-and-back, e.g. 60m → "2x\n- 30m 57-75% HR (60-75%FMP)".
   Long runs keep their own steady splits; only each step's power target becomes HR + the same power as a note, e.g.
   "- 60m 64-67%" → "- 60m 57-75% HR (64-67%FMP)".
   Correction: only "E-Steady" long runs are converted to HR + %FMP. Other long runs (e.g. alternating miles) keep their power targets untouched.

## Standing rule (3 Dec) (built)
Never change the length of a scheduled workout or its steps when rewriting targets, notes or descriptions (app or by hand).

### Built notes (3 Dec)
- Roll-forward: `GymRoll` (rules) and `GymRollRun` (runs after each gym sync and once a day from the 30-minute gym check). A missed compound that takes
  an iso's day never deletes that iso: it moves to the next free day of the same week, or stays put (two gym events that day) and counts as skipped for the week. A session logged the day before or after counts as logged.
  A missed iso only looks to the end of its own week; a missed compound up to 10 days ahead of today.
- Planner rules (race: none in the 7 days before; TT/CPT: none in the 3 days before; no gym on race day or the day before) are in `Gym.compoundAllowed` /
  `Gym.gymAllowed`, shared by the planner and the roll-forward.
- Lift mix: `Gym.nextLift` takes the lift furthest below its share each time (test: within ±5 points over the plan horizon).
- 429 pacing: `IcuHttp` (every intervals.icu request) + `Pacing` (2 requests/second, Retry-After / backoff, 5 tries). Gym apply, swap apply/undo and the history
  fill keep what was applied and say how far they got; applying again resumes.
- Power bars: `PowerBars` (notes parser, bands, scale, texts), `WorkoutDetail.flattenPlan` (notes / Easy band), `WorkoutActivity.powerBar`.
- Standing rule: `FixWrite.event` refuses a description rewrite on a scheduled run that changes its step count or step lengths (`PowerBars.sameStepLengths`).
  The pending "Rewrite format" (easy runs split in 2, E-Steady to HR + %FMP) is not built: it still waits for "go" and would need that rule's exception for the 60m → 2x 30m split.

## Easy & E-Steady watch target: HR or Power (4 Dec) (built)
Settings → Training targets: "Easy & E-Steady runs: watch target = HR (power as note) | Power (HR as note)", default HR, HR ranges by step role editable,
button "Apply to the next 8 weeks" (confirm dialog with the count), and new Easy / E-Steady events follow the mode automatically (the first sync only notes the
runs already in the plan, so nothing is rewritten without a tap). `RunTargets` (pure converter, exact round trip), `RunTargetsRun` (writes through `FixWrite.event`:
logged, Undo, refused if a step count or length would change). Only runs named Easy / E-Steady; "(double)" and "Added by Training Today" runs are left alone.
HR mode: "- 30m 59-64.5% HR (61-65%FMP) press lap". Power mode: "- 30m 61-65% (59-64.5%HRn) press lap" (the HRn note is not read as power).
## Queued 3 Dec (after 1.206) (built: 1 roles from planned steps, 2 load row, 3 walking timeline, 4 original step-bar style)
1. "60m 125bpm builders" (10 × (5′ + 30″), HR targets, no %FMP notes) showed "Work (20 × 5′) · 16/20 reps". Cause: with power bars, an HR-only
   step with no note gets the Easy band as its target, so the 30″ recoveries also count as work steps. Fix: inside a repeat, the short or
   lower-HR step is recovery (keep the plan's own work/recovery roles; the Easy band only fills in a target, it never makes a step "work").
   Also count reps per work step (10, not 20) and label the strip "Work (10 × 5′)". Test with this exact description.
2. Completed vs plan: give load its own row with a bar, like Run and Work ("Load 29 of 31 · 94%"), instead of only the footnote.
3. Summary card: replace the line "Min values leave out 5:36 of walking or stops (slower than 10:00 /km)" with a visual: a thin full-width
   timeline bar of the run where walking/stopped stretches are shaded grey (running in the normal colour), with a small "5:36 walking/stops"
   label. The ⓘ keeps the explanation (min values leave these out; slower than 10:00 /km).
4. PRIORITY: restore the original step-bar style (as before 1.206: thin bar, target range as the bright segment with its two watt ticks,
   white tick for your average, bar colour by verdict: green in range, amber under/over; "205 W · in range" on the right). 1.206 replaced it
   with an outline box over band colours, which the user didn't want. Keep the new data (power targets from %FMP notes / Easy band) but draw
   them in the original style. Remove the band-colour background and the outline box. Same for the rep strip (unchanged) and the work-average bar.
   Note the 30″ recoveries currently show as "Work 2/4/…": covered by item 1.
   Reference for item 4: the step-bar drawing in WorkoutActivity.kt as of commit 5a8d1bc (before 3430043). Restore that exact drawing code
   for step bars and the work-average bar; only feed it the new targets.
   Rule from the user (3 Dec): work steps are defined by reading the planned workout steps, never guessed from what was run or from the
   fallback power band. Read, in this order: the Warmup/Cooldown sections and warmup/cooldown flags; the step's own label text
   (e.g. "Med Int", "rep", "recovery", "rest"); then, inside a repeat, the planned targets exactly as written (the higher planned target is the work step,
   the lower is recovery). The Easy band fallback or %FMP note never changes a step's role.
   Exception (user, 3 Dec): in progression workouts, alternating miles, E-Steady/Steady blocks and easy out-and-back, every step between
   warmup and cooldown is work; nothing there is recovery, whatever the targets. Identify these by the workout name (Easy, E-Steady,
   Steady, Long, Progression, alternating/alt miles) and by the plan having no repeat block. The higher/lower rule applies only inside
   interval repeats (e.g. "10x" with a 5′ step and a 30″ step).

### Built notes (queued after 1.206)
- Roles: `WorkoutDetail.Roles` + `PowerBars.DescStep` (label, Warmup/Cooldown section). Runs on the workout page only: warm-up/cool-down, then the step's own label
  (`PowerBars.labelRole`), then inside a repeat the higher written target is work and the lower recovery; easy/steady/long/progression/alt-miles names and
  plans with no repeat block are all work. The Easy band / note only fills targets. Tests: `RolesTest`.
- Bars: `powerBar` (band colours + outline box) removed; `targetBar` of 5a8d1bc draws every step and the work average, fed with the derived targets.
- Load has its own row in Completed vs plan; the summary card shows a walking/stops timeline (`Detail.stopBins`) with the explanation behind the ⓘ.

## Queued 3 Dec — gym bars are weight vs weight target (not RPE) (built)
Agreed design (gymd mockup): every exercise has a WEIGHT target from history, and the visual bar is weight against that target.
- Target per exercise: compound = TM-based working weight (existing). Iso/accessory = the double-progression target from Hevy history
  (last work weight, +1 increment when both sets hit 12 at RPE ≤ 8, hold otherwise). When this exercise has no history, derive it from
  the closest exercise you've done (same machine family / muscle) or your e1RM; label it "estimated". Range = target −5 lb .. target.
- Bar: weight avg (white tick) and max (▲) against the target range, green in range, amber under, red over; weights at the ends.
- RPE stays as text only on the row ("RPE avg 8.5 · max 9 · hard", 7* when not logged); no RPE bar.
- Holds (1 rep) keep "holds ✓" text, not judged.
Example (Wed 2 Dec): Lat Pulldown 2×12 target 100 lb, did avg 110 / max 120 → bar shows over (above range), RPE text "8.5 / 9 hard".

## Queued 4 Dec — gym heart rate is missing (built)
The gym page reads heart rate only from the intervals.icu activity's stream (GymDetailActivity ~235, GymIcu.heartRate). For Hevy sessions
that activity is either the Strava copy (intervals.icu serves no Strava data through its API) or the manual activity the app created
(no stream), so it always says "No heart-rate data", although Hevy shows avg 105 bpm (Wed 2 Dec).
Fix, in order of preference:
1. Health Connect: read heart-rate samples for the Hevy session's start–end window (needs the Health Connect HR read permission,
   asked once on the Gym page). Hevy and the watch both write HR there.
2. Hevy's own workout data, if its API exposes heart rate for the workout (check the workout JSON).
3. Otherwise an intervals.icu activity from the watch overlapping the session (Garmin strength activity).
Show the source ("HR from Health Connect"). When nothing exists, say why ("Hevy's heart rate isn't shared with other apps").
Also put the session's avg HR on the manual intervals.icu activity's description.

## Queued 4 Dec — progression rules per exercise (user's choices) (built)
- Big leg machines (leg extension, leg curl, glute drive): RIR table on the last work set vs target RIR 2 (RPE 8):
  RIR 3 → +1 step, RIR 4+ → +2 steps, RIR ≤ 2 → same weight.
- Small / core exercises (calves, hip ab/adduction, crunch, curls, triceps, and other accessories): double progression — stay on the
  weight until every work set reaches 10 reps (top target = 10, not 12); then +1 step, or +2 steps if the last set was RIR 3+ (RPE ≤ 7).
- Rep ranges otherwise learned from each exercise's history; RPE missing = 7 (as now).
- Step size = the smallest weight jump logged on that machine (default 5 lb).
- Never step down automatically. If the user lifts less, that becomes the new target; the app only notes it.
- Compounds keep their SBS training-max rules. Holds (1-rep) are not progressed.
- When RPE isn't logged on the last work set, every exercise (including the big leg machines) falls back to double progression
  (all work sets at 10 reps → +1 step); the "assume RPE 7" rule is not used for progression decisions.

## Queued 4 Dec — set roles and compound push rules (user-approved with corrections) (built)
Set roles (all exercises, when Hevy doesn't mark them):
- Warm-up: marked warm-up in Hevy, or RPE ≤ 6.5, or (no RPE, at the start of the exercise, under 85% of that day's top multi-rep weight).
- Work: every other set. That includes 1–2 rep sets: a heavy single/double at RPE 8+ on a compound is a work/top set, and isometric holds
  are work too, with their own weight target (the hold target from history, lower than the rep-set target). Holds are judged against the
  hold target; rep sets against the rep target.
- Back-off/drop sets after the work sets count as work for the session average; progression uses the sets at the top weight.
Compounds (push mode):
- e1RM from every work/top set (reps + RPE, Tuchscherer chart); a heavy double at RPE 10 at a new weight is progress.
- Training max only goes up: when a session's e1RM implies a higher TM (TM = 90% of e1RM), it rises to that; a bad day repeats the weight.
- No RPE: all planned reps at the planned weight → +5 lb (deadlift +10 while under 200×5); missed reps → repeat.
- Each compound day plans a top set after the work sets, e.g. "3×5 @ 145, then 1 top double @ 160, RPE 9–10".
- No automatic deloads and no 8-week / RPE 9+ rule: a lighter week is only ever suggested, by the signals in the next section.

## Queued 4 Dec — lighter gym week, holistic (replaces the "8 weeks / 40% RPE 9+" idea) (built)
Lifting signals (from Hevy): (1) a compound's e1RM flat or down over its last 3 sessions; (2) same weight × reps logged ≥ 1 RPE higher than
last time, on 2 lifts within 2 weeks; (3) planned reps missed on the same lift twice running. Suggest a lighter week on (1), or on (2)+(3).
Running signals (personal): Form below −10 for 2+ days in a row; a week planned at ≥ 115% of the last 4 weeks' average load;
ATL ≥ 1.3 × CTL on 2 days in the same week. Any one suggests the lighter gym week.
Timing: merge with what's coming in running: the week before an A/B race, the 3 days before a TT/CPT, a planned running recovery/taper
week (within 2 weeks), else next week. No signals → no deload, however long it's been. Low running load (Form > +5, no race/TT within
10 days) → suggest a compound top-set day instead.
Lighter week: compounds 2×3 at ~80% TM, no top set; isos same weights, 1 work set; gym load in intervals.icu lowered to match.
Card shows the exact evidence and dates, e.g. "Squat e1RM flat 3 sessions (180, 179, 180) · 150×5 RPE 8 → 9 · race Dec 21 → lighter week
Dec 14–20", with Apply / Keep; nothing changes without Apply; Undo restores.

### Built notes (gym, 4 Dec)
- Rules in `GymRules` (set roles, progression, targets, weight verdict), `GymDeload` (lighter-week signals and timing), tests in `GymRulesTest`.
- Roles: a low-RPE set (6.5 or lower) is a warm-up only when a harder set follows it, so a last set at RPE 6 stays work and can read as RIR 4. A step up on a small
  exercise needs 2+ sets at the top weight (a 1-set lighter-week session never steps).
- Compound push mode: TM = 90% of the best e1RM from sets with a logged RPE (only up); no RPE on the planned sets: all planned reps = +5 lb on the TM (deadlift +10
  while the planned weight is under 200), else repeat. Top double = weight for 2 reps at RPE 9 from the e1RM implied by the TM (shown in plan, Hevy routine, event text).
  The old "8 weeks / 40% RPE 9+" bullet is replaced by the lighter-week section; there is no automatic deload.
- Heart rate: Health Connect (READ_HEART_RATE, asked once on the Gym page, or from the HR card), then Hevy JSON (avg_heart_rate / heart_rate samples when present), then an
  overlapping intervals.icu activity. Avg HR goes onto the app's manual activity description through FixWrite (Undo in the change history).
- Lighter week: one card (evidence with dates, Apply / Keep). Apply renames the week's events through GymFlow (history + Undo); the week is remembered in prefs so later plan
  text stays light until Undo. Low running load with no signals suggests a compound top-set day instead.

## Queued 5 Dec — gym page around progressive overload (mockup docs/mockups/gym-overload.png) (built)
Replaces the weight-vs-range bars on the gym detail page (built 4 Dec).
1. Today card: "N of M exercises overloaded" (heavier or more reps than last time at RPE ≤ cap, or RPE not logged), today's volume
   (sets × reps × weight, work sets only) vs last time, counts "work sets · warm-ups · iso holds ◆", and two lines over the last 8 sessions:
   volume and work sets.
2. Each exercise: a line of the top work-set weight over recent sessions; today's dot drawn on whiskers showing today's expected range
   (from the progression rules); dot colour: green = at/above range with RPE ≤ cap (or not logged); amber = heavier but RPE over cap;
   grey = held/in range. Under it, set tiles: grey = warm-up, coloured = work set (same colours), purple ◆ = iso hold (no range, no bar).
   One-line verdict + next step ("↑ +15 lb · overload ✓ · next 110"). Being over target is never bad by itself.
3. Trends card: weekly and monthly bars with chips Volume / Work sets / Iso holds.
4. Muscle groups card (monthly): work sets per week per group vs an aim (editable in Settings → Gym, sensible defaults), lagging group in
   red with a concrete fix. Exercise → muscle group mapping from Hevy exercise templates (primary muscle), else a built-in table.
5. HR fix: the watch-activity fallback must only use strength/gym-type activities overlapping ≥ 50% of the Hevy window — never walks/runs
   (it took "Town A Walking" 20:22–20:28 after the 19:47–20:11 gym on 3 Dec).

### Built notes (gym, 5 Dec)
- Logic in `GymOverload` (pure, tested in `GymOverloadTest`), views in `GymOverloadViews` (Canvas views + `GymOverloadUi`); the old weight-vs-range bars on the gym detail page are gone.
- Expected range per exercise = last time's top work weight up to the target from `GymRules` (compounds: the planned weight). Dot: green = heavier and at/above the range with the top set at RPE 8.5 or
  easier (compounds 9.5) or no RPE; amber = heavier but RPE over that; grey = held, lighter or inside the range. "Overloaded" = heavier or more reps than last time and not amber.
  Tiles: grey warm-up, coloured work set (grey when the exercise was held), purple diamond hold. Exercises with only holds, or no earlier session, get no range.
- Muscle groups: last full month until the 14th, then the month so far; Hevy template `primary_muscle_group` (cached a week in gym_muscles.json, fetched on sync) else the built-in table;
  arms are not counted. Aims in Settings → Gym (defaults 14/12/8/8/10/8/6/6). Green from 75% of the aim, amber from 50%, red under half; lagging = lowest group under 75%, fix = sets per session to reach 75% of the aim.
- HR fix: `GymHr.watchCandidates` accepts only done strength / gym-type activities with a known start that cover at least 50% of the Hevy window; walks, runs and anything without a start time are never used.

## Queued 5 Dec — gym page feedback on 1.222 (items 1-6 built, unverified; 7 not)
1. Today chart: not fixed to 8 sessions. Range chips like the Fitness chart (8 sessions · 4 wk · 3 mo · 6 mo · 1 yr · All) and swipe back in time. Dates as "Nov 7"/"Dec 4" (month shown at month changes), not bare day numbers.
2. Trends bars: weekly and monthly scroll back (swipe), window chips, and a trend line on top (4-week rolling average on weekly, 3-month on monthly) plus a dashed overall-average line.
3. Verbose footnotes out (whisker legend, "December so far … tap a chip", muscle explainer) → behind ⓘ only. Keep the per-exercise verdict lines (user likes those).
4. Muscle groups: count all sets. Stacked bar: work sets solid, iso holds lighter, warm-ups faint; total vs aim. Add Biceps / Triceps rows (all exercises mapped). Month scrollable (‹ Nov ›).
5. Never step down: a lighter top set never becomes "the new target" (Back Extension 295 vs 305 → target stays 305).
6. Lighter-week card: lifting signals only from lifts with a session in the last 28 days. A compound not done for 21+ days → push heavy instead ("Squat last done N weeks ago: go for a heavy double"), never a deload from stale sessions.
7. (built 6 Dec) Notifications must agree with the Week card: "Week at risk" re-checks WeekOutlook at send time and never fires when the card says On track; the Friday "N load short of plan" says whether the streak is still safe ("· streak still safe").

## Idea 5 Dec — "what if I miss it" swipe pages on the Fitness chart (mockup docs/mockups/whatif.png, whatif2.png; built 6 Dec: WhatIf.kt / WhatIfUi.kt / WhatIfCharts.kt, Settings → What-if pages; swipe left on the Today chart)
Swipe pages: As planned → Skip today's run → Miss next N days → Skip the double's 2nd run → Skip long run → Compare (Fitness lost vs plan per day). Each page: dashed what-if vs solid plan, Fitness and Form on TT/race day, this week's streak, days to get back on the plan line, and the cheapest "move it instead" fix. Settings: which pages, N, horizon (2 wk / next TT-race / A race / 6 wk), which numbers. Projection only, never writes.

## Queued 6 Dec — compounds re-plan dynamically (built, unverified)
Bug seen: last compound weeks ago, today is a SubT day, yet gym = Isometric because the converted "Gym · Compound · Squat" event on Tue 8 is treated as fixed and blocks every day within 7 days of it. Also planCompounds never sees past compounds (fixed is filtered to >= today), so spacing is only judged against future events.
- Future compound events are no longer fixed: re-planned every day from the last *done* compound (Hevy) plus the run calendar.
- Overdue (no compound for 9+ days): the first eligible hard-run day (SubT/TT/Long, race rules allowed) becomes compound, today included. The later one turns iso (or moves) so 7-day spacing holds.
- The compound follows its hard run: run missed or moved to tomorrow → compound moves with it; run done → compound stays.
- intervals.icu: app shows the new plan at once; calendar renames (today's iso → Compound · Squat, Tue 8 → Isometric) only on Apply (Undo available), per the write rules.
- Gym-today notification and Today card use the re-planned session ("Compound · Squat today, last squat 5 wk ago").
- 6 Dec update (mockup docs/mockups/whatif2.png): page 1 = today's chart unchanged; page 2 As planned shows plan with doubles vs without doubles (2nd runs dropped) + "you did X of last N planned doubles"; every page keeps the 2×2 boxes (Fitness on TT, Form on TT day, streak, Fitness at taper) plus Short term and Long term cards.

## Ready 6 Dec — gym duplicates (code committed, not built)
The app added "Gym · Isometric" copies next to the real session from Hevy (with HR load). Now: never adds a copy when a real gym activity (duration + load, any source) is there, waits 3 h after the workout before adding one, and removes its own earlier copies on days with a real session (logged in Changes).

## Queued 6 Dec — feedback on 1.225 what-if pages (code committed, not built)
Built: page buttons above the card (Now · Plan · Skip next · Miss N …); what-if chart = Fitness only, about a week back then ahead, y zoomed, plan faint solid, what-if dashed, gap shaded; one plain consequence line ("−5.3 Fitness by Wed · back on plan in 21 days · streak at risk"); subtitle "3 runs + 2 gym · −237 load"; doubles page reads the day after the first double; dotted amber "Min" Fitness line on page 1 (in the app) and a MIN column after Form in the scrub; scrub date on the card title line on page 1 and on its own line on the what-if pages; what-if pages use page 1 sizes (9 / 24 / 10 sp); what-if chart and the long-term chart are scrubbable. Dots stay as an extra.
1. Swiping is hard: add small page buttons/chips above the chart card (Now · Plan · Skip today · Miss 3 · Double …); swipe stays as an extra.
2. What-if pages: future-focused. Show ~1 week of past, the rest ahead. Fitness only on the what-if chart, y zoomed to the Fitness range (granularity), plan faint vs what-if dashed + gap shaded. Consequence first and plain (e.g. "−5.3 Fitness by Wed · back on plan in N days · streak at risk").
3. Subtitle short: "3 runs + 2 gym · −237 load" instead of every session name (no cut-off names). Doubles page: numbers at the day after the double, not "tomorrow" (±0.0 is meaningless).
4. Page 1 (the existing chart, otherwise unchanged): thin dotted "Min" Fitness line = plan without doubles' 2nd runs and with one easy run missed every week. Scrub readout shows Min after Form.
5. Scrub readout: the date gets its own line/slot (above the numbers), never squeezed next to Fitness or truncated ("60 Tue 8 Dec · pl…"); nothing overlaps.
6. Same text sizes as page 1 on every page (what-if numbers were bigger). Consistent design.
7. Every chart scrubbable (what-if pages and the long-term mini chart too).

## Ready 6 Dec — work steps anchored on exact length (code committed, not built)
Steps page counted the 8:29 warm-up lap as Work 1 (loose length match). Now reps are found first as laps of their exact planned length (±3 % / 10 s); laps before = warm-up (split laps fine), between = recovery (a long 3:03 rest is still the recovery), after = cool-down. A rep cut short falls back to the old matching.

## Ready 6 Dec — gym sessions named from Hevy (code committed, not built)
Done list said "Gym · Isometric" for today's squat session (name came from the plan event). Now the name and load come from what Hevy logged: compound work sets (squat/deadlift/press/bench) → "Gym · Compound · Squat", iso-only → Isometric. Load always stays intervals.icu's own (HR load from Hevy); 5/10 only on the app's manual copies (no HR) and on sessions with no load. Misnamed ones renamed (logged, undoable).

## Queued 6 Dec — lighter-week card makes sense or stays away (code committed, not built)
Built: no card unless a compound lift sits in the window (iso-only windows, e.g. the 3 days before a TT, give nothing); running signals only for the lighter week or the week before it, against an average that skips race and recovery weeks; Why / When / What lines, numbers behind an ⓘ tap; Keep plan is remembered for the whole week (key lightweek|Monday).
Seen: "Lighter gym week Dec 16–18?" because this week's plan is 153 % of a 4-week average — but (a) Dec 16–18 already has no compounds (3 days before the TT on Dec 19), so "compounds 2×3 at 80 %" can't happen there; (b) this week's load says nothing about Dec 16–18; (c) 4-week average dragged down by the post-race weeks; (d) wall of text.
- Card only when something would really change: never propose compounds inside a no-compound window; nothing to change → no card.
- Running signal must be about the lighter week or the week right before it, against a 4-week average that skips race/recovery weeks.
- Plain three lines: Why (one reason, plain: "your running load is up 50 % this week") · When · What changes (per day). Numbers/evidence behind ⓘ.
- "Keep plan" remembered for that week.
- 6 Dec, after checking Strava: every Hevy session reaches intervals.icu through Strava with heart rate (Dec 2–5 all did: relative effort 2/3/1/5; Dec 5 shows load 8 in intervals.icu). The API shows those as empty stubs, so the app's copies (load 5 each) were double counting. Now: no more copies; every app-made copy on a day with a Strava gym activity is removed; the Strava session shows in the app with Hevy's name and duration (its load isn't readable through the API but counts in Fitness).

## Ready 6 Dec — gym copies kept with load 0 (replaces "remove the app's copies")
- Hevy's session reaches intervals.icu through Strava with the heart-rate load, but Strava activities can't be paired with the plan through the API.
- So the app keeps a copy for each Strava gym session: same start time, Hevy's name and ratings, **load 0**, paired with the planned session so it shows as done.
- Nothing ever puts a load on a copy (gym link fixes, planned-load copy, renames); a copy found with a load is set back to 0 (logged).
- Dec 2–5 copies were recreated this way by hand on 6 Dec (i100000001, i100000002, i100000003, i100000004).
- Built 6 Dec with lap anchoring, gym naming from Hevy and load-preserving renames.
- Built 6 Dec: what-if feedback on 1.225 and the lighter-week card rethink.

## Ready 7 Dec — the plan line is intervals.icu's own
- Future Fitness / Fatigue come from intervals.icu (wellness for future dates: what its fitness chart draws), not the app's sum of planned loads.
- intervals.icu counts ~2.5 less load on some days (gym) and feeds Fatigue its own load; the app was up to ~1 Fitness and ~3 Fatigue higher by January.
- What-if pages play changes against that line (Fatigue uses intervals.icu's Fatigue load). The app only continues the line past the last day intervals.icu returns.
- Next: exact messaging on the what-if pages (dated "Fitness X, planned Y" lines) — waiting on the user's answers.
- Built 7 Dec: intervals.icu plan line, dated what-if lines, arrows, Min, Time/Distance charts.
- Built 7 Dec: intervals.icu values and conventions everywhere (Form %, daily/weekly totals, ramp, eFTP, gym loads, streaks re-judged).

## Queued 7 Dec — Today's call works from yesterday's Form (built in 1.233)
- The whole Today's call card (headline, reasons, "Why this call?", coach text) uses the PREVIOUS day's end-of-day Form, Fitness and Fatigue from intervals.icu: today's own Form only exists once today's workout is done.
- Shown on the card as yesterday's Form, e.g. "Form −2% (Sun)". On 7 Dec the card said +4% (today with nothing done yet); yesterday ended at −1.1% exact, and intervals.icu shows −2% for that week (it works from the whole-number Fitness 57 and Fatigue 58: −1/57 = −1.75% → −2%). Match intervals.icu's figure: Form % from the whole-number Fitness and Fatigue, as intervals.icu displays it (check on a second day).
- Extra warning only: if today's planned sessions would take end-of-today Form into a risky zone (High risk, or the user's own limits), add one flag line, e.g. "Today's plan takes Form to −32% (High risk)". The recommendation itself still comes from yesterday.
- The Fitness chart and its readout below stay on the current day.

## Queued 7 Dec — "This week" chart always shows some history (built in 1.233)
- Today the "This week" period shows last Sunday → today + plan through next Sunday (since f567a1a). On a Monday that is one day of history and 13 of plan: the history the user relies on disappears early in the week.
- Fix: history = at least the last 7 days (or since last Sunday, whichever is longer); plan through next Sunday as now. Same graphic, colours, readout and Min line; only the start date moves. Same rule on the home-screen widget.

## Queued 7 Dec — Form is fetched, never calculated (built in 1.233)
- intervals.icu supplies Form: `GET /athlete/0/athlete-summary?start=D&end=D` → `form` (and `fitness`, `fatigue`, `rampRate`) as of day D. Checked: Sun 6 Dec form −0.612 (= its fitness 57.068 − fatigue 57.680), Thu 3 Dec +5.80; today returns nothing until intervals.icu has the day.
- Use that `form` everywhere a past/actual Form is shown or judged (Today's call = yesterday's, streak weeks = Sunday's / each day's, readouts, coach). No app subtraction for actual days.
- The % is not in the API: intervals.icu's web page converts on screen (week #49 shows −2% = (57 − 58)/57 from the whole numbers). The app shows the % the same way from the fetched values, verified against the web page on a second day before relying on it.
- Future days (plan line, what-if) have no Form in the API: those come from intervals.icu's projected fitness/fatigue (already fetched) and are the only place the app combines them.

## Queued 7 Dec — what-if scrub shows both lines and the difference (built in 1.233)
- Today the scrub readout shows only the what-if value with a bare delta ("Fitness 55.9 −2.7"): the plan value is missing and nothing says which is which.
- New readout for the scrubbed date, a small table, labels in the line colours (yellow what if, blue plan):
      Sat 19 Dec          What if   Plan   Difference
      Fitness              55.9     58.6     −2.7
      Fatigue              59.4     63.7     −4.3
      Form                 −6%      −8%      +2%
- Form difference in the same unit as Form (% points when Form is shown in %); today it mixes "−6%" with "+2.3" points.
- The two dots on the chart at the scrubbed date stay (yellow on what if, blue on plan). Lifting the finger returns to the day after the change.
- Same text sizes as page 1's readout.

## Queued 7 Dec — second week after an A race: relaxed criteria, not a skip (built in 1.233)
- Week 1 after the race (7-day A-race recovery window): unchanged — a fail doesn't count and doesn't break the streak.
- Week 2 (days 8–14 after an A race): judged, and a pass counts, but with relaxed limits:
  - (user: "not that relaxed — I want to be building fitness after a race, but I'm also fresh, so account for that")
  - calibrated on one example week after an A race as the borderline pass ("just enough"):
  - average Form at most +12% (that week +11%); lower limit unchanged (−10%)
  - average Fatigue ÷ Fitness at least 87% (that week 88%)
  - a pass within 2 points of any limit is labelled "Pass, borderline" with the margins, e.g. "Form +11% (limit +12%) · Fatigue 88% (limit 87%)"
  - NEW, building: Fitness must rise over the week (Sunday's Fitness above the previous Sunday's)
  - exit Fitness floor and exit Form in the Grey zone unchanged: by Sunday back in normal training
- Labelled "2nd week after <race> (relaxed)" with the relaxed limits in the reasons.
- Check: the example week passes.
- Reason wording everywhere: the value and the zone, e.g. "Average Form +11% (Grey zone is −10% to +5%)", not "11% outside Grey".
- All past weeks re-judged with this rule.

## Queued 7 Dec: notifications follow the same rules (built in 1.233)

- **Hold / today's call notification:** use yesterday's end-of-day Form from intervals (the same rule as the Today's call card), shown the way intervals shows it (Sun 6 Dec: −2%, not today's +4%). Same for widgets.
- **Fitness trend notification:** the 28-day change must apply the race rules used by streaks. When the window covers an A/B/C race's taper or recovery, don't call it "slipping": say the window includes the race (e.g. "Fitness −3.8 since 9 Nov, through the Town A Half taper and recovery: expected") or measure from the end of recovery. Numbers stay intervals' own (wellness ctl).
- Every notification text uses the same rules, zones and numbers as the app cards; nothing computed separately.

## Built 8 Dec — Build page: mileage steps (miles or %), suggested ramp, push adds only, review then remove
- New chip **Build** on the Week tab (Week · Month · Build · 3 months). Grow weekly running miles from "your week now" = the planned run week as written on intervals.icu for the next normal week (race and lighter weeks skipped).
- Setup: Grow by Miles or %. Miles: target miles. %: +10/+20/+30/+40% quick picks (each with resulting miles and km) or a custom %. Each step (default +5%), hold each step (default 4 weeks), a lighter week between steps (at the previous step's level), long-run cap (default 2h20), one run a day (a second run is never added). Miles always show km in brackets: "60 mi (97 km)".
- Suggested ramp: steps and end date for the chosen total; the fastest ramp that keeps the 28-day Fitness change within +2…+4 (Fitness τ42 / Fatigue τ7 on top of intervals.icu's own projected line, the same simulation the what-if pages use); the biggest step held before (largest rise in the 4-week average of weekly run miles that held 3 weeks). Amber warnings: faster than the fastest safe ramp, bigger than the biggest held step, a total above the peak week with no lighter weeks.
- Weekly miles chart: recent weeks, then the plan; dashed this year's average and peak; the chosen step highlighted. Step rows: "+5% · from 15 Feb   56 mi (90 km) · 10h04".
- Estimates come from the last ~6 months: pace and load per minute for easy, E-Steady and long runs; SubT rep pace per rep length (3′/6′/10′) from the work laps (whole-session average if there are none), rep load per minute = (session load − easy rate × non-rep minutes) / rep minutes. Warm-up, cool-down and recoveries count at easy rates.
- Added time is only easy time: easy days first (shortest first, up to 1h30), then the E-Steady day, then extra easy cool-down on SubT days (up to +20m); long runs never touched, never above the cap, never a new run, reps and power bands never changed by the distribution.
- Tune a step: day-by-day bars (current vs new, added time dashed); tap a day for −5m / +5m, move the added time to another day; on SubT days rep count and rep length (bands unchanged; miles, time and load recompute at rep pace). Tiles: Miles (km), Time, Run load, Fitness in 6 weeks vs plan, Form zone (intervals.icu zones, % or points per the athlete setting), Long run vs cap.
- **Push to intervals** only on an explicit tap plus a confirm dialog, and it only adds: new planned runs (category WORKOUT) for the step's weeks, each a copy of the original (name, type, description or workout_doc) with the added minutes in the cool-down / easy step (or the tuned reps). Only days whose time changes get a new session; weeks with no plan on intervals get nothing. Nothing existing is modified or deleted. Created event ids, and which original each replaces, are saved in the app's preferences (app-created).
- **Review** after a push: amber banner "N new sessions added · N old ones still on intervals. Until you remove them, the plan counts both. Charts here count only the new ones." A checklist of only the replaced originals (one per day), all ticked, untick any. Buttons: "Remove N ticked from intervals" (confirm, deletes only ticked originals), "Keep both for now", "Undo push · deletes only the N new ones" (deletes only the app-created ids). While a push is pending review the app's own planned totals, charts and notifications leave out the replaced originals (snapshot week / ahead / planned loads and the Week range).
- Known limit: intervals.icu's own projected Fitness line counts both old and new sessions until the originals are removed.

## Ready 8 Dec — notifications staggered (code committed, not built)
- Time-dependent notices go out at once: run windows and swap prompts, gym hours (special day, gym after the run, closing, last call, usual time), today's workout, the morning call, tap results and anything with an action button.
- Everything else is queued (NotifyQueue): at most two in any 10 minutes, queued ones at least 20 minutes apart and 10 minutes clear of a time-dependent one. A newer notice with the same id replaces the queued one; a queued notice from an earlier day is dropped.

## Ready 9 Dec — undone bike removed at 7pm (code committed, not built)
- Asked for by the athlete: at 19:00, if today's planned bike (Ride) has not been done and no ride was recorded today, it is deleted from intervals.icu so the plan stops counting it. Only today's planned, unpaired Ride events.
- The notice "Bike removed: not done by 7pm" has a Restore button that re-creates the deleted event(s) the same day.

## Ready 9 Dec — Undo on every notice about an intervals.icu change (code committed, not built)
- Every change the app makes to intervals.icu on its own now comes with a notice and an Undo button (IcuUndo): gym moved, the one-tap easy-run add, the 7pm bike removal (Restore), and one notice per background run for automatic run-side changes (run targets, run rating) that change load, time, date or type. Gym fixes, renames, pairing, planned-load copies, Hevy and training max stay silent (still undoable from the change log). Undo puts the previous values back via the change log; a result notice says what was undone. Renames, descriptions and pairing alone get no notice (still undoable from the change log).

## Ready 9 Dec — intervals.icu's per-sport weighting; gym copies no longer doubled (code committed, not built)
- The app reads the athlete setting `icu_type_settings` (ctlFactor / atlFactor per sport) and uses it wherever it plays loads forward:
  projections, What-if, the Week card, end-of-today Form, the Build simulations.
- intervals.icu's day and week Load (athlete-summary) is the Fitness-weighted load. The app's Load totals now weight every session the same way.
- Today's intervals.icu row already counts today's planned sessions. They are no longer added a second time.
- Cause of the doubled gym load: the Strava gym session's hidden load was worked out against unweighted loads, so it came out as 0.
  The app then took that as "no heart rate" and put the planned load on the copy.
  The hidden load is now worked out from the weighted totals, so the copy stays at 0.
- Checked 9 Dec against intervals.icu: Form % uses the whole-number Fitness and Fatigue (Tue 8 Dec: 57 / 59 → −4%), as the readout does.

## Ready 9 Dec — Build: runs options (doubles, extra days) and the Fitness view (code committed, not built)
- Runs setting on the Build page is now a real choice: One a day (as before), a double once a week, doubles twice a week, six or seven days (only counts above the week's run days). Second runs and added-day runs are easy, 30 m (less while a step's increase is small), at the week's own easy band; never on the long-run, SubT or E-Steady day, and not the day before the long run unless nothing else is free. They take part of each step's increase, so the other runs grow less; the long run keeps the cap. Day bars show a double as two stacked parts.
- Push adds a second run as its own new event (evening, 18:00; an added day at the easy runs' usual time), named like "30m Easy (2nd)"; nothing existing is replaced for it, and Undo removes it with the rest.
- New Fitness card: Fitness / Fatigue / Form over the whole ramp plus four weeks (the plan as it is as a dashed Fitness line, step starts and the A race marked), end-of-step Fitness, Fatigue, Form and weekly Load in each step row, race-morning Fitness / Form for the next A race against the plan, and a "Compare runs" table (Fitness vs plan at the end, biggest 28-day rise, Form of the last week); tap a row to pick it.
- "Biggest step you've held" now counts only steps that started from a normal week (4-week average at least 60% of the week now) and is hidden when there is none: a comeback from very low mileage no longer shows as +351%.
- Setup saves the Runs choice (older saved setups load as One a day). The ramp chart adds the run load of each step's plan (added minutes and second runs) to the plan's own loads; the existing safe-ramp advice is unchanged.
- Build 9 Dec: runs options and Fitness view.

## Ready 9 Dec — Build: start date; suggestions keep Form in the grey zone (code committed, not built)
- New "Start" row on the Build setup card: step 1 can start on any Monday from the week after the week now up to 16 weeks later (e.g. Mon 4 Jan for a 3–13 Mar trip). "Now" (the week as written) lasts until then; the steps, lighter weeks, chart bars, step markers, Fitness simulation, push dates and advice all follow. A saved start that is in the past or earlier than that falls back to the default; older saved setups load as before.
- "Fastest that keeps Fitness within +2…+4 per 28 days and Form in the grey zone": a hold now also has to keep shown Form (whole-number rule) within −10…+5 on every day from step 1 through the ramp's last day (the four weeks after are not counted; days before the start are the plan as written). If no hold up to 8 weeks does, the line says so and suggests smaller steps.
- Your own setup: an amber "⚠ Form leaves the grey zone: −14% on Sun 17 Jan" warning (first date and value) in the Suggested ramp card; in Compare runs the Form value turns amber with the same warning under that row.
- Build 9 Dec: start date and grey-zone check.
- Build 9 Dec (2): start date, grey-zone rule, day plan opens by default.

## Ready 10 Dec — remove a planned session from Today (code committed, not built)
- Tap a planned, not-done session on the Today card: "Remove from intervals.icu?" → removed, with Undo (event saved first and put back as it was).

## Ready 10 Dec — recovery steps de-emphasised on the workout page (code committed, not built)
- Recoveries between work steps: one dim line ("0:30 recovery · 144 W"), no band and no over/under colours.

## Ready 10 Dec — workout steps: kinds from the plan; long-press to mark a step (code committed, not built)
- Step kinds now come from the paired planned workout first: the done laps are matched to the planned steps in order (repeats expanded), and each takes its plan kind. Inside a repeat block the higher target is work and the lower is recovery (even when the recovery is close to the work power); warm-up / cool-down flags, an easy or ramped first step before the main set, the last easy step after it, and plan text cues ("warm", "cool", "rec", "easy", "test") are read. The guesses from the lap's power and interval type are used only when there is no plan, or when no lap could be matched to the plan. Work numbering, the step strip, the work summary, Zones and the coach text all use these kinds. The Debug log shows how the kinds were decided.
- Long-press any step row (the dim recovery line too) to mark it Warm-up, Work, Test, Recovery or Cool-down, or "Automatic (from the plan)" to clear it. The mark is saved on this phone only (per activity and step number, small JSON in the app settings; nothing is sent to intervals.icu), beats the plan and the guesses, redraws the page at once and shows a dim "✎" on the row. The coach recap, run rating, and the Week / Zones views use the same marks.

## Ready 10 Dec — review fixes: safe writes and undo, faster refresh, CI gate, one load model (code committed, not built)
- Bike drop: the day is claimed (saved and committed) before any network write, so two overlapping refreshes cannot both run. Each event's full JSON is saved before it is deleted, and added to the saved list (never overwritten). Restore clears only what it restored, keeps failed ones, and works after midnight for 7 days. Rides that started under 90 minutes ago, and days with any ride activity (Ride, VirtualRide, e-bike), are left alone. The 19:00 rule is unchanged.
- Undo for everything: a removed Hevy placeholder activity is saved and Undo adds it back as a manual activity (new id; the automatic clean-up skips that day afterwards). Build "delete ticked originals" saves each event in the push record, Undo push restores them, and the dialog says so. Swap and Fitness undo records stay valid 7 days. Restoring an event copies every writable field.
- Gym sync: one process-wide lock around all automatic intervals.icu writers; the "M:date" marker is written before the POST and removed if the POST fails.
- Undo robustness: deleting something already gone (404) counts as done. The change log is written to a temp file then renamed, with a .bak copy; a torn file is recovered from it, and an unreadable file is kept aside, never treated as empty and overwritten. Each write is recorded before the PUT and confirmed after.
- Faster refresh: days with no Fitness/Fatigue/Form are not asked again for 7 days (never for days over 60 days old once asked twice); one per-day athlete-summary fetch is shared by forms and totals; finished days' totals are kept (only today and yesterday are fetched again); reads use a token bucket (burst 8, then 4/s), writes keep 2/s; the debug log times the network call after the throttle wait and logs the wait separately. Form still comes from the per-day summary, not wellness.
- One load model (LoadModel, exp form): Fitness 1-exp(-1/42), Fatigue 1-exp(-1/7), used by the plan, What-if, week outlook, projection and screens. Intervals' own values are used wherever it supplies them. Check: 57.2959 + (78.5-57.2959) x 0.023529 = 57.7948 (intervals 57.794827).
- Also: dialogs and views from background threads check the screen is still there; the intervals.icu key moves to the Keystore (read old, store new, read back, then delete old); the debug log caches its redaction secrets.
- CI: releases are gated on all unit tests except ScreensTest (retry kept); ScreensTest stays non-blocking. android-widget-latest is published only from main and ccr-df98c710-r5ksr7; other branches build, test and upload an artifact.
- Tests: new ones in RulesTest (bike claim/restore/midnight/grace, negative cache, 404 delete, torn change log, write-before-PUT, load model, restoreEvent fields). WhatIfTest snap() now includes today's planned load (the intervals row does) and one expected day moved by one; the fitness-plan test uses the exp model; a rounding bug in the stub-load split (417 vs 415) fixed in LoadTotals.
- Not run here: Robolectric tests and the Android UI code (no SDK); the pure-Kotlin parts and tests were run in a stub harness.

## Ready 10 Dec — type scale and formatter, Plan tab, session sheet, notification channels, quiet hours (code committed, not built)
- One type scale (`Ui`) from the sizes already used most (10, 11, 12, 12.5, 13, 14, 15, 16, 18, 22) and one formatter (`Fmt`): distance "9.6 mi (15.4 km)", duration "1h40" / "45m". The workout rows, the Week time chart and the Build page's time text use it; odd one-off sizes (9.5, 10.5, 11.5, 13.5, 14.5) in direct text-size calls snap to the nearest scale value. Tests: `BatchRulesTest` (pure).
- Build page: the selected step's day-by-day plan opens right under that step's row in the step list (step 1 open by default, closing it stays closed, same hint).
- Today: tapping a planned, not-done session opens a details sheet (day, time, duration, distance, load, targets when the plan has them) with "Remove from intervals.icu" inside it, which is the existing Remove flow (asked first, with Undo). Rows that do something on tap (done sessions and planned ones) end in "›". Workout page: a faint "Hold a step to relabel" under the Steps heading.
- Notifications: one Android channel per Settings group (Run windows, Running load, Gym, Motivation, Other), same importance as before, so each can be muted in Android settings. The two shared channels of earlier versions are deleted when the new ones are created. No defaults or caps changed.
- Quiet hours 23:00–06:00: no background refresh (hourly job, gym check, run-window forecast, 00:05 alarm fetch, widget updates). Alarms that fall in that window move to 06:00, the first refresh of the day. Opening the app, tapping refresh, Undo and other taps always refresh; the 19:00 bike rule is unchanged (it still runs from 19:00). The 00:05 alarm still redraws the widgets for the new day.
- New Plan tab (bottom bar, after Week): "This week" (load done / planned with LoadFactors, run miles done of planned, Sunday's projected Form as intervals.icu shows it, one row per day Mon–Sun with ✓ / ● / ○, tap a day still to do for the sheet), "Mileage build" (saved target, steps and start, last push, button to the full Build page), "What if" (2–3 existing scenario results and a button to the What-if pages), "Changes to intervals.icu" (latest entries from the change log, swap, bike drop, removed session and Build push with their Undo / Restore, and History › to the full list). Nothing new is written to intervals.icu.
- Not run here: Robolectric tests and the Android UI code (no SDK); the pure parts (`Fmt`, `Ui`, `QuietHours`, `PlanData`) were compiled and run in the stub harness.
- Build triggered 10 Dec: review batches 1 and 2.

## Ready 10 Dec — session sheet actions: switch gym type, add a double, shorten (code committed, not built)
- Three new buttons in the session details sheet (Today planned rows and Plan tab day rows), next to "Remove from intervals.icu". Each asks first, writes to intervals.icu one request at a time under the write lock, is recorded in the change log (so it shows in the Plan tab's "Changes to intervals.icu" with Undo, and in History) and shows a dialog with Undo right after. The event is read and saved before any change.
- Switch to Compound / Isometric (planned gym sessions the app named only): rewritten exactly the way the app's own gym plan does it (`GymFlow.diff` → rename + the plan's own workout text + planned load: compound is double the isometric load), so Undo is the existing gym undo. Compound picks the lift furthest below its 50/25/15/10 share, skipping lifts a "hurts" note rules out. On a day that is not SubT / TT / Long the dialog warns "Breaks your rule: compound only on SubT / TT / Long days" (allowed anyway); the race (7 days) and time-trial (3 days) rule warns the same way.
- Add a double (run on a day with one easy or workout run; hidden on long-run / TT / race days, days with two runs, past days, and today after 18:00): "Easy run (double)" at 18:00, 60% of the week's median planned easy run rounded to 5 min (30 with none), workout text "- 35m 61-65%" with the power range of this week's own easy run. The calendar day is read again before the write. Undo deletes exactly that event.
- Shorten (planned runs, not TT / race): −10 / −20 / −30%. One main step: its time scaled and rounded to 5 min. Interval workout: reps dropped proportionally (at least one kept); warm-up, cool-down and every power target are unchanged, only the time or the repeat count is rewritten. Options that would change nothing are not offered; workouts it can't read safely (several main steps, distance steps, no steps) say so. The confirm dialog shows the new duration; the new planned load is intervals.icu's own value, read back after the write and shown in the result dialog (it can't be known before). Undo puts the saved description and moving time back.
- Pure rules and tests: `SessionRules` (shorten, double eligibility, gym-rule warnings) with tests in `BatchRulesTest`. Not run here: Android code (no SDK) and the tests.

## Ready 10 Dec — what-if card: end-of-week Fitness and "Make it up" with easy doubles (code committed, not built)
- Skip next / Miss days / No SubT / No long run / No double cards now also show "End of this week (Sun 13 Dec): Fitness 55.6 instead of 57.4 (−1.8)" and "End of next week (Sun 20 Dec): 57.0 instead of 58.6 (−1.6)" (same simulation as the Friday line, plan values from intervals.icu's line; dropped when the change is after that Sunday). The Friday, TT/race and Fades lines stay.
- "Run it by Sun 13 Dec and the difference is gone." / "Too much to make up in a week." are gone (the plan already has the sessions). Instead: "Make it up: 2 easy doubles (35m each) — Sat 12 and Tue 15 Dec — back on plan by Sun 20 Dec." `WhatIf.makeUpDoubles` tries this Sunday first, then next Sunday, adding doubles on the earliest eligible days until Fitness is within 0.1 of the plan. Eligible = `SessionRules.canDouble` (one easy or workout run, not long / TT / race, not past, not today from 18:00), not the day of a skipped session, not a day with a planned double. Length = `Swaps.doubleMinutes` for that day's week; load = `FitnessPlan.doubleLoad` (minutes × the week's median easy rate, the same estimate the Plan suggestions use) × the Run Fitness factor. Not reachable by next Sunday: "Can't be fully made up by Sun 20 Dec with doubles (best: 3 doubles, −0.4)." Nothing is shown when the gap is already within 0.1.
- Tests in `WhatIfTest` (line wording, doubles invariants). Not run here: no Android SDK.
- Build triggered 10 Dec: session sheet actions, What-if week-end lines and make-up doubles.

## Ready 11 Dec — stale Today after a gym fix; per-exercise volume chart and PR lines (code committed, not built)
- Bug: the gym sync (`GymSync.refresh`, used by the screens, `refreshAsync` and the daily `GymCheckWorker` run) created / paired / renamed the app's copy of a Strava gym session after the snapshot had been fetched, and quiet hours (23:00–06:00) then blocked every background refresh, so Today kept showing the planned gym session as not done next to the done Strava one. Now every write to intervals.icu made through `GymIcu` (POST / PUT / DELETE) is counted (`WriteTally`); when a sync wrote anything, it fetches the snapshot again (same call as `RefreshWorker`) and re-renders the widgets at its end, which also notifies the open screens. Allowed in quiet hours because it follows a write that already happened; a sync that wrote nothing makes no extra request.
- Each exercise card (Each exercise · today vs your trend): a second small chart under the top-weight chart with the work-set volume (weight × reps over work sets, warm-ups and iso holds left out, as in the card's totals) of the last sessions and today, the latest value labelled in lb. A green "PR: …" line per record today beats in all earlier Hevy history: heaviest weight, best set at <w> lb (<reps> reps) (most reps at a weight used before), set volume, session volume, est. 1RM (Epley, up to 12 reps). The overload verdict is unchanged.
- Pure logic `GymOverload.prs` and `WriteTally` with tests in `BatchRulesTest` (Seated Calf Raise example: only "PR: best set at 95 lb (12 reps)"). Not run here: Android code (no SDK) and the tests.

## Ready 11 Dec — richer held-power line, SubT trend line, HR vs 165, stray trailing lap (code committed, not built)
- Coach draft / recap bullets (workout page "Coach's recap" draft, the app's coach sheet and the intervals.icu "Coach notes" NOTE) for run workouts with power targets:
  - "Held power" now uses every work rep: second half vs first half (6 reps: 1–3 vs 4–6; 12: 1–6 vs 7–12; an odd count leaves the middle rep out of both), best rep (all reps tied at the best, rounded to the watt), the first half's best when the best came later, and the last two reps against the best. Faded (amber, "Faded: …") when the second half is more than 2% under the first, built when more than 2% over, else held. Example: "Held power: second half 319 W vs first half 316 W (+3 W) · best rep 320 W (rep 2 and 4) · last two 319/317 W, within 3 W of best".
  - New trend bullet for SubT workouts: "vs last 3 months (6' reps): best rep today 320 W vs best 3-month rep 328 W (−8) · today's avg 317 W vs 3-month avg 314 W (+3) · best since May 331 W". Compares with the cached SubT reps (`Prefs.subtReps`, no new network call) of the same length ±10%, from the 3-6-10 switch month (`SubtWorkouts.SWITCH_MONTH`, the app's one "season": earlier laps follow the old HR rule), before this workout, power in W as recorded (reps carry no CP, same as the SubT power card). The long best is "in 12 months", or "since <switch month>" while the data starts later. Left out with fewer than 3 similar reps in the last 3 months. "a new best since May (was 322 W)" when today beats it.
  - When "HR stayed under 172" shows, a second bullet "HR vs 165: 62% under 165 · 30% 165–168 · 8% 168–172 · peak 169" (plus "· N% over 172" when 1% or more), from the per-second HR over the work steps (`Step.hrBandSec` / `Summary.hrBandSec`). The same line sits under the "Over 172" row of "Heart rate on the work" on the workout page.
  - The read-out keeps up to 7 lines (was 5).
- Bug "two cool-downs": a lap at the very end shorter than 30 s (the 1 s lap after a 10:52 cool-down) is folded into the lap before it when the steps are built (`WorkoutDetail.mergeTrailingLaps`: times and distance add, power / HR / speed / cadence average by time, max / min combine). One Cool-down 10:53, also in the coach step table and everything else built from the steps (Zones, rating). Laps in the middle are not touched.
- Logic in `RepJudge` (pure). Tests: `BatchRulesTest` (held, trend, HR near 165), `RulesTest` (fade test now fades the last rep 15%, HR bands, the 10:52 + 0:01 cool-down, `mergeTrailingLaps`). Not run here: no Android SDK; CI compiles and runs them.

- Follow-up (same day): the held / faded / built verdict is judged on the last two reps only, each against the best rep of the first half (faded if either is more than 2% under it, built if both are more than 2% over, else held; two reps judge the last one). Text: "Held power: last two 319/317 W vs best of first half 320 W (0%/−1%) · best rep 320 W (rep 2 and 4) · second half avg 319 W vs first half 316 W"; faded names the rep: "Faded: rep 6 317 W, 3% under first-half best 327 W · …". The halves comparison stays as information.
- Follow-up: "this season" = the latest intervals.icu SEASON_START calendar event on or before the workout date, named after the event ("best this season (2026) 331 W"), next to "best in 12 months". The season starts are fetched with `IcuApi.fetchSeasons` (events list, category SEASON_START, last 8 years) in the background refresh once a day and cached in `Prefs.seasons`; no call per workout. Without season events only the 12-month best shows (the earlier "since May" wording is gone). Reps are matched on rep length within ±15 s of today's (the planned step time when known, else the median actual time; 6' matches 345–375 s).
- Build triggered 11 Dec: gym done refresh, exercise volume and PRs, held power on last two reps (3%), season and rep trends, HR vs 165, merged trailing lap.
- Build retried 11 Dec after test fix (short last lap merge).

## Ready 11 Dec — what-if card: two gentle make-up options instead of cramming (code committed, not built)
- The single "Make it up: 2 easy doubles …" / "Partly made up: …" line is replaced by up to two short lines (one run a day, doubles rare): "One double this week (35m, Sat 12 Dec): Fitness 0.3 below plan by Sun 13 Dec (instead of 0.7)." (earliest eligible day this week; "back on plan by …" when within 0.1) and "One double a week for 3 weeks (35m, first Sat 12 Dec): gap under 0.5 from Sun 27 Dec." (earliest eligible day of each week, as few weeks as needed, up to 6 and within the planned horizon; "back on plan by …" when within 0.1; "One double a week for 6 weeks still leaves 0.6 by Sun 17 Jan." when never under 0.5). When the skip's own gap fades below 0.5 no later than that: "No need for doubles: the gap fades below 0.5 by Fri 25 Dec on its own." The "Fades below 0.5 by …" line stays.
- `WhatIf.makeUpOptions` (replaces `makeUpDoubles` / `MakeUp` / `makeUpLine`) returns `MakeUpOptions(thisWeek: Option?, weekly: Weekly?, noNeed: LocalDate?)`; `makeUpLines` / `weeklyLine` word them. Same simulation, double eligibility (`SessionRules.canDouble`, not on or before the skipped day, no planned double / race), length (`Swaps.doubleMinutes`) and load (`FitnessPlan.doubleLoad` x Run Fitness factor) as before. `WhatIf.consequence(makeUp = …)` now takes `MakeUpOptions?`. Tests in `WhatIfTest`. Not run here: no Android SDK; CI compiles and runs them.
- Build triggered 11 Dec: What-if make-up options (one double this week / one a week).

## Fixed 11 Dec — one gym session showed twice (copy + Strava twin) (code committed, not built)
- Thu 10 Dec: planned "Gym · Isometric" (event 100000008) paired with the app's copy i100000005 (load 0), plus the Strava stub 20000000006 with its heart-rate load 10 (named from Hevy). Done this week showed two rows (5 and 10) and "Strength 2/6" counted it twice.
- `GymLink.mergeTwins` (applied in `Prefs.snapshot` after `hideStravaStubs` and `fillStravaFromHevy`, so every screen and widget reading the snapshot gets it): per day, an editable gym row pairs with a real Strava gym row (load and time on it) and the two become one row: the copy (keeps its activityId for the detail with the Hevy description, and the plan's eventId / plannedLoad), duration from the copy, load from the Strava twin (never the copy's 0 or the plan's 5), name of what was done (the copy's own name; a row still named after the plan takes the Strava twin's Hevy name). One gym activity per day. Display and counting only: `LoadTotals.reconcile` already ran on the stored data, week totals are intervals.icu's and do not change. `GymStore.items` is not merged, because the gym sync needs both rows to recognise copies (`GymLink.copies`).
- `IcuApi.merge`: a done WeightTraining row shows the paired activity's name when it is a real (non-placeholder) one that differs from the event's; runs keep the event name.
- Test: `RulesTest.copyAndStravaTwinAreOneSession`. Not run here: no Android SDK; CI compiles and runs it.

## Done 11 Dec — dated bests in the SubT trend line, season best always shown, tappable workout mentions (code committed, not built)
- Why "best this season (2026)" was missing: `RepJudge.trend` took the season best only from earlier similar reps (today's own excluded) since the season start (30 Nov), and there were none yet, so the clause returned null and vanished. Not a cache or fetch problem (seasons are cached by `RefreshWorker` daily and read by `Coach.repCtx`). Now today's reps count: with nothing earlier in the season it reads "best this season (2026) 320 W (today, rep 2)"; beating an earlier one: "a new best this season (2026) (was 326 W, Tue 18 Nov, rep 4)"; when the season and 12-month best are the same rep they are one clause: "best this season (2026) and in 12 months 326 W (Tue 18 Nov, rep 4)".
- Bests carry their day and rep number (`RepJudge.bestOf` / `bestLabel`; rep number = position among that activity's reps in the SubT history). The 3-month clause: "best 3-month rep 326 W (Tue 18 Nov, rep 4; −6)". The same text goes into the intervals.icu coach note (plain text, no link data).
- Links: `Links.kt` (pure: `Link`, `Linked`, `LinkedBuilder`, `Linked.join` / `relink`), `LinkUi.kt` (accent ClickableSpan without underline + LinkMovementMethod). `Coach.Line` has `links`; `RepJudge.trendLinked` fills them. The coach recap on the workout page and the coach sheet render them; a recap read back from the note is re-linked when the app's own line says exactly the same.
- Tappable now: dated bests in the trend line (recap draft, recap from note, coach sheet) → WorkoutActivity; What-if "Skip <session>" / "Skip the long run" title → SessionSheet (then the page redraws); SubT tab "Latest session" name → WorkoutActivity. Already tappable before: Week list, Done this week, Plan day rows, Zones calendar.
- Left: Streaks and Fitness-page texts (they name races / taper targets or suggestion sessions without a stable id on that screen; suggestion rows are applied through their own flow), widgets (RemoteViews cannot hold spans).
- Tests in `BatchRulesTest` (trend text, season-without-earlier-reps, links, `bestOf`, join/relink). Not run here: no Android SDK; CI compiles and runs them.
- "You missed today's window": with no window left today it now waits till 21:00 (a late run or one still syncing isn't called missed).
- Run, then gym: while the run is pending, gym reminders are one "Run, then gym" notice (latest run start that still fits the gym before closing: run + 10 min change + travel + 25 min), or "Gym won't fit after the run" with the home-holds option. A passed run window no longer opens the gym nudges before 21:00.
- 19:00–21:00 with no window left and the run pending: "Hope you're out running" nudge (latest start, gym line). "Missed X?" swap notice for today waits till 21:00.
- Blank gym entries: a gym-day Strava stub with no time, no Hevy workout that day and no app copy shows as "Gym logged but empty: no Hevy workout. Done?" (display only).
- What-if Form numbers use the whole-number Fitness/Fatigue rounding that intervals.icu and the Today readout use (were from decimals, up to ~1% off).
- What-if: skipping a run (next run, SubT, long run) also skips that day's gym (gym comes after the run); title reads "Skip X + gym".
- Gym reminders go out even while the run is pending, with a run-first line ("Run first: start by HH:MM to fit both" / "Out running? Head over straight after"); the "Gym won't fit" notice is gone: gym is only missed once the run is logged and no gym is.
- Today tab: "+ Add gym today" on the Gym card (Isometric or Compound, default lift = the plan's next compound, off-day warning, session text shown before confirming; Undo via the gym undo stack) and "+ Add a workout" on Today's targets when nothing is planned (easy run 30/45/60 min as the day's only run, or gym; Undo via the change log); the gym card also previews the next compound session on no-gym days.
- Gym timing: minimum gym time 15 min (leave-by, closing heads-up, last call). Run + gym is mid-run: run to the gym, 15 min, last 12 min of the run after; latest run start = close − 15 − (run − 12). Special-day notice shows opening and closing ("open 08:00–16:00 today").
- Today tab: a "＋" in the Today's targets header opens the Add chooser on any day (easy run, indoor bike 30/45/1h00 as an indoor Ride with Undo, or gym); "Add gym today" is a button inside the no-gym card; the gym card shows the gym hours and "Opens HH:MM" before opening.
- Indoor bike add: 10–30 min in 5-min steps as 5' blocks (5'x2…5'x6), 40/50/60 as 10' blocks, 38-65% HR, Easy Bike template names.

## Standing rule (14 Dec): load impact on every workout choice
- Wherever you select, add or change a workout, each option shows one dim line: "Load today 62 (+22) · Sun: Form −3% (−4) · Fitness 57.8 (+0.6)" (actual value, change in brackets; "≈" on loads that are estimates). Sunday's end-of-day exit; on a Sunday, today. `LoadImpact` (pure, WhatIf machinery + per-sport LoadFactors, Form via `formShownOn`), `LoadImpactUi` (dim spans); tests in `LoadImpactTest`.
- Applied in: Add a workout chooser, Add gym chooser and the three Add confirms (AddToday); Switch gym / Add a double / Shorten options and confirms, the sheet's buttons and Remove (SessionFlow, SessionSheet, DayRemove); swap options and confirm (SwapActivity); indoor bike swap (RwUi, RwBike); week-save walk/hike/easy-run confirms and "Can't make" list (AppScreens); gym apply confirm and lift chooser (GymViews, GymDetailActivity); coach-note suggestions (FitnessActivity); Build push confirm (BuildUi).
- Loads: planned events and gym plan use their own planned load; added easy runs/doubles use `FitnessPlan.doubleLoad` (week median easy rate); indoor bike `Weather.RIDE_LOAD_PER_MIN`; walk/hike `WeekOutlook` rates; shorten scales the planned load by the time ratio. Not run here: no Android SDK; CI compiles.
- Build requested: queued batch (gym twin merge … load impact on every choice).
- Load estimates never overestimate: indoor bike 0.26/min (intervals.icu's planned load for the Easy Bike templates, lowest), estimates rounded down.
- LATER (not in the next build; only when asked): rules.json (draft in android-widget/config/rules.json; explainer artifact). App reads it daily + on refresh, ranges built into the app, phone settings win, last good copy kept. Needs one build to wire up.
- LATER (not in the next build; only when asked): move repo to private. Order: (1) build with GitHub token support (Keystore, API release-asset downloads for version.json/APK/rules/data.json, public fallback), (2) user creates fine-grained read-only token for this repo, (3) install + verify, (4) decide Pages site (Pro, separate public repo, or drop), (5) flip visibility, (6) verify updates, data, CI minutes (~700/month vs 2000 free).
- Run window card: ⟳ refresh in header (next to ⓘ).
- Travel mode: see docs/travel-spec.md (mockups shown, awaiting OK).
- Plan-vs-done trends (normal mode only; travel and race periods excluded): after 2–3 weeks of a workout being done shorter or differently than planned (e.g. a long run planned 2h20 but done 2h), show the trend and offer options.
- Race mode (NEXT, after travel build): build-in and build-out around a race, same structure as travel: a phase ticker on Today, a single Changes page with per-item Undo and Undo all, adjustable phase lengths (default 14d in / 14d out), streak rules (build-in/out above the zone doesn't break; race days don't break). Build-in = taper toward the race; build-out = recovery, then refill the valley. Details and mockups to agree first.
- Steps: 5k/10k/20k streaks, steps page, Today card (docs/steps-spec.md).
- DONE (travel build): trip model + store (Travel, TravelStore; device only), itinerary line parser, sources: intervals.icu NOTE "Travel itinerary" (read on refresh, every 3 h) + paste box + share sheet (TravelActivity, ACTION_SEND text/plain); approximate geocode (open-meteo, region match, LocPrompt fallback, 2 decimals).
- DONE: location follow: RwStore.load overlays the active stop (05:00–23:00 limits, travel only; RwStore.loadHome for Settings); forecasts dropped and refetched when the place changes; LocPrompt quiet while travelling. Normal-mode run windows unchanged.
- DONE: phases (TravelPhases): build-in / travel / build-out, 7/14/21 (default 14); travel ends only on "Home again?"; Today ticker + "Changes ›" (FixLog records in the window + events marked "pre-travel build-in"/build-out, Undo each / Undo all, removed events restorable).
- DONE: streak rules (PhaseStreaks in Streaks + WeekOutlook): travel days EXEMPT (week mostly travel = "Travel week", doesn't count/break); build-in/out Form below −10 doesn't break (day, week, exit); below the zone breaks as usual; outside the window unchanged (TravelStreaksTest).
- DONE: travel focus view (TravelUi.focus) with Focus toggle (back on at 06:00): stop · tz · day N of M, week load vs floor (½ plan) vs normal + projection, long-run push (none ≥90 min in 5+ days, cap 2h20), SubT minutes, steps vs 20k, run windows + "outside 05–23 · treadmill any time".
- DONE: plan ahead (TravelPlan pure + TravelActivity plan mode): Tomorrow / Next 2 days / Rest of trip; six sections; typed-summary parser; suggestions long run > SubT > any run > gym; review with day loads, week landing and LoadImpact line; Save keeps the plan locally and adds easy runs + walks via createRunEvent / createWalkEvent (FixLog EVENT_CREATED, Undo). SubT and gym picks are reminders only (no replace of planned workouts; planned sessions never changed).
- DONE: travel notifications (TravelNotify, ids 110–116, quiet hours respected): plan for tomorrow 20:00, long run due, steps to 20k, Home again?, up next, walk from steps added (Undo), 10k steps week at risk; Settings → Notifications → Other.
- DONE: steps (Steps, StepsStore, StepsUi): intervals.icu wellness steps (full history once, then 21 days per refresh); weekly-average streaks 5k/10k/20k (current, best) + day streaks; Today pill (blue on pace / amber at risk / red ended) → Streaks › 👟 Steps: this week + per-day needed, tiles, 12-week bars with dashed lines, 14-day bars, monthly bars, 10-week grid (Canvas).
- DONE: walks from steps (ProxyWalk, TravelWrites): minutes = floor((steps − 3000 − steps of logged runs/walks) / 110), load = floor(min × 6 / 40); manual Walk activity via POST /athlete/{id}/activities/manual (GymIcu.createManualWalk); auto-added in travel mode after 21:00 with a visible "Added … Undo" card + notification; normal mode tap to add; FixLog ACTIVITY_CREATED, Undo deletes it.
- DONE: "Refill the valley" card in build-out (PhaseUi.refillCard; pre-trip Fitness recorded once in PhaseStore).
- DONE (travel review fixes, 16 Dec):
  1. Travel turns off home-gym logic: TravelStore.isTravelling gates GymNotify, run-window fallback and late-nudge wording ("Treadmill or hotel gym", "Gym: hotel gym or 15 min of holds"), and GymRollRun never moves gym events on travel days. Normal mode unchanged.
  2. Walk from steps safety: auto-add only with a step count synced ≤30 min ago for today, never while today's planned run isn't done, capped at 240 min; a timed-out write is marked pending and checked against intervals.icu activities on the next refresh (no duplicate); the tap path re-reads intervals.icu and takes the smaller minutes.
  3. Per-date stop (TravelStore.stopFor(date)): move days use the origin for that day's forecast; tomorrow's 20:00 notice uses tomorrow's stop; forecasts cached per place (RwStore.loadFor).
  4. Clearing a trip sticks: cleared/finished itinerary notes remembered by id + version; an edited note is only offered ("New itinerary found — use it?"); past trips never applied; an old note on a fresh install is ignored.
  5. Plan ahead is weather-aware: runs go in the best forecast window (after sunrise without a forecast, treadmill when no window fits), never a 05:30 default, nothing before 06:00 unless picked; "Up next" reminders use exact alarms; 05:00–06:00 reminders only for a time you picked; gym at most 3 days a week (done + planned).
  6. Notification queue: 65 and 114 urgent; "Gym moved" has its own id (67); queued notifications wait for 06:00 during quiet hours.
  7. Focus view: a "Today" row with today's runs and gym (done / to do), tap for detail.
  8. Steps pace judges completed days only (today counts from 21:00 or once it passes the line); weekly streaks change only on completed weeks.
  9. Typed times read their words: dinner/evening/night/after work → pm, breakfast/morning → am, lunch → 12–14; explicit am/pm wins.
  10. Plans across Sunday: each Mon–Sun week has its own done/planned/floor and landing; floor = half of the normal planned load saved at build-in/trip start (falls back to the current plan).
  11. Travel ends: "Home again?" daily notification (own switch, not under Other) and a Today banner from the day after the last stop; 2 days later travel days stop being exempt for streaks; home location restored when you answer, or on its own when approximate location (already allowed) is near home.
- DONE (build-in/out toolkit + race mode, 16 Dec):
  1. Picks screen (TravelActivity MODE_PICKS, from the Changes page / refill card / taper card): BuildKit.buildPicks proposes 40m easy doubles at 17:30 ("Easy run (double)", "- 40m 61-65%\n\nAdded by Training Today (build-in double)"), easy 40–65 min +15 (FitnessPlan.editSteps), SubT +5' easy before / +5' after (own blocks, week's easy band); future days only; TT / race / long-run days and doubled days skipped. Loads floored (week easy load per minute). Each pick: on/off and "<day>: Form X% (Δ) · Fitness Y (Δ)" at the end of the window (PhaseProj, intervals.icu exp model + per-sport factors).
  2. Form guard −20 / −25 / −30 (default) / off (PhaseStore.guard): a pick taking any day of the window below it shows red "over the guard · Apply anyway?" and asks before it's switched on and on Apply. Build-in / build-out only.
  3. Apply (PhaseWrites): each pick re-read under the write lock, logged in FixLog (Why BUILD_IN / BUILD_OUT / TAPER) with Undo; changed workout texts end with "Changed by Training Today (<tag>: …)". Today rows of changed / added workouts carry a tag chip (tap: Changes page). Changes page covers the race window when a race phase is on.
  4. Race mode (RacePhases): RACE_A/B/C; taper 14/10/5; race day; build-out 7/14 (default 14): days 1–3 recovery (advice), 4–7 normal, 8–14 refill picks. Ticker "🏁 <race> in N days · taper X/Y · Changes ›", taper card (Taper.targets). Taper picks: drop app-added doubles (EVENT_DELETED with the full event saved; Undo restores; your own doubles advice only), long run ~9 days out → 1h30, SubT reps −1/3 in race week (repeat count only).
  5. Notifications (PhaseNotify via Notifier.post): taper holds 22/70/71/73/111/112/116/117; race day only the race-morning notice (120: start weather, warm-up) — the morning check (id 1) is never gated; normal mode unchanged. Compound gym ban before races checked: existing rule is 7 days (Gym.RACE_NO_COMPOUND_DAYS), not 10 — unchanged.
  6. Streaks: race build-out days 4+ count as build-out ("Build-out (after a race)"): above the zone doesn't break; taper / race / 3 recovery days already exempt. Travel + race overlap: race rules win (ticker, picks, notification profile, streak phase).
