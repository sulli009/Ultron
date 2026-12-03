package com.sohail.ultron

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import android.provider.CallLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// ============================================================================ small JSON list store

private class JsonList(private val c: Context, private val file: String, private val max: Int = 2000) {
    private fun sp() = c.getSharedPreferences(file, Context.MODE_PRIVATE)
    fun load(): MutableList<JSONObject> {
        val a = try { JSONArray(sp().getString("list", "[]")) } catch (_: Exception) { JSONArray() }
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.toMutableList()
    }

    fun save(items: List<JSONObject>) {
        val a = JSONArray()
        items.takeLast(max).forEach { a.put(it) }
        sp().edit().putString("list", a.toString()).apply()
    }

    fun nextId(): Int = sp().getInt("next", 1).also { sp().edit().putInt("next", it + 1).apply() }
}

private fun fmt(t: Long, p: String = "d MMM, h:mm a") = SimpleDateFormat(p, Locale.US).format(Date(t))

// ============================================================================ 2. call notes per person

/** After a call Jarvis asks "kya baat hui?" and saves the answer under that person's name. */
object CallNotes {
    /** Name (or number) and number of the call that just ended, from the call log. */
    fun lastCall(c: Context): Pair<String, String>? {
        if (c.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return null
        return try {
            c.contentResolver.query(
                CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.DATE),
                "${CallLog.Calls.DATE} > ?", arrayOf((System.currentTimeMillis() - 3 * 3600_000L).toString()),
                "${CallLog.Calls.DATE} DESC"
            )?.use {
                if (!it.moveToFirst()) return null
                val num = it.getString(0) ?: ""
                val name = it.getString(1)?.takeIf { n -> n.isNotBlank() } ?: num
                name to num
            }
        } catch (_: Exception) {
            null
        }
    }

    fun add(c: Context, name: String, number: String, text: String) {
        val store = JsonList(c, "jarvis_call_notes")
        val items = store.load()
        items.add(JSONObject().put("id", store.nextId()).put("name", name).put("number", number)
            .put("time", System.currentTimeMillis()).put("text", text))
        store.save(items)
    }

    private fun norm(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9\\u0600-\\u06FF]"), "")

    /** Tool "call_notes": search by name/number, or list the latest. */
    fun tool(c: Context, a: JSONObject): String {
        val store = JsonList(c, "jarvis_call_notes")
        val items = store.load()
        when (a.optString("action", "search").lowercase(Locale.ROOT)) {
            "add" -> {
                val name = a.optString("name").ifBlank { return "Give the person's name." }
                val text = a.optString("text").ifBlank { return "Give the note text." }
                add(c, name, "", text)
                return "Saved the note for $name."
            }
            "delete" -> {
                val id = a.optInt("id", -1)
                if (items.removeAll { it.optInt("id") == id }) { store.save(items); return "Deleted note #$id." }
                return "No note #$id."
            }
        }
        val q = a.optString("name").trim()
        val found = if (q.isBlank()) items else items.filter { o ->
            val n = norm(o.optString("name")); val qq = norm(q)
            (qq.isNotEmpty() && (n.contains(qq) || qq.contains(n.take(4).ifEmpty { "\u0000" }))) ||
                (q.filter { it.isDigit() }.length >= 7 && o.optString("number").filter { it.isDigit() }.takeLast(10)
                    .endsWith(q.filter { it.isDigit() }.takeLast(10)))
        }
        if (found.isEmpty()) return if (q.isBlank()) "No call notes yet." else "No call notes for \"$q\"."
        return found.takeLast(15).joinToString("\n") {
            "#${it.optInt("id")} ${it.optString("name")} (${fmt(it.optLong("time"))}): ${it.optString("text")}"
        }
    }
}

// ============================================================================ 3. expenses

object Expenses {
    private val cats = listOf(
        "petrol" to listOf("petrol", "fuel", "diesel", "cng", "پٹرول"),
        "khana" to listOf("khana", "lunch", "dinner", "breakfast", "nashta", "chai", "tea", "food", "kha", "کھانا", "چائے"),
        "bills" to listOf("bill", "bijli", "gas bill", "internet", "mobile", "load", "balance", "بل"),
        "ghar" to listOf("ghar", "rashan", "grocery", "sabzi", "doodh", "milk", "گھر", "راشن"),
        "safar" to listOf("rickshaw", "careem", "uber", "indrive", "bykea", "kiraya", "fare", "bus", "کرایہ"),
        "shopping" to listOf("kapre", "kapde", "shoes", "joote", "shopping", "کپڑے"),
        "sehat" to listOf("dawai", "medicine", "doctor", "hospital", "دوائی"),
        "gari" to listOf("service", "tyre", "oil change", "car wash", "repair", "mechanic")
    )

