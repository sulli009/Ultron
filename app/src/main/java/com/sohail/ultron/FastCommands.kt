package com.sohail.ultron

import android.content.Context
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saathi-style instant commands: done by code at once, with no internet and no AI.
 *
 * SAFETY FIRST: a rule only fires when the WHOLE sentence matches one exact, short pattern (nothing extra before or
 * after), every number is clear, a contact name fits exactly one contact, a car is exactly in the price list and
 * the tool reports success. In every other case tryRun returns null and the sentence goes to Claude as before.
 * A wrong fast answer is worse than a slow right one.
 */
object FastCommands {

    /** Text for the screen, plus the Urdu-script copy for the voice after "§UR:" when the Urdu voice is on. */
    fun say(roman: String, urdu: String, urduVoice: Boolean): String = if (urduVoice) "$roman\n${JarvisService.UR_MARK} $urdu" else roman

    private val urduDigits = mapOf('۰' to '0', '۱' to '1', '۲' to '2', '۳' to '3', '۴' to '4', '۵' to '5', '۶' to '6', '۷' to '7', '۸' to '8', '۹' to '9',
        '٠' to '0', '١' to '1', '٢' to '2', '٣' to '3', '٤' to '4', '٥' to '5', '٦' to '6', '٧' to '7', '٨' to '8', '٩' to '9')

    fun norm(s: String): String {
        var t = s.lowercase(Locale.ROOT).map { urduDigits[it] ?: it }.joinToString("")
        t = t.replace(Regex("[،۔؟?!,\"“”]"), " ").replace(Regex("(?<!\\d)\\.|\\.(?!\\d)"), " ")
        t = t.replace(Regex("\\s+"), " ").trim()
        t = t.replace(Regex("^(?:hey |ok )?(?:ultron|altron|ultran|ultra on|all tron|الٹرون|التران|الٹران|الترون)\\s*"), "")
        t = t.replace(Regex("^(?:zara|please|plz|ذرا|پلیز)\\s+"), "").replace(Regex("\\s+(?:please|plz|پلیز)$"), "")
        return t.trim()
    }

    // ---- word groups (Roman Urdu, Urdu script, English)
    private const val DO = "(?:karo|kar do|kardo|کرو|کر دو)"
    private const val TORCH = "(?:torch|tourch|flash ?light|flash|ٹارچ|فلیش ?لائٹ|فلیش)"
    private const val ON = "(?:on|on karo|on kar do|jalao|jala do|chalao|chala do|آن|آن کرو|آن کر دو|جلاؤ|جلا دو|چلاؤ|چلا دو)"
    private const val OFF = "(?:off|off karo|off kar do|band|band karo|band kar do|bujhao|bujha do|آف|آف کرو|آف کر دو|بند|بند کرو|بند کر دو|بجھاؤ|بجھا دو)"
    private const val VOL = "(?:volume|awaz|awaaz|aawaz|آواز|والیوم)"
    private const val PERIOD = "(subah|sham|shaam|raat|dopahar|dopehar|صبح|شام|رات|دوپہر)"
    private const val BAJE = "(?:baje|bje|بجے)"
    private const val REMIND = "(?:mujhe |muje |مجھے )?(?:yaad dilana|yaad dila dena|yad dilana|yaad karwana|یاد دلانا|یاد دلا دینا|یاد کروانا)"
    private const val KE = "(?: (?:ke|ki|keh|kay|کہ|کے))?"

    private val TIME_Q = setOf(
        "time kya hua", "time kya hua hai", "time kya hai", "kya time hai", "kya time hua hai", "kitne baje hain", "kitne baje hai",
        "kya baja hai", "waqt kya hai", "what time is it", "what's the time", "whats the time",
        "ٹائم کیا ہوا", "ٹائم کیا ہوا ہے", "ٹائم کیا ہے", "کیا ٹائم ہے", "کتنے بجے ہیں", "کیا بجا ہے", "وقت کیا ہے", "کیا وقت ہے"
    )
    private val BATTERY_Q = setOf(
        "battery kitni hai", "battery kitni", "kitni battery hai", "battery kitne percent hai", "battery status", "how much battery",
        "بیٹری کتنی ہے", "کتنی بیٹری ہے", "بیٹری کتنی", "بیٹری کتنے پرسنٹ ہے"
    )

