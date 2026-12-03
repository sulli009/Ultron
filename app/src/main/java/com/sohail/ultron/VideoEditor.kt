package com.sohail.ultron

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.Crop
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.RgbFilter
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Edits the user's attached video on the phone itself (Android's own video engine, Media3 Transformer):
 * trim, reel/square crop, zoom, speed, mute, colour looks, a hook title and timed burned-in captions.
 *
 * Gemini (free key) watches + hears the video and turns the user's plain request
 * ("isme captions daal do, engaging bana do") into an edit plan with timed captions.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
object VideoEditor {

    private class Cap(val s: Long, val e: Long, val t: String) // microseconds in the original video

    private fun sp(c: Context) = c.getSharedPreferences("jarvis_video", Context.MODE_PRIVATE)

    fun run(ctx: Context, a: JSONObject): String {
        val src = Attachments.lastVideoFile(ctx)
        if (!src.exists()) return "No video to edit. Ask the user to attach a video with the + button (or share it to Jarvis) first."
        val request = a.optString("request").trim()
        val given = parseJson(a.optString("plan"))
        val key = Prefs.geminiKey(ctx).ifBlank { if (BuildConfig.FREE) Prefs.claudeKey(ctx) else "" }

        val info = info(src) ?: return "Error: could not read the video."
        val plan: JSONObject = if (given != null && !given.optBoolean("auto_captions") && request.isBlank()) {
            given
        } else {
            if (key.isBlank()) {
                if (given != null) given
                else return "Smart video editing (captions, best part, title) needs the free Gemini key in Jarvis settings."
            } else try {
                planWithGemini(ctx, src, info, key, request, given)
            } catch (e: Exception) {
                if (given != null) given else return "Gemini could not watch the video: ${FreeBrain.friendly(e.message ?: "")}"
            }
        }

        val outName = a.optString("filename").ifBlank { "jarvis-video-${System.currentTimeMillis() / 1000}.mp4" }
            .replace(Regex("[^A-Za-z0-9._ -]"), "_").let { if (it.lowercase().endsWith(".mp4")) it else "$it.mp4" }
        val out = File(ctx.cacheDir, "edited_out.mp4").apply { delete() }

        val err = export(ctx, src, info, plan, out, simple = false)
        if (err != null) {
            // Some phones' video chips refuse a speed change or colour effect: try again with only the basics.
            out.delete()
            val err2 = export(ctx, src, info, plan, out, simple = true)
            if (err2 != null) return "Error: the phone could not export the video ($err)."
        }
        if (!out.exists() || out.length() < 1000) return "Error: the edited video came out empty."

        sp(ctx).edit().putString("last_plan", plan.toString()).apply()
        val saved = save(ctx, out, outName) ?: return "Error: could not save the edited video."
        Media.addOutput(saved, "video/mp4", outName)
        if (a.optString("open").trim().lowercase() in listOf("true", "yes", "1")) Media.open(ctx, saved.toString(), "video/mp4")

        val changes = ArrayList<String>()
        if (plan.has("start") || plan.has("end")) changes.add("kept ${fmt(plan.optDouble("start", 0.0))}-${fmt(plan.optDouble("end", info.durS))}s")
        plan.optString("aspect").takeIf { it.isNotBlank() && it != "original" }?.let { changes.add(it) }
        (plan.optJSONArray("captions")?.length() ?: 0).takeIf { it > 0 }?.let { changes.add("$it captions") }
        plan.optString("title").takeIf { it.isNotBlank() }?.let { changes.add("title \"$it\"") }
        plan.optString("filter").takeIf { it.isNotBlank() && it != "none" }?.let { changes.add("$it look") }
        plan.optDouble("speed", 1.0).takeIf { Math.abs(it - 1.0) > 0.01 }?.let { changes.add("${fmt(it)}x speed") }
        if (plan.optBoolean("mute")) changes.add("muted")
        return "Video edited and saved as \"$outName\" in Movies/Jarvis; it is shown in the chat (tap to play, long-press to share). " +
            "Changes: ${changes.joinToString(", ").ifBlank { "none" }}. " +
            plan.optString("summary").let { if (it.isNotBlank()) "Editor note: $it" else "" }
    }

    // ------------------------------------------------------------------ planning

    private class Info(val durS: Double, val w: Int, val h: Int) // display size (rotation applied)

