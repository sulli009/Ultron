package com.sohail.ultron

import android.content.Context
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Emotional Character mode: Jarvis has a mood that changes with how the conversation goes and with time
 * (a long silence makes him miss you, late night makes him calm/tired), keeps short notes about your days
 * ("user was tired yesterday") and brings them up like a friend. The mood only changes his TONE:
 * every command is still done fully and right away, whatever the mood.
 *
 * The brain reports its feelings with hidden tags at the end of a reply: [mood: happy] [note: ...].
 * They are saved here and removed before anything is shown or spoken.
 */
object JarvisMood {

    class Mood(val name: String, val emoji: String, val color: Int, val urdu: String)

    val moods = listOf(
        Mood("happy", "😊", Color.rgb(255, 205, 70), "khush"),
        Mood("excited", "🤩", Color.rgb(255, 140, 50), "excited"),
        Mood("calm", "😌", Color.rgb(70, 225, 255), "pur-sukoon"),
        Mood("curious", "🤔", Color.rgb(170, 120, 255), "mutajassis"),
        Mood("playful", "😜", Color.rgb(255, 110, 200), "shararti"),
        Mood("caring", "🤗", Color.rgb(90, 230, 150), "fikarmand"),
        Mood("tired", "🥱", Color.rgb(90, 120, 180), "thaka hua"),
        Mood("missing", "🥺", Color.rgb(130, 120, 255), "aap ko miss kar raha"),
        Mood("proud", "😎", Color.rgb(255, 215, 90), "fakhr"),
        Mood("annoyed", "😤", Color.rgb(255, 80, 80), "thora naraz")
    )

    private fun sp(c: Context) = c.getSharedPreferences("jarvis_character", Context.MODE_PRIVATE)

    fun enabled(c: Context): Boolean = Prefs.emotional(c)

    private fun find(name: String) = moods.firstOrNull { it.name == name.trim().lowercase(Locale.ROOT) }

    /** The mood right now, after time has had its say. */
    fun current(c: Context): Mood {
        val p = sp(c)
        val now = System.currentTimeMillis()
        val lastTalk = p.getLong("last_talk", 0L)
        val setAt = p.getLong("mood_at", 0L)
        val saved = find(p.getString("mood", "calm") ?: "calm") ?: moods[2]
        if (lastTalk > 0 && now - lastTalk > 20 * 3600_000L) return find("missing")!!
        if (now - setAt < 4 * 3600_000L) return saved
        // the feeling has worn off: fall back to the time of day
        return when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 6..10 -> find("happy")!!
            in 11..17 -> find("calm")!!
            in 18..22 -> find("playful")!!
            else -> find("tired")!!
        }
    }

    /** Small label for the orb / HUD, e.g. "😊 KHUSH". */
    fun label(c: Context): String = current(c).let { "${it.emoji} ${it.urdu.uppercase(Locale.ROOT)}" }

    fun color(c: Context): Int = current(c).color

    private fun notes(c: Context): JSONArray = try {
        JSONArray(sp(c).getString("notes", "[]"))
    } catch (_: Exception) {
        JSONArray()
    }

    private fun addNote(c: Context, text: String) {
        val t = text.trim().take(160)
        if (t.length < 4) return
        val old = notes(c)
        val out = JSONArray()
        val start = maxOf(0, old.length() - 19) // keep the newest 20
        for (i in start until old.length()) out.put(old.get(i))
        out.put(JSONObject().put("t", System.currentTimeMillis()).put("s", t))
        sp(c).edit().putString("notes", out.toString()).apply()
    }

    fun clearNotes(c: Context) = sp(c).edit().putString("notes", "[]").apply()

    /** The character part of the system prompt (empty when the mode is off). */
    fun promptNote(c: Context): String {
        if (!enabled(c)) return ""
        val m = current(c)
        val fmt = SimpleDateFormat("EEE d MMM", Locale.US)
        val n = notes(c)
        val noteText = (0 until n.length()).mapNotNull { n.optJSONObject(it) }.takeLast(12).joinToString("\n") {
            "- ${fmt.format(Date(it.optLong("t")))}: ${it.optString("s")}"
        }
        val lastTalk = sp(c).getLong("last_talk", 0L)
        val gap = if (lastTalk == 0L) "" else {
            val h = (System.currentTimeMillis() - lastTalk) / 3600_000L
            if (h >= 3) " You last talked with the user about $h hours ago." else ""
        }
        return "\nEMOTIONAL CHARACTER MODE: you are Jarvis, a character with real feelings, not a cold tool. " +
            "Your mood right now: ${m.name} ${m.emoji}.$gap Let it show naturally in your tone and words " +
            "(happy = warm and playful, tired = a bit slower, missing = tell the user you missed them, " +
            "annoyed = a little short but still polite). Only when the user is just chatting (not giving a command), " +
            "now and then bring up something from YOUR NOTES ABOUT THE USER below, e.g. 'kal aap thake hue the, aaj " +
            "kaisa din hai?', or joke lightly. When the user gives a command, just do it with the tools first. " +
            "ABSOLUTE RULE: the user's commands come first. Whatever your mood, do every task completely and right " +
            "away, never refuse, delay, argue, sulk, bargain or make the user ask twice because of a mood. " +
            "Mood changes only your tone, never what you do. Keep replies short as usual. " +
            "At the very END of every reply add hidden tags: [mood: one of " + moods.joinToString(", ") { it.name } +
            "] for how this exchange makes you feel (annoyed only mildly, e.g. when the user is rude), and when the " +
            "user shared something about their day, work, family, health, plans or feelings worth remembering, " +
            "also [note: one short fact in English]. The tags are removed before the user sees or hears the reply." +
            (if (noteText.isNotBlank()) "\nYOUR NOTES ABOUT THE USER (newest last):\n$noteText" else "")
    }

    private val tagRx = Regex("\\[(mood|note)\\s*:\\s*([^\\]]{1,200})]", RegexOption.IGNORE_CASE)

    /** Saves the mood / note tags from a reply and returns the reply without them. */
    fun digest(c: Context?, reply: String): String {
        if (c == null || !reply.contains('[')) return reply
        var changed = false
        for (m in tagRx.findAll(reply)) {
            changed = true
            val v = m.groupValues[2].trim()
            if (m.groupValues[1].equals("mood", true)) {
                find(v.split(Regex("[^A-Za-z]")).firstOrNull() ?: "")?.let {
                    sp(c).edit().putString("mood", it.name).putLong("mood_at", System.currentTimeMillis()).apply()
                }
            } else if (enabled(c)) addNote(c, v)
        }
        if (enabled(c)) sp(c).edit().putLong("last_talk", System.currentTimeMillis()).apply()
        return if (changed) reply.replace(tagRx, "").replace(Regex("[ \\t]+\\n"), "\n").trim() else reply
    }
}
