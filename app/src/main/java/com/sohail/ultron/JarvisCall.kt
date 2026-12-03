package com.sohail.ultron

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
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * "Ultron calls you": Ultron rings your phone like a real incoming call (full screen, ringtone, even on
 * the lock screen). Pick up and he talks first ("Hello Sohail, Ultron bol raha hun... "), then you can
 * talk back and forth. Used for "mujhe 6 baje call karke yaad dilana ..." and for reminders.
 * Not picked up in 40 s = a missed-call notification.
 */
object JarvisCall {
    const val ACTION_RING = "com.sohail.ultron.JCALL_RING"
    const val ACTION_DECLINE = "com.sohail.ultron.JCALL_DECLINE"

    /** Android 14+: may this app show the full-screen call screen? (the user can switch it off) */
    fun fullScreenAllowed(c: Context): Boolean =
        Build.VERSION.SDK_INT < 34 || c.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
    private const val CHANNEL = "jarvis_call"

    private fun sp(c: Context) = c.getSharedPreferences("jarvis_calls", Context.MODE_PRIVATE)

    class Item(val id: Int, val at: Long, val msg: String)

    fun all(c: Context): List<Item> = try {
        val a = JSONArray(sp(c).getString("items", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map { Item(it.getInt("id"), it.getLong("at"), it.getString("msg")) }
    } catch (_: Exception) {
        emptyList()
    }

    private fun save(c: Context, items: List<Item>) {
        val a = JSONArray()
        items.forEach { a.put(JSONObject().put("id", it.id).put("at", it.at).put("msg", it.msg)) }
        sp(c).edit().putString("items", a.toString()).apply()
    }

    private fun pi(c: Context, r: Item): PendingIntent = PendingIntent.getBroadcast(
        c, 5000 + r.id,
        Intent(c, JarvisCallReceiver::class.java).setAction(ACTION_RING).putExtra("id", r.id).putExtra("msg", r.msg),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun arm(c: Context, r: Item) {
        val am = c.getSystemService(AlarmManager::class.java)
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, pi(c, r))
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, pi(c, r))
            }
        } catch (_: Exception) {
            am.set(AlarmManager.RTC_WAKEUP, r.at, pi(c, r))
        }
    }

    fun rescheduleAll(c: Context) {
        val now = System.currentTimeMillis()
        for (r in all(c)) arm(c, if (r.at < now) Item(r.id, now + 5_000, r.msg) else r)
    }

    fun done(c: Context, id: Int) = save(c, all(c).filter { it.id != id })

    /**
     * Tool: schedule a call. in_minutes, or at "18:00" / "6 PM" (today, or tomorrow if passed), message = why
     * Ultron calls. action "list" / "cancel" (id).
     */
    fun tool(c: Context, a: JSONObject): String {
        when (a.optString("action").lowercase()) {
            "list" -> {
                val l = all(c)
                return if (l.isEmpty()) "No Ultron calls scheduled." else l.joinToString("\n") { describe(it) }
            }
            "cancel" -> {
                val id = a.optString("id").filter { it.isDigit() }.toIntOrNull()
                val items = all(c)
                val gone = if (id == null) items else items.filter { it.id == id }
                if (gone.isEmpty()) return "No such call."
                val am = c.getSystemService(AlarmManager::class.java)
                gone.forEach { am.cancel(pi(c, it)) }
                save(c, items - gone.toSet())
                return "Cancelled ${gone.size} Ultron call(s)."
            }
        }
        val msg = a.optString("message").ifBlank { "Aap ne call karne ko kaha tha." }
        val at = when {
            a.optString("in_minutes").isNotBlank() -> {
                val m = a.optString("in_minutes").filter { it.isDigit() || it == '.' }.toDoubleOrNull() ?: return "in_minutes must be a number."
                System.currentTimeMillis() + (m * 60_000).toLong()
            }
            a.optString("at").isNotBlank() -> parseTime(a.optString("at")) ?: return "Couldn't read the time '${a.optString("at")}'. Use like 18:30 or 6:30 PM."
            else -> System.currentTimeMillis() + 5_000 // "abhi call karo" (test)
        }
        val id = ((all(c).maxOfOrNull { it.id } ?: 0) + 1)
        val r = Item(id, at, msg)
        save(c, all(c) + r)
        arm(c, r)
        return "Ultron will call the user at " + SimpleDateFormat("EEE h:mm a", Locale.US).format(Date(at)) + " about: $msg (#$id)"
    }

    private fun describe(r: Item) = "#${r.id} " + SimpleDateFormat("EEE d MMM, h:mm a", Locale.US).format(Date(r.at)) + " — ${r.msg}"

    private fun parseTime(s: String): Long? {
        val m = Regex("(?i)(\\d{1,2})(?:[:.](\\d{2}))?\\s*(am|pm|a\\.m\\.|p\\.m\\.)?").find(s.trim()) ?: return null
        var h = m.groupValues[1].toInt()
        val min = m.groupValues[2].ifBlank { "0" }.toInt()
        val ap = m.groupValues[3].lowercase()
        if (ap.startsWith("p") && h < 12) h += 12
        if (ap.startsWith("a") && h == 12) h = 0
        if (h > 23 || min > 59) return null
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, min); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        // "6 baje" with no am/pm: the next 6 o'clock from now
        if (ap.isEmpty() && h < 12 && cal.timeInMillis < System.currentTimeMillis()) cal.add(Calendar.HOUR_OF_DAY, 12)
        if (cal.timeInMillis < System.currentTimeMillis()) cal.add(Calendar.DAY_OF_MONTH, 1)
        return cal.timeInMillis
    }

    /** Rings now. */
    fun ring(c: Context, msg: String) {
        val i = Intent(c, CallRingService::class.java).putExtra("msg", msg)
        try {
            c.startForegroundService(i)
        } catch (_: Exception) {
            missed(c, msg)
        }
    }

    fun channel(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Ultron calls", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)
        })
    }

    fun channelId() = CHANNEL

    fun missed(c: Context, msg: String) {
        channel(c)
        val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(c, CHANNEL)
            .setContentTitle("📞 Ultron ka missed call")
            .setContentText(msg)
            .setStyle(Notification.BigTextStyle().bigText(msg))
            .setSmallIcon(android.R.drawable.sym_call_missed)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try { c.getSystemService(NotificationManager::class.java).notify(4400 + (msg.hashCode() and 0xff), n) } catch (_: SecurityException) {}
        ChatLog.add(c, "jarvis", "📞 Missed call: $msg")
    }

    /** Picked up: Ultron speaks first, then a normal back-and-forth voice conversation. */
    fun answer(c: Context, msg: String) {
        val i = Intent(c, JarvisService::class.java).setAction(JarvisService.ACTION_ANSWER).putExtra("msg", msg)
        if (JarvisService.running) c.startService(i) else c.startForegroundService(i)
    }
}

class JarvisCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = context.applicationContext
        val msg = intent.getStringExtra("msg") ?: "Aap ne call karne ko kaha tha."
        if (intent.action == JarvisCall.ACTION_DECLINE) {
            c.stopService(Intent(c, CallRingService::class.java))
            JarvisCallActivity.current?.finish()
            JarvisCall.missed(c, msg)
            return
        }
        val id = intent.getIntExtra("id", 0)
        JarvisCall.done(c, id)
        JarvisCall.ring(c, msg)
    }
}

/** Ringtone + vibration + full-screen incoming-call screen. Gives up after 40 s (missed call). */
class CallRingService : Service() {
    private var player: MediaPlayer? = null
    private val h = Handler(Looper.getMainLooper())
    private var msg = ""
    private var wake: android.os.PowerManager.WakeLock? = null

    companion object {
        @Volatile
        var ringing: CallRingService? = null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        msg = intent?.getStringExtra("msg").orEmpty()
        ringing = this
        JarvisCall.channel(this)
        val screen = Intent(this, JarvisCallActivity::class.java).putExtra("msg", msg)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val full = PendingIntent.getActivity(this, 44, screen, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val acceptPi = PendingIntent.getActivity(
            this, 45, Intent(screen).putExtra("accept", true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val declinePi = PendingIntent.getBroadcast(
            this, 46, Intent(this, JarvisCallReceiver::class.java).setAction(JarvisCall.ACTION_DECLINE).putExtra("msg", msg),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(this, JarvisCall.channelId())
            .setContentTitle("📞 Ultron calling…")
            .setContentText("Incoming call")
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setCategory(Notification.CATEGORY_CALL)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setFullScreenIntent(full, true)
            .setContentIntent(full)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "✕ Decline", declinePi).build())
            .addAction(Notification.Action.Builder(null, "📞 Accept", acceptPi).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(78, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(78, n)
        // Screen off / locked: switch the screen on ourselves, then open the call screen
        // (some phones, e.g. Infinix, ignore the full-screen notification when the screen is off).
        try {
            @Suppress("DEPRECATION")
            wake = (getSystemService(POWER_SERVICE) as android.os.PowerManager).newWakeLock(
                android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    android.os.PowerManager.ON_AFTER_RELEASE, "jarvis:call"
            ).apply { setReferenceCounted(false); acquire(45_000L) }
        } catch (_: Exception) {}
        try { startActivity(screen) } catch (_: Exception) {}
        // try again once the screen is on (a launch while the screen was off can be dropped)
        h.postDelayed({ if (JarvisCallActivity.current == null) try { startActivity(screen) } catch (_: Exception) {} }, 1200)
        h.postDelayed({ if (JarvisCallActivity.current == null) try { startActivity(screen) } catch (_: Exception) {} }, 3500)
        ring()
        h.postDelayed({
            JarvisCall.missed(this, msg)
            stopSelf()
        }, 40_000)
        return START_NOT_STICKY
    }

    private fun ring() {
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            player = MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build())
                setDataSource(this@CallRingService, uri)
                isLooping = true
                prepare()
                start()
            }
        } catch (_: Exception) {
        }
        try {
            getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 1000, 1000), 0))
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        try { player?.stop() } catch (_: Exception) {}
        player?.release()
        player = null
        try { getSystemService(Vibrator::class.java)?.cancel() } catch (_: Exception) {}
        if (ringing === this) ringing = null
        try { wake?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        JarvisCallActivity.current?.ringStopped()
        super.onDestroy()
    }
}

