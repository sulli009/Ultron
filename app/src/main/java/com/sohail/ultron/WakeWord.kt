package com.sohail.ultron

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.AssetManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.SpeakerModel
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sqrt

/**
 * Offline "Ultron" detector (Vosk). It listens to the microphone itself, on the phone, with no
 * internet and no beep. Google's recognizer is only started after "Ultron" has been heard.
 */
class WakeWord(private val ctx: Context) {

    companion object {
        /** For jarvis_status: is the mic really giving sound while the phone is locked? */
        @Volatile var lockReport = "not checked yet (lock the phone and say Ultron once)"
        const val HEARD = 1
        const val STOPPED = 2
        const val UNAVAILABLE = 3
        /** "Ultron kahan ho?" heard offline: ring + flash at once, no internet needed. */
        const val FIND = 4

        private const val ASSET_DIR = "vosk-model"
        private const val READY_MARK = ".ready1"
        private const val RATE = 16000

        // Restricting Vosk to a few words makes it fast and accurate. Words that are not in the
        // model's dictionary are skipped by Vosk, so close-sounding fallbacks are included too.
        // BUG FIX (false wakes): with only "jarvis" + [unk] to choose from, the recogniser pressed almost any word
        // ("jab is", "service", "charges", "travis"...) into "jarvis" with HIGH confidence. Now it also has many
        // everyday sound-alike words, so "jarvis" only wins when it really was "Ultron".
        // "ultron" is NOT in the small Vosk model's dictionary (checked in the build log). Spoken "Ultron" comes out
        // as two words: "ultra on" / "ultra tron" / "all tron". So the name is only accepted when such a PAIR is heard
        // back-to-back in one breath (see nameSpan). Many everyday sound-alike words are included so random speech is
        // not pressed into "ultra"/"tron". Words missing from the dictionary are skipped by Vosk.
        private const val GRAMMAR = "[\"ultra\", \"on\", \"tron\", \"ron\", \"all\", \"alton\", \"alter\", " +
            "\"altar\", \"alright\", \"also\", \"always\", \"ultimate\", \"under\", \"other\", \"only\", " +
            "\"iron\", \"turn\", \"torn\", \"train\", \"tone\", \"run\", \"one\", \"done\", \"won\", " +
            "\"sir\", \"boss\", \"service\", \"office\", \"phone\", \"jab\", \"aur\", \"ab\", \"bhai\", " +
            "\"haan\", \"nahi\", \"acha\", \"theek\", \"kya\", \"yaar\", \"sab\", \"karo\", \"chalo\", " +
            "\"the\", \"a\", \"and\", \"of\", \"to\", \"it\", \"is\", \"this\", \"so\", \"yes\", \"okay\", " +
            "\"hello\", \"kahan\", \"kahaan\", \"kaha\", \"where\", \"are\", \"you\", \"ho\", \"hai\", \"[unk]\"]"
        /** A partial guess containing one of these starts keeping the audio; the final result decides. */
        private val HITS = listOf("ultra", "tron")
        private val FIRST = setOf("ultra", "all", "alton")
        private val SECOND = setOf("on", "tron", "ron")

        /**
         * Finds "Ultron" in Vosk's word list: a FIRST word followed straight away (gap under 0.25 s) by a SECOND word,
         * e.g. "ultra on", "ultra tron", "all tron" ("all on" is NOT accepted, too common). Returns the index of the
         * second word, the lower of the two confidences and the whole name's length in seconds, or null.
         */
        internal fun nameSpan(ws: List<org.json.JSONObject>): Triple<Int, Double, Double>? {
            for (i in 0 until ws.size - 1) {
                val a = ws[i].optString("word"); val b = ws[i + 1].optString("word")
                if (a !in FIRST || b !in SECOND) continue
                if (a == "all" && b == "on") continue
                if (a == "alton" && b == "on") continue
                val gap = ws[i + 1].optDouble("start", 0.0) - ws[i].optDouble("end", 0.0)
                if (gap > 0.25) continue
                val conf = minOf(ws[i].optDouble("conf", 1.0), ws[i + 1].optDouble("conf", 1.0))
                val len = ws[i + 1].optDouble("end", 0.0) - ws[i].optDouble("start", 0.0)
                return Triple(i + 1, conf, len)
            }
            return null
        }

        @Volatile
        private var model: Model? = null
        private val lock = Any()

        /** Loads the model once (copies it out of the APK the first time, a few seconds). */
        fun load(ctx: Context): Model? {
            synchronized(lock) {
                model?.let { return it }
                return try {
                    val dir = unpack(ctx) ?: return null
                    LibVosk.setLogLevel(LogLevel.WARNINGS)
                    Model(dir.absolutePath).also { model = it }
                } catch (_: Throwable) {
                    null
                }
            }
        }

        @Volatile
        private var speaker: SpeakerModel? = null

        /** The small voice-print model used for "only my voice" (optional). */
        fun loadSpeaker(ctx: Context): SpeakerModel? {
            synchronized(lock) {
                speaker?.let { return it }
                return try {
                    val dir = unpack(ctx, "vosk-spk") ?: return null
                    SpeakerModel(dir.absolutePath).also { speaker = it }
                } catch (_: Throwable) {
                    null
                }
            }
        }

        private fun unpack(ctx: Context, assetDir: String = ASSET_DIR): File? {
            val dest = File(ctx.filesDir, assetDir)
            if (File(dest, READY_MARK).exists()) return dest
            val top = ctx.assets.list(assetDir)
            if (top.isNullOrEmpty()) return null
            dest.deleteRecursively()
            copy(ctx.assets, assetDir, dest)
            File(dest, READY_MARK).createNewFile()
            return dest
        }

        private fun copy(am: AssetManager, path: String, dest: File) {
            val kids = am.list(path) ?: emptyArray()
            if (kids.isEmpty()) {
                dest.parentFile?.mkdirs()
                am.open(path).use { input -> FileOutputStream(dest).use { input.copyTo(it) } }
            } else {
                dest.mkdirs()
                for (k in kids) copy(am, "$path/$k", File(dest, k))
            }
        }
    }

