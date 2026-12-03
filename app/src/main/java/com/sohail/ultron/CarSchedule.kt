package com.sohail.ultron

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.MediaStore
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Faysal Islamic Car Finance installment schedule, worked out exactly like the user's EMI_New.xlsx
 * "Calculation Sheet Variable rate", drawn as a picture and optionally sent to someone on WhatsApp.
 */
object CarSchedule {

    class Car(val name: String, val price: Double, val cc: Int? = null)

    // ---------------------------------------------------------------- bank rules (editable by voice)

    /** Engine size: from the list ("Name = price, cc") or a guess from the model name. */
    fun ccOf(car: Car): Int? {
        car.cc?.let { return it }
        val n = car.name.lowercase(Locale.ROOT)
        val guess = listOf(
            "mehran" to 796, "alto" to 658, "every" to 658, "cultus" to 998, "wagon" to 998, "karvaan" to 998,
            "swift" to 1197, "fronx" to 1197, "yaris" to 1329, "corolla cross" to 1798, "corolla" to 1798,
            "city" to 1199, "civic" to 1498, "hr-v" to 1498, "hrv" to 1498, "br-v" to 1498, "alsvin" to 1480,
            "stonic" to 1368, "sportage" to 1999, "tucson" to 1999, "fortuner" to 2694, "hilux" to 2694
        ).firstOrNull { n.contains(it.first) }?.second
        if (n.contains("yaris") && n.contains("1.5")) return 1496
        if (n.contains("city") && n.contains("1.5")) return 1498
        if (n.contains("corolla") && n.contains("1.6")) return 1598
        return guess
    }

    class Limits(val minDp: Double, val maxFinance: Double, val ccLimit: Int, val maxYearsAbove: Int, val maxYears: Int)

    fun limits(ctx: Context) = Limits(
        Prefs.rate(ctx, "min_dp", 30.0) / 100, Prefs.rate(ctx, "max_finance", 3_000_000.0),
        Prefs.rate(ctx, "cc_limit", 1000.0).toInt(), Prefs.rate(ctx, "max_years_above", 3.0).toInt(),
        Prefs.rate(ctx, "max_years", 5.0).toInt()
    )

    fun maxYearsFor(ctx: Context, car: Car): Int {
        val l = limits(ctx)
        val cc = ccOf(car) ?: (l.ccLimit + 1) // unknown engine: play safe
        return if (cc > l.ccLimit) minOf(l.maxYearsAbove, l.maxYears) else l.maxYears
    }

    /** The smallest down payment the rules allow for this car (min % and the financing cap). */
    fun minDpFor(ctx: Context, car: Car): Double {
        val l = limits(ctx)
        // Rounded UP to a whole percent (41.3% -> 42%), so financing stays within the cap and no decimals show.
        val forCap = if (car.price > l.maxFinance) Math.ceil((car.price - l.maxFinance) / car.price * 100 - 1e-9) / 100 else 0.0
        return maxOf(l.minDp, forCap)
    }

    /** Applies the bank rules. Returns (dp to use, years to use, note) or an error message. */
    fun applyRules(ctx: Context, car: Car, dpIn: Double, years: Int): Triple<Double, Int, String>? {
        val l = limits(ctx)
        if (dpIn < l.minDp - 1e-9) return null
        if (years > maxYearsFor(ctx, car)) return null
        val need = minDpFor(ctx, car)
        return if (dpIn + 1e-9 < need) Triple(need, years,
            "Max financing ${rs(l.maxFinance)}, so down payment raised to ${Math.round(need * 100)}% (${rs(car.price * need)}).")
        else Triple(dpIn, years, "")
    }

    fun rulesText(ctx: Context): String {
        val l = limits(ctx)
        return "Bank rules: minimum down payment ${(l.minDp * 100).toInt()}%, maximum financing ${rs(l.maxFinance)}, " +
            "cars above ${l.ccLimit}cc maximum ${l.maxYearsAbove} years, others maximum ${l.maxYears} years."
    }