    private fun info(f: File): Info? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(f.path)
            val dur = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (w <= 0 || h <= 0) null else if (rot == 90 || rot == 270) Info(dur, h, w) else Info(dur, w, h)
        } catch (_: Exception) {
            null
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }

    private fun planWithGemini(ctx: Context, src: File, info: Info, key: String, request: String, given: JSONObject?): JSONObject {
        val prev = sp(ctx).getString("last_plan", "") ?: ""
        val prompt = buildString {
            append("You are a professional short-video editor. Watch AND listen to this video ")
            append("(${fmt(info.durS)} seconds, ${info.w}x${info.h}).\n")
            append("The user's request (Urdu, Roman Urdu or English): \"")
            append(request.ifBlank { "Make it an engaging reel with captions." }).append("\"\n")
            if (given != null) append("Settings the user fixed (keep them): $given\n")
            if (prev.isNotBlank()) append(
                "Previous edit plan for this same video. If the request is a change to that edit " +
                    "(e.g. 'captions bari kar do', 'title change karo'), start from it and change only what was asked; " +
                    "if it is a new, unrelated request, ignore it: $prev\n"
            )
            append(
                """
Return ONE JSON object (no other text) with these keys, leaving out what isn't needed:
"start","end": seconds of the ORIGINAL video to keep (leave out to keep everything). For engaging/reel/short requests keep the strongest part, ideally 15-60 s, starting right on the hook; drop dead air at the start and end.
"aspect": "9:16" for reels/shorts/status/TikTok/engaging videos, else "1:1", "4:5", "16:9" or "original".
"speed": 1.0 normally (0.5-2.0).
"mute": true only if the user asks to remove the sound.
"filter": "none", "vivid", "warm", "cool", "bw", "bright" or "cinematic".
"zoom": 1.0-1.5 (a slight 1.08 punch-in suits talking-head reels).
"rotate": 0, 90, 180 or 270, only if the video is sideways or the user asks.
"title": a short punchy hook (max 6 words) shown at the start, in the user's language, or "".
"title_secs": how many seconds the title shows (default 3; 0 = the whole video).
"captions": array of {"s": start_second, "e": end_second, "t": "text"} using ORIGINAL video seconds, covering ALL the speech when captions are wanted (always for engaging/reel/caption requests unless the user says no). 2-6 words each, exactly in sync with the speech, no overlaps. Write Urdu/Hindi speech in Roman Urdu unless the user asks for Urdu script; keep English as English. If there is no speech and the user wants captions, write short catchy lines that fit what is happening.
"caption_style": "yellow" (bold yellow with outline, best for reels), "white" or "box".
"caption_pos": "bottom", "middle" or "top".
"summary": one short sentence in Roman Urdu saying what you changed.
Follow the user's exact instructions whenever they give any (captions text, times, colours, length).
""".trimIndent()
            )
        }
        val text = FreeBrain.videoJson(src, key, prompt)
        return parseJson(text) ?: throw java.io.IOException("API 503: Gemini returned an unreadable edit plan")
    }

    private fun parseJson(s: String): JSONObject? {
        val t = s.trim()
        if (t.isBlank()) return null
        val a = t.indexOf('{')
        val b = t.lastIndexOf('}')
        if (a < 0 || b <= a) return null
        return try { JSONObject(t.substring(a, b + 1)) } catch (_: Exception) { null }
    }

    // ------------------------------------------------------------------ export

    private fun targetSize(aspect: String, w: Int, h: Int): Pair<Int, Int> = when (aspect.replace(" ", "")) {
        "9:16" -> 720 to 1280
        "1:1" -> 960 to 960
        "4:5" -> 864 to 1080
        "16:9" -> 1280 to 720
        else -> {
            val s = minOf(1.0, 1280.0 / maxOf(w, h))
            ((w * s).toInt() / 2 * 2).coerceAtLeast(2) to ((h * s).toInt() / 2 * 2).coerceAtLeast(2)
        }
    }

    private fun export(ctx: Context, src: File, info: Info, plan: JSONObject, out: File, simple: Boolean): String? {
        val startMs = (plan.optDouble("start", 0.0).coerceIn(0.0, info.durS) * 1000).toLong()
        var endMs = (plan.optDouble("end", 0.0) * 1000).toLong()
        if (endMs <= startMs + 300 || endMs > (info.durS * 1000).toLong()) endMs = 0L
        val rotate = ((plan.optInt("rotate", 0) % 360 + 360) % 360).let { if (it in listOf(90, 180, 270)) it else 0 }
        val (bw, bh) = if (rotate == 90 || rotate == 270) info.h to info.w else info.w to info.h
        val (outW, outH) = targetSize(plan.optString("aspect", "original"), bw, bh)
        val speed = plan.optDouble("speed", 1.0).toFloat().coerceIn(0.5f, 2.0f).let { if (Math.abs(it - 1f) < 0.01f) 1f else it }
        val mute = plan.optBoolean("mute", false)

        val video = ArrayList<Effect>()
        val zoom = plan.optDouble("zoom", 1.0).toFloat().coerceIn(1f, 2f)
        if (zoom > 1.01f) video.add(Crop(-1f / zoom, 1f / zoom, -1f / zoom, 1f / zoom))
        if (rotate != 0) video.add(ScaleAndRotateTransformation.Builder().setRotationDegrees(rotate.toFloat()).build())
        video.add(Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP))
        if (!simple) when (plan.optString("filter").lowercase(Locale.US)) {
            "vivid" -> { video.add(HslAdjustment.Builder().adjustSaturation(25f).build()); video.add(Contrast(0.12f)) }
            "warm" -> video.add(RgbAdjustment.Builder().setRedScale(1.08f).setGreenScale(1.02f).setBlueScale(0.9f).build())
            "cool" -> video.add(RgbAdjustment.Builder().setRedScale(0.92f).setBlueScale(1.08f).build())
            "bw", "black and white", "grayscale" -> { video.add(RgbFilter.createGrayscaleFilter()); video.add(Contrast(0.1f)) }
            "bright" -> { video.add(Brightness(0.08f)); video.add(Contrast(0.05f)) }
            "cinematic" -> {
                video.add(Contrast(0.18f))
                video.add(HslAdjustment.Builder().adjustSaturation(-10f).build())
                video.add(RgbAdjustment.Builder().setRedScale(1.03f).setBlueScale(0.97f).build())
            }
        }
        val caps = ArrayList<Cap>()
        plan.optJSONArray("captions")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val t = c.optString("t").ifBlank { c.optString("text") }.trim()
                val s = c.optDouble("s", c.optDouble("start", -1.0))
                val e = c.optDouble("e", c.optDouble("end", -1.0))
                if (t.isNotBlank() && s >= 0 && e > s) caps.add(Cap((s * 1e6).toLong(), (e * 1e6).toLong(), t))
            }
        }
        caps.sortBy { it.s }
        val title = plan.optString("title").trim()
        val titleSecs = plan.optDouble("title_secs", 3.0)
        if (caps.isNotEmpty() || title.isNotBlank()) {
            val overlay: TextureOverlay = CaptionOverlay(
                outW, outH, caps, title, if (titleSecs <= 0) 0L else (titleSecs * 1e6).toLong(),
                plan.optString("caption_style", "yellow"), plan.optString("caption_pos", "bottom"), startMs * 1000L
            )
            video.add(OverlayEffect(ImmutableList.of(overlay)))
        }
        val audio = ArrayList<AudioProcessor>()
        if (!simple && speed != 1f) {
            video.add(SpeedChangeEffect(speed))
            if (!mute) audio.add(SonicAudioProcessor().apply { setSpeed(speed) })
        }

        val clip = MediaItem.ClippingConfiguration.Builder().apply {
            if (startMs > 0) setStartPositionMs(startMs)
            if (endMs > 0) setEndPositionMs(endMs)
        }.build()
        val item = MediaItem.Builder().setUri(Uri.fromFile(src)).setClippingConfiguration(clip).build()
        val edited = EditedMediaItem.Builder(item)
            .setRemoveAudio(mute)
            .setEffects(Effects(audio, video))
            .build()

        val latch = CountDownLatch(1)
        var error: String? = null
        var transformer: Transformer? = null
        val main = Handler(Looper.getMainLooper())
        main.post {
            try {
                transformer = Transformer.Builder(ctx)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            latch.countDown()
                        }

                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            error = exportException.message ?: "export error"
                            latch.countDown()
                        }
                    })
                    .build()
                transformer!!.start(edited, out.path)
            } catch (e: Exception) {
                error = e.message ?: e.toString()
                latch.countDown()
            }
        }
        if (!latch.await(15, TimeUnit.MINUTES)) {
            main.post { try { transformer?.cancel() } catch (_: Exception) {} }
            return "took too long"
        }
        return error
    }

    private fun save(ctx: Context, f: File, name: String): Uri? = try {
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Jarvis")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v)
            if (uri != null) {
                ctx.contentResolver.openOutputStream(uri)?.use { o -> f.inputStream().use { it.copyTo(o) } }
                ctx.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            }
            uri
        } else {
            val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: ctx.filesDir
            val dest = File(dir, name)
            f.copyTo(dest, true)
            Uri.fromFile(dest)
        }
    } catch (_: Exception) {
        null
    }

    private fun fmt(d: Double) = if (d == Math.floor(d)) d.toInt().toString() else String.format(Locale.US, "%.1f", d)

    // ------------------------------------------------------------------ captions drawn on the video

    private class CaptionOverlay(
        private val w: Int,
        private val h: Int,
        private val caps: List<Cap>,
        private val title: String,
        private val titleUs: Long,
        private val capStyle: String,
        private val pos: String,
        private val clipStartUs: Long
    ) : BitmapOverlay() {
        private var offset: Long? = null
        private var lastKey = Int.MIN_VALUE
        private var current: Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        private val base = minOf(w, h).toFloat()

        override fun getBitmap(presentationTimeUs: Long): Bitmap {
            // Frames may be timed from the clip start or from the original video: work out which, once.
            val off = offset ?: (if (clipStartUs > 0 && presentationTimeUs + 500_000L < clipStartUs) clipStartUs else 0L)
                .also { offset = it }
            val t = presentationTimeUs + off
            val ci = caps.indexOfFirst { t >= it.s && t < it.e }
            val showTitle = title.isNotBlank() && (titleUs <= 0L || t - clipStartUs < titleUs)
            val key = ci * 2 + (if (showTitle) 1 else 0)
            if (key != lastKey) {
                lastKey = key
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                if (showTitle) drawTitle(c)
                if (ci >= 0) drawCaption(c, caps[ci].t, if (showTitle && pos == "top") "bottom" else pos)
                current = b // a new bitmap object tells Media3 to upload it again
            }
            return current
        }

        private fun layout(text: String, p: TextPaint, maxW: Int): StaticLayout =
            StaticLayout.Builder.obtain(text, 0, text.length, p, maxW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, 1.05f)
                .setMaxLines(3)
                .build()

        private fun drawCaption(c: Canvas, text: String, where: String) {
            val size = base * 0.072f
            val maxW = (w * 0.86f).toInt()
            val fill = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = size
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                color = if (capStyle == "white" || capStyle == "box") Color.WHITE else Color.rgb(255, 225, 26)
            }
            val l = layout(text, fill, maxW)
            val cy = when (where) {
                "top" -> h * 0.22f
                "middle" -> h * 0.55f
                else -> h * 0.76f
            }
            val x = (w - maxW) / 2f
            val y = cy - l.height / 2f
            c.save()
            c.translate(x, y)
            if (capStyle == "box") {
                var minL = Float.MAX_VALUE
                var maxR = 0f
                for (i in 0 until l.lineCount) { minL = minOf(minL, l.getLineLeft(i)); maxR = maxOf(maxR, l.getLineRight(i)) }
                val pad = size * 0.35f
                c.drawRoundRect(
                    RectF(minL - pad, -pad * 0.6f, maxR + pad, l.height + pad * 0.6f), size * 0.3f, size * 0.3f,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 0, 0, 0) }
                )
            } else {
                val stroke = TextPaint(fill).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = size * 0.16f
                    strokeJoin = Paint.Join.ROUND
                    color = Color.BLACK
                }
                layout(text, stroke, maxW).draw(c)
            }
            l.draw(c)
            c.restore()
        }

        private fun drawTitle(c: Canvas) {
            val size = base * 0.08f
            val maxW = (w * 0.84f).toInt()
            val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = size
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                color = Color.WHITE
            }
            val l = layout(title, p, maxW)
            var minL = Float.MAX_VALUE
            var maxR = 0f
            for (i in 0 until l.lineCount) { minL = minOf(minL, l.getLineLeft(i)); maxR = maxOf(maxR, l.getLineRight(i)) }
            val x = (w - maxW) / 2f
            val y = h * 0.1f
            c.save()
            c.translate(x, y)
            val pad = size * 0.4f
            c.drawRoundRect(
                RectF(minL - pad, -pad * 0.7f, maxR + pad, l.height + pad * 0.7f), size * 0.35f, size * 0.35f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(229, 57, 53) }
            )
            l.draw(c)
            c.restore()
        }
    }
}
