package com.sohail.ultron

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** The conversation history (voice and typed), kept privately on the phone. */
object ChatLog {
    private const val MAX = 200
    private fun sp(c: Context) = c.getSharedPreferences("jarvis_chat", Context.MODE_PRIVATE)

    /** One chat line; a picture/video bubble also has its file (uri + mime) and a small thumbnail. */
    class Entry(val who: String, val text: String, val uri: String?, val mime: String?, val thumb: String?)

    /** who = "you" or "jarvis" */
    @Synchronized
    fun add(c: Context, who: String, text: String) {
        if (text.isBlank()) return
        put(c, JSONObject().put("w", who).put("t", text.take(2000)))
    }

    /** Replaces the text of the user's latest line (the exact Roman Urdu copy of what they said arrives later). */
    @Synchronized
    fun replaceLastYou(c: Context, text: String) {
        if (text.isBlank()) return
        val arr = load(c)
        for (i in arr.length() - 1 downTo maxOf(0, arr.length() - 4)) {
            val o = arr.getJSONObject(i)
            if (o.optString("w") == "you" && !o.has("f") && !o.has("th")) {
                o.put("t", text.take(2000))
                sp(c).edit().putString("log", arr.toString()).apply()
                return
            }
        }
    }

    /** A picture or video in the chat (the user's attachment, or a file Ultron made). */
    @Synchronized
    fun addMedia(c: Context, who: String, text: String, uri: String?, mime: String, thumb: String?) {
        if (uri == null && thumb == null) { add(c, who, text); return }
        val o = JSONObject().put("w", who).put("t", text.take(2000)).put("m", mime)
        if (uri != null) o.put("f", uri)
        if (thumb != null) o.put("th", thumb)
        put(c, o)
    }

    @Synchronized
    fun entries(c: Context): List<Entry> {
        val arr = load(c)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Entry(
                o.optString("w"), o.optString("t"),
                o.optString("f").ifBlank { null }, o.optString("m").ifBlank { null }, o.optString("th").ifBlank { null }
            )
        }
    }

    private fun put(c: Context, item: JSONObject) {
        val arr = load(c)
        arr.put(item)
        val trimmed = JSONArray()
        val start = maxOf(0, arr.length() - MAX)
        for (i in start until arr.length()) trimmed.put(arr.getJSONObject(i))
        sp(c).edit().putString("log", trimmed.toString()).apply()
    }

    @Synchronized
    fun all(c: Context): List<Pair<String, String>> {
        val arr = load(c)
        val out = ArrayList<Pair<String, String>>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(o.optString("w") to o.optString("t"))
        }
        return out
    }

    @Synchronized
    fun clear(c: Context) {
        sp(c).edit().remove("log").apply()
    }

    private fun load(c: Context): JSONArray =
        try {
            JSONArray(sp(c).getString("log", "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
}
