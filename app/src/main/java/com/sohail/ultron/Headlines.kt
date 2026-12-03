package com.sohail.ultron

import java.net.HttpURLConnection
import java.net.URL

/** Today's top headlines from the free Google News feed (Pakistan edition). No key needed. */
object Headlines {
    fun fetch(): List<Pair<String, String>> = try {
        val c = URL("https://news.google.com/rss?hl=en-PK&gl=PK&ceid=PK:en").openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 15000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 JarvisAndroid")
        val xml = c.inputStream.bufferedReader().use { it.readText() }
        c.disconnect()
        Regex("<item>.*?<title>(.*?)</title>.*?<link>(.*?)</link>", RegexOption.DOT_MATCHES_ALL).findAll(xml).map {
            clean(it.groupValues[1]) to clean(it.groupValues[2])
        }.filter { it.first.isNotBlank() }.take(8).toList()
    } catch (_: Exception) {
        emptyList()
    }

    private fun clean(s: String) = s.replace("<![CDATA[", "").replace("]]>", "")
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
        .trim()
}
