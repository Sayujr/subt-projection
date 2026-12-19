package dev.subt.trainingwidget

import kotlin.random.Random

/**
 * Every line Wattson speaks comes from here: fixed sentence patterns filled with real numbers. No generated text.
 * Each kind has 6–10 variants; [pick] never repeats one of the last 3 used for that kind. Pure; no Android.
 */
object WattsonWords {
    private val ONES = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
        "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
    private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")

    /** 0–99 in words ("thirty-four"). */
    fun under100(n: Int): String = when {
        n < 0 -> "minus " + under100(-n)
        n < 20 -> ONES[n]
        n < 100 -> TENS[n / 10] + if (n % 10 == 0) "" else "-" + ONES[n % 10]
        else -> n.toString()
    }

    /** Watts the way a runner says them: 234 "two thirty-four", 205 "two oh five", 200 "two hundred", 190 "one ninety". */
    fun watts(w: Int): String = when {
        w < 0 -> w.toString()
        w < 100 -> under100(w)
        w < 1000 -> {
            val h = w / 100; val r = w % 100
            when {
                r == 0 -> ONES[h] + " hundred"
                r < 10 -> ONES[h] + " oh " + ONES[r]
                else -> ONES[h] + " " + under100(r)
            }
        }
        else -> w.toString()
    }

    fun watts(w: Double): String = watts(Math.round(w).toInt())

    /** A duration for speech: "ninety seconds", "two minutes", "four and a half minutes", "an hour and ten minutes". */
    fun duration(sec: Int): String {
        val s = sec.coerceAtLeast(0)
        return when {
            s < 60 -> "${under100(s)} seconds"
            s == 60 -> "a minute"
            s < 100 -> "${under100(s)} seconds"
            s < 3600 -> {
                val m = s / 60; val half = s % 60 >= 25 && s % 60 <= 35
                when {
                    half -> "${under100(m)} and a half minutes"
                    else -> "${under100((s + 30) / 60)} minutes"
                }
            }
            else -> {
                val h = s / 3600; val m = (s % 3600 + 30) / 60
                val hs = if (h == 1) "an hour" else "${under100(h)} hours"
                if (m == 0) hs else "$hs and ${under100(m)} minutes"
            }
        }
    }

    /** "four" minutes as a whole number for "{min} minutes" lines. */
    fun minutes(sec: Int): String = under100(((sec + 30) / 60).coerceAtLeast(1))
}

/** Line kinds. Each maps to a variant list in [WattsonPhrases.TABLE]. */
enum class WKind {
    // P1 safety
    HR_CAP, DFA_LOW,
    // P2 step events
    REP_START, REP_START_LAST, MAIN_START, WARMUP_START, REST_START, COOLDOWN_START, HALFWAY, TURN_BACK, SECS30, NEXT_SOON, RECAP, RECAP_BEST,
    JUMP_AUTO, JUMP_AUTO_REST, JUMP_MANUAL, PAUSED, RESUMED, SENSOR_LOST, SENSOR_BACK, EXTRA_WORK, RUN_END, RUN_END_EASY, FUEL,
    // P3 band
    UNDER, OVER, OVER_EASY, BACK_IN,
    // P4 drift / fatigue / cadence
    HEAT, HR_UP_NOTE, HR_UP_WARN, DRIFT_NOTE, DRIFT_WARN, RUN_DRIFT_NOTE, RUN_DRIFT_WARN, EASE_OFF, EASE_BOTTOM, CAD_NUDGE, CAD_WARN,
    // P5 form
    FORM_GCT, FORM_VO, FORM_LSS, FORM_FP,
    // P6 praise / numbers
    STEADY, REST_DROP, NUMBERS,
    // answers to Talk to coach
    ANSWER_POWER, ANSWER_HR, ANSWER_REPS, ANSWER_NONE, QUIETER_OK, NEXT_OK, UNDO_OK,
}

class WattsonPhrases(private val rng: Random = Random.Default) {
    private val recent = HashMap<WKind, ArrayDeque<Int>>()

    /** The variant index to use for [kind]: random, but never one of the last 3 used (when there are more than 3). */
    fun pickIndex(kind: WKind): Int {
        val n = TABLE.getValue(kind).size
        val last = recent.getOrPut(kind) { ArrayDeque() }
        val free = (0 until n).filter { it !in last }.ifEmpty { (0 until n).toList() }
        val i = free[rng.nextInt(free.size)]
        last.addLast(i)
        while (last.size > minOf(3, n - 1)) last.removeFirst()
        return i
    }

