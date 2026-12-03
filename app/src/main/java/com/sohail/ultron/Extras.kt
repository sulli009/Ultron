package com.sohail.ultron

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.pow

/** v4 tools: EMI, reminders, alarms, notes, phone controls, modes, find-my-phone, battery, weather, briefing. */
object Extras {

    // ---------------------------------------------------------------- car loan EMI

    private fun num(s: String): Double? =
        s.lowercase(Locale.ROOT).replace(",", "").replace("rs", "").replace("pkr", "").trim().let { t ->
            when {
                t.endsWith("lakh") || t.endsWith("lac") ->
                    t.removeSuffix("lakh").removeSuffix("lac").trim().toDoubleOrNull()?.times(100_000)
                t.endsWith("crore") -> t.removeSuffix("crore").trim().toDoubleOrNull()?.times(10_000_000)
                t.endsWith("m") -> t.removeSuffix("m").trim().toDoubleOrNull()?.times(1_000_000)
                t.endsWith("k") -> t.removeSuffix("k").trim().toDoubleOrNull()?.times(1_000)
                else -> t.toDoubleOrNull()
            }
        }

    private fun rs(v: Double) = "Rs " + String.format(Locale.US, "%,.0f", v)

    fun emi(args: JSONObject): String {
        val price = num(args.optString("price")) ?: return "Give the car price."
        val downText = args.optString("down_payment").trim()
        val down = when {
            downText.isBlank() -> 0.0
            downText.endsWith("%") -> price * (downText.removeSuffix("%").trim().toDoubleOrNull() ?: 0.0) / 100
            else -> num(downText) ?: 0.0
        }
        val rate = args.optString("rate").replace("%", "").trim().toDoubleOrNull()
            ?: return "Give the yearly markup rate in percent."
        val months = args.optString("months").trim().toIntOrNull()
            ?: args.optString("years").trim().toDoubleOrNull()?.times(12)?.toInt()
            ?: return "Give the tenure in years or months."
        if (months <= 0) return "Tenure must be more than zero."
        val loan = price - down
        if (loan <= 0) return "Down payment covers the full price, no loan needed."
        val r = rate / 12 / 100
        val emi = if (r == 0.0) loan / months else loan * r * (1 + r).pow(months) / ((1 + r).pow(months) - 1)
        val total = emi * months
        return "Car price ${rs(price)}, down payment ${rs(down)} (${String.format(Locale.US, "%.0f", down / price * 100)}%), " +
            "financed amount ${rs(loan)}, $months months at $rate% yearly (reducing balance). " +
            "Monthly installment ${rs(emi)}. Total markup ${rs(total - loan)}. Total repayment ${rs(total)}. " +
            "(Estimate only: insurance, registration and processing fees not included.)"
    }

    // ---------------------------------------------------------------- reminders, alarms, timers

    fun reminder(ctx: Context, args: JSONObject): String {
        val action = args.optString("action", "add").lowercase(Locale.ROOT)
        when (action) {
            "list" -> {
                val all = Reminders.all(ctx)
                return if (all.isEmpty()) "No reminders set." else all.joinToString("\n") { Reminders.describe(it) }
            }
            "delete", "remove", "cancel" -> {
                val id = args.optString("id").trim().removePrefix("#").toIntOrNull()
                    ?: return "Which reminder number? Use action list first."
                return if (Reminders.remove(ctx, id)) "Reminder #$id deleted." else "No reminder #$id."
            }
            "clear" -> {
                Reminders.clear(ctx)
                return "All reminders deleted."
            }
        }
        val text = args.optString("text").trim().ifBlank { return "What should I remind you about?" }
        val at = whenMillis(args) ?: return "When? Give minutes from now or a date and time (yyyy-MM-dd HH:mm)."
        if (at <= System.currentTimeMillis()) return "That time has already passed."
        val r = Reminders.add(ctx, at, text)
        return "Reminder set: " + Reminders.describe(r)
    }

