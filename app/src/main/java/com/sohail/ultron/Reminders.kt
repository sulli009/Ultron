package com.sohail.ultron

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Voice reminders: saved on the phone, fired by AlarmManager, spoken out loud and shown as a notification. */
object Reminders {
    class Item(val id: Int, val at: Long, val text: String)

    private const val CHANNEL = "jarvis_reminders"

    private fun sp(c: Context) = c.getSharedPreferences("jarvis_reminders", Context.MODE_PRIVATE)

    fun all(c: Context): List<Item> {
        val arr = try {
            JSONArray(sp(c).getString("list", "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
        val out = ArrayList<Item>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(Item(o.optInt("id"), o.optLong("at"), o.optString("text")))
        }
        return out.sortedBy { it.at }
    }

    private fun saveAll(c: Context, items: List<Item>) {
        val arr = JSONArray()
        for (r in items) arr.put(JSONObject().put("id", r.id).put("at", r.at).put("text", r.text))
        sp(c).edit().putString("list", arr.toString()).apply()
    }

    fun add(c: Context, at: Long, text: String): Item {
        val id = sp(c).getInt("next", 1)
        sp(c).edit().putInt("next", id + 1).apply()
        val item = Item(id, at, text)
        saveAll(c, all(c) + item)
        schedule(c, item)
        return item
    }

    fun remove(c: Context, id: Int): Boolean {
        val list = all(c)
        val hit = list.firstOrNull { it.id == id } ?: return false
        cancel(c, hit)
        saveAll(c, list.filter { it.id != id })
        return true
    }

    fun clear(c: Context) {
        for (r in all(c)) cancel(c, r)
        saveAll(c, emptyList())
    }

    private fun pending(c: Context, r: Item): PendingIntent {
        val i = Intent(c, ReminderReceiver::class.java)
            .setAction("com.sohail.ultron.REMINDER")
            .putExtra("id", r.id)
            .putExtra("text", r.text)
        return PendingIntent.getBroadcast(
            c, r.id, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun schedule(c: Context, r: Item) {
        val am = c.getSystemService(AlarmManager::class.java)
        val pi = pending(c, r)
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, pi)
            }
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, pi)
        }
    }

    private fun cancel(c: Context, r: Item) {
        try {
            c.getSystemService(AlarmManager::class.java).cancel(pending(c, r))
        } catch (_: Exception) {
        }
    }

    /** After a restart Android forgets alarms, so set them again. Missed ones fire straight away. */
    fun rescheduleAll(c: Context) {
        val now = System.currentTimeMillis()
        for (r in all(c)) schedule(c, if (r.at < now) Item(r.id, now + 5_000, r.text) else r)
    }

    fun describe(r: Item): String =
        "#${r.id} " + SimpleDateFormat("EEE d MMM, h:mm a", Locale.US).format(Date(r.at)) + " — ${r.text}"

    fun notify(c: Context, id: Int, text: String) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Ultron reminders", NotificationManager.IMPORTANCE_HIGH)
        )
        val open = PendingIntent.getActivity(
            c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(c, CHANNEL)
            .setContentTitle("⏰ Ultron reminder")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            nm.notify(1000 + id, n)
        } catch (_: SecurityException) {
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = context.applicationContext
        val action = intent.action ?: ""
        if (action == Intent.ACTION_BOOT_COMPLETED || action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            Reminders.rescheduleAll(c)
            WakeAlarm.rescheduleAll(c)
            JarvisCall.rescheduleAll(c)
            WaStatus.rescheduleAll(c)
            AutoCall.rescheduleAll(c)
            ScheduledMsg.rescheduleAll(c)
            Daily.arm(c)
            return
        }
        val id = intent.getIntExtra("id", 0)
        val text = intent.getStringExtra("text") ?: "Reminder"
        Reminders.remove(c, id)
        Reminders.notify(c, id, text)
        ChatLog.add(c, "jarvis", "⏰ Reminder: $text")
        if (Prefs.reminderCall(c) && !text.startsWith("🕌")) {
            // Ultron calls you; pick up and he tells you the reminder
            JarvisCall.ring(c, "Reminder: $text")
            return
        }

        val done = goAsync()
        Thread {
            try {
                val name = Prefs.userName(c)
                val v = Voice(c)
                v.init()
                v.speakAndWait((if (name.isNotBlank()) "$name, " else "") + "reminder: $text")
                v.shutdown()
            } catch (_: Exception) {
            } finally {
                done.finish()
            }
        }.start()
    }
}
