package com.sohail.ultron

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// ============================================================================ small JSON list store

private class Store(private val ctx: Context, private val file: String) {
    private fun sp() = ctx.getSharedPreferences(file, Context.MODE_PRIVATE)
    fun load(): JSONArray = try { JSONArray(sp().getString("list", "[]")) } catch (_: Exception) { JSONArray() }
    fun save(a: JSONArray) = sp().edit().putString("list", a.toString()).apply()
    fun nextId(): Int { val id = sp().getInt("next", 1); sp().edit().putInt("next", id + 1).apply(); return id }
    fun list(): List<JSONObject> { val a = load(); return (0 until a.length()).map { a.getJSONObject(it) } }
    fun put(items: List<JSONObject>) { val a = JSONArray(); items.forEach { a.put(it) }; save(a) }
}

private val dayFmt get() = SimpleDateFormat("yyyy-MM-dd", Locale.US)
private val showFmt get() = SimpleDateFormat("EEE d MMM, h:mm a", Locale.US)

/** "in 30 minutes", "2026-11-17 10:00" or "10:00" (next time it comes) -> millis. */
fun parseWhen(whenText: String, inMinutes: String): Long? {
    inMinutes.trim().toDoubleOrNull()?.let { return System.currentTimeMillis() + (it * 60_000).toLong() }
    val w = whenText.trim().replace("T", " ")
    if (w.isBlank()) return null
    for (f in listOf("yyyy-MM-dd HH:mm", "yyyy-MM-dd HH:mm:ss", "HH:mm")) {
        try {
            val d = SimpleDateFormat(f, Locale.US).apply { isLenient = false }.parse(w) ?: continue
            if (f == "HH:mm") {
                val now = Calendar.getInstance()
                val cal = Calendar.getInstance().apply {
                    time = d
                    set(now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH))
                }
                if (cal.before(now)) cal.add(Calendar.DAY_OF_MONTH, 1)
                return cal.timeInMillis
            }
            return d.time
        } catch (_: Exception) {
        }
    }
    return null
}

// ============================================================================ work log (daily report)

object WorkLog {
    fun add(ctx: Context, kind: String, text: String) {
        val s = Store(ctx, "jarvis_worklog")
        val items = s.list().takeLast(500) + JSONObject()
            .put("day", dayFmt.format(Date())).put("time", SimpleDateFormat("h:mm a", Locale.US).format(Date()))
            .put("kind", kind).put("text", text)
        s.put(items)
    }

    fun today(ctx: Context): List<JSONObject> {
        val d = dayFmt.format(Date())
        return Store(ctx, "jarvis_worklog").list().filter { it.optString("day") == d }
    }

    fun report(ctx: Context): String {
        val t = today(ctx)
        val sched = t.filter { it.optString("kind") == "schedule" }
        val leadsNew = t.filter { it.optString("kind") == "lead" }
        val due = Leads.dueToday(ctx)
        val sb = StringBuilder("Today's work report:\n")
        sb.append("Schedules sent/made: ${sched.size}\n")
        sched.forEach { sb.append("- ${it.optString("time")}: ${it.optString("text")}\n") }
        sb.append("New leads: ${leadsNew.size}\n")
        leadsNew.forEach { sb.append("- ${it.optString("text")}\n") }
        sb.append("Follow-ups due today: ${due.size}\n")
        due.forEach { sb.append("- ${Leads.describe(it)}\n") }
        return sb.toString().trim()
    }
}

// ============================================================================ customer leads

object Leads {
    private fun store(ctx: Context) = Store(ctx, "jarvis_leads")

    fun describe(o: JSONObject): String {
        val f = o.optLong("follow")
        return "#${o.optInt("id")} ${o.optString("name")}" +
            (if (o.optString("phone").isNotBlank()) " (${o.optString("phone")})" else "") +
            (if (o.optString("car").isNotBlank()) ", ${o.optString("car")}" else "") +
            (if (o.optString("note").isNotBlank()) ", ${o.optString("note")}" else "") +
            (if (f > 0) ", follow-up ${showFmt.format(Date(f))}" else "") +
            ", status ${o.optString("status", "open")}"
    }