    private fun whenMillis(args: JSONObject): Long? {
        args.optString("in_minutes").trim().toDoubleOrNull()?.let {
            return System.currentTimeMillis() + (it * 60_000).toLong()
        }
        val w = args.optString("when").trim().replace("T", " ")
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

    fun alarm(ctx: Context, args: JSONObject): String {
        val time = args.optString("time").trim()
        val parts = time.split(":")
        val h = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: return "Give the alarm time as HH:mm (24-hour)."
        val m = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
        val label = args.optString("label").ifBlank { "Jarvis alarm" }
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, h)
            .putExtra(AlarmClock.EXTRA_MINUTES, m)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val days = parseDays(args.optString("days"))
        if (days.isNotEmpty()) i.putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, days)
        return try {
            ctx.startActivity(i)
            "Alarm set for " + String.format(Locale.US, "%02d:%02d", h, m) +
                (if (days.isNotEmpty()) " (repeating)" else "") + "."
        } catch (e: Exception) {
            "Could not set the alarm: no clock app accepted it."
        }
    }

    private fun parseDays(s: String): ArrayList<Int> {
        val map = mapOf(
            "sun" to Calendar.SUNDAY, "mon" to Calendar.MONDAY, "tue" to Calendar.TUESDAY,
            "wed" to Calendar.WEDNESDAY, "thu" to Calendar.THURSDAY, "fri" to Calendar.FRIDAY, "sat" to Calendar.SATURDAY
        )
        val low = s.lowercase(Locale.ROOT)
        if (low.contains("every") || low.contains("daily") || low.contains("roz")) return ArrayList(map.values)
        if (low.contains("weekday")) return arrayListOf(
            Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY, Calendar.FRIDAY
        )
        return ArrayList(map.filterKeys { low.contains(it) }.values)
    }

    fun timer(ctx: Context, args: JSONObject): String {
        val secs = args.optString("seconds").trim().toIntOrNull()
            ?: args.optString("minutes").trim().toDoubleOrNull()?.times(60)?.toInt()
            ?: return "How long should the timer be?"
        val i = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, secs)
            .putExtra(AlarmClock.EXTRA_MESSAGE, args.optString("label").ifBlank { "Jarvis timer" })
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            ctx.startActivity(i)
            "Timer started for ${if (secs % 60 == 0) "${secs / 60} minutes" else "$secs seconds"}."
        } catch (e: Exception) {
            "Could not start a timer: no clock app accepted it."
        }
    }

    // ---------------------------------------------------------------- notes / to-do

    private fun notesSp(c: Context) = c.getSharedPreferences("jarvis_notes", Context.MODE_PRIVATE)

    private fun loadNotes(c: Context): JSONArray = try {
        JSONArray(notesSp(c).getString("list", "[]"))
    } catch (_: Exception) {
        JSONArray()
    }

    fun notes(ctx: Context, args: JSONObject): String {
        val list = loadNotes(ctx)
        val action = args.optString("action", "list").lowercase(Locale.ROOT)
        fun save(a: JSONArray) = notesSp(ctx).edit().putString("list", a.toString()).apply()
        when (action) {
            "add" -> {
                val text = args.optString("text").trim().ifBlank { return "What should I note?" }
                val id = notesSp(ctx).getInt("next", 1)
                notesSp(ctx).edit().putInt("next", id + 1).apply()
                list.put(
                    JSONObject().put("id", id).put("text", text).put("done", false)
                        .put("time", SimpleDateFormat("d MMM", Locale.US).format(Date()))
                )
                save(list)
                return "Saved note #$id: $text"
            }
            "done", "delete", "remove" -> {
                val id = args.optString("id").trim().removePrefix("#").toIntOrNull()
                    ?: return "Which note number? Use action list first."
                val out = JSONArray()
                var found = false
                for (i in 0 until list.length()) {
                    val o = list.getJSONObject(i)
                    if (o.optInt("id") == id) {
                        found = true
                        if (action == "done") out.put(o.put("done", true))
                    } else out.put(o)
                }
                save(out)
                return if (!found) "No note #$id." else if (action == "done") "Note #$id marked done." else "Note #$id deleted."
            }
            "clear" -> {
                save(JSONArray())
                return "All notes deleted."
            }
        }
        if (list.length() == 0) return "No notes yet."
        val sb = StringBuilder("Notes (user's own):\n")
        for (i in 0 until list.length()) {
            val o = list.getJSONObject(i)
            sb.append("#${o.optInt("id")} ${if (o.optBoolean("done")) "[done] " else ""}${o.optString("text")} (${o.optString("time")})\n")
        }
        return sb.toString().trim()
    }

    fun openNotesCount(c: Context): Int {
        val l = loadNotes(c)
        var n = 0
        for (i in 0 until l.length()) if (!l.getJSONObject(i).optBoolean("done")) n++
        return n
    }

    // ---------------------------------------------------------------- phone controls

    @Volatile
    private var torchOn = false

    private fun torchId(ctx: Context): String? {
        val cm = ctx.getSystemService(CameraManager::class.java)
        return cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
    }

    fun torch(ctx: Context, state: String): String {
        val id = torchId(ctx) ?: return "This phone has no flashlight."
        val want = when (state.lowercase(Locale.ROOT).trim()) {
            "on", "true", "1" -> true
            "off", "false", "0" -> false
            else -> !torchOn
        }
        return try {
            ctx.getSystemService(CameraManager::class.java).setTorchMode(id, want)
            torchOn = want
            if (want) "Torch on." else "Torch off."
        } catch (e: Exception) {
            "The torch could not be switched (the camera may be in use)."
        }
    }

    fun volume(ctx: Context, args: JSONObject): String {
        val am = ctx.getSystemService(AudioManager::class.java)
        val name = args.optString("stream", "media").lowercase(Locale.ROOT)
        val stream = when {
            name.startsWith("ring") || name.startsWith("call") -> AudioManager.STREAM_RING
            name.startsWith("alarm") -> AudioManager.STREAM_ALARM
            else -> AudioManager.STREAM_MUSIC
        }
        val max = am.getStreamMaxVolume(stream)
        val cur = am.getStreamVolume(stream)
        val lv = args.optString("level").lowercase(Locale.ROOT).trim()
        val target = when (lv) {
            "up", "increase", "zyada" -> cur + (max / 5).coerceAtLeast(1)
            "down", "decrease", "kam" -> cur - (max / 5).coerceAtLeast(1)
            "max", "full" -> max
            "mute", "0", "off" -> 0
            else -> lv.removeSuffix("%").toIntOrNull()?.let { it * max / 100 } ?: return "Say a level 0-100, up, down, max or mute."
        }.coerceIn(0, max)
        return try {
            am.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
            "Volume set to ${target * 100 / max}%."
        } catch (e: SecurityException) {
            "Android blocked that change (Do Not Disturb is on)."
        }
    }

    fun brightness(ctx: Context, level: String): String {
        if (!Settings.System.canWrite(ctx)) {
            val i = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                ctx.startActivity(i)
            } catch (_: Exception) {
            }
            return "Jarvis needs the 'Modify system settings' permission first. I opened that page: ask the user to turn it on, then try again."
        }
        val cr = ctx.contentResolver
        val lv = level.lowercase(Locale.ROOT).trim()
        if (lv == "auto") {
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC)
            return "Auto brightness on."
        }
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        val cur = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, 128)
        val target = when (lv) {
            "up", "increase", "zyada" -> cur + 50
            "down", "decrease", "kam" -> cur - 50
            "max", "full" -> 255
            "min", "low" -> 10
            else -> lv.removeSuffix("%").toIntOrNull()?.let { it * 255 / 100 } ?: return "Say 0-100, up, down, max, min or auto."
        }.coerceIn(5, 255)
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, target)
        return "Brightness set to ${target * 100 / 255}%."
    }

    /** Android no longer lets apps flip WiFi/Bluetooth directly, so open the panel and let Jarvis tap the switch. */
    fun connectivity(ctx: Context, what: String): String {
        val w = what.lowercase(Locale.ROOT)
        val intent = when {
            w.contains("blue") -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            w.contains("data") || w.contains("internet") ->
                if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY) else Intent(Settings.ACTION_WIRELESS_SETTINGS)
            w.contains("hotspot") -> Intent(Settings.ACTION_WIRELESS_SETTINGS)
            else -> if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_WIFI) else Intent(Settings.ACTION_WIFI_SETTINGS)
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            ctx.startActivity(intent)
            Thread.sleep(900)
            val svc = JarvisAccessibilityService.instance
            if (svc != null) "Opened the $what switch. Now tap the right toggle.\n<<SCREEN>>\n" + svc.screenText()
            else "Opened the $what settings; ask the user to tap the switch."
        } catch (e: Exception) {
            "Could not open $what settings."
        }
    }

    // ---------------------------------------------------------------- modes

    fun mode(ctx: Context, mode: String): String {
        val am = ctx.getSystemService(AudioManager::class.java)
        val listener = JarvisNotificationListener.instance
        val nm = ctx.getSystemService(NotificationManager::class.java)
        fun dnd(on: Boolean): Boolean {
            val filter = if (on) NotificationListenerService.INTERRUPTION_FILTER_PRIORITY else NotificationListenerService.INTERRUPTION_FILTER_ALL
            return try {
                if (listener != null) {
                    listener.requestInterruptionFilter(filter); true
                } else if (nm.isNotificationPolicyAccessGranted) {
                    nm.setInterruptionFilter(
                        if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL
                    ); true
                } else false
            } catch (_: Exception) {
                false
            }
        }
        fun ringer(m: Int) = try {
            am.ringerMode = m; true
        } catch (_: Exception) {
            false
        }
        return when (mode.lowercase(Locale.ROOT).trim()) {
            "meeting", "silent", "office" -> {
                val ok = dnd(true)
                ringer(AudioManager.RINGER_MODE_VIBRATE)
                Prefs.setMonitorEnabled(ctx, false)
                "Meeting mode on: phone on vibrate" + (if (ok) " and Do Not Disturb on (starred contacts can still call)." else
                    ". Do Not Disturb needs notification access for Jarvis.")
            }
            "driving", "drive", "car" -> {
                dnd(false)
                ringer(AudioManager.RINGER_MODE_NORMAL)
                Prefs.setMonitorEnabled(ctx, true)
                "Driving mode on: ringer on and I will read new WhatsApp messages out loud."
            }
            "sleep", "night" -> {
                val ok = dnd(true)
                ringer(AudioManager.RINGER_MODE_VIBRATE)
                Prefs.setMonitorEnabled(ctx, false)
                if (torchOn) torch(ctx, "off")
                "Sleep mode on" + (if (ok) ": Do Not Disturb on." else ": phone on vibrate.") + " Good night."
            }
            else -> {
                dnd(false)
                ringer(AudioManager.RINGER_MODE_NORMAL)
                Prefs.setMonitorEnabled(ctx, false)
                "Normal mode: ringer on, Do Not Disturb off, message announcements off."
            }
        }
    }

    // ---------------------------------------------------------------- find my phone

    @Volatile
    private var ringing = false

    /**
     * Rings at full alarm volume, flashes the torch and vibrates for up to 45 seconds, and says "Main yahan hoon".
     * Stops as soon as the phone is picked up and unlocked by hand.
     */
    fun findPhone(ctx: Context, speak: ((String) -> Unit)? = null): String {
        if (ringing) return "Already ringing."
        ringing = true
        Thread {
            val am = ctx.getSystemService(AudioManager::class.java)
            val oldAlarm = am.getStreamVolume(AudioManager.STREAM_ALARM)
            val oldMusic = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val km = ctx.getSystemService(android.app.KeyguardManager::class.java)
            val vib = try { ctx.getSystemService(android.os.Vibrator::class.java) } catch (_: Exception) { null }
            val tone = try {
                RingtoneManager.getRingtone(
                    ctx, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                        ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                )
            } catch (_: Exception) {
                null
            }
            val id = try { torchId(ctx) } catch (_: Exception) { null }
            val cm = ctx.getSystemService(CameraManager::class.java)
            try {
                if (speak != null) {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0)
                    speak("Main yahan hoon! Yahan, yahan.")
                }
                val wasLocked = km.isKeyguardLocked
                am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
                tone?.audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
                if (android.os.Build.VERSION.SDK_INT >= 28) tone?.isLooping = true
                tone?.play()
                for (i in 0 until 90) { // up to 45 seconds
                    if (id != null) try { cm.setTorchMode(id, i % 2 == 0) } catch (_: Exception) {}
                    if (i % 4 == 0) try { vib?.vibrate(android.os.VibrationEffect.createOneShot(400, 255)) } catch (_: Exception) {}
                    if (i % 4 == 0 && tone != null && !tone.isPlaying) tone.play()
                    Thread.sleep(500)
                    // found: the user unlocked it by hand
                    if (i > 4 && wasLocked && !km.isKeyguardLocked && !Unlocker.justUnlocked()) break
                }
            } catch (_: Exception) {
            } finally {
                if (id != null) try { cm.setTorchMode(id, false) } catch (_: Exception) {}
                tone?.stop()
                try { am.setStreamVolume(AudioManager.STREAM_ALARM, oldAlarm, 0) } catch (_: Exception) {}
                try { am.setStreamVolume(AudioManager.STREAM_MUSIC, oldMusic, 0) } catch (_: Exception) {}
                torchOn = false
                ringing = false
            }
        }.start()
        return "Ringing loudly, flashing and vibrating for 45 seconds (stops when you unlock it)."
    }

    // ---------------------------------------------------------------- battery, weather, briefing

    fun battery(ctx: Context): String {
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        return "Battery $pct%" + if (charging) ", charging." else ", not charging."
    }

    private fun getJson(url: String): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10000
            c.readTimeout = 15000
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally {
            c.disconnect()
        }
    }

    private fun weatherWord(code: Int) = when (code) {
        0 -> "clear sky"
        1, 2 -> "partly cloudy"
        3 -> "cloudy"
        45, 48 -> "fog / smog"
        51, 53, 55, 56, 57 -> "drizzle"
        61, 63, 65, 66, 67, 80, 81, 82 -> "rain"
        71, 73, 75, 77, 85, 86 -> "snow"
        95, 96, 99 -> "thunderstorm"
        else -> "mixed weather"
    }

    /** Free weather from Open-Meteo, no key needed. */
    fun weather(ctx: Context, cityArg: String): String {
        val city = cityArg.trim().ifBlank { Prefs.homeCity(ctx) }
        return try {
            val geo = getJson(
                "https://geocoding-api.open-meteo.com/v1/search?count=1&language=en&name=" +
                    URLEncoder.encode(city.substringBefore(","), "UTF-8") +
                    (if (city.contains(",")) "" else "&countryCode=PK")
            ).optJSONArray("results")?.optJSONObject(0)
                ?: getJson(
                    "https://geocoding-api.open-meteo.com/v1/search?count=1&language=en&name=" +
                        URLEncoder.encode(city.substringBefore(","), "UTF-8")
                ).optJSONArray("results")?.optJSONObject(0)
                ?: return "I could not find a city called $city."
            val lat = geo.getDouble("latitude")
            val lon = geo.getDouble("longitude")
            val w = getJson(
                "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                    "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m" +
                    "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max,weather_code" +
                    "&timezone=auto&forecast_days=2"
            )
            val cur = w.getJSONObject("current")
            val d = w.getJSONObject("daily")
            fun day(i: Int) = "${weatherWord(d.getJSONArray("weather_code").optInt(i))}, " +
                "${d.getJSONArray("temperature_2m_min").optDouble(i).toInt()} to ${d.getJSONArray("temperature_2m_max").optDouble(i).toInt()}°C, " +
                "rain chance ${d.getJSONArray("precipitation_probability_max").optInt(i)}%"
            "Weather in ${geo.optString("name")}: now ${cur.optDouble("temperature_2m").toInt()}°C " +
                "(feels ${cur.optDouble("apparent_temperature").toInt()}°C), ${weatherWord(cur.optInt("weather_code"))}, " +
                "humidity ${cur.optInt("relative_humidity_2m")}%, wind ${cur.optDouble("wind_speed_10m").toInt()} km/h. " +
                "Today: ${day(0)}. Tomorrow: ${day(1)}."
        } catch (e: Exception) {
            "Weather is not available right now (no internet?)."
        }
    }

    fun briefing(ctx: Context): String {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val greet = when (h) {
            in 4..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            in 17..20 -> "Good evening"
            else -> "Good night"
        }
        val name = Prefs.userName(ctx)
        val now = SimpleDateFormat("EEEE, d MMMM yyyy, h:mm a", Locale.US).format(Date())
        val today = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59)
        }.timeInMillis
        val rem = Reminders.all(ctx).filter { it.at <= today }
        val msgs = NotificationStore.snapshot().size
        return "$greet${if (name.isNotBlank()) " $name" else ""}. It is $now. ${battery(ctx)} " +
            weather(ctx, "") + " " +
            (if (rem.isEmpty()) "No reminders left today. " else "Reminders today: " + rem.joinToString("; ") { Reminders.describe(it) } + ". ") +
            "Open notes: ${openNotesCount(ctx)}. Recent WhatsApp messages waiting: $msgs."
    }
}