    /** What one listen produced: HEARD / STOPPED / UNAVAILABLE, plus the speaker's voice print if known. */
    /** pcm = the audio from just before "Ultron" until you stopped talking (16 kHz mono), for one-breath commands. */
    class Detection(val code: Int, val spk: FloatArray?, val pcm: ByteArray? = null)

    /** Blocks until "Ultron" is heard (HEARD), shouldStop() turns true (STOPPED), or it cannot run (UNAVAILABLE). */
    fun waitFor(shouldStop: () -> Boolean): Int = listen(shouldStop).code

    /**
     * Listens for "Ultron". With withVoice, it keeps listening until the word is finished (up to 2.5 s)
     * so it can also work out WHO said it (a voice print). maxMs > 0 gives up after that long.
     */
    @SuppressLint("MissingPermission")
    fun listen(shouldStop: () -> Boolean, withVoice: Boolean = false, maxMs: Long = 0): Detection {
        val m = load(ctx) ?: return Detection(UNAVAILABLE, null)
        val spkModel = if (withVoice) loadSpeaker(ctx) else null
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return Detection(UNAVAILABLE, null)
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, RATE)
            )
        } catch (_: Exception) {
            return Detection(UNAVAILABLE, null)
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            // the mic is busy (a call, a voice note): wait a little and let the caller try again
            Thread.sleep(1000)
            return Detection(STOPPED, null)
        }
        val recognizer = try {
            Recognizer(m, RATE.toFloat(), GRAMMAR).also { r ->
                r.setWords(true) // word confidences, to tell the real name from lookalike sounds
                if (spkModel != null) r.setSpeakerModel(spkModel)
            }
        } catch (_: Throwable) {
            rec.release()
            return Detection(UNAVAILABLE, null)
        }
        val buf = ByteArray(3200) // 100 ms of audio
        // the last ~2 s of audio, so the words right after "Ultron" are not lost
        val ring = java.util.ArrayDeque<ByteArray>()
        var floor = 400.0
        val recentPeak = java.util.ArrayDeque<Double>()
        val postHit = ArrayList<Double>() // loudness of each 100 ms after "Ultron" was recognised

        /**
         * "Ultron" heard: listen a moment longer. If more words follow ("Ultron, ye note kar do"), keep recording
         * until you stop, so the command arrives whole. If not, return at once so the normal quick listen starts.
         */
        fun heard(spk: FloatArray?): Detection {
            val out = java.io.ByteArrayOutputStream()
            for (b in ring) out.write(b)
            val gate = maxOf(floor * 3.2, 1100.0)
            // BUG FIX: with "only my voice" on, Ultron waits for the end of the word to read the voice print, and
            // by then a one-breath command ("Ultron, kya haal hai") had often already been said and was thrown
            // away. Count the speech that came after the name while we were waiting.
            val already = postHit.drop(5).count { it > gate } * 100
            var speechMs = already
            var quiet = 0
            val t0 = System.currentTimeMillis()
            val b = ByteArray(3200)
            while (System.currentTimeMillis() - t0 < 8000) {
                val n = rec.read(b, 0, b.size)
                if (n <= 0) { Thread.sleep(30); continue }
                out.write(b, 0, n)
                var sum = 0.0
                var i = 0
                while (i + 1 < n) {
                    val v = (b[i].toInt() and 0xff) or (b[i + 1].toInt() shl 8)
                    sum += v.toDouble() * v
                    i += 2
                }
                val rms = sqrt(sum / (n / 2))
                JarvisState.level = (rms / 6000.0).toFloat().coerceIn(0f, 1f)
                val elapsed = System.currentTimeMillis() - t0
                if (elapsed < 450 && already == 0) continue // the end of the word "Ultron" itself
                if (rms > gate) { speechMs += 100; quiet = 0 } else quiet += 100
                // Only the name was said: give control back quickly (the normal listen is faster).
                if (speechMs < 300 && quiet >= 700) return Detection(HEARD, spk, null)
                if (speechMs >= 300 && quiet >= 900) break
            }
            return Detection(HEARD, spk, if (speechMs >= 300) out.toByteArray() else null)
        }
        /**
         * The final result of a phrase that had "jarvis" in it. Returns HEARD (with the command audio if more words
         * followed the name in the same breath) or null if it was not really "Ultron" (low confidence).
         */
        fun decide(json: String, withSpk: Boolean): Detection? {
            val o = try { org.json.JSONObject(json) } catch (_: Exception) { return null }
            val words = o.optJSONArray("result") ?: return null // no word timings = no way to check it: ignore
            val ws = (0 until words.length()).mapNotNull { words.optJSONObject(it) }
            val (ni, conf, len) = nameSpan(ws) ?: return null
            val after = ws.size - 1 - ni
            // "Ultron kahan ho?" / "Ultron where are you": a lost phone, often far away or under a pillow, so the
            // voice is weak. Then the name plus the question word is enough with a lower bar.
            val findWord = ws.drop(ni + 1).take(3).firstOrNull { it.optString("word") in listOf("kahan", "kahaan", "kaha", "where") }
            if (findWord != null && conf >= 0.6 && findWord.optDouble("conf", 1.0) >= 0.6) {
                return Detection(FIND, if (withSpk) voicePrint(json) else null)
            }
            if (conf < 0.86) return null // a lookalike sound, not the name
            // "Ultron" takes about half a second to say; a click or a long mumble is not the name
            if (len > 0 && (len < 0.3 || len > 1.5)) return null
            val spk = if (withSpk) voicePrint(json) else null
            if (after > 0) {
                // "Ultron, Ammi ko call karo" in one breath: the whole phrase is already recorded
                val out = java.io.ByteArrayOutputStream()
                for (b in ring) out.write(b)
                return Detection(HEARD, spk, out.toByteArray())
            }
            return heard(spk) // only the name so far: the command may follow after a short pause
        }

        val started = System.currentTimeMillis()
        var lockedMs = 0L
        var lockedPeak = 0
        var lastLockCheck = 0L
        var locked = false
        var hitAt = 0L
        try {
            rec.startRecording()
            while (!shouldStop()) {
                if (maxMs > 0 && hitAt == 0L && System.currentTimeMillis() - started > maxMs) return Detection(STOPPED, null)
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) {
                    Thread.sleep(50)
                    continue
                }
                // feed the orb a little: loudness 0..1
                var sum = 0.0
                var i = 0
                while (i + 1 < n) {
                    val s = (buf[i].toInt() and 0xff) or (buf[i + 1].toInt() shl 8)
                    sum += s.toDouble() * s
                    i += 2
                }
                JarvisState.level = (sqrt(sum / (n / 2)) / 6000.0).toFloat().coerceIn(0f, 1f)
                ring.addLast(buf.copyOf(n))
                // after "Ultron" was heard keep everything (the command may be long), before that only ~2 s
                while (ring.size > (if (hitAt > 0L) 120 else 20)) ring.removeFirst()
                val rmsNow = sqrt(sum / (n / 2))
                if (hitAt > 0L) postHit.add(rmsNow)
                if (hitAt == 0L) floor = floor * 0.97 + minOf(rmsNow, floor * 3) * 0.03
                recentPeak.addLast(rmsNow)
                while (recentPeak.size > 12) recentPeak.removeFirst()
                // Lock-screen check: some phones silence the mic of background apps when locked.
                val now = System.currentTimeMillis()
                if (now - lastLockCheck > 2000) { lastLockCheck = now; locked = Unlocker.isLocked(ctx) }
                if (locked) {
                    lockedMs += 100
                    lockedPeak = maxOf(lockedPeak, sqrt(sum / (n / 2)).toInt())
                    if (lockedMs % 5000 == 0L) {
                        lockReport = if (lockedPeak < 3) "LOCKED: mic gives only silence - the phone is blocking the mic when locked (check battery/privacy settings)"
                        else "LOCKED: mic works (level $lockedPeak), listening for Ultron"
                        lockedPeak = 0
                    }
                }

                val final = recognizer.acceptWaveForm(buf, n)
                // BUG FIX: Ultron used to wake on the PARTIAL guess, which turns almost any similar sound
                // ("jab is", "service", a reel) into "jarvis". Now a partial guess only starts keeping the audio;
                // the decision is made on the FINAL result of the whole phrase, with the word's confidence.
                if (hitAt > 0L) {
                    val tooLong = System.currentTimeMillis() - hitAt > 9000
                    if (!final && !tooLong) continue
                    val json = if (final) recognizer.result else recognizer.finalResult
                    val d = decide(json, spkModel != null)
                    if (d != null) return d
                    // not really "Ultron": forget it and keep listening
                    hitAt = 0L
                    postHit.clear()
                    while (ring.size > 20) ring.removeFirst()
                    continue
                }
                val raw = if (final) recognizer.result else recognizer.partialResult
                val text = raw.lowercase()
                // Far-away voices / TV: the word must stand out from the room noise to count.
                val loudEnough = (recentPeak.maxOrNull() ?: 0.0) > maxOf(floor * 2.2, 500.0)
                if (!HITS.any { Regex("\\b$it\\b").containsMatchIn(text) }) continue
                if (!loudEnough) {
                    if (!final) recognizer.reset()
                    continue
                }
                if (locked) lockReport = "LOCKED: heard \"Ultron\" at " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date())
                if (final) {
                    decide(raw, spkModel != null)?.let { return it }
                    continue
                }
                hitAt = System.currentTimeMillis()
            }
            return Detection(STOPPED, null)
        } catch (_: Throwable) {
            return Detection(UNAVAILABLE, null)
        } finally {
            try {
                rec.stop()
            } catch (_: Exception) {
            }
            rec.release()
            recognizer.close()
            JarvisState.level = 0f
        }
    }

    /**
     * Records one spoken command with our own mic (instead of Google's), so the speaker can be checked.
     * Waits up to waitSec for speech to start, stops after ~1 s of quiet (max 15 s).
     * Returns the audio (16 kHz mono PCM) and the speaker's voice print, or null if nothing was said.
     */
    @SuppressLint("MissingPermission")
    fun recordCommand(waitSec: Long, shouldStop: () -> Boolean = { false }): Pair<ByteArray, FloatArray?>? {
        val m = load(ctx) ?: return null
        val spkModel = loadSpeaker(ctx) ?: return null
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return null
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, RATE))
        } catch (_: Exception) { return null }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return null }
        val recognizer = try { Recognizer(m, RATE.toFloat(), spkModel) } catch (_: Throwable) { rec.release(); return null }
        val out = java.io.ByteArrayOutputStream()
        val pre = java.util.ArrayDeque<ByteArray>()
        val b = ByteArray(3200)
        var floor = 350.0
        var speechMs = 0
        var quiet = 0
        var started = false
        val t0 = System.currentTimeMillis()
        try {
            rec.startRecording()
            while (!shouldStop()) {
                val n = rec.read(b, 0, b.size)
                if (n <= 0) { Thread.sleep(30); continue }
                var sum = 0.0
                var i = 0
                while (i + 1 < n) {
                    val v = (b[i].toInt() and 0xff) or (b[i + 1].toInt() shl 8)
                    sum += v.toDouble() * v
                    i += 2
                }
                val rms = sqrt(sum / (n / 2))
                JarvisState.level = (rms / 6000.0).toFloat().coerceIn(0f, 1f)
                // softer voices / a fan running used to never count as "speaking" -> nothing recorded
                val loud = rms > maxOf(floor * 2.2, 650.0)
                if (!started) {
                    pre.addLast(b.copyOf(n)); while (pre.size > 4) pre.removeFirst()
                    if (loud) {
                        started = true
                        for (p in pre) { out.write(p); recognizer.acceptWaveForm(p, p.size) }
                    } else {
                        floor = floor * 0.95 + rms * 0.05
                        if (System.currentTimeMillis() - t0 > waitSec * 1000) return null
                        continue
                    }
                }
                out.write(b, 0, n)
                recognizer.acceptWaveForm(b, n)
                if (loud) { speechMs += 100; quiet = 0 } else quiet += 100
                if (quiet >= 1100 && speechMs >= 300) break
                if (out.size() > RATE * 2 * 15) break
            }
            if (speechMs < 300) return null
            return out.toByteArray() to voicePrint(recognizer.finalResult)
        } catch (_: Throwable) {
            return null
        } finally {
            try { rec.stop() } catch (_: Exception) {}
            rec.release()
            recognizer.close()
            JarvisState.level = 0f
        }
    }

    /** Voice print of already-recorded audio (e.g. the words said right after "Ultron"). */
    fun voicePrintOf(pcm: ByteArray): FloatArray? {
        val m = load(ctx) ?: return null
        val spkModel = loadSpeaker(ctx) ?: return null
        return try {
            val r = Recognizer(m, RATE.toFloat(), spkModel)
            try {
                var i = 0
                while (i < pcm.size) { val n = minOf(3200, pcm.size - i); r.acceptWaveForm(pcm.copyOfRange(i, i + n), n); i += n }
                voicePrint(r.finalResult)
            } finally { r.close() }
        } catch (_: Throwable) { null }
    }

    private fun voicePrint(json: String): FloatArray? = try {
        val arr = org.json.JSONObject(json).optJSONArray("spk")
        if (arr == null || arr.length() == 0) null else FloatArray(arr.length()) { arr.getDouble(it).toFloat() }
    } catch (_: Exception) {
        null
    }
}