    private fun guess(text: String): String {
        val t = text.lowercase(Locale.ROOT)
        return cats.firstOrNull { (_, words) -> words.any { it in t } }?.first ?: "doosra"
    }

    private fun amountOf(a: JSONObject): Double? {
        val raw = a.optString("amount").lowercase(Locale.ROOT).replace(",", "").trim()
        if (raw.isBlank()) return null
        val n = Regex("[0-9]+(\\.[0-9]+)?").find(raw)?.value?.toDoubleOrNull() ?: return null
        return when {
            "lakh" in raw || "lac" in raw -> n * 100_000
            "hazar" in raw || "hazaar" in raw || "k" == raw.takeLast(1) -> n * 1000
            else -> n
        }
    }

    private fun rs(v: Double) = "Rs " + String.format(Locale.US, "%,.0f", v)

    private fun monthStart(offset: Int = 0): Long = Calendar.getInstance().apply {
        add(Calendar.MONTH, offset); set(Calendar.DAY_OF_MONTH, 1)
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** Tool "expense". */
    fun tool(c: Context, a: JSONObject): String {
        val store = JsonList(c, "jarvis_expenses", 5000)
        val items = store.load()
        when (a.optString("action", "add").lowercase(Locale.ROOT)) {
            "add" -> {
                val amt = amountOf(a) ?: return "How much? Give the amount."
                val note = a.optString("note")
                val cat = a.optString("category").lowercase(Locale.ROOT).ifBlank { guess(note) }
                val o = JSONObject().put("id", store.nextId()).put("amount", amt).put("category", cat)
                    .put("note", note).put("time", System.currentTimeMillis())
                items.add(o); store.save(items)
                val month = items.filter { it.optLong("time") >= monthStart() }.sumOf { it.optDouble("amount") }
                return "Saved #${o.optInt("id")}: ${rs(amt)} ($cat${if (note.isNotBlank()) ", $note" else ""}). " +
                    "Is mahine ka total ab ${rs(month)}."
            }
            "delete" -> {
                val id = a.optInt("id", -1)
                val target = (if (id > 0) items.firstOrNull { it.optInt("id") == id } else items.lastOrNull())
                    ?: return "Nothing to delete."
                items.remove(target); store.save(items)
                return "Deleted ${rs(target.optDouble("amount"))} (${target.optString("category")})."
            }
            "list" -> {
                val from = if (a.optString("period") == "today") Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
                }.timeInMillis else monthStart()
                val list = items.filter { it.optLong("time") >= from }
                if (list.isEmpty()) return "No expenses saved for this period."
                return list.takeLast(30).joinToString("\n") {
                    "#${it.optInt("id")} ${fmt(it.optLong("time"), "d MMM")}: ${rs(it.optDouble("amount"))} " +
                        "${it.optString("category")} ${it.optString("note")}".trim()
                }
            }
        }
        // summary (default for anything else): this month or last month, by category
        val last = a.optString("period").contains("last") || a.optString("period").contains("pichl")
        val from = if (last) monthStart(-1) else monthStart()
        val to = if (last) monthStart() else Long.MAX_VALUE
        val list = items.filter { it.optLong("time") in from until to }
        if (list.isEmpty()) return "No expenses saved for ${if (last) "last month" else "this month"}."
        val total = list.sumOf { it.optDouble("amount") }
        val by = list.groupBy { it.optString("category") }.mapValues { e -> e.value.sumOf { it.optDouble("amount") } }
            .entries.sortedByDescending { it.value }
        val name = fmt(from, "MMMM yyyy")
        return "Expenses $name: total ${rs(total)} (${list.size} entries).\n" +
            by.joinToString("\n") { "${it.key}: ${rs(it.value)} (${(it.value * 100 / total).toInt()}%)" }
    }

    /** Month-end voice summary from the daily evening job (last day of the month). */
    fun monthEndNote(c: Context): String? {
        val cal = Calendar.getInstance()
        if (cal.get(Calendar.DAY_OF_MONTH) != cal.getActualMaximum(Calendar.DAY_OF_MONTH)) return null
        val r = tool(c, JSONObject().put("action", "summary"))
        return if (r.startsWith("No expenses")) null else r
    }
}

// ============================================================================ 6. battery + phone care

object PhoneCare {
    private fun sp(c: Context) = c.getSharedPreferences("jarvis_battery", Context.MODE_PRIVATE)

