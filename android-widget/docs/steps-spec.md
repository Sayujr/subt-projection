# Steps (spec; mockup shown)

**Source:** intervals.icu wellness `steps` (synced from Garmin), read with the app's existing intervals.icu key. No new access is needed.
- The Health Connect bridge in the coaching server has no data (status no_data), so it isn't used.
- Optional later: Health Connect READ_STEPS for live counts during the day, but only if Garmin Connect writes steps to Health Connect on this phone.

**Streaks:** three separate streaks at 5k, 10k and 20k.
- Shows the current run and the best, measured over all wellness history.
- A day counts once its total passes the line. Today keeps the streak alive while it is still in progress.
- Travel days count like any other day.

**Steps page:**
- Today ring: steps against the next line.
- The three streak tiles.
- 14-day bars with the 5k, 10k and 20k lines.
- Weekly bars (8 weeks, with the average) and monthly bars (12 months).
- A 10-week calendar heatmap coloured by which line each day passed.

**Today screen:** a small steps card showing the count, the steps to the next line, the best streak flame and a progress bar. Tap it to open the steps page.

**Notifications:** "start or keep the 10k streak" with the steps to go and the walk minutes that covers, plus a reminder at a chosen time, streak milestones, and "20k day likely" from the travel plan.

**Steps never add training load by themselves.** Proxy walks are separate (see the travel spec).

## v2 (after feedback)
- **Main streaks are weekly averages:** the Mon–Sun average steps per day reaching 5k, 10k or 20k. Day streaks stay, but as small chips.
- **Today screen:** one small pill only, "👟 10k · N wk". It is blue when on pace, amber with "at risk" when behind pace, and red with "ended" when the week is missed. Tapping it opens Streaks tab › Steps. Nothing else about steps goes on Today.
- **Streaks tab › Steps** (new segment alongside the existing streak views):
  - This week's average so far, plus the per-day average still needed for each line.
  - The three weekly streak tiles, with 10k emphasised.
  - Weekly-average bars for 12 weeks with the 5k, 10k and 20k lines.
  - The day-streak chips.
  - Scrolling down: the last 14 days, monthly bars and the 10-week calendar.
- **The earlier Today steps card is dropped.** Step notifications stay limited to the 10k week streak: at-risk pace and milestones.
