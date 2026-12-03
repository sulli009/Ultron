package com.sohail.ultron

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import android.app.RemoteInput
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Keeps listening for the word "Ultron" using the phone's own speech recognizer.
 * Short clips are recognized in a loop; as soon as one contains "Ultron", the rest of
 * the sentence (or a follow-up) goes to Claude.
 */
class JarvisService : Service() {

    companion object {
        private const val CHANNEL = "jarvis"
        private const val NOTIF_ID = 1
        private const val ACTION_STOP = "com.sohail.ultron.STOP"
        private const val ACTION_TEXT = "com.sohail.ultron.TEXT"
        const val ACTION_CALL = "com.sohail.ultron.CALL"
        /** "Ultron se baat karein" button while Ultron is already on: start a voice conversation now. */
        const val ACTION_TALK = "com.sohail.ultron.TALK"
        /** The user picked up a Ultron call: Ultron talks first. */
        const val ACTION_ANSWER = "com.sohail.ultron.ANSWER"
        /** "End call" on the call screen: finish the current conversation. */
        const val ACTION_HANGUP = "com.sohail.ultron.HANGUP"
        /** A scheduled automatic call (AutoCall): Ultron phones someone and talks. */
        const val ACTION_AUTOCALL = "com.sohail.ultron.AUTOCALL"
        const val CALL_MARK = "[ULTRON PHONE CALL]"
        const val UR_MARK = "§UR:"
        /** Voice replies: shown in Roman Urdu, spoken in Urdu script. */
        const val VOICE_URDU = "\n[VOICE REPLY FORMAT: write your reply in Roman Urdu as usual. Then on a new line write " +
            "'§UR:' followed by the SAME reply in Urdu script (اردو حروف) for the voice; car names, numbers and English " +
            "words may stay as they are. If you reply in English, skip the §UR line.]"
        /** On a Ultron call every reply is in Urdu script, so the Urdu voice reads it properly (not Roman Urdu). */
        const val CALL_URDU = "\n[PHONE CALL: reply ONLY in Urdu script (اردو حروف), never Roman Urdu. English words like " +
            "car names may stay in English letters. Short, natural spoken sentences.]"

        /** Marker message: the user rang Ultron (Call Ultron button), not the other way round. */
        const val USER_CALLED = "__USER_CALLED__"

        fun callPrompt(msg: String) = if (msg == USER_CALLED) "$CALL_MARK The user just phoned YOU (Ultron). Pick up " +
            "like a phone call with one short warm line, e.g. 'ہیلو باس، جی فرمائیے؟', then help with whatever they say."
        else "$CALL_MARK You (Ultron) phoned the user and they just picked up. Reason for the " +
            "call: $msg. Talk like a phone call: greet the user in one short line (e.g. 'Hello boss, Ultron bol raha " +
            "hun'), then tell them the reason clearly and briefly, then ask if they need anything else."
        private const val KEY_TEXT = "cmd"

        @Volatile
        var running = false

        @Volatile
        var instance: JarvisService? = null

        /** Live mode (like Gemini Live): on while the Live screen is open. */
        @Volatile
        var liveOn = false
        const val ACTION_LIVE_ON = "com.sohail.ultron.LIVE_ON"
        const val ACTION_LIVE_OFF = "com.sohail.ultron.LIVE_OFF"
    }

    @Volatile
    private var oneShot = false

    /** Set when started by picking up a Ultron call. */
    @Volatile
    private var answerMsg: String? = null

    @Volatile
    private var hangup = false

    /** Automatic call waiting to be made once Ultron has started. */
    @Volatile
    private var pendingAutoCall = 0

    private val wakeWords = listOf(
        "ultron", "altron", "ultran", "ultrone", "ultrons",
        "الٹرون", "الٹران", "التران", "الترون", "الٹرن", "الٹروں", "उल्ट्रॉन", "अल्ट्रॉन", "उल्ट्रोन"
    )

    private val main = Handler(Looper.getMainLooper())
    private val exec: ExecutorService = Executors.newSingleThreadExecutor()

    @Volatile
    private var active = false
    private var voice: Voice? = null
    private var dot: View? = null
    private val status by lazy { StatusOverlay(applicationContext) }
    private val typedQueue = LinkedBlockingQueue<String>()

