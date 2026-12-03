package com.sohail.ultron

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * "Ultron, Khizar ko voice message karo ke main 10 minute mein pohanch raha hun": Ultron speaks the message
 * into an audio file (Urdu voice when the phone has one) and sends it on WhatsApp. It arrives as an audio
 * message the person taps to play (not the green-mic recorded kind, which apps can't make).
 */
object VoiceMessage {
    fun tool(c: Context, a: JSONObject): String {
        val to = a.optString("to").trim()
        val text = a.optString("text").trim()
        if (to.isEmpty()) return "Who should get the voice message?"
        if (text.isEmpty()) return "What should the voice message say?"
        TaskPanel.start(c, "Voice message", listOf("Record the message", "Make the audio file", "Send to $to on WhatsApp"))
        val wav = File(c.cacheDir, "voice_msg.wav")
        wav.delete()
        // ElevenLabs voice for the message when it's set up; otherwise the phone voice.
        val eleven = ElevenVoice.toFile(c, text)
        if (eleven == null && !speakToFile(c, text, wav)) {
            TaskPanel.fail(0, "Voice not available")
            return "Couldn't record the voice message (the phone's text-to-speech voice didn't work)."
        }
        TaskPanel.done(0)
        val m4a = File(c.cacheDir, "voice_msg.m4a")
        val audio: Pair<ByteArray, String> = if (eleven != null) eleven.readBytes() to "audio/mpeg" else try {
            wavToM4a(wav, m4a)
            m4a.readBytes() to "audio/mp4"
        } catch (_: Exception) {
            wav.readBytes() to "audio/wav" // fall back to the plain file
        }
        TaskPanel.done(1)
        val ext = when (audio.second) { "audio/mp4" -> "m4a"; "audio/mpeg" -> "mp3"; else -> "wav" }
        FileTools.saveBytesPublic(c, "voice-message-${System.currentTimeMillis() / 1000}.$ext", audio.second, audio.first, "")
        val out = Media.last ?: run { TaskPanel.fail(1, "Not saved"); return "Couldn't save the voice message." }
        val sent = CarSchedule.sendWhatsApp(c, Uri.parse(out.uri), to, "", audio.second)
        if (sent.startsWith("Sent")) TaskPanel.finish() else TaskPanel.fail(2, "Not sent")
        return "Voice message (\"${text.take(80)}\"): $sent"
    }

    /** Text-to-speech into a WAV file; Urdu voice for Urdu script when the phone has one. */
    private fun speakToFile(c: Context, text: String, out: File): Boolean {
        val ready = CountDownLatch(1)
        var ok = false
        val t = TextToSpeech(c.applicationContext) { st -> ok = st == TextToSpeech.SUCCESS; ready.countDown() }
        ready.await(8, TimeUnit.SECONDS)
        if (!ok) { try { t.shutdown() } catch (_: Exception) {}; return false }
        val urdu = text.any { it in '؀'..'ۿ' }
        try {
            t.language = if (urdu && Voice.urduVoice) Locale.forLanguageTag("ur-PK") else Locale.forLanguageTag("en-IN")
            t.setSpeechRate(0.95f)
        } catch (_: Exception) {
        }
        val done = CountDownLatch(1)
        var good = false
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { good = true; done.countDown() }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { done.countDown() }
        })
        t.synthesizeToFile(text, null, out, "vm")
        done.await(60, TimeUnit.SECONDS)
        try { t.shutdown() } catch (_: Exception) {}
        return good && out.exists() && out.length() > 2000
    }

    /** WAV (16-bit PCM) -> AAC in an .m4a file, which WhatsApp sends as an audio message. */
    private fun wavToM4a(wav: File, outFile: File) {
        val bytes = wav.readBytes()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var channels = 1
        var rate = 22050
        var dataStart = 44
        var dataLen = bytes.size - 44
        // walk the RIFF chunks to find "fmt " and "data"
        var p = 12
        while (p + 8 <= bytes.size) {
            val id = String(bytes, p, 4, Charsets.US_ASCII)
            val len = bb.getInt(p + 4)
            if (id == "fmt ") {
                channels = bb.getShort(p + 10).toInt()
                rate = bb.getInt(p + 12)
            } else if (id == "data") {
                dataStart = p + 8
                dataLen = minOf(len, bytes.size - dataStart)
                break
            }
            p += 8 + len + (len and 1)
        }
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 64000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        var muxing = false
        var offset = 0
        var inputDone = false
        val info = MediaCodec.BufferInfo()
        val bytesPerFrame = 2 * channels
        try {
            while (true) {
                if (!inputDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = codec.getInputBuffer(ii)!!
                        buf.clear()
                        val n = minOf(buf.remaining(), dataLen - offset)
                        val pts = (offset / bytesPerFrame).toLong() * 1_000_000L / rate
                        if (n <= 0) {
                            codec.queueInputBuffer(ii, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            buf.put(bytes, dataStart + offset, n)
                            codec.queueInputBuffer(ii, 0, n, pts, 0)
                            offset += n
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxing = true
                    }
                    oi >= 0 -> {
                        val ob = codec.getOutputBuffer(oi)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && muxing) {
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            muxer.writeSampleData(track, ob, info)
                        }
                        codec.releaseOutputBuffer(oi, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            codec.release()
            try { if (muxing) muxer.stop() } catch (_: Exception) {}
            muxer.release()
        }
        if (!outFile.exists() || outFile.length() < 500) throw IllegalStateException("encode failed")
    }
}
