package com.sohail.ultron

import android.content.Context

/** The key and settings live only in this app's private storage on the phone. */
object Prefs {
    @Volatile private var app: Context? = null

    private fun sp(c: Context): android.content.SharedPreferences {
        if (app == null) app = c.applicationContext
        return c.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
    }

    // In "Ultron Free" the main brain key is the free Gemini key, so every "is a key set?" check still works.
    fun claudeKey(c: Context): String =
        if (BuildConfig.FREE) geminiKey(c) else sp(c).getString("claude_key", "") ?: ""

    // ElevenLabs voice (elevenlabs.io). Key stays only on the phone.
    fun elevenKey(c: Context): String = sp(c).getString("eleven_key", "") ?: ""
    fun setElevenKey(c: Context, v: String) { sp(c).edit().putString("eleven_key", v.trim()).apply() }
    fun elevenOn(c: Context): Boolean = sp(c).getBoolean("eleven_on", true)
    fun setElevenOn(c: Context, v: Boolean) { sp(c).edit().putBoolean("eleven_on", v).apply() }
    fun elevenVoice(c: Context): String = (sp(c).getString("eleven_voice", "") ?: "").ifBlank { "JBFqnCBsd6RMkjVDRZzb" }
    fun setElevenVoice(c: Context, v: String) { sp(c).edit().putString("eleven_voice", v.trim()).apply() }
    fun elevenModel(c: Context): String = sp(c).getString("eleven_model", "eleven_v3") ?: "eleven_v3"
    fun elevenChars(c: Context, month: String): Int = sp(c).getInt("eleven_chars_$month", 0)
    fun addElevenChars(c: Context, month: String, n: Int) { sp(c).edit().putInt("eleven_chars_$month", elevenChars(c, month) + n).apply() }
    fun elevenOut(c: Context, month: String): Boolean = sp(c).getString("eleven_out", "") == month
    fun setElevenOut(c: Context, month: String) { sp(c).edit().putString("eleven_out", month).apply() }
    fun clearElevenOut(c: Context) { sp(c).edit().remove("eleven_out").apply() }

    // Free Groq key (console.groq.com): backup brain for Ultron Free when Gemini's free limit runs out.
    fun groqKey(c: Context): String = sp(c).getString("groq_key", "") ?: ""
    fun setGroqKey(c: Context, v: String) { sp(c).edit().putString("groq_key", v.trim()).apply() }
    fun groqKeyAny(): String = app?.let { groqKey(it) } ?: ""
    // More free backups for Ultron Free: Cerebras (cloud.cerebras.ai) and OpenRouter free models (openrouter.ai).
    fun cerebrasKey(c: Context): String = sp(c).getString("cerebras_key", "") ?: ""
    fun setCerebrasKey(c: Context, v: String) { sp(c).edit().putString("cerebras_key", v.trim()).apply() }
    fun cerebrasKeyAny(): String = app?.let { cerebrasKey(it) } ?: ""
    fun openRouterKey(c: Context): String = sp(c).getString("openrouter_key", "") ?: ""
    fun setOpenRouterKey(c: Context, v: String) { sp(c).edit().putString("openrouter_key", v.trim()).apply() }
    fun openRouterKeyAny(): String = app?.let { openRouterKey(it) } ?: ""
    // ur-PK understands Urdu and English mixed together best, so it is the default.
    /** Ultron always listens in Urdu (ur-PK also understands English words mixed in). */
    @Suppress("UNUSED_PARAMETER")
    fun language(c: Context): String = "ur-PK"

    // Haiku is much faster; claude-sonnet-5-5 is smarter but slower.
    fun model(c: Context): String =
        (sp(c).getString("model", "claude-haiku-5-5") ?: "claude-haiku-5-5").ifBlank { "claude-haiku-5-5" }

    fun saveModel(c: Context, model: String) {
        sp(c).edit().putString("model", model.trim().ifEmpty { "claude-haiku-5-5" }).apply()
    }

    // Off by default: calls and texts go straight through without a spoken "yes" first.
    fun confirmCallsSms(c: Context): Boolean = sp(c).getBoolean("confirm_calls_sms", false)
    fun setConfirmCallsSms(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("confirm_calls_sms", v).apply()
    }

