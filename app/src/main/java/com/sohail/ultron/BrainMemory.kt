package com.sohail.ultron

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Real memory, in four parts (like in the video):
 *  - About me      : who the user is, family, work, things to always keep in mind
 *  - Projects      : what the user is working on (cases, customers, the Jarvis app...)
 *  - Preferences   : how the user likes things done
 *  - Conversations : one line per past conversation, so Jarvis can say "kal humne X ki baat ki thi"
 *
 * Jarvis fills it himself with hidden tags at the end of a reply ([mem: projects: ...], [topic: ...]);
 * they are saved here and removed before anything is shown or spoken. The user can see and delete
 * everything on the Memory screen. The old "remember" list is kept and shown as About me.
 */
object BrainMemory {
    val sections = listOf("about" to "About me", "projects" to "Projects", "preferences" to "Preferences")

    private fun sp(c: Context) = c.getSharedPreferences("jarvis_brain_memory", Context.MODE_PRIVATE)

    fun items(c: Context, section: String): List<String> {
        if (section == "about") return Prefs.memory(c).lines().map { it.trim() }.filter { it.isNotEmpty() }
        return try {
            val a = JSONArray(sp(c).getString(section, "[]"))
            (0 until a.length()).map { a.getString(it) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun setItems(c: Context, section: String, list: List<String>) {
        if (section == "about") Prefs.setMemory(c, list.takeLast(60).joinToString("\n"))
        else sp(c).edit().putString(section, JSONArray(list.takeLast(40)).toString()).apply()
    }

    fun add(c: Context, section: String, text: String) {
        val t = text.trim().replace("\n", " ").take(240)
        if (t.length < 3) return
        val s = sections.firstOrNull { it.first == section.trim().lowercase(Locale.ROOT) }?.first ?: "about"
        val cur = items(c, s).toMutableList()
        // a fact saying nearly the same thing replaces the older one
        cur.removeAll { it.equals(t, true) || (it.length > 12 && t.startsWith(it.take(12), true)) }
        cur.add(t)
        setItems(c, s, cur)
    }

    fun remove(c: Context, section: String, text: String) {
        if (section == "conversations") {
            sp(c).edit().putString("convos", JSONArray(convos(c).filter { it.optString("s") != text }.map { it }).toString()).apply()
            return
        }
        setItems(c, section, items(c, section).filter { it != text })
    }

    fun convos(c: Context): List<JSONObject> = try {
        val a = JSONArray(sp(c).getString("convos", "[]"))
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    } catch (_: Exception) {
        emptyList()
    }

    /** Past-conversation line from what the user said (no extra work for the AI). */
    fun noteUserSaid(c: Context, text: String) {
        val t = text.replace(Regex("\\s+"), " ").trim()
        if (t.length < 6 || t.startsWith("[")) return
        val list = convos(c)
        // within 10 minutes: keep the first line of that conversation (it says what it was about)
        if (list.isNotEmpty() && System.currentTimeMillis() - list.last().optLong("t") < 10 * 60_000L) return
        topic(c, t.take(90))
    }

    /** One line per conversation: a new topic within 10 minutes replaces the last line instead of adding one. */
    private fun topic(c: Context, text: String) {
        val t = text.trim().take(200)
        if (t.length < 4) return
        val list = convos(c).toMutableList()
        val now = System.currentTimeMillis()
        if (list.isNotEmpty() && now - list.last().optLong("t") < 10 * 60_000L) list.removeAt(list.size - 1)
        list.add(JSONObject().put("t", now).put("s", t))
        val a = JSONArray()
        list.takeLast(30).forEach { a.put(it) }
        sp(c).edit().putString("convos", a.toString()).apply()
    }

    fun promptNote(c: Context): String {
        val sb = StringBuilder("\nYOUR MEMORY OF THE USER (use it naturally; never read it out as a list):")
        for ((key, title) in sections) {
            val l = items(c, key)
            if (l.isNotEmpty()) sb.append("\n$title:\n").append(l.takeLast(25).joinToString("\n") { "- $it" })
        }
        val fmt = SimpleDateFormat("EEE d MMM h:mm a", Locale.US)
        val cv = convos(c).takeLast(8)
        if (cv.isNotEmpty()) sb.append("\nPast conversations (newest last):\n")
            .append(cv.joinToString("\n") { "- ${fmt.format(Date(it.optLong("t")))}: ${it.optString("s")}" })
        sb.append(
            "\nMEMORY TAGS: when the user tells you something lasting about themselves, their work/projects or how they " +
                "like things, add at the very end of your reply a hidden tag [mem: about|projects|preferences: short " +
                "fact in English] (one tag per fact, only NEW facts; most replies need none). Tags are removed before " +
                "the user sees or hears anything."
        )
        return sb.toString()
    }

    private val rx = Regex("\\[(mem|topic)\\s*:\\s*([^\\]]{1,300})]", RegexOption.IGNORE_CASE)

    /** Saves [mem: ...] / [topic: ...] tags and returns the reply without them. */
    fun digest(c: Context?, reply: String): String {
        if (c == null || !reply.contains('[')) return reply
        var any = false
        for (m in rx.findAll(reply)) {
            any = true
            val v = m.groupValues[2].trim()
            if (m.groupValues[1].equals("topic", true)) topic(c, v)
            else {
                val sec = v.substringBefore(':').trim().lowercase(Locale.ROOT)
                if (v.contains(':') && sections.any { it.first == sec }) add(c, sec, v.substringAfter(':'))
                else add(c, "about", v)
            }
        }
        return if (any) reply.replace(rx, "").replace(Regex("[ \\t]+\\n"), "\n").trim() else reply
    }
}

/** The Memory screen: About me, Projects, Preferences, Conversations. Tap ✕ to make Jarvis forget a line. */
class MemoryActivity : Activity() {
    private lateinit var col: LinearLayout
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(24), dp(18), dp(30))
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.rgb(5, 10, 18))
            addView(col)
        })
        build()
    }

    private fun build() {
        col.removeAllViews()
        col.addView(TextView(this).apply {
            text = "🧠  REAL MEMORY"; textSize = 20f; letterSpacing = 0.15f; setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        col.addView(TextView(this).apply {
            text = "Jarvis khud yaad rakhta hai. Jo galat ho us par ✕ dabayein."
            textSize = 13f; setTextColor(Color.rgb(140, 160, 190)); setPadding(0, dp(4), 0, dp(10))
        })
        for ((key, title) in BrainMemory.sections) {
            section(title, BrainMemory.items(this, key)) { BrainMemory.remove(this, key, it); build() }
        }
        val fmt = SimpleDateFormat("d MMM, h:mm a", Locale.US)
        section("Past conversations", BrainMemory.convos(this).reversed().map { fmt.format(Date(it.optLong("t"))) + " — " + it.optString("s") }) { line ->
            BrainMemory.remove(this, "conversations", line.substringAfter(" — "))
            build()
        }
    }

    private fun section(title: String, lines: List<String>, forget: (String) -> Unit) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat(); setColor(Color.rgb(10, 19, 32)); setStroke(dp(1), Color.rgb(26, 58, 86))
            }
        }
        box.addView(TextView(this).apply {
            text = title.uppercase(Locale.ROOT) + "  (${lines.size})"
            textSize = 12f; letterSpacing = 0.15f; setTextColor(Color.rgb(70, 225, 255))
        })
        if (lines.isEmpty()) box.addView(TextView(this).apply {
            text = "Abhi kuch nahi."; textSize = 13.5f; setTextColor(Color.rgb(120, 135, 160)); setPadding(0, dp(6), 0, 0)
        })
        for (l in lines) {
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, 0)
                addView(TextView(this@MemoryActivity).apply {
                    text = "•  $l"; textSize = 14f; setTextColor(Color.rgb(225, 232, 242))
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(TextView(this@MemoryActivity).apply {
                    text = "✕"; textSize = 15f; setTextColor(Color.rgb(255, 110, 110)); setPadding(dp(12), 0, dp(4), 0)
                    setOnClickListener { forget(l) }
                })
            })
        }
        col.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        })
    }
}
