package com.sohail.ultron

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import org.json.JSONObject
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * WhatsApp voice notes -> text. Finds the voice note file WhatsApp just saved (needs "All files access"),
 * then turns it into text with Google's speech recognizer (free, Android 13+), or OpenAI Whisper if an
 * OpenAI key is set and Google can't do it.
 */
object VoiceNotes {

    fun isVoiceNote(text: String): Boolean {
        val t = text.lowercase()
        return text.startsWith("🎤") || text.startsWith("🎤") || t.startsWith("voice message") ||
            t.contains("voice message (") || t.startsWith("audio (") || t.startsWith("🎵")
    }

    fun hasFileAccess(): Boolean = Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()

    private fun dirs(): List<File> {
        val root = Environment.getExternalStorageDirectory()
        return listOf(
            File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes"),
            File(root, "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Voice Notes"),
            File(root, "WhatsApp/Media/WhatsApp Voice Notes")
        ).filter { it.isDirectory }
    }

    private fun docDirs(): List<File> {
        val root = Environment.getExternalStorageDirectory()
        return listOf(
            File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents"),
            File(root, "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Documents"),
            File(root, "WhatsApp/Media/WhatsApp Documents")
        ).filter { it.isDirectory }
    }

    /** The newest document with [ext] saved after `since` (waits up to 20 s for WhatsApp to download it). */
    fun newestDocSince(since: Long, ext: String): File? {
        val end = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < end) {
            val f = docDirs().flatMap { d ->
                (d.listFiles() ?: emptyArray()).flatMap { sub ->
                    if (sub.isDirectory) (sub.listFiles() ?: emptyArray()).toList() else listOf(sub)
                }
            }.filter { it.isFile && it.name.lowercase().endsWith(ext) && it.lastModified() >= since - 20_000 && it.length() > 0 }
                .maxByOrNull { it.lastModified() }
            if (f != null) {
                val size = f.length()
                Thread.sleep(500)
                if (f.length() == size) return f
            }
            Thread.sleep(600)
        }
        return null
    }

    /** The newest voice note saved after `since` (waits up to 15 s for WhatsApp to finish saving it). */
    fun newestSince(since: Long): File? {
        val end = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < end) {
            val f = dirs().flatMap { d -> (d.listFiles() ?: emptyArray()).flatMap { sub ->
                if (sub.isDirectory) (sub.listFiles() ?: emptyArray()).toList() else listOf(sub)
            } }.filter { it.isFile && it.lastModified() >= since - 20_000 && it.length() > 0 && !it.name.endsWith(".nomedia") }
                .maxByOrNull { it.lastModified() }
            if (f != null) {
                // wait until the file stops growing
                val size = f.length()
                Thread.sleep(400)
                if (f.length() == size) return f
            }
            Thread.sleep(500)
        }
        return null
    }

    /** Plays the voice note out loud (media volume) and waits until it finishes. */
    fun play(file: File) {
        val done = CountDownLatch(1)
        var mp: android.media.MediaPlayer? = null
        try {
            mp = android.media.MediaPlayer().apply {
                setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build()
                )
                setDataSource(file.absolutePath)
                setOnCompletionListener { done.countDown() }
                setOnErrorListener { _, _, _ -> done.countDown(); true }
                prepare()
                start()
            }
            val ms = (mp.duration.takeIf { it > 0 } ?: 60_000).toLong()
            done.await(ms + 3000, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
        } finally {
            try { mp?.release() } catch (_: Exception) {}
        }
    }

    /** Main entry: returns the words in the voice note, or null. */
    fun transcribe(ctx: Context, postTime: Long): String? {
        if (!hasFileAccess()) return null
        val file = newestSince(postTime) ?: return null
        return transcribeFile(ctx, file)
    }

    /** What went wrong last time (shown by the jarvis_status tool), e.g. "google: error 7 (no match)". */
    @Volatile
    var lastReport: String = "No voice note handled yet."

    private fun errName(e: Int) = when (e) {
        1 -> "network timeout"; 2 -> "network"; 3 -> "audio"; 4 -> "server"; 5 -> "client"
        6 -> "speech timeout"; 7 -> "no match"; 8 -> "busy"; 9 -> "permission"; 10 -> "too many requests"
        11 -> "server disconnected"; 12 -> "language not supported"; 13 -> "language unavailable"
        14 -> "cannot check support"; 15 -> "cannot listen to download events"; else -> "code $e"
    }

    /** Tries every way we have, in order, and remembers what happened. */
    fun transcribeFile(ctx: Context, file: File): String? {
        val log = ArrayList<String>()
        log.add("file ${file.name} (${file.length() / 1024} KB)")
        val lang = Prefs.language(ctx)
        val attempts = ArrayList<Pair<String, () -> String?>>()
        // Gemini first when a key is set: it is the fastest and understands Urdu + English best.
        val gk = Prefs.geminiKey(ctx)
        if (gk.isNotBlank()) attempts.add("gemini" to { gemini(gk, file, log) })
        attempts.add("google $lang" to { google(ctx, file, false, lang, log) })
        if (Build.VERSION.SDK_INT >= 33 && gk.isBlank()) {
            attempts.add("on-device $lang" to { google(ctx, file, true, lang, log) })
            attempts.add("on-device en-US" to { google(ctx, file, true, "en-US", log) })
        }
        val ok = Prefs.openaiKey(ctx)
        if (ok.isNotBlank()) attempts.add("whisper" to { whisper(ok, file) })
        for ((name, run) in attempts) {
            val r = try { run() } catch (t: Throwable) { log.add("$name: crashed ${t.javaClass.simpleName} ${t.message ?: ""}".take(160)); null }
            if (!r.isNullOrBlank()) {
                log.add("$name: OK")
                lastReport = log.joinToString(" | ")
                return r
            }
            if (log.none { it.startsWith(name) }) log.add("$name: no text")
        }
        if (gk.isBlank() && ok.isBlank()) log.add("tip: add a free Gemini key in Settings → Advanced for reliable voice-note text")
        lastReport = log.joinToString(" | ")
        return null
    }

    // ------------------------------------------------------------------ Google (Android 13+)

    private class Pcm(val bytes: ByteArray, val rate: Int)

    /** Decodes the Opus voice note to 16-bit mono PCM. */
    private fun decode(file: File): Pcm? {
        val ex = MediaExtractor()
        ex.setDataSource(file.absolutePath)
        val track = (0 until ex.trackCount).firstOrNull {
            ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: return null
        ex.selectTrack(track)
        val fmt = ex.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0)
        codec.start()
        val out = java.io.ByteArrayOutputStream()
        val info = MediaCodec.BufferInfo()
        var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var inputDone = false
        var outputDone = false
        val started = System.currentTimeMillis()
        try {
            while (!outputDone && System.currentTimeMillis() - started < 30_000) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = codec.getInputBuffer(i)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = codec.outputFormat
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else if (o >= 0) {
                    val b = codec.getOutputBuffer(o)!!
                    val chunk = ByteArray(info.size)
                    b.position(info.offset)
                    b.get(chunk, 0, info.size)
                    if (channels > 1) {
                        // keep the first channel only
                        val frame = 2 * channels
                        var k = 0
                        while (k + 1 < chunk.size) {
                            out.write(chunk[k].toInt()); out.write(chunk[k + 1].toInt())
                            k += frame
                        }
                    } else out.write(chunk)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
        } finally {
            codec.stop(); codec.release(); ex.release()
        }
        return Pcm(out.toByteArray(), rate)
    }

    private fun google(ctx: Context, file: File, onDevice: Boolean, lang: String, log: MutableList<String>): String? {
        val tag = (if (onDevice) "on-device " else "google ") + lang
        if (Build.VERSION.SDK_INT < 33) { log.add("$tag: needs Android 13+"); return null }
        if (onDevice && !SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)) { log.add("$tag: not available"); return null }
        val pcm = decode(file) ?: run { log.add("$tag: could not decode audio"); return null }
        val pipe = ParcelFileDescriptor.createPipe()
        val result = arrayOf<String?>(null)
        val done = CountDownLatch(1)
        val main = Handler(Looper.getMainLooper())
        var rec: SpeechRecognizer? = null
        main.post {
            try {
                val r = if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx) else SpeechRecognizer.createSpeechRecognizer(ctx)
                rec = r
                r.setRecognitionListener(object : RecognitionListener {
                    override fun onResults(results: Bundle?) {
                        result[0] = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        done.countDown()
                    }
                    override fun onError(error: Int) { log.add("$tag: error ${errName(error)}"); done.countDown() }
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, pcm.rate)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3000)
                }
                r.startListening(i)
            } catch (t: Throwable) {
                log.add("$tag: ${t.javaClass.simpleName}")
                done.countDown()
            }
        }
        // feed the audio in real-time-ish chunks, then close the pipe (= end of audio)
        Thread {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { os ->
                    val chunk = pcm.rate * 2 / 5 // 200 ms
                    var off = 0
                    while (off < pcm.bytes.size) {
                        val n = minOf(chunk, pcm.bytes.size - off)
                        os.write(pcm.bytes, off, n)
                        off += n
                        Thread.sleep(40)
                    }
                    // a little silence so the recognizer finishes
                    os.write(ByteArray(pcm.rate * 2))
                }
            } catch (_: Exception) {
            }
        }.start()
        val audioSec = pcm.bytes.size / (pcm.rate * 2).coerceAtLeast(1)
        done.await((audioSec + 12).toLong().coerceAtMost(60), TimeUnit.SECONDS)
        main.post { try { rec?.destroy() } catch (_: Exception) {} }
        try { pipe[0].close() } catch (_: Exception) {}
        return result[0]
    }

    // ------------------------------------------------------------------ Google Gemini (free key, optional)

    /**
     * "Jarvis, ye note kar do" said in one breath: turns the words recorded right after "Jarvis" (WAV) into text
     * with the free Gemini key. Null if there is no key or it failed (then Jarvis just listens again).
     */
    fun transcribeCommand(ctx: Context, wav: ByteArray): String? {
        val key = Prefs.geminiKey(ctx).ifBlank { if (BuildConfig.FREE) Prefs.claudeKey(ctx) else "" }
        if (key.isBlank()) return null
        val f = File(ctx.cacheDir, "wake_cmd.wav")
        f.writeBytes(wav)
        return gemini(
            key, f, ArrayList(), "audio/wav",
            "This is a short spoken command to a phone assistant called Jarvis, usually Urdu mixed with English. " +
                "Transcribe exactly what was said, in Roman letters (Urdu in English letters), including the word Jarvis " +
                "if it was said. If nothing clear was said after 'Jarvis', output just: Jarvis. Output only the transcript."
        )
    }

    private fun gemini(
        key: String, file: File, log: MutableList<String>, mime: String = "audio/ogg", prompt: String? = null
    ): String? {
        val b64 = android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP)
        val body = JSONObject().put(
            "contents", org.json.JSONArray().put(
                JSONObject().put(
                    "parts", org.json.JSONArray()
                        .put(JSONObject().put("text", prompt ?:
                            "Transcribe this voice message. It is usually Urdu mixed with English (car names, numbers, " +
                                "percent, years), but it can also be Sindhi, Punjabi, Pashto or Saraiki. Write it in Roman " +
                                "letters. If it is Urdu or English, write exactly what was said. If it is Sindhi or another " +
                                "language, write what was said and then its meaning in Roman Urdu in brackets, e.g. " +
                                "'Alto jo schedule moklyo (Alto ka schedule bhejo)'. Keep car names and numbers exact. " +
                                "Output only the transcript."))
                        .put(JSONObject().put("inline_data", JSONObject().put("mime_type", mime).put("data", b64)))
                )
            )
        )
        for (model in geminiModels(key, log)) {
            val conn = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                .openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.connectTimeout = 15000
                conn.readTimeout = 45000
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("x-goog-api-key", key)
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                if (code !in 200..299) {
                    val err = conn.errorStream?.bufferedReader()?.use { it.readText() }?.let {
                        try { JSONObject(it).optJSONObject("error")?.optString("message") } catch (_: Exception) { null }
                    } ?: ""
                    log.add("gemini $model: HTTP $code ${err.take(120)}"); continue
                }
                val j = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val parts = j.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                val text = (0 until (parts?.length() ?: 0)).joinToString(" ") { parts!!.getJSONObject(it).optString("text") }.trim()
                if (text.isNotBlank()) return text
            } catch (e: Exception) {
                log.add("gemini $model: ${e.javaClass.simpleName}")
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    @Volatile
    private var cachedModels: List<String>? = null

    /**
     * Asks Google which models this key can use right now and picks the "flash" text models, newest first,
     * so Jarvis keeps working when Google renames models. Falls back to known names.
     */
    private fun geminiModels(key: String, log: MutableList<String>): List<String> {
        cachedModels?.let { return it }
        val fallback = listOf("gemini-3.6-flash", "gemini-3.5-flash", "gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-flash-latest")
        val found = try {
            val c = URL("https://generativelanguage.googleapis.com/v1beta/models?pageSize=200").openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 20000
            c.setRequestProperty("x-goog-api-key", key)
            if (c.responseCode !in 200..299) {
                log.add("gemini list: HTTP ${c.responseCode}"); emptyList()
            } else {
                val arr = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optJSONArray("models")
                (0 until (arr?.length() ?: 0)).mapNotNull { i ->
                    val m = arr!!.getJSONObject(i)
                    val name = m.optString("name").removePrefix("models/")
                    val methods = m.optJSONArray("supportedGenerationMethods")?.toString() ?: ""
                    val bad = listOf("image", "tts", "live", "native-audio", "embedding", "robotics", "computer", "exp", "translate")
                    if (name.startsWith("gemini") && name.contains("flash") && methods.contains("generateContent") &&
                        bad.none { name.contains(it) }) name else null
                }.sortedWith(compareByDescending<String> { n ->
                    Regex("gemini-(\\d+(?:\\.\\d+)?)").find(n)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
                }.thenBy { if (it.contains("lite")) 1 else 0 }.thenBy { if (it.contains("preview")) 1 else 0 })
            }
        } catch (e: Exception) {
            log.add("gemini list: ${e.javaClass.simpleName}"); emptyList()
        }
        val list = (found.take(3) + fallback).distinct().take(5)
        if (found.isNotEmpty()) cachedModels = list
        return list
    }

    // ------------------------------------------------------------------ OpenAI Whisper (optional)

    private fun whisper(key: String, file: File): String? {
        val boundary = "----jarvis" + System.currentTimeMillis()
        val conn = URL("https://api.openai.com/v1/audio/transcriptions").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 15000
            conn.readTimeout = 60000
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            DataOutputStream(conn.outputStream).use { o ->
                fun field(name: String, value: String) {
                    o.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n")
                    o.write(value.toByteArray(Charsets.UTF_8)); o.writeBytes("\r\n")
                }
                field("model", "whisper-1")
                o.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"note.ogg\"\r\nContent-Type: audio/ogg\r\n\r\n")
                file.inputStream().use { it.copyTo(o) }
                o.writeBytes("\r\n--$boundary--\r\n")
            }
            if (conn.responseCode !in 200..299) return null
            return JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).optString("text").ifBlank { null }
        } finally {
            conn.disconnect()
        }
    }
}
