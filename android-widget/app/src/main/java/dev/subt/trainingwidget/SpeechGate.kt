package dev.subt.trainingwidget

import android.media.AudioAttributes

/**
 * Which sounds count as "something else is playing" (pure, unit tested). Android tells an app only the usage of each active player, not
 * which app it belongs to, so ours are told apart by usage and number: the voice is one navigation-guidance player, push music is one
 * media player. Everything beyond that is another app.
 */
object PlaybackCheck {
    /** Short beeps and dings. Android's own touch sounds can stay listed as playing for good, so these never count. */
    private val IGNORED = setOf(
        AudioAttributes.USAGE_ASSISTANCE_SONIFICATION, AudioAttributes.USAGE_NOTIFICATION, AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
        7, 8, 9, // the three old "notification communication" usages
        AudioAttributes.USAGE_NOTIFICATION_EVENT,
    )

    /**
     * What else is playing, as a short text for the log; null when nothing is. [usages]: the active players' usages, null when they
     * couldn't be read (counts as playing). [voiceOn]: our line may be sounding. [ownMusic]: our push music is playing.
     */
    fun other(usages: List<Int>?, voiceOn: Boolean, ownMusic: Boolean): String? {
        if (usages == null) return "playback couldn't be read"
        var voice = if (voiceOn) 1 else 0
        var music = if (ownMusic) 1 else 0
        for (u in usages) {
            if (u in IGNORED) continue
            if (u == AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE && voice > 0) { voice--; continue }
            if (u == AudioAttributes.USAGE_MEDIA && music > 0) { music--; continue }
            return "another app's sound, usage $u"
        }
        return null
    }
}

/**
 * Decides when a line may be spoken and when it must stop, so the voice is never heard together with the audiobook (pure, unit tested;
 * [WattsonAudio] does the Android part). One line at a time, all calls on one thread:
 *
 *  - ask for audio focus, then wait for [QUIET_MS] of unbroken quiet, at most [WAIT_QUIET_MS]; otherwise the line is not said
 *  - while speaking, any other sound, any loss of focus or a line running past its limit stops the voice at once
 *  - focus goes back (so the book resumes) only once the voice is silent, and [TAIL_MS] later for Bluetooth headsets
 *  - after a line that was not said or was cut, no new try for [RETRY_AFTER_MS]
 *
 * The result is given exactly once per line: true only when the whole line was said.
 */
class SpeechGate(private val port: Port) {
    interface Port {
        /** Asks for audio focus; false when refused. */
        fun takeFocus(): Boolean
        fun giveBackFocus()
        /** What else is playing (for the log), or null when nothing is. [voiceOn]: our own line may be sounding. */
        fun other(voiceOn: Boolean): String?
        /** Starts speaking; false when the speech engine refused. */
        fun startVoice(text: String, id: String): Boolean
        fun stopVoice()
        fun voiceSilent(): Boolean
        /** The voice didn't stop when told to: restart the speech engine. */
        fun resetVoice()
        /** From just before a line to just after it: call [step] about every 100 ms, and when playback changes. */
        fun watch(on: Boolean)
        /** After [shutdown], once the voice is silent. */
        fun closed()
        fun log(msg: String)
    }

    companion object {
        /** How long to wait for the book to pause before giving up on a line. */
        const val WAIT_QUIET_MS = 3_000L
        /** This much unbroken quiet before speaking: a gap between sentences is not a pause. */
        const val QUIET_MS = 400L
        /** After a line could not be said: no new try (and no new pause of the book) for this long. */
        const val RETRY_AFTER_MS = 30_000L
        /** Between the end of the voice and giving focus back: a Bluetooth headset plays a little behind. */
        const val TAIL_MS = 300L
        /** Still speaking this long after being stopped: the speech engine is restarted... */
        const val RESET_MS = 1_500L
        /** ...and focus goes back at the latest after this. */
        const val RELEASE_MS = 3_000L

        /** The longest a line may take: 5 s for the engine to start, then about half normal reading speed. */
        fun limitMs(text: String): Long = 5_000L + text.length * 150L
    }