    /**
     * Tries the sentence as an instant command. Returns the reply (already done), or null = not sure, send it to Claude.
     */
    fun tryRun(c: Context, raw: String, tools: PhoneTools, urduVoice: Boolean): String? = try {
        val t = norm(raw)
        if (t.isEmpty() || t.length > 90 || t.contains('\n')) null else run(c, t, tools, urduVoice)
    } catch (_: Exception) {
        null // any surprise: let Claude handle it
    }

    private fun run(c: Context, t: String, tools: PhoneTools, v: Boolean): String? {
        // ---------------- time / battery (read only, nothing can go wrong)
        if (t in TIME_Q) {
            val now = Date()
            val s = SimpleDateFormat("h:mm a", Locale.US).format(now)
            val h = SimpleDateFormat("h", Locale.US).format(now); val m = SimpleDateFormat("m", Locale.US).format(now).toInt()
            return say("Abhi $s hue hain.", if (m == 0) "ابھی $h بجے ہیں۔" else "ابھی $h بج کر $m منٹ ہوئے ہیں۔", v)
        }
        if (t in BATTERY_Q) {
            val out = Extras.battery(c) // "Battery 64%, charging."
            val pct = Regex("(\\d+)%").find(out)?.groupValues?.get(1) ?: return null
            val ch = out.contains(", charging")
            return say("Battery $pct% hai" + (if (ch) ", charge ho rahi hai." else "."), "بیٹری $pct فیصد ہے" + (if (ch) "، چارج ہو رہی ہے۔" else "۔"), v)
        }

        // ---------------- torch
        if (Regex("^$TORCH $ON$").matches(t)) {
            val r = tools.run("flashlight", JSONObject().put("state", "on"))
            return if (r.startsWith("Torch on")) say("Torch on kar di.", "ٹارچ آن کر دی۔", v) else null
        }
        if (Regex("^$TORCH $OFF$").matches(t)) {
            val r = tools.run("flashlight", JSONObject().put("state", "off"))
            return if (r.startsWith("Torch off")) say("Torch band kar di.", "ٹارچ بند کر دی۔", v) else null
        }

        // ---------------- volume (media)
        val level: String? = Regex("^$VOL (\\d{1,3}) ?(?:%|percent|fisad|فیصد)(?: $DO)?$").find(t)?.groupValues?.get(1)?.takeIf { it.toInt() in 0..100 }
            ?: when {
                Regex("^$VOL (?:full|poori|puri|max|فل|پوری)(?: $DO)?$").matches(t) -> "max"
                Regex("^$VOL (?:tez|zyada|ziada|barhao|barha do|ooncha|اونچی|تیز|زیادہ|بڑھاؤ|بڑھا دو)(?: $DO)?$").matches(t) -> "up"
                Regex("^$VOL (?:kam|halki|dheemi|ghatao|کم|ہلکی|دھیمی|گھٹاؤ)(?: $DO)?$").matches(t) -> "down"
                Regex("^$VOL (?:band|mute|بند|میوٹ)(?: $DO)?$").matches(t) -> "mute"
                else -> null
            }
        if (level != null) {
            val r = tools.run("set_volume", JSONObject().put("level", level).put("stream", "media"))
            val pct = Regex("Volume set to (\\d+)%").find(r)?.groupValues?.get(1) ?: return null
            return say("Awaaz $pct% kar di.", "آواز $pct فیصد کر دی۔", v)
        }

        // ---------------- call: "Ahmed ko call karo" (only when exactly one contact fits)
        Regex("^(.{2,40}?) (?:ko|کو) (?:call|کال|phone|fon|فون) (?:karo|kar do|kardo|lagao|laga do|milao|کرو|کر دو|لگاؤ|لگا دو|ملاؤ)$").find(t)?.let { m ->
            val who = m.groupValues[1].trim()
            if (Regex("\\d|\\b(?:aur|phir|or|then|baad|abhi|zara|mujhe)\\b").containsMatchIn(who) || who.split(' ').size > 4) return null
            val hit = ContactMatch.sure(c, who) ?: return null
            val r = tools.run("call_contact", JSONObject().put("name", hit.name))
            return when {
                r.startsWith("Calling") -> say("${hit.name} ko call kar raha hoon.", "${hit.name} کو کال کر رہا ہوں۔", v)
                r.startsWith("The user declined") -> say("Theek hai, call nahi ki.", "ٹھیک ہے، کال نہیں کی۔", v)
                else -> null
            }
        }

        // ---------------- alarm: "subah 7 baje alarm lagao" (period needed unless it is 13-23 o'clock)
        Regex("^(?:$PERIOD )?(\\d{1,2})(?::(\\d{2}))? $BAJE(?: (?:ka|کا))? (?:alarm|الارم) (?:lagao|laga do|set karo|set kar do|لگاؤ|لگا دو|سیٹ کرو|سیٹ کر دو)$").find(t)?.let { m ->
            val (h, min) = clock(m.groupValues[1], m.groupValues[2], m.groupValues[3]) ?: return null
            val r = tools.run("set_alarm", JSONObject().put("time", String.format(Locale.US, "%02d:%02d", h, min)))
            if (!r.startsWith("Alarm set")) return null
            val shown = pretty(h, min)
            return say("Alarm laga diya: $shown.", "$shown کا الارم لگا دیا۔", v)
        }

        // ---------------- timer: "10 minute ka timer" / "timer 10 minute ka lagao"
        val tm = Regex("^(\\d{1,3}) (minute|minutes|mint|min|منٹ|second|seconds|sec|سیکنڈ) (?:ka|کا) (?:timer|ٹائمر)(?: (?:lagao|laga do|set karo|chalao|start karo|لگاؤ|لگا دو|چلاؤ|شروع کرو))?$").find(t)
            ?: Regex("^(?:timer|ٹائمر) (\\d{1,3}) (minute|minutes|mint|min|منٹ|second|seconds|sec|سیکنڈ)(?: (?:ka|کا))?(?: (?:lagao|laga do|set karo|chalao|start karo|لگاؤ|لگا دو|چلاؤ|شروع کرو))?$").find(t)
        if (tm != null) {
            val n = tm.groupValues[1].toInt()
            val secs = tm.groupValues[2].let { it.startsWith("s") || it == "سیکنڈ" }
            if (n <= 0 || (!secs && n > 600) || (secs && n > 3600)) return null
            val args = if (secs) JSONObject().put("seconds", n.toString()) else JSONObject().put("minutes", n.toString())
            val r = tools.run("set_timer", args)
            if (!r.startsWith("Timer started")) return null
            val what = if (secs) "$n second" else "$n minute"
            return say("$what ka timer laga diya.", "$n ${if (secs) "سیکنڈ" else "منٹ"} کا ٹائمر لگا دیا۔", v)
        }

        // ---------------- reminder: "20 minute baad yaad dilana ke chai" / "sham 5 baje yaad dilana ke bank jana hai"
        Regex("^(\\d{1,3}) (minute|minutes|mint|منٹ|ghante|ghanta|گھنٹے|گھنٹہ) (?:baad|bad|بعد) $REMIND$KE (.{2,80})$").find(t)?.let { m ->
            val n = m.groupValues[1].toInt()
            val mins = if (m.groupValues[2].startsWith("gh") || m.groupValues[2].startsWith("گھ")) n * 60 else n
            if (mins <= 0 || mins > 24 * 60) return null
            val text = m.groupValues[3].trim()
            val r = tools.run("reminder", JSONObject().put("action", "add").put("text", text).put("in_minutes", mins.toString()))
            if (!r.startsWith("Reminder set")) return null
            val after = if (mins % 60 == 0 && mins >= 60) "${mins / 60} ghante" else "$mins minute"
            return say("Theek hai, $after baad yaad dilaunga: $text", "ٹھیک ہے، ${if (mins % 60 == 0 && mins >= 60) "${mins / 60} گھنٹے" else "$mins منٹ"} بعد یاد دلاؤں گا۔", v)
        }
        Regex("^(?:$PERIOD )?(\\d{1,2})(?::(\\d{2}))? $BAJE $REMIND$KE (.{2,80})$").find(t)?.let { m ->
            val (h, min) = clock(m.groupValues[1], m.groupValues[2], m.groupValues[3]) ?: return null
            val text = m.groupValues[4].trim()
            val r = tools.run("reminder", JSONObject().put("action", "add").put("text", text).put("when", String.format(Locale.US, "%02d:%02d", h, min)))
            if (!r.startsWith("Reminder set")) return null
            val shown = pretty(h, min)
            return say("Theek hai, $shown par yaad dilaunga: $text", "ٹھیک ہے، $shown پر یاد دلاؤں گا۔", v)
        }

        // ---------------- expense: "500 rupay petrol ka kharcha" / "petrol ka kharcha 500 rupay"
        val rs = "(?:rupay|rupaye|rupees|rupee|rupe|rs|روپے|روپیہ)"
        val kh = "(?:kharcha|kharch|kharchay|خرچہ|خرچ)"
        val write = "(?: (?:likho|likh do|likh lo|add karo|daalo|لکھو|لکھ دو|لکھ لو|ڈالو))?"
        val ex = Regex("^(\\d[\\d,]{0,8}) $rs (.{2,30}?) (?:ka|ki|کا|کی) $kh$write$").find(t)?.let { it.groupValues[1] to it.groupValues[2] }
            ?: Regex("^(.{2,30}?) (?:ka|ki|کا|کی) $kh (\\d[\\d,]{0,8}) $rs$write$").find(t)?.let { it.groupValues[2] to it.groupValues[1] }
        if (ex != null) {
            val amount = ex.first.replace(",", "").toLongOrNull() ?: return null
            val item = ex.second.trim()
            if (amount <= 0 || Regex("\\d|kitna|kitne|batao|بتاؤ|کتنا|کتنے|hatao|mitao|ہٹاؤ").containsMatchIn(item)) return null
            val r = tools.run("expense", JSONObject().put("action", "add").put("amount", amount.toString()).put("note", item))
            if (!r.startsWith("Saved #")) return null
            val amt = String.format(Locale.US, "%,d", amount)
            return say("Kharcha likh liya: Rs $amt $item.", "خرچہ لکھ لیا: $amt روپے $item۔", v)
        }

        // ---------------- car schedule: "Alto VXR 30% 5 saal schedule" (car exactly in the price list)
        Regex("^(.{2,30}?) (?:ka |ki |کا |کی )?(\\d{1,2}) ?(?:%|percent|fisad|فیصد) (?:par |pe |mein |me |پر |میں )?(\\d) (?:saal|sal|year|years|سال) (?:ka |ki |کا |کی )?(?:schedule|shedule|شیڈول)(?: (?:bana do|banao|dikhao|bana ke dikhao|بنا دو|بناؤ|دکھاؤ))?$").find(t)?.let { m ->
            val key = m.groupValues[1].replace(Regex("[^a-z0-9]"), "")
            if (key.isEmpty()) return null
            val car = CarSchedule.cars(c).filter { it.name.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "") == key }.singleOrNull() ?: return null
            val pct = m.groupValues[2].toInt(); val years = m.groupValues[3].toInt()
            if (pct !in 1..95 || years !in 1..7) return null
            val r = tools.run("car_schedule", JSONObject().put("model", car.name).put("down_payment", pct.toString())
                .put("years", years.toString()).put("open", "true"))
            if (!r.contains("Monthly installment")) return null // rule refusal or error: Claude explains it
            val qist = Regex("Monthly installment (.+?), first year").find(r)?.groupValues?.get(1) ?: ""
            val changed = !r.startsWith(car.name)
            val note = if (changed) " (bank ke qaidon ke mutabiq kuch tabdeeli ki gayi, tafseel tasveer mein)" else ""
            return say("${car.name} ka schedule bana diya: $pct%, $years saal" + (if (qist.isNotEmpty()) ", qist $qist mahana" else "") + ".$note",
                "${car.name} کا شیڈول بنا دیا" + (if (qist.isNotEmpty()) "، قسط ${qist.removePrefix("Rs ")} روپے ماہانہ" else "") + "۔", v)
        }

