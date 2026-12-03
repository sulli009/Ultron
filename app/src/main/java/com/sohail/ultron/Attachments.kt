package com.sohail.ultron

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Turns a picked photo, video, PDF or text file into a content block the brain can read. */
object Attachments {

    /** [thumb] is a small preview picture for the chat bubble (photos and videos). */
    class Result(val name: String, val block: JSONObject, val mime: String = "", val thumb: String? = null)

    /** The last picture the user attached (or edited), for the edit_image tool. */
    fun lastImageFile(ctx: Context) = java.io.File(ctx.cacheDir, "last_image.jpg")

    /** The last video the user attached (or Jarvis edited), for the edit_video tool. */
    fun lastVideoFile(ctx: Context) = java.io.File(ctx.cacheDir, "last_video.mp4")

    /** Which of the two the user attached most recently ("image" or "video"). */
    fun lastKind(ctx: Context): String =
        ctx.getSharedPreferences("jarvis_attach", Context.MODE_PRIVATE).getString("kind", "") ?: ""

    fun setLastKind(ctx: Context, kind: String) {
        ctx.getSharedPreferences("jarvis_attach", Context.MODE_PRIVATE).edit().putString("kind", kind).apply()
    }

    fun load(ctx: Context, uri: Uri): Result? {
        val cr = ctx.contentResolver
        val mime = cr.getType(uri) ?: ""
        val name = displayName(ctx, uri)
        val lower = name.lowercase()
        return try {
            when {
                mime.startsWith("image/") -> image(ctx, uri)?.let {
                    setLastKind(ctx, "image")
                    Result(name, it, "image/jpeg", Media.thumbFromFile(ctx, lastImageFile(ctx), "image/jpeg"))
                }
                mime.startsWith("video/") || listOf(".mp4", ".3gp", ".mkv", ".webm", ".mov").any { lower.endsWith(it) } ->
                    video(ctx, uri, name)?.let {
                        setLastKind(ctx, "video")
                        Result(name, it, "video/mp4", Media.thumbFromFile(ctx, lastVideoFile(ctx), "video/mp4"))
                    }
                mime == "application/pdf" || lower.endsWith(".pdf") -> pdf(ctx, uri)?.let { Result(name, it) }
                mime.startsWith("text/") || listOf(".txt", ".csv", ".md", ".json", ".log").any { lower.endsWith(it) } ->
                    text(ctx, uri, name)?.let { Result(name, it) }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun displayName(ctx: Context, uri: Uri): String {
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) return it.getString(0) ?: "file"
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment ?: "file"
    }

    private fun image(ctx: Context, uri: Uri): JSONObject? {
        val cr = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return null
        var sample = 1
        while (longest / sample > 2560) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        var bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null

        val orientation = try {
            cr.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (degrees != 0f) {
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(degrees) }, true)
        }
        // keep a larger copy so the edit_image tool can work on it
        try {
            lastImageFile(ctx).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        } catch (_: Exception) {
        }
        val scale = minOf(1f, 1280f / maxOf(bmp.width, bmp.height))
        if (scale < 1f) {
            bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
        }
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 80, bos)
        return JSONObject().put("type", "image").put(
            "source",
            JSONObject().put("type", "base64").put("media_type", "image/jpeg")
                .put("data", Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP))
        )
    }

    /**
     * Copies the video to Jarvis's own storage (so it can be edited, even by voice later) and describes it.
     * Block shape: {"type":"video","path":...,"media_type":"video/mp4","duration_ms":..,"frames":[image blocks]}.
     * Jarvis Free sends the real video to Gemini (which also hears the audio); the paid brain gets the frames.
     */
    private fun video(ctx: Context, uri: Uri, name: String): JSONObject? {
        val dest = lastVideoFile(ctx)
        val tmp = java.io.File(ctx.cacheDir, "incoming_video.tmp")
        val ok = ctx.contentResolver.openInputStream(uri)?.use { input ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(256 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > 500L * 1024 * 1024) return@use false // over 500 MB: too big for the phone editor
                    out.write(buf, 0, n)
                }
                true
            }
        } ?: false
        if (!ok) { tmp.delete(); return null }
        dest.delete()
        if (!tmp.renameTo(dest)) { tmp.copyTo(dest, true); tmp.delete() }
        return describeVideo(ctx, dest, name)
    }

    /** The content block for a video file already in Jarvis's storage. */
    fun describeVideo(ctx: Context, f: java.io.File, name: String): JSONObject? {
        val r = android.media.MediaMetadataRetriever()
        try {
            r.setDataSource(f.path)
            val dur = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: "?"
            val h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: "?"
            val rot = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: "0"
            val frames = JSONArray()
            for (k in 0 until 4) {
                val t = if (dur > 0) dur * 1000L * (2 * k + 1) / 8 else 0L
                val bmp = r.getFrameAtTime(t, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
                val s = minOf(1f, 640f / maxOf(bmp.width, bmp.height))
                val small = Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt().coerceAtLeast(1), (bmp.height * s).toInt().coerceAtLeast(1), true)
                val bos = ByteArrayOutputStream()
                small.compress(Bitmap.CompressFormat.JPEG, 70, bos)
                frames.put(
                    JSONObject().put("type", "image").put(
                        "source", JSONObject().put("type", "base64").put("media_type", "image/jpeg")
                            .put("data", Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP))
                    )
                )
            }
            val (dw, dh) = if (rot == "90" || rot == "270") h to w else w to h
            return JSONObject().put("type", "video").put("path", f.path).put("media_type", "video/mp4")
                .put("name", name).put("duration_ms", dur).put("frames", frames)
                .put("note", "[Attached video \"$name\": ${dur / 1000.0}s long, ${dw}x$dh. " +
                    "It is saved on the phone, so edit_video can edit it.]")
        } catch (_: Exception) {
            return null
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }

    private fun pdf(ctx: Context, uri: Uri): JSONObject? {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        if (bytes.size > 8 * 1024 * 1024) return null
        return JSONObject().put("type", "document").put(
            "source",
            JSONObject().put("type", "base64").put("media_type", "application/pdf")
                .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
        )
    }

    private fun text(ctx: Context, uri: Uri, name: String): JSONObject? {
        val s = ctx.contentResolver.openInputStream(uri)?.use {
            it.readBytes().toString(Charsets.UTF_8)
        } ?: return null
        return JSONObject().put("type", "text").put("text", "[Attached file: $name]\n" + s.take(30000))
    }
}
