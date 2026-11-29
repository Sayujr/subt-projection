# Queued feedback (not built yet)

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

## Bug: SubT run shows "No planned power targets found" (queued, not built)
Seen on the 28 Nov "10'x3 SubT Repeats @30KW" run, which intervals.icu has paired with its planned event (event 152918418, paired_activity_id i215874417, power steps in %FTP).
Likely cause: the workout detail caches the raw activity JSON forever (`WorkoutDetail.save/cached`). If the first fetch happened before intervals.icu paired the activity, or the event GET failed (it's wrapped in runCatching), the cache has no planned event ("e") and never gets one. Since 1.175, run ratings fetch on refresh right after the run syncs, which makes the too-early fetch much more likely.
Fix:
- Never treat a cached raw without "e" as final: re-fetch the event when the activity now has paired_event_id, on open and on refresh.
- If the activity has no paired_event_id, fall back to that day's planned workout event of the same sport (closest start time) for the targets.
- Don't write the run rating to intervals.icu until the planned event is known (otherwise it rates against nothing).
- Recoveries without a plan show as "Work 3/5/7": when there are no targets, label steps under 60% of CP as Recovery.
- Test: cached raw without "e" + paired id → refetch; no pairing → same-day event used.

## Bug: tapping a gym session opens the run workout page (queued, not built)
"Done this week" (AppScreens.kt ~1659) and the week list (~1609) always call WorkoutActivity.open(activityId). For the Hevy gym activity
this shows an empty run page ("0:00 · 0.00 km · intervals.icu has no steps"). Expected: the gym detail for that day, judged against the
targets the app set (training max / weights, compound RPE 8–10, iso and accessory RPE 7–8.5, RPE 7 when missing, avg + max markers),
with Hevy's sets, duration and load.
Fix: if the item is a gym session (GymPlan.isGym, or gymLabel matches, or a Hevy workout exists that day), open GymDetailActivity.open(ctx, date)
instead; the run page stays for runs/rides. Same rule anywhere else an activity row is tapped (widgets, calendar, Fitness lists).
Test: unnamed "Intervals.icu Activity" on a Hevy day routes to the gym detail.

## Feature: debug log (queued, not built)
Settings → Debug log (off by default; auto-off after 24 h). When on, the app records, in a rolling file (~2 MB, newest kept):
- every intervals.icu / Hevy / weather request: method, path, HTTP status, time taken, response size. Never keys, auth headers or tokens (redacted).
- decisions with their inputs: why a workout has/doesn't have planned targets (paired_event_id, event fetched or not, cache used), gym linking (which activity matched which Hevy workout, why skipped), history-fill skips/duplicates, run-window picks, swap suggestions, verdict.
- cache hits and their age; background worker runs; errors with stack traces (reuse CrashLog).
Screen: "Debug log" with filter chips (All · Network · Decisions · Errors), Copy, Share (as .txt, so it can be sent to Claude), Clear.
Each detail page (workout, gym day, run window) gets an overflow "Copy debug info" that copies that screen's inputs (ids, cached/fresh, targets found) plus the last 50 log lines.
Test: redaction of api-key / Authorization / Ocp-Apim-Subscription-Key; size cap; off = nothing written.