    // OpenAI key, used only for AI picture generation/editing (optional).
    fun openaiKey(c: Context): String = sp(c).getString("openai_key", "") ?: ""

    // GitHub, used only so Ultron can build you a new Android app (optional).
    fun githubToken(c: Context): String = sp(c).getString("gh_token", "") ?: ""
    fun githubRepo(c: Context): String = sp(c).getString("gh_repo", "") ?: ""

    // Auto-reply to WhatsApp messages while you are away. Off by default.
    fun autoReplyEnabled(c: Context): Boolean = sp(c).getBoolean("auto_reply", false)
    fun setAutoReplyEnabled(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("auto_reply", v).apply()
    }

    // Auto-monitor: Ultron announces new WhatsApp messages out loud, and logs them in the chat, as they arrive.
    // Read new WhatsApp messages OUT LOUD (off by default; messages are always saved silently in the Chat).
    fun monitorEnabled(c: Context): Boolean = sp(c).getBoolean("speak_msgs", false)
    fun setMonitorEnabled(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("speak_msgs", v).apply()
    }

    fun autoReplyMessage(c: Context): String =
        (sp(c).getString("auto_reply_msg", "") ?: "")
            .ifBlank { "I'm away from my phone right now, I'll reply as soon as I can." }

    fun setAutoReplyMessage(c: Context, v: String) {
        sp(c).edit().putString("auto_reply_msg", v.trim()).apply()
    }

    // Optional: only auto-reply until this time of day (24-hour "HH:mm"), blank = always while the switch is on.
    fun autoReplyUntil(c: Context): String = sp(c).getString("auto_reply_until", "") ?: ""
    fun setAutoReplyUntil(c: Context, v: String) {
        sp(c).edit().putString("auto_reply_until", v.trim()).apply()
    }

    // Optional: a one-off expiry timestamp (epoch millis) for "turn auto-reply on for 1 hour" style
    // requests. 0 = no timed expiry set. Checked separately from the daily auto_reply_until time-of-day.
    fun autoReplyExpiresAt(c: Context): Long = sp(c).getLong("auto_reply_expires_at", 0L)
    fun setAutoReplyExpiresAt(c: Context, millis: Long) {
        sp(c).edit().putLong("auto_reply_expires_at", millis).apply()
    }

    // Car price list for finance schedules, one "Name = price" per line.
    // Ex-factory prices collected Nov 2026 (PakWheels / company notices). Lines starting with # are headings.
    const val DEFAULT_CARS = """# Suzuki
Alto VXR = 2994861
Alto VXR AGS = 3166480
Alto VXL AGS = 3326446
Every VXR = 2965200
Cultus VXL = 4359160
Swift GL = 4460160
Swift GL CVT = 4605600
Swift GLX CVT = 4766190
# Toyota
Yaris GLI MT 1.3 = 4649000
Yaris GLI CVT 1.3 = 4809000
Yaris ATIV MT 1.3 = 4829000
Yaris ATIV CVT 1.3 = 5719000
Yaris ATIV X CVT 1.5 Beige = 5999000
Yaris ATIV X CVT 1.5 Black = 6049000
Corolla Altis X MT 1.6 = 6099000
Corolla Altis 1.6 X CVT = 6699000
Corolla Altis X CVT 1.8 = 7029000
Corolla Altis 1.6 X CVT Special Edition = 7339000
Corolla Grande X CVT 1.8 Black = 7709000
Corolla Grande X CVT 1.8 Chestnut = 7749000
Corolla Cross HEV = 9849000
Corolla Cross HEV X = 10299000
# Honda
City 1.2 CVT = 4737000
City Aspire 1.5 CVT = 6069000
City Aspire S 1.5 CVT = 6149000
HR-V VTi-S = 7299000
HR-V eHEV = 9299000
Civic Standard = 8499000
Civic Oriel = 8834000
Civic RS = 10100000
# Changan
Karvaan = 2949000
Karvaan Plus = 3249000
Alsvin 1.3 MT Comfort = 4189000
Alsvin 1.5 DCT Lumiere = 4999000
# KIA
Stonic EX = 5499000
Stonic EX Plus = 5899000"""

