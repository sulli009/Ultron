package com.sohail.ultron

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A small floating checklist at the top of the screen while Ultron does a multi-step job in other apps
 * (open Gemini, type the prompt, wait for the picture, save it, send it on WhatsApp):
 *
 *   Gemini image
 *   ✓ Understand the request
 *   ✓ Open Gemini
 *   ● Create the image
 *   ○ Send to Dad on WhatsApp
 *   2/4 done · 50%
 *
 * Touches pass through it. It disappears a few seconds after the job ends.
 */
object TaskPanel {
    private val main = Handler(Looper.getMainLooper())
    private var view: LinearLayout? = null
    private var appCtx: Context? = null

    @Volatile private var title = ""
    @Volatile private var steps: List<String> = emptyList()
    @Volatile private var done = 0
    @Volatile private var failed = -1
    @Volatile private var note = ""
    private var gen = 0

    private fun dp(v: Int) = ((appCtx?.resources?.displayMetrics?.density ?: 3f) * v).toInt()

    fun start(ctx: Context, title: String, steps: List<String>) {
        appCtx = ctx.applicationContext
        this.title = title
        this.steps = steps
        done = 0
        failed = -1
        note = ""
        gen++
        render()
    }

    fun doneCount() = done

    /** Marks steps 0..[index] as done. */
    fun done(index: Int) {
        done = maxOf(done, index + 1)
        render()
    }

    /** Small grey line under the steps, e.g. "waiting for Gemini… 12 s". */
    fun note(text: String) {
        note = text
        render()
    }

    fun fail(index: Int, why: String = "") {
        failed = index
        note = why
        render()
        finish(4500)
    }

    fun finish(afterMs: Long = 2500) {
        if (failed < 0) done = steps.size
        render()
        val g = gen
        main.postDelayed({ if (g == gen) remove() }, afterMs)
    }

    /** Hides / shows the panel and the orb right away (waits for it), so a screenshot doesn't include them. */
    fun hideOverlaysForCapture(hide: Boolean) {
        val latch = CountDownLatch(1)
        main.post {
            val vis = if (hide) View.INVISIBLE else View.VISIBLE
            view?.visibility = vis
            StatusOverlay.live?.let { if (hide) it.visibility = View.INVISIBLE else if (it.alpha > 0.5f) it.visibility = View.VISIBLE }
            latch.countDown()
        }
        latch.await(1, TimeUnit.SECONDS)
        if (hide) Thread.sleep(250) // let the screen redraw without them
    }

    private fun remove() {
        val v = view ?: return
        try {
            (v.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v)
        } catch (_: Exception) {
        }
        view = null
    }

    private fun render() {
        val ctx = appCtx ?: return
        if (!Settings.canDrawOverlays(ctx)) return
        main.post {
            try {
                val box = view ?: create(ctx)
                box.removeAllViews()
                box.addView(TextView(ctx).apply {
                    text = title
                    setTextColor(Color.WHITE)
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, 0, 0, dp(6))
                })
                steps.forEachIndexed { i, s ->
                    val (mark, color) = when {
                        i == failed -> "✗" to Color.rgb(255, 110, 110)
                        i < done -> "✓" to Color.rgb(120, 230, 160)
                        i == done && failed < 0 -> "●" to Color.rgb(110, 200, 255)
                        else -> "○" to Color.argb(150, 255, 255, 255)
                    }
                    box.addView(TextView(ctx).apply {
                        text = "$mark  $s"
                        setTextColor(color)
                        textSize = 13.5f
                        setPadding(0, dp(2), 0, dp(2))
                    })
                }
                val pct = if (steps.isEmpty()) 0 else done * 100 / steps.size
                box.addView(TextView(ctx).apply {
                    text = (if (failed >= 0) "Stopped" else "${done.coerceAtMost(steps.size)}/${steps.size} done · $pct%") +
                        (if (note.isNotBlank()) "\n$note" else "")
                    setTextColor(Color.argb(190, 255, 255, 255))
                    textSize = 12f
                    setPadding(0, dp(6), 0, 0)
                })
            } catch (_: Exception) {
            }
        }
    }

    private fun create(ctx: Context): LinearLayout {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.argb(232, 12, 16, 28))
                setStroke(dp(1), Color.argb(110, 90, 200, 255))
            }
            elevation = dp(8).toFloat()
        }
        val lp = WindowManager.LayoutParams(
            dp(290),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.y = dp(70)
        (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).addView(box, lp)
        view = box
        return box
    }
}