    fun dueToday(ctx: Context): List<JSONObject> {
        val end = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59) }.timeInMillis
        return store(ctx).list().filter { it.optString("status", "open") == "open" && it.optLong("follow") in 1..end }
    }

    fun tool(ctx: Context, a: JSONObject): String {
        val s = store(ctx)
        val items = s.list().toMutableList()
        val action = a.optString("action", "add").lowercase(Locale.ROOT)
        fun find(): JSONObject? {
            val id = a.optString("id").removePrefix("#").trim().toIntOrNull()
            if (id != null) return items.firstOrNull { it.optInt("id") == id }
            val n = a.optString("name").trim().lowercase(Locale.ROOT)
            return if (n.isBlank()) null else items.lastOrNull { it.optString("name").lowercase(Locale.ROOT).contains(n) }
        }
        when (action) {
            "list" -> {
                val filter = a.optString("status").lowercase(Locale.ROOT)
                val shown = items.filter { filter.isBlank() || it.optString("status", "open") == filter }
                return if (shown.isEmpty()) "No leads." else shown.takeLast(30).joinToString("\n") { describe(it) }
            }
            "due", "today" -> {
                val d = dueToday(ctx)
                return if (d.isEmpty()) "No follow-ups due today." else d.joinToString("\n") { describe(it) }
            }
            "update", "won", "lost", "done", "delete" -> {
                val o = find() ?: return "Which lead? Give its number or name."
                if (action == "delete") {
                    s.put(items.filter { it !== o }); return "Lead deleted."
                }
                o.put("touch", System.currentTimeMillis())
                if (action == "won" || action == "lost" || action == "done") o.put("status", if (action == "done") "closed" else action)
                if (a.optString("status").isNotBlank()) o.put("status", a.optString("status"))
                for (k in listOf("phone", "car", "note")) if (a.optString(k).isNotBlank()) o.put(k, a.optString(k))
                val at = parseWhen(a.optString("follow_up"), a.optString("in_minutes"))
                if (at != null) {
                    o.put("follow", at)
                    Reminders.add(ctx, at, "Follow-up: ${o.optString("name")} ko call karo" +
                        (if (o.optString("car").isNotBlank()) " (${o.optString("car")})" else ""))
                }
                s.put(items)
                return "Updated: " + describe(o)
            }
        }
        val name = a.optString("name").trim().ifBlank { return "Give the customer's name." }
        val o = JSONObject().put("id", s.nextId()).put("name", name).put("phone", a.optString("phone").trim())
            .put("car", a.optString("car").trim()).put("note", a.optString("note").trim()).put("status", "open")
            .put("created", System.currentTimeMillis()).put("touch", System.currentTimeMillis())
        val at = parseWhen(a.optString("follow_up"), a.optString("in_minutes"))
        if (at != null) {
            o.put("follow", at)
            Reminders.add(ctx, at, "Follow-up: $name ko call karo" + (if (o.optString("car").isNotBlank()) " (${o.optString("car")})" else ""))
        }
        s.put(items + o)
        WorkLog.add(ctx, "lead", "$name" + (if (o.optString("car").isNotBlank()) " - ${o.optString("car")}" else ""))
        return "Lead saved: " + describe(o)
    }
}

// ============================================================================ VIP contacts

object Vip {
    fun list(ctx: Context): List<String> =
        Prefs.vipContacts(ctx).split(",").map { it.trim() }.filter { it.isNotEmpty() }

    /** Empty list = everyone is announced. */
    fun allowed(ctx: Context, title: String): Boolean {
        val l = list(ctx)
        if (l.isEmpty()) return true
        val t = title.lowercase(Locale.ROOT)
        return l.any { t.contains(it.lowercase(Locale.ROOT)) }
    }

    fun tool(ctx: Context, a: JSONObject): String {
        val names = list(ctx).toMutableList()
        val who = a.optString("name").trim()
        when (a.optString("action", "list").lowercase(Locale.ROOT)) {
            "add" -> { if (who.isBlank()) return "Whose name?"; if (names.none { it.equals(who, true) }) names.add(who) }
            "remove", "delete" -> names.removeAll { it.equals(who, true) }
            "clear" -> names.clear()
            else -> return if (names.isEmpty()) "No important contacts set: every WhatsApp message is announced." else
                "Important contacts (only these are announced): " + names.joinToString(", ")
        }
        Prefs.setVipContacts(ctx, names.joinToString(", "))
        return if (names.isEmpty()) "Important list is empty, so every message will be announced." else
            "Only these will be announced now: " + names.joinToString(", ") + ". (Turn on 'Announce new WhatsApp messages' too.)"
    }
}

