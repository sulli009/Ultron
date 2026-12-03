package com.sohail.ultron

import android.content.Context
import org.json.JSONObject
import java.util.Locale

/** Lets Jarvis read and change its own settings and long-term memory when the user asks. */
object SelfSettings {
    // key -> (prefs rate key, label)
    private val numbers = mapOf(
        "min_down_payment" to ("min_dp" to "Minimum down payment %"),
        "max_financing" to ("max_finance" to "Maximum financing Rs"),
        "cc_limit" to ("cc_limit" to "Engine size limit cc"),
        "max_years_above_cc" to ("max_years_above" to "Max years above the cc limit"),
        "max_years" to ("max_years" to "Max years (other cars)"),
        "kibor" to ("kibor" to "KIBOR %"),
        "margin" to ("margin" to "Margin %"),
        "takaful" to ("takaful" to "Takaful %"),
        "tracker_fee" to ("tracker_fee" to "Monthly tracker fee Rs"),
        "processing_fee" to ("processing_fee" to "Processing fee Rs"),
        "tracker_mgmt" to ("tracker_mgmt" to "Tracker management fee Rs")
    )
    private val defaults = mapOf(
        "min_dp" to 30.0, "max_finance" to 3_000_000.0, "cc_limit" to 1000.0, "max_years_above" to 3.0,
        "max_years" to 5.0, "kibor" to 13.3, "margin" to 6.0, "takaful" to 1.5, "tracker_fee" to 1500.0,
        "processing_fee" to 8000.0, "tracker_mgmt" to 22000.0
    )

    private fun parseNum(v: String): Double? {
        val t = v.lowercase(Locale.ROOT).replace(",", "").replace("rs", "").replace("%", "").replace("cc", "").trim()
        return when {
            t.endsWith("million") -> t.removeSuffix("million").trim().toDoubleOrNull()?.times(1_000_000)
            t.endsWith("m") -> t.removeSuffix("m").trim().toDoubleOrNull()?.times(1_000_000)
            t.endsWith("lakh") || t.endsWith("lac") -> t.removeSuffix("lakh").removeSuffix("lac").trim().toDoubleOrNull()?.times(100_000)
            t.endsWith("years") -> t.removeSuffix("years").trim().toDoubleOrNull()
            t.endsWith("saal") -> t.removeSuffix("saal").trim().toDoubleOrNull()
            else -> t.toDoubleOrNull()
        }
    }

    private fun onOff(v: String) = v.lowercase(Locale.ROOT).trim() in listOf("on", "true", "yes", "1", "haan", "chalu")

    fun tool(ctx: Context, a: JSONObject): String {
        val key = a.optString("key").lowercase(Locale.ROOT).trim()
        val value = a.optString("value").trim()
        if (a.optString("action", "get").lowercase(Locale.ROOT) != "set" || key.isBlank()) {
            val sb = StringBuilder("Current settings:\n")
            for ((k, p) in numbers) sb.append("$k = ${fmt(Prefs.rate(ctx, p.first, defaults[p.first] ?: 0.0))} (${p.second})\n")
            sb.append("user_name = ${Prefs.userName(ctx)}, home_city = ${Prefs.homeCity(ctx)}, vip_contacts = ${Prefs.vipContacts(ctx)}\n")
            sb.append("personality = ${Prefs.personality(ctx)}, namaz_reminders = ${Prefs.namazReminders(ctx)}, daily_report = ${Prefs.dailyReport(ctx)}")
            return sb.toString()
        }
        numbers[key]?.let { (pk, label) ->
            val n = parseNum(value) ?: return "Give a number for $key."
            Prefs.setRate(ctx, pk, fmt(n))
            return "$label set to ${fmt(n)}. Saved permanently."
        }
        when (key) {
            "user_name" -> Prefs.saveProfile(ctx, value, Prefs.homeCity(ctx))
            "home_city" -> Prefs.saveProfile(ctx, Prefs.userName(ctx), value)
            "vip_contacts" -> Prefs.setVipContacts(ctx, value)
            "personality" -> Prefs.setPersonality(ctx, onOff(value))
            "namaz_reminders" -> { Prefs.setNamazReminders(ctx, onOff(value)); Daily.arm(ctx) }
            "daily_report" -> { Prefs.setDailyReport(ctx, onOff(value)); Daily.arm(ctx) }
            "auto_schedule", "schedule_auto" -> Prefs.setScheduleAutoSend(ctx, onOff(value))
            "statement_auto", "auto_statement" -> Prefs.setStatementAutoSend(ctx, onOff(value))
            else -> return "Unknown setting $key."
        }
        return "$key set to $value. Saved permanently."
    }

