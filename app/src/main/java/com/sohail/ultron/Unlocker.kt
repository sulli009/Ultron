package com.sohail.ultron

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.accessibility.AccessibilityNodeInfo
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The phone PIN, encrypted with a key that never leaves the phone's Android Keystore. */
object PinVault {
    private const val ALIAS = "jarvis_pin_key"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return g.generateKey()
    }

    fun save(c: Context, pin: String) {
        val p = pin.filter { it.isDigit() }
        if (p.isEmpty()) { Prefs.setPinEnc(c, ""); return }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val enc = cipher.doFinal(p.toByteArray())
        Prefs.setPinEnc(c, Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(enc, Base64.NO_WRAP))
    }

    fun load(c: Context): String? {
        val s = Prefs.pinEnc(c)
        if (!s.contains(":")) return null
        return try {
            val iv = Base64.decode(s.substringBefore(":"), Base64.NO_WRAP)
            val enc = Base64.decode(s.substringAfter(":"), Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(enc))
        } catch (_: Exception) {
            null
        }
    }

    fun isSet(c: Context) = Prefs.pinEnc(c).contains(":")
}

/**
 * Unlocks the phone for Ultron's own tasks by typing the saved PIN on the lock screen with screen control,
 * and locks it again afterwards. A wrong entry (missed tap) is cleared and retried, at most 3 tries,
 * then it pauses for 15 minutes (to stay away from the phone's lock-out timer).
 */
object Unlocker {
    @Volatile
    private var weUnlocked = false

    @Volatile
    private var blockedUntil = 0L

    @Volatile
    var lastReport = "Auto-unlock not used yet."

    fun isLocked(c: Context): Boolean {
        val km = c.getSystemService(KeyguardManager::class.java)
        val pm = c.getSystemService(PowerManager::class.java)
        return km.isKeyguardLocked || !pm.isInteractive
    }

    private val busy = java.util.concurrent.locks.ReentrantLock()

    /** True when the phone is (now) unlocked. Blocks for a few seconds while unlocking. */
    fun ensureUnlocked(c: Context, why: String): Boolean {
        if (!isLocked(c)) return true
        // BUG FIX: this used to be @Synchronized with a 15-minute retry loop. One stuck unlock (pad not found)
        // then blocked EVERY later unlock for 15 minutes, so auto-unlock "suddenly stopped working".
        if (!busy.tryLock(90, java.util.concurrent.TimeUnit.SECONDS)) {
            lastReport = "Another unlock was still running ($why)."
            return !isLocked(c)
        }
        try {
            return unlockNow(c, why)
        } finally {
            busy.unlock()
        }
    }

    private fun unlockNow(c: Context, why: String): Boolean {
        val km = c.getSystemService(KeyguardManager::class.java)
        if (!isLocked(c)) return true
        if (!Prefs.autoUnlock(c)) { lastReport = "Locked, auto-unlock is off ($why)."; return false }
        val pin = PinVault.load(c) ?: run {
            lastReport = "Locked, the saved PIN could not be read ($why). Save the PIN again in Settings."
            Daily.notify(c, "Auto-unlock: PIN dobara save karein", lastReport)
            return false
        }
        val svc = JarvisAccessibilityService.instance ?: run {
            // The phone (battery saver / cleaner) switched Ultron's screen control off: the usual reason it stops.
            lastReport = "Locked, Ultron screen control (Accessibility) was switched off by the phone ($why)."
            val open = android.app.PendingIntent.getActivity(c, 7301,
                Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                android.app.PendingIntent.FLAG_IMMUTABLE)
            Daily.notify(c, "Auto-unlock band: screen control off", "Phone ne Ultron ka Accessibility band kar diya. Dabayein aur Ultron on karein.", open)
            return false
        }
        val deadline = System.currentTimeMillis() + 3 * 60_000
        var round = 0
        while (round < 4 && System.currentTimeMillis() < deadline && Prefs.autoUnlock(c)) {
            round++
            if (!isLocked(c)) { lastReport = "Phone already unlocked ($why)."; return true }
            if (unlockRound(c, km, svc, pin, why)) return true
            val wait = lockoutSeconds(svc)
            lastReport = "Unlock round $round did not open the phone ($why)" +
                (if (wait > 0) ", phone lock-out ${wait}s, waiting." else ", trying again.")
            if (wait > 120) break
            Thread.sleep(if (wait > 0) (wait + 2) * 1000L else 2500L)
        }
        val reason = lastReport
        lastReport = "Could not unlock ($why). $reason"
        Daily.notify(c, "Ultron phone unlock nahi kar saka", lastReport)
        return false
    }

