package dev.subt.trainingwidget

/**
 * The 17 Android notification categories (channels) and which notification id goes out on which. Pure: no Android calls here, so the
 * mapping and the one-time migration decision are unit tested. [Notifier.ensureChannels] does the Android side.
 *
 * "Alert" = sound (IMPORTANCE_DEFAULT or higher; normally shows on the watch). "Silent" = shade only (IMPORTANCE_LOW).
 * The in-app per-type switches ([NotifySettings]) are separate and unchanged: a type that is off in the app never reaches Android.
 */
object NotifyChannels {
    // Android's importance values (same numbers as NotificationManager.IMPORTANCE_*), kept here so this file stays pure.
    const val IMP_NONE = 0
    const val IMP_MIN = 1
    const val IMP_LOW = 2
    const val IMP_DEFAULT = 3
    const val IMP_HIGH = 4

    data class Channel(val id: String, val name: String, val importance: Int, val description: String)

    const val LOAD = "c_load"
    const val RW_TODAY = "c_rw_today"
    const val RW_AHEAD = "c_rw_ahead"
    const val GYM = "c_gym"
    const val WATCH = "c_watch"
    const val HEALTH = "c_health"
    /** Kept from earlier versions ([SleepNudge]). */
    const val BEDTIME = "sleep_nudge"
    /** Kept from earlier versions ([WattsonService.END_CHANNEL]); the watch prompts now go out here too. */
    const val WATTSON_END = "wattson_end"
    /** Kept from earlier versions ([WattsonService.CHANNEL]). */
    const val WATTSON_LIVE = "wattson_live"
    const val RECOVERY = "c_recovery"
    const val CHANGES = "c_changes"
    const val REPORTS = "c_reports"
    const val MOTIVATION = "c_motivation"
    const val TRAVEL = "c_travel"
    const val APP = "c_app"
    /** Phone navigation's live card and its "Navigation stopped" notice: silent. Not the old "navigation" id, which could alert. */
    const val NAV = "c_nav"
    /** A turn / off-route / turnaround cue that couldn't be spoken (the book didn't pause): alert, with a vibration per cue type. */
    const val NAV_ALERT = "c_nav_alert"
    /** The channel phone navigation used before it joined this table (could alert); deleted by [NavService.ensureChannel]. */
    const val OLD_NAV = "navigation"

    /** The 17 categories, in order. */
    val CHANNELS = listOf(
        Channel(LOAD, "Running load", IMP_LOW, "Wed load pace · load gap by Fri · fitness trend · week outlook · taper"),
        Channel(RW_TODAY, "Run windows", IMP_DEFAULT, "Today's workout + windows · 1h30 left · too tight · missed · night/treadmill · not done · streak at stake · charge before a run"),
        Channel(RW_AHEAD, "Run windows · ahead", IMP_LOW, "Tomorrow's windows · window changed · at-risk days · missed-session options"),
        Channel(GYM, "Gym", IMP_DEFAULT, "After your run · closing · last call · special hours · missed gym moved"),
        Channel(WATCH, "Answer from watch", IMP_DEFAULT, "Yesterday's load pick · long-run boost · carbs/RPE · 7pm bike check"),
        Channel(HEALTH, "Health alerts", IMP_DEFAULT, "Resting HR spike · race morning · not back from a run (check-in) · weigh in · close the day · weight goal no longer fits"),
        Channel(BEDTIME, "Bedtime before an early run", IMP_DEFAULT, "When tomorrow's run needs an early night"),
        Channel(WATTSON_END, "Wattson run ended", IMP_HIGH, "Run ended · Undo (60 s) · watch prompts"),
        Channel(WATTSON_LIVE, "Wattson live run", IMP_LOW, "The live coach while you run"),
        Channel(NAV, "Navigation", IMP_LOW, "Next-turn card while the phone navigates · navigation stopped"),
        Channel(NAV_ALERT, "Navigation alerts", IMP_DEFAULT, "Turn, off route or turnaround when the voice can't speak over your book"),
        Channel(RECOVERY, "Recovery & daily checks", IMP_LOW, "Morning check · last night · steps week at risk · food check"),
        Channel(CHANGES, "Changes & data fixes", IMP_LOW, "Numbers differ · notices of the app's own changes (Undo)"),
        Channel(REPORTS, "Reports & insights", IMP_LOW, "Long-run report · eFTP high · Stryd CP · weekly streak · wins · your report · mechanics report · last week's food · backup reminders"),
        Channel(MOTIVATION, "Motivation", IMP_LOW, "Why it matters · lift progress · missed-day recovery · usual gym time"),
        Channel(TRAVEL, "Travel", IMP_LOW, "Plan for tomorrow · long run due · steps to 20k · home again · up next · Friday hikes"),
        Channel(APP, "App", IMP_LOW, "Update ready · add-a-widget reminders"),
    )

