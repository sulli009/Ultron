package com.sohail.ultron

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Lets Ultron read what is on screen and tap, type and scroll for you.
 * It only acts when Claude calls a screen tool during a voice conversation.
 * Banking, wallet and password apps are blocked.
 */
class JarvisAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: JarvisAccessibilityService? = null

        private val blockedWords = listOf(
            "bank", "wallet", "pay", "jazzcash", "mobilink", "easypaisa", "telenor.phoenix",
            "authenticator", "password", "bitwarden", "lastpass", "keepass", "1password"
        )
    }

    private var nodes: List<AccessibilityNodeInfo> = emptyList()

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    private fun isBlocked(pkg: String): Boolean {
        val p = pkg.lowercase()
        return blockedWords.any { it in p }
    }

    /** A numbered list of what is on screen. Numbers are valid until the next call. */
    fun screenText(): String {
        val root = rootInActiveWindow
            ?: return "No screen content available. The screen may be off, locked or protected."
        val pkg = root.packageName?.toString() ?: ""
        if (isBlocked(pkg)) {
            nodes = emptyList()
            return "This app ($pkg) is blocked for safety. Ask the user to do it themselves."
        }
        val list = ArrayList<AccessibilityNodeInfo>()
        val sb = StringBuilder("App: $pkg\n")
        collect(root, list, sb, 0)
        nodes = list
        if (list.isEmpty()) sb.append("(nothing readable on this screen)\n")
        return sb.toString()
    }

    private fun collect(n: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>, sb: StringBuilder, depth: Int) {
        if (out.size >= 120 || depth > 25) return
        if (n.isVisibleToUser) {
            val raw = if (n.isPassword) "[password field]" else (n.text ?: n.contentDescription ?: n.hintText)?.toString()
            val text = raw?.replace('\n', ' ')?.take(80)
            val interactive = n.isClickable || n.isEditable || n.isScrollable
            if (!text.isNullOrBlank() || interactive) {
                val idx = out.size
                out.add(n)
                val kind = n.className?.toString()?.substringAfterLast('.') ?: ""
                val flags = ArrayList<String>()
                if (n.isClickable) flags.add("tap")
                if (n.isEditable) flags.add("edit")
                if (n.isScrollable) flags.add("scroll")
                if (n.isChecked) flags.add("on")
                sb.append('#').append(idx).append(' ').append(kind).append(' ')
                    .append(text ?: "").append(" [").append(flags.joinToString(",")).append("]\n")
            }
        }
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            collect(c, out, sb, depth + 1)
        }
    }

    /**
     * Takes a screenshot (Android 11+) and returns it as base64 JPEG, "BLOCKED:pkg" for protected apps,
     * or null if it did not work.
     */
    /** Full-resolution screenshot as a normal bitmap (Android 11+), or null. Used to cut out a picture on screen. */
    fun screenshotBitmap(): Bitmap? {
        if (Build.VERSION.SDK_INT < 30) return null
        val pkg = rootInActiveWindow?.packageName?.toString() ?: ""
        if (isBlocked(pkg)) return null
        for (attempt in 0 until 2) {
            val latch = CountDownLatch(1)
            val holder = arrayOfNulls<Bitmap>(1)
            takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                Executors.newSingleThreadExecutor(),
                object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        try {
                            val hb = result.hardwareBuffer
                            holder[0] = Bitmap.wrapHardwareBuffer(hb, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                            hb.close()
                        } catch (_: Exception) {
                        }
                        latch.countDown()
                    }

                    override fun onFailure(errorCode: Int) {
                        latch.countDown()
                    }
                }
            )
            latch.await(6, TimeUnit.SECONDS)
            if (holder[0] != null) return holder[0]
            Thread.sleep(1300)
        }
        return null
    }

    /** Taps a point on the screen (for buttons that only answer to a real touch). */
    fun tapPoint(x: Float, y: Float): Boolean = tapAt(x, y)

    /** Mouse mode: (x1,y1) se (x2,y2) tak ungli ghaseetna — scroll / drag. */
    fun drag(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long = 350): Boolean {
        val path = android.graphics.Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val g = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, ms.coerceAtLeast(50)))
            .build()
        return dispatchGesture(g, null, null)
    }

    /** Mouse mode: ek jagah lamba dabana. */
    fun longPress(x: Float, y: Float): Boolean {
        val path = android.graphics.Path().apply { moveTo(x, y) }
        val g = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 800))
            .build()
        return dispatchGesture(g, null, null)
    }

    fun screenshotJpegBase64(): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        val pkg = rootInActiveWindow?.packageName?.toString() ?: ""
        if (isBlocked(pkg)) return "BLOCKED:$pkg"
        for (attempt in 0 until 2) {
            val latch = CountDownLatch(1)
            val holder = arrayOfNulls<String>(1)
            takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                Executors.newSingleThreadExecutor(),
                object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        try {
                            val hb = result.hardwareBuffer
                            val hw = Bitmap.wrapHardwareBuffer(hb, result.colorSpace)
                            val soft = hw?.copy(Bitmap.Config.ARGB_8888, false)
                            hb.close()
                            if (soft != null) {
                                val longest = maxOf(soft.width, soft.height)
                                val scale = if (longest > 1280) 1280f / longest else 1f
                                val small = if (scale < 1f) {
                                    Bitmap.createScaledBitmap(
                                        soft, (soft.width * scale).toInt(), (soft.height * scale).toInt(), true
                                    )
                                } else soft
                                val bos = ByteArrayOutputStream()
                                small.compress(Bitmap.CompressFormat.JPEG, 70, bos)
                                holder[0] = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
                            }
                        } catch (_: Exception) {
                        }
                        latch.countDown()
                    }

                    override fun onFailure(errorCode: Int) {
                        latch.countDown()
                    }
                }
            )
            latch.await(6, TimeUnit.SECONDS)
            if (holder[0] != null) return holder[0]
            Thread.sleep(1300) // screenshots are rate limited; try once more
        }
        return null
    }

    /** Presses WhatsApp's Send button on the chat or picture-preview screen. True if pressed. */
    fun clickWhatsAppSend(): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString() ?: return false
        if (!pkg.startsWith("com.whatsapp")) return false
        val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/send") +
            root.findAccessibilityNodeInfosByViewId("$pkg:id/send_media_btn")
        val candidates = byId.ifEmpty {
            root.findAccessibilityNodeInfosByText("Send").filter {
                it.contentDescription?.toString()?.equals("Send", ignoreCase = true) == true
            }
        }
        for (n in candidates) {
            var x: AccessibilityNodeInfo? = n
            var hops = 0
            while (x != null && hops < 4) {
                if (x.isClickable && x.isEnabled) return x.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                x = x.parent
                hops++
            }
        }
        return false
    }

    fun labelOf(index: Int): String? {
        val n = nodes.getOrNull(index) ?: return null
        return (n.text ?: n.contentDescription)?.toString()
    }

    fun tap(index: Int): Boolean {
        val target = nodes.getOrNull(index) ?: return false
        var n: AccessibilityNodeInfo? = target
        var hops = 0
        while (n != null && hops < 6) {
            if (n.isClickable) return n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            n = n.parent
            hops++
        }
        val r = Rect()
        target.getBoundsInScreen(r)
        return tapAt(r.centerX().toFloat(), r.centerY().toFloat())
    }

    private fun tapAt(x: Float, y: Float): Boolean {
        val p = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 80))
            .build()
        return dispatchGesture(g, null, null)
    }

    fun typeText(index: Int?, text: String): String {
        val target = if (index != null) {
            nodes.getOrNull(index)
        } else {
            rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: nodes.firstOrNull { it.isEditable }
        }
        if (target == null) return "No text field found."
        if (target.isPassword) return "That is a password field. The user must type it themselves."
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        return if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) "Typed." else "Could not type there."
    }

    /** direction = which part of the content to reveal: "down" shows what is further down. */
    fun scroll(direction: String): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val p = Path()
        when (direction.lowercase()) {
            "down" -> {
                p.moveTo(w / 2, h * 0.75f)
                p.lineTo(w / 2, h * 0.25f)
            }
            "up" -> {
                p.moveTo(w / 2, h * 0.25f)
                p.lineTo(w / 2, h * 0.75f)
            }
            "left" -> {
                p.moveTo(w * 0.25f, h / 2)
                p.lineTo(w * 0.75f, h / 2)
            }
            "right" -> {
                p.moveTo(w * 0.75f, h / 2)
                p.lineTo(w * 0.25f, h / 2)
            }
            else -> return false
        }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 350))
            .build()
        return dispatchGesture(g, null, null)
    }

    fun press(button: String): Boolean {
        val action = when (button.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            else -> return false
        }
        return performGlobalAction(action)
    }
}