    fun carList(c: Context): String {
        val saved = sp(c).getString("car_list", "") ?: ""
        if (saved.isBlank()) return DEFAULT_CARS
        if (sp(c).getBoolean("cars_merged_v1", false)) return saved
            // One time: keep everything the user typed and add the built-in cars they don't have yet.
            fun key(l: String) = l.substringBefore("=").lowercase().replace(Regex("[^a-z0-9]"), "")
            val have = saved.lines().filter { it.contains("=") }.map { key(it) }.toSet()
            val extra = DEFAULT_CARS.lines().filter { !it.contains("=") || key(it) !in have }
            val merged = saved.trim() + "\n" + extra.joinToString("\n")
            sp(c).edit().putString("car_list", merged).putBoolean("cars_merged_v1", true).apply()
            return merged
    }

    fun setCarList(c: Context, v: String) {
        sp(c).edit().putString("car_list", v.trim()).apply()
    }

    // Finance rates (KIBOR %, margin %, takaful %, monthly tracker fee, processing fee, tracker management fee).
    fun rate(c: Context, key: String, def: Double): Double =
        sp(c).getString("rate_$key", null)?.trim()?.toDoubleOrNull() ?: def

    fun setRate(c: Context, key: String, v: String) {
        sp(c).edit().putString("rate_$key", v.trim()).apply()
    }

    // When someone asks for a car schedule on WhatsApp, make it and send the picture back automatically.
    fun scheduleAutoSend(c: Context): Boolean = sp(c).getBoolean("schedule_auto", false)
    fun setScheduleAutoSend(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("schedule_auto", v).apply()
    }

    // When a customer sends a bank statement PDF on WhatsApp, make the 6-month average sheet and send it back.
    fun statementAutoSend(c: Context): Boolean = sp(c).getBoolean("statement_auto", false)
    fun setStatementAutoSend(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("statement_auto", v).apply()
    }

    // "Only my voice": the trained voice print, how alike the training samples were, and strictness.
    fun voiceLock(c: Context): Boolean = sp(c).getBoolean("voice_lock", true)
    fun setVoiceLock(c: Context, v: Boolean) { sp(c).edit().putBoolean("voice_lock", v).apply() }
    fun voiceStrict(c: Context): String = sp(c).getString("voice_strict", "medium") ?: "medium"
    fun setVoiceStrict(c: Context, v: String) { sp(c).edit().putString("voice_strict", v).apply() }
    fun voiceLast(c: Context): String = sp(c).getString("voice_last", "") ?: ""
    fun setVoiceLast(c: Context, v: String) { sp(c).edit().putString("voice_last", v).apply() }

    fun saveVoicePrint(c: Context, print: FloatArray, self: Double) {
        sp(c).edit().putString("voice_print", print.joinToString(",")).putFloat("voice_self", self.toFloat()).apply()
    }

    fun voicePrint(c: Context): Pair<FloatArray, Double>? {
        val s = sp(c).getString("voice_print", "") ?: ""
        if (s.isBlank()) return null
        val arr = s.split(",").mapNotNull { it.toFloatOrNull() }.toFloatArray()
        return if (arr.isEmpty()) null else arr to sp(c).getFloat("voice_self", 0.7f).toDouble()
    }

    fun clearVoicePrint(c: Context) { sp(c).edit().remove("voice_print").remove("voice_self").apply() }

    // Things the user told Ultron to always remember (one per line).
    fun memory(c: Context): String = sp(c).getString("jarvis_memory", "") ?: ""
    fun setMemory(c: Context, v: String) { sp(c).edit().putString("jarvis_memory", v.trim()).apply() }

    // Free Google Gemini key (aistudio.google.com), used to turn voice notes into text reliably.
    fun geminiKey(c: Context): String = sp(c).getString("gemini_key", "") ?: ""
    fun setGeminiKey(c: Context, v: String) { sp(c).edit().putString("gemini_key", v.trim()).apply() }

    // Turn WhatsApp voice notes into text (needs All files access).
    fun voiceNotes(c: Context): Boolean = sp(c).getBoolean("voice_notes", true)
    fun setVoiceNotes(c: Context, v: Boolean) { sp(c).edit().putBoolean("voice_notes", v).apply() }

