package com.sohail.ultron

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout

/**
 * The same animated arc-reactor orb as the main screen, floating over whatever app is open while
 * Jarvis is listening, thinking or speaking. Hidden the rest of the time. Touches pass through it.
 */
class StatusOverlay(private val ctx: Context) {
    companion object {
        /** The floating orb, if it exists, so a screenshot can hide it for a moment. */
        @Volatile
        var live: View? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var caption: android.widget.TextView? = null

    /** Set once Jarvis is switched off: a late "show" from a finishing task must not bring the orb back. */
    @Volatile
    private var destroyed = false

    /** When the orb last had a reason to be on screen (listening / thinking / speaking). */
    @Volatile
    private var busyAt = 0L

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    @Suppress("UNUSED_PARAMETER")
    fun show(text: String, colorFrom: Int, colorTo: Int) {
        JarvisState.mode = when {
            text.startsWith("Listen") -> "listening"
            text.startsWith("Think") -> "thinking"
            text.startsWith("Speak") -> "speaking"
            else -> JarvisState.mode
        }
        if (destroyed || !JarvisService.running) return
        if (!Settings.canDrawOverlays(ctx)) return
        busyAt = System.currentTimeMillis()
        main.post {
            if (destroyed || !JarvisService.running) return@post
            try {
                val v = view ?: create()
                if (v.visibility != View.VISIBLE || v.alpha < 1f) {
                    v.visibility = View.VISIBLE
                    v.animate().cancel()
                    v.scaleX = 0.7f
                    v.scaleY = 0.7f
                    v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220).start()
                }
            } catch (_: Exception) {
            }
        }
    }

    fun hide() {
        JarvisState.mode = if (JarvisService.running) "idle" else "off"
        JarvisState.level = 0f
        main.post {
            val v = view ?: return@post
            v.animate().cancel()
            v.animate().alpha(0f).scaleX(0.8f).scaleY(0.8f).setDuration(200)
                .withEndAction { v.visibility = View.GONE }.start()
        }
    }

    fun destroy() {
        destroyed = true
        main.post {
            try {
                view?.let { (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(it) }
            } catch (_: Exception) {
            }
            view = null
            live = null
            caption = null
        }
    }

    private fun create(): View {
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val box = FrameLayout(ctx).apply {
            // a dark glass disc behind the orb so it stands out on light and dark apps alike
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(36).toFloat()
                colors = intArrayOf(Color.argb(225, 8, 14, 28), Color.argb(235, 18, 22, 34))
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                setStroke(dp(1), Color.argb(90, 90, 200, 255))
            }
            elevation = dp(10).toFloat()
            alpha = 0f
            clipToOutline = true
        }
        val col = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(14), 0, dp(14), dp(14))
        }
        col.addView(ParticleOrb(ctx), android.widget.LinearLayout.LayoutParams(dp(210), dp(190)))
        val cap = android.widget.TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            maxLines = 5
            ellipsize = android.text.TextUtils.TruncateAt.START
            maxWidth = dp(300)
            visibility = View.GONE
        }
        col.addView(cap, android.widget.LinearLayout.LayoutParams(dp(300), FrameLayout.LayoutParams.WRAP_CONTENT))
        box.addView(col, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        caption = cap
        // Refresh the live words ~8 times a second while the orb is shown.
        val tick = object : Runnable {
            override fun run() {
                val c = caption ?: return
                val v0 = view
                // Safety net: Jarvis switched off -> remove the orb; Jarvis idle for a few seconds -> hide it.
                if (v0 != null && (destroyed || !JarvisService.running)) {
                    try { (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v0) } catch (_: Exception) {}
                    view = null; live = null; caption = null
                    return
                }
                val m = JarvisState.mode
                if (m == "listening" || m == "thinking" || m == "speaking") busyAt = System.currentTimeMillis()
                if (v0?.visibility == View.VISIBLE && System.currentTimeMillis() - busyAt > 4000) {
                    v0.animate().cancel()
                    v0.alpha = 0f
                    v0.visibility = View.GONE
                }
                if (view?.visibility == View.VISIBLE) {
                    val t = JarvisState.caption
                    val label = when (JarvisState.mode) {
                        "listening" -> if (t.isBlank()) "Bolen, main sun raha hun…" else t
                        "thinking" -> if (t.isBlank()) "Soch raha hun…" else t
                        else -> t
                    }
                    if (c.text.toString() != label) c.text = label
                    c.alpha = if (JarvisState.mode == "listening" || JarvisState.mode == "thinking") 0.8f else 1f
                    c.visibility = if (label.isBlank()) View.GONE else View.VISIBLE
                }
                main.postDelayed(this, 120)
            }
        }
        main.post(tick)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        lp.y = dp(90)
        wm.addView(box, lp)
        view = box
        live = box
        return box
    }
}
