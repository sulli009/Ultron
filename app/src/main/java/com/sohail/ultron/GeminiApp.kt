package com.sohail.ultron

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import java.io.ByteArrayOutputStream

/**
 * "Gemini se anime image bana ke Dad ko WhatsApp kar do" in one command, like in the reel:
 * Jarvis opens the real Gemini app, types the prompt, waits for the picture, saves it, copies it into
 * Downloads/Jarvis (so it shows in the chat) and, if asked, sends it on WhatsApp. Totally free: it uses
 * the user's own Gemini app, no API key. A checklist floats on top while it works (TaskPanel).
 *
 * Needs Jarvis screen control (accessibility) on. Returns null when this route can't even start
 * (no Gemini app / no screen control) so the caller can use the free background service instead.
 */
object GeminiApp {
    const val PKG = "com.google.android.apps.bard"

    class Made(val uri: Uri, val mime: String, val report: String)

    fun installed(ctx: Context): Boolean = ctx.packageManager.getLaunchIntentForPackage(PKG) != null

    fun usable(ctx: Context): Boolean = installed(ctx) && JarvisAccessibilityService.instance != null

    private val sendLabel = Regex("(?i)^(send|send message|submit|send prompt|bhejein|bhejen)$")
    private val saveLabel = Regex("(?i)^(save|download|save image|download image|download full[- ]size image|save to gallery)$")
    private val busyText = Regex("(?i)(creating your image|generating|creating image|making your image|loading)")
    private val imageWords = Regex("(?i)(image|picture|photo|generated|تصویر)")

