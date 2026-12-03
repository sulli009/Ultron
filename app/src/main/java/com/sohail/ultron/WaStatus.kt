package com.sohail.ultron

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/**
 * WhatsApp status: "is picture ko mere WhatsApp status par lagao" (now) or "rozana 4:22 par" (daily).
 * WhatsApp has no direct API for status, so Ultron shares the picture to WhatsApp, picks "My status" in the
 * send-to list and presses Send with screen control (unlocking the phone first if needed).
 */
object WaStatus {
    const val ACTION = "com.sohail.ultron.WA_STATUS"
    private fun sp(c: Context) = c.getSharedPreferences("jarvis_wa_status", Context.MODE_PRIVATE)

    private fun all(c: Context): MutableList<JSONObject> = try {
        val a = JSONArray(sp(c).getString("list", "[]")); (0 until a.length()).map { a.getJSONObject(it) }.toMutableList()
    } catch (_: Exception) { mutableListOf() }

    private fun save(c: Context, l: List<JSONObject>) = sp(c).edit().putString("list", JSONArray(l).toString()).apply()

    private fun pi(c: Context, id: Int) = PendingIntent.getBroadcast(
        c, 9700 + id, Intent(c, DailyReceiver::class.java).setAction(ACTION).putExtra("id", id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun next(h: Int, m: Int): Long {
        val cal = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        if (cal.timeInMillis <= System.currentTimeMillis() + 5_000) cal.add(Calendar.DAY_OF_YEAR, 1)
        return cal.timeInMillis
    }

    private fun arm(c: Context, o: JSONObject) {
        val am = c.getSystemService(AlarmManager::class.java)
        val at = next(o.optInt("h"), o.optInt("m"))
        try { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c, o.optInt("id"))) } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c, o.optInt("id")))
        }
    }

    fun rescheduleAll(c: Context) = all(c).forEach { arm(c, it) }

    /** "16:22", "4:22 pm", "4.22" (no am/pm: the next time it comes, afternoon first for 1-11). */
    private fun parseTime(t0: String): Pair<Int, Int>? {
        val t = t0.lowercase(Locale.US).trim()
        val m = Regex("(\\d{1,2})\\s*[:.]\\s*(\\d{2})").find(t)
        var h: Int
        val min: Int
        if (m != null) { h = m.groupValues[1].toInt(); min = m.groupValues[2].toInt() }
        else { h = Regex("(\\d{1,2})").find(t)?.groupValues?.get(1)?.toInt() ?: return null; min = 0 }
        val pm = Regex("\\b(pm|p\\.m|shaam|sham|dopahar|raat)\\b").containsMatchIn(t)
        val am = Regex("\\b(am|a\\.m|subah|subha)\\b").containsMatchIn(t)
        if (pm && h < 12) h += 12
        if (am && h == 12) h = 0
        if (!pm && !am && h in 1..11) {
            // no am/pm said: take the one that comes next
            val now = Calendar.getInstance()
            val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
            if (h * 60 + min < nowMin && (h + 12) * 60 + min > nowMin) h += 12
        }
        if (h !in 0..23 || min !in 0..59) return null
        return h to min
    }

    /** Copies the picture the user attached into the gallery (Pictures/Ultron) so it is still there tomorrow. */
    private fun keepImage(c: Context, id: Int): Uri? {
        val src = Attachments.lastImageFile(c)
        if (!src.exists() || Build.VERSION.SDK_INT < 29) return null
        return try {
            val v = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "status_$id.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Ultron")
            }
            val uri = c.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return null
            c.contentResolver.openOutputStream(uri)?.use { out -> src.inputStream().use { it.copyTo(out) } }
            uri
        } catch (_: Exception) { null }
    }

    fun tool(c: Context, a: JSONObject): String {
        val list = all(c)
        val fmt = { o: JSONObject -> "#${o.optInt("id")} daily at %02d:%02d".format(o.optInt("h"), o.optInt("m")) + (o.optString("caption").takeIf { it.isNotBlank() }?.let { " (\"$it\")" } ?: "") }
        when (a.optString("action").lowercase()) {
            "list" -> return if (list.isEmpty()) "No daily WhatsApp status set." else list.joinToString("\n", transform = fmt)
            "cancel", "stop", "delete" -> {
                val id = a.optString("id").removePrefix("#").trim().toIntOrNull() ?: list.singleOrNull()?.optInt("id")
                    ?: return "Which one? " + list.joinToString("; ", transform = fmt)
                c.getSystemService(AlarmManager::class.java).cancel(pi(c, id))
                save(c, list.filter { it.optInt("id") != id })
                return "Daily status #$id stopped."
            }
        }
        if (Attachments.lastKind(c) != "image" || !Attachments.lastImageFile(c).exists())
            return "Attach the picture first (+ button), then tell me again."
        val id = (list.maxOfOrNull { it.optInt("id") } ?: 0) + 1
        val uri = keepImage(c, id) ?: return "Could not save the picture for the status."
        val caption = a.optString("caption").trim()
        val time = a.optString("time").trim()
        val daily = a.optString("action").lowercase() == "daily" || time.isNotBlank()
        if (!daily) return post(c, uri, caption)
        val (h, m) = parseTime(time) ?: return "At what time every day? (e.g. 16:22)"
        val o = JSONObject().put("id", id).put("uri", uri.toString()).put("h", h).put("m", m).put("caption", caption)
        save(c, list + o)
        arm(c, o)
        return "Done: this picture goes on your WhatsApp status every day at %02d:%02d (#%d). ".format(h, m, id) +
            "I unlock the phone, post it and lock it again. Say 'status #$id band karo' to stop. " +
            "Ask if he wants it posted right now too."
    }

    /** Alarm fired: post today's status, then set tomorrow's. */
    fun fire(c: Context, id: Int) {
        val o = all(c).firstOrNull { it.optInt("id") == id } ?: return
        arm(c, o)
        val r = post(c, Uri.parse(o.optString("uri")), o.optString("caption"))
        ChatLog.add(c, "jarvis", "WhatsApp status (#$id): $r")
        if (!r.startsWith("Posted")) Daily.notify(c, "WhatsApp status nahi laga", r)
    }

    private fun label(n: AccessibilityNodeInfo) = (n.text ?: n.contentDescription ?: "").toString().trim()

    private fun nodes(svc: JarvisAccessibilityService): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo, d: Int) {
            if (out.size > 500 || d > 35) return
            out.add(n); for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, d + 1) }
        }
        svc.rootInActiveWindow?.let { walk(it, 0) }
        return out
    }

    private fun click(n: AccessibilityNodeInfo): Boolean {
        var x: AccessibilityNodeInfo? = n; var hops = 0
        while (x != null && hops < 5) { if (x.isClickable && x.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true; x = x.parent; hops++ }
        return false
    }

    fun post(c: Context, uri: Uri, caption: String): String {
        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull {
            try { c.packageManager.getPackageInfo(it, 0); true } catch (_: Exception) { false }
        } ?: return "WhatsApp is not installed."
        val svc = JarvisAccessibilityService.instance ?: return "Screen control (Accessibility) is off, so I can't post the status."
        if (!Unlocker.ensureUnlocked(c, "posting your WhatsApp status")) return "Phone locked, status not posted (${Unlocker.lastReport})"
        if (Unlocker.justUnlocked()) Thread.sleep(900)
        try {
            c.startActivity(Intent(Intent.ACTION_SEND).setType("image/*").setPackage(pkg)
                .putExtra(Intent.EXTRA_STREAM, uri).apply { if (caption.isNotBlank()) putExtra(Intent.EXTRA_TEXT, caption) }
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            // 1) WhatsApp's "Send to" list: pick "My status"
            val status = Regex("(?i)^(my status|status|میرا اسٹیٹس|اسٹیٹس|my status \\(.*\\))$")
            var picked = false
            for (t in 0 until 20) {
                Thread.sleep(500)
                val n = nodes(svc).firstOrNull { it.isVisibleToUser && status.matches(label(it)) } ?: continue
                picked = click(n); if (picked) break
            }
            if (!picked) return "WhatsApp opened but I couldn't find 'My status' in the list; press it and Send yourself."
            // 2) Send in the list, 3) Send on the preview (with caption)
            var presses = 0
            for (t in 0 until 24) {
                Thread.sleep(600)
                if (svc.clickWhatsAppSend()) {
                    presses++
                    Thread.sleep(1500)
                    val stillPreview = nodes(svc).any { it.isVisibleToUser && (it.viewIdResourceName?.endsWith("send") == true || label(it).equals("Send", true)) }
                    if (presses >= 2 || !stillPreview) return "Posted on your WhatsApp status."
                }
            }
            return if (presses > 0) "Posted on your WhatsApp status (please check once)." else "Picked 'My status' but couldn't press Send."
        } catch (e: Exception) {
            return "Status not posted: ${e.message}"
        } finally {
            Unlocker.relockIfWeUnlocked()
        }
    }
}
