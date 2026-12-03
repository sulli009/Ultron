package com.sohail.ultron

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.File

/**
 * Pictures and videos in the chat:
 *  - files Jarvis makes (edited photo, edited video, images...) are collected here while a request runs,
 *    so the chat can show them as real previews you can tap to open or long-press to share;
 *  - small thumbnails are kept privately so old chat bubbles still show the picture.
 */
object Media {

    class Out(val uri: String, val mime: String, val name: String)

    private val outputs = ArrayList<Out>()

    /** Called by every tool that saves a file (FileTools, VideoEditor). */
    @Synchronized
    fun addOutput(uri: Uri?, mime: String, name: String) {
        if (uri == null) return
        outputs.add(Out(uri.toString(), mime, name))
        last = Out(uri.toString(), mime, name)
    }

    /** The newest file Jarvis made (kept across requests), so "isko Ali ko bhej do" can send it later. */
    @Volatile
    var last: Out? = null

    /** Clears the list before a request starts. */
    @Synchronized
    fun begin() = outputs.clear()

    /** Files made since [begin]. */
    @Synchronized
    fun take(): List<Out> = ArrayList(outputs).also { outputs.clear() }

    /** Puts a file Jarvis made (edited photo / video ...) into the chat as a preview bubble. */
    fun logToChat(ctx: Context, m: Out) {
        val visual = m.mime.startsWith("image/") || m.mime.startsWith("video/")
        val th = if (visual) thumb(ctx, Uri.parse(m.uri), m.mime) else null
        val label = (if (m.mime.startsWith("video/")) "🎬 " else if (m.mime.startsWith("image/")) "🖼 " else "📄 ") + m.name
        ChatLog.addMedia(ctx, "jarvis", label, m.uri, m.mime, th)
    }

    private fun thumbDir(ctx: Context) = File(ctx.filesDir, "chat_thumbs").apply { mkdirs() }

    /** Makes a small JPEG thumbnail of a picture or video and returns its path (or null). */
    fun thumb(ctx: Context, uri: Uri, mime: String): String? = try {
        val bmp: Bitmap? = if (mime.startsWith("video/")) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(ctx, uri)
                r.getFrameAtTime(500_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: r.frameAtTime
            } finally {
                try { r.release() } catch (_: Exception) {}
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var s = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / s > 900) s *= 2
            ctx.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s })
            }
        }
        bmp?.let { saveThumb(ctx, it) }
    } catch (_: Exception) {
        null
    }

    fun thumbFromFile(ctx: Context, f: File, mime: String): String? = thumb(ctx, Uri.fromFile(f), mime)

    private fun saveThumb(ctx: Context, src: Bitmap): String {
        val s = minOf(1f, 640f / maxOf(src.width, src.height))
        val b = if (s < 1f) Bitmap.createScaledBitmap(src, (src.width * s).toInt().coerceAtLeast(1), (src.height * s).toInt().coerceAtLeast(1), true) else src
        // keep the folder small: only the newest 120 thumbnails
        thumbDir(ctx).listFiles()?.sortedBy { it.lastModified() }?.dropLast(120)?.forEach { it.delete() }
        val f = File(thumbDir(ctx), "t_${System.currentTimeMillis()}_${(Math.random() * 10000).toInt()}.jpg")
        f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 82, it) }
        return f.path
    }

    fun open(ctx: Context, uri: String, mime: String): Boolean = try {
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), mime)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
        true
    } catch (_: Exception) {
        false
    }

    fun share(ctx: Context, uri: String, mime: String): Boolean = try {
        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(send, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: Exception) {
        false
    }
}
