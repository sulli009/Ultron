package com.sohail.ultron

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Iron Man style full-screen HUD for a phone standing on the desk: big clock, date, the live orb,
 * weather, battery, today's reminders and what Jarvis is saying. The screen stays on.
 * Tap the orb to talk to Jarvis; press Back to leave.
 */
class HudActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val cyan = Color.rgb(80, 220, 255)
    private val dim = Color.argb(150, 160, 225, 255)
    private val red = Color.rgb(255, 90, 80)

    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var status: TextView
    private lateinit var caption: TextView
    private lateinit var weather: TextView
    private lateinit var battery: TextView
    private lateinit var reminders: TextView
    private var lastWeather = 0L

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_FULLSCREEN)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        if (android.os.Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(2, 6, 14)) }
        root.addView(GridView(this), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18), dp(28), dp(18), dp(20))
        }
        col.addView(label("J.A.R.V.I.S  ·  ${Prefs.userName(this).ifBlank { "ONLINE" }.uppercase()}", 12f, dim, spacing = 0.3f))
        clock = label("", 64f, Color.WHITE, light = true)
        col.addView(clock)
        date = label("", 15f, cyan, spacing = 0.15f)
        col.addView(date)

        col.addView(ParticleOrb(this).apply {
            setOnClickListener {
                try {
                    startActivity(Intent(this@HudActivity, CallJarvisActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {
                }
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        status = label("", 13f, cyan, spacing = 0.25f)
        col.addView(status)
        caption = label("", 17f, Color.WHITE).apply { maxLines = 3; setPadding(0, dp(6), 0, dp(10)) }
        col.addView(caption)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        weather = panel("WEATHER", "Loading…")
        battery = panel("POWER", "--")
        row.addView(weather.parent as View, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f).apply { marginEnd = dp(6) })
        row.addView(battery.parent as View, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) })
        col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        reminders = panel("TODAY", "")
        col.addView(reminders.parent as View, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })

        root.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        main.post(tick)
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = Date()
            clock.text = SimpleDateFormat("h:mm", Locale.US).format(now)
            date.text = SimpleDateFormat("EEEE, d MMMM", Locale.US).format(now).uppercase()
            val mode = JarvisState.mode
            status.text = when (mode) {
                "listening" -> "●  LISTENING"
                "thinking" -> "●  PROCESSING"
                "speaking" -> "●  SPEAKING"
                "idle" -> "●  STANDING BY · SAY \"JARVIS\""
                else -> "●  OFFLINE · TAP THE ORB"
            }
            status.setTextColor(if (mode == "off") red else cyan)
            caption.text = JarvisState.caption
            battery.text = batteryText()
            val today = Reminders.all(this@HudActivity).filter { sameDay(it.at, now.time) }.sortedBy { it.at }
            reminders.text = if (today.isEmpty()) "No reminders today" else today.take(3).joinToString("\n") {
                SimpleDateFormat("h:mm a", Locale.US).format(Date(it.at)) + "  ·  " + it.text
            }
            if (System.currentTimeMillis() - lastWeather > 20 * 60_000) {
                lastWeather = System.currentTimeMillis()
                loadWeather()
            }
            main.postDelayed(this, 1000)
        }
    }

    private fun sameDay(a: Long, b: Long): Boolean {
        val f = SimpleDateFormat("yyyyMMdd", Locale.US)
        return f.format(Date(a)) == f.format(Date(b))
    }

    private fun batteryText(): String {
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return "--"
        val lvl = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        return "$lvl%" + if (charging) "  ⚡ charging" else ""
    }

    private fun loadWeather() {
        Thread {
            val w = try { Extras.weather(applicationContext, "") } catch (_: Exception) { "" }
            val m = Regex("Weather in (.+?): now (-?\\d+)°C \\(feels (-?\\d+)°C\\), (.+?), humidity (\\d+)%").find(w)
            runOnUiThread {
                weather.text = if (m == null) "Not available" else {
                    val (city, t, feels, word, hum) = m.destructured
                    "$t°C  ${word.replaceFirstChar { it.uppercase() }}\n$city · feels $feels° · $hum%"
                }
            }
        }.start()
    }

    private fun label(t: String, size: Float, color: Int, light: Boolean = false, spacing: Float = 0f) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        letterSpacing = spacing
        typeface = Typeface.create(if (light) "sans-serif-thin" else "sans-serif-medium", Typeface.NORMAL)
        setShadowLayer(dp(8).toFloat(), 0f, 0f, Color.argb(160, 60, 200, 255))
    }

    /** A thin-bordered HUD panel with a small title; returns the value TextView (its parent is the panel). */
    private fun panel(title: String, value: String): TextView {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.argb(60, 20, 90, 140))
                setStroke(dp(1), Color.argb(140, 80, 220, 255))
            }
        }
        box.addView(TextView(this).apply {
            text = title
            textSize = 10.5f
            letterSpacing = 0.3f
            setTextColor(dim)
        })
        val v = TextView(this).apply {
            text = value
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(0, dp(4), 0, 0)
        }
        box.addView(v)
        return v
    }

    /** Faint moving scan lines and corner brackets behind everything. */
    private class GridView(ctx: Context) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(28, 80, 220, 255); strokeWidth = 1f }
        private val corner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(170, 80, 220, 255); strokeWidth = 4f; style = Paint.Style.STROKE
        }
        private val scan = Paint().apply { color = Color.argb(40, 80, 220, 255) }
        private val r = RectF()

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val step = 48f * resources.displayMetrics.density / 2
            var x = 0f
            while (x < w) { c.drawLine(x, 0f, x, h, p); x += step }
            var y = 0f
            while (y < h) { c.drawLine(0f, y, w, y, p); y += step }
            val k = 40f * resources.displayMetrics.density
            val m = 14f * resources.displayMetrics.density
            for ((cx, cy, sx, sy) in listOf(
                floatArrayOf(m, m, 1f, 1f), floatArrayOf(w - m, m, -1f, 1f),
                floatArrayOf(m, h - m, 1f, -1f), floatArrayOf(w - m, h - m, -1f, -1f)
            ).map { listOf(it[0], it[1], it[2], it[3]) }) {
                c.drawLine(cx, cy, cx + k * sx, cy, corner)
                c.drawLine(cx, cy, cx, cy + k * sy, corner)
            }
            val t = (System.currentTimeMillis() % 4000) / 4000f
            r.set(0f, h * t, w, h * t + 6f)
            c.drawRect(r, scan)
            postInvalidateDelayed(40)
        }
    }
}
