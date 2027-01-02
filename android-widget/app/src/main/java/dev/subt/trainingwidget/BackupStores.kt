package dev.subt.trainingwidget

/**
 * What a backup holds. An explicit ALLOWLIST: a preferences store or data file that isn't in [STORES] / [FILES] is never exported, so a
 * new store (a new key store above all) can't leak by default. Everything left out is listed with its reason in [LEFT_OUT] /
 * [FILES_LEFT_OUT]; BackupStoresTest reads the source and fails when the app uses a store or file that is in neither list.
 * Pure: no Android calls here.
 *
 * ADDING A STORE: put it in [STORES] (with rules for its caches and per-phone keys) or in [LEFT_OUT] with the reason.
 */
object BackupStores {

    /** What happens to a key when a backup is restored. */
    enum class Keep {
        /** A setting: takes the backup's value; one the backup doesn't have goes back to its default. */
        SET,
        /** Dated answers and marks: the backup's are put back, others on the phone stay. */
        ADD,
        /**
         * Undo copies and "already written to intervals.icu / Hevy" marks. What the phone has always stays, and on the phone the backup
         * came from nothing is put back (a mark missing there was cleared on purpose), so a restore can't cause a second write.
         */
        GUARD,
        /** A list of ids already handled: the phone's and the backup's together. */
        UNION,
        /** Tied to widget numbers, which differ on every phone: only put back on the phone the backup came from. */
        PHONE,
        /** Never in a backup: keys, caches, "already sent" flags, per-phone state. */
        SKIP,
    }

    /** [named]: a key that ends in a name you typed (a race called "Key …"), so its words say nothing about secrets. [rules]: exact key, or a prefix ending in "*", to its [Keep]. An exact rule wins over a prefix, a longer prefix over a shorter one. */
    class Store(val name: String, val default: Keep = Keep.SET, val rules: Map<String, Keep> = emptyMap(), private val named: Regex? = null) {
        private val exact = rules.filterKeys { !it.endsWith("*") }
        private val prefixes = rules.filterKeys { it.endsWith("*") }.map { it.key.dropLast(1) to it.value }.sortedByDescending { it.first.length }

        fun keep(key: String): Keep = when {
            secretKey(key) && named?.containsMatchIn(key) != true -> Keep.SKIP
            key in exact -> exact.getValue(key)
            else -> prefixes.firstOrNull { key.startsWith(it.first) }?.second ?: default
        }
    }

    private fun rules(vararg r: Pair<Keep, List<String>>): Map<String, Keep> = r.flatMap { (k, l) -> l.map { it to k } }.toMap()

    const val MAIN = "training_widget"