    /**
     * Runs the whole job. [steps] lets the caller add its own last step (e.g. WhatsApp) to the checklist;
     * this function ticks 0..4 and leaves the rest to the caller. Returns null if it could not start.
     */
    fun makeImage(ctx: Context, prompt: String, filename: String, extraSteps: List<String>): Result<Made>? {
        if (!installed(ctx)) return null
        val svc = JarvisAccessibilityService.instance ?: return null
        val steps = listOf("Understand the request", "Open Gemini", "Enter the prompt", "Create the image", "Save the image") + extraSteps
        TaskPanel.start(ctx, "Gemini image", steps)
        TaskPanel.done(0)

        fun fail(step: Int, why: String): Result<Made> {
            TaskPanel.fail(step, why)
            return Result.failure(Exception(why))
        }

        if (Unlocker.isLocked(ctx) && !Unlocker.ensureUnlocked(ctx, "making a Gemini picture")) {
            return fail(1, "Phone is locked")
        }

        // 1. open Gemini (a fresh chat if the button is there)
        val launch = ctx.packageManager.getLaunchIntentForPackage(PKG) ?: return null
        try {
            ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        } catch (e: Exception) {
            return fail(1, "Gemini did not open")
        }
        if (!waitFor(12_000) { inGemini(svc) }) return fail(1, "Gemini did not open")
        Thread.sleep(1200)
        clickFirst(svc) { label(it).contains("new chat", ignoreCase = true) }?.let { Thread.sleep(1200) }
        TaskPanel.done(1)

        // 2. type the prompt and send it
        var field: AccessibilityNodeInfo? = null
        waitFor(8_000) {
            field = all(svc).firstOrNull { it.isEditable && it.isVisibleToUser }
            if (field == null) clickFirst(svc) { label(it).contains("ask gemini", ignoreCase = true) }
            field != null
        }
        val input = field ?: return fail(2, "Couldn't find Gemini's text box")
        input.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Create an image: $prompt")
        if (!input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return fail(2, "Couldn't type in Gemini")
        Thread.sleep(800)
        if (!pressSend(svc, input)) return fail(2, "Couldn't press Gemini's send button")
        TaskPanel.done(2)

        // 3. wait for the picture (up to 2.5 minutes)
        val started = System.currentTimeMillis()
        var spot: Rect? = null
        var seenTwice = false
        waitFor(150_000, 2000) {
            TaskPanel.note("Waiting for Gemini… ${(System.currentTimeMillis() - started) / 1000} s")
            if (!inGemini(svc)) return@waitFor false
            val nodes = all(svc)
            val busy = nodes.any { busyText.containsMatchIn(it.text?.toString() ?: "") }
            val r = if (busy) null else findImage(svc, nodes)
            seenTwice = r != null && r == spot
            spot = r
            seenTwice
        }
        val imageRect = spot
        if (!seenTwice || imageRect == null) {
            return fail(3, if (System.currentTimeMillis() - started > 140_000) "Gemini took too long" else "No picture came back")
        }
        TaskPanel.note("")
        TaskPanel.done(3)

        // 4. save it: open the picture, press Save, pick it up from the gallery;
        //    if that doesn't work, cut it out of a screenshot.
        val t0 = System.currentTimeMillis() / 1000 - 3
        var bytes: ByteArray? = null
        var mime = "image/jpeg"
        svc.tapPoint(imageRect.exactCenterX(), imageRect.exactCenterY())
        Thread.sleep(1500)
        val saved = clickFirst(svc) { saveLabel.matches(label(it).trim()) } != null
        if (saved) {
            waitFor(15_000, 1000) {
                newestImageSince(ctx, t0)?.let { bytes = it.first; mime = it.second }
                bytes != null
            }
        }
        if (bytes == null) {
            // still in the full-screen viewer? cut the biggest picture there; else go back and cut it from the chat
            val viewerRect = findImage(svc, all(svc))
            bytes = viewerRect?.let { cut(svc, it) }
            if (bytes == null) {
                svc.press("back")
                Thread.sleep(900)
                bytes = (findImage(svc, all(svc)) ?: imageRect).let { cut(svc, it) }
            }
            mime = "image/jpeg"
        }
        if (inGemini(svc) && saved) svc.press("back") // leave the viewer
        val data = bytes ?: return fail(4, "Couldn't save the picture")

        val ext = if (mime == "image/png") ".png" else ".jpg"
        val name = filename.ifBlank { "gemini-${System.currentTimeMillis() / 1000}" }
            .replace(Regex("[^A-Za-z0-9._ -]"), "_").substringBeforeLast('.') + ext
        val report = FileTools.saveBytesPublic(ctx, name, mime, data, "")
        val out = Media.last ?: return fail(4, "Couldn't save the picture")
        TaskPanel.done(4)
        return Result.success(Made(Uri.parse(out.uri), out.mime, "$report Made free in the Gemini app."))
    }

    // ------------------------------------------------------------------ helpers

    private fun inGemini(svc: JarvisAccessibilityService) =
        svc.rootInActiveWindow?.packageName?.toString() == PKG

    private fun label(n: AccessibilityNodeInfo): String =
        (n.contentDescription ?: n.text ?: "").toString()

    private fun all(svc: JarvisAccessibilityService): List<AccessibilityNodeInfo> {
        val root = svc.rootInActiveWindow ?: return emptyList()
        val out = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo, d: Int) {
            if (out.size > 400 || d > 40) return
            out.add(n)
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, d + 1) }
        }
        walk(root, 0)
        return out
    }

    private fun clickFirst(svc: JarvisAccessibilityService, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val n = all(svc).firstOrNull { it.isVisibleToUser && match(it) } ?: return null
        var x: AccessibilityNodeInfo? = n
        var hops = 0
        while (x != null && hops < 5) {
            if (x.isClickable && x.isEnabled) return if (x.performAction(AccessibilityNodeInfo.ACTION_CLICK)) n else null
            x = x.parent
            hops++
        }
        val r = Rect()
        n.getBoundsInScreen(r)
        return if (svc.tapPoint(r.exactCenterX(), r.exactCenterY())) n else null
    }

    /** The Send button by its label, else the button just right of the text box, else the keyboard's Enter. */
    private fun pressSend(svc: JarvisAccessibilityService, input: AccessibilityNodeInfo): Boolean {
        if (clickFirst(svc) { it.isEnabled && sendLabel.matches(label(it).trim()) } != null) return true
        val box = Rect()
        input.getBoundsInScreen(box)
        val right = all(svc).filter { n ->
            if (!n.isClickable || !n.isEnabled || !n.isVisibleToUser || n.isEditable) return@filter false
            val r = Rect()
            n.getBoundsInScreen(r)
            r.centerY() in (box.top - 40)..(box.bottom + 40) && r.left >= box.right - 30 &&
                !label(n).contains("mic", true) && !label(n).contains("voice", true) && !label(n).contains("live", true)
        }.maxByOrNull { val r = Rect(); it.getBoundsInScreen(r); r.left }
        if (right != null && right.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        if (Build.VERSION.SDK_INT >= 30) {
            return input.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return false
    }

    /** The biggest picture-like thing on screen (the generated image), or null. */
    private fun findImage(svc: JarvisAccessibilityService, nodes: List<AccessibilityNodeInfo>): Rect? {
        val dm = svc.resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        var best: Rect? = null
        var bestArea = 0
        for (n in nodes) {
            if (!n.isVisibleToUser || n.isEditable || !n.text.isNullOrBlank()) continue
            val cls = n.className?.toString() ?: ""
            val looksImage = cls.contains("Image") || imageWords.containsMatchIn(n.contentDescription?.toString() ?: "")
            if (!looksImage) continue
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.width() < w * 0.40 || r.height() < w * 0.25 || r.height() > h * 0.85) continue
            val area = r.width() * r.height()
            if (area > bestArea) {
                bestArea = area
                best = r
            }
        }
        return best
    }

    /** Cuts [r] out of a fresh screenshot (with Jarvis's own overlays hidden) as JPEG bytes. */
    private fun cut(svc: JarvisAccessibilityService, r: Rect): ByteArray? {
        TaskPanel.hideOverlaysForCapture(true)
        val shot = try { svc.screenshotBitmap() } finally { TaskPanel.hideOverlaysForCapture(false) }
        shot ?: return null
        val c = Rect(r)
        if (!c.intersect(0, 0, shot.width, shot.height) || c.width() < 50 || c.height() < 50) return null
        val part = Bitmap.createBitmap(shot, c.left, c.top, c.width(), c.height())
        val bos = ByteArrayOutputStream()
        part.compress(Bitmap.CompressFormat.JPEG, 95, bos)
        return bos.toByteArray()
    }

    /** The newest gallery picture added since [sinceSec] that Jarvis didn't make itself. */
    private fun newestImageSince(ctx: Context, sinceSec: Long): Pair<ByteArray, String>? = try {
        val proj = mutableListOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.MIME_TYPE)
        if (Build.VERSION.SDK_INT >= 29) proj.add(MediaStore.Images.Media.RELATIVE_PATH)
        ctx.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj.toTypedArray(),
            "${MediaStore.Images.Media.DATE_ADDED} >= ?", arrayOf(sinceSec.toString()),
            "${MediaStore.Images.Media.DATE_ADDED} DESC"
        )?.use { c ->
            var found: Pair<ByteArray, String>? = null
            while (found == null && c.moveToNext()) {
                val path = if (Build.VERSION.SDK_INT >= 29) c.getString(2) ?: "" else ""
                if (path.contains("Jarvis", true) || path.contains("Screenshot", true)) continue
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0))
                val b = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (b != null && b.size > 5000) found = b to (c.getString(1) ?: "image/jpeg")
            }
            found
        }
    } catch (_: Exception) {
        null
    }

    private inline fun waitFor(ms: Long, every: Long = 400, check: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (check()) return true
            Thread.sleep(every)
        }
        return false
    }
}