    class Result(
        val car: Car, val dpPct: Double, val years: Int, val customer: String,
        val kibor: Double, val margin: Double, val takaful: Double, val tracker: Double,
        val processing: Double, val trackerMgmt: Double
    ) {
        val pricing = kibor + margin
        val dp = car.price * dpPct
        val finance = car.price - dp
        val monthlyRate = pricing / 365 * 30
        val n = years * 12
        val factor = monthlyRate / (1 - (1 + monthlyRate).pow(-n))
        val installment = (finance * factor).roundToLong()

        /** Supplementary (takaful) rental for a year: 90%, 85%, 80% ... of the cost, none in the last year. */
        fun supplementary(year: Int): Long =
            if (year >= years) 0 else (car.price * (0.90 - 0.05 * (year - 1)) * takaful / 12).roundToLong()

        fun total(year: Int) = installment + supplementary(year) + tracker.roundToLong()
        val firstTakaful = car.price * takaful
        val upfront = dp + firstTakaful + processing + trackerMgmt
    }

    // ---------------------------------------------------------------- car list

    /** "Name = price" or "Name = price, cc" per line; lines starting with # are headings. */
    fun cars(ctx: Context): List<Car> = Prefs.carList(ctx).lines().mapNotNull { line ->
        if (line.trim().startsWith("#") || !line.contains("=")) return@mapNotNull null
        val name = line.substringBefore("=").trim()
        val rest = line.substringAfter("=").lowercase(Locale.ROOT).replace("rs", "").trim()
        // "2994861, 658" or "2,994,861 | 658cc"
        val bits = rest.split("|", ";", " , ").map { it.trim() }
        val (pricePart, ccPart) = when {
            bits.size >= 2 -> bits[0] to bits[1]
            rest.contains("cc") -> {
                val m = Regex("([0-9]{3,4})\\s*cc").find(rest)
                if (m != null) rest.substring(0, m.range.first).trim().trimEnd(',', ' ') to m.groupValues[1] else rest to ""
            }
            else -> {
                // "2994861, 658": a comma followed by a space separates the cc (2,994,861 has no spaces)
                val m = Regex("^([0-9,.]+),\\s+([0-9]{3,4})$").find(rest)
                if (m != null) m.groupValues[1] to m.groupValues[2] else rest to ""
            }
        }
        val price = pricePart.replace(",", "").trim().toDoubleOrNull() ?: return@mapNotNull null
        val cc = ccPart.replace("cc", "").trim().toIntOrNull()
        if (name.isEmpty()) null else Car(name, price, cc)
    }