    /** Called on every battery change while Jarvis runs. Returns a sentence to say, or null. */
    fun onBattery(c: Context, i: Intent): String? {
        if (!Prefs.batteryAlerts(c)) return null
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level < 0 || scale <= 0) return null
        val pct = level * 100 / scale
        val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        val s = sp(c)
        if (charging) {
            s.edit().putBoolean("low_said", false).putBoolean("crit_said", false).apply()
            if (pct >= 100 && !s.getBoolean("full_said", false)) {
                s.edit().putBoolean("full_said", true).apply()
                return "Sir, battery poori charge ho gayi hai, charger hata dein."
            }
            return null
        }
        s.edit().putBoolean("full_said", false).apply()
        if (pct <= 5 && !s.getBoolean("crit_said", false)) {
            s.edit().putBoolean("crit_said", true).putBoolean("low_said", true).apply()
            return "Sir, battery sirf $pct percent hai, phone band hone wala hai. Foran charger lagayein."
        }
        if (pct <= 15 && !s.getBoolean("low_said", false)) {
            s.edit().putBoolean("low_said", true).apply()
            return "Sir, battery $pct percent reh gayi hai, charger laga lein."
        }
        return null
    }

    private fun size(f: File): Long = try {
        if (!f.exists()) 0L else if (f.isFile) f.length() else (f.listFiles() ?: emptyArray()).sumOf { size(it) }
    } catch (_: Exception) { 0L }

    private fun mb(b: Long): String = if (b >= 1024L * 1024 * 1024) String.format(Locale.US, "%.1f GB", b / 1073741824.0)
    else "${b / 1048576} MB"

    private fun deleteOld(f: File, before: Long): Long {
        var freed = 0L
        try {
            (f.listFiles() ?: emptyArray()).forEach {
                if (it.isDirectory) freed += deleteOld(it, before)
                else if (it.lastModified() < before) { val l = it.length(); if (it.delete()) freed += l }
            }
        } catch (_: Exception) {}
        return freed
    }

    /** Tool "phone_cleanup": report (default) or clean (only Jarvis's own temp files + optional old Jarvis files). */
    fun tool(c: Context, a: JSONObject): String {
        val root = Environment.getExternalStorageDirectory()
        val action = a.optString("action", "report").lowercase(Locale.ROOT)
        if (action == "clean") {
            var freed = 0L
            freed += deleteOld(c.cacheDir, System.currentTimeMillis() - 3600_000L) // keep the newest attachments
            c.externalCacheDir?.let { freed += deleteOld(it, System.currentTimeMillis()) }
            if (a.optBoolean("old_jarvis_files")) {
                val jf = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Jarvis")
                freed += deleteOld(jf, System.currentTimeMillis() - 30L * 24 * 3600_000)
            }
            return "Cleaned Jarvis's temporary files: ${mb(freed)} freed. (Other apps' files were not touched; " +
                "WhatsApp media and big files must be deleted by the user after checking.)"
        }
        val st = StatFs(root.path)
        val free = st.availableBytes
        val total = st.totalBytes
        val sb = StringBuilder("Storage: ${mb(free)} free of ${mb(total)} (${(free * 100 / total)}% free).\n")
        val wa = listOf(File(root, "Android/media/com.whatsapp/WhatsApp/Media"), File(root, "WhatsApp/Media"))
            .firstOrNull { it.exists() }
        if (wa != null) {
            sb.append("WhatsApp media total: ${mb(size(wa))}\n")
            (wa.listFiles() ?: emptyArray()).map { it.name to size(it) }.filter { it.second > 50L * 1048576 }
                .sortedByDescending { it.second }.take(5).forEach { sb.append("  - ${it.first}: ${mb(it.second)}\n") }
        }
        for (d in listOf(Environment.DIRECTORY_DOWNLOADS, Environment.DIRECTORY_DCIM, Environment.DIRECTORY_MOVIES)) {
            val f = Environment.getExternalStoragePublicDirectory(d)
            sb.append("$d: ${mb(size(f))}\n")
        }
        sb.append("Jarvis temp files: ${mb(size(c.cacheDir) + (c.externalCacheDir?.let { size(it) } ?: 0L))}\n")
        val big = mutableListOf<File>()
        fun scan(f: File, depth: Int) {
            if (depth > 6 || f.name.startsWith(".") && depth > 0) return
            (f.listFiles() ?: emptyArray()).forEach {
                if (it.isDirectory) { if (it.name != "Android" || depth > 0) scan(it, depth + 1) }
                else if (it.length() > 100L * 1048576) big.add(it)
            }
        }
        try { scan(root, 0) } catch (_: Exception) {}
        if (big.isNotEmpty()) {
            sb.append("Biggest files (over 100 MB):\n")
            big.sortedByDescending { it.length() }.take(8).forEach {
                sb.append("  - ${it.path.removePrefix(root.path + "/")}: ${mb(it.length())}\n")
            }
        }
        sb.append("Tip: say 'saaf kar do' to clear Jarvis's temp files. Also clear app caches from Settings > Storage.")
        return sb.toString()
    }
}

