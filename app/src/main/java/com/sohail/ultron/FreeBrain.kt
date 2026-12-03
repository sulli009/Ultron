package com.sohail.ultron

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * The brain of "Jarvis Free". Takes a request in the same shape ClaudeClient builds (Claude Messages format)
 * and answers it with FREE APIs, returning a Claude-shaped reply so the rest of Jarvis works unchanged.
 *
 *  1. Google Gemini (free key from aistudio.google.com) - main brain: tools, photos, PDFs, web search.
 *  2. Groq (free key from console.groq.com) - backup when Gemini's free limit is used up or Gemini is down.
 */
object FreeBrain {

    @Volatile private var cachedModels: List<String>? = null
    private var idCounter = 0L

    // Speed: the model that answered last is tried first; a model that hit its limit rests for a while,
    // and a model that doesn't exist / isn't free for this key is skipped for the rest of the day.
    @Volatile private var lastGood: String? = null
    private val restUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile private var noThinkingCfg = HashSet<String>()

    /** Short, readable text for an error from the free brains (shown in chat / spoken). */
    fun friendly(msg: String): String = when {
        "NOKEY" in msg -> "Please add your free Gemini key in Settings."
        "API 429" in msg && "no backup key" in msg ->
            "Gemini's free limit is used up for now. Add a free Groq or Cerebras key in Settings as backup, or try again later."
        "API 429" in msg -> "Free AI ki limit abhi khatam hai" +
            (if (Prefs.groqKeyAny().isBlank() && Prefs.openRouterKeyAny().isBlank())
                " aur koi backup key (Groq/OpenRouter) nahi lagi. Settings mein muft Groq key daal dein."
            else ". Backup: " + (Regex("(Groq|OpenRouter|Cerebras)[^:]*: (API \\d{3}[^|;]{0,40})").find(msg)?.let { "${it.groupValues[1]} ${it.groupValues[2]}" }
                ?: "jawab nahi mila") + ". Thori der baad try karein.")
        "API_KEY" in msg || "API 401" in msg || "API 403" in msg -> "A free API key was rejected. Please check it in Settings."
        else -> "Free AI abhi jawab nahi de raha (" +
            // the first model's real error, not the summary
            (Regex("gemini[^:]*: (API \\d{3}[^|;]{0,50})").find(msg)?.groupValues?.get(1)
                ?: Regex("API \\d{3}[^|;]{0,40}").find(msg)?.value ?: msg.take(40)).trim() +
            "). Dobara try karein; masla rahe to 'jarvis status' poochein."
    }

    /** Shown by jarvis_status: which free brain answered and how long it took. */
    @Volatile var lastReport: String = "no request yet"

    private fun resting(m: String) = (restUntil[m] ?: 0L) > System.currentTimeMillis()
    private fun rest(m: String, ms: Long) { restUntil[m] = System.currentTimeMillis() + ms }

