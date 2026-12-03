package com.sohail.ultron

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Speaking and listening. Both calls block, so call them from a worker thread, never the main thread.
 * The mic is only used while listenOnce() runs.
 */
class Voice(private val ctx: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null

    @Volatile
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null
    private val lang: String get() = Prefs.language(ctx)

    fun init() {
        main.post {
            tts = TextToSpeech(ctx) { status ->
                ttsReady = status == TextToSpeech.SUCCESS
                if (ttsReady) checkUrdu()
                if (ttsReady) {
                    val r = tts?.setLanguage(Locale.forLanguageTag(lang))
                    if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                        tts?.language = Locale.getDefault()
                    }
                }
            }
        }
    }

    /** Is there an Urdu voice on this phone that can really speak (installed, works offline)? */
    private fun checkUrdu() {
        try {
            val t = tts ?: return
            val avail = t.isLanguageAvailable(Locale.forLanguageTag("ur-PK"))
            val installed = t.voices?.any { v ->
                v.locale.language == "ur" && !v.isNetworkConnectionRequired &&
                    !v.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
            } ?: false
            urduVoice = avail >= TextToSpeech.LANG_AVAILABLE && installed
        } catch (_: Exception) {
        }
    }

    fun speakAndWait(text0: String) {
        if (text0.isBlank()) return
        // Roman Urdu is always spoken as clear Urdu (Urdu script for the Urdu voice), never read out letter by letter.
        val text = UrduSpeech.forVoice(text0)
        unmute()
        // ElevenLabs voice first; if it can't (no key/internet/credits) the phone voice below speaks.
        if (ElevenVoice.usable(ctx) && ElevenVoice.speakAndWait(ctx, text)) return
        // give the TTS engine a moment to finish starting up
        var waited = 0
        while (!ttsReady && waited < 50) {
            Thread.sleep(100)
            waited++
        }
        if (!ttsReady) return

        val id = UUID.randomUUID().toString()
        val done = CountDownLatch(1)
        // Urdu script is read with the Urdu voice, everything else with English.
        val urdu = text.any { it in '؀'..'ۿ' }
        main.post {
            try {
                val r = tts?.setLanguage(Locale.forLanguageTag(if (urdu) "ur-PK" else "en-US"))
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.language = Locale.getDefault()
                }
            } catch (_: Exception) {
            }
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == id) done.countDown()
                }

                @Suppress("OVERRIDE_DEPRECATION")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == id) done.countDown()
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    if (utteranceId == id) done.countDown()
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    if (utteranceId == id) done.countDown()
                }
            })
            tts?.speak(text.take(3500), TextToSpeech.QUEUE_FLUSH, null, id)
        }
        val started = System.currentTimeMillis()
        done.await(60, TimeUnit.SECONDS)
        // A long Urdu sentence that "finished" almost at once was not really spoken: no working Urdu voice.
        if (urdu && text.length > 25 && System.currentTimeMillis() - started < 700) urduVoice = false
    }

    /**
     * Listens once and returns what was heard, or "" if nothing was heard.
     * quiet = true tries to hide the recognizer's start beep (used while waiting for the wake word).
     */
    fun listenOnce(timeoutSec: Long = 12, quiet: Boolean = false): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        // While waiting for "Ultron", keep media + system sound muted so the recognizer's beep is never
        // heard. The ringtone is never touched (calls always ring). As soon as any app starts playing
        // media, the sound comes straight back.
        val hide = quiet && Prefs.hideBeep(ctx) && !(am.isMusicActive && !muted)
        setMusicMuted(am, hide)
        return listenRaw(timeoutSec, if (hide) am else null, words = !quiet)
    }

    /** Restores the music volume (call before Ultron speaks and when stopping). */
    fun unmute() {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        setMusicMuted(am, false)
    }

    companion object {
        /** For jarvis_status: the last time Google's recognizer failed to hear a command. */
        @Volatile
        var lastListenError = "none"

        /** False when the phone has no working Urdu voice: then Ultron writes Urdu in Roman letters so it is heard. */
        @Volatile
        var urduVoice = true

        // Shared across every Voice instance (the main service, typed-command voice, auto-reply
        // announcer): they all touch the same system volume, so one private flag per instance
        // used to fall out of sync with reality and could leave the phone muted forever.
        @Volatile
        private var muted = false

        /** Unconditionally restores the phone's volume, ignoring the cached state. Safety net for app restarts/crashes. */
        fun forceUnmute(ctx: Context) {
            muted = false
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            for (stream in intArrayOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM)) {
                try {
                    am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun setMusicMuted(am: AudioManager, mute: Boolean) {
        if (mute == muted) return
        muted = mute
        // The beep plays on media or system sound on most phones (notification sound on some, only
        // muted when the user picks "strong" beep hiding). The ringtone is never touched.
        val strong = Prefs.hideBeepStrong(ctx)
        for (stream in intArrayOf(
            AudioManager.STREAM_MUSIC,
            AudioManager.STREAM_SYSTEM,
            AudioManager.STREAM_NOTIFICATION
        )) {
            if (mute && stream == AudioManager.STREAM_NOTIFICATION && !strong) continue
            try {
                am.adjustStreamVolume(
                    stream,
                    if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,
                    0
                )
            } catch (_: Exception) {
            }
        }
    }

    /** True while listening for a command (not while waiting for the wake word): show the words live. */
    @Volatile
    private var showWords = false

    private fun listenRaw(timeoutSec: Long, beepAm: AudioManager? = null, words: Boolean = false): String {
        showWords = words
        val result = arrayOf("")
        // the words seen while you were speaking: used if the final result never comes (timeout / error)
        val partial = arrayOf("")
        val done = CountDownLatch(1)
        abort = false
        main.post {
            if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
                done.countDown()
                return@post
            }
            val rec = SpeechRecognizer.createSpeechRecognizer(ctx)
            recognizer = rec
            rec.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    result[0] = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull() ?: ""
                    if (showWords && result[0].isNotBlank()) JarvisState.caption = UrduSpeech.toRoman(result[0])
                    done.countDown()
                }

                override fun onError(error: Int) {
                    if (showWords) lastListenError = "error $error" + (if (Unlocker.isLocked(ctx)) " while locked" else "") +
                        " at " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date())
                    done.countDown()
                }

                override fun onReadyForSpeech(params: Bundle?) {
                    // the start beep has played by now: give the sound back straight away
                    // stays muted until the wake-word loop ends
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {
                    JarvisState.level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {
                    // Words appear on the orb while you are still speaking.
                    val t = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!t.isNullOrBlank()) partial[0] = t
                    if (showWords && !t.isNullOrBlank()) JarvisState.caption = UrduSpeech.toRoman(t)
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", arrayOf("en-US", "ur-PK"))
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                if (showWords) {
                    // In a conversation, let the user pause to think for a moment without being cut off.
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                }
            }
            if (showWords) JarvisState.caption = ""
            rec.startListening(intent)
        }
        val start = System.currentTimeMillis()
        val end = start + timeoutSec * 1000
        var end2 = end
        var extended = false
        while (!abort && System.currentTimeMillis() < end2) {
            if (done.await(100, TimeUnit.MILLISECONDS)) break
            // Time is up but you are still talking (words are coming in): don't cut you off. Give it a few more
            // seconds, then ask the recognizer to finish with what it has.
            if (!extended && partial[0].isNotBlank() && System.currentTimeMillis() >= end2 - 150) {
                extended = true
                end2 = System.currentTimeMillis() + 7000
                main.postDelayed({ try { recognizer?.stopListening() } catch (_: Exception) {} }, 4500)
            }
            // Another app started playing (YouTube, music...): give the sound back right away.
            if (beepAm != null && muted && System.currentTimeMillis() - start > 1500 && beepAm.isMusicActive) {
                main.post { setMusicMuted(beepAm, false) }
            }
        }
        val wasAborted = abort
        abort = false
        main.post {
            recognizer?.destroy()
            recognizer = null
        }
        // The final result was empty (error / timeout) but words were heard: use them instead of asking again.
        if (result[0].isBlank() && partial[0].isNotBlank() && !wasAborted) return partial[0]
        return result[0]
    }

    @Volatile
    private var abort = false

    /** Ends the current listen right away (used when a typed command arrives). */
    /** Live mode: the user started talking, so Ultron stops mid-sentence. */
    fun stopSpeaking() {
        ElevenVoice.stop()
        main.post { try { tts?.stop() } catch (_: Exception) {} }
    }

    fun interrupt() {
        abort = true
    }

    fun shutdown() {
        unmute()
        main.post {
            recognizer?.destroy()
            recognizer = null
            tts?.stop()
            tts?.shutdown()
            tts = null
        }
    }
}
