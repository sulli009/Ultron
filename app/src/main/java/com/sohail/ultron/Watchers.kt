package com.sohail.ultron

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.BatteryManager
import android.provider.CallLog
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * "Ultron calls you with a problem": watches for things that matter and RINGS you (Ultron call) instead of a
 * quiet notification:
 *  - an urgent WhatsApp ("accident", "jaldi call karo"...) or a message from a VIP contact
 *  - 2+ missed calls from the same number within 30 minutes
 *  - battery at 15% or less and not charging
 * Each reason calls at most once every 15 minutes. Setting "Ultron calls me for important things".
 */
object Watch {
    private val last = HashMap<String, Long>()

    fun callFor(c: Context, key: String, msg: String) {
        if (!Prefs.jarvisCallsMe(c)) return
        val now = System.currentTimeMillis()
        synchronized(last) {
            if (now - (last[key] ?: 0L) < 15 * 60_000L) return
            last[key] = now
        }
        JarvisCall.ring(c, msg)
    }

    /** A WhatsApp from someone on the VIP list (only when the list is not empty). */
    fun onWhatsApp(c: Context, from: String, text: String) {
        val vip = Vip.list(c)
        if (vip.isEmpty()) return
        val t = from.lowercase(Locale.ROOT)
        if (vip.any { t.contains(it.lowercase(Locale.ROOT)) }) {
            callFor(c, "vip:$from", "$from ka WhatsApp message aaya hai: ${text.take(200)}")
        }
    }

    fun onMissed(c: Context) {
        try {
            val since = System.currentTimeMillis() - 30 * 60_000L
            c.contentResolver.query(
                CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME),
                "${CallLog.Calls.TYPE} = ? AND ${CallLog.Calls.DATE} > ?",
                arrayOf(CallLog.Calls.MISSED_TYPE.toString(), since.toString()), "${CallLog.Calls.DATE} DESC"
            )?.use { cur ->
                val counts = HashMap<String, Int>()
                val names = HashMap<String, String>()
                while (cur.moveToNext()) {
                    val n = cur.getString(0) ?: continue
                    counts[n] = (counts[n] ?: 0) + 1
                    cur.getString(1)?.let { names[n] = it }
                }
                for ((n, k) in counts) if (k >= 2) {
                    val who = names[n] ?: n
                    callFor(c, "missed:$n", "$who ne aadhe ghante mein $k dafa call ki hai, shayad zaroori baat hai.")
                }
            }
        } catch (_: Exception) {
        }
    }

    fun onBattery(c: Context, i: Intent) {
        val lvl = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        if (charging) synchronized(last) { last.remove("battery") }
        else if (lvl in 1..15) callFor(c, "battery", "Battery sirf $lvl percent reh gayi hai, charger laga lein.")
    }
}

/**
 * Apps and games: install from the Play Store by voice, list what's installed (games separately), and
 * suggest what to delete when the phone is full (biggest apps first). Paid apps are never bought.
 */
object AppStore {
    fun list(c: Context, what: String): String {
        val pm = c.packageManager
        val apps = pm.getInstalledApplications(0)
            .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && pm.getLaunchIntentForPackage(it.packageName) != null }
        fun size(a: ApplicationInfo) = try { File(a.sourceDir).length() } catch (_: Exception) { 0L }
        val games = apps.filter { android.os.Build.VERSION.SDK_INT >= 26 && it.category == ApplicationInfo.CATEGORY_GAME }
        fun name(a: ApplicationInfo) = pm.getApplicationLabel(a).toString()
        return when (what.lowercase(Locale.ROOT)) {
            "games" -> if (games.isEmpty()) "No games installed." else "Games (${games.size}): " + games.joinToString(", ") { name(it) }
            "big", "biggest", "storage" -> "Biggest apps (app file size; data not counted): " +
                apps.sortedByDescending { size(it) }.take(12).joinToString(", ") { "${name(it)} ${size(it) / 1048576} MB" }
            else -> "Apps (${apps.size}): " + apps.map { name(it) }.sorted().joinToString(", ") +
                (if (games.isNotEmpty()) ". Games among them: " + games.joinToString(", ") { name(it) } else "")
        }
    }

    /** Opens the Play Store on the app and presses Install (free apps only). */
    fun install(c: Context, a: JSONObject): String {
        val q = a.optString("app").trim()
        if (q.isEmpty()) return "Which app or game?"
        val pm = c.packageManager
        val already = pm.getInstalledApplications(0).firstOrNull {
            pm.getApplicationLabel(it).toString().equals(q, true)
        }
        if (already != null) return "$q is already installed."
        val pkg = a.optString("package").trim()
        val uri = if (pkg.isNotEmpty()) Uri.parse("market://details?id=$pkg") else Uri.parse("market://search?q=${Uri.encode(q)}&c=apps")
        try {
            c.startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage("com.android.vending").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            return "Could not open the Play Store: ${e.message}"
        }
        val svc = JarvisAccessibilityService.instance
            ?: return "Play Store is open for '$q'. Screen control is off, so the user must tap Install."
        // wait for the Play Store, then press the first Install button (never a price button)
        val end = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < end) {
            Thread.sleep(1200)
            val root = svc.rootInActiveWindow ?: continue
            if (root.packageName?.toString() != "com.android.vending") continue
            val btn = find(root) { n ->
                val t = (n.text ?: n.contentDescription ?: "").toString().trim().lowercase(Locale.ROOT)
                t == "install" || t == "انسٹال کریں" || t == "install on more devices"
            }
            if (btn != null) {
                var x: AccessibilityNodeInfo? = btn
                while (x != null && !x.isClickable) x = x.parent
                (x ?: btn).performAction(AccessibilityNodeInfo.ACTION_CLICK)
                return "Pressed Install for '$q' in the Play Store. It is downloading now; ask 'download ho gaya?' later " +
                    "(use list_apps or check_app). If it was the wrong app, the user can cancel it there."
            }
            val paid = find(root) { n -> (n.text ?: "").toString().matches(Regex(".*(Rs|PKR|\\$)\\s?[0-9].*")) }
            if (paid != null && pkg.isNotEmpty()) return "'$q' is a PAID app. Ultron never buys apps; the user must decide."
        }
        return "The Play Store is open for '$q', but I couldn't find an Install button (maybe the search shows a list: " +
            "use read_screen/tap to pick the right app, then tap Install)."
    }

    fun check(c: Context, name: String): String {
        val pm = c.packageManager
        val a = pm.getInstalledApplications(0).firstOrNull { pm.getApplicationLabel(it).toString().contains(name, true) }
        return if (a != null) "${pm.getApplicationLabel(a)} is installed." else "$name is not installed yet (still downloading or not started)."
    }

    private fun find(n: AccessibilityNodeInfo, f: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (f(n)) return n
        for (i in 0 until n.childCount) {
            val ch = n.getChild(i) ?: continue
            find(ch, f)?.let { return it }
        }
        return null
    }
}