    fun channel(id: String): Channel? = CHANNELS.firstOrNull { it.id == id }

    /** Where an id not listed in [channelOrNull] goes (a notification added later without a mapping): shade only, never dropped. */
    const val FALLBACK = REPORTS

    /** The channel of every notification id the app posts; null for an id this table doesn't know. */
    fun channelOrNull(id: Int): String? = when (id) {
        // Running load
        4, 70, 71, 72, 73 -> LOAD                 // taper off target, Wed load pace, load gap (one-tap add), fitness trend, week at risk
        196 -> LOAD                               // good time for a faster session ([XFactorNotify.ID])
        197 -> LOAD                               // the taper starts ([RaceNotify.TAPER_ID])
        // Run windows (today, alert)
        8, 7 -> RW_TODAY                          // today's workout (+ today's windows), workout not done
        24, 25 -> RW_TODAY                        // window missed (+ night run / treadmill fallback), 1h30 left / too tight / possible again
        200, 201 -> RW_TODAY                      // charge before the next run, strap dying or not worn ([DeviceNotify])
        204 -> APP                                // "Show this less often?" ([NoticeOrder.ASK_ID])
        202 -> RW_TODAY                           // heading over several notices ([NoticeOrder]); goes out on its first notice's channel
        80 -> RW_TODAY                            // streak at stake
        // Run windows · ahead (silent)
        20, 21, 22, 23 -> RW_AHEAD                // tomorrow's windows, window changed, missed-session options, at-risk days
        // Gym
        60, 61, 62, 63, 65 -> GYM                 // special hours, after your run, closing, last call, run then gym
        67 -> GYM                                 // missed gym moved ([GymRollRun.NOTIFY_ID])
        // Answer from watch
        66 -> WATCH                               // 7pm bike check ([BikeDrop])
        75, 76 -> WATCH                           // long-run boost question and its tap result ([LongBoostNotify])
        160, 161 -> WATCH                         // yesterday's load pick ([LoadPickNotify.IDS]); a tap's result replaces it on the same id
        178 -> WATCH                              // carbs / RPE after a long run ([LongRunNotify.ASK_ID])
        // Health alerts
        2 -> HEALTH                               // resting HR spike
        120 -> HEALTH                             // race morning ([PhaseNotify.RACE_MORNING_ID])
        123, 124, 126, 128 -> HEALTH              // weigh in, close the day in Cadence, goal no longer fits, week running over ([FoodAlerts])
        0x4E51 -> HEALTH                          // not back yet? check-in reminder ([NavCheckIn.NOTE_ID])
        // Navigation
        0x4E41, 0x4E44 -> NAV                     // live next-turn card ([NavService.NOTE_ID]), navigation stopped ([NavService.STOPPED_ID])
        0x4E45 -> NAV_ALERT                       // cue that couldn't be spoken ([NavService.CUE_ID])
        // Bedtime, Wattson
        150 -> BEDTIME                            // [SleepNudge]
        141 -> WATTSON_END                        // run ended with Undo ([WattsonService.END_NOTE_ID]) and watch prompts ([WattsonWatchPrompt.ID])
        140 -> WATTSON_LIVE                       // [WattsonService.NOTE_ID]
        // Recovery & daily checks
        LastNight.ID -> RECOVERY                  // last night outside your usual range
        1 -> RECOVERY                             // morning check
        116 -> RECOVERY                           // 10k steps week at risk
        121 -> RECOVERY                           // food check
        // Changes & data fixes
        6 -> CHANGES                              // numbers differ from intervals.icu
        118 -> CHANGES                            // steps differ from intervals.icu ([StepsCheckRun.NOTICE_ID])
        122 -> CHANGES                            // gym session without a load ([GymLink.NO_LOAD_ID])
        68, 69 -> CHANGES                         // undo result, intervals.icu updated ([IcuUndo])
        74 -> CHANGES                             // one-tap add result (Undo) ([PhaseNotify.LOAD_ADD_RESULT_ID])
        115, 117, 119 -> CHANGES                  // walks from steps added (Undo), walk to add, past days' walks added (Undo)
        // Reports & insights
        3, 5 -> REPORTS                           // eFTP high, weekly streak result
        83, 84, 85, 86, 87, 88 -> REPORTS         // wins / back to best, monthly recap
        177 -> REPORTS                            // long-run report
        191 -> REPORTS                            // Stryd CP above yours
        205, 206, 207 -> REPORTS                  // towards sub-3: after SubT, after a 5K, monthly ([GoalNotify])
        192 -> REPORTS                            // monthly mechanics report
        193 -> REPORTS                            // shoes past the miles you set ([ShoesNotify.NOTIFY_ID])
        125, 127, 129 -> REPORTS                  // last week's food, scale result, good week ([FoodAlerts.WEEK_ID])
        199 -> REPORTS                            // a watched race's price changed or is about to ([PriceWatch.ID])
        203 -> REPORTS                            // "2 more to read" ([NoticeOrder])
        198 -> REPORTS                            // a race's price goes up ([RaceNotify.PRICE_ID])
        195 -> REPORTS                            // backup due, or not saved for 14 days
        // Motivation
        81, 82, 89 -> MOTIVATION                  // lift progress, why it matters, missed-day recovery
        64 -> MOTIVATION                          // your usual gym time
        // Travel
        109 -> TRAVEL                             // time zone plan reminders ([BodyClockAlarm.NOTE_ID])
        110, 111, 112, 113, 114 -> TRAVEL         // plan for tomorrow, long run due, steps to 20k, home again, up next
        194 -> TRAVEL                             // Friday hikes ([HikeNotify.NOTIFY_ID])
        // App
        40 -> APP                                 // update ready
        130, 131 -> APP                           // add-a-widget reminders ([WidgetNudge])
        else -> null
    }