    val STORES: List<Store> = listOf(
        // settings, your numbers, rules, PBs, gym names and hours (gym_name_*, gymh_*, gyms_v2, gyms_confirmed), step marks
        Store(MAIN, rules = rules(
            Keep.SKIP to listOf(
                // keys (also caught by [secretKey])
                "api_key", "rw_key*", "hevy_key*", "icu_key*",
                // caches of intervals.icu, the projection page and forecasts: they reload by themselves
                "form_miss", "day_totals", "form_cache", "snapshot", "long_history", "long_history_t", "load_index", "load_index_v2",
                "subt", "subt_page", "subt_reps", "subt_scanned_v2", "race_history", "pbs", "tt_dates", "seasons", "zones_v*", "coach_notes",
                "history_fetched", "gym_cache*", "rw_cache_*", "rw_calls_*", "rw_sig_*", "rw_nws_*", "rw_obs_*", "rw_wins_*", "rw_wloc_*",
                "rw_trip_locs", "rw_m15_mode",
                // state of the moment and trigger times
                "error", "refreshing_since", "rw_chain_next", "rw_watch_next", "rw_heads_at", "rw_rb_pause_until", "rw_station_last",
                "rw_tile_last", "rw_loc_last", "rw_loc_dismiss", "rw_watch_date", "rw_watch_reason", "rw_watch_off", "swap_progress", "swap_later_*", "swap_moved_*", "missed_ask",
                // this phone only: app updates, notices already sent, one-time questions, notification channels, the debug log switch
                "update_*", "seen_version", "notified_*", "history_fill_asked", "gym_hc_asked", "notify_channels_v15", "debug_log_*",
            ),
            Keep.ADD to listOf("rw_bike_*", "gym_done_*", "gym_avoid_*", "gym_pw_*", "gym_desc_tm_*", "gym_dismiss_*"),
            Keep.GUARD to listOf("build_push", "fitness_undo", "swap_undo", "swap_state_*", "swap_skip_*", "gym_undo", "gym_routine_ids", "gym_folder_id",
                "gym_link_backfilled_v2", "run_rating_*"),
            Keep.UNION to listOf("gym_copied", "coach_noted", "coach_seen", "runtgt_seen"),
            Keep.PHONE to listOf("style_*", "period_*"),
        )),
        Store("wifi_only"),
        Store("more_menu"),                                                               // ☰ More: the row of four, and which
        Store("calendar", rules = rules(Keep.SKIP to listOf("panel_px"))),               // panel width in this screen's pixels
        Store("step_curves", rules = rules(Keep.ADD to listOf("open_*", "closed_*"))),
        Store("answered_cards", default = Keep.ADD),
        Store("plan_widgets", rules = rules(Keep.SKIP to listOf("run_days", "run_days_at"))),
        // exact stays, city-centre choices, saved picks, limits, ranking orders
        Store("routes", rules = rules(Keep.ADD to listOf("limd_*"), Keep.SKIP to listOf("sum_*", "pace_fb", "pace_fb_at"))),
        Store("routemap", rules = rules(Keep.ADD to listOf("marks_*"))),
        Store("nav_run", rules = rules(Keep.SKIP to listOf("checkin_at", "checkin_finish", "checkin_fired"))),
        // the trip, its phases and home zone
        Store("travel", rules = rules(Keep.SKIP to listOf("note_at", "note_offer", "loc_applied", "focus_off_until", "left_today"))),
        Store("travel_writes", default = Keep.GUARD),                                     // walks already added to intervals.icu, the saved plan
        Store("travel_removed", default = Keep.GUARD),                                    // sessions a trip took off the calendar, for Undo
        // the planner: saved scenarios and ticks; the last read is a cache, and so is what was looked up for a race;
        // where you drive from stays on this phone; Undo belongs to this phone's calendar writes
        Store("planner", rules = rules(Keep.SKIP to listOf("data", "rc_*", "startAt", "findZip"), Keep.GUARD to listOf("undo"))),
        // races whose price you follow and the prices seen; races near you are looked up again
        Store("race_prices", rules = rules(Keep.SKIP to listOf("near"))),
        // when you charged or changed a battery, and the Stryd pod's levels; the watch's live level is of the moment
        Store("devices", default = Keep.ADD, rules = rules(Keep.SKIP to listOf("live"))),
        Store("busy_times", rules = rules(Keep.SKIP to listOf("cal_*"))),                  // the phone calendar's switch and ignored events belong to this phone
        // the miles you want to be told at, per pair; the list itself is read again from intervals.icu
        Store("shoes", default = Keep.SKIP, rules = rules(Keep.ADD to listOf("at_*", "told_*"))),
        Store("body_clock", rules = rules(Keep.ADD to listOf("c_*"))),                    // the time zone plan: wake and bed times, switches, short-trip answers
        // the switch, the list and a_<day> answers; an older backup without them leaves the phone's as they are
        Store("habits", default = Keep.ADD),
        // saved hikes and plans, the rule for a long drive, when Today shows them; the note is read again
        Store("hikes", rules = rules(Keep.SKIP to listOf("note_*"))),
        // Goals page: rings, their order at home and travelling, words, your own goals; not which closings were already celebrated
        Store("goals", rules = rules(Keep.SKIP to listOf("party_*", "synced_*", "watch_key", "watch_line", "watch_retry", "watch_fails", "face_key", "face_line", "face_retry", "face_fails"))),
        Store("awards", default = Keep.ADD),                                              // badges earned on the Streaks page
        Store("phases", rules = rules(Keep.ADD to listOf("pre_trip_fit*"))),
        Store("long_run", rules = rules(Keep.ADD to listOf("stomach_*", "skip_*"),
            Keep.SKIP to listOf("runs_at", "engine", "engine_at", "notify_checked", "notified", "notify_init"))),
        Store("long_boost", rules = rules(Keep.GUARD to listOf("ans_*", "rec_*", "res_*"), Keep.SKIP to listOf("offer", "checked", "checked_at"))),
        Store("mechanics", rules = rules(Keep.ADD to listOf("tue_rec_*"))),
        Store("load_pick", default = Keep.SKIP, rules = rules(Keep.GUARD to listOf("asked_*"))),   // the learned offset is read again daily
        Store("lt_watch", default = Keep.SKIP, rules = rules(Keep.ADD to listOf("kept_*"))),
        Store("issues", default = Keep.SKIP, rules = rules(Keep.SET to listOf("ignored"))),
        Store("past_walks", default = Keep.SKIP, rules = rules(Keep.GUARD to listOf("skips"))),
        Store("steps_check", default = Keep.SKIP, rules = rules(Keep.SET to listOf("use_lower", "daily"))),
        Store("food", rules = rules(Keep.GUARD to listOf("d_*", "ever", "cleanup"), Keep.SKIP to listOf("reminded", "cleanup_on", "drive_*", "goal_told", "over_told"))),
        Store("hevy_lib"),
        Store("gym_warmup", rules = rules(Keep.ADD to listOf("w_*"))),                    // warm-up steps, bar and plates; the sets you saved for a day
        Store("hevy_send", default = Keep.GUARD, rules = rules(Keep.SET to listOf("mem"))),
        Store("bike_drop", default = Keep.GUARD, rules = rules(Keep.SKIP to listOf("checked", "claim"))),   // rides taken off, for Undo
        Store("day_remove", default = Keep.GUARD),                                        // the last session you removed, for Undo
        // push_folder is a folder permission of this phone; brief_done is today's flag
        Store("wattson_coach", rules = rules(Keep.SKIP to listOf("push_folder", "brief_done"),
            Keep.ADD to listOf("race_km_*", "race_a_*", "race_b_*", "race_w_*"))),
        // what you entered for each race: checklist, carbs, start time, power plan, course
        Store("race_week", default = Keep.ADD, named = Regex("""^race_d\d{4}-\d\d-\d\d_""")),
    )

