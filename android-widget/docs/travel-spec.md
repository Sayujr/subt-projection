# Travel mode (spec; mockups shown, awaiting OK)

- **Trip planner:** dated stops (city; type: family / hotel / road day / flight), each geocoded on the device to an approximate lat/lon and time zone. Edit, add and delete stops.
  - "Paste / share itinerary": the app takes plain text through the Android share sheet or a paste box, one line per stop. Format: `YYYY-MM-DD..YYYY-MM-DD <city> family|hotel`, `YYYY-MM-DD road <city>`, `YYYY-MM-DD flight <home city> arrive HH:MM`.
  - The itinerary is stored on the device only, never in the repo.
- **While travelling:** run windows, weather, UV, AQI and the radar follow the current stop. Early and late limits are relaxed to 05:00–23:00. A gym is assumed available (holds at the stay, or the hotel gym), and the home gym rules are off.
- **Today:** a travel header (stop, time zone, day N of M), plus a Tomorrow card with a "Plan tomorrow" button.
- **Plan tomorrow sheet:**
  - Morning and Evening slots, each with run and gym options.
  - Walking: none / 1h / 2h / 3h+.
  - A free-text note.
  - Every option shows its load impact as the actual value with the change in brackets.
  - Walk load uses intervals.icu's planned "40m Walk" (6): floor(min × 0.15).
  - The sheet shows where the week lands against the normal planned week, against holding Fitness (about 7 × Fitness) and against half of that.
- **Travel notifications:**
  - Around 20:00 local: "What's the plan for tomorrow?", with Plan and Same as today. Tapping it opens the sheet.
  - Run-window nudges based on the stop's weather.
  - Hotel-gym nudges for early morning or late evening.
  - Suggestions to run to the hotel gym.
  - Special-day motivation, e.g. holidays.
  - On the last day, "Home again?" confirms before travel mode ends. Travel mode never ends without that confirmation.
- **No intervals.icu writes** except user taps (existing rules).

## v2 (after feedback)
- **Goal during travel:** keep load at or above the floor, which is half the normal planned week. Recovery matters less. The focus view shows the week's load so far, the floor, the projection, and green when everything is on track.
- **Long run comes first:** if there has been no run of 90 min or more in the last 5–7 days, push a long run on any day that has a window (outside or treadmill). It's capped at the usual long-run cap.
- **SubT minutes:** track the week's planned SubT minutes against what's done and projected. Easy runs give way to SubT. Show ways to fit SubT minutes in with longer reps or splits, using the existing bands only.
- **Any run counts:** offer 20/30/40-min singles or doubles. Options are ranked by load and show the week and floor impact.
- **Walking, hiking and trek days** go in the day plan and count toward the load.
- **Steps from Health Connect** (new READ_STEPS permission): steps above baseline with no logged walk → offer a proxy walk in intervals.icu (manual activity, user tap, undoable). Never overestimate.
- **Focus toggle:** off shows the normal app at the travel location. Focus comes back on the next morning.
- **Run windows** cover 05–23 while travelling. A treadmill chip (any time) ignores the weather.
- **Build in / build out**, treated like a race in reverse:
  - Before the trip: small safe additions to bank load. The TT and long run are never touched.
  - After the trip: about 10 days to refill the valley, with long-run extensions (cap) and extra SubT minutes first.
  - Guard: Form stays above −20% (intervals value). Every move needs the user's confirmation.

## v3 decisions
- **Itinerary sources (both always work):**
  - A NOTE on intervals.icu named "Travel itinerary" (the description uses the line format above). The app reads it on refresh.
  - Or paste / share into the app.
- **SubT catch-up order:**
  1. Existing workouts and bands first (3'x10 @15KW, 6'x6 @21KW', 10'x4 @30KW, with more or fewer reps).
  2. Then 15–20' reps.
  3. Then tempo runs.
- **Proxy walks from steps:** first check whether intervals.icu already has a walk covering them.
  - Normal mode: "Tap to add".
  - Travel mode: added automatically, with a prominent "Added: walk 58m · load 8 · Undo" card in the app.