/** The incoming-call screen: "Ultron", the orb, Accept / Decline / 10 min baad. After accepting: call timer + End. */
class JarvisCallActivity : Activity() {
    companion object {
        @Volatile
        var current: JarvisCallActivity? = null
    }

    private val h = Handler(Looper.getMainLooper())
    private var answeredAt = 0L
    private lateinit var status: TextView
    private lateinit var buttons: LinearLayout
    private var msg = ""

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        msg = intent.getStringExtra("msg").orEmpty()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.rgb(12, 10, 12))
            setPadding(dp(24), dp(70), dp(24), dp(50))
        }
        col.addView(TextView(this).apply {
            text = "Ultron"; textSize = 36f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        })
        status = TextView(this).apply {
            text = "Incoming call…"; textSize = 16f; setTextColor(Color.rgb(150, 170, 200)); gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        }
        col.addView(status)
        col.addView(ParticleOrb(this), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        JarvisState.mode = "speaking"

        buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        col.addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(col)
        if (intent.getBooleanExtra("outgoing", false)) {
            // "Call Ultron": the user rings Ultron; he picks up after a short ring
            status.text = "Calling…"
            msg = JarvisService.USER_CALLED
            h.postDelayed({ accept() }, 1300)
        } else {
            showRingButtons()
            if (intent.getBooleanExtra("accept", false)) accept()
        }
    }

    private fun round(label: String, sub: String, color: Int, click: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        addView(TextView(this@JarvisCallActivity).apply {
            text = label; textSize = 26f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
            setOnClickListener { click() }
        }, LinearLayout.LayoutParams(dp(72), dp(72)))
        addView(TextView(this@JarvisCallActivity).apply {
            text = sub; textSize = 13f; setTextColor(Color.rgb(170, 180, 200)); gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        })
    }

    private fun showRingButtons() {
        buttons.removeAllViews()
        val lp = { LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        buttons.addView(round("✕", "Decline", Color.rgb(225, 60, 60)) {
            stopService(Intent(this, CallRingService::class.java))
            JarvisCall.missed(this, msg)
            finish()
        }, lp())
        buttons.addView(round("⏰", "10 min baad", Color.rgb(70, 80, 110)) {
            stopService(Intent(this, CallRingService::class.java))
            JarvisCall.tool(applicationContext, JSONObject().put("in_minutes", "10").put("message", msg))
            finish()
        }, lp())
        buttons.addView(round("📞", "Accept", Color.rgb(40, 190, 90)) { accept() }, lp())
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("accept", false) && answeredAt == 0L) accept()
    }

    private fun accept() {
        if (answeredAt != 0L) return
        stopService(Intent(this, CallRingService::class.java))
        answeredAt = System.currentTimeMillis()
        JarvisCall.answer(applicationContext, msg)
        buttons.removeAllViews()
        buttons.addView(round("✕", "End call", Color.rgb(225, 60, 60)) {
            try {
                startService(Intent(this, JarvisService::class.java).setAction(JarvisService.ACTION_HANGUP))
            } catch (_: Exception) {}
            finish()
        })
        tick.run()
    }

    private val tick = object : Runnable {
        override fun run() {
            val s = (System.currentTimeMillis() - answeredAt) / 1000
            status.text = String.format(Locale.US, "%02d:%02d", s / 60, s % 60) +
                (if (JarvisState.caption.isNotBlank()) "\n\n" + JarvisState.caption else "")
            // the conversation ended by itself (you said "bas" or went quiet): close after a moment
            if (s > 8 && JarvisState.mode != "listening" && JarvisState.mode != "thinking" && JarvisState.mode != "speaking") {
                finish(); return
            }
            h.postDelayed(this, 500)
        }
    }

    /** The ring stopped by itself (missed call). */
    fun ringStopped() {
        if (answeredAt == 0L) runOnUiThread { finish() }
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        if (current === this) current = null
        if (answeredAt == 0L) JarvisState.mode = if (JarvisService.running) "idle" else "off"
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // like a phone call: use the buttons
    }
}
