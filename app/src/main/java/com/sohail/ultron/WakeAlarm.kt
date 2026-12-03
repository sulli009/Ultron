package com.sohail.ultron

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Ultron's own wake-up alarm. It rings until you press Stop. If you don't stop it within N minutes,
 * Ultron calls the person you chose (e.g. "agar 8 baje alarm band na karun to wife ko call kar dena").
 */
object WakeAlarm {
    class Item(
        val id: Int, val at: Long, val label: String, val callName: String,
        val callNumber: String, val afterMin: Int, val daily: Boolean
    )

    private const val CHANNEL = "jarvis_wake_alarm"
    const val ACTION_FIRE = "com.sohail.ultron.WAKE_FIRE"
    const val ACTION_CHECK = "com.sohail.ultron.WAKE_CHECK"
    const val ACTION_STOP = "com.sohail.ultron.WAKE_STOP"

    private fun sp(c: Context) = c.getSharedPreferences("jarvis_wake", Context.MODE_PRIVATE)

    fun all(c: Context): List<Item> {
        val arr = try { JSONArray(sp(c).getString("list", "[]")) } catch (_: Exception) { JSONArray() }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            Item(
                o.optInt("id"), o.optLong("at"), o.optString("label"), o.optString("callName"),
                o.optString("callNumber"), o.optInt("after", 10), o.optBoolean("daily")
            )
        }.sortedBy { it.at }
    }

    private fun saveAll(c: Context, items: List<Item>) {
        val arr = JSONArray()
        for (r in items) arr.put(
            JSONObject().put("id", r.id).put("at", r.at).put("label", r.label).put("callName", r.callName)
                .put("callNumber", r.callNumber).put("after", r.afterMin).put("daily", r.daily)
        )
        sp(c).edit().putString("list", arr.toString()).apply()
    }

    fun get(c: Context, id: Int) = all(c).firstOrNull { it.id == id }

    private fun lookup(c: Context, who: String): Pair<String, String>? {
        val digits = who.filter { it.isDigit() || it == '+' }
        if (digits.count { it.isDigit() } >= 10) return who to digits
        if (c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        c.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?", arrayOf("%$who%"), null
        )?.use { if (it.moveToFirst()) return (it.getString(0) ?: who) to (it.getString(1) ?: "") }
        return null
    }

    private fun describe(r: Item) = "#${r.id} " + SimpleDateFormat("EEE d MMM, h:mm a", Locale.US).format(Date(r.at)) +
        (if (r.daily) " (every day)" else "") + (if (r.label.isNotBlank()) " — ${r.label}" else "") +
        (if (r.callName.isNotBlank()) ". If not stopped in ${r.afterMin} min, calls ${r.callName}" else "")

    /** The tool: add / list / delete. */
    fun tool(c: Context, a: JSONObject): String {
        when (a.optString("action", "add").lowercase(Locale.ROOT)) {
            "list" -> return all(c).joinToString("\n") { describe(it) }.ifBlank { "No Ultron wake-up alarms." }
            "delete", "remove", "cancel" -> {
                val id = a.optString("id").removePrefix("#").trim().toIntOrNull() ?: return "Which alarm number? Use action list."
                val hit = get(c, id) ?: return "No alarm #$id."
                cancel(c, hit)
                saveAll(c, all(c).filter { it.id != id })
                return "Alarm #$id deleted."
            }
        }
        val parts = a.optString("time").trim().split(":")
        val h = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: return "Give the time as HH:mm (24-hour)."
        val m = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= System.currentTimeMillis()) cal.add(Calendar.DAY_OF_MONTH, 1)
        val who = a.optString("call_contact").trim()
        var callName = ""
        var callNumber = ""
        if (who.isNotBlank()) {
            val hit = lookup(c, who) ?: return "I could not find a contact called $who, so the alarm was not set."
            callName = hit.first
            callNumber = hit.second
        }
        val after = a.optString("after_minutes").trim().toIntOrNull()?.coerceIn(1, 60) ?: 10
        val daily = a.optString("repeat").lowercase(Locale.ROOT).let { it.contains("daily") || it.contains("every") || it == "true" }
        val id = sp(c).getInt("next", 1)
        sp(c).edit().putInt("next", id + 1).apply()
        val item = Item(id, cal.timeInMillis, a.optString("label").trim(), callName, callNumber, after, daily)
        saveAll(c, all(c) + item)
        schedule(c, item)
        return "Ultron alarm set: " + describe(item) + "."
    }

    private fun pi(c: Context, action: String, id: Int): PendingIntent =
        PendingIntent.getBroadcast(
            c, (if (action == ACTION_FIRE) 5000 else 6000) + id,
            Intent(c, WakeAlarmReceiver::class.java).setAction(action).putExtra("id", id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    fun schedule(c: Context, r: Item) {
        val am = c.getSystemService(AlarmManager::class.java)
        val show = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        try {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(r.at, show), pi(c, ACTION_FIRE, r.id))
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, pi(c, ACTION_FIRE, r.id))
        }
    }

    private fun cancel(c: Context, r: Item) {
        val am = c.getSystemService(AlarmManager::class.java)
        am.cancel(pi(c, ACTION_FIRE, r.id))
        am.cancel(pi(c, ACTION_CHECK, r.id))
    }

    fun rescheduleAll(c: Context) {
        for (r in all(c)) if (r.at > System.currentTimeMillis()) schedule(c, r)
    }

    /** Called when the alarm goes off: start ringing and arm the "did they wake up?" check. */
    fun fire(c: Context, id: Int) {
        val r = get(c, id) ?: return
        sp(c).edit().putBoolean("ringing_$id", true).apply()
        if (r.callNumber.isNotBlank()) {
            val am = c.getSystemService(AlarmManager::class.java)
            val at = System.currentTimeMillis() + r.afterMin * 60_000L
            try {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c, ACTION_CHECK, id))
            } catch (_: SecurityException) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c, ACTION_CHECK, id))
            }
        }
        // next day for daily alarms, otherwise remove it from the list
        if (r.daily) {
            val next = Item(r.id, r.at + 24 * 3600_000L, r.label, r.callName, r.callNumber, r.afterMin, true)
            saveAll(c, all(c).map { if (it.id == id) next else it })
            schedule(c, next)
        }
        c.startForegroundService(Intent(c, AlarmRingService::class.java).putExtra("id", id).putExtra("label", r.label))
    }

    /** The user pressed Stop: they are awake, so no call. */
    fun stop(c: Context, id: Int) {
        sp(c).edit().putBoolean("ringing_$id", false).apply()
        c.getSystemService(AlarmManager::class.java).cancel(pi(c, ACTION_CHECK, id))
        c.stopService(Intent(c, AlarmRingService::class.java))
        val r = get(c, id)
        if (r != null && !r.daily) saveAll(c, all(c).filter { it.id != id })
        ChatLog.add(c, "jarvis", "⏰ Alarm band kar diya. Good morning!")
        if (Prefs.briefingAfterAlarm(c)) Thread { speakBriefing(c) }.start()
    }

    /** Morning briefing spoken right after the alarm is stopped. */
    fun speakBriefing(c: Context) {
        try {
            Thread.sleep(1500)
            val data = Extras.briefing(c) + " " + (Leads.dueToday(c).let { d ->
                if (d.isEmpty()) "" else "Customer follow-ups today: " + d.joinToString("; ") { it.optString("name") + " " + it.optString("car") } + "."
            })
            val key = Prefs.claudeKey(c)
            val text = if (key.isBlank()) data else try {
                ClaudeClient(key, requireService = false, model = Prefs.model(c)).simple(
                    "You are ULTRON, the user's voice assistant. Turn these facts into a warm spoken good-morning briefing " +
                        "of 3 to 4 short sentences in Urdu script (the voice reads Urdu script). Greet the user by name if " +
                        "given, mention weather, the day's reminders/follow-ups and battery only if low. No lists, no emoji.",
                    data
                ).ifBlank { data }
            } catch (_: Exception) {
                data
            }
            ChatLog.add(c, "jarvis", text)
            val v = Voice(c)
            v.init()
            v.speakAndWait(text)
            v.shutdown()
        } catch (_: Exception) {
        }
    }

    /** N minutes later: still ringing? Then call the chosen person. */
    fun check(c: Context, id: Int) {
        if (!sp(c).getBoolean("ringing_$id", false)) return
        sp(c).edit().putBoolean("ringing_$id", false).apply()
        c.stopService(Intent(c, AlarmRingService::class.java))
        val r = get(c, id)
        val name = r?.callName ?: ""
        val number = r?.callNumber ?: ""
        if (r != null && !r.daily) saveAll(c, all(c).filter { it.id != id })
        if (number.isBlank()) return
        if (c.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            notify(c, "Alarm band nahi hua, lekin call ki permission nahi thi, isliye $name ko call nahi hui.")
            return
        }
        try {
            c.getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", number, null), Bundle())
            notify(c, "Alarm ${r?.afterMin ?: 10} minute tak band nahi hua, isliye $name ko call kar di.")
            ChatLog.add(c, "jarvis", "⏰ Alarm band nahi hua, isliye $name ko call kar di.")
        } catch (e: Exception) {
            notify(c, "$name ko call nahi ho saki: ${e.message}")
        }
    }

    fun channel(c: Context) {
        val ch = NotificationChannel(CHANNEL, "Ultron wake-up alarm", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)
        }
        c.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    fun channelId() = CHANNEL

    private fun notify(c: Context, text: String) {
        channel(c)
        val n = Notification.Builder(c, CHANNEL)
            .setContentTitle("Ultron alarm")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setAutoCancel(true)
            .build()
        try {
            c.getSystemService(NotificationManager::class.java).notify(7000 + (System.currentTimeMillis() % 1000).toInt(), n)
        } catch (_: SecurityException) {
        }
    }
}

class WakeAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = context.applicationContext
        val id = intent.getIntExtra("id", 0)
        when (intent.action) {
            WakeAlarm.ACTION_FIRE -> WakeAlarm.fire(c, id)
            WakeAlarm.ACTION_CHECK -> WakeAlarm.check(c, id)
            WakeAlarm.ACTION_STOP -> WakeAlarm.stop(c, id)
        }
    }
}

/** Plays the alarm sound (even on silent), vibrates, and shows the big Stop screen. */
class AlarmRingService : Service() {
    private var player: MediaPlayer? = null
    private var oldVolume = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getIntExtra("id", 0) ?: 0
        val label = intent?.getStringExtra("label").orEmpty()
        WakeAlarm.channel(this)
        val screen = Intent(this, AlarmActivity::class.java).putExtra("id", id).putExtra("label", label)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val full = PendingIntent.getActivity(this, 7, screen, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getBroadcast(
            this, 8, Intent(this, WakeAlarmReceiver::class.java).setAction(WakeAlarm.ACTION_STOP).putExtra("id", id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(this, WakeAlarm.channelId())
            .setContentTitle("⏰ Wake up!")
            .setContentText(label.ifBlank { "Ultron alarm" })
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(full, true)
            .setContentIntent(full)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(77, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(77, n)
        }
        try {
            startActivity(screen)
        } catch (_: Exception) {
        }
        ring()
        return START_NOT_STICKY
    }

    private fun ring() {
        if (player != null) return
        try {
            val am = getSystemService(AudioManager::class.java)
            oldVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            player = MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
                setDataSource(this@AlarmRingService, uri)
                isLooping = true
                prepare()
                start()
            }
        } catch (_: Exception) {
        }
        try {
            val v = getSystemService(Vibrator::class.java)
            v?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 600), 0))
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        try { player?.stop() } catch (_: Exception) {}
        player?.release()
        player = null
        try { getSystemService(Vibrator::class.java)?.cancel() } catch (_: Exception) {}
        if (oldVolume >= 0) try {
            getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, oldVolume, 0)
        } catch (_: Exception) {}
        AlarmActivity.current?.finish()
        super.onDestroy()
    }
}