// ============================================================================ WhatsApp text sending

object WhatsAppSend {
    fun pkg(ctx: Context): String? = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull {
        try { ctx.packageManager.getPackageInfo(it, 0); true } catch (_: Exception) { false }
    }

    /** Opens the chat with the text typed in and presses Send. Needs the phone unlocked. */
    fun sendText(ctx: Context, who: String, text: String): String {
        CarSchedule.whichContact(ctx, who)?.let { return it }
        val phone = CarSchedule.phoneFor(ctx, who) ?: return "No phone number found for $who."
        val name = CarSchedule.contactName(ctx, who)
        val p = pkg(ctx) ?: return "WhatsApp is not installed."
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            setPackage(p)
            putExtra(Intent.EXTRA_TEXT, text)
            putExtra("jid", "$phone@s.whatsapp.net")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (!Unlocker.ensureUnlocked(ctx, "WhatsApp to $who")) return "The phone is locked, so it was not sent (${Unlocker.lastReport})"
        try { ctx.startActivity(i) } catch (e: Exception) { Unlocker.relockIfWeUnlocked(); return "WhatsApp could not be opened." }
        val svc = JarvisAccessibilityService.instance ?: return "Chat is open with the message; press Send (screen control is off)."
        try {
            for (t in 0 until 16) {
                Thread.sleep(500)
                if (svc.clickWhatsAppSend()) { Thread.sleep(1000); return "Sent to $name on WhatsApp: \"${text.take(200)}\". Tell the user the contact name you sent it to." }
            }
            return "Chat is open with the message but I could not press Send."
        } finally {
            Unlocker.relockIfWeUnlocked()
        }
    }
}

object ScheduledMsg {
    private fun store(ctx: Context) = Store(ctx, "jarvis_sched_msgs")

    private fun pi(ctx: Context, id: Int) = PendingIntent.getBroadcast(
        ctx, 9000 + id, Intent(ctx, DailyReceiver::class.java).setAction(DailyReceiver.SEND_MSG).putExtra("id", id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun schedule(ctx: Context, id: Int, at: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        try { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx, id)) } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx, id))
        }
    }

    fun rescheduleAll(ctx: Context) {
        for (o in store(ctx).list()) schedule(ctx, o.optInt("id"), maxOf(o.optLong("at"), System.currentTimeMillis() + 10_000))
    }

    fun tool(ctx: Context, a: JSONObject): String {
        val s = store(ctx)
        when (a.optString("action", "add").lowercase(Locale.ROOT)) {
            "list" -> return s.list().joinToString("\n") {
                "#${it.optInt("id")} ${showFmt.format(Date(it.optLong("at")))} to ${it.optString("to")}: ${it.optString("text")}"
            }.ifBlank { "No scheduled WhatsApp messages." }
            "delete", "cancel" -> {
                val id = a.optString("id").removePrefix("#").trim().toIntOrNull() ?: return "Which message number?"
                ctx.getSystemService(AlarmManager::class.java).cancel(pi(ctx, id))
                s.put(s.list().filter { it.optInt("id") != id })
                return "Scheduled message #$id cancelled."
            }
        }
        val to = a.optString("to").trim().ifBlank { return "Who should get the message?" }
        val text = a.optString("text").trim().ifBlank { return "What should the message say?" }
        CarSchedule.whichContact(ctx, to)?.let { return it }
        if (CarSchedule.phoneFor(ctx, to) == null) return "I could not find a number for $to."
        val at = parseWhen(a.optString("when"), a.optString("in_minutes"))
        if (at == null || at <= System.currentTimeMillis() + 30_000) return WhatsAppSend.sendText(ctx, to, text)
        val id = s.nextId()
        s.put(s.list() + JSONObject().put("id", id).put("at", at).put("to", to).put("text", text))
        schedule(ctx, id, at)
        return "WhatsApp to $to scheduled for ${showFmt.format(Date(at))}: \"$text\". The phone should be unlocked then so I can press Send."
    }

    fun fire(ctx: Context, id: Int) {
        val s = store(ctx)
        val o = s.list().firstOrNull { it.optInt("id") == id } ?: return
        s.put(s.list().filter { it.optInt("id") != id })
        val result = WhatsAppSend.sendText(ctx, o.optString("to"), o.optString("text"))
        ChatLog.add(ctx, "jarvis", "Scheduled WhatsApp to ${o.optString("to")}: $result")
        if (!result.startsWith("Sent")) {
            val phone = CarSchedule.phoneFor(ctx, o.optString("to")) ?: ""
            val open = PendingIntent.getActivity(
                ctx, 9500 + id,
                Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$phone?text=" + URLEncoder.encode(o.optString("text"), "UTF-8"))),
                PendingIntent.FLAG_IMMUTABLE
            )
            Daily.notify(ctx, "WhatsApp to ${o.optString("to")} is ready", "Tap to send: ${o.optString("text")}", open)
        }
    }
}