    // Auto-unlock: Ultron types the (Keystore-encrypted) PIN for its own tasks.
    fun autoUnlock(c: Context): Boolean = sp(c).getBoolean("auto_unlock", false)
    fun setAutoUnlock(c: Context, v: Boolean) { sp(c).edit().putBoolean("auto_unlock", v).apply() }
    fun pinEnc(c: Context): String = sp(c).getString("pin_enc", "") ?: ""
    fun setPinEnc(c: Context, v: String) { sp(c).edit().putString("pin_enc", v).apply() }

    // v7: missed calls, urgent alerts, price watch, backups
    fun missedReply(c: Context): Boolean = sp(c).getBoolean("missed_reply", true)
    fun setMissedReply(c: Context, v: Boolean) { sp(c).edit().putBoolean("missed_reply", v).apply() }
    fun missedMsg(c: Context): String = sp(c).getString("missed_msg", "") ?: ""
    fun setMissedMsg(c: Context, v: String) { sp(c).edit().putString("missed_msg", v.trim()).apply() }
    fun missedOnlyContacts(c: Context): Boolean = sp(c).getBoolean("missed_contacts_only", false)
    fun setMissedOnlyContacts(c: Context, v: Boolean) { sp(c).edit().putBoolean("missed_contacts_only", v).apply() }
    fun callbackRemindMin(c: Context): Int = sp(c).getInt("callback_min", 60)
    fun setCallbackRemindMin(c: Context, v: Int) { sp(c).edit().putInt("callback_min", v).apply() }
    fun urgentAlerts(c: Context): Boolean = sp(c).getBoolean("urgent_alerts", true)
    fun setUrgentAlerts(c: Context, v: Boolean) { sp(c).edit().putBoolean("urgent_alerts", v).apply() }
    fun priceWatch(c: Context): Boolean = sp(c).getBoolean("price_watch", true)
    fun setPriceWatch(c: Context, v: Boolean) { sp(c).edit().putBoolean("price_watch", v).apply() }
    fun autoBackup(c: Context): Boolean = sp(c).getBoolean("auto_backup", true)
    fun setAutoBackup(c: Context, v: Boolean) { sp(c).edit().putBoolean("auto_backup", v).apply() }
    fun lastBackup(c: Context): Long = sp(c).getLong("last_backup", 0L)
    fun setLastBackup(c: Context, v: Long) { sp(c).edit().putLong("last_backup", v).apply() }

    // v6 options
    fun vipContacts(c: Context): String = sp(c).getString("vip", "") ?: ""
    fun setVipContacts(c: Context, v: String) { sp(c).edit().putString("vip", v.trim()).apply() }
    fun dailyReport(c: Context): Boolean = sp(c).getBoolean("daily_report", true)
    fun setDailyReport(c: Context, v: Boolean) { sp(c).edit().putBoolean("daily_report", v).apply() }
    fun batteryAlerts(c: Context): Boolean = sp(c).getBoolean("battery_alerts", true)
    fun setBatteryAlerts(c: Context, v: Boolean) { sp(c).edit().putBoolean("battery_alerts", v).apply() }
    fun namazBefore(c: Context): Int = sp(c).getInt("namaz_before", 10)
    fun setNamazBefore(c: Context, v: Int) { sp(c).edit().putInt("namaz_before", v.coerceIn(0, 60)).apply() }
    fun namazReminders(c: Context): Boolean = sp(c).getBoolean("namaz", false)
    fun setNamazReminders(c: Context, v: Boolean) { sp(c).edit().putBoolean("namaz", v).apply() }
    // Live chat: after every answer the mic opens again, like a real conversation (on by default).
    /** Reminders ring like a Ultron phone call (pick up = Ultron tells you). */
    fun reminderCall(c: Context): Boolean = sp(c).getBoolean("reminder_call", true)
    fun setReminderCall(c: Context, v: Boolean) { sp(c).edit().putBoolean("reminder_call", v).apply() }
    /** Ultron rings you (Ultron call) for urgent/VIP messages, repeated missed calls, low battery. */
    fun jarvisCallsMe(c: Context): Boolean = sp(c).getBoolean("jarvis_calls_me", true)
    fun setJarvisCallsMe(c: Context, v: Boolean) { sp(c).edit().putBoolean("jarvis_calls_me", v).apply() }
    fun handMode(c: Context): Boolean = sp(c).getBoolean("hand_mode", false)
    fun setHandMode(c: Context, v: Boolean) { sp(c).edit().putBoolean("hand_mode", v).apply() }
    fun emotional(c: Context): Boolean = sp(c).getBoolean("emotional2", true)
    fun setEmotional(c: Context, v: Boolean) { sp(c).edit().putBoolean("emotional2", v).apply() }
    fun screenShare(c: Context): Boolean = sp(c).getBoolean("screen_share", false)
    fun setScreenShare(c: Context, v: Boolean) { sp(c).edit().putBoolean("screen_share", v).apply() }
    /** Speak replies during screen share? Off = silent (words on screen + a small vibration). */
    fun screenShareVoice(c: Context): Boolean = sp(c).getBoolean("screen_share_voice", false)
    fun setScreenShareVoice(c: Context, v: Boolean) { sp(c).edit().putBoolean("screen_share_voice", v).apply() }
    fun liveChat(c: Context): Boolean = sp(c).getBoolean("live_chat", true)
    fun setLiveChat(c: Context, v: Boolean) { sp(c).edit().putBoolean("live_chat", v).apply() }

