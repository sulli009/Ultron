package com.sohail.ultron

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Live mode (like Gemini Live): open this screen = Ultron listens all the time and answers, no "Ultron" needed;
 * talk over him and he stops to listen. Close it (End, or back) = Live mode ends.
 */
class LiveActivity : Activity() {
    private val h = Handler(Looper.getMainLooper())
    private lateinit var state: TextView
    private lateinit var caption: TextView
    private var ending = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.rgb(10, 9, 11))
            setPadding(dp(24), dp(56), dp(24), dp(40))
        }
        col.addView(TextView(this).apply {
            text = "Ultron Live"; textSize = 30f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        })
        state = TextView(this).apply { textSize = 15f; setTextColor(Color.rgb(140, 200, 240)); gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0) }
        col.addView(state)
        col.addView(ParticleOrb(this), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        caption = TextView(this).apply {
            textSize = 17f; setTextColor(Color.rgb(230, 234, 240)); gravity = Gravity.CENTER
            setLineSpacing(0f, 1.15f); maxLines = 7; setPadding(0, 0, 0, dp(20))
        }
        col.addView(caption, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(TextView(this).apply {
            text = "End"; textSize = 17f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = GradientDrawable().apply { setColor(Color.rgb(220, 60, 60)); cornerRadius = dp(30).toFloat() }
            setOnClickListener { end() }
        }, LinearLayout.LayoutParams(dp(160), dp(56)))
        col.addView(TextView(this).apply {
            text = "Beech mein bol dein to Ultron ruk kar sunega"; textSize = 12.5f; setTextColor(Color.rgb(130, 140, 160))
            gravity = Gravity.CENTER; setPadding(0, dp(10), 0, 0)
        })
        setContentView(col)

        JarvisService.liveOn = true
        val i = Intent(this, JarvisService::class.java).setAction(JarvisService.ACTION_LIVE_ON)
        try {
            if (JarvisService.running) startService(i)
            else if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        } catch (_: Exception) {
        }
        h.post(tick)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!JarvisService.liveOn && !ending) { ending = true; finish(); return }
            state.text = when (JarvisState.mode) {
                "listening" -> "Sun raha hoon…"
                "thinking" -> "Soch raha hoon…"
                "speaking" -> "Bol raha hoon…"
                else -> "Live"
            }
            caption.text = JarvisState.caption
            h.postDelayed(this, 300)
        }
    }

    private fun end() {
        if (ending) return
        ending = true
        finish()
    }

    override fun onDestroy() {
        h.removeCallbacks(tick)
        if (JarvisService.liveOn) {
            JarvisService.liveOn = false
            try { startService(Intent(this, JarvisService::class.java).setAction(JarvisService.ACTION_LIVE_OFF)) } catch (_: Exception) {}
        }
        super.onDestroy()
    }
}