/** Full-screen "Wake up" screen with a big Stop button, shown even on the lock screen. */
class AlarmActivity : Activity() {
    companion object {
        @Volatile
        var current: AlarmActivity? = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val id = intent.getIntExtra("id", 0)
        val label = intent.getStringExtra("label").orEmpty()
        val d = resources.displayMetrics.density
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(10, 14, 26))
            setPadding((24 * d).toInt(), 0, (24 * d).toInt(), 0)
        }
        col.addView(ParticleOrb(this).apply { JarvisState.mode = "speaking" },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (280 * d).toInt()))
        col.addView(TextView(this).apply {
            text = SimpleDateFormat("h:mm a", Locale.US).format(Date())
            textSize = 56f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        })
        col.addView(TextView(this).apply {
            text = label.ifBlank { "Good morning! Utho 😊" }
            textSize = 20f
            setTextColor(Color.rgb(170, 180, 200))
            gravity = Gravity.CENTER
            setPadding(0, (8 * d).toInt(), 0, (40 * d).toInt())
        })
        col.addView(Button(this).apply {
            text = "STOP"
            textSize = 22f
            setTextColor(Color.WHITE)
            isAllCaps = false
            background = GradientDrawable().apply {
                cornerRadius = 40 * d
                setColor(Color.rgb(230, 70, 60))
            }
            setOnClickListener {
                WakeAlarm.stop(applicationContext, id)
                JarvisState.mode = if (JarvisService.running) "idle" else "off"
                finish()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (76 * d).toInt()))
        setContentView(col)
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Back does not stop the alarm; press STOP.
    }
}