    fun personality(c: Context): Boolean = sp(c).getBoolean("personality", true)
    fun setPersonality(c: Context, v: Boolean) { sp(c).edit().putBoolean("personality", v).apply() }
    fun briefingAfterAlarm(c: Context): Boolean = sp(c).getBoolean("brief_after_alarm", true)
    fun setBriefingAfterAlarm(c: Context, v: Boolean) { sp(c).edit().putBoolean("brief_after_alarm", v).apply() }
    fun callNotes(c: Context): Boolean = sp(c).getBoolean("call_notes", true)
    fun setCallNotes(c: Context, v: Boolean) { sp(c).edit().putBoolean("call_notes", v).apply() }

    // Offline "Ultron" detector (no beep while waiting). Off = the old Google-recognizer loop.
    fun offlineWake(c: Context): Boolean = sp(c).getBoolean("offline_wake", true)
    fun setOfflineWake(c: Context, v: Boolean) { sp(c).edit().putBoolean("offline_wake", v).apply() }

    // Hide the speech recognizer's beep while waiting for "Ultron" (mutes media + system sound only).
    fun hideBeep(c: Context): Boolean = sp(c).getBoolean("hide_beep", true)
    fun setHideBeep(c: Context, v: Boolean) { sp(c).edit().putBoolean("hide_beep", v).apply() }

    // Stronger: also mutes notification sounds while waiting (for phones that beep on that channel).
    fun hideBeepStrong(c: Context): Boolean = sp(c).getBoolean("hide_beep_strong", false)
    fun setHideBeepStrong(c: Context, v: Boolean) { sp(c).edit().putBoolean("hide_beep_strong", v).apply() }

    // Personal: used for greetings and the morning briefing.
    fun userName(c: Context): String = sp(c).getString("user_name", "") ?: ""
    fun homeCity(c: Context): String =
        (sp(c).getString("home_city", "") ?: "").ifBlank { "Hyderabad" }

    fun saveProfile(c: Context, name: String, city: String) {
        sp(c).edit().putString("user_name", name.trim()).putString("home_city", city.trim()).apply()
    }

    fun save(c: Context, claudeKey: String, language: String) {
        if (BuildConfig.FREE) setGeminiKey(c, claudeKey)
        sp(c).edit()
            .apply { if (!BuildConfig.FREE) putString("claude_key", claudeKey.trim()) }
            .putString("lang2", language.trim().ifEmpty { "ur-PK" })
            .apply()
    }

    fun saveExtra(c: Context, openaiKey: String, githubToken: String, githubRepo: String) {
        sp(c).edit()
            .putString("openai_key", openaiKey.trim())
            .putString("gh_token", githubToken.trim())
            .putString("gh_repo", githubRepo.trim())
            .apply()
    }
}
