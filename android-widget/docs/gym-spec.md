# Gym section: build spec

Mockups: `docs/mockups/gym2.html|png` (Today card, Gym tab calendar, Progress) and `docs/mockups/gymd.html|png` (workout detail, suggested changes). Match them closely; reuse existing app styles (cards, labels, ⓘ help icons, chips, colours) so gym pages look like the run pages (WorkoutActivity / SwapActivity / FitnessActivity).

Units: **lb** everywhere in UI (Hevy stores kg → convert, 1 kg = 2.20462 lb). Barbell rounding 5 lb; machines/dumbbells use the increment learned from the user's logged weights for that exercise (smallest observed step, default 5 lb).

## 1. Data sources

### Hevy (Pro API) — `https://api.hevyapp.com/v1/...`, header `api-key: <key>`
- Key entered in **Settings → Gym → Hevy API key**, stored encrypted like the Rainbow key (SecureKey pattern, but a separate slot, and Hevy keys are UUIDs: keep hyphens — do not use the Rainbow `clean()` that strips them). Never log or commit the key. Masked display + Remove.
- Read: `GET /v1/workouts?page=&pageSize=10` (exercises[].sets[] with weight_kg, reps, rpe, type warmup/normal/failure/dropset, duration_seconds), `GET /v1/routines`, `GET /v1/routine_folders`, `GET /v1/exercise_templates` as needed, `GET /v1/user/info` if useful for units.
- Write: `POST /v1/routine_folders`, `POST /v1/routines`, `PUT /v1/routines/{id}`, `POST /v1/workouts`.
- **Never** edit or delete a logged Hevy workout or the user's existing routines.
- Fetch on app open and after refresh; cache JSON in app files; work offline from cache. If no key: Gym features show a "Add your Hevy key in Settings" prompt, calendar still works from intervals.icu.

### intervals.icu
- Existing planned gym events: category WORKOUT, type WeightTraining, names like "Gym#1" etc. These carry planned load/duration.
- Completed WeightTraining activities (for ✓ and load copy-over).
- Run events (to know which days are SubT / TT / long / easy / race). Reuse the existing classifier used for runs.

## 2. Plan rules

- **Every day** in the Gym calendar shows that day's run (🏃 + type) and gym session (Iso / compound lift / —). No empty-looking days.
- **Compound days**: only on days whose run is **SubT, TT/CPT or Long**. Never on easy-run days, never on race days. Spacing about every 9–10 days (minimum 7 days between compound days). Rotation keeps the 6-month mix **Squat 50% · Deadlift 25% · Shoulder press 15% · Bench 10%** (sequence squat, deadlift, squat, press, squat, deadlift, squat, bench, … — pick the lift furthest behind its share).
- Existing gym events on compound days become compound; existing gym events on other days become Isometric. If a compound date has no gym event, create one.
- **Load**: Isometric keeps the event's existing planned load (new iso events use the median of existing gym loads). Compound = **double** that load.
- **Names (keep simple)**: `Gym · Isometric` and `Gym · Compound · Squat` / `· Deadlift` / `· Press` / `· Bench`. No weights/sets/gym name in names.
- **Description**: one line per exercise, each < 60 chars, plain text (shows on Garmin). Iso: priority list with target weights. Compound: warm-up line, main lift `Back squat 3×5 @ 145 lb (66 kg)`, accessories line.
- Race within 10 days after a compound day → technique day (2×3 @ ~85% of planned weight).
- Saturday squat/deadlift before Sunday long run → cap RPE 8.

