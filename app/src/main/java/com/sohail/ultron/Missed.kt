package com.sohail.ultron

import android.Manifest
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CallLog
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Missed calls: send the caller a WhatsApp ("busy hoon, thori der mein call karta hoon"), then remind the
 * user if they still haven't called back after a while.
 */
object Missed {
    private fun sp(c: Context) = c.getSharedPreferences("jarvis_callbacks", Context.MODE_PRIVATE)

    private fun load(c: Context): MutableList<JSONObject> {
        val a = try { JSONArray(sp(c).getString("list", "[]")) } catch (_: Exception) { JSONArray() }
        return (0 until a.length()).map { a.getJSONObject(it) }.toMutableList()
    }

    private fun save(c: Context, items: List<JSONObject>) {
        val a = JSONArray()
        items.takeLast(100).forEach { a.put(it) }
        sp(c).edit().putString("list", a.toString()).apply()
    }

    private fun canReadLog(c: Context) =
        c.checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    private fun last10(n: String) = n.filter { it.isDigit() }.takeLast(10)

    /** Name and number of the most recent missed call (last 2 days), for "us ko call back kar do". */
    fun lastMissed(c: Context): Pair<String, String>? {
        if (!canReadLog(c)) return null
        return try {
            c.contentResolver.query(
                CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME),
                "${CallLog.Calls.TYPE} = ? AND ${CallLog.Calls.DATE} > ?",
                arrayOf(CallLog.Calls.MISSED_TYPE.toString(), (System.currentTimeMillis() - 2 * 86_400_000L).toString()),
                "${CallLog.Calls.DATE} DESC"
            )?.use {
                if (!it.moveToFirst()) return null
                val num = it.getString(0) ?: return null
                (it.getString(1)?.takeIf { n -> n.isNotBlank() } ?: num) to num
            }
        } catch (_: Exception) { null }
    }

    /** Called a moment after the phone stops ringing without being answered. */
    fun onMissed(c: Context) {
        if (!Prefs.missedReply(c) && Prefs.callbackRemindMin(c) <= 0) return
        if (!canReadLog(c)) return
        Thread {
            try {
                Thread.sleep(2500) // let the call log catch up
                val cur = c.contentResolver.query(
                    CallLog.Calls.CONTENT_URI,
                    arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.DATE),
                    "${CallLog.Calls.TYPE} = ? AND ${CallLog.Calls.DATE} > ?",
                    arrayOf(CallLog.Calls.MISSED_TYPE.toString(), (System.currentTimeMillis() - 120_000).toString()),
                    "${CallLog.Calls.DATE} DESC"
                ) ?: return@Thread
                val (number, name, date) = cur.use {
                    if (!it.moveToFirst()) return@Thread
                    Triple(it.getString(0) ?: "", it.getString(1), it.getLong(2))
                }
                if (number.filter { it.isDigit() }.length < 7) return@Thread // private / unknown number
                if (Prefs.missedOnlyContacts(c) && name.isNullOrBlank()) return@Thread
                val items = load(c)
                // the same person calling several times: one entry
                if (items.any { last10(it.optString("number")) == last10(number) && !it.optBoolean("done") &&
                        System.currentTimeMillis() - it.optLong("time") < 3 * 3600_000 }) return@Thread
                val id = sp(c).getInt("next", 1).also { sp(c).edit().putInt("next", it + 1).apply() }
                val who = name?.takeIf { it.isNotBlank() } ?: number
                val o = JSONObject().put("id", id).put("number", number).put("name", who).put("time", date)
                    .put("msg", false).put("done", false)
                items.add(o)
                save(c, items)
                ChatLog.add(c, "jarvis", "📞 Missed call: $who (${SimpleDateFormat("h:mm a", Locale.US).format(Date(date))})")
                WorkLog.add(c, "missed", who)
                if (Prefs.missedReply(c)) sendMessageNowOrLater(c)
                val mins = Prefs.callbackRemindMin(c)
                if (mins > 0) {
                    scheduleCheck(c, id, System.currentTimeMillis() + mins * 60_000L)
                    scheduleCheck(c, id + 100000, System.currentTimeMillis() + mins * 3 * 60_000L)
                }
            } catch (_: Exception) {
            }
        }.start()
    }

    private fun message(c: Context): String {
        val me = Prefs.userName(c)
        return Prefs.missedMsg(c).ifBlank {
            "Assalam o Alaikum! Main abhi busy hoon, thori der mein aap ko call karta hoon." + (if (me.isNotBlank()) " — $me" else "")
        }
    }

    private fun unlocked(c: Context): Boolean {
        val km = c.getSystemService(KeyguardManager::class.java)
        val pm = c.getSystemService(android.os.PowerManager::class.java)
        return pm?.isInteractive == true && km?.isKeyguardLocked == false
    }

    /** Plain SMS: works even when the phone is locked or the caller has no WhatsApp. */
    private fun sms(c: Context, number: String, text: String): String {
        if (c.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) return "SMS permission is off"
        return try {
            val sm = if (android.os.Build.VERSION.SDK_INT >= 31) c.getSystemService(android.telephony.SmsManager::class.java)
            else @Suppress("DEPRECATION") android.telephony.SmsManager.getDefault()
            sm.sendMultipartTextMessage(number, null, sm.divideMessage(text), null, null)
            "Sent by SMS"
        } catch (e: Exception) {
            "SMS failed: ${e.message}"
        }
    }

    /** Sends the "busy" message to every missed caller that hasn't had it yet: WhatsApp, or SMS if that can't be done. */
    fun sendMessageNowOrLater(c: Context) {
        if (load(c).none { !it.optBoolean("msg") && !it.optBoolean("done") }) return
        // Locked and Jarvis can't unlock itself: don't keep the caller waiting, send an SMS right away.
        if (!unlocked(c) && !Prefs.autoUnlock(c)) {
            val items = load(c)
            for (o in items) {
                if (o.optBoolean("msg") || o.optBoolean("done")) continue
                if (System.currentTimeMillis() - o.optLong("time") > 6 * 3600_000) { o.put("msg", true); continue }
                val r = sms(c, o.optString("number"), message(c))
                o.put("msg", true); o.put("msgResult", r)
                ChatLog.add(c, "jarvis", "📩 ${o.optString("name")} ko SMS: $r")
            }
            save(c, items)
            return
        }
        val items = load(c)
        var changed = false
        for (o in items) {
            if (o.optBoolean("msg") || o.optBoolean("done")) continue
            if (System.currentTimeMillis() - o.optLong("time") > 6 * 3600_000) { o.put("msg", true); changed = true; continue }
            var r = WhatsAppSend.sendText(c, o.optString("number"), message(c))
            if (r.startsWith("The phone is locked")) break // try again when the phone is unlocked
            if (!r.startsWith("Sent")) r = sms(c, o.optString("number"), message(c)) // not on WhatsApp etc.
            o.put("msg", true)
            o.put("msgResult", r)
            changed = true
            ChatLog.add(c, "jarvis", "📩 ${o.optString("name")} ko WhatsApp: ${r}")
        }
        if (changed) save(c, items)
    }

    private fun pi(c: Context, id: Int) = PendingIntent.getBroadcast(
        c, 12000 + id, Intent(c, DailyReceiver::class.java).setAction(DailyReceiver.CALLBACK).putExtra("id", id % 100000),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun scheduleCheck(c: Context, id: Int, at: Long) {
        val am = c.getSystemService(AlarmManager::class.java)
        try { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c, id)) } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c, id))
        }
    }

    /** Did the user talk to this number (call back, or answer when they called again) after `since`? */
    private fun talked(c: Context, number: String, since: Long): Boolean {
        if (!canReadLog(c)) return false
        c.contentResolver.query(
            CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DURATION),
            "${CallLog.Calls.DATE} > ?", arrayOf(since.toString()), null
        )?.use {
            while (it.moveToNext()) {
                val t = it.getInt(1)
                if (last10(it.getString(0) ?: "") == last10(number) &&
                    (t == CallLog.Calls.OUTGOING_TYPE || (t == CallLog.Calls.INCOMING_TYPE && it.getLong(2) > 0))
                ) return true
            }
        }
        return false
    }

    /** The reminder: "Sir, Ali ki call aayi thi, maine message kar diya tha, lekin aap ne abhi tak call nahi ki." */
    fun check(c: Context, id: Int) {
        val items = load(c)
        val o = items.firstOrNull { it.optInt("id") == id } ?: return
        if (o.optBoolean("done")) return
        if (talked(c, o.optString("number"), o.optLong("time"))) {
            o.put("done", true); save(c, items); return
        }
        val who = o.optString("name")
        val at = SimpleDateFormat("h:mm a", Locale.US).format(Date(o.optLong("time")))
        val res = o.optString("msgResult")
        val sent = res.startsWith("Sent")
        val text = "$who ki call $at par aayi thi" + (if (sent) ", maine unhe ${if ("SMS" in res) "SMS" else "WhatsApp"} par message kar diya tha" else "") +
            ", lekin aap ne abhi tak call back nahi kiya."
        ChatLog.add(c, "jarvis", "⏰ $text")
        val call = PendingIntent.getActivity(
            c, 13000 + id, Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:" + o.optString("number"))),
            PendingIntent.FLAG_IMMUTABLE
        )
        Daily.notify(c, "Call back: $who", "$text Tap to call.", call)
        try {
            val v = Voice(c)
            v.init()
            v.speakAndWait("Sir, $text")
            v.shutdown()
        } catch (_: Exception) {
        }
    }

    /** For the "missed_calls" tool. */
    fun list(c: Context): String {
        val items = load(c).filter { System.currentTimeMillis() - it.optLong("time") < 24 * 3600_000 }
        if (items.isEmpty()) return "No missed calls in the last 24 hours (or call log permission is off)."
        return items.joinToString("\n") {
            val called = it.optBoolean("done") || talked(c, it.optString("number"), it.optLong("time"))
            "${it.optString("name")} at ${SimpleDateFormat("h:mm a", Locale.US).format(Date(it.optLong("time")))}" +
                (if (it.optString("msgResult").startsWith("Sent")) (if ("SMS" in it.optString("msgResult")) ", SMS sent" else ", WhatsApp sent") else "") +
                (if (called) ", called back" else ", NOT called back yet")
        }
    }
}
