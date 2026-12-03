package com.sohail.ultron

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Iron Man style "arc reactor" orb. It glows and breathes while idle, reacts to your voice while
 * listening, spins fast while thinking and pulses with a waveform while speaking.
 */
class OrbView(ctx: Context) : View(ctx) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = 0.12f
    }
    private val start = System.nanoTime()
    private var smooth = 0f
    private val arc = RectF()

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null) // needed for the blur glow
    }

    private fun colors(mode: String): Pair<Int, Int> = when (mode) {
        "listening" -> Color.rgb(0, 210, 255) to Color.rgb(30, 90, 255)
        "thinking" -> Color.rgb(190, 110, 255) to Color.rgb(100, 30, 210)
        "speaking" -> Color.rgb(255, 196, 60) to Color.rgb(230, 70, 40)
        "idle" -> if (JarvisMood.enabled(context)) JarvisMood.color(context).let { it to darker(it) }
            else Color.rgb(80, 220, 255) to Color.rgb(20, 120, 200)
        else -> Color.rgb(120, 130, 150) to Color.rgb(60, 66, 80)
    }

    private fun darker(c: Int) = Color.rgb(Color.red(c) * 6 / 10, Color.green(c) * 6 / 10, Color.blue(c) * 6 / 10)

    private fun text(mode: String) = when (mode) {
        "listening" -> "LISTENING"
        "thinking" -> "THINKING"
        "speaking" -> "SPEAKING"
        "idle" -> "SAY  “JARVIS”"
        else -> "TAP TO START"
    }

    private fun withAlpha(c: Int, a: Int) = Color.argb(a.coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val t = (System.nanoTime() - start) / 1e9f
        val mode = if (JarvisService.running || JarvisState.mode == "thinking" || JarvisState.mode == "speaking")
            JarvisState.mode else "off"
        val (c1, c2) = colors(mode)
        val target = when (mode) {
            "listening" -> 0.25f + JarvisState.level * 0.75f
            "speaking" -> 0.45f + 0.45f * abs(sin(t * 9f) * sin(t * 3.3f))
            "thinking" -> 0.35f + 0.1f * sin(t * 6f)
            "idle" -> 0.15f + 0.07f * sin(t * 1.6f)
            else -> 0.06f + 0.03f * sin(t * 1.2f)
        }
        smooth += (target - smooth) * 0.15f

        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2
        val cy = h * 0.44f
        val r = min(w, h) * 0.24f

        // soft outer glow
        val gr = r * (2.0f + smooth * 0.6f)
        glow.shader = RadialGradient(cx, cy, gr, withAlpha(c1, 150), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, gr, glow)

        // waveform ring: bars around the orb
        val bars = 72
        stroke.strokeWidth = r * 0.035f
        for (i in 0 until bars) {
            val a = (i.toFloat() / bars) * 2 * PI.toFloat()
            val n = 0.5f + 0.5f * sin(a * 5 + t * 4f) * cos(a * 3 - t * 2.6f)
            val len = r * (0.06f + smooth * 0.42f * n)
            val r0 = r * 1.18f
            stroke.color = withAlpha(if (i % 2 == 0) c1 else c2, 200)
            c.drawLine(cx + cos(a) * r0, cy + sin(a) * r0, cx + cos(a) * (r0 + len), cy + sin(a) * (r0 + len), stroke)
        }

        // spinning reactor arcs
        val speed = when (mode) { "thinking" -> 260f; "speaking" -> 120f; "listening" -> 90f; "idle" -> 40f; else -> 12f }
        for (k in 0 until 3) {
            val rr = r * (1.02f - k * 0.13f)
            arc.set(cx - rr, cy - rr, cx + rr, cy + rr)
            stroke.strokeWidth = r * (0.05f - k * 0.01f)
            stroke.color = withAlpha(if (k == 1) c2 else c1, 230 - k * 40)
            val base = t * speed * (if (k % 2 == 0) 1 else -1) * (1 + k * 0.35f)
            for (s in 0 until 3) c.drawArc(arc, base + s * 120f, 70f - k * 12f, false, stroke)
        }

        // glowing core
        val core = r * (0.52f + smooth * 0.14f)
        fill.maskFilter = BlurMaskFilter(r * 0.18f, BlurMaskFilter.Blur.NORMAL)
        fill.shader = RadialGradient(cx, cy, core * 1.25f, intArrayOf(Color.WHITE, c1, withAlpha(c2, 0)),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, core * 1.25f, fill)
        fill.maskFilter = null
        fill.shader = RadialGradient(cx, cy, core, intArrayOf(Color.WHITE, withAlpha(c1, 255), c2),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, core * 0.8f, fill)

        // label
        label.textSize = r * 0.2f
        label.color = withAlpha(c1, 235)
        c.drawText(text(mode), cx, h * 0.93f, label)

        postInvalidateOnAnimation()
    }
}
