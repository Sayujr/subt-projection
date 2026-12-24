package dev.subt.trainingwidget

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Wattson's sound: in the service process, for phone navigation and for the briefing's Listen button. Everything runs on the main looper.
 *
 *  - Speech: offline [TextToSpeech], never together with the book; [SpeechGate] has the rules. When push music isn't playing it first asks
 *    for transient focus as navigation speech and waits for quiet (up to 3 s). If something still plays it does not speak (the coach keeps
 *    the line up to 20 s, then drops it). If the book starts while a line is spoken, the line stops at once. Focus is given back only when
 *    the voice is silent, so the book resumes by itself. Playback is watched only around a line.
 *  - Push music: local files from the folder picked in the app, played with a plain [MediaPlayer] during work steps (and the whole
 *    run with "fun" between reps). No media session, no media buttons, no media notification, no media keys.
 */
class WattsonAudio(private val ctx: Context, private val betweenReps: String, private val pushFolder: Uri?) {
    private val main = Handler(Looper.getMainLooper())
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speechFocus: AudioFocusRequest? = null

    private var player: MediaPlayer? = null
    private var musicFocus: AudioFocusRequest? = null
    /** Another app has focus for a moment: our music is paused until it comes back. */
    private var musicHeld = false
    /** Music due while a line is being said: it starts when the line ends (its focus request would cut the line). */
    private var musicPending = false
    private var tracks: List<Uri> = emptyList()
    private var track = 0
    private var inWork = false

    /** Called around speech, from the wait for quiet on, so the microphone doesn't hear Wattson or take the sound from it. */
    var onSpeakingChanged: ((Boolean) -> Unit)? = null
    /** Called once the speech engine has started (true) or can't (false). */
    var onReady: ((Boolean) -> Unit)? = null

    private val speechAttrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val musicAttrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()

    fun start() = main.post {
        startEngine()
        tracks = runCatching { listTracks() }.getOrDefault(emptyList()).shuffled()
        if (betweenReps == "fun" && tracks.isNotEmpty()) startMusic()
    }