        return null
    }

    /** 24-hour time from "sham 5" etc. Without a period only 13-23 is accepted (7 baje could be morning or evening). */
    private fun clock(period: String, hs: String, ms: String): Pair<Int, Int>? {
        val h = hs.toIntOrNull() ?: return null
        val min = if (ms.isBlank()) 0 else ms.toIntOrNull() ?: return null
        if (min !in 0..59) return null
        val h24 = when (period) {
            "" -> if (h in 13..23) h else null
            "subah", "صبح" -> if (h in 4..11) h else null
            "dopahar", "dopehar", "دوپہر" -> when (h) { 12 -> 12; in 1..3 -> h + 12; else -> null }
            "sham", "shaam", "شام" -> if (h in 3..8) h + 12 else null
            "raat", "رات" -> when (h) { in 7..11 -> h + 12; 12 -> 0; in 1..3 -> h; else -> null }
            else -> null
        } ?: return null
        return h24 to min
    }

    private fun pretty(h: Int, m: Int): String {
        val h12 = if (h % 12 == 0) 12 else h % 12
        val part = when (h) { in 4..11 -> "subah"; in 12..14 -> "dopahar"; in 15..18 -> "sham"; else -> "raat" }
        return "$part $h12:" + String.format(Locale.US, "%02d", m)
    }
}