    private fun norm(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")

    /** Finds the car; returns null plus a hint when it is unknown or ambiguous. */
    fun find(ctx: Context, query: String): Pair<Car?, String> {
        val all = cars(ctx)
        if (all.isEmpty()) return null to "The car price list is empty. Ask the user to add cars in Jarvis settings."
        val q = norm(query)
        all.firstOrNull { norm(it.name) == q }?.let { return it to "" }
        val words = query.lowercase(Locale.ROOT).split(Regex("\\s+")).map { norm(it) }.filter { it.isNotEmpty() }
        val hits = all.filter { c -> words.all { w -> norm(c.name).contains(w) } }
        if (hits.size == 1) return hits[0] to ""
        val loose = all.filter { c -> norm(c.name).contains(q) || q.contains(norm(c.name)) }
        if (loose.size == 1) return loose[0] to ""
        val near = (hits + loose).ifEmpty { all.filter { c -> words.any { norm(c.name).contains(it) } } }.distinct()
        return null to if (near.isEmpty()) {
            "No car called \"$query\" in the price list. Cars in the list: " + all.joinToString(", ") { it.name }
        } else {
            "Which one did the user mean? Matching cars: " + near.joinToString(", ") { it.name } +
                ". If only one makes sense (e.g. 'XR' means 'VXR'), call again with its exact name."
        }
    }

    fun setPrice(ctx: Context, name: String, priceText: String, ccText: String = ""): String {
        val price = priceText.lowercase(Locale.ROOT).replace(",", "").replace("rs", "").trim().let {
            if (it.endsWith("lakh")) it.removeSuffix("lakh").trim().toDoubleOrNull()?.times(100_000) else it.toDoubleOrNull()
        } ?: return "Give the price as a number."
        if (name.isBlank()) return "Give the car name."
        val lines = Prefs.carList(ctx).lines().filter { it.isNotBlank() }
            .filterNot { l -> norm(l.split("=", ":", "\t").first()) == norm(name) }
        val cc = ccText.lowercase(Locale.ROOT).replace("cc", "").trim().toIntOrNull()
        Prefs.setCarList(ctx, (lines + ("$name = ${price.roundToLong()}" + (if (cc != null) ", $cc" else ""))).joinToString("\n"))
        return "Saved $name at ${rs(price)}" + (if (cc != null) " (${cc}cc)" else "") + " in the car price list."
    }

    // ---------------------------------------------------------------- tool

    /** Reads a rupee value from free text: "22 lakh", "2,200,000", "22 lac", "2.2 million". */
    fun parseValue(s: String): Double? {
        val t = s.lowercase(Locale.ROOT).replace(",", "").replace("rs", "").replace("pkr", "").replace("/-", "").trim()
        if (t.isBlank()) return null
        val m = Regex("([0-9]+(?:\\.[0-9]+)?)\\s*(lakh|lakhs|lac|lacs|lk|k|crore|cr|million|m)?").find(t) ?: return t.toDoubleOrNull()
        val n = m.groupValues[1].toDoubleOrNull() ?: return null
        return when (m.groupValues[2]) {
            "lakh", "lakhs", "lac", "lacs", "lk" -> n * 100_000
            "crore", "cr" -> n * 10_000_000
            "million", "m" -> n * 1_000_000
            "k" -> n * 1_000
            else -> n
        }
    }

    /** Looks up the typical used/market price of a described car (e.g. "Alto VXR 2021") on the web. */
    fun priceFromWeb(ctx: Context, desc: String): Pair<Double?, String> {
        val key = Prefs.claudeKey(ctx)
        if (key.isBlank()) return null to "no key"
        return try {
            val out = ClaudeClient(key, requireService = false, model = "claude-sonnet-5-5").withWebSearch(
                "You check used-car market prices in Pakistan. Search PakWheels (and OLX if needed) for the typical used " +
                    "market price of the EXACT car described (model, variant and year). Reply with ONLY one JSON object: " +
                    "{\"price\": the typical asking price in PKR as a plain number (the middle of current listings for that " +
                    "model and year), or null if you cannot find it, \"source\":\"site and what you based it on\"}. " +
                    "Use a single realistic number. Never guess wildly.",
                "Car: $desc. Today is ${SimpleDateFormat("d MMM yyyy", Locale.US).format(Date())}."
            )
            val s = out.indexOf('{'); val e = out.lastIndexOf('}')
            if (s < 0 || e <= s) return null to "no result"
            val j = JSONObject(out.substring(s, e + 1))
            val p = if (j.isNull("price")) null else j.optDouble("price", 0.0).takeIf { it > 50_000 }
            p to j.optString("source")
        } catch (e: Exception) {
            null to (e.message?.take(100) ?: "error")
        }
    }

    fun run(ctx: Context, args: JSONObject): String {
        // "1 aur 2 saal" / "1,2": one schedule for each tenor
        val tenors = Regex("\\d+").findAll(args.optString("years")).map { it.value.toInt() }.filter { it in 1..7 }.distinct().toList()
        if (tenors.size > 1) {
            return tenors.joinToString("\n") { y -> run(ctx, JSONObject(args.toString()).put("years", y.toString())) }
        }
        val modelText = args.optString("model")
        // BUG FIX: "Cultus 2020" (a used car with a model year) was matched to the new "Cultus VXL" from the list.
        val usedCar = Regex("\\b(19[89]\\d|20[0-3]\\d)\\b").containsMatchIn(modelText) ||
            Regex("(?i)(used|old|purani|second hand|2nd hand)").containsMatchIn(modelText)
        var (car, hint) = if (usedCar) Pair<Car?, String>(null, "") else find(ctx, modelText)
        if (usedCar && args.optString("value").isBlank() && args.optString("price").isBlank()) args.put("web_price", true)
        // A price from a document (dealer price list / quotation) wins over the stored list price.
        if (args.optBoolean("use_value", false)) {
            val v = parseValue(args.optString("value"))
            if (v != null && v > 50_000) {
                val cc = args.optInt("cc", 0).takeIf { it > 0 } ?: car?.cc
                car = Car(args.optString("model").trim().ifBlank { car?.name ?: "Car" }, v, cc)
            }
        }
        // Car not in the price list (used car or other model): use a stated value, or look the price up on the web.
        if (car == null) {
            val desc = args.optString("model").trim()
            val stated = parseValue(args.optString("value").ifBlank { args.optString("price") })
            car = when {
                stated != null && stated > 50_000 -> Car(desc, stated, args.optInt("cc", 0).takeIf { it > 0 })
                args.optBoolean("web_price", false) -> priceFromWeb(ctx, desc).first?.let { Car(desc, it) }
                else -> null
            }
        }
        if (car == null) return hint
        val dpRaw = args.optString("down_payment").trim()
        val dpText = dpRaw.replace("%", "").trim()
        // BUG FIX: "10 lakh" (an amount) silently became the default 30%. An amount is now a share of the price.
        val dpNum = dpText.toDoubleOrNull()
        var dp = when {
            dpRaw.isEmpty() -> limits(ctx).minDp * 100
            dpNum != null && dpNum <= 100 && !dpRaw.contains("lac", true) && !dpRaw.contains("lakh", true) -> dpNum
            else -> {
                val amount = parseValue(dpRaw) ?: return "Couldn't read the down payment '$dpRaw' (say a percent like 35% or an amount like 10 lakh)."
                if (amount >= car.price) return "Down payment ${rs(amount)} is more than the car price ${rs(car.price)}."
                amount / car.price * 100
            }
        }
        if (dp > 1) dp /= 100
        if (dp <= 0 || dp >= 1) return "Down payment percent must be between 1 and 99."
        val yearsAsked = args.optString("years").trim().toDoubleOrNull()?.toInt() ?: maxYearsFor(ctx, car)
        if (yearsAsked !in 1..7) return "Tenor must be 1 to 7 years."
        val ruled = applyRules(ctx, car, dp, yearsAsked)
            ?: return "RULE: not allowed. " + rulesText(ctx) + " ${car.name}" +
                (ccOf(car)?.let { " is ${it}cc" } ?: " engine size unknown (treated as above the limit)") +
                ", so max ${maxYearsFor(ctx, car)} years and at least ${String.format(Locale.US, "%.0f", Math.ceil(minDpFor(ctx, car) * 100))}% down. Ask the user/customer to choose within these."
        dp = ruled.first
        val years = ruled.second
        val ruleNote = ruled.third
        val r = Result(
            car, dp, years, args.optString("customer").trim(),
            Prefs.rate(ctx, "kibor", 13.3) / 100, Prefs.rate(ctx, "margin", 6.0) / 100,
            Prefs.rate(ctx, "takaful", 1.5) / 100, Prefs.rate(ctx, "tracker_fee", 1500.0),
            Prefs.rate(ctx, "processing_fee", 8000.0), Prefs.rate(ctx, "tracker_mgmt", 22000.0)
        )
        val uri = save(ctx, draw(r, Prefs.userName(ctx)), "Schedule_${norm(car.name)}_${(dp * 100).toInt()}pct_${years}y.png")
            ?: return "Could not save the schedule picture."
        val summary = (if (ruleNote.isNotBlank()) "$ruleNote " else "") + "${car.name}: price ${rs(car.price)}, ${String.format(Locale.US, "%.1f", dp * 100).removeSuffix(".0")}% down ${rs(r.dp)}, " +
            "finance ${rs(r.finance)}, $years years at ${pct(r.pricing)}. Monthly installment ${rs(r.installment.toDouble())}, " +
            "first year total monthly ${rs(r.total(1).toDouble())}. Upfront payment ${rs(r.upfront)}. " +
            "Picture saved in Pictures/Jarvis."

        val sendTo = args.optString("send_to").trim()
        WorkLog.add(ctx, "schedule", "${car.name} ${(dp * 100).toInt()}% / $years yrs" + (if (sendTo.isNotEmpty()) " -> $sendTo" else ""))
        if (sendTo.isNotEmpty()) {
            val sent = sendWhatsApp(ctx, uri, sendTo, "${car.name} - ${(dp * 100).toInt()}% / $years years schedule")
            if (sent.startsWith("Sent")) MissedSchedules.sent(ctx, sendTo)
            return "$summary $sent"
        }
        if (args.optString("open").trim().lowercase(Locale.ROOT) in listOf("true", "yes", "1")) {
            try {
                ctx.startActivity(
                    Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/png")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                )
            } catch (_: Exception) {
            }
        }
        return summary
    }

    // ---------------------------------------------------------------- comparison picture

    private fun rates(ctx: Context, car: Car, dp: Double, years: Int) = Result(
        car, dp, years, "",
        Prefs.rate(ctx, "kibor", 13.3) / 100, Prefs.rate(ctx, "margin", 6.0) / 100,
        Prefs.rate(ctx, "takaful", 1.5) / 100, Prefs.rate(ctx, "tracker_fee", 1500.0),
        Prefs.rate(ctx, "processing_fee", 8000.0), Prefs.rate(ctx, "tracker_mgmt", 22000.0)
    )

    /** One picture comparing several down payments and tenors for the same car. */
    fun compare(ctx: Context, args: JSONObject): String {
        val (car, hint) = find(ctx, args.optString("model"))
        if (car == null) return hint
        val dps = args.optString("down_payments").ifBlank { "20,30,50" }.split(",", " ", "/")
            .mapNotNull { it.replace("%", "").trim().toDoubleOrNull() }.map { if (it > 1) it / 100 else it }
            .filter { it > 0 && it < 1 }.distinct().take(5)
        val yrs = args.optString("years_list").ifBlank { "3,5" }.split(",", " ", "/")
            .mapNotNull { it.trim().toDoubleOrNull()?.toInt() }.filter { it in 1..7 }.distinct().take(4)
        if (dps.isEmpty() || yrs.isEmpty()) return "Give down payments like 20,30,50 and years like 3,5."
        // keep only what the bank rules allow
        val minDp = minDpFor(ctx, car)
        val maxY = maxYearsFor(ctx, car)
        val okDps = dps.map { maxOf(it, minDp) }.distinct()
        val okYrs = yrs.filter { it <= maxY }.ifEmpty { listOf(maxY) }
        return compareDraw(ctx, car, okDps, okYrs, args)
    }

    private fun compareDraw(ctx: Context, car: Car, dps: List<Double>, yrs: List<Int>, args: JSONObject): String {

        val w = 1080
        val colW = (w - 80 - 300f) / yrs.size
        val rowH = 150f
        val h = (230 + 150 + rowH * dps.size + 220).toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val navy = Color.rgb(0, 51, 102)
        val fill = Paint()
        val line = Paint().apply { color = Color.rgb(190, 196, 206); style = Paint.Style.STROKE; strokeWidth = 2f }
        val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(25, 30, 40); textSize = 28f }
        val b = Paint(t).apply { typeface = Typeface.DEFAULT_BOLD }
        fill.color = navy
        c.drawRect(0f, 0f, w.toFloat(), 170f, fill)
        fill.color = Color.rgb(200, 160, 40)
        c.drawRect(0f, 170f, w.toFloat(), 178f, fill)
        val white = Paint(b).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; textSize = 36f }
        c.drawText("FAYSAL ISLAMIC CAR FINANCE", w / 2f, 70f, white)
        white.textSize = 30f
        c.drawText("${car.name}  ·  ${rs(car.price)}", w / 2f, 118f, white)
        white.textSize = 22f; white.typeface = Typeface.DEFAULT
        c.drawText("Installment options", w / 2f, 154f, white)

        var y = 220f
        val m = 40f
        fill.color = Color.rgb(222, 230, 242)
        c.drawRect(m, y, w - m, y + 90, fill)
        c.drawText("Down payment", m + 16, y + 40, b)
        c.drawText("& upfront", m + 16, y + 74, Paint(t).apply { textSize = 22f })
        yrs.forEachIndexed { i, yr ->
            val x = m + 300 + i * colW
            c.drawText("$yr Years", x + colW / 2, y + 40, Paint(b).apply { textAlign = Paint.Align.CENTER })
            c.drawText("monthly (1st yr)", x + colW / 2, y + 74, Paint(t).apply { textSize = 22f; textAlign = Paint.Align.CENTER })
            c.drawRect(x, y, x + colW, y + 90, line)
        }
        c.drawRect(m, y, m + 300, y + 90, line)
        y += 90
        dps.forEachIndexed { r, dp ->
            fill.color = if (r % 2 == 0) Color.WHITE else Color.rgb(242, 245, 250)
            c.drawRect(m, y, w - m, y + rowH, fill)
            val first = rates(ctx, car, dp, yrs[0])
            c.drawText("${(dp * 100).toInt()}%  ·  ${rs(first.dp)}", m + 16, y + 52, b)
            c.drawText("Upfront ${rs(first.upfront)}", m + 16, y + 96, Paint(t).apply { textSize = 22f; color = Color.rgb(90, 96, 110) })
            c.drawRect(m, y, m + 300, y + rowH, line)
            yrs.forEachIndexed { i, yr ->
                val res = rates(ctx, car, dp, yr)
                val x = m + 300 + i * colW
                c.drawText(rs(res.total(1).toDouble()), x + colW / 2, y + 62,
                    Paint(b).apply { textAlign = Paint.Align.CENTER; color = navy; textSize = 32f })
                c.drawText("inst. ${num(res.installment.toDouble())}", x + colW / 2, y + 104,
                    Paint(t).apply { textAlign = Paint.Align.CENTER; textSize = 22f; color = Color.rgb(90, 96, 110) })
                c.drawRect(x, y, x + colW, y + rowH, line)
            }
            y += rowH
        }
        y += 40
        val note = Paint(t).apply { textSize = 22f; color = Color.rgb(80, 86, 96) }
        for (sLine in listOf(
            "* Monthly = installment + takaful rental + tracker fee (1st year).",
            "* Upfront = down payment + 1st year takaful + processing + tracker fees (excl. FED).",
            "* Installments are subject to annual KIBOR revision. Calculations are tentative."
        )) { c.drawText(sLine, m, y, note); y += 32 }
        val by = Prefs.userName(ctx)
        c.drawText((if (by.isBlank()) "" else "Prepared by $by  ·  ") + SimpleDateFormat("d MMM yyyy", Locale.US).format(Date()),
            m, y + 10, Paint(note).apply { color = Color.rgb(130, 136, 146) })

        val uri = save(ctx, bmp, "Compare_${norm(car.name)}.png") ?: return "Could not save the picture."
        val sendTo = args.optString("send_to").trim()
        WorkLog.add(ctx, "schedule", "${car.name} comparison" + (if (sendTo.isNotEmpty()) " -> $sendTo" else ""))
        val summary = "${car.name} comparison made (${dps.joinToString("/") { "${(it * 100).toInt()}%" }} down, ${yrs.joinToString("/")} years). Saved in Pictures/Jarvis."
        if (sendTo.isNotEmpty()) return summary + " " + sendWhatsApp(ctx, uri, sendTo, "${car.name} - installment options")
        if (args.optString("open").trim().lowercase(Locale.ROOT) in listOf("true", "yes", "1")) {
            try {
                ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/png")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } catch (_: Exception) {}
        }
        return summary
    }

    // ---------------------------------------------------------------- WhatsApp

    /** Resolves a contact name or a typed number to WhatsApp's 92XXXXXXXXXX form. */
    fun phoneFor(ctx: Context, who: String): String? {
        val digits = who.filter { it.isDigit() }
        if (digits.length >= 10) return normalize(digits)
        val hit = ContactMatch.find(ctx, who).best ?: return null
        return normalize(hit.number.filter { c -> c.isDigit() })
    }

    /** Message to return instead of sending when two contacts fit the name equally (null = fine). */
    fun whichContact(ctx: Context, who: String): String? {
        if (who.filter { it.isDigit() }.length >= 10) return null
        val r = ContactMatch.find(ctx, who)
        return if (r.best == null && r.ties.size > 1) ContactMatch.askWhich(who, r) else null
    }

    fun contactName(ctx: Context, who: String): String = ContactMatch.find(ctx, who).best?.name ?: who

    private fun normalize(d: String): String = when {
        d.startsWith("00") -> d.drop(2)
        d.startsWith("0") -> "92" + d.drop(1)
        d.length == 10 && d.startsWith("3") -> "92$d"
        else -> d
    }

    fun sendWhatsApp(ctx: Context, uri: Uri, who: String, caption: String, mime: String = "image/png"): String {
        whichContact(ctx, who)?.let { return it }
        val phone = phoneFor(ctx, who) ?: return "But I could not find a phone number for $who, so it was not sent."
        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull {
            try { ctx.packageManager.getPackageInfo(it, 0); true } catch (_: Exception) { false }
        } ?: return "WhatsApp is not installed, so it was not sent."
        val i = Intent(Intent.ACTION_SEND).apply {
            type = mime
            setPackage(pkg)
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, caption)
            putExtra("jid", "$phone@s.whatsapp.net")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (!Unlocker.ensureUnlocked(ctx, "sending a schedule to $who")) {
            Thread.sleep(2500)
            if (!Unlocker.ensureUnlocked(ctx, "sending a schedule to $who (2nd try)")) {
                Daily.notify(ctx, "Schedule not sent to $who", "Phone was locked: ${Unlocker.lastReport}")
                return "The phone is locked, so it was not sent (${Unlocker.lastReport})"
            }
        }
        if (Unlocker.justUnlocked()) Thread.sleep(900) // let the lock screen finish closing before opening WhatsApp
        try {
            ctx.startActivity(i)
        } catch (e: Exception) {
            Unlocker.relockIfWeUnlocked()
            return "WhatsApp could not be opened: ${e.message}"
        }
        val svc = JarvisAccessibilityService.instance
            ?: return "WhatsApp is open with the picture; screen control is off, so the user must press Send."
        try {
            for (t in 0 until 16) { // wait up to 8 s for WhatsApp's preview screen
                Thread.sleep(500)
                if (svc.clickWhatsAppSend()) { Thread.sleep(1200); return "Sent to $who on WhatsApp." }
            }
            Daily.notify(ctx, "Schedule not sent to $who", "WhatsApp opened but Send could not be pressed.")
            return "WhatsApp is open with the picture but I could not press Send; the user should press it."
        } finally {
            Unlocker.relockIfWeUnlocked()
        }
    }

    // ---------------------------------------------------------------- picture

    private fun rs(v: Double) = "Rs " + String.format(Locale.US, "%,d", v.roundToLong())
    private fun num(v: Double) = String.format(Locale.US, "%,d", v.roundToLong())
    private fun pct(v: Double) = String.format(Locale.US, "%.2f%%", v * 100).replace(".00%", "%")

    fun draw(r: Result, preparedBy: String): Bitmap {
        val w = 1080
        val h = 2100 + (r.years - 5).coerceAtLeast(0) * 60
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val navy = Color.rgb(0, 51, 102)
        val gold = Color.rgb(200, 160, 40)
        val grid = Color.rgb(190, 196, 206)
        val zebra = Color.rgb(242, 245, 250)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(25, 30, 40); textSize = 30f }
        val bold = Paint(text).apply { typeface = Typeface.DEFAULT_BOLD }
        val fill = Paint()
        val line = Paint().apply { color = grid; style = Paint.Style.STROKE; strokeWidth = 2f }
        val m = 40f

        // header
        fill.color = navy
        c.drawRect(0f, 0f, w.toFloat(), 170f, fill)
        fill.color = gold
        c.drawRect(0f, 170f, w.toFloat(), 178f, fill)
        val white = Paint(bold).apply { color = Color.WHITE; textSize = 38f; textAlign = Paint.Align.CENTER }
        c.drawText("FAYSAL BANK LIMITED", w / 2f, 66f, white)
        white.textSize = 30f
        c.drawText("FAYSAL ISLAMIC CAR FINANCE", w / 2f, 108f, white)
        white.textSize = 26f
        white.typeface = Typeface.DEFAULT
        c.drawText("INSTALLMENT CALCULATION SHEET", w / 2f, 148f, white)

        var y = 220f
        fun section(title: String) {
            fill.color = navy
            c.drawRect(m, y, w - m, y + 50, fill)
            c.drawText(title, m + 16, y + 35, Paint(bold).apply { color = Color.WHITE; textSize = 28f })

            y += 50
        }

        // Draws text no wider than maxW, shrinking the font if needed, so nothing overlaps.
        fun fit(t: String, x: Float, yy: Float, maxW: Float, p: Paint) {
            val q = Paint(p)
            while (q.measureText(t) > maxW && q.textSize > 16f) q.textSize -= 1f
            c.drawText(t, x, yy, q)
        }
        val split = 600f
        val labelW = split - m - 28
        val valueW = w - m - split - 32

        fun row(label: String, value: String, i: Int, valueBold: Boolean = false) {
            fill.color = if (i % 2 == 0) Color.WHITE else zebra
            c.drawRect(m, y, w - m, y + 50, fill)
            c.drawRect(m, y, w - m, y + 50, line)
            c.drawLine(split, y, split, y + 50, line)
            fit(label, m + 16, y + 34, labelW, text)
            fit(value, split + 18, y + 34, valueW, if (valueBold) bold else text)
            y += 50
        }

        section("FINANCE DETAILS")
        val details = mutableListOf<Pair<String, String>>()
        if (r.customer.isNotBlank()) details.add("Name of Applicant" to r.customer)
        details.add("Facility Type" to "Diminishing Musharakah")
        details.add("Make & Model" to r.car.name)
        details.add("Total Cost of Vehicle" to rs(r.car.price))
        details.add("Down Payment (%)" to pct(r.dpPct))
        details.add("Down Payment (Rs.)" to rs(r.dp))
        details.add("Finance Amount" to rs(r.finance))
        details.add("Tenor" to "${r.years} Years (${r.n} months)")
        details.forEachIndexed { i, p -> row(p.first, p.second, i, p.first == "Make & Model") }

        y += 24
        section("UP-FRONT PAYMENTS")
        row("(A) Down Payment", rs(r.dp), 0)
        row("(B) 1st Year Takaful @ ${pct(r.takaful)}", rs(r.firstTakaful), 1)
        row("(C) Processing Fee (excl. FED)", rs(r.processing), 2)
        row("(D) Tracker Management Fee (excl. FED)", rs(r.trackerMgmt), 3)
        fill.color = Color.rgb(255, 246, 214)
        c.drawRect(m, y, w - m, y + 54, fill)
        c.drawRect(m, y, w - m, y + 54, line)
        c.drawLine(split, y, split, y + 54, line)
        fit("TOTAL PAYABLE (Pay Order / Chq.)", m + 16, y + 37, labelW, bold)
        fit(rs(r.upfront), split + 18, y + 37, valueW, Paint(bold).apply { color = navy })
        y += 54

        y += 24
        section("REPAYMENT SCHEDULE")
        val cols = floatArrayOf(m, 150f, 380f, 610f, 800f, w - m)
        val heads = listOf("Year", "Monthly\nInstallment", "Supplementary\nRental", "Additional\nRental", "Total Monthly\nPayment")
        fill.color = Color.rgb(222, 230, 242)
        c.drawRect(m, y, w - m, y + 80, fill)
        val hp = Paint(bold).apply { textSize = 24f; textAlign = Paint.Align.CENTER }
        for (i in heads.indices) {
            val cx = (cols[i] + cols[i + 1]) / 2
            heads[i].split("\n").forEachIndexed { k, s -> c.drawText(s, cx, y + 34 + k * 28, hp) }
            c.drawRect(cols[i], y, cols[i + 1], y + 80, line)
        }
        y += 80
        val cp = Paint(text).apply { textAlign = Paint.Align.RIGHT; textSize = 29f }
        val cb = Paint(cp).apply { typeface = Typeface.DEFAULT_BOLD; color = navy }
        var tI = 0L; var tS = 0L; var tA = 0L; var tT = 0L
        for (yr in 1..r.years) {
            val vals = listOf(r.installment, r.supplementary(yr), r.tracker.roundToLong(), r.total(yr))
            tI += vals[0] * 12; tS += vals[1] * 12; tA += vals[2] * 12; tT += vals[3] * 12
            fill.color = if (yr % 2 == 1) Color.WHITE else zebra
            c.drawRect(m, y, w - m, y + 52, fill)
            c.drawText("$yr", (cols[0] + cols[1]) / 2, y + 36, Paint(text).apply { textAlign = Paint.Align.CENTER })
            vals.forEachIndexed { i, v -> c.drawText(num(v.toDouble()), cols[i + 2] - 14, y + 36, if (i == 3) cb else cp) }
            for (i in 0 until 5) c.drawRect(cols[i], y, cols[i + 1], y + 52, line)
            y += 52
        }
        fill.color = Color.rgb(222, 230, 242)
        c.drawRect(m, y, w - m, y + 54, fill)
        c.drawText("TOTAL", (cols[0] + cols[1]) / 2, y + 37, Paint(bold).apply { textAlign = Paint.Align.CENTER; textSize = 26f })
        listOf(tI, tS, tA, tT).forEachIndexed { i, v ->
            c.drawText(num(v.toDouble()), cols[i + 2] - 14, y + 37, Paint(cb).apply { textSize = 27f; color = Color.BLACK })
        }
        for (i in 0 until 5) c.drawRect(cols[i], y, cols[i + 1], y + 54, line)
        y += 54

        y += 34
        val note = Paint(text).apply { textSize = 23f; color = Color.rgb(80, 86, 96) }
        for (s in listOf(
            "* Installments are subject to annual revision based on change in KIBOR.",
            "* Registration will be charged as per E.T.O before delivery of vehicle.",
            "* Bank will arrange remaining years Takaful. All charges are excluding FED.",
            "* In case of non-filer, WHT of 4% of asset value will be applicable.",
            "* Above mentioned calculations are tentative."
        )) {
            c.drawText(s, m, y, note); y += 34
        }
        y += 10
        val foot = Paint(text).apply { textSize = 22f; color = Color.rgb(130, 136, 146) }
        val by = if (preparedBy.isBlank()) "" else "Prepared by $preparedBy  ·  "
        c.drawText(by + SimpleDateFormat("d MMM yyyy", Locale.US).format(Date()), m, y, foot)
        // Trim the empty space at the bottom.
        val usedH = (y + 36).toInt().coerceAtMost(h)
        return if (usedH < h) Bitmap.createBitmap(bmp, 0, 0, w, usedH) else bmp
    }

    private fun save(ctx: Context, bmp: Bitmap, name: String): Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Jarvis")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            ctx.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            uri
        } catch (_: Exception) {
            null
        }
    }
}
