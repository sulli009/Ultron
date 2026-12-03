package com.sohail.ultron

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.StaticLayout
import android.text.TextPaint
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/** Makes documents and pictures for the user and saves them in Downloads/Ultron. */
object FileTools {

    // ---------------- documents ----------------

    fun createFile(ctx: Context, a: JSONObject): String {
        var name = a.optString("filename").ifBlank { "jarvis.txt" }.replace(Regex("[^A-Za-z0-9._ -]"), "_")
        val content = a.optString("content")
        if (content.isBlank()) return "Error: there is no content to save."
        if (!name.contains('.')) name += ".txt"
        val ext = name.substringAfterLast('.').lowercase()
        val bytes: ByteArray
        val mime: String
        when (ext) {
            "pdf" -> {
                bytes = makePdf(name.removeSuffix(".pdf") + "\n\n" + content)
                mime = "application/pdf"
            }
            "html", "htm" -> {
                bytes = content.toByteArray(Charsets.UTF_8)
                mime = "text/html"
            }
            "csv" -> {
                bytes = content.toByteArray(Charsets.UTF_8)
                mime = "text/csv"
            }
            "md" -> {
                bytes = content.toByteArray(Charsets.UTF_8)
                mime = "text/markdown"
            }
            "json" -> {
                bytes = content.toByteArray(Charsets.UTF_8)
                mime = "application/json"
            }
            else -> {
                bytes = content.toByteArray(Charsets.UTF_8)
                mime = "text/plain"
            }
        }
        return saveAndOpen(ctx, name, mime, bytes, a.optString("open"))
    }

