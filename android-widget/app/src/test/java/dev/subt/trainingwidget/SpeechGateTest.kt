package dev.subt.trainingwidget

import android.media.AudioAttributes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The voice is never heard together with the audiobook: [SpeechGate] and [PlaybackCheck] with an invented phone. */
class SpeechGateTest {
    /** A phone whose sounds the test sets; [log] keeps the order things happened in. */
    private class Phone : SpeechGate.Port {
        var focusOk = true
        var other: String? = null
        var engineOk = true
        /** What the voice does when told to stop. */
        var stops = true
        var voice = false
        var id = ""
        val calls = ArrayList<String>()
        val lines = ArrayList<String>()
        override fun takeFocus(): Boolean { calls += "focus"; return focusOk }
        override fun giveBackFocus() { calls += if (voice) "back WHILE SPEAKING" else "back" }
        override fun other(voiceOn: Boolean): String? = other
        override fun startVoice(text: String, id: String): Boolean {
            if (!engineOk) return false
            calls += if (other != null) "speak OVER THE BOOK" else "speak"
            voice = true; this.id = id; return true
        }
        override fun stopVoice() { calls += "stop"; if (stops) voice = false }
        override fun voiceSilent() = !voice
        override fun resetVoice() { calls += "reset"; voice = false }
        override fun watch(on: Boolean) { calls += if (on) "watch" else "unwatch" }
        override fun closed() { calls += "closed" }
        override fun log(msg: String) { lines += msg }
    }

    private val phone = Phone()
    private val gate = SpeechGate(phone)
    private val results = ArrayList<Boolean>()
    private var now = 1_000_000L
    private val line = "Two minutes at the target." // 26 letters: limit 8.9 s

    private fun say(text: String = line) = gate.say(text, now) { results += it }
    private fun run(ms: Long) { val end = now + ms; while (now < end) { now += 100; gate.step(now) } }
    private fun startSpeaking() { say(); run(SpeechGate.QUIET_MS); assertTrue(phone.voice) }

    @Test fun saysALineAndGivesFocusBackAfterTheTail() {
        say()
        run(300)
        assertFalse("300 ms of quiet is not enough", phone.voice)
        run(100)
        assertTrue(phone.voice)
        run(2_000)
        phone.voice = false
        gate.voiceEnded(phone.id, true, now)
        run(200)
        assertFalse("focus kept during the tail", "back" in phone.calls)
        assertTrue(results.isEmpty())
        run(100)
        assertEquals(listOf("watch", "focus", "speak", "unwatch", "back"), phone.calls)
        assertEquals(listOf(true), results)
        assertFalse(gate.busy); assertFalse(gate.lastCut)
        // and the next line can follow at once
        startSpeaking()
    }

    @Test fun aGapBetweenSentencesIsNotQuiet() {
        phone.other = "book"
        say()
        // 300 ms gaps in a book that keeps going
        repeat(6) { phone.other = null; run(300); phone.other = "book"; run(200) }
        assertFalse("speak" in phone.calls)
        assertEquals(listOf(false), results)
        assertEquals("back", phone.calls.last())
        assertEquals(1, phone.lines.size)
    }

    @Test fun givesUpAfter3sAndRestsFor30s() {
        phone.other = "book"
        say()
        run(2_900); assertTrue(results.isEmpty())
        run(100); assertEquals(listOf(false), results)
        phone.other = null
        run(29_900)
        say()
        assertEquals(listOf(false, false), results)
        assertEquals("the book is not paused again", 1, phone.calls.count { it == "focus" })
        run(100)
        startSpeaking()
    }

    @Test fun bookStartingMidLineCutsItAtOnce() {
        startSpeaking()
        run(500)
        phone.other = "book"
        gate.step(now + 10) // the playback change, before the next poll
        assertFalse(phone.voice)
        assertEquals("stop", phone.calls.last())
        assertTrue(gate.lastCut)
        run(400)
        assertEquals(listOf(false), results)
        assertEquals("back", phone.calls.last())
        assertTrue(phone.lines.any { it.startsWith("line cut") && it.endsWith("(26 chars)") })
        assertTrue("never the words", phone.lines.none { "minutes" in it })
        // not repeated while the 30 s run
        phone.other = null
        say(); assertEquals(listOf(false, false), results); assertFalse(gate.lastCut)
    }

    @Test fun losingFocusCutsTheLineOnce() {
        startSpeaking()
        gate.focusLost(now)
        assertFalse(phone.voice)
        gate.focusLost(now); gate.voiceEnded(phone.id, true, now)
        run(1_000)
        assertEquals(1, phone.calls.count { it == "stop" })
        assertEquals(listOf(false), results)
    }

