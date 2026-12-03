package com.sohail.ultron

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Calendar
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * ElevenLabs voice for Ultron. Returns false whenever it can't speak (no key, no internet,
 * credits finished), and the caller then uses the phone's own voice.
 * Same sentences are cached, so repeated lines cost no credits.
 */
object ElevenVoice {
    @Volatile private var player: MediaPlayer? = null
    @Volatile var lastError = ""

    fun usable(c: Context): Boolean =
        Prefs.elevenOn(c) && Prefs.elevenKey(c).isNotBlank() && !Prefs.elevenOut(c, monthTag())

    private fun monthTag(): String {
        val k = Calendar.getInstance()
        return "${k.get(Calendar.YEAR)}-${k.get(Calendar.MONTH) + 1}"
    }

    private fun cacheFile(c: Context, text: String): File {
        val dir = File(c.cacheDir, "eleven").apply { mkdirs() }
        val key = "${Prefs.elevenVoice(c)}|${Prefs.elevenModel(c)}|$text"
        val h = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dir, "$h.mp3")
    }

    /** Makes (or reuses) the mp3 for this text. Null if ElevenLabs couldn't do it. */
    fun toFile(c: Context, text: String): File? {
        if (!usable(c)) return null
        val t = text.trim().take(2500)
        if (t.isEmpty()) return null
        val f = cacheFile(c, t)
        if (f.exists() && f.length() > 500) return f
        return try {
            val voice = Prefs.elevenVoice(c)
            val url = URL("https://api.elevenlabs.io/v1/text-to-speech/$voice?output_format=mp3_44100_64")
            val con = url.openConnection() as HttpURLConnection
            con.requestMethod = "POST"
            con.connectTimeout = 8000
            con.readTimeout = 30000
            con.doOutput = true
            con.setRequestProperty("xi-api-key", Prefs.elevenKey(c))
            con.setRequestProperty("Content-Type", "application/json")
            con.setRequestProperty("Accept", "audio/mpeg")
            val body = JSONObject().put("text", t).put("model_id", Prefs.elevenModel(c))
            con.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = con.responseCode
            if (code != 200) {
                val err = try { con.errorStream?.bufferedReader()?.readText() ?: "" } catch (_: Exception) { "" }
                lastError = "ElevenLabs $code: ${err.take(160)}"
                // credits finished: stop trying until next month
                if (err.contains("quota", true)) {
                    Prefs.setElevenOut(c, monthTag())
                }
                return null
            }
            val tmp = File(f.path + ".part")
            con.inputStream.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
            tmp.renameTo(f)
            Prefs.addElevenChars(c, monthTag(), t.length)
            trimCache(f.parentFile)
            lastError = ""
            f
        } catch (e: Exception) {
            lastError = "ElevenLabs: ${e.message ?: e.javaClass.simpleName}"
            null
        }
    }

    private fun trimCache(dir: File?) {
        val files = dir?.listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total < 30L * 1024 * 1024) break
            total -= f.length(); f.delete()
        }
    }

    /** Speaks with ElevenLabs and waits until done. False = didn't speak, use the phone voice. */
    fun speakAndWait(c: Context, text: String): Boolean {
        val f = toFile(c, text) ?: return false
        f.setLastModified(System.currentTimeMillis())
        val done = CountDownLatch(1)
        return try {
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            mp.setDataSource(f.path)
            mp.setOnCompletionListener { done.countDown() }
            mp.setOnErrorListener { _, _, _ -> done.countDown(); true }
            mp.prepare()
            player = mp
            mp.start()
            val ms = (mp.duration.takeIf { it > 0 } ?: 60000).toLong() + 3000
            done.await(ms, TimeUnit.MILLISECONDS)
            true
        } catch (e: Exception) {
            lastError = "Play: ${e.message}"
            false
        } finally {
            try { player?.release() } catch (_: Exception) {}
            player = null
        }
    }

    fun stop() {
        try { player?.stop() } catch (_: Exception) {}
    }

    fun usageText(c: Context): String {
        val used = Prefs.elevenChars(c, monthTag())
        val out = if (Prefs.elevenOut(c, monthTag())) " — credits khatam, is mahine phone ki awaaz" else ""
        return "Is mahine: $used / ~10,000 characters$out"
    }
}