// ============================================================================ prayer times

object Prayer {
    private val names = listOf("Fajr", "Dhuhr", "Asr", "Maghrib", "Isha")

    /** Free times from aladhan.com: Karachi method, Hanafi Asr. */
    fun times(ctx: Context, cityArg: String = ""): Map<String, String>? {
        val city = cityArg.ifBlank { Prefs.homeCity(ctx) }
        return try {
            val c = URL(
                "https://api.aladhan.com/v1/timingsByCity?country=Pakistan&method=1&school=1&city=" +
                    URLEncoder.encode(city, "UTF-8")
            ).openConnection() as HttpURLConnection
            c.connectTimeout = 10000
            c.readTimeout = 15000
            val t = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                .getJSONObject("data").getJSONObject("timings")
            names.associateWith { t.optString(it).take(5) }
        } catch (_: Exception) {
            null
        }
    }

    fun tool(ctx: Context, a: JSONObject): String {
        when (a.optString("action").lowercase(Locale.US)) {
            "on" -> {
                Prefs.setNamazReminders(ctx, true)
                if (a.has("minutes_before")) Prefs.setNamazBefore(ctx, a.optInt("minutes_before", 10))
                ctx.getSharedPreferences("jarvis_prayer", Context.MODE_PRIVATE).edit().remove("day").apply()
                Daily.arm(ctx)
                return "Namaz reminders ON: ${Prefs.namazBefore(ctx)} minutes before and at each prayer time " +
                    "(${Prefs.homeCity(ctx)}); on Friday a Jumma reminder too."
            }
            "off" -> {
                Prefs.setNamazReminders(ctx, false)
                Reminders.all(ctx).filter { it.text.startsWith("🕌") }.forEach { Reminders.remove(ctx, it.id) }
                Daily.arm(ctx)
                return "Namaz reminders OFF."
            }
        }
        val t = times(ctx, a.optString("city")) ?: return "Prayer times are not available right now (no internet?)."
        return "Prayer times today in ${a.optString("city").ifBlank { Prefs.homeCity(ctx) }}: " +
            t.entries.joinToString(", ") { "${it.key} ${it.value}" } + " (Karachi method, Hanafi Asr)."
    }

    /** Puts today's remaining prayers in as spoken reminders. Runs once a day just after midnight. */
    fun scheduleToday(ctx: Context) {
        if (!Prefs.namazReminders(ctx)) return
        val day = dayFmt.format(Date())
        val sp = ctx.getSharedPreferences("jarvis_prayer", Context.MODE_PRIVATE)
        if (sp.getString("day", "") == day) return
        val t = times(ctx) ?: return
        val friday = Calendar.getInstance().get(Calendar.DAY_OF_WEEK) == Calendar.FRIDAY
        val before = Prefs.namazBefore(ctx)
        val now = System.currentTimeMillis()
        for ((n0, hm) in t) {
            val at = parseWhen("$day $hm", "") ?: continue
            val n = if (friday && n0 == "Dhuhr") "Jumma" else n0
            if (friday && n0 == "Dhuhr" && at - 45 * 60_000L > now)
                Reminders.add(ctx, at - 45 * 60_000L, "🕌 Aaj Jumma hai, Jumma ki tayyari kar lein (ghusl, masjid jaane ka waqt)")
            if (before > 0 && at - before * 60_000L > now)
                Reminders.add(ctx, at - before * 60_000L, "🕌 $n ki namaz mein $before minute baqi hain")
            if (at > now) Reminders.add(ctx, at, "🕌 $n ki namaz ka waqt ho gaya")
        }
        sp.edit().putString("day", day).apply()
    }
}

