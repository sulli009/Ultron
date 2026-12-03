package com.sohail.ultron

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Stonic-style core: a slowly turning sphere of glowing particles (cyan with gold sparks) around a bright
 * centre. It breathes with Jarvis's state: faster and wider while thinking, pulsing with your voice while
 * listening, shimmering while speaking. Draws its own "◉ THINKING" tag in the corner.
 */
class ParticleOrb(ctx: Context) : View(ctx) {
    private val n = 520
    private val px = FloatArray(n)
    private val py = FloatArray(n)
    private val pz = FloatArray(n)
    private val gold = BooleanArray(n)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tag = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        letterSpacing = 0.15f
    }
    private val start = System.nanoTime()
    private var energy = 0f
    private var moodAt = 0L
    private var emo = false
    private var moodColor = Color.rgb(70, 225, 255)
    private var moodLabel = ""

    init {
        // even points on a sphere (Fibonacci spiral)
        val golden = PI * (3 - sqrt(5.0))
        for (i in 0 until n) {
            val y = 1 - (i / (n - 1f)) * 2
            val rad = sqrt(1 - y * y)
            val th = golden * i
            px[i] = (cos(th) * rad).toFloat()
            py[i] = y
            pz[i] = (sin(th) * rad).toFloat()
            gold[i] = (i * 7919) % 9 == 0
        }
    }

    private fun mode(): String =
        if (JarvisService.running || JarvisState.mode == "thinking" || JarvisState.mode == "speaking") JarvisState.mode else "off"

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val t = (System.nanoTime() - start) / 1e9f
        val mode = mode()
        val target = when (mode) {
            "thinking" -> 1f
            "listening" -> 0.35f + JarvisState.level * 0.65f
            "speaking" -> 0.6f + 0.3f * sin(t * 8f)
            "idle" -> 0.25f
            else -> 0.08f
        }
        energy += (target - energy) * 0.08f
        // mood colour / label are read at most every 3 s (not every frame)
        if (System.currentTimeMillis() - moodAt > 3000) {
            moodAt = System.currentTimeMillis()
            emo = JarvisMood.enabled(context)
            if (emo) { moodColor = JarvisMood.color(context); moodLabel = JarvisMood.label(context) }
        }
        val cyan = if (mode == "off") Color.rgb(90, 120, 140)
            else if (emo && mode != "listening" && mode != "thinking") moodColor else Color.rgb(70, 225, 255)
        val amber = if (mode == "off") Color.rgb(120, 110, 90) else Color.rgb(255, 196, 80)

        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2
        val cy = h / 2 + 6
        val r = min(w, h) * 0.36f * (1 + energy * 0.06f)

        // centre glow
        glow.shader = RadialGradient(
            cx, cy, r * 1.25f,
            intArrayOf(Color.argb((150 + 90 * energy).toInt().coerceAtMost(255), 210, 250, 255), Color.argb(120, 40, 190, 255), Color.TRANSPARENT),
            floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, r * 1.25f, glow)

        // rotate the sphere
        val speed = 0.25f + energy * 1.4f
        val ay = t * speed
        val ax = 0.35f + 0.15f * sin(t * 0.3f)
        val sy = sin(ay); val cyr = cos(ay)
        val sx = sin(ax); val cxr = cos(ax)
        for (i in 0 until n) {
            var x = px[i]; var y = py[i]; var z = pz[i]
            // a little noise so it looks alive
            val wob = 1 + energy * 0.07f * sin(t * 5f + i * 0.37f)
            x *= wob; y *= wob; z *= wob
            val x1 = x * cyr + z * sy
            val z1 = -x * sy + z * cyr
            val y2 = y * cxr - z1 * sx
            val z2 = y * sx + z1 * cxr
            val depth = (z2 + 1) / 2 // 0 back .. 1 front
            val a = (40 + 215 * depth).toInt()
            dot.color = if (gold[i]) Color.argb(a, Color.red(amber), Color.green(amber), Color.blue(amber))
            else Color.argb(a, Color.red(cyan), Color.green(cyan), Color.blue(cyan))
            dot.strokeWidth = (1.2f + 2.6f * depth) * resources.displayMetrics.density * 0.6f
            c.drawPoint(cx + x1 * r, cy + y2 * r, dot)
        }

        // corner tag
        tag.textSize = 11f * resources.displayMetrics.density
        tag.color = cyan
        val label = when (mode) {
            "listening" -> "LISTENING"
            "thinking" -> "THINKING"
            "speaking" -> "SPEAKING"
            "idle" -> if (emo) "ONLINE · $moodLabel" else "ONLINE · SAY \"JARVIS\""
            else -> "OFFLINE"
        }
        c.drawText("◉ $label", 14f * resources.displayMetrics.density, 22f * resources.displayMetrics.density, tag)
        postInvalidateDelayed(33) // ~30 fps is smooth enough and much lighter
    }
}