    /** One spoken line of [kind] with its {placeholders} filled from [vars]. */
    fun say(kind: WKind, vars: Map<String, String> = emptyMap()): String = fill(TABLE.getValue(kind)[pickIndex(kind)], vars)

    companion object {
        fun fill(t: String, vars: Map<String, String>): String {
            var s = t
            vars.forEach { (k, v) -> s = s.replace("{$k}", v) }
            // a sentence that starts with a filled-in number word gets its capital ("Two twenty-five to two fifty.")
            return SENTENCE.replace(s) { m -> m.groupValues[1] + m.groupValues[2].uppercase() }
        }

        private val SENTENCE = Regex("(^|[.!?]\\s+)([a-z])")


        /** Every pattern. {n} rep number, {lo}/{hi}/{w} watts in words, {hr} bpm, {cad} spm, {d} a difference, {pct} percent, {dur} a duration. */
        val TABLE: Map<WKind, List<String>> = mapOf(
            WKind.HR_CAP to listOf(
                "Heart rate {hr}, over {cap}. Ease off.", "{hr} on the heart rate, that's over {cap}. Back off a little.",
                "Heart rate's at {hr}. Over your cap of {cap}, ease off.", "Over {cap}, heart rate {hr}. Ease off now.",
                "Heart rate {hr}. That's above {cap}, bring it down.", "Ease off, heart rate {hr} is over {cap}.",
                "Cap is {cap}, you're at {hr}. Easy does it."),
            WKind.DFA_LOW to listOf(
                "Alpha one {dfa}, under {ceil}. Back off a touch.", "Alpha one has dropped to {dfa}. Ease back a little.",
                "Your alpha one is {dfa}, below {ceil}. Take it down a notch.", "Alpha one {dfa}. That's past the line, ease off.",
                "Alpha one under {ceil}, at {dfa}. Settle the effort.", "Alpha one {dfa}. Back to the bottom of the band.",
                "Alpha one's low, {dfa}. Ease a touch."),
            WKind.REP_START to listOf(
                "Rep {n}. {lo} to {hi}. Let it build, don't chase it.", "Rep {n}, go. {lo} to {hi}. Smooth start.",
                "Here's rep {n}. {lo} to {hi}. Ease into it.", "Rep {n}. Band is {lo} to {hi}. Build into it.",
                "Rep {n} starting. {lo} to {hi}. Relaxed and steady.", "Off you go, rep {n}. {lo} to {hi}.",
                "Rep {n}. {lo} to {hi}. Find the rhythm first.", "Rep {n} now. {lo} to {hi}. Patient for the first minute."),
            WKind.REP_START_LAST to listOf(
                "Last rep. {lo} to {hi}. Let it build, don't chase it.", "Rep {n}, the last one. {lo} to {hi}.",
                "Final rep. {lo} to {hi}. Same as the others.", "Last one, rep {n}. {lo} to {hi}. Smooth.",
                "Rep {n}, last of the set. {lo} to {hi}. Stay controlled.", "Final rep now. {lo} to {hi}. Don't race it.",
                "Last rep. Band is {lo} to {hi}. Finish it well."),
            WKind.MAIN_START to listOf(
                "{dur} at {lo} to {hi}. Keep it relaxed.", "Main part now. {lo} to {hi} for {dur}.",
                "Settle in. {lo} to {hi}, {dur}.", "Here we go, {dur}. {lo} to {hi}, nice and easy.",
                "{lo} to {hi} for {dur}. Comfortable.", "On to the main part, {dur}. {lo} to {hi}.",
                "{dur} now. Stay between {lo} and {hi}."),
            WKind.WARMUP_START to listOf(
                "Warm-up. {dur}, easy.", "Easy warm-up, {dur}.", "Warm-up first. {dur}, nice and gentle.",
                "Let's warm up. {dur} easy.", "{dur} of warm-up. No rush.", "Warm-up, {dur}. Loosen up.", "Start easy. {dur} warm-up."),
            WKind.REST_START to listOf(
                "Easy now. {dur} to recover.", "Rest. {dur}, let it come down.", "Nice. {dur} easy.", "Recover, {dur}. Shake it out.",
                "{dur} rest. Breathe.", "Easy jog, {dur}.", "Rest now, {dur}. Loose shoulders.", "Good. {dur} of easy running."),
            WKind.COOLDOWN_START to listOf(
                "Cool-down. Nice work.", "That's the work done. Cool-down now.", "Cool-down, {dur}. Well done.",
                "Easy cool-down. Good session.", "All reps done. Cool down easy.", "Cool-down time. Nice job.", "Work's done. Easy for {dur}."),
            WKind.HALFWAY to listOf(
                "Halfway. Heart rate {hr}, cadence {cad}.", "Halfway through. {hr} on the heart rate, cadence {cad}.",
                "That's half. Heart rate {hr}, cadence {cad}.", "Halfway there. Cadence {cad}, heart rate {hr}.",
                "Half done. Heart rate {hr}. Cadence {cad}.", "Halfway. {w} average, heart rate {hr}.", "Halfway point. Heart rate {hr}, cadence {cad}. Hold it."),
            WKind.TURN_BACK to listOf(
                "Halfway, turn back.", "That's half the time. Turn around.", "Halfway. Time to head back.", "Turn back now, you're halfway.",
                "Half the run done. Turn for home.", "Halfway. Head home from here.", "Turn around, halfway."),
            WKind.SECS30 to listOf(
                "Thirty seconds, stay smooth.", "Thirty to go. Hold it.", "Last thirty seconds. Smooth.", "Thirty seconds. Keep the form.",
                "Thirty left. Stay tall.", "Half a minute. Relaxed.", "Thirty seconds, nearly there.", "Thirty to go, stay in the band."),
            WKind.NEXT_SOON to listOf(
                "Next rep in thirty seconds. {lo} to {hi}.", "Thirty seconds to rep {n}. {lo} to {hi}.", "Rep {n} in thirty. Get ready.",
                "Thirty seconds, then rep {n}.", "Get set, rep {n} in thirty seconds.", "Rep {n} coming up in thirty. {lo} to {hi}.",
                "Thirty seconds till the next one."),
            WKind.RECAP to listOf(
                "Rep {n}: {w}{band}.", "Rep {n} done. {w}{band}.", "That's rep {n}, {w}{band}.", "Rep {n}, {w} average{band}.",
                "Rep {n} in. {w}{band}.", "Good, rep {n}. {w}{band}.", "Rep {n} finished, {w}{band}."),
            WKind.RECAP_BEST to listOf(
                "Best rep so far.", "Your best one yet.", "Best of the set so far.", "That's the best rep.", "Best one today.", "Top rep so far.", "Cleanest rep yet."),
            WKind.JUMP_AUTO to listOf(
                "Looks like rep {n} started, I've moved there.", "Rep {n} has started, I've moved with you.", "You're into rep {n}, I've moved there.",
                "Picked up rep {n}, I'm with you.", "Rep {n} spotted, moved there.", "Seems rep {n} is on, I've moved there.", "Rep {n} it is. I've caught up."),
            WKind.JUMP_AUTO_REST to listOf(
                "Looks like the rest started, I've moved there.", "You're resting, I've moved there.", "Rest spotted, I've moved with you.",
                "Seems you've stopped the rep. Moved to the rest.", "Rest it is, I've caught up.", "Moved to the rest with you.", "Rest started, I'm with you."),
            WKind.JUMP_MANUAL to listOf(
                "Moved to {step}.", "Okay, {step}.", "Now on {step}.", "Done, {step}.", "Switched to {step}.", "{step} it is.", "Got it, {step}."),
            WKind.PAUSED to listOf(
                "Paused.", "Paused. Take your time.", "On pause.", "Paused, I'll wait.", "Holding here.", "Paused. Ready when you are.", "Clock's stopped."),
            WKind.RESUMED to listOf(
                "Back on. {dur} left.", "Going again. {dur} to go.", "Resumed, {dur} left.", "And we're off. {dur} left.",
                "Clock's running. {dur} to go.", "Back at it, {dur} left.", "Rolling again. {dur} left."),
            WKind.SENSOR_LOST to listOf(
                "Lost the {name}. Keep going, I'll reconnect.", "{name} dropped out. I'm reconnecting.", "No signal from the {name}. Trying again.",
                "The {name} went quiet. Reconnecting.", "{name} disconnected. Keep running.", "Lost {name}. I'll get it back.", "{name} signal gone for now."),
            WKind.SENSOR_BACK to listOf(
                "{name} is back.", "Got the {name} again.", "{name} reconnected.", "{name}'s back on.", "And the {name} is back.", "{name} signal's back.", "Reconnected the {name}."),
            WKind.EXTRA_WORK to listOf(
                "That's an extra effort, I'm counting it.", "Extra work spotted, counted.", "Bonus effort, I've logged it.", "Counting that as an extra rep.",
                "Extra push, noted.", "I see that effort, counting it.", "Extra bit of work, counted."),
            WKind.RUN_END to listOf(
                "That's the session. {reps} reps, average {w}. Nice work.", "Done. {reps} reps at {w} on average. Well run.",
                "Session done. {reps} reps, {w} average. Good job.", "All done. {reps} reps, average {w}.",
                "That's it. {reps} reps, {w} average. Nicely done.", "Finished. {reps} reps at {w}. Great work.", "Wrapped up. {reps} reps, average {w}."),
            WKind.RUN_END_EASY to listOf(
                "That's it, {dur}. Nice work.", "Run done, {dur}. Well done.", "Finished. {dur} in the bank.", "All done, {dur}. Good run.",
                "That's {dur}. Nicely done.", "Done for today, {dur}.", "Run complete, {dur}. Great job."),
            WKind.FUEL to listOf(
                "Fuel time.", "Time to fuel.", "Fuel up now.", "Take a gel now.", "Fuel time. Little and often.", "Time for some fuel.", "Fuel now, then settle back in."),
            WKind.UNDER to listOf(
                "Low in the band, {w}. A touch more.", "{w}, a little under. Lift it slightly.", "Under the band at {w}. Squeeze a bit more.",
                "{w}. Bit more, please.", "Slightly low, {w}. Nudge it up.", "A touch under, {w}. Pick it up a little.",
                "{w}, just under. A bit more push.", "You're at {w}, a little light. Up a touch."),
            WKind.OVER to listOf(
                "A bit high, {w}. Ease a touch.", "{w}, over the band. Back off slightly.", "Over the top at {w}. Settle it.",
                "{w}. A touch too much, ease off.", "Slightly high, {w}. Bring it back.", "{w}, a little hot. Ease it down.",
                "Over the band, {w}. Relax into it.", "Easy, {w} is over. Ease a touch."),
            WKind.OVER_EASY to listOf(
                "Over {hi}, ease off.", "{w}, above {hi}. Ease back.", "That's over {hi}. Keep it easy.", "Over {hi} at {w}. Slow it a touch.",
                "Easy run, stay under {hi}. Ease off.", "{w}. Under {hi}, please.", "Ease off, over {hi}."),
            WKind.BACK_IN to listOf(
                "That's it, {w}, right in.", "{w}, back in the band.", "Good, {w}. Right there.", "There it is, {w}.", "Back in, {w}. Hold that.",
                "{w}. Perfect, stay there.", "Nice, {w}, in the band.", "That's the spot, {w}."),
            WKind.HEAT to listOf(
                "Dew point {dew} today. I'll allow {bpm} beats of extra drift.", "It's humid, dew point {dew}. Allowing {bpm} extra beats.",
                "Sticky one, dew point {dew}. I'll give you {bpm} beats of slack.", "Dew point {dew}. Expect heart rate a little higher, I'll allow {bpm}.",
                "Warm and humid, dew point {dew}. {bpm} beats of allowance.", "Humid air, dew point {dew}. I'll be easy on drift, {bpm} beats.",
                "Dew point's {dew}. Heart rate will run high, allowing {bpm}."),
            WKind.HR_UP_NOTE to listOf(
                "Heart rate's up {d} at the same watts. Hold here.", "Same watts as rep 1, heart rate up {d}. Hold it.",
                "Heart rate {d} higher than rep 1 at this power. Steady.", "Up {d} beats on rep 1, same watts. Don't add more.",
                "{d} beats higher than rep 1. Hold here.", "Heart rate's climbing, up {d} at the same watts. Hold.",
                "Same power, {d} beats more. Stay put."),
            WKind.HR_UP_WARN to listOf(
                "Heart rate's up {d} at the same watts. No higher than this.", "Up {d} on rep 1 at the same power. Keep it here, don't push.",
                "{d} beats over rep 1, same watts. Hold it, no more.", "Heart rate up {d}. Stay where you are, no pushing.",
                "That's {d} beats up at the same watts. Hold steady.", "Up {d} at this power. Don't chase the top of the band.",
                "Heart rate {d} higher than rep 1. Keep a lid on it."),
            WKind.DRIFT_NOTE to listOf(
                "Heart rate drifting {pct} percent this rep. Hold here.", "Drift {pct} percent this rep. Steady.", "{pct} percent drift in this rep. Hold it.",
                "Heart rate's crept up {pct} percent. Stay put.", "This rep's drifting, {pct} percent. Hold here.", "Drift's at {pct} percent. Steady on.",
                "{pct} percent drift. Don't add more."),
            WKind.DRIFT_WARN to listOf(
                "Drift {pct} percent this rep. Hold it here, no higher.", "{pct} percent drift. Keep it where it is.", "Heart rate's drifted {pct} percent. No pushing.",
                "Drift up to {pct} percent. Hold, don't chase.", "{pct} percent drift this rep. Stay steady.", "That's {pct} percent drift. Hold here.",
                "Drift {pct} percent. Steady, no more."),
            WKind.RUN_DRIFT_NOTE to listOf(
                "Drift {pct} percent at the same watts. Ease a touch.", "Heart rate's up {pct} percent for the same power. Ease a touch.",
                "{pct} percent drift so far. A little easier.", "Drift's at {pct} percent. Back off a touch.", "Same watts, {pct} percent more heart rate. Ease a touch.",
                "Drifting {pct} percent. Just a touch easier.", "{pct} percent drift. Soften it a little."),
            WKind.RUN_DRIFT_WARN to listOf(
                "Drift {pct} percent at the same watts. Hold it easy.", "{pct} percent drift now. Keep it easy, no higher.", "Drift's up to {pct} percent. Easy does it.",
                "Heart rate's {pct} percent up for the same watts. Keep it gentle.", "{pct} percent drift. Stay easy.", "That's {pct} percent drift. Nice and easy now.",
                "Drift {pct} percent. Ease the power a touch."),
            WKind.EASE_OFF to listOf(
                "Two signs of fatigue now. Ease off.", "Heart rate and drift both say ease off.", "You're working harder for the same. Ease off.",
                "A couple of signs say back off. Ease off a little.", "Ease off. Your body's telling us twice.", "Two signals agree. Ease off.",
                "Fatigue's showing. Ease off now."),
            WKind.EASE_BOTTOM to listOf(
                "Ease to the bottom of the band.", "Drop to the bottom of the band.", "Bottom of the band from here.", "Settle at the bottom of the band.",
                "Take it to the low end of the band.", "Ease down to the bottom of the band.", "Low end of the band now."),
            WKind.CAD_NUDGE to listOf(
                "Cadence {cad}, quick light feet.", "Cadence {cad}. Quicker steps.", "{cad} cadence. Light and quick.", "Cadence is {cad}. Pick up the turnover.",
                "Cadence {cad}. Little quicker.", "{cad} steps. Quick feet.", "Cadence {cad}, a touch quicker."),
            WKind.CAD_WARN to listOf(
                "Cadence {cad}, that's too low, shorten your stride.", "Cadence down to {cad}. Shorter, quicker steps.", "{cad} is too low. Shorten your stride.",
                "Cadence {cad}. Short quick steps now.", "Too low, {cad}. Shorten up.", "Cadence {cad}, shorten your stride.", "{cad} cadence. Quicker, shorter steps."),
            WKind.FORM_GCT to listOf(
                "Ground time up {d} since rep 1. Quick contact.", "Ground contact up {d} milliseconds. Quick feet.", "Ground time's up {d}. Light contact.",
                "{d} more on the ground than rep 1. Quick off the floor.", "Ground time up {d}. Bounce off.", "Contact's {d} longer. Quick feet.",
                "Ground time {d} up on rep 1. Spring off."),
            WKind.FORM_VO to listOf(
                "Bouncing {d} centimetres more than rep 1. Run low.", "Vertical bounce up {d}. Stay low and smooth.", "More bounce, up {d}. Forward, not up.",
                "Bounce up {d} centimetres. Run tall but low.", "Up {d} on bounce. Push forward.", "{d} more bounce than rep 1. Smooth it out.",
                "Bouncing more, up {d}. Glide."),
            WKind.FORM_LSS to listOf(
                "Leg stiffness down {pct} percent since rep 1. Stay springy.", "Leg spring down {pct} percent. Pop off the ground.",
                "Stiffness down {pct} percent. Springy feet.", "Legs losing spring, down {pct} percent. Quick and light.",
                "Leg stiffness {pct} percent lower. Bounce back.", "Down {pct} percent on leg spring. Stay elastic.", "{pct} percent less spring. Light feet."),
            WKind.FORM_FP to listOf(
                "Form power up {d} points since rep 1. Relax your shoulders.", "Form power's up {d}. Run relaxed.", "Up {d} on form power. Loose and smooth.",
                "Form power {d} points higher. Waste less, relax.", "Form power up {d}. Easy shoulders.", "{d} points more form power. Smooth it out.",
                "Form power climbing, up {d}. Relax."),
            WKind.STEADY to listOf(
                "Two minutes steady in the band. Lovely.", "Locked in, two minutes in the band.", "Nice and steady, right in the band.",
                "Two minutes right on it. Good.", "Steady as you like. Keep that.", "Great control, two minutes in.", "That's beautifully steady."),
            WKind.REST_DROP to listOf(
                "Heart rate dropped {d} in a minute. Good recovery.", "Down {d} in a minute. Recovering well.", "{d} beats down already. Nice.",
                "Heart rate's down {d}. Good sign.", "Dropped {d} in the first minute. Good.", "{d} beats in a minute. Recovering nicely.",
                "Down {d}. You're recovering well."),
            WKind.NUMBERS to listOf(
                "{min} minutes in. {w}, heart rate {hr}.", "{min} minutes. Power {w}, heart rate {hr}.", "At {min} minutes. {w} and {hr}.",
                "{min} minutes done. {w}, heart rate {hr}. Good.", "{min} minutes in, {w}. Heart rate {hr}.", "Time check, {min} minutes. {w}, heart rate {hr}.",
                "{min} minutes. Heart rate {hr}, {w}."),
            WKind.ANSWER_POWER to listOf("{w}.", "{w} watts.", "You're at {w}.", "{w} right now.", "Power {w}.", "{w}, real time.", "That's {w}."),
            WKind.ANSWER_HR to listOf("Heart rate {hr}.", "{hr}.", "{hr} beats.", "You're at {hr}.", "Heart rate's {hr}.", "{hr} right now.", "That's {hr}."),
            WKind.ANSWER_REPS to listOf("{n} reps left.", "{n} to go.", "{n} more.", "{n} reps to go.", "Still {n} left.", "{n} left.", "{n} more reps."),
            WKind.ANSWER_NONE to listOf("No reading yet.", "Nothing yet.", "No signal for that yet.", "I don't have that yet.", "No number yet.", "Not reading that yet.", "No data yet."),
            WKind.QUIETER_OK to listOf("Okay, I'll talk less.", "Sure, quieter.", "Got it, less talk.", "Fine, I'll keep it short.", "Okay, quieter now.", "Understood, less from me.", "Right, I'll ease up."),
            WKind.NEXT_OK to listOf("Moving to the next step.", "Next step.", "Okay, next one.", "On to the next step.", "Skipping ahead.", "Next step, done.", "Moving on."),
            WKind.UNDO_OK to listOf("Undone.", "Okay, back where we were.", "Undone, moved back.", "Done, put it back.", "Reverted.", "Back to before.", "Undo done."),
        )
    }
}

/** Fixed voice commands for Talk to coach; anything else is ignored. Pure. */
object WattsonCommands {
    enum class Cmd { QUIETER, POWER, HR, NEXT, REPS_LEFT, UNDO }

    fun parse(heard: String?): Cmd? {
        val t = heard?.lowercase()?.replace(Regex("[^a-z' ]"), " ")?.replace(Regex("\\s+"), " ")?.trim() ?: return null
        if (t.isEmpty()) return null
        return when {
            t.contains("undo") -> Cmd.UNDO
            t.contains("quieter") || t.contains("quiet down") || t.contains("too much") -> Cmd.QUIETER
            t.contains("next step") -> Cmd.NEXT
            t.contains("reps left") || (t.contains("how many") && t.contains("rep")) -> Cmd.REPS_LEFT
            t.contains("heart rate") || t.contains("heart") -> Cmd.HR
            t.contains("power") || t.contains("watts") -> Cmd.POWER
            else -> null
        }
    }
}