    /** Stores that are never exported, and why. */
    val LEFT_OUT: Map<String, String> = mapOf(
        "routes_keys" to "Strava and OpenRouteService keys and sign-in",
        "backup_auto" to "the backup's own state: the file's address and when it last saved, on this phone",
        "icu_undo" to "which changes were already announced on this phone",
        "travel_preview" to "the travel preview, off at midnight",
        "travel_geo" to "cache of town places, looked up again",
        "stays" to "the live-location override, for today only",
        "notify_queue" to "notifications waiting or sent",
        "notice_state" to "notices that wait, were swiped or hidden today on this phone",
        "notify_log" to "the last 30 notifications this phone showed",
        "widget_nudge" to "add-a-widget reminders already sent on this phone",
        "reports" to "which month's report you last opened on this phone",
        "run_store" to "when the copies of your runs were last read on this phone",
        "refresh_state" to "refresh times and job versions on this phone",
        "steps" to "daily steps, read again from intervals.icu, and a choice for today only",
        "steps_hc_write" to "step counts this phone's Health Connect had before a fix",
        "stryd_cp_alert" to "alerts already sent",
        "mech_monthly" to "report already sent",
        "sleep_nudge" to "tonight's reminder stopped",
        "hc_perms" to "Health Connect questions already asked on this phone",
        "wattson_live" to "a one-time hint already shown",
    )