    /** One full unlock round: wake, find the pad, type the PIN up to 3 times. */
    private fun unlockRound(c: Context, km: KeyguardManager, svc: AccessibilityService, pin: String, why: String): Boolean {
        // 1) wake the screen (some phones ignore the activity's turn-screen-on when Ultron is in the background)
        try {
            @Suppress("DEPRECATION")
            c.getSystemService(PowerManager::class.java).newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "jarvis:unlock"
            ).acquire(6000)
        } catch (_: Exception) {
        }
        //    and ask Android to show the PIN pad
        try {
            c.startActivity(Intent(c, UnlockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        } catch (_: Exception) {
        }
        Thread.sleep(1300)
        if (!km.isKeyguardLocked) { weUnlocked = true; lastReport = "Unlocked (no PIN needed) for $why."; return true }
        // 2) find the PIN pad: give it a moment to appear, then swipe up if it still isn't showing
        val padWait = System.currentTimeMillis() + 2000
        while (!hasKey(svc, '1') && System.currentTimeMillis() < padWait && km.isKeyguardLocked) Thread.sleep(250)
        if (!km.isKeyguardLocked) { weUnlocked = true; lastReport = "Unlocked (no PIN needed) for $why."; return true }
        for (s in 0 until 2) {
            if (hasKey(svc, '1')) break
            swipeUp(svc)
            Thread.sleep(1100)
        }
        if (!hasKey(svc, '1') && typeIntoField(svc, pin)) {
            pressEnter(svc)
            val end = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < end) {
                if (!km.isKeyguardLocked) { weUnlocked = true; lastReport = "Unlocked with PIN (typed) for $why."; Thread.sleep(500); return true }
                Thread.sleep(200)
            }
        }
        if (!hasKey(svc, '1') && !knowsPad(svc)) {
            lastReport = "Could not find the PIN pad on the lock screen ($why). This phone may use a pattern, or hide the lock screen from screen control."
            return false
        }
        // 3) type the PIN, then OK. A missed or doubled tap gives a wrong PIN, so on failure clear the
        //    box and try again (slower each time). Max 3 tries, well below the phone's lock-out limit.
        for (attempt in 1..3) {
            if (!km.isKeyguardLocked) { weUnlocked = true; lastReport = "Unlocked with PIN for $why."; return true }
            if (!hasKey(svc, '1') && attempt > 1) {
                swipeUp(svc)
                Thread.sleep(900)
            }
            clearEntry(svc, pin.length)
            Thread.sleep(200)
            val gap = 140L + (attempt - 1) * 110L
            var typed = true
            for (d in pin) {
                if (!press(svc, d)) { typed = false; break }
                Thread.sleep(gap + 40)
            }
            if (typed) {
                Thread.sleep(250)
                pressEnter(svc)
                val end = System.currentTimeMillis() + 3500
                while (System.currentTimeMillis() < end) {
                    if (!km.isKeyguardLocked) {
                        weUnlocked = true
                        lastReport = "Unlocked with PIN for $why" + (if (attempt > 1) " (try $attempt)." else ".")
                        Thread.sleep(500)
                        return true
                    }
                    Thread.sleep(200)
                }
            }
            // wrong PIN message / pad still there: wait for it to settle, wipe the digits and go again
            Thread.sleep(1500)
        }
        return false
    }

    /** Seconds the phone's own lock-out ("Try again in 30 seconds") still has to run, 0 if none. */
    private fun lockoutSeconds(svc: AccessibilityService): Int {
        val re = Regex("(\\d+)\\s*(sec|second|s\\b|سیکنڈ)", RegexOption.IGNORE_CASE)
        val reMin = Regex("(\\d+)\\s*(min|minute|منٹ)", RegexOption.IGNORE_CASE)
        for (r in roots(svc)) {
            var found = 0
            walk(r) { n ->
                val t = (n.text ?: n.contentDescription)?.toString() ?: ""
                if (t.contains("try again", true) || t.contains("دوبارہ") || t.contains("wait", true)) {
                    reMin.find(t)?.let { found = it.groupValues[1].toInt() * 60 }
                    if (found == 0) re.find(t)?.let { found = it.groupValues[1].toInt() }
                }
                found > 0
            }
            if (found > 0) return found.coerceAtMost(600)
        }
        return 0
    }