/** "Only my voice": compares a voice print from the wake word with the user's trained voice. */
object VoiceLock {
    private fun cos(a: FloatArray, b: FloatArray): Double {
        var d = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in 0 until minOf(a.size, b.size)) {
            d += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i]
        }
        return if (na == 0.0 || nb == 0.0) 0.0 else d / (Math.sqrt(na) * Math.sqrt(nb))
    }

    private fun centroid(prints: List<FloatArray>): FloatArray {
        val c = FloatArray(prints[0].size)
        for (p in prints) for (i in c.indices) c[i] += p.getOrElse(i) { 0f } / prints.size
        return c
    }

    /** Saves the training samples and how alike they were to each other. */
    fun train(ctx: android.content.Context, prints: List<FloatArray>) {
        val c = centroid(prints)
        val self = prints.map { cos(it, c) }.average()
        Prefs.saveVoicePrint(ctx, c, self)
    }

    /** Returns null if allowed, or a short reason if this was someone else. */
    /** For "Ultron kahan ho": the owner is far away, so only a clearly different voice is turned away. */
    fun looseOk(ctx: android.content.Context, spk: FloatArray?): Boolean {
        if (!Prefs.voiceLock(ctx)) return true
        val (c, self) = Prefs.voicePrint(ctx) ?: return true
        if (spk == null) return true
        val sc = cos(spk, c)
        Prefs.setVoiceLast(ctx, String.format(java.util.Locale.US, "'Ultron kahan ho': match %.2f", sc))
        return sc >= self * 0.4
    }

    fun check(ctx: android.content.Context, spk: FloatArray?): String? {
        if (!Prefs.voiceLock(ctx)) return null
        val (c, self) = Prefs.voicePrint(ctx) ?: return null // not trained yet: allow
        // A reel / video / song is playing: its sound says "Ultron" too. Then only a clear match with the
        // owner's voice counts (no "too short" free pass, normal strictness).
        val media = (ctx.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager).isMusicActive
        if (media) {
            if (spk == null) {
                Prefs.setVoiceLast(ctx, "Last 'Ultron': media playing and no voice print, ignored")
                return "media"
            }
            val sc = cos(spk, c)
            val need = self * maxOf(0.72, when (Prefs.voiceStrict(ctx)) { "low" -> 0.6; "high" -> 0.85; else -> 0.72 })
            Prefs.setVoiceLast(ctx, String.format(java.util.Locale.US, "Last 'Ultron' (media on): match %.2f, needed %.2f", sc, need))
            return if (sc >= need) null else "media"
        }
        // "Ultron" said quickly/softly gives no voice print at all. Rejecting that made Ultron ignore the owner
        // very often, so let it through (a stranger also has to say the exact word "Ultron").
        if (spk == null) {
            // too short to know who said it: ignore (letting these through made Ultron wake for anyone)
            Prefs.setVoiceLast(ctx, "Last 'Ultron': too short to check, ignored")
            return "no voice print"
        }
        val score = cos(spk, c)
        val factor = when (Prefs.voiceStrict(ctx)) { "low" -> 0.5; "high" -> 0.8; else -> 0.62 }
        val need = self * factor
        Prefs.setVoiceLast(ctx, String.format(java.util.Locale.US, "Last 'Ultron': match %.2f, needed %.2f", score, need))
        if (score < need) return "different voice"
        // Learns your voice over time (near/far, noise, tired voice): move the print a little toward this one.
        // BUG FIX: it used to learn from ANY accepted voice, so after a while it drifted toward other people in the
        // office and let them in. Now it only learns from a clear, strong match.
        if (score >= self * 0.85) {
            val n = FloatArray(c.size) { i -> c[i] * 0.93f + spk[i] * 0.07f }
            Prefs.saveVoicePrint(ctx, n, self * 0.995 + cos(spk, n) * 0.005)
        }
        return null
    }
}
