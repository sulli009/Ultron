package com.sohail.ultron

import java.util.Locale

/**
 * Roman Urdu ko Urdu rasm-ul-khat mein badalta hai, taake Urdu awaaz (TTS) saaf bole.
 * Pehle aam alfaaz ki lughat, phir harf-ba-harf andaza. Mukammal nahi, lekin sunne mein theek.
 */
object RomanUrdu {
    internal val dict = mapOf(
        "main" to "میں", "mein" to "میں", "me" to "میں", "mai" to "میں", "hoon" to "ہوں", "hun" to "ہوں", "hu" to "ہوں",
        "hai" to "ہے", "he" to "ہے", "hain" to "ہیں", "ho" to "ہو", "tha" to "تھا", "thi" to "تھی", "the" to "تھے",
        "aap" to "آپ", "ap" to "آپ", "tum" to "تم", "hum" to "ہم", "wo" to "وہ", "woh" to "وہ", "ye" to "یہ", "yeh" to "یہ",
        "ka" to "کا", "ki" to "کی", "ke" to "کے", "ko" to "کو", "se" to "سے", "par" to "پر", "pe" to "پہ", "tak" to "تک",
        "aur" to "اور", "ya" to "یا", "lekin" to "لیکن", "magar" to "مگر", "kyun" to "کیوں", "kyunke" to "کیونکہ",
        "kya" to "کیا", "kia" to "کیا", "kaise" to "کیسے", "kaisa" to "کیسا", "kaisi" to "کیسی", "kab" to "کب",
        "kahan" to "کہاں", "kaun" to "کون", "kon" to "کون", "kitna" to "کتنا", "kitne" to "کتنے", "kitni" to "کتنی",
        "nahi" to "نہیں", "nahin" to "نہیں", "na" to "نہ", "haan" to "ہاں", "han" to "ہاں", "ji" to "جی", "jee" to "جی",
        "theek" to "ٹھیک", "thik" to "ٹھیک", "acha" to "اچھا", "achha" to "اچھا", "achi" to "اچھی", "ache" to "اچھے",
        "bohat" to "بہت", "bahut" to "بہت", "bht" to "بہت", "zyada" to "زیادہ", "ziada" to "زیادہ", "kam" to "کم",
        "sab" to "سب", "kuch" to "کچھ", "koi" to "کوئی", "har" to "ہر", "abhi" to "ابھی", "phir" to "پھر", "pehle" to "پہلے",
        "baad" to "بعد", "aaj" to "آج", "kal" to "کل", "subah" to "صبح", "sham" to "شام", "raat" to "رات", "din" to "دن",
        "waqt" to "وقت", "saal" to "سال", "mahina" to "مہینہ", "mahine" to "مہینے", "hafta" to "ہفتہ", "ghanta" to "گھنٹہ",
        "minute" to "منٹ", "baje" to "بجے", "kar" to "کر", "karo" to "کرو", "karen" to "کریں", "karein" to "کریں",
        "karna" to "کرنا", "karta" to "کرتا", "karti" to "کرتی", "kiya" to "کیا", "diya" to "دیا", "liya" to "لیا",
        "do" to "دو", "dein" to "دیں", "de" to "دے", "lo" to "لو", "le" to "لے", "jao" to "جاؤ", "jana" to "جانا",
        "aana" to "آنا", "aao" to "آؤ", "raha" to "رہا", "rahi" to "رہی", "rahe" to "رہے", "sakta" to "سکتا",
        "sakti" to "سکتی", "sakte" to "سکتے", "chahiye" to "چاہیے", "chahte" to "چاہتے", "bata" to "بتا", "batao" to "بتاؤ",
        "batayein" to "بتائیں", "sunao" to "سناؤ", "suno" to "سنو", "dekho" to "دیکھو", "dekhein" to "دیکھیں",
        "madad" to "مدد", "shukriya" to "شکریہ", "meherbani" to "مہربانی", "maaf" to "معاف", "kijiye" to "کیجیے",
        "bhai" to "بھائی", "sahab" to "صاحب", "dost" to "دوست", "ghar" to "گھر", "kaam" to "کام", "baat" to "بات",
        "sawal" to "سوال", "jawab" to "جواب", "zindagi" to "زندگی", "dil" to "دل", "khush" to "خوش", "khushi" to "خوشی",
        "pyar" to "پیار", "duniya" to "دنیا", "paani" to "پانی", "khana" to "کھانا", "chai" to "چائے", "paise" to "پیسے",
        "rupay" to "روپے", "rupees" to "روپے", "gari" to "گاڑی", "gaari" to "گاڑی", "qist" to "قسط", "bank" to "بینک",
        "mera" to "میرا", "meri" to "میری", "mere" to "میرے", "tera" to "تیرا", "tumhara" to "تمہارا", "apna" to "اپنا",
        "apni" to "اپنی", "apne" to "اپنے", "unka" to "ان کا", "iska" to "اس کا", "is" to "اس", "us" to "اس", "in" to "ان",
        "un" to "ان", "jo" to "جو", "agar" to "اگر", "to" to "تو", "bhi" to "بھی", "hi" to "ہی", "sirf" to "صرف",
        "zaroor" to "ضرور", "shayad" to "شاید", "bilkul" to "بالکل", "sach" to "سچ", "naya" to "نیا", "nayi" to "نئی",
        "purana" to "پرانا", "bara" to "بڑا", "bari" to "بڑی", "chota" to "چھوٹا", "choti" to "چھوٹی", "accha" to "اچھا",
        "allah" to "اللہ", "shukar" to "شکر", "inshallah" to "ان شاء اللہ", "mashallah" to "ماشاءاللہ", "salam" to "سلام",
        "assalam" to "السلام", "alaikum" to "علیکم", "saathi" to "ساتھی", "sohail" to "سہیل", "tasveer" to "تصویر",
        "samajh" to "سمجھ", "samjha" to "سمجھا", "pata" to "پتا", "lagta" to "لگتا", "hota" to "ہوتا", "hoti" to "ہوتی",
        "hote" to "ہوتے", "gaya" to "گیا", "gayi" to "گئی", "gaye" to "گئے", "hua" to "ہوا", "hui" to "ہوئی", "hue" to "ہوئے",
        "liye" to "لیے", "wala" to "والا", "wali" to "والی", "wale" to "والے", "sath" to "ساتھ", "saath" to "ساتھ"
    )