- **Build-in before travel:** mostly doubles (40m easy) plus small extensions. Long runs are not extended much.
- **Build in / build out toolkit:**
  - More easy doubles.
  - Longer easy runs (60 → 75m).
  - More warm-up and cool-down on SubT days.
  - Long runs are mostly left alone.
  - Each suggestion shows its load impact, and the Form guard applies.

## Phases (build-in → travel → build-out; race mode later)
- **Defaults:** 14 days of build-in before the trip and 14 days of build-out after it, adjustable to 7, 14 or 21 days.
- **Build-in and build-out keep the normal Today screen,** with three small additions:
  - A ticker at the top ("✈ Travel in 6 days · build-in day 9 of 14" / "🏠 Back home · build-out day 2 of 14").
  - Tags on the changed workouts.
  - A "Changes" page listing every change from the phase with its load, a per-item Undo and Undo all. It also shows more ideas, each with its load impact.
- **Build-out** adds a "Refill the valley" card: Fitness now → the pre-trip value.
- **Only the travel days themselves** use the focus mode, and it has a toggle.
- **Streaks:**
  - Going above the zone during build-in or build-out doesn't break a streak.
  - Travel days don't break streaks.
  - Dropping below the zone breaks a streak as usual.
- **Race mode** will get the same phase structure later (ideas to come).

## Plan ahead flow (travel)
1. **Pick the days:** Tomorrow, Next 2 days or Rest of trip. Optionally type or speak a quick summary. The on-device parser reads times like "9 to 5", "after lunch", "morning" and words like "walking", "hike", "beach", "gym" and "treadmill", then fills the sections. The user corrects anything after.
2. **Go through each day section by section:** Early 05–08, Morning 08–12, Midday 12–14, Afternoon 14–17, Evening 17–21, Night 21–23.
   - Each section is busy, free, run, gym or walk/hike.
   - In free sections the app suggests workouts in priority order: long run first, then SubT minutes, then any run, then gym.
   - Each suggestion shows its load impact and the weather or treadmill option.
   - Tap a section to edit it with chips, options ranked by load, or free text.
3. **Review:** the per-day load, where the week lands against the floor and the normal week, and Form and Fitness on Sunday (intervals.icu values).
   - Save applies the moves and planned walks to intervals.icu (all undoable) and schedules reminders at the chosen times.
   - Steps fill in any walks that weren't logged.
   - Reopening the flow re-plans from the current time onward.

## Steps in travel mode
- **Target:** 20k steps a day, and a 20k weekly average. The focus view shows today's steps against 20k and this week's average against 20k.
- **Nudges:** "steps to 20k" prompts (e.g. a 10-min walk) join the travel notifications.
- **Normal mode:** step targets are unchanged (the 10k weekly pill).

## Scope guard
- **Run windows in normal mode are unchanged.** The only change there is the ⟳ refresh button, which is already queued. Travel mode only changes the location and the 05–23 range while travelling.

## Pending (mockup: build-in/out toolkit + race mode)
- **Build-in plan screen.** The app proposes 40m doubles, easy 60→75m, and +10' warm-up/cool-down on SubT days, each with its own toggle and load. The TT and long run are never touched. Apply writes the selected picks, undoable.
- **Form guard:** −20 / −25 / −30% / off, default −30% (intervals' high-risk line). A pick that crosses the guard asks "Apply anyway?".
- **Tags** on changed workouts on Today. Tapping a tag opens the Changes page.
- **Build-out "Refill the valley" card:** Fitness now → pre-trip, plus build-out picks.
- **Race mode:**
  - **Taper (build-in):** a ticker with Taper-target Fatigue/Fitness (existing Taper.kt). Shortening picks only on a user tap: drop doubles, long run 2h→1h30, SubT reps −1/3 in race week. Each shows the race-morning projection.
  - **Taper notification profile:** no "more load" pushes, no compound gym from 10 days out.
  - **Race day:** race-morning info only.
  - **Build-out:** recovery days 1–3, back to normal on days 4–7, refill toolkit on days 8–14.
  - **Streaks:** taper, race and recovery days never break.
  - **Lengths:** taper A/B/C 14/10/5 days; build-out 7/14 days.
  - **Travel + race overlap:** race rules win.