    fun channelFor(id: Int): String = channelOrNull(id) ?: FALLBACK

    // ---- migration from the channels of earlier versions

    /** The per-group channels of earlier versions, deleted after the one-time migration. */
    val OLD_GROUP_CHANNELS = listOf("n_rw", "n_load", "n_gym", "n_mot", "n_other")
    /** The watch prompts' own channel of earlier versions (now in [WATTSON_END]). */
    const val OLD_WATCH_PROMPTS = "wattson_watch"
    val OLD_CHANNELS = OLD_GROUP_CHANNELS + OLD_WATCH_PROMPTS

    /** The channel an id went out on before this version (null: its channel id is kept, so nothing to carry over). */
    fun oldChannelOf(id: Int): String? = when (id) {
        140, 150 -> null
        0x4E41, 0x4E44, 0x4E45, 0x4E51 -> null   // navigation had its own channel ([OLD_NAV]), never a group one
        141 -> OLD_WATCH_PROMPTS   // the run-ended notice already used [WATTSON_END]; the watch prompts move into it
        20, 21, 22, 23, 24, 25 -> "n_rw"
        60, 61, 62, 63, 64, 65, 66, 67 -> "n_gym"
        70, 71, 72, 73, 74, 75, 76, 160, 161 -> "n_load"
        in 80..89 -> "n_mot"
        else -> "n_other"
    }

    /** Every notification id the app posts today (see [channelOrNull]). */
    val KNOWN_IDS: List<Int> = listOf(LastNight.ID, 1, 2, 3, 4, 5, 6, 7, 8, 20, 21, 22, 23, 24, 25, 40, 60, 61, 62, 63, 64, 65, 66, 67, 68, 69,
        70, 71, 72, 73, 74, 75, 76, 80, 81, 82, 83, 84, 85, 86, 87, 88, 89, 109, 110, 111, 112, 113, 114, 115, 116, 117, 118, 119, 120, 121, 122, 123, 124, 125, 126, 127, 128, 129,
        130, 131, 140, 141, 150, 160, 161, 177, 178, 191, 192, 193, 194, 195, XFactorNotify.ID, RaceNotify.TAPER_ID, RaceNotify.PRICE_ID, PriceWatch.ID, DeviceNotify.ID, DeviceNotify.STRAP_ID, NoticeOrder.NOW_ID, NoticeOrder.LATER_ID, NoticeOrder.ASK_ID, GoalNotify.SUBT_ID, GoalNotify.TEST_ID, GoalNotify.MONTH_ID, 0x4E41, 0x4E44, 0x4E45, 0x4E51)

    /** The old channels whose types now go out on [newChannel]. */
    fun sourcesOf(newChannel: String): List<String> =
        KNOWN_IDS.filter { channelFor(it) == newChannel }.mapNotNull { oldChannelOf(it) }.distinct()

    /**
     * The importance a new channel starts with. [old] holds the importance of each old channel feeding it (null = that channel never
     * existed). With no old channel, the recommended one. Otherwise the user's choice carries over: blocked (NONE) or silent (LOW / MIN)
     * stay that way; an old channel left on (or raised) gives the recommended importance. When old channels disagree, the most
     * audible of them wins (so nothing the user still wanted is hidden), never louder than recommended.
     */
    fun startImportance(recommended: Int, old: List<Int?>): Int {
        val known = old.filterNotNull().filter { it >= IMP_NONE }   // IMPORTANCE_UNSPECIFIED (-1000) counts as unknown
        if (known.isEmpty()) return recommended
        return minOf(recommended, known.maxOrNull() ?: recommended)
    }

    /** True when [importance] makes no sound (blocked, min or low). */
    fun silent(importance: Int) = importance < IMP_DEFAULT
}