// ============================================================================ 7. one new thing every day

object Facts {
    private fun sp(c: Context) = c.getSharedPreferences("jarvis_facts", Context.MODE_PRIVATE)

    /** Tool "daily_fact": get = facts already told (so a new one is chosen), add = remember the one just told. */
    fun tool(c: Context, a: JSONObject): String {
        val list = try { JSONArray(sp(c).getString("list", "[]")) } catch (_: Exception) { JSONArray() }
        if (a.optString("action", "get") == "add") {
            val t = a.optString("text").trim().take(160)
            if (t.isNotBlank()) {
                list.put(t)
                val keep = JSONArray()
                for (i in maxOf(0, list.length() - 60) until list.length()) keep.put(list.get(i))
                sp(c).edit().putString("list", keep.toString()).apply()
            }
            return "Saved."
        }
        val told = (0 until list.length()).map { list.optString(it) }
        return "Facts already told (do NOT repeat these, pick something new; rotate topics: Islam/seerat, science, " +
            "space, history of Pakistan, cars and engines, human body, money/banking, world records):\n" +
            told.takeLast(60).joinToString("\n").ifBlank { "(none yet)" } +
            "\nAfter telling a new fact, call daily_fact with action add and a one-line summary of it."
    }
}

// ============================================================================ 8. read text in a picture

object ImageReader {
    private fun newestImage(dirs: List<File>): File? = dirs.flatMap { d ->
        (d.listFiles() ?: emptyArray()).filter {
            it.isFile && it.name.lowercase(Locale.ROOT).let { n -> n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp") }
        }
    }.maxByOrNull { it.lastModified() }

    private fun jpeg(c: Context, f: File): File {
        if (f.name.lowercase(Locale.ROOT).endsWith(".jpg") || f.name.lowercase(Locale.ROOT).endsWith(".jpeg")) {
            if (f.length() < 3_500_000) return f
        }
        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = if (f.length() > 4_000_000) 2 else 1 }
        val bmp = android.graphics.BitmapFactory.decodeFile(f.path, opts) ?: return f
        val out = File(c.cacheDir, "ocr_input.jpg")
        out.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
        return out
    }

    /** Tool "read_image_text": source = attached (default), screenshot or photo. */
    fun tool(c: Context, a: JSONObject): String {
        val root = Environment.getExternalStorageDirectory()
        val src = a.optString("source", "attached").lowercase(Locale.ROOT)
        val f: File? = when {
            src.startsWith("screen") -> newestImage(listOf(
                File(root, "Pictures/Screenshots"), File(root, "DCIM/Screenshots"), File(root, "Screenshots")
            ))
            src.startsWith("photo") || src.startsWith("gallery") || src.startsWith("camera") ->
                newestImage(listOf(File(root, "DCIM/Camera"), File(root, "Pictures")))
            else -> Attachments.lastImageFile(c).takeIf { it.exists() }
        }
        if (f == null || !f.exists()) return when {
            src.startsWith("screen") -> "No screenshot found (all files access may be off)."
            src.startsWith("photo") -> "No photo found in the camera folder (all files access may be off)."
            else -> "No picture is attached. Ask the user to attach the picture in the Jarvis chat, or say 'screenshot'."
        }
        val key = Prefs.geminiKey(c).ifBlank { if (BuildConfig.FREE) Prefs.claudeKey(c) else "" }
        if (key.isBlank()) return "Reading text from pictures needs the free Gemini key in Settings."
        return try {
            val text = FreeBrain.imageText(jpeg(c, f), key,
                "Copy ALL the text written in this picture exactly as written, line by line, in its own script " +
                    "(Urdu stays in Urdu letters, English in English). No comments, no translation. " +
                    "If there is no text, reply only: NO TEXT")
            if (text.trim() == "NO TEXT") "There is no readable text in the ${if (src.startsWith("screen")) "screenshot" else "picture"}."
            else "Text in the ${if (src.startsWith("screen")) "latest screenshot" else "picture"} (${fmt(f.lastModified())}):\n$text\n" +
                "(Read it out to the user; if long, read the main part and offer the rest.)"
        } catch (e: Exception) {
            "Could not read the picture: ${e.message?.take(120)}"
        }
    }
}
