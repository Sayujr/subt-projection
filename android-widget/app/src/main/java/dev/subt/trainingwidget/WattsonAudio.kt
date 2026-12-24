package dev.subt.trainingwidget

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Wattson's sound, in the service process. Everything runs on the main looper.
 *
 *  - Speech: offline [TextToSpeech]. When Wattson doesn't hold audio focus itself (book time: every non-work step, or a work step
 *    without push music) it first asks for transient focus as navigation speech, then checks that no other app is still playing
 *    (up to ~700 ms). If something still plays it does not speak (the coach keeps the line up to 20 s, then drops it). Focus is
 *    given back the moment the line ends, so the book resumes by itself.
 *  - Push music: local files from the folder picked in the app, played with a plain [MediaPlayer] during work steps (and the whole
 *    run with "fun" between reps). No media session, no media buttons, no media notification, no media keys.
 */
class WattsonAudio(private val ctx: Context, private val betweenReps: String, private val pushFolder: Uri?) {
    private val main = Handler(Looper.getMainLooper())
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speaking = false
    private var trying = false
    private var speechFocus: AudioFocusRequest? = null
    private var onDone: ((Boolean) -> Unit)? = null
    private var guard: Runnable? = null

    private var player: MediaPlayer? = null
    private var musicFocus: AudioFocusRequest? = null
    private var tracks: List<Uri> = emptyList()
    private var track = 0
    private var inWork = false

    /** Called around speech so the microphone doesn't hear Wattson. */
    var onSpeakingChanged: ((Boolean) -> Unit)? = null

    val busy: Boolean get() = speaking || trying

    private val speechAttrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val musicAttrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()

    fun start() = main.post {
        tts = TextToSpeech(ctx.applicationContext) { status ->
            main.post {
                val t = tts ?: return@post
                ttsReady = status == TextToSpeech.SUCCESS
                if (ttsReady) {
                    t.language = Locale.US
                    t.setAudioAttributes(speechAttrs)
                    t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) { main.post { finishSpeech(true) } }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) { main.post { finishSpeech(false) } }
                    })
                }
            }
        }
        tracks = runCatching { listTracks() }.getOrDefault(emptyList()).shuffled()
        if (betweenReps == "fun" && tracks.isNotEmpty()) startMusic()
    }

    // ---------------------------------------------------------------- speech

    /** Says [text]; [result] gets true once said, false when it could not be said now (another app still playing, no speech engine). */
    /** After a line could not be said (the book did not pause in time), no new try before this time: the book is never paused over and over. */
    private var quietUntil = 0L

    private fun dlog(msg: String) { runCatching { DebugLog.log(ctx, DebugLog.DEC, "wattson audio: $msg") } }

    fun say(text: String, result: (Boolean) -> Unit) = main.post {
        val t = tts
        if (!ttsReady || t == null || busy) { result(false); return@post }
        if (System.currentTimeMillis() < quietUntil) { result(false); return@post }
        onDone = result
        if (player?.isPlaying == true) {
            // our own push music holds focus: duck it and speak
            player?.setVolume(0.25f, 0.25f)
            speakNow(t, text)
            return@post
        }
        // book time: ask for transient focus, then wait for the other app to go quiet
        trying = true
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(speechAttrs)
            .setOnAudioFocusChangeListener { }.build()
        speechFocus = req
        val granted = am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!granted) {
            giveBackSpeechFocus(); trying = false; onDone = null
            quietUntil = System.currentTimeMillis() + RETRY_AFTER_MS
            dlog("focus refused, next try in 30 s (${NavLogText.spoken(text)})")
            result(false); return@post
        }
        val began = System.currentTimeMillis()
        val check = object : Runnable {
            override fun run() {
                // speak only once nothing else is coming out of the speaker: never over the book
                if (!othersPlaying()) {
                    trying = false
                    dlog("book quiet after ${System.currentTimeMillis() - began} ms, saying a line (${NavLogText.spoken(text)})")
                    speakNow(t, text); return
                }
                if (System.currentTimeMillis() - began >= WAIT_QUIET_MS) {
                    giveBackSpeechFocus(); trying = false
                    quietUntil = System.currentTimeMillis() + RETRY_AFTER_MS
                    dlog("book still playing after 3 s, not said, next try in 30 s (${NavLogText.spoken(text)})")
                    val r = onDone; onDone = null; r?.invoke(false)
                    return
                }
                main.postDelayed(this, 100)
            }
        }
        main.postDelayed(check, 100)
    }

    private fun speakNow(t: TextToSpeech, text: String) {
        speaking = true
        onSpeakingChanged?.invoke(true)
        val params = Bundle()
        t.speak(text, TextToSpeech.QUEUE_FLUSH, params, "w" + System.nanoTime())
        guard?.let { main.removeCallbacks(it) }
        guard = Runnable { finishSpeech(true) }.also { main.postDelayed(it, 15_000) }
    }

    private fun finishSpeech(ok: Boolean) {
        if (!speaking) return
        speaking = false
        guard?.let { main.removeCallbacks(it) }; guard = null
        giveBackSpeechFocus()
        player?.setVolume(1f, 1f)
        onSpeakingChanged?.invoke(false)
        val r = onDone; onDone = null; r?.invoke(ok)
    }

    private fun giveBackSpeechFocus() { speechFocus?.let { am.abandonAudioFocusRequest(it) }; speechFocus = null }

    /** Another app (the book, a podcast, music) is still playing. Wattson's own push music never counts (it isn't playing in book time). */
    private fun othersPlaying(): Boolean = runCatching {
        // what is actually coming out of the speaker (a paused book does not count); then any active media player of another app
        if (am.isMusicActive) return@runCatching true
        am.activePlaybackConfigurations.any {
            when (it.audioAttributes.usage) {
                AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN -> false
                AudioAttributes.USAGE_ASSISTANT -> true
                else -> false
            }
        }
    }.getOrDefault(false)

    companion object {
        /** How long to wait for the book to pause before giving up on a line. */
        const val WAIT_QUIET_MS = 3_000L
        /** After a line could not be said: no new try (and no new pause of the book) for this long. */
        const val RETRY_AFTER_MS = 30_000L
    }

    // ---------------------------------------------------------------- push music

    /** The step changed: push music runs in work steps (and the whole run with "fun"); it stops at the end of a rep. */
    fun setWork(work: Boolean, paused: Boolean) = main.post {
        val want = !paused && tracks.isNotEmpty() && (work || betweenReps == "fun")
        if (work == inWork && (player != null) == want) return@post
        inWork = work
        if (want && player == null) startMusic() else if (!want && player != null) stopMusic()
    }

    private fun startMusic() {
        if (tracks.isEmpty()) return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(musicAttrs)
            .setOnAudioFocusChangeListener { change -> main.post { if (change == AudioManager.AUDIOFOCUS_LOSS) stopMusic() } }.build()
        if (am.requestAudioFocus(req) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        musicFocus = req
        playTrack()
    }

    private fun playTrack() {
        val uri = tracks.getOrNull(track % tracks.size.coerceAtLeast(1)) ?: return
        runCatching {
            player?.release()
            player = MediaPlayer().apply {
                setAudioAttributes(musicAttrs)
                setDataSource(ctx, uri)
                setOnCompletionListener { main.post { track++; if (player != null) playTrack() } }
                setOnErrorListener { _, _, _ -> main.post { track++; if (player != null && tracks.size > 1) playTrack() }; true }
                prepare()
                start()
            }
        }.onFailure { track++ }
    }

    private fun stopMusic() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        musicFocus?.let { am.abandonAudioFocusRequest(it) }
        musicFocus = null
    }

    /** Audio files directly in the picked folder (a document tree), in no particular order. */
    private fun listTracks(): List<Uri> {
        val tree = pushFolder ?: return emptyList()
        val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val out = ArrayList<Uri>()
        ctx.contentResolver.query(kids, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0); val mime = c.getString(1) ?: ""
                if (mime.startsWith("audio/")) out += DocumentsContract.buildDocumentUriUsingTree(tree, id)
            }
        }
        return out
    }

    fun shutdown() = main.post {
        stopMusic()
        guard?.let { main.removeCallbacks(it) }
        giveBackSpeechFocus()
        runCatching { tts?.stop(); tts?.shutdown() }
        tts = null; ttsReady = false; speaking = false; trying = false; onDone = null
    }
}

