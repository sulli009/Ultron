package com.sohail.ultron

/**
 * "Listen in Urdu, write in Roman Urdu, speak clear Urdu":
 *  - toRoman: what the user said (Google writes it in Urdu script) is shown in Roman Urdu. Offline and instant;
 *    for Claude answers the brain also sends back an exact Roman copy (§YOU line) that replaces this quick one.
 *  - forVoice: a Roman Urdu reply with no Urdu-script copy is turned into Urdu script, so the Urdu voice reads it
 *    clearly instead of the English voice mangling Roman letters.
 */
object UrduSpeech {
    const val YOU_MARK = "§YOU:"

    /** Note added to the message for Claude when the user's words are in Urdu script. */
    const val YOU_NOTE = "\n[SHOW FORMAT: the user's words above are in Urdu script. Start your reply with ONE line '§YOU:' " +
        "followed by exactly what the user said, written in Roman Urdu (English letters, English words in normal English " +
        "spelling, e.g. 'Ahmed ko WhatsApp karo'). Then your normal reply on the next line.]"

    fun hasUrdu(s: String) = s.any { it in '؀'..'ۿ' }

    private val extra = mapOf(
        // English words that speech recognition writes in Urdu script
        "واٹس" to "whats", "ایپ" to "app", "واٹس ایپ" to "WhatsApp", "واٹساپ" to "WhatsApp", "شیڈول" to "schedule",
        "کال" to "call", "میسج" to "message", "ٹارچ" to "torch", "والیوم" to "volume", "بیٹری" to "battery", "الارم" to "alarm",
        "ٹائمر" to "timer", "ٹائم" to "time", "ریمائنڈر" to "reminder", "نوٹ" to "note", "نوٹس" to "notes", "اوپن" to "open",
        "یوٹیوب" to "YouTube", "انسٹاگرام" to "Instagram", "فیس" to "face", "بک" to "book", "گوگل" to "Google", "سٹیٹس" to "status",
        "اسٹیٹس" to "status", "پرسنٹ" to "percent", "فیصد" to "fisad", "ڈاؤن" to "down", "پیمنٹ" to "payment", "کار" to "car",
        "گاڑی" to "gaari", "آلٹو" to "Alto", "کلٹس" to "Cultus", "سوئفٹ" to "Swift", "سوک" to "Civic", "سٹی" to "City",
        "کرولا" to "Corolla", "یارس" to "Yaris", "سپورٹیج" to "Sportage", "پی ڈی ایف" to "PDF", "ایکسل" to "Excel",
        "شیٹ" to "sheet", "بینک" to "bank", "اسٹیٹمنٹ" to "statement", "ایوریج" to "average", "لون" to "loan", "کسٹمر" to "customer",
        "فائل" to "file", "فوٹو" to "photo", "ویڈیو" to "video", "سکرین" to "screen", "اسکرین" to "screen", "شیئر" to "share",
        "سیٹنگ" to "setting", "سیٹنگز" to "settings", "انٹرنیٹ" to "internet", "وائی فائی" to "WiFi", "بلوٹوتھ" to "Bluetooth",
        "موبائل" to "mobile", "فون" to "phone", "آن" to "on", "آف" to "off", "اوکے" to "okay", "پلیز" to "please", "سوری" to "sorry",
        "تھینک" to "thank", "یو" to "you", "الٹرون" to "Ultron", "مینیو" to "menu", "لسٹ" to "list", "رپورٹ" to "report",
        // common Urdu words not in the Roman->Urdu list (or spelt differently)
        "مجھے" to "mujhe", "تمہیں" to "tumhein", "انہیں" to "unhein", "اسے" to "use", "اس" to "is", "ان" to "un", "جو" to "jo",
        "میرا" to "mera", "میری" to "meri", "میرے" to "mere", "تمہارا" to "tumhara", "آپکا" to "aapka", "اپنا" to "apna",
        "بھی" to "bhi", "ہی" to "hi", "تو" to "to", "بس" to "bas", "ابھی" to "abhi", "کل" to "kal", "پرسوں" to "parson",
        "بجے" to "baje", "منٹ" to "minute", "گھنٹے" to "ghante", "روپے" to "rupay", "لاکھ" to "lakh", "ہزار" to "hazar",
        "خرچہ" to "kharcha", "یاد" to "yaad", "دلانا" to "dilana", "بھیجو" to "bhejo", "بھیج" to "bhej", "کھولو" to "kholo",
        "بند" to "band", "چلاؤ" to "chalao", "بناؤ" to "banao", "بنا" to "bana", "لگاؤ" to "lagao", "لگا" to "laga",
        "دکھاؤ" to "dikhao", "پڑھو" to "parho", "سناؤ" to "sunao", "بتاؤ" to "batao", "کرو" to "karo", "کریں" to "karein",
        "ہوا" to "hua", "ہوئی" to "hui", "ہوئے" to "hue", "ہو" to "ho", "گیا" to "gaya", "گئی" to "gayi", "دیا" to "diya",
        "امی" to "Ammi", "ابو" to "Abbu", "بھائی" to "bhai", "سر" to "sir", "صاحب" to "sahab", "جی" to "ji", "ہاں" to "haan",
        "نہیں" to "nahi", "شکریہ" to "shukriya", "سلام" to "salam", "السلام" to "assalam", "علیکم" to "alaikum",
        "صبح" to "subah", "شام" to "sham", "رات" to "raat", "دوپہر" to "dopahar", "آج" to "aaj", "سال" to "saal",
        "مہینے" to "mahine", "کتنا" to "kitna", "کتنی" to "kitni", "کتنے" to "kitne", "کیا" to "kya", "کیسے" to "kaise",
        "کہاں" to "kahan", "کون" to "kaun", "کیوں" to "kyun", "کب" to "kab", "کہ" to "ke", "والا" to "wala", "والی" to "wali"
    )
    private val back: Map<String, String> by lazy {
        val m = HashMap<String, String>()
        for ((roman, urdu) in RomanUrdu.dict) if (!m.containsKey(urdu)) m[urdu] = roman
        m.putAll(extra)
        m
    }
    private val letters = mapOf(
        'ب' to "b", 'پ' to "p", 'ت' to "t", 'ٹ' to "t", 'ث' to "s", 'ج' to "j", 'چ' to "ch", 'ح' to "h", 'خ' to "kh",
        'د' to "d", 'ڈ' to "d", 'ذ' to "z", 'ر' to "r", 'ڑ' to "r", 'ز' to "z", 'ژ' to "zh", 'س' to "s", 'ش' to "sh",
        'ص' to "s", 'ض' to "z", 'ط' to "t", 'ظ' to "z", 'غ' to "gh", 'ف' to "f", 'ق' to "q", 'ک' to "k", 'ك' to "k",
        'گ' to "g", 'ل' to "l", 'م' to "m", 'ن' to "n", 'ں' to "n", 'ھ' to "h", 'ہ' to "h", 'ة' to "h", 'ه' to "h"
    )
    private val vowelish = setOf('ا', 'آ', 'و', 'ی', 'ے', 'ي', 'ى', 'ع', 'ء', 'ئ', 'ؤ', 'ۓ', 'ۂ')

