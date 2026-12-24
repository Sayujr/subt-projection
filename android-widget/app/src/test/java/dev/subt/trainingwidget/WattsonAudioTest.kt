package dev.subt.trainingwidget

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Looper
import android.speech.tts.TextToSpeech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTextToSpeech
import java.util.concurrent.TimeUnit

/** The real [WattsonAudio] on a simulated phone: never speaks over a playing book, and gives focus back late enough. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WattsonAudioTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()
    private val am = shadowOf(ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
    private val results = ArrayList<Boolean>()

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun playing(usage: Int) = am.setActivePlaybackConfigurationsFor(listOf(AudioAttributes.Builder().setUsage(usage).build()))

    private fun audio(): WattsonAudio {
        val a = WattsonAudio(ctx, "book", null)
        a.start(); idle(0)
        shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).onInitListener.onInit(TextToSpeech.SUCCESS)
        idle(0)
        return a
    }

    private fun spoken(): String? = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).lastSpokenText

    @Test fun speaksAfterQuietAndGivesFocusBackAfterTheTail() {
        val a = audio()
        a.say("Test line") { results += it }
        idle(350)
        assertNull(spoken())
        assertNotNull(am.lastAudioFocusRequest)
        idle(100)
        assertEquals("Test line", spoken())
        // the simulated engine is done at once: only the tail is left
        assertNull(am.lastAbandonedAudioFocusRequest)
        idle(500)
        assertNotNull(am.lastAbandonedAudioFocusRequest)
        assertEquals(listOf(true), results)
    }

    @Test fun neverSpeaksOverABookThatKeepsPlaying() {
        val a = audio()
        playing(AudioAttributes.USAGE_MEDIA)
        a.say("Test line") { results += it }
        idle(3_200)
        assertNull(spoken())
        assertEquals(listOf(false), results)
        assertNotNull(am.lastAbandonedAudioFocusRequest)
        assertTrue(!a.busy)
    }
}