## 3. intervals.icu writes (always obey: never delete user events)
1. **One-time conversion** behind a confirm dialog listing every change (rename + description + load; adds). Rename in place, keep date/time. Store created event ids so Undo can delete only app-created events and restore renamed ones (store previous name/description/load).
2. **Planned-load copy**: when a completed WeightTraining activity on a planned gym day has no/zero load, set its load to the planned load (automatic; log it in the app's change history).
3. **Suggested changes** (move compound day, swap lift, technique variant, soreness → iso only) written only on **Apply**; **Undo** restores.
4. When the training max changes, update the **description** of the next upcoming event for that lift.

## 4. Hevy writes
1. **One-time setup** (confirm dialog): create folder **"Current"** (Hevy puts new folders at top) with routines: `Isometric · Gym A`, `Isometric · Gym B` (named after your gyms in Settings), `Compound · Squat`, `Compound · Deadlift`, `Compound · Press`, `Compound · Bench`. Isometric routines: copy exercises from the user's existing isometric routine(s) if found (search routine titles containing "iso"); otherwise build from the priority list in `gym-agent-prompt.md` §5 using `exercise_templates` search. Store routine ids.
2. **Before each session** (on app open on a gym day): PUT the day's routine with target weights filled in.
3. **Mark done** button on the gym detail: POST a Hevy workout with the planned sets/weights (start = now − 25 min) and treat the intervals event as done. Confirm dialog first.
4. **Start in Hevy**: open Hevy app (package `com.hevy`; fall back to `https://hevy.com/routine/<id>` or Play Store).

## 5. Judging a session (detail page)
- Targets: **compound main lift** warm-ups RPE 6–7 (accept 7–8), work sets RPE 8–10; **accessories / iso work sets** RPE 7–8.5, warm-ups 6–7.
- **Missing RPE** (Hevy often has none): assume **RPE 7** for that set, everywhere (judging, avg/max, TM changes, progression). Mark such values as assumed (e.g. "7*" with ⓘ "RPE not logged, assumed 7").
- Iso hold sets are logged as **1 rep** → excluded from RPE judging and 1RM; shown as "holds ✓".
- For each exercise show **both avg and max** of RPE and of weight (work sets only). Visual: range bar with target band, **avg marker (white)** and **max marker (green ▲)**, as in gymd mockup. Colour: green if both inside target, amber if avg outside, **red if max > 10 RPE or max weight above target range** even when avg is fine.
- Per-set dot chart (RPE on y; warm-ups grey), "x/y sets on target".
- Heart-rate chart with exercise blocks shaded (use activity HR stream from intervals.icu; blocks from Hevy set timestamps if available, otherwise evenly split).

## 6. Progression (simplified SBS last-set RIR)
- Per compound lift a **Training Max (TM)**. Working sets 3×(3–5) at 80–85% TM rounded to 5 lb, last-set RIR target 2 (RPE 8). Every 4th time a lift comes up: single @ RPE 8 instead. No planned deloads.
- After a logged session, from the **last work set**, RIR = 10 − RPE vs target, and reps vs plan:
  - 2+ fewer sets/reps completed: −5%
  - 1 fewer, or RIR below target: −2%
  - on target: 0
  - +1 RIR: +0.5% · +2: +1% · +3: +1.5% · +4: +2% · +5+: +3%
- **Back to best**: while current e1RM < all-time best e1RM, double positive adjustments.
- Initial TM: 90% of best recent e1RM (Epley `w × (1 + reps/30)`, or RPE-adjusted via Tuchscherer chart when RPE logged; reps ≤ 10, exclude 1-rep iso holds). Use Hevy's own 1RM if the API exposes it.
- If the user logs a big jump themselves (weight > planned + 10%), accept it as new baseline and show a note.
- Starting reference (verify against Hevy): squat e1RM 174, deadlift 208, bench 143, seated press 96 (OHP working ~50 lb is correct/weak).
- **Iso work sets** (2×12 @ RPE ~8): gentle double progression — when both sets hit 12 reps at RPE ≤ 8, next time +1 increment; if RPE ≥ 9.5 or reps < 10, hold.
- **Accessories**: same double progression ("next time 35 lb").

## 7. Screens
- **Today**: gym card (draggable in HomeOrder like other cards), per mockup: gym chips Gym A/Gym B (your names) (remember choice), title, summary line, "after your run" timing using run window, ▶ Start in Hevy, Swap to isometric (compound days), last-time line. On isometric days show "Next compound: date · lift (in N days)". Card taps open the gym detail.
- **Gym tab** (new activity, reachable from home nav and the card): month calendar (prev/next month), legend, streak, 6-month mix bars. Tap a day → detail (past) or plan view with Move/Swap options.
- **Progress** (tab inside Gym): per lift est. 1RM, × bodyweight (weight from intervals wellness, default 183 lb), standards bars (Novice/Intermediate/Advanced: squat 1.0/1.5/2.0, deadlift 1.25/1.75/2.25, bench 0.75/1.0/1.5, press 0.5/0.7/1.0 × BW), next milestone with projected date at current frequency, path chart for each lift (working weight, "every session clears", "one repeat a month").
- **Suggested changes** card on Gym tab and Today (when relevant): fatigue (Form < −10, low HRV) with a heavy compound before a long run/race → options (move to next hard day / technique / swap lift); **How do you feel** (Good / Tired / Something hurts → body part → adjusts that day: knee → iso leg ext/curl only, back → no deadlift/squat, shoulder → no press/bench, calf/Achilles → no calf raises); **Missed gym day** (compound not logged → next hard day takes that lift). All Apply/Undo.
- **Streak**: a week counts when ≥ 3 gym sessions are done (from Hevy). Show "N gym · streak needs 3+ ✓ · W wk 🔥".

## 8. Tests
- RulesTest: compound placement only on SubT/TT/Long days, spacing, mix ratio over 6 months; TM table; back-to-best doubling; avg/max verdict colours; iso 1-rep exclusion; names; description line length; Hevy key cleaning keeps hyphens; kg↔lb rounding.
- ScreensTest: render Gym tab, gym detail, progress, Today gym card with fixture data.