    private fun word(w: String): String {
        back[w]?.let { return it }
        val sb = StringBuilder()
        for ((i, ch) in w.withIndex()) {
            val last = i == w.length - 1
            when {
                ch == 'آ' -> sb.append("aa")
                ch == 'ا' -> sb.append(if (i == 0) "a" else "a")
                ch == 'و' -> sb.append(if (i == 0) "w" else "o")
                ch == 'ی' || ch == 'ي' || ch == 'ى' -> sb.append(if (i == 0) "y" else if (last) "i" else "i")
                ch == 'ے' || ch == 'ۓ' -> sb.append("e")
                ch == 'ع' -> sb.append("a")
                ch == 'ء' || ch == 'ئ' -> {}
                ch == 'ؤ' -> sb.append("o")
                ch == 'ۂ' -> sb.append("a")
                ch == 'ہ' && last && i > 0 -> sb.append("a") // final choti he = "a" (kharcha, baqaya)
                letters.containsKey(ch) -> {
                    sb.append(letters[ch])
                    // short "a" after the first consonant when another consonant follows (kar, band, salam)
                    val next = w.getOrNull(i + 1)
                    if (i == 0 && next != null && next !in vowelish && next != 'ھ' && letters.containsKey(next)) sb.append("a")
                }
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /** Urdu-script text -> Roman Urdu (rough but readable). Text without Urdu script is returned as it is. */
    fun toRoman(s: String): String {
        if (!hasUrdu(s)) return s
        var t = s
        // two-word English names first
        for ((u, r) in listOf("واٹس ایپ" to "WhatsApp", "پی ڈی ایف" to "PDF", "وائی فائی" to "WiFi")) t = t.replace(u, r)
        val out = StringBuilder()
        for (m in Regex("[\\u0600-\\u06FF]+|[^\\u0600-\\u06FF]+").findAll(t)) {
            val p = m.value
            if (hasUrdu(p)) out.append(word(p.filter { it != 'ً' && it != 'َ' && it != 'ُ' && it != 'ِ' }))
            else out.append(p)
        }
        return out.toString()
            .replace('،', ',').replace('۔', '.').replace('؟', '?')
            .map { if (it in '۰'..'۹') '0' + (it - '۰') else it }.joinToString("")
    }

    private val romanUrduWords = Regex("\\b(hai|hain|hoon|ka|ki|ke|ko|se|kar|karo|diya|nahi|main|aap|ap|mein|ye|wo|kya|theek|ho|gaya|raha|kal|aaj|baje|ji|bhai|liya|wala)\\b", RegexOption.IGNORE_CASE)

    /** Does this reply read as Roman Urdu (not English)? */
    fun looksRomanUrdu(s: String) = romanUrduWords.findAll(s).count() >= 2

    /** The text to SPEAK for a reply that has no §UR copy: Urdu script when it is Roman Urdu and an Urdu voice exists. */
    fun forVoice(reply: String): String =
        if (Voice.urduVoice && !hasUrdu(reply) && looksRomanUrdu(reply)) RomanUrdu.toUrdu(reply) else reply

    /** Takes Claude's "§YOU: ..." line off the reply. Returns (Roman copy of the user's words or null, rest of reply). */
    fun takeYou(reply: String): Pair<String?, String> {
        val i = reply.indexOf(YOU_MARK)
        if (i < 0) return null to reply
        val end = reply.indexOf('\n', i).let { if (it < 0) reply.length else it }
        val you = reply.substring(i + YOU_MARK.length, end).trim()
        val rest = (reply.substring(0, i) + reply.substring(end)).trim()
        return you.ifBlank { null } to rest
    }

    /** Splits a reply into (shown text, spoken text), using the §UR copy when there is one. */
    fun split(reply: String): Pair<String, String> {
        val mark = reply.indexOf(JarvisService.UR_MARK)
        if (mark < 0) return reply to forVoice(reply)
        val spoken = reply.substring(mark + JarvisService.UR_MARK.length).trim()
        val shown = reply.substring(0, mark).trim().ifBlank { spoken }
        return shown to spoken.ifBlank { forVoice(shown) }
    }
}