// ============================================================================ daily jobs + receiver

object Daily {
    private const val CHANNEL = "jarvis_daily"

    private fun pi(ctx: Context, action: String) = PendingIntent.getBroadcast(
        ctx, action.hashCode(), Intent(ctx, DailyReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun nextAt(h: Int, m: Int): Long {
        val c = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0) }
        if (c.timeInMillis <= System.currentTimeMillis()) c.add(Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }

    /** (Re)arms the daily evening report and the after-midnight prayer refresh. Safe to call often. */
    fun arm(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.cancel(pi(ctx, DailyReceiver.REPORT))
        if (Prefs.dailyReport(ctx)) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextAt(19, 0), pi(ctx, DailyReceiver.REPORT))
        am.cancel(pi(ctx, DailyReceiver.MORNING))
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextAt(10, 30), pi(ctx, DailyReceiver.MORNING))
        am.cancel(pi(ctx, DailyReceiver.MONTH))
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextAt(21, 0), pi(ctx, DailyReceiver.MONTH))
        am.cancel(pi(ctx, DailyReceiver.PRAYER))
        if (Prefs.namazReminders(ctx)) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextAt(0, 10), pi(ctx, DailyReceiver.PRAYER))
            Thread { Prayer.scheduleToday(ctx) }.start()
        }
    }

    fun notify(ctx: Context, title: String, text: String, tap: PendingIntent? = null) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Jarvis daily", NotificationManager.IMPORTANCE_DEFAULT))
        val n = Notification.Builder(ctx, CHANNEL)
            .setContentTitle(title)
            .setContentText(text.lineSequence().firstOrNull() ?: text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(tap ?: PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build()
        try { nm.notify(title.hashCode(), n) } catch (_: SecurityException) {}
    }
}

class DailyReceiver : BroadcastReceiver() {
    companion object {
        const val REPORT = "com.sohail.ultron.DAILY_REPORT"
        const val PRAYER = "com.sohail.ultron.DAILY_PRAYER"
        const val SEND_MSG = "com.sohail.ultron.SEND_MSG"
        const val CALLBACK = "com.sohail.ultron.CALLBACK"
        const val NUDGE_SEND = "com.sohail.ultron.NUDGE_SEND"
        const val MORNING = "com.sohail.ultron.MORNING"
        const val MONTH = "com.sohail.ultron.MONTH_EXPENSES"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val c = context.applicationContext
        val done = goAsync()
        Thread {
            try {
                when (intent.action) {
                    REPORT -> {
                        val r = WorkLog.report(c)
                        val wa = WaLog.summary(c)
                        Daily.notify(c, "Aaj ki report", r.removePrefix("Today's work report:\n") + "\n\nWhatsApp:\n" + wa)
                        ChatLog.add(c, "jarvis", r)
                        ChatLog.add(c, "jarvis", "💬 Aaj ka WhatsApp khulasa:\n$wa")
                    }
                    PRAYER -> Prayer.scheduleToday(c)
                    MONTH -> {
                        Daily.arm(c)
                        Expenses.monthEndNote(c)?.let { s ->
                            Daily.notify(c, "Mahine ka kharcha", s)
                            ChatLog.add(c, "jarvis", "💰 $s")
                            try { val v = Voice(c); v.init(); v.speakAndWait("Sir, is mahine ka kharcha: " + s.lineSequence().first()); v.shutdown() } catch (_: Exception) {}
                        }
                    }
                    SEND_MSG -> ScheduledMsg.fire(c, intent.getIntExtra("id", 0))
                    WaStatus.ACTION -> WaStatus.fire(c, intent.getIntExtra("id", 0))
                    CALLBACK -> Missed.check(c, intent.getIntExtra("id", 0))
                    NUDGE_SEND -> LeadNudge.send(c, intent.getStringExtra("to") ?: "", intent.getStringExtra("text") ?: "")
                    MORNING -> {
                        LeadNudge.run(c)
                        val dow = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
                        if (dow == Calendar.MONDAY) PriceWatch.weekly(c)
                        Backup.weekly(c)
                    }
                }
                Daily.arm(c)
            } catch (_: Exception) {
            } finally {
                done.finish()
            }
        }.start()
    }
}
