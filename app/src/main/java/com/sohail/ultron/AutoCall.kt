package com.sohail.ultron

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.sqrt

/**
 * Jarvis phones someone for the boss:
 *  - "say": tells them a message in Jarvis's voice ("ye automatic call hai, boss ne kaha hai ke...")
 *  - "callback": calls back a missed caller and asks what they wanted
 * The other person's answer is recorded (speakerphone + mic), saved in Downloads/Jarvis/Calls,
 * written out as text, and told to the boss.
 */
object AutoCall {
    private const val RATE = 16000

    private fun sp(c: Context) = c.getSharedPreferences("jarvis_autocalls", Context.MODE_PRIVATE)

    private fun load(c: Context): MutableList<JSONObject> {
        val a = try { JSONArray(sp(c).getString("list", "[]")) } catch (_: Exception) { JSONArray() }
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.toMutableList()
    }

    private fun save(c: Context, items: List<JSONObject>) {
        val a = JSONArray()
        items.takeLast(50).forEach { a.put(it) }
        sp(c).edit().putString("list", a.toString()).apply()
    }

    private fun pi(c: Context, id: Int) = PendingIntent.getBroadcast(
        c, 7700 + id, Intent(c, AutoCallReceiver::class.java).putExtra("id", id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun arm(c: Context, id: Int, at: Long) {
        val am = c.getSystemService(AlarmManager::class.java)
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c, id))
        else am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c, id))
    }

    fun rescheduleAll(c: Context) {
        val now = System.currentTimeMillis()
        for (o in load(c)) if (!o.optBoolean("done")) arm(c, o.optInt("id"), maxOf(o.optLong("at"), now + 10_000))
    }

    private fun parseAt(s: String): Long? {
        val m = Regex("(?i)(\\d{1,2})(?:[:.](\\d{2}))?\\s*(am|pm|a\\.m\\.|p\\.m\\.)?").find(s.trim()) ?: return null
        var h = m.groupValues[1].toInt()
        val min = m.groupValues[2].ifBlank { "0" }.toInt()
        val ap = m.groupValues[3].lowercase(Locale.ROOT)
        if (ap.startsWith("p") && h < 12) h += 12
        if (ap.startsWith("a") && h == 12) h = 0
        if (h > 23 || min > 59) return null
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, min); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= System.currentTimeMillis()) cal.add(Calendar.DAY_OF_MONTH, 1)
        return cal.timeInMillis
    }

    /** Contact name + number for a name or number. */
    private fun resolve(c: Context, who: String): Pair<String, String>? {
        val digits = who.filter { it.isDigit() }
        if (digits.length >= 10) return who.trim() to digits
        if (c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED || who.isBlank()) return null
        c.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?", arrayOf("%$who%"), null
        )?.use { if (it.moveToFirst()) return (it.getString(0) ?: who) to (it.getString(1) ?: "").filter { ch -> ch.isDigit() || ch == '+' } }
        return null
    }

    /** Tool "auto_call". */
    fun tool(c: Context, a: JSONObject): String {
        val items = load(c)
        when (a.optString("action").lowercase(Locale.ROOT)) {
            "list" -> {
                val open = items.filter { !it.optBoolean("done") }
                if (open.isEmpty()) return "No automatic calls are scheduled."
                return open.joinToString("\n") {
                    "#${it.optInt("id")} ${fmt(it.optLong("at"))} ${it.optString("name")} (${it.optString("mode")}): ${it.optString("message")}"
                }
            }
            "cancel" -> {
                val id = a.optInt("id", -1)
                val hit = items.filter { !it.optBoolean("done") && (id < 0 || it.optInt("id") == id) }
                hit.forEach { it.put("done", true); c.getSystemService(AlarmManager::class.java).cancel(pi(c, it.optInt("id"))) }
                save(c, items)
                return if (hit.isEmpty()) "Nothing to cancel." else "Cancelled ${hit.size} automatic call(s)."
            }
        }
        val mode = if (a.optString("mode").lowercase(Locale.ROOT).startsWith("call")) "callback" else "say"
        var who = a.optString("who").trim()
        var target: Pair<String, String>? = null
        if (who.isBlank() || who.lowercase(Locale.ROOT) in listOf("last", "missed", "last missed", "jis ki call aayi thi")) {
            target = Missed.lastMissed(c) ?: return "Who should I call? I found no recent missed call."
            who = target.first
        }
        if (target == null) target = resolve(c, who) ?: return "No phone number found for \"$who\"."
        val msg = a.optString("message").trim()
        if (mode == "say" && msg.isBlank()) return "What should Jarvis say on the call?"
        val at = when {
            a.optString("in_minutes").isNotBlank() ->
                System.currentTimeMillis() + ((a.optString("in_minutes").filter { it.isDigit() || it == '.' }.toDoubleOrNull() ?: 0.0) * 60_000).toLong()
            a.optString("at").isNotBlank() -> parseAt(a.optString("at")) ?: return "Couldn't read the time '${a.optString("at")}'."
            else -> System.currentTimeMillis() + 5_000
        }
        val id = sp(c).getInt("next", 1).also { sp(c).edit().putInt("next", it + 1).apply() }
        items.add(
            JSONObject().put("id", id).put("name", target.first).put("number", target.second).put("mode", mode)
                .put("message", msg).put("at", at)
        )
        save(c, items)
        arm(c, id, at)
        val whenTxt = if (at - System.currentTimeMillis() < 60_000) "right now" else "at ${fmt(at)}"
        return "Jarvis will phone ${target.first} $whenTxt " +
            (if (mode == "say") "and tell them: $msg" else "to call back and ask what they wanted") +
            ". Their answer will be recorded and told to the user. (#$id) " +
            "Note: the phone must be on, Jarvis running, and it works best with the phone unlocked."
    }

    private fun fmt(t: Long) = SimpleDateFormat("EEE h:mm a", Locale.US).format(Date(t))

    // ------------------------------------------------------------------ the call itself

    @Suppress("DEPRECATION")
    private fun callState(c: Context): Int = try {
        val tm = c.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        tm.callState
    } catch (_: Exception) { TelephonyManager.CALL_STATE_IDLE }

    private fun inCallRoots(): List<AccessibilityNodeInfo> {
        val svc = JarvisAccessibilityService.instance ?: return emptyList()
        val out = ArrayList<AccessibilityNodeInfo>()
        try { svc.windows?.forEach { w -> w.root?.let { out.add(it) } } } catch (_: Exception) {}
        svc.rootInActiveWindow?.let { out.add(it) }
        return out.filter {
            val p = it.packageName?.toString() ?: ""
            p.contains("dialer", true) || p.contains("incallui", true) || p.contains("telecom", true) ||
                p.contains("contacts", true) || p.contains("phone", true)
        }
    }

    private fun walk(n: AccessibilityNodeInfo?, f: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (n == null) return null
        if (f(n)) return n
        for (i in 0 until n.childCount) walk(n.getChild(i), f)?.let { return it }
        return null
    }

    private val timer = Regex("^\\s*(\\d{1,2}):(\\d{2})(?::(\\d{2}))?\\s*$")
    private val dialingWords = Regex("(?i)(calling|dialing|dialling|ringing|connecting|outgoing call|کال کر رہا|ڈائل)")

    /** Seconds shown by the in-call timer (00:07 -> 7), or null if there is no timer on screen yet. */
    private fun callSeconds(): Int? {
        val clock = SimpleDateFormat("h:mm", Locale.US).format(Date())
        val clock24 = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        for (r in inCallRoots()) {
            var dialing = false
            var secs: Int? = null
            walk(r) { n ->
                val t = (n.text ?: n.contentDescription)?.toString()?.trim() ?: ""
                if (dialingWords.containsMatchIn(t)) dialing = true
                val m = timer.matchEntire(t)
                if (m != null && t != clock && t != clock24) { // not the phone's clock
                    val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt()
                    val c = m.groupValues[3].toIntOrNull()
                    secs = if (c != null) a * 3600 + b * 60 + c else a * 60 + b
                }
                false
            }
            if (dialing) return null // still ringing at their end
            if (secs != null) return secs
        }
        return null
    }

    /**
     * Picked up = the call timer is on screen, "Calling/Ringing" is gone, and the timer is really running
     * (it went up between two looks). Some dialers show a timer while still ringing - that is not answered.
     */
    private fun connected(): Boolean {
        val a = callSeconds() ?: return false
        Thread.sleep(1300)
        val b = callSeconds() ?: return false
        return b > a && a <= 15
    }

    /** After they pick up, people say "Hello?" first: wait for that (or a few seconds of quiet) before talking. */
    @SuppressLint("MissingPermission")
    private fun waitForHello(c: Context) {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) { Thread.sleep(2000); return }
        val r = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, RATE))
        } catch (_: Exception) { Thread.sleep(2000); return }
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); Thread.sleep(2000); return }
        val b = ByteArray(3200)
        var floor = 300.0
        var spoke = 0
        var quietAfter = 0
        val t0 = System.currentTimeMillis()
        try {
            r.startRecording()
            while (System.currentTimeMillis() - t0 < 5000) {
                val n = r.read(b, 0, b.size)
                if (n <= 0) { Thread.sleep(30); continue }
                var sum = 0.0
                var i = 0
                while (i + 1 < n) { val v = (b[i].toInt() and 0xff) or (b[i + 1].toInt() shl 8); sum += v.toDouble() * v; i += 2 }
                val rms = sqrt(sum / (n / 2))
                if (rms > maxOf(floor * 2.5, 450.0)) { spoke += 100; quietAfter = 0 }
                else { floor = floor * 0.95 + rms * 0.05; if (spoke > 0) quietAfter += 100 }
                if (spoke >= 300 && quietAfter >= 700) break // they said "Hello?" and stopped
            }
        } catch (_: Exception) {
        } finally {
            try { r.stop() } catch (_: Exception) {}
            r.release()
        }
    }

    private fun tapInCall(vararg words: String): Boolean {
        for (r in inCallRoots()) {
            val n = walk(r) { x ->
                val t = ((x.contentDescription ?: x.text)?.toString() ?: "").lowercase(Locale.ROOT)
                t.isNotBlank() && words.any { t.contains(it) }
            } ?: continue
            var p: AccessibilityNodeInfo? = n
            var hops = 0
            while (p != null && hops < 4) {
                if (p.isClickable && p.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                p = p.parent; hops++
            }
        }
        return false
    }

    @Suppress("DEPRECATION")
    private fun speaker(c: Context, on: Boolean) {
        try {
            val am = c.getSystemService(AudioManager::class.java)
            am.isSpeakerphoneOn = on
        } catch (_: Exception) {}
        if (on) tapInCall("speaker")
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun hangUp(c: Context) {
        var ok = false
        if (Build.VERSION.SDK_INT >= 28 && c.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
            ok = try {
                val tm = c.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                tm.endCall()
            } catch (_: Exception) { false }
        }
        if (!ok) tapInCall("end call", "hang up", "end", "disconnect")
    }

    /** Records the other person (through the speaker) until they stop talking. */
    @SuppressLint("MissingPermission")
    private fun recordAnswer(c: Context, maxSec: Int, waitSec: Int): ByteArray? {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return null
        var rec: AudioRecord? = null
        for (src in intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
            try {
                val r = AudioRecord(src, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, RATE))
                if (r.state == AudioRecord.STATE_INITIALIZED) { rec = r; break } else r.release()
            } catch (_: Exception) {}
        }
        val ar = rec ?: return null
        val out = java.io.ByteArrayOutputStream()
        val b = ByteArray(3200)
        var floor = 300.0
        var speechMs = 0
        var quiet = 0
        var started = false
        val t0 = System.currentTimeMillis()
        try {
            ar.startRecording()
            while (System.currentTimeMillis() - t0 < maxSec * 1000L) {
                if (callState(c) == TelephonyManager.CALL_STATE_IDLE) break // they hung up
                val n = ar.read(b, 0, b.size)
                if (n <= 0) { Thread.sleep(30); continue }
                out.write(b, 0, n)
                var sum = 0.0
                var i = 0
                while (i + 1 < n) { val v = (b[i].toInt() and 0xff) or (b[i + 1].toInt() shl 8); sum += v.toDouble() * v; i += 2 }
                val rms = sqrt(sum / (n / 2))
                val loud = rms > maxOf(floor * 2.5, 450.0)
                if (!started) {
                    if (loud) started = true
                    else {
                        floor = floor * 0.95 + rms * 0.05
                        if (System.currentTimeMillis() - t0 > waitSec * 1000L) break
                        continue
                    }
                }
                if (loud) { speechMs += 100; quiet = 0 } else quiet += 100
                if (speechMs >= 600 && quiet >= 3500) break // finished talking
            }
        } catch (_: Exception) {
        } finally {
            try { ar.stop() } catch (_: Exception) {}
            ar.release()
        }
        return if (started && speechMs >= 500) out.toByteArray() else null
    }

    private fun wav(pcm: ByteArray): ByteArray {
        val o = java.io.ByteArrayOutputStream()
        fun i32(v: Int) { o.write(v and 0xff); o.write(v shr 8 and 0xff); o.write(v shr 16 and 0xff); o.write(v shr 24 and 0xff) }
        fun i16(v: Int) { o.write(v and 0xff); o.write(v shr 8 and 0xff) }
        o.write("RIFF".toByteArray()); i32(36 + pcm.size); o.write("WAVE".toByteArray())
        o.write("fmt ".toByteArray()); i32(16); i16(1); i16(1); i32(RATE); i32(RATE * 2); i16(2); i16(16)
        o.write("data".toByteArray()); i32(pcm.size); o.write(pcm)
        return o.toByteArray()
    }

    private fun saveAudio(c: Context, name: String, data: ByteArray): File {
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date())
        val safe = name.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifBlank { "call" }
        val dirs = listOf(
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Jarvis/Calls"),
            File(c.getExternalFilesDir(null), "Calls")
        )
        for (d in dirs) {
            try {
                d.mkdirs()
                val f = File(d, "${safe}_$stamp.wav")
                f.writeBytes(data)
                return f
            } catch (_: Exception) {}
        }
        return File(c.filesDir, "${safe}_$stamp.wav").also { it.writeBytes(data) }
    }

    /**
     * Places the call and talks. Runs on Jarvis's own thread (blocks up to ~3 minutes).
     * Returns a short report for the boss.
     */
    @SuppressLint("MissingPermission")
    fun run(c: Context, id: Int, v: Voice): String {
        val items = load(c)
        val job = items.firstOrNull { it.optInt("id") == id } ?: return ""
        if (job.optBoolean("done")) return ""
        job.put("done", true); save(c, items)
        val name = job.optString("name")
        val number = job.optString("number")
        val boss = Prefs.userName(c).ifBlank { "Boss" }
        if (c.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            return report(c, name, "Call nahi ho saki: phone call ki permission band hai.")
        }
        if (callState(c) != TelephonyManager.CALL_STATE_IDLE) {
            // Busy on another call: try again in 5 minutes.
            job.put("done", false).put("at", System.currentTimeMillis() + 5 * 60_000); save(c, items)
            arm(c, id, job.optLong("at"))
            return ""
        }
        if (Unlocker.isLocked(c) && Prefs.autoUnlock(c)) Unlocker.ensureUnlocked(c, "automatic call to $name")
        try {
            (c.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).placeCall(Uri.fromParts("tel", number, null), Bundle())
        } catch (e: Exception) {
            return report(c, name, "Call nahi mil saki: ${e.message?.take(80)}")
        }
        // Wait for them to pick up (up to 45 s).
        val t0 = System.currentTimeMillis()
        var offhookSeen = false
        var answered = false
        while (System.currentTimeMillis() - t0 < 60_000) {
            val st = callState(c)
            if (st == TelephonyManager.CALL_STATE_OFFHOOK) offhookSeen = true
            if (offhookSeen && st == TelephonyManager.CALL_STATE_IDLE) break // rejected / not answered
            if (offhookSeen && connected()) { answered = true; break }
            // No screen control: can't see the call timer, so assume picked up after a while.
            if (offhookSeen && JarvisAccessibilityService.instance == null && System.currentTimeMillis() - t0 > 25_000) { answered = true; break }
            Thread.sleep(400)
        }
        if (!answered) {
            if (callState(c) != TelephonyManager.CALL_STATE_IDLE) hangUp(c)
            Unlocker.relockIfWeUnlocked()
            return report(c, name, "$name ne call nahi uthayi.")
        }
        speaker(c, true)
        Thread.sleep(600)
        waitForHello(c)
        if (callState(c) == TelephonyManager.CALL_STATE_IDLE) {
            Unlocker.relockIfWeUnlocked()
            return report(c, name, "$name ne call uthate hi kaat di.")
        }
        val urdu = Voice.urduVoice
        val bossUr = if (boss.lowercase(Locale.ROOT).contains("sohail")) "سہیل صاحب" else boss
        val bossRo = if (boss.lowercase(Locale.ROOT).contains("sohail")) "Sohail sahab" else boss
        val msg = job.optString("message")
        val intro = if (job.optString("mode") == "callback") {
            if (urdu) "السلام علیکم، یہ جاروس کی آٹومیٹک کال ہے۔ آپ نے $bossUr کو کال کی تھی، انہوں نے مجھے آپ کو کال بیک کرنے کا کہا تھا۔ " +
                "آپ مجھے بتا دیں آپ نے کیا بات کرنی تھی، میں ان تک پہنچا دوں گا۔ جی، بولیے۔"
            else "Assalam o alaikum, ye Jarvis ki automatic call hai. Aap ne $bossRo ko call ki thi, unhon ne mujhe aap ko call back " +
                "karne ka kaha tha. Aap mujhe bata dein aap ne kya baat karni thi, main un tak pohcha dunga. Ji, boliye."
        } else {
            if (urdu) "السلام علیکم، یہ جاروس کی آٹومیٹک کال ہے۔ مجھے $bossUr نے آپ کو یہ بتانے کا کہا ہے: $msg۔ " +
                "اگر آپ ان کے لیے کوئی جواب دینا چاہیں تو ابھی بول دیں، میں ریکارڈ کر کے ان تک پہنچا دوں گا۔"
            else "Assalam o alaikum, ye Jarvis ki automatic call hai. Mujhe $bossRo ne aap ko ye batane ka kaha hai: $msg. " +
                "Agar aap un ke liye koi jawab dena chahein to abhi bol dein, main record kar ke un tak pohcha dunga."
        }
        v.speakAndWait(intro)
        val pcm = if (callState(c) == TelephonyManager.CALL_STATE_IDLE) null
        else recordAnswer(c, maxSec = 75, waitSec = if (job.optString("mode") == "callback") 12 else 8)
        if (callState(c) != TelephonyManager.CALL_STATE_IDLE) {
            v.speakAndWait(if (urdu) "شکریہ، میں ان کو بتا دوں گا۔ اللہ حافظ۔" else "Shukriya, main un ko bata dunga. Allah Hafiz.")
            Thread.sleep(500)
            hangUp(c)
        }
        speaker(c, false)
        Unlocker.relockIfWeUnlocked()
        if (pcm == null) {
            return report(c, name, if (job.optString("mode") == "say") "$name ko message suna diya. Unhon ne koi jawab record nahi karwaya."
            else "$name ko call back ki, lekin unhon ne kuch nahi bataya (ya awaaz record nahi ho saki).")
        }
        val file = saveAudio(c, name, wav(pcm))
        val text = try { VoiceNotes.transcribeCommand(c, wav(pcm)) } catch (_: Exception) { null }?.trim().orEmpty()
        CallNotes.add(c, name, number, "Auto call: " + text.ifBlank { "(recording saved: ${file.name})" })
        return report(
            c, name,
            (if (job.optString("mode") == "say") "$name ko message suna diya. Unhon ne kaha: " else "$name ne bataya: ") +
                text.ifBlank { "(awaaz record ho gayi, lekin likh nahi saka)" } +
                "\nRecording: Downloads/Jarvis/Calls/${file.name}",
            file
        )
    }

    private fun report(c: Context, name: String, text: String, file: File? = null): String {
        ChatLog.add(c, "jarvis", "📞 Auto call — $text")
        Daily.notify(c, "Jarvis call: $name", text + (if (file != null) "" else ""))
        return text
    }
}

/** Alarm for a scheduled automatic call: hands it to Jarvis (which owns the mic and the voice). */
class AutoCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra("id", 0)
        val i = Intent(context, JarvisService::class.java).setAction(JarvisService.ACTION_AUTOCALL).putExtra("id", id)
        try {
            context.startForegroundService(i)
        } catch (_: Exception) {
            Daily.notify(context, "Jarvis call missed", "Jarvis was off, so the automatic call #$id could not be made. Start Jarvis and ask again.")
        }
    }
}
