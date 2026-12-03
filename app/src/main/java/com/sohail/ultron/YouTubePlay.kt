package com.sohail.ultron

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * "Sultan ro raha hai, lori lagao" -> plays straight away. Finds the first YouTube video for the search on the
 * internet (no typing in the YouTube app, no screen taps), then opens that video in YouTube, which starts playing.
 * Before this, Ultron tried to type the search with screen control and could go round in circles for minutes.
 */
object YouTubePlay {
    fun play(c: Context, query: String): String {
        val q = query.trim()
        if (q.isEmpty()) return "What should I play?"
        val found = try { firstVideo(q) } catch (_: Exception) { null }
        val intent = if (found != null) {
            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=${found.first}"))
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + URLEncoder.encode(q, "UTF-8")))
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            c.startActivity(Intent(intent).setPackage("com.google.android.youtube"))
        } catch (_: Exception) {
            try { c.startActivity(intent) } catch (e: Exception) { return "Couldn't open YouTube: ${e.message}" }
        }
        return if (found != null) "Playing on YouTube: ${found.second}" else
            "Opened YouTube search for '$q' (couldn't pick a video automatically; tap the first one)."
    }

    /** (videoId, title) of the first real video in YouTube's search results. */
    private fun firstVideo(q: String): Pair<String, String>? {
        val c = URL("https://www.youtube.com/results?search_query=" + URLEncoder.encode(q, "UTF-8") + "&hl=en")
            .openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 10000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36")
        c.setRequestProperty("Accept-Language", "en")
        val html = c.inputStream.bufferedReader().use { it.readText() }
        c.disconnect()
        // videoRenderer blocks are real videos (not ads / shorts shelves)
        val m = Regex("\"videoRenderer\":\\{\"videoId\":\"([A-Za-z0-9_-]{11})\".{0,1500}?\"title\":\\{\"runs\":\\[\\{\"text\":\"(.*?)\"")
            .find(html) ?: return Regex("\"videoId\":\"([A-Za-z0-9_-]{11})\"").find(html)?.let { it.groupValues[1] to q }
        return m.groupValues[1] to m.groupValues[2].replace("\\u0026", "&")
    }
}