    private enum class State { IDLE, WAITING, SPEAKING, ENDING }

    @Volatile private var state = State.IDLE
    private var text = ""
    private var id = ""
    private var count = 0
    private var result: ((Boolean) -> Unit)? = null
    private var since = 0L
    private var quietSince: Long? = null
    private var said = false
    private var reset = false
    private var quietUntil = Long.MIN_VALUE
    private var closing = false

    val busy: Boolean get() = state != State.IDLE

    /** Inside a result: whether this line had started and was stopped partway. */
    var lastCut = false
        private set

    fun say(line: String, now: Long, done: (Boolean) -> Unit) {
        if (busy) { done(false); return }
        lastCut = false
        if (closing || now < quietUntil) { done(false); return }
        text = line; result = done
        since = now; quietSince = null; said = false; reset = false
        state = State.WAITING
        port.watch(true)
        if (!port.takeFocus()) {
            port.log("focus refused, not said, next try in 30 s (${spoken()})")
            release(now); return
        }
        step(now)
    }

    /** The clock and the playback check; does nothing between lines. */
    fun step(now: Long) {
        when (state) {
            State.IDLE -> Unit
            State.WAITING -> {
                val other = port.other(false)
                if (other == null) {
                    val q = quietSince ?: now.also { quietSince = it }
                    if (now - q >= QUIET_MS) { speak(now); return }
                } else quietSince = null
                if (now - since >= WAIT_QUIET_MS) {
                    port.log("no quiet within 3 s (${other ?: "only just quiet"}), not said, next try in 30 s (${spoken()})")
                    release(now)
                }
            }
            State.SPEAKING -> {
                val other = port.other(true)
                if (other != null) cut(other, now) else if (now - since >= limitMs(text)) cut("line past its time limit", now)
            }
            State.ENDING -> {
                val gone = now - since
                if (gone < TAIL_MS) return
                if (port.voiceSilent()) { release(now); return }
                if (gone >= RELEASE_MS) { port.log("voice still not reported silent after 3 s, focus given back"); release(now); return }
                if (gone >= RESET_MS && !reset) { reset = true; port.resetVoice() }
            }
        }
    }

    /** Another app took audio focus (for good or for a moment). */
    fun focusLost(now: Long) {
        when (state) {
            State.WAITING -> { port.log("focus lost before the line, not said, next try in 30 s (${spoken()})"); release(now) }
            State.SPEAKING -> cut("focus lost", now)
            else -> Unit
        }
    }

    /** The engine finished ([ok]) or failed line [lineId]; late news about an older line is ignored. */
    fun voiceEnded(lineId: String?, ok: Boolean, now: Long) {
        if (state != State.SPEAKING || lineId != id) return
        if (!ok) port.log("speech engine stopped or failed, not said (${spoken()})")
        said = ok
        state = State.ENDING; since = now
    }

    /** Stops for good: the voice first, focus once it is silent. An open line gets its result now. */
    fun shutdown(now: Long) {
        if (closing) return
        closing = true
        when (state) {
            State.IDLE -> port.closed()
            State.WAITING -> release(now)
            State.SPEAKING -> { cut("stopped", now); finish() }
            State.ENDING -> finish()
        }
    }

    private fun speak(now: Long) {
        port.log("quiet after ${now - since} ms, saying a line (${spoken()})")
        id = "w${++count}"
        state = State.SPEAKING; since = now
        if (!port.startVoice(text, id)) {
            port.log("speech engine refused the line, next try in 30 s")
            release(now)
        }
    }

    private fun cut(why: String, now: Long) {
        port.stopVoice()
        port.log("line cut after ${now - since} ms: $why (${spoken()})")
        lastCut = true; said = false
        state = State.ENDING; since = now
    }

    private fun release(now: Long) {
        if (!said) quietUntil = now + RETRY_AFTER_MS
        state = State.IDLE
        port.watch(false)
        port.giveBackFocus()
        val close = closing
        finish()
        if (close) port.closed()
    }

    private fun finish() { val r = result; result = null; r?.invoke(said) }

    /** The line for the log: its length only. */
    private fun spoken(): String = NavLogText.spoken(text)
}
