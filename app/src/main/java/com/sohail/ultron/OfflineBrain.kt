package com.sohail.ultron

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import java.io.IOException

/**
 * Saathi's offline brain inside Ultron: a small AI model that runs on the phone itself.
 * Used ONLY when there is no internet or Claude gives no answer, instead of "Claude busy hai".
 * If it wants the phone to do something it writes "CMD: ..." and that goes through the same sure-only
 * FastCommands rules; anything those rules are not sure about is NOT done offline.
 */
object OfflineBrain {
    @Volatile private var engine: LlmInference? = null
    @Volatile private var lastUse = 0L
    private val lock = Any()
    private val history = ArrayDeque<Pair<String, String>>()

    fun ready(c: Context) = OfflineModel.ready(c)

    /** True when the phone has no working internet at all (then Claude is skipped straight away). */
    fun noInternet(c: Context): Boolean = try {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (_: Exception) { false }

    /**
     * Should this Claude failure be answered offline? Yes for no internet, timeouts, Claude busy/overloaded (5xx, 429)
     * and an empty credit balance. No for a wrong API key (the user must fix that, so that message is shown).
     */
    fun shouldTake(e: Exception): Boolean {
        val m = e.message ?: ""
        if ("API 401" in m || "API 403" in m) return false
        if ("credit balance" in m) return true
        if (m.startsWith("API 5") || "API 429" in m || "API 529" in m) return true
        return e is IOException && !m.startsWith("API 4")
    }

    private fun get(c: Context): LlmInference? = synchronized(lock) {
        engine?.let { return it }
        if (!ready(c)) return null
        return try {
            val opts = LlmInference.LlmInferenceOptions.builder()
                .setModelPath(OfflineModel.file(c).absolutePath)
                .setMaxTokens(1024)
                .setMaxTopK(40)
                .build()
            LlmInference.createFromOptions(c.applicationContext, opts).also { engine = it; startIdleTimer() }
        } catch (e: Throwable) {
            null
        }
    }

    /** Frees the RAM after 10 minutes without use. */
    private fun startIdleTimer() {
        Thread {
            while (engine != null) {
                Thread.sleep(60_000)
                if (System.currentTimeMillis() - lastUse > 10 * 60_000) release()
            }
        }.apply { isDaemon = true }.start()
    }

    fun release() = synchronized(lock) {
        try { engine?.close() } catch (_: Throwable) {}
        engine = null
    }

    private fun system(c: Context) = """You are Ultron, the personal phone assistant of ${Prefs.userName(c).ifBlank { "Sohail" }} (a car-finance Relationship Manager at Faysal Bank, Pakistan). You are running offline right now.
Always reply in Roman Urdu (Urdu written in English letters), friendly and SHORT (1-3 sentences). Never use Hindi script or Urdu script.
If the user wants the PHONE to DO something, reply with ONLY one line in this exact form and nothing else:
CMD: <command>
Allowed commands (fill in the details):
CMD: <name> ko call karo
CMD: torch on karo / CMD: torch band karo
CMD: volume <0-100>%
CMD: battery kitni hai
CMD: time kya hua
CMD: subah <h> baje alarm lagao   (or sham / raat / dopahar)
CMD: <minutes> minute ka timer
CMD: <minutes> minute baad yaad dilana ke <task>
CMD: <amount> rupay <item> ka kharcha
CMD: <car> <percent>% <years> saal schedule
Otherwise just talk normally in Roman Urdu."""

    private fun prompt(c: Context, user: String): String {
        val sb = StringBuilder()
        sb.append("<|im_start|>system\n").append(system(c)).append("<|im_end|>\n")
        synchronized(history) {
            for ((u, a) in history) sb.append("<|im_start|>user\n$u<|im_end|>\n<|im_start|>assistant\n$a<|im_end|>\n")
        }
        sb.append("<|im_start|>user\n").append(user).append("<|im_end|>\n<|im_start|>assistant\n")
        return sb.toString()
    }

    private fun latinOk(s: String): Boolean {
        val letters = s.filter { it.isLetter() }
        if (letters.length < 2) return false
        val latin = letters.count { it in 'a'..'z' || it in 'A'..'Z' }
        return latin * 100 / letters.length >= 90 && !s.contains('�')
    }

    /**
     * Answers [heard] offline. Returns the reply (Roman Urdu, plus "§UR:" Urdu-script copy when [urduVoice]),
     * or null if there is no model or it gave nothing usable.
     */
    fun answer(c: Context, heard: String, tools: PhoneTools, urduVoice: Boolean): String? {
        val e = get(c) ?: return null
        lastUse = System.currentTimeMillis()
        JarvisState.progress = "Offline soch raha hoon…"
        val user = heard.replace(Regex("\\n\\[[^\\]]*]"), "").trim() // drop Ultron's hidden notes for Claude
        var clean = ""
        for (attempt in 0 until 2) {
            val p = if (attempt == 0) prompt(c, user) else prompt(c, "$user\n(Reply ONLY in Roman Urdu using English letters a-z. No Hindi or Urdu script.)")
            val out = try { synchronized(lock) { e.generateResponse(p) } } catch (t: Throwable) { release(); return null }
            clean = out.replace(Regex("<\\|im_(start|end)\\|>.*", RegexOption.DOT_MATCHES_ALL), "").replace("assistant\n", "").trim()
            if (latinOk(clean)) break
            clean = ""
        }
        lastUse = System.currentTimeMillis()
        if (clean.isBlank()) return null
        synchronized(history) {
            history.addLast(user to clean)
            while (history.size > 4) history.removeFirst()
        }
        val cmd = Regex("CMD:\\s*(.+)").find(clean)?.groupValues?.get(1)?.lines()?.first()?.trim()
        if (cmd != null) {
            // The phone only acts when the sure-only rules fully understand the command.
            FastCommands.tryRun(c, cmd, tools, urduVoice)?.let { return "(Offline) $it" }
            return FastCommands.say("(Offline) Ye kaam abhi offline nahi kar saka. Internet aane par dobara kahein.",
                "یہ کام ابھی آف لائن نہیں کر سکا۔ انٹرنیٹ آنے پر دوبارہ کہیں۔", urduVoice)
        }
        val roman = clean.replace(Regex("CMD:.*"), "").trim().ifBlank { return null }
        return FastCommands.say("(Offline) $roman", RomanUrdu.toUrdu(roman), urduVoice)
    }
}