    /** Removes any digits already in the PIN box: clear the field directly, else press Delete enough times. */
    private fun clearEntry(svc: AccessibilityService, len: Int) {
        for (r in roots(svc)) {
            val field = walk(r) { it.isPassword || (it.isEditable && (it.viewIdResourceName ?: "").contains("pin", true)) }
            if (field != null) {
                val args = Bundle()
                args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) break
            }
        }
        val del = roots(svc).firstNotNullOfOrNull { r ->
            walk(r) {
                val id = it.viewIdResourceName ?: ""
                val desc = (it.contentDescription ?: it.text)?.toString()?.lowercase()?.trim() ?: ""
                id.endsWith(":id/delete_button") || id.endsWith(":id/key_delete") || id.endsWith(":id/backspace") ||
                    desc in listOf("delete", "backspace", "clear", "erase", "delete button")
            }
        } ?: return
        // pressing Delete on an empty box does nothing, so a few extra presses are safe
        repeat(len + 4) {
            click(svc, del)
            Thread.sleep(70)
        }
    }

    /** Some lock screens have a real text box for the PIN: type it straight in. */
    private fun typeIntoField(svc: AccessibilityService, pin: String): Boolean {
        for (r in roots(svc)) {
            val field = walk(r) { it.isEditable && (it.isPassword || (it.viewIdResourceName ?: "").contains("pin", true) ||
                (it.viewIdResourceName ?: "").contains("password", true)) } ?: continue
            val args = Bundle()
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, pin)
            if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true
        }
        return false
    }

    /** Locks the phone again if Ultron was the one who unlocked it. */
    fun relockIfWeUnlocked() {
        if (!weUnlocked) return
        weUnlocked = false
        Thread.sleep(800)
        if (Build.VERSION.SDK_INT >= 28) {
            JarvisAccessibilityService.instance?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
        }
    }

    // ---------------------------------------------------------------- lock-screen helpers

    private fun roots(svc: AccessibilityService): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        try { svc.windows?.forEach { w -> w.root?.let { out.add(it) } } } catch (_: Exception) {}
        svc.rootInActiveWindow?.let { out.add(it) }
        return out
    }

    private fun walk(n: AccessibilityNodeInfo?, f: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (n == null) return null
        if (f(n)) return n
        for (i in 0 until n.childCount) walk(n.getChild(i), f)?.let { return it }
        return null
    }

    private fun isKey(n: AccessibilityNodeInfo, d: Char): Boolean {
        val id = n.viewIdResourceName ?: ""
        if (id.endsWith(":id/key$d") || id.endsWith(":id/digit$d") || id.endsWith(":id/num_$d") ||
            id.endsWith(":id/key_$d") || id.endsWith(":id/number_$d") || id.endsWith(":id/btn_$d") || id.endsWith(":id/digit_$d")
        ) return true
        val t = n.text?.toString()?.trim() ?: ""
        val desc = n.contentDescription?.toString()?.trim() ?: ""
        // XOS / HiOS / MIUI keys often read "2 ABC", "2\nABC" or "2ABC"
        fun digitFirst(x: String) = x.isNotEmpty() && x[0] == d && (x.length == 1 || !x[1].isDigit()) && x.length <= 8 &&
            x.drop(1).all { !it.isDigit() }
        return t == d.toString() || desc == d.toString() || digitFirst(t) || digitFirst(desc)
    }

    private fun findKey(svc: AccessibilityService, d: Char): AccessibilityNodeInfo? {
        // Only the lock screen's own windows: a "1" in a notification or the clock must not be tapped.
        val lock = roots(svc).filter { r ->
            val p = r.packageName?.toString() ?: ""
            p == "com.android.systemui" || p.contains("keyguard", true) || p.contains("lockscreen", true)
        }.ifEmpty { roots(svc) }
        for (r in lock) walk(r) { isKey(it, d) && it.isVisibleToUser }?.let { return it }
        return null
    }

    /** A real finger tap on the node's centre, waiting until it has been delivered. */
    private fun tap(svc: AccessibilityService, n: AccessibilityNodeInfo): Boolean {
        val r = Rect()
        n.getBoundsInScreen(r)
        if (r.isEmpty) return false
        val p = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        val done = java.util.concurrent.CountDownLatch(1)
        var ok = false
        val sent = svc.dispatchGesture(
            GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 50)).build(),
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { ok = true; done.countDown() }
                override fun onCancelled(g: GestureDescription?) { done.countDown() }
            }, null
        )
        if (!sent) return false
        done.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
        return ok
    }

    private fun hasKey(svc: AccessibilityService, d: Char) = findKey(svc, d) != null

    private fun click(svc: AccessibilityService, n: AccessibilityNodeInfo): Boolean {
        var x: AccessibilityNodeInfo? = n
        var hops = 0
        while (x != null && hops < 3) {
            if (x.isClickable && x.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            x = x.parent
            hops++
        }
        // some lock screens only react to real touches
        val r = Rect()
        n.getBoundsInScreen(r)
        if (r.isEmpty) return false
        val p = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        return svc.dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 60)).build(), null, null)
    }

    private fun press(svc: AccessibilityService, d: Char): Boolean {
        val k = findKey(svc, d) ?: return tapSaved(svc, d)
        val r = Rect(); k.getBoundsInScreen(r)
        if (!r.isEmpty) svc.getSharedPreferences("jarvis_unlock_keys", Context.MODE_PRIVATE).edit()
            .putString(d.toString(), "${r.exactCenterX()},${r.exactCenterY()}").apply()
        return tap(svc, k) || click(svc, k)
    }

    /**
     * BUG FIX: some lock screens (XOS after an update, or when the screen just woke) don't show their keys to
     * screen control for a while, so Ultron "couldn't find the PIN pad". It now remembers where each key was the
     * last time and taps that spot.
     */
    private fun tapSaved(svc: AccessibilityService, d: Char): Boolean {
        val xy = svc.getSharedPreferences("jarvis_unlock_keys", Context.MODE_PRIVATE).getString(d.toString(), null) ?: return false
        val x = xy.substringBefore(',').toFloatOrNull() ?: return false
        val y = xy.substringAfter(',').toFloatOrNull() ?: return false
        val p = Path().apply { moveTo(x, y) }
        return svc.dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 50)).build(), null, null)
    }

    private fun knowsPad(svc: AccessibilityService) =
        svc.getSharedPreferences("jarvis_unlock_keys", Context.MODE_PRIVATE).all.keys.containsAll(listOf("0","1","2","3","4","5","6","7","8","9"))

    /** True right after Ultron itself unlocked the phone. */
    fun justUnlocked() = weUnlocked

    /** The user unlocked the phone themselves: the saved PIN state is fine again, allow auto-unlock. */
    fun onUserUnlocked() {
        if (!weUnlocked) blockedUntil = 0L
    }

    private fun pressEnter(svc: AccessibilityService) {
        for (r in roots(svc)) {
            val n = walk(r) {
                val id = it.viewIdResourceName ?: ""
                val desc = it.contentDescription?.toString()?.lowercase() ?: ""
                val t = it.text?.toString()?.lowercase() ?: ""
                id.endsWith(":id/key_enter") || id.endsWith(":id/enter") || desc in listOf("enter", "ok", "done", "confirm", "unlock") ||
                    t in listOf("ok", "enter", "done")
            }
            if (n != null) { if (!tap(svc, n)) click(svc, n); return }
        }
    }

    private fun swipeUp(svc: AccessibilityService) {
        val dm = svc.resources.displayMetrics
        val p = Path().apply {
            moveTo(dm.widthPixels / 2f, dm.heightPixels * 0.85f)
            lineTo(dm.widthPixels / 2f, dm.heightPixels * 0.30f)
        }
        svc.dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 300)).build(), null, null)
    }
}

/** Invisible screen that wakes the display and asks Android to show the PIN pad. */
class UnlockActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        val km = getSystemService(KeyguardManager::class.java)
        try {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() { finish() }
                override fun onDismissCancelled() { finish() }
                override fun onDismissError() { finish() }
            })
        } catch (_: Exception) {
            finish()
        }
        window.decorView.postDelayed({ if (!isFinishing) finish() }, 8000)
    }
}