    fun messages(body: JSONObject, geminiKey: String, groqKey: String): JSONObject {
        val cerebrasKey = Prefs.cerebrasKeyAny()
        val openRouterKey = Prefs.openRouterKeyAny()
        val errors = ArrayList<String>()
        val t0 = System.currentTimeMillis()
        fun done(who: String, r: JSONObject): JSONObject {
            lastReport = "$who answered in ${(System.currentTimeMillis() - t0) / 100 / 10.0}s" +
                (if (errors.isEmpty()) "" else " (skipped: ${errors.joinToString("; ").take(200)})")
            return r
        }
        if (geminiKey.isNotBlank()) {
            val models = geminiModels(geminiKey)
            val all0 = (listOfNotNull(lastGood?.takeIf { it in models }) + models).distinct()
            // If every model is "resting" after a recent failure, try them anyway rather than failing with nothing.
            val order = all0.filter { !resting(it) }.ifEmpty { all0 }
            for ((i, model) in order.withIndex()) {
                // BUG FIX: trying model after model could take minutes with no sign of life. Show it, and give up
                // on Gemini after ~90 s so the backups (or an honest error) come quickly.
                if (System.currentTimeMillis() - t0 > 90_000L) { errors.add("gave up after 90s"); break }
                JarvisState.progress = if (i == 0) "Soch raha hoon…" else "Gemini busy hai, doosra model try kar raha hoon (${i + 1})…"
                try {
                    val r = gemini(body, geminiKey, model)
                    lastGood = model
                    return done(model, r)
                } catch (e: IOException) {
                    val m = e.message ?: ""
                    errors.add("$model: ${m.take(60)}")
                    // A wrong key fails on every model: don't waste time on the others.
                    if (m.startsWith("API 400") && m.contains("API_KEY", true)) break
                    if (m.startsWith("API 401") || m.startsWith("API 403")) break
                    when {
                        m.startsWith("API 429") -> rest(model, if (m.contains("day", true)) 3_600_000L else 60_000L)
                        m.startsWith("API 404") || m.contains("free_tier", true) -> rest(model, 6 * 3_600_000L)
                        m.startsWith("API 400") -> {} // this request's fault, not the model's: don't block the model
                        else -> rest(model, 20_000L)
                    }
                    if (lastGood == model) lastGood = null
                }
            }
        }
        // Free backups, all OpenAI-style: Groq, then Cerebras, then OpenRouter's free models.
        val backups = ArrayList<Triple<String, String, String>>() // name, url, key
        if (groqKey.isNotBlank()) backups.add(Triple("Groq", "https://api.groq.com/openai/v1", groqKey))
        if (cerebrasKey.isNotBlank()) backups.add(Triple("Cerebras", "https://api.cerebras.ai/v1", cerebrasKey))
        if (openRouterKey.isNotBlank()) backups.add(Triple("OpenRouter", "https://openrouter.ai/api/v1", openRouterKey))
        for ((name, base, key) in backups) {
            for (model in backupModels(name, base, key)) {
                val tag = "$name $model"
                if (resting(tag)) continue
                try {
                    return done(tag, openAi(body, base, key, model))
                } catch (e0: IOException) {
                    var e = e0
                    // Free Groq/OpenRouter take only small requests: try again with a slimmed-down one.
                    val m0 = e0.message ?: ""
                    if (m0.startsWith("API 413") || m0.contains("too large", true) || m0.contains("tokens per minute", true) ||
                        m0.contains("context", true)
                    ) {
                        try { return done("$tag (slim)", openAi(slim(body), base, key, model)) } catch (e2: IOException) { e = e2 }
                    }
                    val m = e.message ?: ""
                    errors.add("$tag: ${m.take(60)}")
                    if (m.startsWith("API 401") || m.startsWith("API 403")) break
                    rest(tag, if (m.startsWith("API 413")) 10 * 60_000L else if (m.startsWith("API 404")) 6 * 3_600_000L else 60_000L)
                }
            }
        }
        lastReport = "failed after ${(System.currentTimeMillis() - t0) / 1000}s: ${errors.joinToString("; ").take(250)}"
        if (geminiKey.isBlank() && backups.isEmpty()) {
            throw IOException("API 401 NOKEY: Please add a free Gemini key (aistudio.google.com) in Settings.")
        }
        val all = errors.joinToString(" | ")
        // Every model answered, just with nothing: don't call that "not reachable".
        if (errors.isNotEmpty() && errors.all { it.contains("empty answer") }) {
            return JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text")
                .put("text", "Maaf kijiye, is ka jawab nahi ban saka. Thora mukhtalif tareeqe se dobara kahiye.")))
                .put("stop_reason", "end_turn")
        }
        // Keep the "API 429" shape so ClaudeClient waits a little and retries.
        throw IOException(
            if (all.contains("API 429")) "API 429: free limit reached for now${if (backups.isEmpty()) " (no backup key set)" else ""}. $all"
            else "API 503: free AI not reachable. $all"
        )
    }

    // ------------------------------------------------------------------ Gemini (native API)

    private fun geminiModels(key: String): List<String> {
        cachedModels?.let { return it }
        val fallback = listOf("gemini-flash-latest", "gemini-flash-lite-latest", "gemini-3.5-flash", "gemini-3.5-flash-lite")
        val found = try {
            val c = URL("https://generativelanguage.googleapis.com/v1beta/models?pageSize=200").openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 20000
            c.setRequestProperty("x-goog-api-key", key)
            if (c.responseCode !in 200..299) emptyList() else {
                val arr = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optJSONArray("models")
                (0 until (arr?.length() ?: 0)).mapNotNull { i ->
                    val m = arr!!.getJSONObject(i)
                    val name = m.optString("name").removePrefix("models/")
                    val methods = m.optJSONArray("supportedGenerationMethods")?.toString() ?: ""
                    val bad = listOf("image", "tts", "live", "audio", "embedding", "robotics", "computer", "exp", "translate", "thinking")
                    if (name.startsWith("gemini") && name.contains("flash") && methods.contains("generateContent") &&
                        bad.none { name.contains(it) }) name else null
                }.sortedWith(compareByDescending<String> { n ->
                    Regex("gemini-(\\d+(?:\\.\\d+)?)").find(n)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
                }.thenBy { if (it.contains("lite")) 1 else 0 }.thenBy { if (it.contains("preview")) 1 else 0 })
            }
        } catch (_: Exception) {
            emptyList()
        }
        // Newest full Flash first, then a Lite model (separate free limit), then known names.
        val full = found.filter { !it.contains("lite") }.take(2)
        val lite = found.filter { it.contains("lite") }.take(1)
        val list = (full + lite + fallback).distinct().take(5)
        if (found.isNotEmpty()) cachedModels = list
        return list
    }

    private fun gemini(body: JSONObject, key: String, model: String): JSONObject {
        val req = JSONObject()
        val system = body.optString("system")
        if (system.isNotBlank()) req.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))

        // Tools: normal (phone) tools become function declarations; Claude's web_search becomes Google Search.
        val tools = body.optJSONArray("tools")
        if (tools != null && tools.length() > 0) {
            val decls = JSONArray()
            var search = false
            for (i in 0 until tools.length()) {
                val t = tools.getJSONObject(i)
                if (t.optString("type").startsWith("web_search")) { search = true; continue }
                val d = JSONObject().put("name", t.getString("name")).put("description", t.optString("description"))
                t.optJSONObject("input_schema")?.let { s ->
                    if ((s.optJSONObject("properties")?.length() ?: 0) > 0) d.put("parameters", cleanSchema(s))
                }
                decls.put(d)
            }
            val arr = JSONArray()
            if (decls.length() > 0) arr.put(JSONObject().put("functionDeclarations", decls))
            else if (search) arr.put(JSONObject().put("google_search", JSONObject()))
            if (arr.length() > 0) req.put("tools", arr)
        }

        // Conversation.
        val names = HashMap<String, String>() // tool_use id -> tool name
        val contents = JSONArray()
        val msgs = body.optJSONArray("messages") ?: JSONArray()
        for (i in 0 until msgs.length()) {
            val m = msgs.getJSONObject(i)
            val role = if (m.optString("role") == "assistant") "model" else "user"
            val parts = JSONArray()
            val c = m.opt("content")
            if (c is String) parts.put(JSONObject().put("text", c.ifBlank { "..." }))
            else if (c is JSONArray) for (j in 0 until c.length()) {
                val b = c.getJSONObject(j)
                when (b.optString("type")) {
                    "text" -> if (b.optString("text").isNotBlank()) parts.put(JSONObject().put("text", b.optString("text")))
                    "image", "document" -> inline(b)?.let { parts.put(it) }
                    "video" -> videoPart(b, key)?.let { parts.put(it) }
                    "tool_use" -> {
                        names[b.optString("id")] = b.optString("name")
                        val p = JSONObject().put(
                            "functionCall",
                            JSONObject().put("name", b.optString("name")).put("args", b.optJSONObject("input") ?: JSONObject())
                        )
                        b.optString("sig").takeIf { it.isNotBlank() }?.let { p.put("thoughtSignature", it) }
                        parts.put(p)
                    }
                    "tool_result" -> {
                        val name = names[b.optString("tool_use_id")] ?: "tool"
                        val extra = ArrayList<JSONObject>()
                        val text = resultText(b.opt("content")) { img -> inline(img)?.let { extra.add(it) } }
                        parts.put(
                            JSONObject().put(
                                "functionResponse",
                                JSONObject().put("name", name).put("response", JSONObject().put("result", text))
                            )
                        )
                        for (x in extra) parts.put(x)
                    }
                }
            }
            if (parts.length() == 0) parts.put(JSONObject().put("text", "..."))
            contents.put(JSONObject().put("role", role).put("parts", parts))
        }
        req.put("contents", contents)
        // Thinking models count their thinking in the output budget, so give them room.
        val gen = JSONObject().put("maxOutputTokens", maxOf(body.optInt("max_tokens", 1024), 8192))
        // Long "thinking" is what makes Gemini slow: keep it to the minimum for a quick voice assistant.
        if (model !in noThinkingCfg) {
            val ver = Regex("gemini-(\\d+)").find(model)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            gen.put(
                "thinkingConfig",
                if (ver >= 3) JSONObject().put("thinkingLevel", "low") else JSONObject().put("thinkingBudget", 0)
            )
        }
        req.put("generationConfig", gen)

        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        val resp = try {
            postJson(url, req, mapOf("x-goog-api-key" to key))
        } catch (e: IOException) {
            // Some models must think: ask again without the setting, and remember that.
            if ((e.message ?: "").startsWith("API 400") && gen.has("thinkingConfig")) {
                noThinkingCfg = HashSet(noThinkingCfg).apply { add(model) }
                gen.remove("thinkingConfig")
                postJson(url, req, mapOf("x-goog-api-key" to key))
            } else throw e
        }

        // Back to Claude shape.
        val out = JSONArray()
        var calls = 0
        val cand = resp.optJSONArray("candidates")?.optJSONObject(0)
        val parts = cand?.optJSONObject("content")?.optJSONArray("parts") ?: JSONArray()
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            if (p.optBoolean("thought")) continue
            val fc = p.optJSONObject("functionCall")
            if (fc != null) {
                calls++
                val b = JSONObject().put("type", "tool_use").put("id", newId())
                    .put("name", fc.optString("name")).put("input", fc.optJSONObject("args") ?: JSONObject())
                p.optString("thoughtSignature").takeIf { it.isNotBlank() }?.let { b.put("sig", it) }
                out.put(b)
            } else if (p.optString("text").isNotBlank()) {
                out.put(JSONObject().put("type", "text").put("text", p.optString("text")))
            }
        }
        if (out.length() == 0) {
            val why = cand?.optString("finishReason") ?: resp.optJSONObject("promptFeedback")?.optString("blockReason") ?: ""
            // Empty / broken answers: let the next free model try instead of showing nothing.
            if (why == "MAX_TOKENS" || why.isBlank() || why == "STOP" || why == "MALFORMED_FUNCTION_CALL" ||
                why == "UNEXPECTED_TOOL_CALL" || why == "OTHER"
            ) throw IOException("API 503: Gemini gave an empty answer ($why)")
            out.put(JSONObject().put("type", "text").put("text", "Sorry, I can't answer that one."))
        }
        return JSONObject().put("content", out).put("stop_reason", if (calls > 0) "tool_use" else "end_turn")
    }

    /** Gemini accepts only a simple part of JSON Schema. */
    private fun cleanSchema(s: JSONObject): JSONObject {
        val o = JSONObject()
        for (k in listOf("type", "description", "enum", "required", "format", "nullable")) if (s.has(k)) o.put(k, s.get(k))
        if (o.optJSONArray("required")?.length() == 0) o.remove("required")
        s.optJSONObject("properties")?.let { props ->
            val np = JSONObject()
            for (k in props.keys()) np.put(k, props.optJSONObject(k)?.let { cleanSchema(it) } ?: JSONObject().put("type", "string"))
            o.put("properties", np)
        }
        s.optJSONObject("items")?.let { o.put("items", cleanSchema(it)) }
        return o
    }

    private fun inline(b: JSONObject): JSONObject? {
        val src = b.optJSONObject("source") ?: return null
        if (src.optString("type") != "base64") {
            return if (src.has("data")) JSONObject().put("text", src.optString("data")) else null
        }
        return JSONObject().put(
            "inlineData",
            JSONObject().put("mimeType", src.optString("media_type")).put("data", src.optString("data"))
        )
    }

    // ------------------------------------------------------------------ videos (Gemini Files API)

    /** path|size|modified -> Gemini file uri (files live 48 hours on Google's side; we reuse them for 40). */
    private val uploaded = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()

    /** A Gemini part for a video block: uploaded once to Gemini's free file store, then referenced. */
    private fun videoPart(b: JSONObject, key: String): JSONObject? {
        val f = java.io.File(b.optString("path"))
        if (!f.exists()) return null
        val mime = b.optString("media_type").ifBlank { "video/mp4" }
        return try {
            JSONObject().put("fileData", JSONObject().put("mimeType", mime).put("fileUri", uploadVideo(f, mime, key)))
        } catch (e: Exception) {
            // Upload failed: small videos can still go inside the request itself.
            if (f.length() <= 14L * 1024 * 1024) JSONObject().put(
                "inlineData", JSONObject().put("mimeType", mime)
                    .put("data", android.util.Base64.encodeToString(f.readBytes(), android.util.Base64.NO_WRAP))
            ) else null
        }
    }

    /** Uploads a video file to Gemini (resumable upload), waits until it is ready, returns its uri. */
    fun uploadVideo(f: java.io.File, mime: String, key: String): String {
        val id = "${f.path}|${f.length()}|${f.lastModified()}"
        uploaded[id]?.let { (uri, at) -> if (System.currentTimeMillis() - at < 40 * 3_600_000L) return uri }
        val start = URL("https://generativelanguage.googleapis.com/upload/v1beta/files").openConnection() as HttpURLConnection
        val uploadUrl: String
        try {
            start.requestMethod = "POST"
            start.connectTimeout = 15000
            start.readTimeout = 30000
            start.doOutput = true
            start.setRequestProperty("x-goog-api-key", key)
            start.setRequestProperty("X-Goog-Upload-Protocol", "resumable")
            start.setRequestProperty("X-Goog-Upload-Command", "start")
            start.setRequestProperty("X-Goog-Upload-Header-Content-Length", f.length().toString())
            start.setRequestProperty("X-Goog-Upload-Header-Content-Type", mime)
            start.setRequestProperty("Content-Type", "application/json")
            start.outputStream.use {
                it.write(JSONObject().put("file", JSONObject().put("display_name", f.name)).toString().toByteArray())
            }
            if (start.responseCode !in 200..299) {
                throw IOException("API ${start.responseCode}: video upload refused " +
                    (start.errorStream?.bufferedReader()?.use { it.readText() } ?: "").take(120))
            }
            uploadUrl = start.getHeaderField("x-goog-upload-url") ?: throw IOException("API 503: no upload url")
        } finally {
            start.disconnect()
        }
        val up = URL(uploadUrl).openConnection() as HttpURLConnection
        var name: String
        var uri: String
        var state: String
        try {
            up.requestMethod = "POST"
            up.connectTimeout = 15000
            up.readTimeout = 300000
            up.doOutput = true
            up.setFixedLengthStreamingMode(f.length())
            up.setRequestProperty("X-Goog-Upload-Offset", "0")
            up.setRequestProperty("X-Goog-Upload-Command", "upload, finalize")
            f.inputStream().use { input -> up.outputStream.use { input.copyTo(it, 256 * 1024) } }
            val text = (if (up.responseCode in 200..299) up.inputStream else up.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (up.responseCode !in 200..299) throw IOException("API ${up.responseCode}: video upload failed ${text.take(120)}")
            val file = JSONObject(text).getJSONObject("file")
            name = file.optString("name")
            uri = file.optString("uri")
            state = file.optString("state")
        } finally {
            up.disconnect()
        }
        // Google needs a little time to process a video before it can be used.
        val until = System.currentTimeMillis() + 180_000L
        while (state == "PROCESSING" && System.currentTimeMillis() < until) {
            Thread.sleep(2500)
            val c = URL("https://generativelanguage.googleapis.com/v1beta/$name").openConnection() as HttpURLConnection
            try {
                c.setRequestProperty("x-goog-api-key", key)
                c.connectTimeout = 15000
                c.readTimeout = 20000
                if (c.responseCode in 200..299) {
                    val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                    state = o.optString("state")
                    uri = o.optString("uri", uri)
                }
            } finally {
                c.disconnect()
            }
        }
        if (state == "FAILED") throw IOException("API 503: Google could not process the video")
        if (state == "PROCESSING") throw IOException("API 503: the video is still processing, try again shortly")
        uploaded[id] = uri to System.currentTimeMillis()
        return uri
    }

    /**
     * One Gemini request about a video that must answer in JSON (used by the video editor to plan edits and
     * write timed captions). Tries the free models in order. Returns the raw JSON text.
     */
    fun videoJson(f: java.io.File, key: String, prompt: String): String {
        val part = videoPart(JSONObject().put("path", f.path).put("media_type", "video/mp4"), key)
            ?: throw IOException("API 413: the video is too big to send to Gemini")
        val req = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(part).put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json").put("maxOutputTokens", 8192))
        var last: IOException? = null
        for (model in geminiModels(key).filter { !resting(it) }.ifEmpty { geminiModels(key) }) {
            try {
                val resp = postJson("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent", req, mapOf("x-goog-api-key" to key))
                val parts = resp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: continue
                val sb = StringBuilder()
                for (i in 0 until parts.length()) {
                    val p = parts.getJSONObject(i)
                    if (!p.optBoolean("thought")) sb.append(p.optString("text"))
                }
                if (sb.isNotBlank()) return sb.toString()
            } catch (e: IOException) {
                last = e
                val m = e.message ?: ""
                if (m.startsWith("API 401") || m.startsWith("API 403")) throw e
                if (m.startsWith("API 429")) rest(model, 60_000L)
            }
        }
        throw last ?: IOException("API 503: Gemini gave no answer about the video")
    }

    /** A short Gemini answer about a picture file (used by the free AI photo edit). */
    fun imageText(f: java.io.File, key: String, prompt: String): String {
        val part = JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg")
            .put("data", android.util.Base64.encodeToString(f.readBytes(), android.util.Base64.NO_WRAP)))
        val req = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(part).put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("maxOutputTokens", 2048))
        var last: IOException? = null
        for (model in geminiModels(key).filter { !resting(it) }.ifEmpty { geminiModels(key) }) {
            try {
                val resp = postJson("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent", req, mapOf("x-goog-api-key" to key))
                val parts = resp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: continue
                val sb = StringBuilder()
                for (i in 0 until parts.length()) {
                    val p = parts.getJSONObject(i)
                    if (!p.optBoolean("thought")) sb.append(p.optString("text"))
                }
                if (sb.isNotBlank()) return sb.toString()
            } catch (e: IOException) {
                last = e
                val m = e.message ?: ""
                if (m.startsWith("API 401") || m.startsWith("API 403")) throw e
                if (m.startsWith("API 429")) rest(model, 60_000L)
            }
        }
        throw last ?: IOException("API 503: Gemini gave no answer about the picture")
    }

    // ------------------------------------------------------------------ backups (OpenAI-style APIs)

    private val backupCache = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    private fun backupModels(name: String, base: String, key: String): List<String> {
        backupCache[name]?.let { return it }
        val fixed = when (name) {
            "Groq" -> listOf("openai/gpt-oss-120b", "llama-3.3-70b-versatile", "openai/gpt-oss-20b")
            "Cerebras" -> listOf("gpt-oss-120b", "llama-3.3-70b", "qwen-3-235b-a22b-instruct-2507")
            else -> listOf("openrouter/free")
        }
        if (name == "Groq") return fixed
        val ids = try {
            val c = URL("$base/models").openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 20000
            c.setRequestProperty("Authorization", "Bearer $key")
            if (c.responseCode !in 200..299) emptyList() else {
                val arr = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optJSONArray("data") ?: JSONArray()
                (0 until arr.length()).mapNotNull { i ->
                    val m = arr.getJSONObject(i)
                    val id = m.optString("id")
                    if (name == "OpenRouter") {
                        // only free models that can use tools (Jarvis needs tools to control the phone)
                        val tools = m.optJSONArray("supported_parameters")?.toString()?.contains("tools") == true
                        if (id.endsWith(":free") && tools) id else null
                    } else id.takeIf { it.isNotBlank() }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
        val list = if (name == "OpenRouter") {
            val big = ids.sortedByDescending { id -> Regex("(\\d+)b").findAll(id).mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: 0 }
            (fixed + big).distinct().take(4)
        } else {
            (fixed.filter { it in ids } + ids.filter { it.contains("gpt-oss") || it.contains("llama") || it.contains("qwen") }).distinct().take(3)
                .ifEmpty { fixed }
        }
        if (ids.isNotEmpty()) backupCache[name] = list
        return list
    }

    /** The phone tools everyday commands need; the rest are left out when a backup brain wants a small request. */
    private val essentialTools = setOf(
        "open_app", "read_screen", "tap", "type_text", "scroll", "press", "call_contact", "send_sms", "whatsapp_message",
        "read_whatsapp", "reminder", "set_alarm", "set_timer", "get_time", "notes", "car_schedule", "car_loan_emi", "weather",
        "battery", "flashlight", "set_volume", "jarvis_call", "auto_call", "expense", "call_notes", "prayer_times", "missed_calls"
    )

    /** A smaller copy of the request: fewer tools, shorter instructions, only the latest messages. */
    private fun slim(body: JSONObject): JSONObject {
        val b = JSONObject(body.toString())
        b.optJSONArray("tools")?.let { t ->
            val keep = JSONArray()
            for (i in 0 until t.length()) { val o = t.getJSONObject(i); if (o.optString("name") in essentialTools) keep.put(o) }
            b.put("tools", keep)
        }
        b.put("system", body.optString("system").take(6000))
        val msgs = body.optJSONArray("messages") ?: JSONArray()
        // keep the last messages, but always start at a user message that isn't a bare tool result
        var start = maxOf(0, msgs.length() - 6)
        while (start > 0) {
            val m = msgs.getJSONObject(start)
            val c = m.opt("content")
            val isToolResult = c is JSONArray && c.length() > 0 && c.optJSONObject(0)?.optString("type") == "tool_result"
            if (m.optString("role") == "user" && !isToolResult) break
            start--
        }
        val out = JSONArray()
        for (i in start until msgs.length()) out.put(msgs.get(i))
        b.put("messages", out)
        return b
    }

    private fun openAi(body: JSONObject, base: String, key: String, model: String): JSONObject {
        val msgs = JSONArray()
        val system = body.optString("system")
        if (system.isNotBlank()) msgs.put(JSONObject().put("role", "system").put("content", system))
        val src = body.optJSONArray("messages") ?: JSONArray()
        for (i in 0 until src.length()) {
            val m = src.getJSONObject(i)
            val c = m.opt("content")
            if (m.optString("role") == "assistant") {
                val text = StringBuilder()
                val calls = JSONArray()
                if (c is String) text.append(c)
                else if (c is JSONArray) for (j in 0 until c.length()) {
                    val b = c.getJSONObject(j)
                    when (b.optString("type")) {
                        "text" -> text.append(b.optString("text"))
                        "tool_use" -> calls.put(
                            JSONObject().put("id", b.optString("id")).put("type", "function").put(
                                "function",
                                JSONObject().put("name", b.optString("name"))
                                    .put("arguments", (b.optJSONObject("input") ?: JSONObject()).toString())
                            )
                        )
                    }
                }
                val o = JSONObject().put("role", "assistant")
                if (calls.length() > 0) {
                    o.put("tool_calls", calls)
                    if (text.isNotBlank()) o.put("content", text.toString())
                } else o.put("content", text.toString().ifBlank { "..." })
                msgs.put(o)
            } else {
                if (c is String) { msgs.put(JSONObject().put("role", "user").put("content", c)); continue }
                val text = StringBuilder()
                if (c is JSONArray) for (j in 0 until c.length()) {
                    val b = c.getJSONObject(j)
                    when (b.optString("type")) {
                        "text" -> text.append(b.optString("text")).append("\n")
                        "image" -> text.append("[A picture was attached, but the backup brain cannot see pictures.]\n")
                        "document" -> text.append("[A PDF was attached, but the backup brain cannot read PDFs.]\n")
                        "video" -> text.append("[A video was attached; the backup brain cannot watch it, but edit_video can still edit it.]\n")
                        "tool_result" -> msgs.put(
                            JSONObject().put("role", "tool").put("tool_call_id", b.optString("tool_use_id"))
                                .put("content", resultText(b.opt("content")) { _ -> }.ifBlank { "(done)" })
                        )
                    }
                }
                if (text.isNotBlank()) msgs.put(JSONObject().put("role", "user").put("content", text.toString().trim()))
            }
        }
        val req = JSONObject().put("model", model).put("messages", msgs)
            .put("max_tokens", minOf(maxOf(body.optInt("max_tokens", 1024), 1024), 8192))
        val tools = body.optJSONArray("tools")
        if (tools != null) {
            val arr = JSONArray()
            for (i in 0 until tools.length()) {
                val t = tools.getJSONObject(i)
                if (!t.has("input_schema")) continue // web search is not available on the backup
                arr.put(
                    JSONObject().put("type", "function").put(
                        "function",
                        JSONObject().put("name", t.getString("name")).put("description", t.optString("description"))
                            .put("parameters", t.getJSONObject("input_schema"))
                    )
                )
            }
            if (arr.length() > 0) req.put("tools", arr)
        }
        val resp = postJson("$base/chat/completions", req, mapOf("Authorization" to "Bearer $key"))
        val msg = resp.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            ?: throw IOException("API 503: no answer")
        val out = JSONArray()
        val content = msg.optString("content").takeIf { !msg.isNull("content") } ?: ""
        if (content.isNotBlank()) out.put(JSONObject().put("type", "text").put("text", content))
        val calls = msg.optJSONArray("tool_calls")
        if (calls != null) for (i in 0 until calls.length()) {
            val f = calls.getJSONObject(i).optJSONObject("function") ?: continue
            val args = try { JSONObject(f.optString("arguments").ifBlank { "{}" }) } catch (_: Exception) { JSONObject() }
            out.put(
                JSONObject().put("type", "tool_use").put("id", calls.getJSONObject(i).optString("id").ifBlank { newId() })
                    .put("name", f.optString("name")).put("input", args)
            )
        }
        if (out.length() == 0) out.put(JSONObject().put("type", "text").put("text", "..."))
        return JSONObject().put("content", out)
            .put("stop_reason", if ((calls?.length() ?: 0) > 0) "tool_use" else "end_turn")
    }

    // ------------------------------------------------------------------ helpers

    /** Text of a tool_result's content; images inside it are handed to [onImage]. */
    private fun resultText(c: Any?, onImage: (JSONObject) -> Unit): String {
        if (c is String) return c
        if (c !is JSONArray) return c?.toString() ?: ""
        val sb = StringBuilder()
        for (i in 0 until c.length()) {
            val b = c.optJSONObject(i) ?: continue
            when (b.optString("type")) {
                "text" -> sb.append(b.optString("text")).append("\n")
                "image" -> { onImage(b); sb.append("(screenshot attached)\n") }
            }
        }
        return sb.toString().trim()
    }

    @Synchronized private fun newId(): String = "toolu_free_" + System.currentTimeMillis() + "_" + (idCounter++)

    private fun postJson(url: String, body: JSONObject, headers: Map<String, String>): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 120000
            conn.doOutput = true
            conn.setRequestProperty("content-type", "application/json")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val short = try {
                    val err = JSONObject(text).opt("error")
                    if (err is JSONObject) err.optString("message") else err?.toString() ?: text
                } catch (_: Exception) { text }
                throw IOException("API $code: ${short.replace(Regex("\\s+"), " ").take(160)}")
            }
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }
}
