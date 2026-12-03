package com.sohail.ultron

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Ultron core (used both in the app and as the floating orb, so they always look the same):
 * a red-hot glowing core inside a ring of sharp brushed-metal blades.
 *  - idle: blades turn slowly, the core breathes
 *  - listening: the blades open outward and the core pulses with your voice
 *  - thinking: blades spin fast, an inner segmented ring counter-rotates, the core flickers
 *  - speaking: the core flares in rhythm and red shock-rings ripple out
 *  - off: cold grey metal, dim core
 * Draws its own "◉ LISTENING" tag in the corner.
 */
class ParticleOrb(ctx: Context) : View(ctx) {
    private val metal = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.MITER }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT }
    private val tag = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        letterSpacing = 0.15f
    }
    private val blade = Path()
    private val start = System.nanoTime()
    private var energy = 0f
    private var open = 0f
    private var spin = 0f
    private var lastT = 0f
    private var moodAt = 0L
    private var emo = false
    private var moodLabel = ""
    private val dens = ctx.resources.displayMetrics.density

    private fun mode(): String =
        if (JarvisService.running || JarvisState.mode == "thinking" || JarvisState.mode == "speaking") JarvisState.mode else "off"

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val t = (System.nanoTime() - start) / 1e9f
        val dt = (t - lastT).coerceIn(0f, 0.1f)
        lastT = t
        val mode = mode()
        val level = JarvisState.level
        val target = when (mode) {
            "thinking" -> 0.85f + 0.15f * sin(t * 23f) * sin(t * 7f) // flicker
            "listening" -> 0.4f + level * 0.6f
            "speaking" -> 0.55f + 0.45f * kotlin.math.abs(sin(t * 7.5f) * sin(t * 2.9f))
            "idle" -> 0.3f + 0.08f * sin(t * 1.7f)
            else -> 0.08f
        }
        energy += (target - energy) * 0.18f
        val openTarget = when (mode) { "listening" -> 0.25f + level * 0.75f; "speaking" -> 0.2f; "thinking" -> 0.1f; else -> 0f }
        open += (openTarget - open) * 0.15f
        val speed = when (mode) { "thinking" -> 4.2f; "listening" -> 0.9f; "speaking" -> 0.6f; "idle" -> 0.25f; else -> 0.05f }
        spin += speed * dt

        if (System.currentTimeMillis() - moodAt > 3000) {
            moodAt = System.currentTimeMillis()
            emo = JarvisMood.enabled(context)
            if (emo) moodLabel = JarvisMood.label(context)
        }

        val off = mode == "off"
        val hot = if (off) Color.rgb(120, 60, 66) else Color.rgb(255, 40, 64)
        val deep = if (off) Color.rgb(50, 30, 34) else Color.rgb(150, 0, 20)

        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2
        val cy = h / 2 + 6 * dens
        val r = min(w, h) * 0.38f

        // red heat behind everything
        val gr = r * (1.15f + energy * 0.25f)
        glow.shader = RadialGradient(
            cx, cy, gr,
            intArrayOf(Color.argb((70 + 150 * energy).toInt().coerceIn(0, 255), Color.red(hot), Color.green(hot), Color.blue(hot)),
                Color.argb((30 + 50 * energy).toInt(), Color.red(deep), Color.green(deep), Color.blue(deep)), Color.TRANSPARENT),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, gr, glow)

        // speaking: red shock-rings ripple outward
        if (mode == "speaking") {
            ring.strokeWidth = 2f * dens
            for (k in 0 until 3) {
                val p = ((t * 0.9f + k / 3f) % 1f)
                ring.color = Color.argb(((1 - p) * 170 * energy).toInt().coerceIn(0, 255), 255, 60, 80)
                c.drawCircle(cx, cy, r * (0.55f + p * 0.65f), ring)
            }
        }

        // brushed-metal blades: 10 sharp, slanted shards around the core
        val bright = if (off) 150 else 235
        metal.shader = SweepGradient(cx, cy,
            intArrayOf(Color.rgb(bright, bright, bright + 8), Color.rgb(95, 100, 110), Color.rgb(200, 205, 212),
                Color.rgb(60, 64, 72), Color.rgb(bright, bright, bright + 8)),
            floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f))
        edge.strokeWidth = 1.2f * dens
        edge.color = if (off) Color.rgb(90, 70, 74) else Color.argb((120 + 120 * energy).toInt().coerceIn(0, 255), 255, 45, 70)
        val nBlades = 10
        val rin = r * (0.52f + open * 0.12f)
        val rout = r * (0.86f + open * 0.14f)
        for (i in 0 until nBlades) {
            val a0 = spin + i * (2 * PI.toFloat() / nBlades)
            val span = (2 * PI.toFloat() / nBlades) * 0.62f
            // a slanted shard: wide at the inner edge, a sharp point leaning forward at the outer edge
            blade.reset()
            blade.moveTo(cx + cos(a0) * rin, cy + sin(a0) * rin)
            blade.lineTo(cx + cos(a0 + span) * rin, cy + sin(a0 + span) * rin)
            blade.lineTo(cx + cos(a0 + span * 1.35f) * rout, cy + sin(a0 + span * 1.35f) * rout)
            blade.lineTo(cx + cos(a0 + span * 0.55f) * (rout * 0.9f), cy + sin(a0 + span * 0.55f) * (rout * 0.9f))
            blade.close()
            c.drawPath(blade, metal)
            c.drawPath(blade, edge)
        }

        // thin steel ring holding the blades
        ring.strokeWidth = 2.2f * dens
        ring.color = if (off) Color.rgb(90, 92, 98) else Color.rgb(180, 186, 196)
        c.drawCircle(cx, cy, rin - 3 * dens, ring)

        // thinking: inner segmented ring counter-rotating
        if (mode == "thinking" || mode == "listening") {
            ring.strokeWidth = 3f * dens
            ring.color = Color.argb((140 + 100 * energy).toInt().coerceIn(0, 255), 255, 70, 90)
            val ri = rin * 0.78f
            val oval = android.graphics.RectF(cx - ri, cy - ri, cx + ri, cy + ri)
            val segs = 6
            val base = Math.toDegrees((-spin * 1.6f).toDouble()).toFloat()
            for (s in 0 until segs) c.drawArc(oval, base + s * (360f / segs), 360f / segs * 0.6f, false, ring)
        }

        // the red-hot core
        val cr = rin * (0.5f + energy * 0.22f)
        glow.shader = RadialGradient(
            cx, cy, cr,
            intArrayOf(Color.argb(255, 255, 245, 245), Color.argb(255, Color.red(hot), Color.green(hot) + 30, Color.blue(hot) + 30),
                Color.argb(255, Color.red(deep), Color.green(deep), Color.blue(deep)), Color.argb(0, Color.red(deep), 0, 0)),
            floatArrayOf(0f, 0.3f, 0.8f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, cr, glow)

        // corner tag
        tag.textSize = 11f * dens
        tag.color = if (off) Color.rgb(140, 120, 124) else Color.rgb(255, 90, 105)
        val label = when (mode) {
            "listening" -> "LISTENING"
            "thinking" -> "THINKING"
            "speaking" -> "SPEAKING"
            "idle" -> if (emo) "ONLINE · $moodLabel" else "ONLINE · SAY \"ULTRON\""
            else -> "OFFLINE"
        }
        c.drawText("◉ $label", 14f * dens, 22f * dens, tag)
        postInvalidateDelayed(33) // ~30 fps is smooth enough and much lighter
    }
}