    /** Data files in the app's own storage that a backup holds (what each is called in the backup → its path under filesDir). */
    val FILES: Map<String, String> = mapOf(
        "fixes" to "fixes.json",                 // the change log with Undo
        "gymlog" to "gymlog/done.json",          // finished gym logs, so a day isn't uploaded twice
        "told" to "wattson/told.json",           // "What you told me"
        "nav" to "nav",                          // routes kept offline (a folder)
        "race" to "race_week",                   // the course you picked for a race (a folder; in the file beside the offline routes)
    )

    /** Files and folders under filesDir that are never exported, and why. A folder that is partly backed up says so. */
    val FILES_LEFT_OUT: Map<String, String> = mapOf(
        "backups" to "the spare copies themselves",
        "routes" to "map data and Strava route files, kept 14 days and downloaded again",
        "terrain" to "map heights, downloaded again",
        "osmtiles" to "map pictures, downloaded again",
        "workouts" to "copies of intervals.icu workouts",
        "longrun" to "copies of intervals.icu runs and numbers worked out from them",
        "wattson" to "a run in progress and runs waiting to be sent (told.json is backed up)",
        "gymlog" to "a gym session in progress (done.json is backed up)",
        "long_history.json" to "copy of intervals.icu Fitness history",
        "battery.json" to "battery levels, read again from your runs' files",
        "mechanics.json" to "worked out again from intervals.icu",
        "rw_scoring.json" to "30 days of forecast checks, learned again",
        "hevy_lib.json" to "copy of your Hevy routines",
        "gym_hevy.json" to "copy of your Hevy workouts",
        "gym_routines_cache.json" to "copy of your Hevy routines",
        "gym_icu.json" to "copy of intervals.icu sessions",
        "gym_muscles.json" to "copy of Hevy's muscle groups",
        "gym_templates.json" to "copy of Hevy's exercise list",
        "library_cache.json" to "copy of the intervals.icu library",
        "years_cache.json" to "copy of intervals.icu history",
        "cadence_trend.json" to "worked out again from intervals.icu",
        "run_acts.json" to "copy of a year of intervals.icu activities, for the reports",
        "run_laps.json" to "copy of the laps of your intervals.icu runs",
        "run_days.json" to "copy of intervals.icu days (steps, sleep, Fitness)",
        "goals_days.json" to "copy of intervals.icu days for the Goals page",
        "goals_zones.json" to "minutes per zone, worked out again from intervals.icu",
        "goals_year.json" to "copy of intervals.icu week loads",
        "goals_beds.json" to "sleep start times, read again from Health Connect",
        "goals_nights.json" to "your nights, read again from Health Connect",
        "goals_moves.json" to "hours with a walk, worked out from Health Connect's steps",
        "compare_list.json" to "names and dates of your intervals.icu workouts, read again",
        "crashes.txt" to "crash reports of this phone",
        "debug.log" to "debug log of this phone",
    )

    fun store(name: String): Store? = STORES.firstOrNull { it.name == name }

    private val SECRET = Regex("""(^|[_\-])(api[_\-]?key|key|token|secret|password|passwd|passphrase|auth|authorization|bearer|cookie|credentials?)s?([_\-]|$)|^strava_|^ors(_|$)""",
        RegexOption.IGNORE_CASE)

    /**
     * A key name that looks like a key, token or sign-in: never exported and never restored, whichever store it is in. Only "_" and "-"
     * separate words, so a stay in a town called "… Key" isn't mistaken for one.
     */
    fun secretKey(key: String): Boolean = SECRET.containsMatchIn(key)
}