    private fun startEngine() {
        ttsReady = false
        var mine: TextToSpeech? = null
        mine = TextToSpeech(ctx.applicationContext) { status ->
            main.post {
                val t = tts ?: return@post
                if (t !== mine) return@post
                ttsReady = status == TextToSpeech.SUCCESS
                if (ttsReady) {
                    t.language = Locale.US
                    t.setAudioAttributes(speechAttrs)
                    t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) { ended(utteranceId, true) }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) { ended(utteranceId, false) }
                        override fun onStop(utteranceId: String?, interrupted: Boolean) { ended(utteranceId, false) }
                    })
                }
                onReady?.invoke(ttsReady)
            }
        }
        tts = mine
    }

    private fun ended(id: String?, ok: Boolean) { main.post { gate.voiceEnded(id, ok, clock()) } }

    // ---------------------------------------------------------------- speech

    private fun clock(): Long = SystemClock.elapsedRealtime()

    private fun dlog(msg: String) { runCatching { DebugLog.log(ctx, DebugLog.DEC, "wattson audio: $msg") } }

    private val poll: Runnable = object : Runnable {
        override fun run() {
            // queued again first: the step may end the line, which takes it off
            main.postDelayed(this, POLL_MS)
            gate.step(clock())
        }
    }
    private val playback: AudioManager.AudioPlaybackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) { gate.step(clock()) }
    }

    private val port: SpeechGate.Port = object : SpeechGate.Port {
        override fun takeFocus(): Boolean {
            // our own push music already holds focus; its listener reports a loss
            if (ownMusic()) return true
            var req: AudioFocusRequest? = null
            req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(speechAttrs)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener({ change -> if (speechFocus === req && isLoss(change)) gate.focusLost(clock()) }, main).build()
            speechFocus = req
            return am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }

        override fun giveBackFocus() {
            player?.setVolume(1f, 1f)
            // music due now takes over the focus before the voice lets go, so the book doesn't start in between
            if (musicPending && player == null) startMusic()
            speechFocus?.let { am.abandonAudioFocusRequest(it) }; speechFocus = null
            if (player == null) dropMusicFocus()
        }

        override fun other(voiceOn: Boolean): String? {
            val music = ownMusic()
            // the voice and our music are on the music stream too, so this check only works before a line and without our music
            if (!voiceOn && !music) {
                val active = runCatching { am.isMusicActive }.getOrNull() ?: return "playback couldn't be read"
                if (active) return "sound on the music stream"
            }
            return PlaybackCheck.other(usages(), voiceOn, music)
        }

        override fun startVoice(text: String, id: String): Boolean {
            val t = tts
            if (t == null || !ttsReady) return false
            if (ownMusic()) player?.setVolume(0.25f, 0.25f)
            if (t.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), id) == TextToSpeech.SUCCESS) return true
            // the engine was closed or updated: a new one for the next line
            restartEngine()
            return false
        }

        override fun stopVoice() { runCatching { tts?.stop() } }

        override fun voiceSilent(): Boolean {
            if (engineSpeaking()) return false
            return usages()?.none { it == AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE } ?: true
        }

        override fun resetVoice() { if (engineSpeaking()) { dlog("voice didn't stop, speech engine restarted"); restartEngine() } }

        override fun watch(on: Boolean) {
            main.removeCallbacks(poll)
            runCatching { if (on) am.registerAudioPlaybackCallback(playback, main) else am.unregisterAudioPlaybackCallback(playback) }
            if (on) main.postDelayed(poll, POLL_MS)
            onSpeakingChanged?.invoke(on)
        }

        override fun closed() {
            runCatching { tts?.stop(); tts?.shutdown() }
            tts = null; ttsReady = false
        }

        override fun log(msg: String) = dlog(msg)
    }
    private val gate: SpeechGate = SpeechGate(port)

    val busy: Boolean get() = gate.busy

    /** Inside [say]'s result: the line had started and was stopped partway (the book started, or it took too long). */
    val lastCut: Boolean get() = gate.lastCut

    /** Says [text]; [result] gets true once all of it was said, false when it was not said or was cut (another app playing, no speech engine). */
    fun say(text: String, result: (Boolean) -> Unit) = main.post {
        if (!ttsReady || tts == null) { result(false); return@post }
        gate.say(text, clock(), result)
    }

    private fun isLoss(change: Int) = change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
        change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK

    /** The usage of every active player on the phone (Android doesn't say whose they are); null when it can't be read. */
    private fun usages(): List<Int>? = runCatching { am.activePlaybackConfigurations.map { it.audioAttributes.usage } }.getOrNull()

    private fun engineSpeaking(): Boolean = runCatching { tts?.isSpeaking == true }.getOrDefault(false)

    private fun restartEngine() {
        runCatching { tts?.shutdown() }
        startEngine()
    }

    companion object {
        /** How often playback is checked, only around a line. */
        const val POLL_MS = 100L
    }

    // ---------------------------------------------------------------- push music

    /** The step changed: push music runs in work steps (and the whole run with "fun"); it stops at the end of a rep. */
    fun setWork(work: Boolean, paused: Boolean) = main.post {
        val want = !paused && tracks.isNotEmpty() && (work || betweenReps == "fun")
        if (!want) musicPending = false
        if (work == inWork && (player != null) == want) return@post
        inWork = work
        if (want && player == null) { if (gate.busy) musicPending = true else startMusic() } else if (!want && player != null) stopMusic()
    }

    /** Our push music is sounding now. */
    private fun ownMusic(): Boolean = player != null && !musicHeld

    private fun startMusic() {
        musicPending = false
        if (tracks.isEmpty()) return
        // still ours when the music stopped and is due again within one line
        if (musicFocus == null) {
            var req: AudioFocusRequest? = null
            req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(musicAttrs)
                .setOnAudioFocusChangeListener({ change -> if (musicFocus === req) musicFocusChanged(change) }, main).build()
            if (am.requestAudioFocus(req) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
            musicFocus = req
        }
        playTrack()
    }

    /** The book (or another app) took or gave back focus: a line said over our music stops first, then the music. */
    private fun musicFocusChanged(change: Int) {
        if (isLoss(change)) gate.focusLost(clock())
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> { musicPending = false; stopMusic() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (player != null) { runCatching { player?.pause() }; musicHeld = true }
            AudioManager.AUDIOFOCUS_GAIN -> if (musicHeld) { musicHeld = false; runCatching { player?.start() } }
        }
    }

    private fun playTrack() {
        val uri = tracks.getOrNull(track % tracks.size.coerceAtLeast(1)) ?: return
        runCatching {
            player?.release()
            player = MediaPlayer().apply {
                setAudioAttributes(musicAttrs)
                setDataSource(ctx, uri)
                setOnCompletionListener { main.post { track++; if (player != null) playTrack() } }
                setOnErrorListener { _, _, _ -> main.post { track++; if (player != null) { if (tracks.size > 1) playTrack() else stopMusic() } }; true }
                prepare()
                start()
            }
        }.onFailure { track++; player = null; stopMusic() }
    }

    private fun stopMusic() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null; musicHeld = false
        // a line is being said: focus is kept until it ends, or the book would start under it
        if (!gate.busy) dropMusicFocus()
    }

    private fun dropMusicFocus() { musicFocus?.let { am.abandonAudioFocusRequest(it) }; musicFocus = null }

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

    /** Stops the voice, then the engine; focus goes back once the voice is silent. */
    fun shutdown() = main.post {
        onReady = null; musicPending = false
        stopMusic()
        gate.shutdown(clock())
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