    @Volatile
    private var lastReply = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_TEXT) {
            // A command typed into the notification's reply box. The worker thread picks it up.
            val text = RemoteInput.getResultsFromIntent(intent)
                ?.getCharSequence(KEY_TEXT)?.toString()?.trim().orEmpty()
            if (running && text.isNotEmpty()) {
                typedQueue.offer(text)
                voice?.interrupt()
                updateNotif("Working on it...")
            } else {
                updateNotif("Say \"Ultron\" to wake me")
            }
            return START_NOT_STICKY
        }
        // "Call Ultron" / talk button while Ultron is already on: open a conversation right now.
        if (intent?.action == ACTION_LIVE_OFF) {
            liveOn = false
            if (running) keepForeground()
            hangup = true
            voice?.stopSpeaking()
            voice?.interrupt()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_LIVE_ON) {
            liveOn = true
            if (running) {
                keepForeground()
                events.offer("talk")
                voice?.interrupt()
                return START_NOT_STICKY
            }
        }
        if (intent?.action == ACTION_HANGUP) {
            if (running) keepForeground()
            hangup = true
            voice?.interrupt()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_AUTOCALL) {
            val id = intent.getIntExtra("id", 0)
            if (running) {
                keepForeground()
                events.offer("autocall:$id")
                voice?.interrupt()
                return START_NOT_STICKY
            }
            pendingAutoCall = id // Ultron was off: start, then make the call
        }
        if (intent?.action == ACTION_ANSWER && running) {
            keepForeground()
            events.offer("answer:" + intent.getStringExtra("msg").orEmpty())
            voice?.interrupt()
            return START_NOT_STICKY
        }
        if ((intent?.action == ACTION_CALL || intent?.action == ACTION_TALK) && running) {
            // Started with startForegroundService: Android kills the app unless startForeground is called again.
            keepForeground()
            events.offer("talk")
            voice?.interrupt()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_TALK) { keepForeground(); stopSelf(); return START_NOT_STICKY }
        if (running) { keepForeground(); return START_NOT_STICKY }

        oneShot = intent?.action == ACTION_CALL || intent?.action == ACTION_ANSWER
        answerMsg = if (intent?.action == ACTION_ANSWER) intent.getStringExtra("msg").orEmpty() else null

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Ultron", NotificationManager.IMPORTANCE_LOW)
        )
        val notification = buildNotification(
            if (oneShot) "Listening for your command…" else "Say \"Ultron\" to wake me"
        )
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
        running = true
        instance = this
        // Keep the CPU awake while Ultron listens, so it still hears "Ultron" when the screen is off/locked.
        // (Without this the phone sleeps the CPU a few seconds after locking and the mic stops being read.)
        try {
            if (wakeLock?.isHeld != true) {
                wakeLock = (getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
                    .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "jarvis:listen")
                    .apply { setReferenceCounted(false); acquire() }
            }
        } catch (_: Exception) {
        }
        JarvisState.mode = "idle"
        Voice.forceUnmute(applicationContext)

        showDot()
        ScreenShare.refreshBadge(applicationContext)
        exec.execute { if (oneShot) runOnce() else runLoop() }
        return START_NOT_STICKY
    }

    private fun buildNotification(sub: String): Notification {
        val stopIntent = Intent(this, JarvisService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(this, 0, stopIntent, PendingIntent.FLAG_IMMUTABLE)
        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_media_pause),
            "Stop Ultron",
            stopPending
        ).build()

        val remote = RemoteInput.Builder(KEY_TEXT).setLabel("Type a command").build()
        val textIntent = Intent(this, JarvisService::class.java).setAction(ACTION_TEXT)
        val textPending = PendingIntent.getService(this, 1, textIntent, PendingIntent.FLAG_MUTABLE)
        val textAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_menu_edit),
            "Type command",
            textPending
        ).addRemoteInput(remote).build()

        return Notification.Builder(this, CHANNEL)
            .setContentTitle("Ultron is on")
            .setContentText(sub)
            .setStyle(Notification.BigTextStyle().bigText(sub))
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(textAction)
            .addAction(stopAction)
            .build()
    }

    private fun updateNotif(sub: String) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(sub))
        } catch (_: Exception) {
        }
    }

    /** Used when "called" from the Quick Settings tile: take one command, then turn itself off. */
    private fun runOnce() {
        if (Prefs.claudeKey(this).isBlank()) {
            toast(if (BuildConfig.FREE) "Please save your free Gemini API key first." else "Please save your Claude API key first.")
            stopSelf()
            return
        }
        try {
            val v = Voice(applicationContext)
            v.init()
            voice = v
            v.unmute()
            val tools = PhoneTools(applicationContext, v)
            active = true
            val call = answerMsg
            answerMsg = null
            conversation(v, tools, if (call != null) callPrompt(call) else "", forceLive = true)
        } catch (_: InterruptedException) {
            // stopping
        } catch (e: Exception) {
            toast("Ultron stopped: ${e.message}")
        } finally {
            active = false
            stopSelf()
        }
    }

    private fun runLoop() {
        if (Prefs.claudeKey(this).isBlank()) {
            toast(if (BuildConfig.FREE) "Please save your free Gemini API key first." else "Please save your Claude API key first.")
            stopSelf()
            return
        }
        try {
            val v = Voice(applicationContext)
            v.init()
            voice = v
            val tools = PhoneTools(applicationContext, v)
            active = true
            setDot(Color.rgb(46, 204, 113))
            // Offline wake word: no beep while waiting. Falls back to Google's recognizer if it can't run.
            val wake = WakeWord(applicationContext)
            var offline = Prefs.offlineWake(this) && WakeWord.load(applicationContext) != null
            if (offline) v.unmute()

            watchCalls()
            if (pendingAutoCall > 0) { events.offer("autocall:$pendingAutoCall"); pendingAutoCall = 0 }
            if (liveOn) events.offer("talk")

            while (active) {
                val ev = events.poll()
                if (ev != null && ev.startsWith("answer:")) {
                    v.unmute()
                    conversation(v, tools, callPrompt(ev.removePrefix("answer:")), forceLive = true)
                    updateNotif(lastReply.take(400).ifBlank { "Say \"Ultron\" to wake me" })
                    continue
                }
                if (ev != null && ev.startsWith("autocall:")) {
                    v.unmute()
                    status.show("Speaking…", colSpeaking.first, colSpeaking.second)
                    JarvisState.caption = "📞 Automatic call…"
                    val r = try { AutoCall.run(applicationContext, ev.removePrefix("autocall:").toIntOrNull() ?: 0, v) } catch (_: Exception) { "" }
                    status.hide()
                    if (r.isNotBlank()) {
                        lastReply = r
                        // Tell the boss what happened (first line only, the rest is in the chat).
                        v.speakAndWait("Sir, " + r.lineSequence().first())
                    }
                    continue
                }
                if (ev != null && ev.startsWith("say:")) {
                    v.unmute()
                    status.show("Speaking…", colSpeaking.first, colSpeaking.second)
                    v.speakAndWait(ev.removePrefix("say:"))
                    status.hide()
                    continue
                }
                when (ev) {
                    "call_ended" -> { callNote(v); continue }
                    null -> {}
                    "talk" -> {
                        v.unmute()
                        conversation(v, tools, "", forceLive = true)
                        if (liveOn) { Thread.sleep(500); events.offer("talk") } // Live screen still open: keep going
                        updateNotif(lastReply.take(400).ifBlank { "Say \"Ultron\" to wake me" })
                        continue
                    }
                }
                val typed = typedQueue.poll()
                if (typed != null) {
                    v.unmute()
                    conversation(v, tools, typed, typed = true)
                    updateNotif(lastReply.take(400).ifBlank { "Say \"Ultron\" to wake me" })
                    continue
                }
                if (offline) {
                    val lock = Prefs.voiceLock(this) && Prefs.voicePrint(this) != null
                    val d = wake.listen({ !active || typedQueue.isNotEmpty() || events.isNotEmpty() }, withVoice = lock)
                    when (d.code) {
                        WakeWord.HEARD -> {
                            if (VoiceLock.check(this, d.spk) != null) {
                                // someone else said "Ultron": stay quiet
                                setDot(Color.rgb(235, 100, 100))
                                Thread.sleep(400)
                                setDot(Color.rgb(46, 204, 113))
                                continue
                            }
                            v.unmute()
                            // Locked: light the screen up (stays locked) so Google's recognizer can hear the command.
                            val screen = wakeScreenIfLocked()
                            try {
                                // "Ultron, ye note kar do" in one breath: do it straight away, no second listen.
                                var first = ""
                                val pcm = d.pcm
                                if (pcm != null && pcm.size > 16000 && ownerMode() &&
                                    VoiceLock.check(applicationContext, wake.voicePrintOf(pcm)) != null
                                ) {
                                    refuseStranger(v)
                                    continue
                                }
                                if (pcm != null && pcm.size > 16000) {
                                    status.show("Thinking…", colThinking.first, colThinking.second)
                                    val said = try { VoiceNotes.transcribeCommand(applicationContext, wav(pcm)) } catch (_: Exception) { null } ?: ""
                                    first = afterWakeWord(said) ?: said.trim()
                                    if (first.lowercase().trim(' ', '.', ',', '!') in listOf("ultron", "")) first = ""
                                    if (first.isNotBlank()) JarvisState.caption = first
                                }
                                conversation(v, tools, first, quickStart = first.isBlank())
                            } finally {
                                try { screen?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
                            }
                            Thread.sleep(300)
                        }
                        WakeWord.FIND -> {
                            // Lost phone: no Google listening, no AI, no internet. Ring + flash + say where at once.
                            // Far away the voice print is weak, so a looser check; saying it twice in 90 s always works.
                            val now = System.currentTimeMillis()
                            val again = now - lastFindAsk < 90_000
                            lastFindAsk = now
                            if (again || VoiceLock.looseOk(this, d.spk)) {
                                v.unmute()
                                Extras.findPhone(applicationContext, speak = { t -> try { v.speakAndWait(t) } catch (_: Exception) {} })
                            } else setDot(Color.rgb(235, 100, 100))
                        }
                        WakeWord.UNAVAILABLE -> offline = false
                        else -> {}
                    }
                    continue
                }
                val heard = v.listenOnce(6, quiet = true)
                if (!active) break
                if (heard.isBlank()) {
                    Thread.sleep(250)
                    continue
                }
                val rest = afterWakeWord(heard)
                if (rest == null) {
                    Thread.sleep(200)
                    continue
                }
                v.unmute()
                conversation(v, tools, rest)
                Thread.sleep(300)
            }
        } catch (_: InterruptedException) {
            // service is stopping
        } catch (e: Exception) {
            toast("Ultron stopped: ${e.message}")
            stopSelf()
        }
    }

    /**
     * Wakes when a word STARTS WITH "Ultron" (Google sometimes runs it into the next word with no
     * space, e.g. "jarviskholo"), but not when "jarvis" only appears buried inside an unrelated word,
     * so background speech does not trigger it by accident.
     */
    private fun afterWakeWord(heard0: String): String? {
        // Google may write the name as two words ("ultra on", "all tron"): join them back into "ultron"
        val heard = heard0.replace(Regex("(?i)\\b(ultra\\s+on|ultra\\s+tron|all\\s+tron|al\\s+tron|ul\\s+tron)\\b"), "ultron")
        val punct = charArrayOf(' ', ',', '.', '!', '?', '،', '؟')
        val tokens = heard.trim().split(Regex("\\s+"))
        for (i in tokens.indices) {
            val raw = tokens[i].trim(*punct)
            val word = raw.lowercase()
            if (word.isEmpty()) continue
            val match = wakeWords.firstOrNull { word == it || word.startsWith(it) } ?: continue
            val restOfWord = raw.substring(match.length.coerceAtMost(raw.length))
            return (restOfWord + " " + tokens.drop(i + 1).joinToString(" ")).trim(*punct)
        }
        return null
    }

    /** Set by the wake-word loop just before a conversation starts, in case the mic already paused the media. */
    @Volatile
    var mediaWasPlaying = false

    /** A command typed into the screen-share text box. */
    fun submitTyped(text: String) {
        if (text.isBlank()) return
        typedQueue.offer(text)
        voice?.interrupt()
    }

    private val colListening = Color.rgb(66, 133, 244) to Color.rgb(26, 86, 219)
    private val colThinking = Color.rgb(161, 66, 244) to Color.rgb(109, 24, 196)
    private val colSpeaking = Color.rgb(16, 185, 148) to Color.rgb(13, 148, 136)

    private fun keepForeground() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Ultron", NotificationManager.IMPORTANCE_LOW))
            val n = buildNotification(lastReply.take(400).ifBlank { "Say \"Ultron\" to wake me" })
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else startForeground(NOTIF_ID, n)
        } catch (_: Exception) {
        }
    }

    /** 16 kHz mono 16-bit PCM -> WAV bytes. */
    private fun wav(pcm: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun i32(v: Int) { out.write(v and 0xff); out.write(v shr 8 and 0xff); out.write(v shr 16 and 0xff); out.write(v shr 24 and 0xff) }
        fun i16(v: Int) { out.write(v and 0xff); out.write(v shr 8 and 0xff) }
        out.write("RIFF".toByteArray()); i32(36 + pcm.size); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); i32(16); i16(1); i16(1); i32(16000); i32(32000); i16(2); i16(16)
        out.write("data".toByteArray()); i32(pcm.size); out.write(pcm)
        return out.toByteArray()
    }

    /** One brain kept between conversations, so a follow-up a few minutes later still knows what you were talking about. */
    private var convClient: ClaudeClient? = null
    private var convKey = ""
    private var convUsed = 0L

    private fun brain(): ClaudeClient {
        val key = Prefs.claudeKey(this) + Prefs.model(this)
        val c = convClient
        if (c != null && key == convKey && System.currentTimeMillis() - convUsed < 5 * 60_000L) { c.freshen(); return c }
        return ClaudeClient(Prefs.claudeKey(this), true, Prefs.model(this)).also { convClient = it; convKey = key }
    }

    private fun conversation(
        v: Voice, t: PhoneTools, firstCommand: String, typed: Boolean = false, quickStart: Boolean = false,
        forceLive: Boolean = false
    ) {
        setDot(Color.rgb(255, 165, 0))
        // Was a video / song playing when Ultron was called? (the mic may pause it; screen share mode restarts it)
        val mediaBefore = ScreenShare.mediaPlaying(this) || mediaWasPlaying
        mediaWasPlaying = false
        var lastHeard = ""
        val shareScreen0 = ScreenShare.isOn(this) && !forceLive
        val pauseWords = Regex("(?i)(pause|ruk|rok|band|stop|mute|chup|بند|روک|رک)")
        fun resume() {
            if (!pauseWords.containsMatchIn(lastHeard)) ScreenShare.resumeMedia(applicationContext, mediaBefore)
        }
        try {
            val client = brain()
            client.userName = Prefs.userName(this)
            client.personality = Prefs.personality(this)
            client.appCtx = applicationContext
            var heard = firstCommand
            if (heard.isBlank() && quickStart) {
                // Woken by the offline detector: start listening straight away for the command.
                status.show("Listening…", colListening.first, colListening.second)
                if (shareScreen0) ScreenShare.buzz(applicationContext)
                heard = hear(v, 8)
                // Nothing said after "Ultron" (often a reel/TV saying it): go back quietly, don't ask "kya chahiye".
                if (heard.isBlank()) return
            }
            if (heard.isBlank()) {
                status.show("Speaking…", colSpeaking.first, colSpeaking.second)
                if (ScreenShare.isOn(this) && !Prefs.screenShareVoice(this)) {
                    ScreenShare.buzz(applicationContext) // silent: a buzz means "bolen, sun raha hun"
                } else {
                    v.speakAndWait(if (liveOn) "Live mode on. Boliye, main sun raha hoon." else if (ScreenShare.isOn(this)) "Haan?" else "Yes?")
                }
                status.show("Listening…", colListening.first, colListening.second)
                heard = hear(v, 12)
            } else {
                status.show("Listening…", colListening.first, colListening.second)
            }
            var turns = 0
            var silent = 0
            // The talk button is a normal voice chat (full spoken answers), even while screen share is on.
            var shareScreen = ScreenShare.isOn(this) && !forceLive
            // Continuous chat only when the user asked for it (talk button / Ultron call). After a "Ultron" command
            // the mic opens again only if Ultron asked a question, so people talking nearby don't start replies.
            val live = forceLive && !typed && !shareScreen
            hangup = false
            val onCall = firstCommand.startsWith(CALL_MARK)
            val endless = liveOn
            while (turns < 40 || (endless && liveOn)) {
                if (hangup) { hangup = false; break }
                if (endless && !liveOn) break
                if (heard.isBlank() && endless) {
                    // Live mode: silence is fine, keep listening until the Live screen is closed.
                    status.show("Listening…", colListening.first, colListening.second)
                    heard = hear(v, 15)
                    turns++
                    continue
                }
                if (heard.isBlank()) {
                    // Live chat: one quiet moment is fine (you may be thinking); two in a row ends the chat.
                    if (!live || turns == 0 || silent >= 1) break
                    silent++
                    status.show("Listening…", colListening.first, colListening.second)
                    heard = hear(v, 10)
                    continue
                }
                silent = 0
                // "Ultron, ..." said again inside a conversation: drop the name, keep the command.
                val rest = if (heard.startsWith(CALL_MARK)) null else afterWakeWord(heard)
                if (rest != null && rest.isBlank()) {
                    status.show("Listening…", colListening.first, colListening.second)
                    heard = hear(v, 8)
                    turns++
                    continue
                }
                if (rest != null) heard = rest
                if (isWakeUp(heard)) {
                    // "Ultron, wake up": Iron Man style welcome + the HUD dashboard
                    wakeUpGreeting(v)
                    break
                }
                if (isStop(heard)) {
                    liveOn = false
                    JarvisState.caption = ""
                    status.show("Speaking…", colSpeaking.first, colSpeaking.second)
                    v.speakAndWait(if (Prefs.language(this).startsWith("ur")) "ٹھیک ہے، جب ضرورت ہو جاروس بول دیجیے گا۔" else "Alright. Just say Ultron when you need me.")
                    break
                }
                // "screen share karo" / "screen dekho" ... "screen share band karo"
                val shareCmd = screenShareCommand(heard)
                if (shareCmd != null) {
                    val on = shareCmd
                    shareScreen = on
                    ScreenShare.set(applicationContext, on)
                    // Just turning it on/off: say so and keep listening.
                    if (heard.trim().split(Regex("\\s+")).size <= 6) {
                        val msg = if (on) "Theek hai, screen share on. Jab kaam ho, Ultron bol kar batayein." else "Theek hai, screen share band."
                        ChatLog.add(applicationContext, "you", UrduSpeech.toRoman(heard))
                        ChatLog.add(applicationContext, "jarvis", msg)
                        JarvisState.caption = msg
                        status.show("Speaking…", colSpeaking.first, colSpeaking.second)
                        v.speakAndWait(msg)
                        status.show("Listening…", colListening.first, colListening.second)
                        heard = hear(v, 10)
                        turns++
                        continue
                    }
                }
                if (!heard.startsWith(CALL_MARK)) {
                    // Heard in Urdu, shown in Roman Urdu (Claude's exact Roman copy replaces this quick one below)
                    ChatLog.add(applicationContext, "you", UrduSpeech.toRoman(heard))
                    BrainMemory.noteUserSaid(applicationContext, heard)
                }
                lastHeard = heard
                if (shareScreen) ScreenShare.touch()
                status.show("Thinking…", colThinking.first, colThinking.second)
                val ask = heard +
                    (if (shareScreen) ScreenShare.NOTE else "") +
                    (if (onCall && Voice.urduVoice) CALL_URDU else "") +
                    (if (!onCall && Voice.urduVoice) VOICE_URDU else "") +
                    (if (!onCall && !heard.startsWith(CALL_MARK) && UrduSpeech.hasUrdu(heard)) UrduSpeech.YOU_NOTE else "") +
                    (if (live) "\n[Live voice conversation: the mic opens again after you speak, so talk naturally like a friend and you may ask a follow-up question.]" else "")
                Media.begin()
                // Saathi's instant commands first (torch, call, alarm, schedule...): only when the code is fully sure.
                val fast = if (!heard.startsWith(CALL_MARK) && !onCall) FastCommands.tryRun(applicationContext, heard, t, Voice.urduVoice) else null
                var reply = try {
                    when {
                        fast != null -> fast
                        // No internet at all: don't wait for Claude, the offline brain answers at once.
                        OfflineBrain.noInternet(applicationContext) && OfflineBrain.ready(applicationContext) ->
                            OfflineBrain.answer(applicationContext, heard, t, Voice.urduVoice) ?: client.ask(ask, t, typed)
                        else -> client.ask(ask, t, typed)
                    }
                } catch (e: InterruptedException) {
                    throw e
                } catch (e: Exception) {
                    client.reset()
                    // Claude gave no answer (no internet / busy): Saathi's offline brain answers instead of "busy".
                    val offline = if (OfflineBrain.shouldTake(e)) OfflineBrain.answer(applicationContext, heard, t, Voice.urduVoice) else null
                    if (offline != null) offline else {
                    val msg = friendly(e)
                    lastReply = msg
                    ChatLog.add(applicationContext, "jarvis", msg)
                    JarvisState.caption = msg
                    status.show("Speaking…", colSpeaking.first, colSpeaking.second)
                    v.speakAndWait(msg)
                    if (endless && liveOn) { heard = hear(v, 15); turns++; continue }
                    break
                    }
                }
                // Claude's exact Roman Urdu copy of what the user said: show that in the chat instead of the quick one.
                UrduSpeech.takeYou(reply).let { (you, rest) ->
                    if (you != null) { ChatLog.replaceLastYou(applicationContext, you); JarvisState.caption = you }
                    reply = rest
                }
                if (reply.trim() == "..." && !typed) {
                    // the brain says this wasn't meant for Ultron (the user talking to someone else): stay quiet
                    ChatLog.add(applicationContext, "jarvis", "… (aap kisi aur se baat kar rahe the)")
                    if (endless && liveOn) { heard = hear(v, 15); turns++; continue }
                    break
                }
                if (reply.isBlank() || reply == "...") {
                    // Never answer with silence: say so, so the user isn't left with a mic that keeps opening.
                    reply = "Maaf kijiye, jawab nahi aaya" +
                        (if (BuildConfig.FREE && FreeBrain.lastReport.startsWith("failed")) " (${FreeBrain.lastReport.take(60)})" else "") +
                        ". Dobara kahiye."
                }
                // Written in Roman Urdu (screen), spoken in Urdu script (so the Urdu voice sounds right).
                val (shownText, spoken) = UrduSpeech.split(reply)
                reply = shownText
                lastReply = reply
                convUsed = System.currentTimeMillis()
                ChatLog.add(applicationContext, "jarvis", reply)
                for (m in Media.take()) Media.logToChat(applicationContext, m)
                JarvisState.caption = reply
                status.show("Speaking…", colSpeaking.first, colSpeaking.second)
                if (shareScreen && !ScreenShare.shouldSpeak(applicationContext, heard, reply)) {
                    // Silent screen share: the words show on the orb for a moment + a small buzz.
                    ScreenShare.buzz(applicationContext)
                    Thread.sleep(2200)
                } else if (endless && liveOn) {
                    speakInterruptible(v, spoken) // Live: stops when the user starts talking
                } else {
                    v.speakAndWait(spoken) // typed commands get spoken back too, not just shown
                }
                if (shareScreen && !typed) {
                    // Screen share: keep listening for the next command (a buzz = speak now). Quiet for a moment =
                    // back to waiting for "Ultron", and the paused video / song is started again.
                    status.show("Listening…", colListening.first, colListening.second)
                    ScreenShare.buzz(applicationContext)
                    heard = hear(v, 9)
                    turns++
                    if (heard.isBlank()) break
                    continue
                }
                if (typed) break
                // Live chat keeps the mic open after every answer. Old way: only when Ultron asked a question.
                // BUG FIX: a polite "bataiye kya karna hai?" at the end also reopened the mic, so Ultron answered
                // people the user was talking to. Filler questions don't count as a real question.
                val asked = reply.trimEnd().let { it.endsWith("?") || it.endsWith("؟") } && !fillerQuestion(reply)
                if (!live && !asked) break
                status.show("Listening…", colListening.first, colListening.second)
                heard = hear(v, if (live) 10 else 8)
                turns++
            }
        } finally {
            if (ScreenShare.isOn(this)) try { resume() } catch (_: Exception) {}
            JarvisState.caption = ""
            status.hide()
            setDot(Color.rgb(46, 204, 113))
        }
    }

    /**
     * Live mode barge-in: speaks, while a second mic (with echo cancelling) listens. When the user's voice is
     * clearly louder than Ultron's own echo for about a quarter second, Ultron stops talking and listens.
     */
    @android.annotation.SuppressLint("MissingPermission")
    private fun speakInterruptible(v: Voice, text: String) {
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val guard = Thread {
            var rec: android.media.AudioRecord? = null
            try {
                val rate = 16000
                val min = android.media.AudioRecord.getMinBufferSize(rate, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT)
                rec = android.media.AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate,
                    android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate))
                if (rec.state != android.media.AudioRecord.STATE_INITIALIZED) return@Thread
                try { android.media.audiofx.AcousticEchoCanceler.create(rec.audioSessionId)?.enabled = true } catch (_: Exception) {}
                rec.startRecording()
                val buf = ShortArray(800) // 50 ms
                var frames = 0
                var echo = 0.0
                var loud = 0
                while (!stop.get() && liveOn) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    var sum = 0.0
                    for (i in 0 until n) sum += buf[i].toDouble() * buf[i]
                    val rms = Math.sqrt(sum / n)
                    frames++
                    if (frames <= 10) { echo = maxOf(echo, rms); continue } // first half second = Ultron's own echo level
                    echo = echo * 0.98 + rms * 0.02
                    loud = if (rms > maxOf(echo * 2.6, 1800.0)) loud + 1 else 0
                    if (loud >= 5) { v.stopSpeaking(); break }
                }
            } catch (_: Exception) {
            } finally {
                try { rec?.stop() } catch (_: Exception) {}
                try { rec?.release() } catch (_: Exception) {}
            }
        }
        guard.start()
        try { v.speakAndWait(text) } finally { stop.set(true); guard.join(1500) }
    }

    // ---- owner-only commands ------------------------------------------------------------------

    /** "Only my voice" is trained and we can record + transcribe ourselves: commands are checked too. */
    private fun ownerMode(): Boolean =
        Prefs.voiceLock(this) && Prefs.voicePrint(this) != null && WakeWord.load(applicationContext) != null &&
            (Prefs.geminiKey(this).isNotBlank() || (BuildConfig.FREE && Prefs.claudeKey(this).isNotBlank()))

    /** Ultron's answer when someone else gives the command. */
    @Volatile
    private var lastRefusal = 0L

    @Volatile private var lastFindAsk = 0L

    private fun refuseStranger(@Suppress("UNUSED_PARAMETER") v: Voice) {
        // BUG FIX: Ultron used to SAY "Ye Sohail ki awaaz nahi hai..." out loud whenever someone else in the office
        // spoke, which was embarrassing. Now it stays silent: a red dot only, and the reason is shown in the app.
        lastRefusal = System.currentTimeMillis()
        Prefs.setVoiceLast(this, "Kisi aur ki awaaz thi, chup raha (" +
            java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(java.util.Date()) + ")")
        setDot(Color.rgb(235, 100, 100))
    }

    /** Listens for the next command. In owner mode only the owner's voice is accepted. */
    private fun hear(v: Voice, sec: Long): String {
        if (!ownerMode()) return v.listenOnce(sec)
        JarvisState.caption = ""
        val got = WakeWord(applicationContext).recordCommand(sec) { !active || hangup } ?: return ""
        if (VoiceLock.check(applicationContext, got.second) != null) {
            refuseStranger(v)
            return ""
        }
        status.show("Thinking…", colThinking.first, colThinking.second)
        val text = try { VoiceNotes.transcribeCommand(applicationContext, wav(got.first)) } catch (_: Exception) { null }
        if (text == null) {
            // BUG FIX: the free AI couldn't turn the voice into text (limit / network). Before, Ultron then did
            // nothing and the mic just opened again. Now: say so and hear the command once more with Google's
            // recognizer (it was your voice already: the voice check above passed).
            lastListenFallback = System.currentTimeMillis()
            JarvisState.caption = "Dobara boliye…"
            status.show("Speaking…", colSpeaking.first, colSpeaking.second)
            v.speakAndWait("Dobara boliye")
            status.show("Listening…", colListening.first, colListening.second)
            return v.listenOnce(sec)
        }
        val t = text.trim()
        if (t.isNotBlank()) JarvisState.caption = t
        return t
    }

    @Volatile
    private var lastListenFallback = 0L

    // ---- note after a phone call -------------------------------------------------------------

    private val events = LinkedBlockingQueue<String>()
    private var callWatcher: Any? = null

    /** Notices when a phone call ends, so Ultron can offer to take a note. */
    private fun watchCalls() {
        registerUnlock()
        registerBattery()
        if (checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val tm = getSystemService(android.telephony.TelephonyManager::class.java) ?: return
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                val cb = object : android.telephony.TelephonyCallback(), android.telephony.TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) {
                        onCallState(state)
                    }
                }
                tm.registerTelephonyCallback(mainExecutor, cb)
                callWatcher = cb
            } else {
                @Suppress("DEPRECATION")
                val l = object : android.telephony.PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                        onCallState(state)
                    }
                }
                tm.listen(l, android.telephony.PhoneStateListener.LISTEN_CALL_STATE)
                callWatcher = l
            }
        } catch (_: Exception) {
        }
    }

    private var lastCallState = android.telephony.TelephonyManager.CALL_STATE_IDLE
    private var answered = false

    /** Call ended -> offer a note. Rang and stopped without being answered -> missed call handling. */
    private fun onCallState(state: Int) {
        when (state) {
            android.telephony.TelephonyManager.CALL_STATE_RINGING -> answered = false
            android.telephony.TelephonyManager.CALL_STATE_OFFHOOK -> answered = true
            android.telephony.TelephonyManager.CALL_STATE_IDLE -> {
                if (lastCallState == android.telephony.TelephonyManager.CALL_STATE_OFFHOOK && Prefs.callNotes(this)) {
                    // Quiet: no spoken "kya baat hui?" after every call; a notification instead
                    val who = CallNotes.lastCall(applicationContext)?.first.orEmpty()
                    Daily.notify(applicationContext, "Call note", (if (who.any { it.isLetter() }) "$who se baat note karni ho to " else "Call ki baat note karni ho to ") +
                        "bolein: \"Ultron, call note: ...\"")
                }
                if (lastCallState == android.telephony.TelephonyManager.CALL_STATE_RINGING && !answered) Missed.onMissed(applicationContext)
                    .also { Thread { try { Thread.sleep(2500); Watch.onMissed(applicationContext) } catch (_: Exception) {} }.start() }
            }
        }
        lastCallState = state
    }

    private var unlockReceiver: android.content.BroadcastReceiver? = null

    /** When the phone is unlocked, send any "busy" WhatsApps that were waiting for it. */
    private fun registerUnlock() {
        if (unlockReceiver != null) return
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                Unlocker.onUserUnlocked()
                Thread { try { Thread.sleep(1500); Missed.sendMessageNowOrLater(applicationContext) } catch (_: Exception) {} }.start()
            }
        }
        try {
            val f = android.content.IntentFilter(Intent.ACTION_USER_PRESENT)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(r, f)
            unlockReceiver = r
        } catch (_: Exception) {
        }
    }

    private var batteryReceiver: android.content.BroadcastReceiver? = null

    /** Low battery (15%, 5%) and full charge: Ultron says it out loud and shows a notification. */
    private fun registerBattery() {
        if (batteryReceiver != null) return
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                Watch.onBattery(applicationContext, i)
                val say = PhoneCare.onBattery(applicationContext, i) ?: return
                // Quiet: a notification only (Ultron talking out loud by itself in the office was odd)
                Daily.notify(applicationContext, "Battery", say)
            }
        }
        try {
            val f = android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(r, f)
            batteryReceiver = r
        } catch (_: Exception) {
        }
    }

    private fun stopWatchingCalls() {
        batteryReceiver?.let { try { unregisterReceiver(it) } catch (_: Exception) {} }
        batteryReceiver = null
        unlockReceiver?.let { try { unregisterReceiver(it) } catch (_: Exception) {} }
        unlockReceiver = null
        val tm = getSystemService(android.telephony.TelephonyManager::class.java) ?: return
        try {
            val w = callWatcher
            if (Build.VERSION.SDK_INT >= 31 && w is android.telephony.TelephonyCallback) tm.unregisterTelephonyCallback(w)
            if (w is android.telephony.PhoneStateListener) tm.listen(w, android.telephony.PhoneStateListener.LISTEN_NONE)
        } catch (_: Exception) {
        }
        callWatcher = null
    }

    /** "Call khatam. Kuch note karna hai?" — saves what you say as a note. */
    private fun callNote(v: Voice) {
        Thread.sleep(1500)
        v.unmute()
        status.show("Speaking…", colSpeaking.first, colSpeaking.second)
        val who = CallNotes.lastCall(applicationContext)
        val name = who?.first.orEmpty()
        val named = name.isNotBlank() && name.any { it.isLetter() }
        v.speakAndWait(if (named) "$name se kya baat hui? Kuch note karna hai?" else "Call khatam ho gayi. Kya baat hui, kuch note karna hai?")
        status.show("Listening…", colListening.first, colListening.second)
        val said = hear(v, 12).trim()
        val no = said.isBlank() || listOf("nahi", "nahin", "no", "nope", "نہیں", "نہ", "nai").any {
            said.lowercase().split(Regex("\\s+")).firstOrNull() == it || said.lowercase() == it
        }
        status.show("Speaking…", colSpeaking.first, colSpeaking.second)
        if (no) {
            v.speakAndWait("ٹھیک ہے۔")
        } else {
            val stamp = java.text.SimpleDateFormat("d MMM h:mm a", java.util.Locale.US).format(java.util.Date())
            if (who != null) {
                CallNotes.add(applicationContext, who.first, who.second, said)
            } else {
                Extras.notes(applicationContext, org.json.JSONObject().put("action", "add").put("text", "Call note ($stamp): $said"))
            }
            ChatLog.add(applicationContext, "jarvis", "📝 Call note${if (who != null) " (${who.first})" else ""}: $said")
            v.speakAndWait(if (named) "Theek hai, $name ki baat note kar li." else "Note kar liya.")
        }
        status.hide()
    }

    /** "Bataiye kya karna hai?", "aur kya madad karun?" ... a polite ending, not a real question. */
    private fun fillerQuestion(reply: String): Boolean {
        val last = reply.trimEnd().split(Regex("(?<=[.!۔])\\s+")).last().lowercase()
        return Regex(
            "(kya (kaam )?karna hai|kya karun|kya madad|madad kar sakta|aur kuch|koi aur|kya hukam|naya hukam|kya khidmat|" +
                "kya sochna|bataiye|batayein|farmaiye|what else|anything else|how can i help|کیا کرنا ہے|کیا مدد|کوئی اور|بتائیں|حکم)"
        ).containsMatchIn(last) && last.length < 90
    }

    private fun isWakeUp(text: String): Boolean {
        val s = text.lowercase().trim().trimEnd('.', '!', '?', '؟', '۔')
        if (s.split(Regex("\\s+")).size > 5) return false
        return Regex("(wake ?up|wakeup|ویک ?اپ|uth jao|uth jaao|اٹھ جاؤ|اٹھو|jaag jao|جاگ جاؤ)").containsMatchIn(s)
    }

    private fun wakeUpGreeting(v: Voice) {
        try {
            startActivity(Intent(this, HudActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        } catch (_: Exception) {
        }
        var weather = ""
        val th = Thread {
            weather = try { Extras.weather(applicationContext, "") } catch (_: Exception) { "" }
        }.apply { start() }
        th.join(3500)
        val m = Regex("now (-?\\d+)°C").find(weather)
        val time = java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(java.util.Date())
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val hello = when (hour) { in 4..11 -> "Good morning"; in 12..16 -> "Good afternoon"; else -> "Good evening" }
        val msg = "$hello sir, welcome back. Abhi $time ho rahe hain" +
            (if (m != null) ", bahar ${m.groupValues[1]} degree hai" else "") +
            ". Systems online hain, batayein kya karna hai?"
        JarvisState.caption = msg
        lastReply = msg
        ChatLog.add(applicationContext, "jarvis", msg)
        status.show("Speaking…", colSpeaking.first, colSpeaking.second)
        v.speakAndWait(msg)
    }

    private fun isStop(text: String): Boolean {
        val s = text.lowercase().trim().trimEnd('.', '!', '?', '؟', '۔')
        if (s in listOf("stop", "goodbye", "exit", "that's all", "thats all", "never mind", "nevermind")) return true
        // Short goodbyes in Urdu / Roman Urdu end the live chat ("bas", "shukriya", "Allah hafiz"...).
        if (s.split(Regex("\\s+")).size > 5) return false
        val bye = listOf(
            "bas", "bus karo", "band karo", "shukriya", "shukria", "thank you", "thanks", "allah hafiz", "khuda hafiz",
            "bye", "chalo bas", "theek hai bas", "بس", "شکریہ", "اللہ حافظ", "خدا حافظ", "بند کرو", "تھینک یو", "بائے"
        )
        return bye.any { b -> s == b || s.startsWith("$b ") || s.endsWith(" $b") }
    }

    /** true = turn screen sharing on, false = off, null = not about screen sharing. */
    private fun screenShareCommand(text: String): Boolean? {
        val s = text.lowercase()
        val about = ("screen" in s || "اسکرین" in s || "سکرین" in s) &&
            listOf("share", "شیئر", "dekh", "دیکھ", "look", "see").any { it in s }
        if (!about) return null
        val off = listOf("band", "بند", "off", "stop", "mat", "مت", "ruk", "رک").any { it in s }
        return !off
    }

    private fun friendly(e: Exception): String {
        val msg = e.message ?: ""
        if (BuildConfig.FREE) return when {
            e is java.net.UnknownHostException || e is java.net.ConnectException ||
                e is java.net.SocketTimeoutException || e is java.net.NoRouteToHostException ->
                "I could not reach the internet. Please check your connection, and that Ultron is allowed to use data."
            msg.startsWith("API ") -> FreeBrain.friendly(msg)
            else -> "Error: ${e.javaClass.simpleName}: ${e.message ?: ""}".take(200)
        }
        return when {
            "credit balance" in msg -> "Your Claude credit balance is too low."
            "API 401" in msg -> "Claude rejected my API key."
            "API 429" in msg -> "Claude says I am sending too many requests. Please wait a minute."
            "API 529" in msg || "API 5" in msg -> "Claude is busy right now. Please try again."
            msg.startsWith("API ") -> "Claude gave an error. $msg".take(160)
            !Prefs.claudeKey(this).trim().startsWith("sk-ant-") ->
                "My Claude API key looks wrong. It should start with sk-ant-. Please paste it again in settings."
            e is java.net.UnknownHostException || e is java.net.ConnectException ||
                e is java.net.SocketTimeoutException || e is java.net.NoRouteToHostException ->
                "I could not reach the internet. Please check your connection, and that Ultron is allowed to use data."
            e is javax.net.ssl.SSLException -> "Secure connection failed. Check the phone's date and time."
            else -> "Error: ${e.javaClass.simpleName}: ${e.message ?: ""}".take(200)
        }
    }

    // A tiny status dot (green = waiting for "Ultron", orange = busy). Having a visible overlay
    // is also what lets Android allow Ultron to open other apps from the background.
    private fun showDot() {
        if (!Settings.canDrawOverlays(this)) return
        main.post {
            try {
                val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val view = View(this)
                view.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.rgb(46, 204, 113))
                }
                val size = (14 * resources.displayMetrics.density).toInt()
                val lp = WindowManager.LayoutParams(
                    size,
                    size,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                )
                lp.gravity = Gravity.TOP or Gravity.END
                lp.x = (8 * resources.displayMetrics.density).toInt()
                lp.y = (30 * resources.displayMetrics.density).toInt()
                wm.addView(view, lp)
                dot = view
            } catch (_: Exception) {
            }
        }
    }

    private fun setDot(color: Int) {
        main.post { (dot?.background as? GradientDrawable)?.setColor(color) }
    }

    private fun toast(text: String) {
        main.post { Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show() }
    }

    private var wakeLock: android.os.PowerManager.WakeLock? = null

    @Suppress("DEPRECATION")
    private fun wakeScreenIfLocked(): android.os.PowerManager.WakeLock? = try {
        if (!Unlocker.isLocked(this)) null else
            (getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).newWakeLock(
                android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    android.os.PowerManager.ON_AFTER_RELEASE, "jarvis:talk"
            ).apply { setReferenceCounted(false); acquire(5 * 60_000L) }
    } catch (_: Exception) {
        null
    }

    override fun onDestroy() {
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        wakeLock = null
        stopWatchingCalls()
        running = false
        instance = null
        ScreenShare.refreshBadge(applicationContext)
        JarvisState.mode = "off"
        active = false
        oneShot = false
        voice?.shutdown()
        status.destroy()
        Voice.forceUnmute(applicationContext)
        main.post {
            try {
                dot?.let { (getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(it) }
            } catch (_: Exception) {
            }
            dot = null
        }
        exec.shutdownNow()
        super.onDestroy()
    }
}