    fun status(ctx: Context): String {
        fun on(b: Boolean) = if (b) "ON" else "OFF"
        val listeners = android.provider.Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: ""
        val a11y = android.provider.Settings.Secure.getString(ctx.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        fun perm(p: String) = on(ctx.checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED)
        return "Jarvis status:\n" +
            "Notification access (WhatsApp): ${on(listeners.contains(ctx.packageName))}\n" +
            "Screen control (accessibility): ${on(a11y.contains(ctx.packageName))}\n" +
            "All files access (voice notes): ${on(VoiceNotes.hasFileAccess())}\n" +
            "Display over apps: ${on(android.provider.Settings.canDrawOverlays(ctx))}\n" +
            "Mic: ${perm(android.Manifest.permission.RECORD_AUDIO)}, Contacts: ${perm(android.Manifest.permission.READ_CONTACTS)}, " +
            "Calls: ${perm(android.Manifest.permission.CALL_PHONE)}, Phone state: ${perm(android.Manifest.permission.READ_PHONE_STATE)}\n" +
            "Settings: understand voice notes ${on(Prefs.voiceNotes(ctx))}, read WhatsApp aloud ${on(Prefs.monitorEnabled(ctx))} (messages always saved silently in chat), " +
            "auto-send schedules ${on(Prefs.scheduleAutoSend(ctx))}, auto-reply ${on(Prefs.autoReplyEnabled(ctx))}, " +
            "voice lock ${on(Prefs.voiceLock(ctx))}, offline wake word ${on(Prefs.offlineWake(ctx))}\n" +
            "Keys: Gemini ${if (Prefs.geminiKey(ctx).isBlank()) "not set" else "set"}, OpenAI ${if (Prefs.openaiKey(ctx).isBlank()) "not set" else "set"}\n" +
            "Auto-unlock: ${on(Prefs.autoUnlock(ctx))}, PIN saved: ${PinVault.isSet(ctx)}, last: ${Unlocker.lastReport}\n" +
            "Last voice note: ${VoiceNotes.lastReport}" +
            "\nLock screen listening: ${WakeWord.lockReport}; last missed command: ${Voice.lastListenError}" +
            (if (BuildConfig.FREE) "\nFree brain (Gemini/Groq): ${FreeBrain.lastReport}, backup keys: Groq ${if (Prefs.groqKey(ctx).isBlank()) "not set" else "set"}, Cerebras ${if (Prefs.cerebrasKey(ctx).isBlank()) "not set" else "set"}, OpenRouter ${if (Prefs.openRouterKey(ctx).isBlank()) "not set" else "set"}" else "")
    }

    private fun fmt(d: Double) = if (d == Math.floor(d)) d.toLong().toString() else d.toString()

    fun remember(ctx: Context, a: JSONObject): String {
        val lines = Prefs.memory(ctx).lines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        val text = a.optString("text").trim()
        when (a.optString("action", "add").lowercase(Locale.ROOT)) {
            "list" -> {
                val about = if (lines.isEmpty()) "About me: nothing yet." else "About me:\n" + lines.mapIndexed { i, l -> "${i + 1}. $l" }.joinToString("\n")
                val more = listOf("projects", "preferences").joinToString("\n") { k ->
                    val l = BrainMemory.items(ctx, k)
                    k.replaceFirstChar { it.uppercase() } + ": " + (if (l.isEmpty()) "nothing yet" else l.joinToString("; "))
                }
                return "$about\n$more"
            }
            "clear" -> { Prefs.setMemory(ctx, ""); return "Memory cleared." }
            "forget", "delete", "remove" -> {
                val idx = text.trim().removePrefix("#").toIntOrNull()
                val removed = if (idx != null && idx in 1..lines.size) lines.removeAt(idx - 1)
                else lines.firstOrNull { it.contains(text, ignoreCase = true) }?.also { lines.remove(it) }
                Prefs.setMemory(ctx, lines.joinToString("\n"))
                return if (removed == null) "Nothing matched \"$text\"." else "Forgot: $removed"
            }
        }
        if (text.isBlank()) return "What should I remember?"
        val sec = a.optString("section").trim().lowercase(Locale.ROOT)
        if (sec == "projects" || sec == "preferences") {
            BrainMemory.add(ctx, sec, text)
            return "Saved in $sec: $text"
        }
        if (lines.none { it.equals(text, true) }) lines.add(text.take(300))
        Prefs.setMemory(ctx, lines.takeLast(60).joinToString("\n"))
        return "Saved permanently: $text"
    }
}