    private fun makePdf(text: String): ByteArray {
        val doc = PdfDocument()
        val pageW = 595
        val pageH = 842
        val margin = 40
        val width = pageW - 2 * margin
        val usable = pageH - 2 * margin
        val paint = TextPaint().apply {
            color = Color.BLACK
            textSize = 12f
            isAntiAlias = true
        }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setLineSpacing(2f, 1f)
            .build()
        var line = 0
        var pageNo = 1
        while (line < layout.lineCount) {
            val startTop = layout.getLineTop(line)
            var end = line
            while (end < layout.lineCount && layout.getLineBottom(end) - startTop <= usable) end++
            if (end == line) end = line + 1
            val page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNo).create())
            val c = page.canvas
            c.save()
            c.translate(margin.toFloat(), (margin - startTop).toFloat())
            c.clipRect(0f, startTop.toFloat(), width.toFloat(), layout.getLineBottom(end - 1).toFloat())
            layout.draw(c)
            c.restore()
            doc.finishPage(page)
            line = end
            pageNo++
        }
        if (pageNo == 1) {
            doc.finishPage(doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, 1).create()))
        }
        val bos = ByteArrayOutputStream()
        doc.writeTo(bos)
        doc.close()
        return bos.toByteArray()
    }

    // ---------------- pictures ----------------

    /** Draws a simple graphic from a JSON description. */
    fun createImage(ctx: Context, a: JSONObject): String {
        val spec = try {
            JSONObject(a.optString("spec"))
        } catch (e: Exception) {
            return "Error: spec is not valid JSON."
        }
        val w = spec.optInt("w", 1080).coerceIn(100, 3000)
        val h = spec.optInt("h", 1080).coerceIn(100, 3000)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)

        val bg = spec.opt("bg")
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (bg is JSONArray && bg.length() >= 2) {
            p.shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(), parseCol(bg.optString(0)), parseCol(bg.optString(1)), Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            p.shader = null
        } else {
            c.drawColor(if (bg is String) parseCol(bg) else Color.WHITE)
        }

        val ops = spec.optJSONArray("ops") ?: JSONArray()
        for (i in 0 until ops.length()) {
            val o = ops.optJSONObject(i) ?: continue
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = parseCol(o.optString("c", "#000000")) }
            when (o.optString("t")) {
                "rect" -> {
                    val r = RectF(
                        o.optDouble("x").toFloat(), o.optDouble("y").toFloat(),
                        (o.optDouble("x") + o.optDouble("w")).toFloat(), (o.optDouble("y") + o.optDouble("h")).toFloat()
                    )
                    val rad = o.optDouble("r", 0.0).toFloat()
                    c.drawRoundRect(r, rad, rad, paint)
                }
                "circle" -> c.drawCircle(
                    o.optDouble("x").toFloat(), o.optDouble("y").toFloat(), o.optDouble("r").toFloat(), paint
                )
                "line" -> {
                    paint.strokeWidth = o.optDouble("sw", 4.0).toFloat()
                    c.drawLine(
                        o.optDouble("x1").toFloat(), o.optDouble("y1").toFloat(),
                        o.optDouble("x2").toFloat(), o.optDouble("y2").toFloat(), paint
                    )
                }
                "text" -> {
                    val size = o.optDouble("size", 48.0).toFloat()
                    paint.textSize = size
                    paint.typeface = if (o.optBoolean("bold", false)) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    paint.textAlign = when (o.optString("align", "left")) {
                        "center" -> Paint.Align.CENTER
                        "right" -> Paint.Align.RIGHT
                        else -> Paint.Align.LEFT
                    }
                    var y = o.optDouble("y").toFloat()
                    for (ln in o.optString("s").split("\n")) {
                        c.drawText(ln, o.optDouble("x").toFloat(), y, paint)
                        y += size * 1.25f
                    }
                }
            }
        }
        val name = a.optString("filename").ifBlank { "jarvis-image.png" }
            .replace(Regex("[^A-Za-z0-9._ -]"), "_").let { if (it.endsWith(".png")) it else "$it.png" }
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, bos)
        return saveAndOpen(ctx, name, "image/png", bos.toByteArray(), a.optString("open"))
    }

    /** Edits the picture the user last attached. */
    fun editImage(ctx: Context, a: JSONObject): String {
        val file = Attachments.lastImageFile(ctx)
        if (!file.exists()) return "No picture to edit. Ask the user to attach one with the Attach button first."
        val ops = try {
            JSONArray(a.optString("ops"))
        } catch (e: Exception) {
            return "Error: ops is not a valid JSON array."
        }
        var bmp = BitmapFactory.decodeFile(file.path) ?: return "Error: could not open the picture."
        for (i in 0 until ops.length()) {
            val o = ops.optJSONObject(i) ?: continue
            bmp = when (o.optString("op")) {
                "rotate" -> transform(bmp, Matrix().apply { postRotate(o.optDouble("deg", 90.0).toFloat()) })
                "flip_h" -> transform(bmp, Matrix().apply { postScale(-1f, 1f) })
                "flip_v" -> transform(bmp, Matrix().apply { postScale(1f, -1f) })
                "grayscale" -> filtered(bmp, ColorMatrix().apply { setSaturation(0f) })
                "saturation" -> filtered(bmp, ColorMatrix().apply { setSaturation(o.optDouble("v", 1.0).toFloat()) })
                "brightness" -> {
                    val b = o.optDouble("v", 0.0).toFloat().coerceIn(-100f, 100f) * 2.55f
                    filtered(bmp, ColorMatrix(floatArrayOf(1f, 0f, 0f, 0f, b, 0f, 1f, 0f, 0f, b, 0f, 0f, 1f, 0f, b, 0f, 0f, 0f, 1f, 0f)))
                }
                "contrast" -> {
                    val k = o.optDouble("v", 1.0).toFloat().coerceIn(0.2f, 3f)
                    val t = (1f - k) * 128f
                    filtered(bmp, ColorMatrix(floatArrayOf(k, 0f, 0f, 0f, t, 0f, k, 0f, 0f, t, 0f, 0f, k, 0f, t, 0f, 0f, 0f, 1f, 0f)))
                }
                "resize" -> {
                    val max = o.optInt("max", 1080).coerceIn(64, 4000)
                    val s = max.toFloat() / maxOf(bmp.width, bmp.height)
                    Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt().coerceAtLeast(1), (bmp.height * s).toInt().coerceAtLeast(1), true)
                }
                "crop" -> {
                    val l = (o.optDouble("l", 0.0).coerceIn(0.0, 1.0) * bmp.width).toInt()
                    val t = (o.optDouble("t", 0.0).coerceIn(0.0, 1.0) * bmp.height).toInt()
                    val r = (o.optDouble("r", 1.0).coerceIn(0.0, 1.0) * bmp.width).toInt()
                    val b = (o.optDouble("b", 1.0).coerceIn(0.0, 1.0) * bmp.height).toInt()
                    if (r - l > 8 && b - t > 8) Bitmap.createBitmap(bmp, l, t, r - l, b - t) else bmp
                }
                "text" -> {
                    val out = bmp.copy(Bitmap.Config.ARGB_8888, true)
                    val c = Canvas(out)
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = parseCol(o.optString("c", "#FFFFFF"))
                        textSize = (o.optDouble("size", 0.06) * out.height).toFloat()
                        typeface = Typeface.DEFAULT_BOLD
                        textAlign = Paint.Align.CENTER
                        setShadowLayer(6f, 0f, 0f, Color.BLACK)
                    }
                    c.drawText(
                        o.optString("s"),
                        (o.optDouble("x", 0.5) * out.width).toFloat(),
                        (o.optDouble("y", 0.9) * out.height).toFloat(),
                        p
                    )
                    out
                }
                "enhance" -> {
                    // gentle auto-improve: a bit brighter, more contrast and colour, then crisper edges
                    val k = 1.12f
                    val t = (1f - k) * 128f + 6f
                    val cm = ColorMatrix(floatArrayOf(k, 0f, 0f, 0f, t, 0f, k, 0f, 0f, t, 0f, 0f, k, 0f, t, 0f, 0f, 0f, 1f, 0f))
                    cm.postConcat(ColorMatrix().apply { setSaturation(1.22f) })
                    sharpen(filtered(bmp, cm))
                }
                "warm" -> filtered(bmp, ColorMatrix(floatArrayOf(1.08f, 0f, 0f, 0f, 8f, 0f, 1.02f, 0f, 0f, 0f, 0f, 0f, 0.9f, 0f, -6f, 0f, 0f, 0f, 1f, 0f)))
                "cool" -> filtered(bmp, ColorMatrix(floatArrayOf(0.92f, 0f, 0f, 0f, -4f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1.08f, 0f, 8f, 0f, 0f, 0f, 1f, 0f)))
                "vignette" -> {
                    val out = bmp.copy(Bitmap.Config.ARGB_8888, true)
                    val r = maxOf(out.width, out.height) * 0.75f
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = android.graphics.RadialGradient(
                            out.width / 2f, out.height / 2f, r,
                            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(150, 0, 0, 0)),
                            floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP
                        )
                    }
                    Canvas(out).drawRect(0f, 0f, out.width.toFloat(), out.height.toFloat(), p)
                    out
                }
                "square", "story" -> {
                    val ratio = if (o.optString("op") == "square") 1f else 9f / 16f // width / height
                    var cw = bmp.width
                    var ch = (cw / ratio).toInt()
                    if (ch > bmp.height) { ch = bmp.height; cw = (ch * ratio).toInt() }
                    Bitmap.createBitmap(bmp, (bmp.width - cw) / 2, (bmp.height - ch) / 2, cw.coerceAtLeast(1), ch.coerceAtLeast(1))
                }
                "caption" -> caption(bmp, o.optString("s"), o.optString("pos", "bottom"), o.optString("style", "yellow"))
                else -> bmp
            }
        }
        // keep the result as the new "last picture" so edits can be chained
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        val name = a.optString("filename").ifBlank { "jarvis-edited.jpg" }
            .replace(Regex("[^A-Za-z0-9._ -]"), "_").let { if (it.endsWith(".jpg")) it else "$it.jpg" }
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 92, bos)
        return saveAndOpen(ctx, name, "image/jpeg", bos.toByteArray(), a.optString("open"))
    }

    /** Light unsharp mask so edited photos look crisper. */
    private fun sharpen(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        if (w < 3 || h < 3 || w * h > 9_000_000) return src
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val out = px.copyOf()
        val amt = 0.45f
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val i = row + x
                val c = px[i]
                val n = intArrayOf(px[i - 1], px[i + 1], px[i - w], px[i + w])
                fun ch(shift: Int): Int {
                    val v = (c shr shift) and 0xFF
                    var s = 0
                    for (q in n) s += (q shr shift) and 0xFF
                    return (v + amt * (v - s / 4f)).toInt().coerceIn(0, 255)
                }
                out[i] = (c and -0x1000000) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
            }
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    /** A big, bold social-media style caption that wraps onto several lines. */
    private fun caption(src: Bitmap, text: String, pos: String, style: String): Bitmap {
        if (text.isBlank()) return src
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out)
        val size = minOf(out.width, out.height) * 0.075f
        val maxW = (out.width * 0.86f).toInt()
        val fill = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            typeface = Typeface.DEFAULT_BOLD
            color = if (style == "white" || style == "box") Color.WHITE else Color.rgb(255, 225, 26)
        }
        fun lay(p: TextPaint) = StaticLayout.Builder.obtain(text, 0, text.length, p, maxW)
            .setAlignment(android.text.Layout.Alignment.ALIGN_CENTER).setMaxLines(4).build()
        val l = lay(fill)
        val cy = when (pos) { "top" -> out.height * 0.15f; "middle" -> out.height * 0.5f; else -> out.height * 0.85f }
        c.save()
        c.translate((out.width - maxW) / 2f, (cy - l.height / 2f).coerceIn(0f, (out.height - l.height).toFloat().coerceAtLeast(0f)))
        if (style == "box") {
            var minL = Float.MAX_VALUE
            var maxR = 0f
            for (i in 0 until l.lineCount) { minL = minOf(minL, l.getLineLeft(i)); maxR = maxOf(maxR, l.getLineRight(i)) }
            val pad = size * 0.35f
            c.drawRoundRect(RectF(minL - pad, -pad * 0.6f, maxR + pad, l.height + pad * 0.6f), size * 0.3f, size * 0.3f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 0, 0, 0) })
        } else {
            lay(TextPaint(fill).apply {
                this.style = Paint.Style.STROKE
                strokeWidth = size * 0.16f
                strokeJoin = Paint.Join.ROUND
                color = Color.BLACK
            }).draw(c)
        }
        l.draw(c)
        c.restore()
        return out
    }

    private fun transform(b: Bitmap, m: Matrix) = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)

    private fun filtered(b: Bitmap, cm: ColorMatrix): Bitmap {
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        val p = Paint().apply { colorFilter = ColorMatrixColorFilter(cm) }
        Canvas(out).drawBitmap(b, 0f, 0f, p)
        return out
    }

    private fun parseCol(s: String): Int = try {
        Color.parseColor(s)
    } catch (_: Exception) {
        Color.BLACK
    }

    // ---------------- saving ----------------

    /** Used by AiImage too, for AI-generated/edited pictures. */
    fun saveBytesPublic(ctx: Context, name: String, mime: String, bytes: ByteArray, open: String): String =
        saveAndOpen(ctx, name, mime, bytes, open)

    private fun saveAndOpen(ctx: Context, name: String, mime: String, bytes: ByteArray, open: String): String {
        var uri: Uri? = null
        var where = ""
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, "Download/Ultron")
                }
                val created = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return "Error: could not create the file."
                ctx.contentResolver.openOutputStream(created)?.use { it.write(bytes) }
                uri = created
                where = "Downloads/Ultron"
            } else {
                val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: ctx.filesDir
                val f = File(dir, name)
                f.writeBytes(bytes)
                where = f.parent ?: "app storage"
            }
        } catch (e: Exception) {
            return "Error: could not save the file (${e.message})."
        }
        var opened = false
        val finalUri = uri
        Media.addOutput(finalUri, mime, name)
        if (open.trim().lowercase() in listOf("true", "yes", "1") && finalUri != null) {
            try {
                ctx.startActivity(
                    Intent(Intent.ACTION_VIEW).setDataAndType(finalUri, mime)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                )
                opened = true
            } catch (_: Exception) {
            }
        }
        return "Saved \"$name\" in $where." + if (opened) " It is open on the screen now." else ""
    }
}
