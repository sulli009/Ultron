package com.sohail.ultron

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.TextView

/**
 * Screen Share mode: while it is on, Jarvis keeps watching your screen. Every command ("Jarvis, isko like
 * kar do", "ye kis ka number hai", "is video ko save karo") first looks at the screen and then just DOES it,
 * answering in a word or two ("Haan", "Ho gaya"). Videos and music keep playing: nothing is muted, and if
 * the speech recognizer paused them, they are started again right after.
 * A small "● SCREEN SHARE" badge stays on top; tap it to turn the mode off.
 */
object ScreenShare {
    private val main = Handler(Looper.getMainLooper())
    private var badge: android.view.View? = null

    @Volatile
    private var lastUse = 0L

    /**
     * On, unless it was forgotten: after 20 minutes with no command it switches itself off, so Jarvis doesn't
     * stay in the quiet, look-at-the-screen-first mode by surprise.
     */
    fun isOn(ctx: Context): Boolean {
        if (!Prefs.screenShare(ctx)) return false
        val now = System.currentTimeMillis()
        if (lastUse == 0L) lastUse = now
        if (now - lastUse > 20 * 60_000L) {
            set(ctx, false)
            return false
        }
        return true
    }

    /** A command arrived while screen share is on: keep it alive. */
    fun touch() { lastUse = System.currentTimeMillis() }

    fun set(ctx: Context, on: Boolean) {
        Prefs.setScreenShare(ctx, on)
        lastUse = System.currentTimeMillis()
        refreshBadge(ctx)
    }

    /** The note added to every command while the mode is on. */
    const val NOTE =
        "\n[SCREEN SHARE MODE is ON: first call look_screen (or read_screen) to see what is on the user's screen right now, " +
            "then DO what they ask on that screen with the screen tools, quietly. Your spoken reply must be 1 to 4 words, " +
            "like 'Haan', 'Ho gaya', 'Kar diya', or 'Nahi ho saka'. But when the user ASKED something (what is on the " +
            "screen, who, what, why, how much...), give the real answer in one or two short sentences. Never pause, stop or mute the video or music that is playing unless " +
            "the user asks for that.]"

    private val trouble = Regex(
        "(?i)(nahi ho|nahin ho|nahi mil|nahin mil|nahi kar|could ?n.?t|can.?t|cannot|unable|error|failed|fail|blocked|" +
            "locked|permission|not found|nahi hua|nahin hua|masla|problem|نہیں)"
    )
    private val question = Regex(
        "(?i)(\\?|؟|\\bkya\\b|\\bkia\\b|kaun|kon |kaise|kese|kyun|kyon|kahan|kitn|kab |batao|bataen|bataiye|" +
            "what|who|why|how|where|when|کیا|کون|کیسے|کیوں|کہاں|کتن|بتاؤ)"
    )
    private val speakAsk = Regex("(?i)(bol kar|bol ke|bata do|batao|sunao|awaaz|bolo|speak|tell me|بتاؤ|بولو|سناؤ)")

    /**
     * Should this reply be spoken? With voice on: always. Silent mode: only when something went wrong,
     * when Jarvis asks something back, when the user asked to be told out loud, or when it is a real answer
     * (more than a short "Ho gaya").
     */
    fun shouldSpeak(ctx: Context, heard: String, reply: String): Boolean {
        if (Prefs.screenShareVoice(ctx)) return true
        val r = reply.trim()
        if (r.endsWith("?") || r.endsWith("؟")) return true
        if (trouble.containsMatchIn(r)) return true
        if (speakAsk.containsMatchIn(heard)) return true
        if (question.containsMatchIn(heard)) return true
        return r.split(Regex("\\s+")).size > 6
    }