    @Test fun losingFocusWhileWaitingMeansNotSaid() {
        say(); run(200)
        gate.focusLost(now)
        run(1_000)
        assertFalse("speak" in phone.calls)
        assertEquals(listOf(false), results)
    }

    @Test fun focusRefused() {
        phone.focusOk = false
        say()
        assertEquals(listOf(false), results)
        assertFalse(gate.busy)
        assertEquals("unwatch", phone.calls[2])
    }

    @Test fun aLongLineIsAllowedAndAHungOneIsStoppedBeforeFocusGoesBack() {
        val long = "word ".repeat(40) // 200 letters: 35 s, the old fixed limit was 15 s
        say(long); run(400)
        run(34_000)
        assertTrue(phone.voice); assertTrue(results.isEmpty())
        run(1_000)
        assertFalse(phone.voice)
        run(300)
        assertEquals(listOf("stop", "unwatch", "back"), phone.calls.takeLast(3))
        assertEquals(listOf(false), results)
    }

    @Test fun focusWaitsForAVoiceThatIsSlowToStop() {
        phone.stops = false
        startSpeaking()
        phone.other = "book"
        run(1_000)
        assertFalse("back WHILE SPEAKING" in phone.calls)
        assertTrue(results.isEmpty())
        run(1_000)
        assertEquals(listOf("stop", "reset", "unwatch", "back"), phone.calls.takeLast(4))
        assertEquals(listOf(false), results)
    }

    @Test fun engineErrors() {
        startSpeaking()
        phone.voice = false
        gate.voiceEnded("w0", true, now) // late news about another line
        assertTrue(results.isEmpty())
        gate.voiceEnded(phone.id, false, now)
        run(300)
        assertEquals(listOf(false), results)
        run(30_000)
        phone.engineOk = false
        say(); run(400)
        assertEquals(listOf(false, false), results)
        assertFalse(gate.busy)
    }

    @Test fun shutdownMidLineStopsTheVoiceFirst() {
        startSpeaking()
        gate.shutdown(now)
        assertFalse(phone.voice)
        assertEquals(listOf(false), results)
        assertFalse("closed" in phone.calls)
        run(300)
        assertEquals(listOf("stop", "unwatch", "back", "closed"), phone.calls.takeLast(4))
        gate.shutdown(now)
        say()
        assertEquals(listOf(false, false), results)
        assertEquals(1, phone.calls.count { it == "closed" })
    }

    @Test fun shutdownWhileWaitingOrIdle() {
        say(); run(100)
        gate.shutdown(now)
        assertEquals(listOf("unwatch", "back", "closed"), phone.calls.takeLast(3))
        assertEquals(listOf(false), results)
        val p = Phone()
        SpeechGate(p).shutdown(now)
        assertEquals(listOf("closed"), p.calls)
    }

    @Test fun aNewLineFromTheResultIsRefusedOrStartedCleanly() {
        startSpeaking()
        val inner = ArrayList<Boolean>()
        // busy: refused at once, the running line is untouched
        gate.say("Second.", now) { inner += it }
        assertEquals(listOf(false), inner)
        assertTrue(phone.voice); assertTrue(results.isEmpty())
    }

    @Test fun tellsOurSoundsFromAnotherApps() {
        val nav = AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
        val media = AudioAttributes.USAGE_MEDIA
        val beep = AudioAttributes.USAGE_ASSISTANCE_SONIFICATION
        fun other(vararg u: Int, voice: Boolean = false, music: Boolean = false) = PlaybackCheck.other(u.toList(), voice, music)
        assertNull(other())
        assertNull(other(beep, AudioAttributes.USAGE_NOTIFICATION))
        // our own voice and music never cut the line
        assertNull(other(nav, voice = true))
        assertNull(other(nav, media, beep, voice = true, music = true))
        // the book, however its app labels it
        assertNotNull(other(nav, media, voice = true))
        assertNotNull(other(nav, media, media, voice = true, music = true))
        for (u in listOf(media, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN, AudioAttributes.USAGE_ASSISTANT,
            AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)) assertNotNull(other(u))
        // another voice (a map app, or our other process)
        assertNotNull(other(nav))
        assertNotNull(other(nav, nav, voice = true))
        // can't tell: counts as playing
        assertNotNull(PlaybackCheck.other(null, voiceOn = true, ownMusic = false))
    }
}