    // harf-ba-harf (lambe pehle)
    private val pairs = listOf(
        "kh" to "خ", "gh" to "غ", "sh" to "ش", "ch" to "چ", "th" to "تھ", "ph" to "پھ", "bh" to "بھ", "dh" to "دھ",
        "jh" to "جھ", "aa" to "ا", "ee" to "ی", "oo" to "و", "ai" to "ے", "au" to "و",
        "a" to "ا", "b" to "ب", "c" to "ک", "d" to "د", "e" to "ے", "f" to "ف", "g" to "گ", "h" to "ہ", "i" to "ی",
        "j" to "ج", "k" to "ک", "l" to "ل", "m" to "م", "n" to "ن", "o" to "و", "p" to "پ", "q" to "ق", "r" to "ر",
        "s" to "س", "t" to "ت", "u" to "و", "v" to "و", "w" to "و", "x" to "کس", "y" to "ی", "z" to "ز"
    )

    private fun word(w: String): String {
        dict[w]?.let { return it }
        val sb = StringBuilder()
        var i = 0
        while (i < w.length) {
            // shuru ka "a/i/u" alif se; beech ke chhote "a/i/u" chhor do (Urdu mein aksar nahi likhe jate)
            val p = pairs.firstOrNull { w.startsWith(it.first, i) }
            if (p == null) { sb.append(w[i]); i++; continue }
            val single = p.first.length == 1 && p.first[0] in "aiu"
            when {
                i == 0 && p.first == "aa" -> sb.append("آ")
                i == 0 && single -> sb.append("ا")
                single && i < w.length - 1 -> {} // beech ka zer/zabar
                p.first == "a" && i == w.length - 1 -> sb.append("ا")
                else -> sb.append(p.second)
            }
            i += p.first.length
        }
        return sb.toString()
    }

    fun toUrdu(roman: String): String {
        val out = StringBuilder()
        val m = Regex("[A-Za-z']+|[^A-Za-z']+").findAll(roman)
        for (t in m) {
            val s = t.value
            if (s[0].isLetter()) out.append(word(s.lowercase(Locale.ROOT).replace("'", "")))
            else out.append(s.replace(".", "۔").replace("?", "؟").replace(",", "،"))
        }
        return out.toString()
    }

}