    /** A short buzz instead of speaking ("done"). */
    fun buzz(ctx: Context) {
        try {
            val v = if (android.os.Build.VERSION.SDK_INT >= 31) {
                (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                ctx.getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator
            }
            v.vibrate(android.os.VibrationEffect.createOneShot(60, 120))
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- keep media playing

    /** Call before listening/speaking: remembers whether a video or song was playing. */
    fun mediaPlaying(ctx: Context): Boolean =
        (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).isMusicActive

    /** If media was playing before and got paused by the microphone, press Play again. */
    fun resumeMedia(ctx: Context, wasPlaying: Boolean) {
        if (!wasPlaying) return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        Thread.sleep(500)
        if (am.isMusicActive) return
        val t = SystemClock.uptimeMillis()
        try {
            am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 0))
            am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY, 0))
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- badge

    fun refreshBadge(ctx: Context) {
        val app = ctx.applicationContext
        val show = isOn(app) && JarvisService.running && Settings.canDrawOverlays(app)
        main.post {
            try {
                val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                if (!show) {
                    badge?.let { wm.removeView(it) }
                    badge = null
                    closeInput(app)
                    return@post
                }
                if (badge != null) return@post
                val d = app.resources.displayMetrics.density
                fun pill(t: String, color: Int) = TextView(app).apply {
                    text = t
                    textSize = 11.5f
                    setTextColor(Color.WHITE)
                    setPadding((12 * d).toInt(), (7 * d).toInt(), (12 * d).toInt(), (7 * d).toInt())
                    background = GradientDrawable().apply { cornerRadius = 40 * d; setColor(color) }
                }
                val row = android.widget.LinearLayout(app).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
                row.addView(pill("⌨  Likhein", Color.argb(225, 20, 110, 200)).apply {
                    setOnClickListener { openInput(app) }
                })
                row.addView(pill("●  SHARE  ✕", Color.argb(215, 200, 30, 50)).apply {
                    setOnClickListener {
                        set(app, false)
                        android.widget.Toast.makeText(app, "Screen share off", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }, android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = (6 * d).toInt() })
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                )
                lp.gravity = Gravity.TOP or Gravity.END
                lp.x = (10 * d).toInt()
                lp.y = (36 * d).toInt()
                wm.addView(row, lp)
                badge = row
            } catch (_: Exception) {
            }
        }
    }

    private var input: android.view.View? = null

    private fun closeInput(app: Context) {
        val v = input ?: return
        try { (app.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v) } catch (_: Exception) {}
        input = null
    }

    /** A small text box over any app: type a command about the screen, Jarvis does it. */
    private fun openInput(app: Context) {
        if (input != null) return
        val d = app.resources.displayMetrics.density
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val box = android.widget.LinearLayout(app).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((10 * d).toInt(), (8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 24 * d; setColor(Color.argb(240, 14, 22, 36)); setStroke((1 * d).toInt(), Color.argb(160, 70, 200, 255))
            }
        }
        val edit = android.widget.EditText(app).apply {
            hint = "Screen ke bare mein likhein…"
            setHintTextColor(Color.argb(150, 255, 255, 255))
            setTextColor(Color.WHITE)
            textSize = 15f
            background = null
            maxLines = 3
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEND
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        fun send() {
            val t = edit.text.toString().trim()
            if (t.isEmpty()) return
            closeInput(app)
            val svc = JarvisService.instance
            if (svc == null) {
                android.widget.Toast.makeText(app, "Jarvis on nahi hai", android.widget.Toast.LENGTH_SHORT).show()
            } else svc.submitTyped(t)
        }
        edit.setOnEditorActionListener { _, _, _ -> send(); true }
        box.addView(edit, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(TextView(app).apply {
            text = "➤"; textSize = 20f; setTextColor(Color.rgb(70, 225, 255))
            setPadding((10 * d).toInt(), 0, (8 * d).toInt(), 0)
            setOnClickListener { send() }
        })
        box.addView(TextView(app).apply {
            text = "✕"; textSize = 18f; setTextColor(Color.argb(200, 255, 255, 255))
            setPadding((8 * d).toInt(), 0, (6 * d).toInt(), 0)
            setOnClickListener { closeInput(app) }
        })
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP
        lp.y = (80 * d).toInt()
        lp.horizontalMargin = 0.03f
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        try {
            wm.addView(box, lp)
            input = box
            edit.requestFocus()
            main.postDelayed({
                (app.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .showSoftInput(edit, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }, 200)
        } catch (_: Exception) {
        }
    }
}
