package com.sohail.ultron

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Real AI pictures. FREE by default through Pollinations.ai (no key, no account).
 * An OpenAI key is optional: if one is set and has credit it is tried first, otherwise the free route is used.
 */
object AiImage {

    /** Free AI picture from Pollinations (Flux model). Throws on failure. */
    private fun freeImage(prompt: String, w: Int, h: Int): ByteArray {
        val q = java.net.URLEncoder.encode(prompt.take(900), "UTF-8").replace("+", "%20")
        val seed = (Math.random() * 1_000_000).toInt()
        var last: Exception? = null
        for (attempt in 0 until 3) {
            val c = URL("https://image.pollinations.ai/prompt/$q?width=$w&height=$h&nologo=true&model=flux&seed=$seed")
                .openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 20000
                c.readTimeout = 150000
                c.setRequestProperty("User-Agent", "JarvisAndroid/1.0")
                val code = c.responseCode
                if (code in 200..299 && (c.contentType ?: "").startsWith("image")) {
                    val bytes = c.inputStream.use { it.readBytes() }
                    if (bytes.size > 2000) return bytes
                }
                last = IOException("free image service answered $code")
                // the free service allows about one picture every 15 seconds
                if (code == 429 || code >= 500) Thread.sleep(16000)
            } catch (e: Exception) {
                last = e
            } finally {
                c.disconnect()
            }
        }
        throw last ?: IOException("free image service not reachable")
    }

    private fun size(a: JSONObject): Pair<Int, Int> {
        val m = Regex("(\\d{3,4})\\s*[xX*]\\s*(\\d{3,4})").find(a.optString("size"))
        val w = m?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(256, 1536) ?: 1024
        val h = m?.groupValues?.get(2)?.toIntOrNull()?.coerceIn(256, 1536) ?: 1024
        return w to h
    }

    private fun freeGenerate(ctx: Context, a: JSONObject, prompt: String, why: String): String {
        val (w, h) = size(a)
        val bytes = try {
            freeImage(prompt, w, h)
        } catch (e: Exception) {
            return "The free AI picture service is busy right now (${e.message}). Try again in a minute."
        }
        val name = a.optString("filename").ifBlank { "jarvis-ai-${System.currentTimeMillis() / 1000}.jpg" }
            .replace(Regex("[^A-Za-z0-9._ -]"), "_").let { if (it.endsWith(".jpg")) it else it.substringBeforeLast('.') + ".jpg" }
        return FileTools.saveBytesPublic(ctx, name, "image/jpeg", bytes, a.optString("open")) +
            " Made free with Pollinations$why. It is shown in the chat."
    }

    /**
     * Makes the picture and, when send_to is given, sends it on WhatsApp right away.
     * engine "gemini" (default when the Gemini app is installed and screen control is on) drives the real
     * Gemini app like in the reel; "quick" uses the free background service.
     */
    fun generate(ctx: Context, a: JSONObject): String {
        val prompt = a.optString("prompt")
        if (prompt.isBlank()) return "Error: no prompt given."
        val sendTo = a.optString("send_to").trim()
        val caption = a.optString("caption").trim()
        val engine = a.optString("engine").trim().lowercase()
        val sendStep = if (sendTo.isNotEmpty()) listOf("Send to $sendTo on WhatsApp") else emptyList()

        if (engine != "quick" && engine != "free" && GeminiApp.usable(ctx)) {
            val r = GeminiApp.makeImage(ctx, prompt, a.optString("filename"), sendStep)
            if (r != null && r.isSuccess) {
                val made = r.getOrThrow()
                if (sendTo.isEmpty()) {
                    TaskPanel.finish()
                    return made.report + " It is shown in the chat."
                }
                val sent = CarSchedule.sendWhatsApp(ctx, made.uri, sendTo, caption, made.mime)
                if (sent.startsWith("Sent")) TaskPanel.finish() else TaskPanel.fail(5, "WhatsApp: not sent")
                return made.report + " " + sent
            }
            // Gemini app route failed half way: say why and fall back to the background service.
            val why = r?.exceptionOrNull()?.message ?: "Gemini app not available"
            val res = makeQuick(ctx, a, prompt, " (the Gemini app didn't work: $why)", sendTo, caption)
            return res
        }
        return makeQuick(ctx, a, prompt, "", sendTo, caption)
    }

    private fun makeQuick(ctx: Context, a: JSONObject, prompt: String, why: String, sendTo: String, caption: String): String {
        val before = Media.last
        val res = generateBackground(ctx, a, prompt, why)
        if (sendTo.isEmpty()) return res
        val out = Media.last
        if (out == null || out === before) return "$res The picture was not made, so nothing was sent."
        return res + " " + CarSchedule.sendWhatsApp(ctx, android.net.Uri.parse(out.uri), sendTo, caption, out.mime)
    }

    private fun generateBackground(ctx: Context, a: JSONObject, prompt: String, why: String): String {
        val key = Prefs.openaiKey(ctx)
        if (key.isBlank()) return freeGenerate(ctx, a, prompt, why)
        val body = JSONObject()
            .put("model", "gpt-image-1")
            .put("prompt", prompt)
            .put("size", a.optString("size", "1024x1024"))
            .put("n", 1)
        val b64 = try {
            postForImage("https://api.openai.com/v1/images/generations", key, body)
        } catch (e: IOException) {
            // OpenAI wants payment / key problem: use the free service instead.
            return freeGenerate(ctx, a, prompt, " (the OpenAI key did not work)")
        }
        val name = a.optString("filename").ifBlank { "jarvis-ai.png" }
            .replace(Regex("[^A-Za-z0-9._ -]"), "_").let { if (it.endsWith(".png")) it else "$it.png" }
        return FileTools.saveBytesPublic(ctx, name, "image/png", Base64.decode(b64, Base64.DEFAULT), a.optString("open"))
    }

    /**
     * Free "AI edit": Gemini looks at the photo and writes a detailed description with the change applied,
     * then the free image service draws a NEW picture from it. Good for style changes (anime, cartoon,
     * painting, new background, different season); it is a re-creation, so faces won't be exactly the same.
     */
    private fun freeEdit(ctx: Context, a: JSONObject, file: java.io.File, prompt: String, why: String): String {
        val gem = Prefs.geminiKey(ctx).ifBlank { if (BuildConfig.FREE) Prefs.claudeKey(ctx) else "" }
        if (gem.isBlank()) return "Free AI photo editing needs the free Gemini key in settings$why."
        val desc = try {
            FreeBrain.imageText(
                file, gem,
                "Write ONE English prompt (max 120 words) for an AI image generator that recreates this photo as " +
                    "closely as possible (people's look, clothes, pose, place, colours, lighting, camera angle) but with " +
                    "this change applied: \"$prompt\". Only output the prompt."
            ).trim()
        } catch (e: Exception) {
            return "Gemini could not look at the photo: ${FreeBrain.friendly(e.message ?: "")}"
        }
        if (desc.isBlank()) return "Gemini could not describe the photo. Try again."
        val bmp = android.graphics.BitmapFactory.decodeFile(file.path)
        val (w, h) = if (bmp != null) {
            val s = 1024f / maxOf(bmp.width, bmp.height)
            ((bmp.width * s).toInt() / 16 * 16) to ((bmp.height * s).toInt() / 16 * 16)
        } else 1024 to 1024
        return freeGenerate(ctx, a.put("size", "${w}x$h"), desc, why) +
            " Note for the user: free AI editing redraws the photo, so faces and small details can change."
    }

    fun edit(ctx: Context, a: JSONObject): String {
        val key = Prefs.openaiKey(ctx)
        val file = Attachments.lastImageFile(ctx)
        if (!file.exists()) return "No picture to edit. Ask the user to attach one with the Attach button first."
        val prompt = a.optString("prompt")
        if (prompt.isBlank()) return "Error: no prompt given."
        if (key.isBlank()) return freeEdit(ctx, a, file, prompt, "")

        val boundary = "----jarvis${System.currentTimeMillis()}"
        val conn = URL("https://api.openai.com/v1/images/edits").openConnection() as HttpURLConnection
        val b64: String
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 120000
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.outputStream.use { os ->
                fun field(name: String, value: String) {
                    os.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
                }
                field("model", "gpt-image-1")
                field("prompt", prompt)
                field("size", a.optString("size", "1024x1024"))
                os.write(
                    "--$boundary\r\nContent-Disposition: form-data; name=\"image[]\"; filename=\"image.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n".toByteArray()
                )
                os.write(file.readBytes())
                os.write("\r\n--$boundary--\r\n".toByteArray())
            }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) return freeEdit(ctx, a, file, prompt, " (the OpenAI key did not work)")
            b64 = JSONObject(text).getJSONArray("data").getJSONObject(0).getString("b64_json")
        } catch (e: Exception) {
            return freeEdit(ctx, a, file, prompt, " (the OpenAI key did not work)")
        } finally {
            conn.disconnect()
        }
        val bytes = Base64.decode(b64, Base64.DEFAULT)
        file.writeBytes(bytes) // chain further edits on the result
        val name = a.optString("filename").ifBlank { "jarvis-ai-edit.png" }
            .replace(Regex("[^A-Za-z0-9._ -]"), "_").let { if (it.endsWith(".png")) it else "$it.png" }
        return FileTools.saveBytesPublic(ctx, name, "image/png", bytes, a.optString("open"))
    }

    private fun postForImage(url: String, key: String, body: JSONObject): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 120000
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IOException(text.take(300))
            return JSONObject(text).getJSONArray("data").getJSONObject(0).getString("b64_json")
        } finally {
            conn.disconnect()
        }
    }
}