/**
 * Talk to coach: an on-device speech recognizer (Android 12+) listening for a few fixed commands while the mic is on. Off at the start of
 * every run. Anything not understood is ignored. Without on-device recognition or the microphone permission it does nothing.
 * It turns itself off after 3 min without a recognised command (silently; [onIdleOff] tells the service).
 */
class WattsonMic(private val ctx: Context, private val onCommand: (WattsonCommands.Cmd) -> Unit) {
    companion object {
        /** Off after this long without a recognised command. */
        const val IDLE_MS = 3 * 60_000L
        /** Set by the service (same process): the mic turned itself off for lack of commands. Called on the main thread. */
        @Volatile var onIdleOff: (() -> Unit)? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private var rec: SpeechRecognizer? = null
    private var on = false
    private var held = false
    private val idleR = Runnable {
        if (on) { on = false; stopRec(); runCatching { onIdleOff?.invoke() } }
    }

    private fun armIdle() { main.removeCallbacks(idleR); if (on) main.postDelayed(idleR, IDLE_MS) }

    fun available(): Boolean {
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        return if (Build.VERSION.SDK_INT >= 31) runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx) }.getOrDefault(false) else false
    }

    fun setOn(want: Boolean) = main.post {
        if (want == on) return@post
        on = want
        if (want) { if (!available()) { on = false; return@post }; armIdle(); listen() } else { main.removeCallbacks(idleR); stopRec() }
    }

    /** While Wattson speaks, the mic waits. */
    fun hold(h: Boolean) = main.post {
        held = h
        if (h) rec?.cancel() else if (on) main.postDelayed({ if (on && !held) listen() }, 300)
    }

    private fun listen() {
        if (!on || held) return
        if (Build.VERSION.SDK_INT < 31) return
        val r = rec ?: (if (Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx) else return)
            .also { rec = it; it.setRecognitionListener(listener) }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        runCatching { r.startListening(i) }
    }

    private fun again(delay: Long) { main.postDelayed({ if (on && !held) listen() }, delay) }

    private val listener = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            heard.firstNotNullOfOrNull { WattsonCommands.parse(it) }?.let { armIdle(); onCommand(it) }
            again(200)
        }
        override fun onError(error: Int) { again(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1500 else 600) }
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun stopRec() { runCatching { rec?.cancel(); rec?.destroy() }; rec = null }

    fun shutdown() = main.post { on = false; main.removeCallbacks(idleR); stopRec() }
}
