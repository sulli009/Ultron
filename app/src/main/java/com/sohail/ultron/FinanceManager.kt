package com.sohail.ultron

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.pow

/**
 * Financing Manager: EMI calculator (car with the bank's rules + other loans), documents checklist by the
 * customer's profession, and a case tracker with manual status updates. Ultron can use it by voice too
 * (tool finance_case).
 */
object Finance {
    val STATUSES = listOf("Lead", "Documents pending", "Submitted", "Verification", "Approved", "Disbursed", "Rejected")
    val PROFILES = listOf("Salaried", "Businessman (self-employed)", "Professional (doctor, engineer, lawyer)", "Landlord (rental income)")
    val LOANS = listOf("Car (new)", "Car (used)", "Personal", "Home", "Business", "Bike / other")

    private val COMMON = listOf(
        "CNIC copy (applicant)", "2 passport-size photos", "Signed application form",
        "Latest utility bill (residence proof)", "2 references: names, CNIC copies, phone numbers"
    )
    private val BY_PROFILE = mapOf(
        PROFILES[0] to listOf(
            "Last 3 salary slips", "Salary certificate / employment letter", "6 months bank statement (salary account)",
            "Office ID / visiting card", "Job continuity proof (6 months+, confirmed)"
        ),
        PROFILES[1] to listOf(
            "Business proof: NTN / registration / chamber certificate / partnership deed",
            "12 months business bank statement", "6 months personal bank statement",
            "Shop / office proof (ownership or rent agreement)", "Tax returns, last 2 years (if filer)", "Business visiting card"
        ),
        PROFILES[2] to listOf(
            "Degree + professional license (PMDC / PEC / Bar)", "Proof of practice (clinic / firm / letter)",
            "12 months bank statement", "Tax returns, last 2 years (if filer)"
        ),
        PROFILES[3] to listOf(
            "Property ownership documents", "Rent agreements", "12 months bank statement showing rent",
            "Tax returns (if filer)"
        )
    )
    private val CAR_NEW = listOf("Car quotation / proforma invoice from dealer")
    private val CAR_USED = listOf("Registration book copy", "Valuation / inspection report", "Seller's CNIC copy", "Seller's bank details / sale agreement")
    private val CO_BORROWER = listOf("Co-borrower CNIC copy", "Co-borrower income proof")

    private fun sp(c: Context) = c.getSharedPreferences("jarvis_finance", Context.MODE_PRIVATE)

    // ---------------- documents (editable lists) ----------------

    private fun extraKey(profile: String) = "extra_" + profile.take(20)
    private fun hiddenKey(profile: String) = "hidden_" + profile.take(20)

    fun docs(c: Context, profile: String, loan: String, coBorrower: Boolean): List<String> {
        val hidden = set(c, hiddenKey(profile))
        val list = ArrayList<String>()
        list += COMMON
        list += BY_PROFILE[profile].orEmpty()
        if (loan.startsWith("Car (new)")) list += CAR_NEW
        if (loan.startsWith("Car (used)")) list += CAR_USED
        if (coBorrower) list += CO_BORROWER
        list += set(c, extraKey(profile))
        return list.filter { it !in hidden }.distinct()
    }

    private fun set(c: Context, k: String): List<String> = try {
        val a = JSONArray(sp(c).getString(k, "[]")); (0 until a.length()).map { a.getString(it) }
    } catch (_: Exception) { emptyList() }

    private fun putSet(c: Context, k: String, v: List<String>) = sp(c).edit().putString(k, JSONArray(v.distinct()).toString()).apply()

    fun addDoc(c: Context, profile: String, item: String) {
        putSet(c, extraKey(profile), set(c, extraKey(profile)) + item)
        putSet(c, hiddenKey(profile), set(c, hiddenKey(profile)) - item)
    }

    fun removeDoc(c: Context, profile: String, item: String) {
        putSet(c, extraKey(profile), set(c, extraKey(profile)) - item)
        putSet(c, hiddenKey(profile), set(c, hiddenKey(profile)) + item)
    }

    fun resetDocs(c: Context, profile: String) = sp(c).edit().remove(extraKey(profile)).remove(hiddenKey(profile)).apply()

    // ---------------- cases ----------------

    fun cases(c: Context): MutableList<JSONObject> = try {
        val a = JSONArray(sp(c).getString("cases", "[]")); (0 until a.length()).map { a.getJSONObject(it) }.toMutableList()
    } catch (_: Exception) { mutableListOf() }

    fun saveCases(c: Context, list: List<JSONObject>) = sp(c).edit().putString("cases", JSONArray(list).toString()).apply()

    fun upsert(c: Context, o: JSONObject) {
        val all = cases(c)
        val i = all.indexOfFirst { it.optLong("id") == o.optLong("id") }
        o.put("updated", System.currentTimeMillis())
        if (i >= 0) all[i] = o else all.add(0, o)
        saveCases(c, all)
    }

    fun newCase(name: String) = JSONObject().put("id", System.currentTimeMillis()).put("name", name)
        .put("status", STATUSES[0]).put("profile", PROFILES[0]).put("loan", LOANS[0]).put("history", JSONArray())

    fun setStatus(o: JSONObject, status: String, note: String) {
        o.put("status", status)
        o.optJSONArray("history")?.put(JSONObject().put("at", System.currentTimeMillis()).put("status", status).put("note", note))
            ?: o.put("history", JSONArray().put(JSONObject().put("at", System.currentTimeMillis()).put("status", status).put("note", note)))
        if (note.isNotBlank()) o.put("note", note)
    }

    fun describe(c: Context, o: JSONObject): String {
        val f = SimpleDateFormat("d MMM", Locale.US)
        val docs = docs(c, o.optString("profile"), o.optString("loan"), o.optBoolean("co"))
        val have = o.optJSONArray("have")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        val missing = docs.filter { it !in have }
        return "${o.optString("name")}: ${o.optString("status")}" +
            (o.optString("car").takeIf { it.isNotBlank() }?.let { ", $it" } ?: "") +
            (o.optString("amount").takeIf { it.isNotBlank() }?.let { ", Rs $it" } ?: "") +
            " (${o.optString("profile").substringBefore(" (")}, updated ${f.format(Date(o.optLong("updated", o.optLong("id"))))})" +
            (if (missing.isNotEmpty() && o.optString("status") in STATUSES.take(2)) ". Missing ${missing.size} docs: " + missing.take(4).joinToString("; ") else "") +
            (o.optString("note").takeIf { it.isNotBlank() }?.let { ". Note: $it" } ?: "")
    }

    private fun find(c: Context, name: String): JSONObject? {
        val k = name.trim().lowercase()
        if (k.isEmpty()) return null
        return cases(c).firstOrNull { it.optString("name").lowercase() == k } ?: cases(c).firstOrNull { it.optString("name").lowercase().contains(k) }
    }

    private fun matchStatus(s: String): String? {
        val t = s.lowercase()
        return STATUSES.firstOrNull { it.lowercase() == t } ?: when {
            t.contains("approv") || t.contains("manzoor") -> "Approved"
            t.contains("disburs") || t.contains("deliver") -> "Disbursed"
            t.contains("reject") || t.contains("decline") || t.contains("radd") -> "Rejected"
            t.contains("verif") -> "Verification"
            t.contains("submit") || t.contains("jama") -> "Submitted"
            t.contains("doc") || t.contains("pending") -> "Documents pending"
            t.contains("lead") || t.contains("new") -> "Lead"
            else -> null
        }
    }

    /** Voice tool: add / update / list / docs. */
    fun tool(c: Context, a: JSONObject): String {
        val name = a.optString("customer").trim()
        when (a.optString("action").lowercase()) {
            "list" -> {
                val all = cases(c).filter { a.optString("status").isBlank() || it.optString("status") == matchStatus(a.optString("status")) }
                return if (all.isEmpty()) "No cases in the Financing Manager." else all.take(25).joinToString("\n") { describe(c, it) }
            }
            "docs" -> {
                val profile = PROFILES.firstOrNull { it.lowercase().startsWith(a.optString("profile").lowercase().take(5)) }
                    ?: find(c, name)?.optString("profile") ?: PROFILES[0]
                val loan = LOANS.firstOrNull { it.lowercase().startsWith(a.optString("loan").lowercase().take(8)) } ?: LOANS[0]
                return "Documents for $profile, $loan:\n" + docs(c, profile, loan, false).joinToString("\n") { "- $it" }
            }
        }
        if (name.isEmpty()) return "Which customer?"
        val o = find(c, name) ?: newCase(name)
        a.optString("car").takeIf { it.isNotBlank() }?.let { o.put("car", it) }
        a.optString("amount").takeIf { it.isNotBlank() }?.let { o.put("amount", it) }
        a.optString("phone").takeIf { it.isNotBlank() }?.let { o.put("phone", it) }
        a.optString("profile").takeIf { it.isNotBlank() }?.let { p ->
            PROFILES.firstOrNull { it.lowercase().startsWith(p.lowercase().take(5)) }?.let { o.put("profile", it) }
        }
        val st = a.optString("status").takeIf { it.isNotBlank() }?.let { matchStatus(it) ?: return "Status must be one of: ${STATUSES.joinToString()}." }
        if (st != null || a.optString("note").isNotBlank()) setStatus(o, st ?: o.optString("status"), a.optString("note"))
        upsert(c, o)
        return "Saved. " + describe(c, o)
    }

    // ---------------- EMI ----------------

    class Emi(val loan: Double, val dp: Double, val emi: Double, val total: Double, val warnings: List<String>)

    fun calc(c: Context, loanType: String, price: Double, dpPct: Double, rate: Double, years: Int, bigEngine: Boolean): Emi {
        val warn = ArrayList<String>()
        var dp = dpPct
        var y = years
        if (loanType.startsWith("Car")) {
            val l = CarSchedule.limits(c)
            val minPct = l.minDp * 100
            if (dp < minPct) { warn += "Kam se kam down payment ${minPct.toInt()}% hai, ${minPct.toInt()}% laga di."; dp = minPct }
            if (price * (1 - dp / 100) > l.maxFinance) {
                val need = Math.ceil((price - l.maxFinance) / price * 100)
                warn += "Financing Rs ${String.format(Locale.US, "%,.0f", l.maxFinance)} se zyada nahi, down payment ${need.toInt()}% ki."
                dp = need
            }
            val maxY = if (bigEngine) minOf(l.maxYearsAbove, l.maxYears) else l.maxYears
            if (y > maxY) { warn += "${l.ccLimit}cc se bari gaari: zyada se zyada $maxY saal."; y = maxY }
        }
        val loan = price * (1 - dp / 100)
        val n = y * 12
        val r = rate / 12 / 100
        val emi = if (n <= 0) 0.0 else if (r == 0.0) loan / n else loan * r * (1 + r).pow(n) / ((1 + r).pow(n) - 1)
        return Emi(loan, dp, emi, emi * n, warn)
    }
}

class FinanceActivity : Activity() {
    private val bg = Color.rgb(10, 9, 11)
    private val surface = Color.rgb(14, 26, 42)
    private val line = Color.rgb(30, 60, 90)
    private val ink = Color.rgb(236, 236, 240)
    private val muted = Color.rgb(150, 162, 180)
    private val accent = Color.rgb(230, 40, 62)
    private val good = Color.rgb(70, 196, 128)
    private val warn = Color.rgb(240, 180, 80)

    private lateinit var body: LinearLayout
    private lateinit var tabs: LinearLayout
    private var tab = 0

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun rs(v: Double) = "Rs " + String.format(Locale.US, "%,.0f", v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(bg); setPadding(dp(16), dp(20), dp(16), 0) }
        root.addView(text("Financing Manager", 22f, ink, true))
        root.addView(text("EMI, documents aur cases ek jagah", 13f, muted).apply { setPadding(0, dp(2), 0, dp(12)) })
        tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(tabs)
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(14), 0, dp(40)) }
        root.addView(ScrollView(this).apply { addView(body); isFillViewport = true }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        tab = intent.getIntExtra("tab", 0)
        show()
    }

    private fun show() {
        tabs.removeAllViews()
        listOf("EMI", "Documents", "Cases").forEachIndexed { i, t ->
            tabs.addView(TextView(this).apply {
                text = t; textSize = 14.5f; gravity = Gravity.CENTER
                setTextColor(if (i == tab) bg else ink)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                background = box(if (i == tab) accent else surface, if (i == tab) null else line, 22)
                minHeight = dp(44)
                setOnClickListener { tab = i; show() }
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) leftMargin = dp(8) })
        }
        body.removeAllViews()
        when (tab) { 0 -> emiTab(); 1 -> docsTab(null); else -> casesTab() }
    }

    // ---------------- helpers ----------------

    private fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); setLineSpacing(0f, 1.1f)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun box(fill: Int, stroke: Int?, r: Int) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(r).toFloat(); if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(12)); background = box(surface, line, 16)
    }

    private fun lp(top: Int = 10) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }

    private fun input(hint: String, value: String = "", number: Boolean = false) = EditText(this).apply {
        this.hint = hint; setText(value); textSize = 15f; setTextColor(ink); setHintTextColor(Color.rgb(105, 120, 145))
        setSingleLine(); if (number) inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        background = box(Color.rgb(16, 14, 17), line, 12); setPadding(dp(12), dp(10), dp(12), dp(10)); minHeight = dp(48)
    }

    private fun spinner(items: List<String>, sel: String?, onPick: (String) -> Unit) = Spinner(this).apply {
        adapter = object : ArrayAdapter<String>(this@FinanceActivity, android.R.layout.simple_spinner_item, items) {
            override fun getView(p: Int, v: View?, g: android.view.ViewGroup) = (super.getView(p, v, g) as TextView).apply { setTextColor(ink); textSize = 15f }
        }.also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        items.indexOf(sel).takeIf { it >= 0 }?.let { setSelection(it) }
        background = box(Color.rgb(16, 14, 17), line, 12); minimumHeight = dp(48)
        onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, i: Int, id: Long) = onPick(items[i])
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
    }

    private fun button(t: String, primary: Boolean = true, onClick: () -> Unit) = TextView(this).apply {
        text = t; textSize = 15f; gravity = Gravity.CENTER; minHeight = dp(48)
        setTextColor(if (primary) bg else ink); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = box(if (primary) accent else surface, if (primary) null else line, 24)
        setPadding(dp(16), 0, dp(16), 0); setOnClickListener { onClick() }
    }

    private fun share(t: String) = startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), "Bhejein"))

    private fun watch(e: EditText, f: () -> Unit) = e.addTextChangedListener(object : TextWatcher {
        override fun afterTextChanged(s: Editable?) = f()
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
    })

    private fun num(s: String): Double? {
        val t = s.lowercase().replace(",", "").trim()
        return when {
            t.endsWith("lakh") || t.endsWith("lac") || t.endsWith("l") -> t.trimEnd('h', 'k', 'a', 'l', 'c', ' ').trim().toDoubleOrNull()?.times(100_000)
            t.endsWith("cr") || t.endsWith("crore") -> t.removeSuffix("crore").removeSuffix("cr").trim().toDoubleOrNull()?.times(10_000_000)
            else -> t.toDoubleOrNull()?.let { if (it in 1.0..999.0) it * 100_000 else it } // "35" = 35 lakh
        }
    }

    // ---------------- EMI tab ----------------

    private fun emiTab() {
        var loanType = Finance.LOANS[0]
        var big = true
        val c = card()
        c.addView(text("Loan ki qism", 12.5f, muted))
        val price = input("Qeemat / raqam (maslan 35 lakh)", "", false)
        val rate = input("Markup % saalana", "20", true)
        val dpBar = SeekBar(this).apply { max = 90; progress = 30 }
        val dpLabel = text("", 13.5f, ink)
        val yBar = SeekBar(this).apply { max = 9; progress = 2 }
        val yLabel = text("", 13.5f, ink)
        val engine = CheckBox(this).apply { text = "1000cc se bari gaari"; isChecked = true; setTextColor(ink) }
        val out = card()
        fun redraw() {
            val p = num(price.text.toString()) ?: 0.0
            val yrs = yBar.progress + 1
            dpLabel.text = "Down payment: ${dpBar.progress}%"
            yLabel.text = "Muddat: $yrs saal"
            out.removeAllViews()
            if (p <= 0) { out.addView(text("Qeemat likhein, hisaab foran yahan aayega.", 14f, muted)); return }
            val e = Finance.calc(this, loanType, p, dpBar.progress.toDouble(), rate.text.toString().toDoubleOrNull() ?: 0.0, yrs, big)
            out.addView(text("Mahana qist", 13f, muted))
            out.addView(text(rs(e.emi), 30f, good, true))
            out.addView(text("Financing ${rs(e.loan)}  ·  Down payment ${rs(p - e.loan)} (${e.dp.toInt()}%)\n" +
                "Kul markup ${rs(e.total - e.loan)}  ·  Kul wapsi ${rs(e.total)}", 13.5f, ink).apply { setPadding(0, dp(6), 0, 0) })
            e.warnings.forEach { out.addView(text("⚠ $it", 13f, warn).apply { setPadding(0, dp(6), 0, 0) }) }
            out.addView(text("Andaza hai: insurance, registration aur processing fee shamil nahi.", 11.5f, muted).apply { setPadding(0, dp(8), 0, 0) })
            out.addView(button("WhatsApp / share", false) {
                share("${loanType}: qeemat ${rs(p)}\nDown payment ${rs(p - e.loan)} (${e.dp.toInt()}%)\nFinancing ${rs(e.loan)}\n" +
                    "Muddat ${(e.total / e.emi / 12).toInt()} saal @ ${rate.text}%\nMahana qist ${rs(e.emi)}\n(Andaza, fees alag)")
            }, lp(12))
        }
        c.addView(spinner(Finance.LOANS, loanType) { loanType = it; engine.visibility = if (it.startsWith("Car")) View.VISIBLE else View.GONE; redraw() }, lp(4))
        c.addView(price, lp()); c.addView(rate, lp())
        c.addView(dpLabel, lp(14)); c.addView(dpBar)
        c.addView(yLabel, lp(10)); c.addView(yBar)
        c.addView(engine, lp(6))
        val l = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) = redraw()
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        }
        dpBar.setOnSeekBarChangeListener(l); yBar.setOnSeekBarChangeListener(l)
        engine.setOnCheckedChangeListener { _, b -> big = b; redraw() }
        watch(price) { redraw() }; watch(rate) { redraw() }
        body.addView(c)
        body.addView(out, lp(12))
        redraw()
    }

    // ---------------- Documents tab ----------------

    private fun docsTab(case: JSONObject?) {
        body.removeAllViews()
        var profile = case?.optString("profile")?.ifBlank { null } ?: Finance.PROFILES[0]
        var loan = case?.optString("loan")?.ifBlank { null } ?: Finance.LOANS[0]
        var co = case?.optBoolean("co") ?: false
        val have = case?.optJSONArray("have")?.let { a -> (0 until a.length()).map { a.getString(it) } }?.toMutableSet() ?: mutableSetOf()
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = card()
        if (case != null) head.addView(text(case.optString("name"), 17f, ink, true))
        head.addView(text("Customer kya karta hai", 12.5f, muted), lp(4))
        fun redraw() {
            list.removeAllViews()
            val docs = Finance.docs(this, profile, loan, co)
            list.addView(text("${docs.count { it in have }} / ${docs.size} mil gaye  ·  lamba dabayein to hata dein", 12.5f, muted))
            docs.forEach { d ->
                list.addView(CheckBox(this).apply {
                    text = d; textSize = 14.5f; setTextColor(ink); isChecked = d in have; minHeight = dp(44)
                    setOnCheckedChangeListener { _, b ->
                        if (b) have += d else have -= d
                        case?.let { it.put("have", JSONArray(have.toList())); Finance.upsert(this@FinanceActivity, it) }
                    }
                    setOnLongClickListener {
                        AlertDialog.Builder(this@FinanceActivity).setMessage("\"$d\" is list se hata dein?")
                            .setPositiveButton("Hatao") { _, _ -> Finance.removeDoc(this@FinanceActivity, profile, d); redraw() }
                            .setNegativeButton("Nahi", null).show(); true
                    }
                }, lp(2))
            }
            val add = input("+ apna document jorein")
            list.addView(add, lp(10))
            list.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(button("Jorein", false) { add.text.toString().trim().takeIf { it.isNotBlank() }?.let { Finance.addDoc(this@FinanceActivity, profile, it); redraw() } }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(button("Customer ko bhejein") {
                    val missing = docs.filter { it !in have }
                    share("Assalam o Alaikum${case?.let { " " + it.optString("name") } ?: ""},\nCar finance ke liye ye documents chahiye:\n" +
                        missing.joinToString("\n") { "• $it" } + "\n\nShukriya,\nSohail Shah, Faysal Bank")
                }, LinearLayout.LayoutParams(0, -2, 1.4f).apply { leftMargin = dp(8) })
            }, lp(8))
            list.addView(text("Shuru wali list wapas laayein", 12.5f, accent).apply {
                setPadding(0, dp(14), 0, 0); setOnClickListener { Finance.resetDocs(this@FinanceActivity, profile); redraw() }
            })
        }
        fun save() { case?.let { it.put("profile", profile).put("loan", loan).put("co", co); Finance.upsert(this, it) } }
        head.addView(spinner(Finance.PROFILES, profile) { profile = it; save(); redraw() }, lp(4))
        head.addView(text("Loan", 12.5f, muted), lp(10))
        head.addView(spinner(Finance.LOANS, loan) { loan = it; save(); redraw() }, lp(4))
        head.addView(CheckBox(this).apply {
            text = "Co-borrower bhi hai"; setTextColor(ink); isChecked = co
            setOnCheckedChangeListener { _, b -> co = b; save(); redraw() }
        }, lp(6))
        body.addView(head)
        body.addView(list, lp(12))
        if (case != null) body.addView(button("Wapas cases par", false) { show() }, lp(16))
        redraw()
    }

    // ---------------- Cases tab ----------------

    private fun statusColor(s: String) = when (s) {
        "Approved", "Disbursed" -> good
        "Rejected" -> Color.rgb(235, 100, 100)
        "Lead" -> muted
        else -> warn
    }

    private fun casesTab() {
        body.addView(button("+ Naya case") { editCase(null) })
        val all = Finance.cases(this)
        val f = SimpleDateFormat("d MMM", Locale.US)
        val counts = Finance.STATUSES.map { s -> s to all.count { it.optString("status") == s } }.filter { it.second > 0 }
        if (counts.isNotEmpty()) body.addView(text(counts.joinToString("  ·  ") { "${it.first} ${it.second}" }, 12.5f, muted), lp(12))
        if (all.isEmpty()) body.addView(text("Abhi koi case nahi. \"+ Naya case\" dabayein, ya Ultron se kahein: \"Ahmed ka case add karo, Civic, salaried\".", 14f, muted), lp(14))
        all.forEach { o ->
            val c = card()
            c.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(text(o.optString("name"), 16f, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
                addView(text(o.optString("status"), 12.5f, statusColor(o.optString("status")), true).apply {
                    setPadding(dp(10), dp(4), dp(10), dp(4)); background = box(Color.rgb(16, 14, 17), statusColor(o.optString("status")), 12)
                })
            })
            val sub = listOf(o.optString("car"), o.optString("amount").takeIf { it.isNotBlank() }?.let { "Rs $it" }, o.optString("profile").substringBefore(" ("),
                "updated " + f.format(Date(o.optLong("updated", o.optLong("id"))))).filter { !it.isNullOrBlank() }.joinToString("  ·  ")
            c.addView(text(sub, 12.5f, muted).apply { setPadding(0, dp(4), 0, 0) })
            o.optString("note").takeIf { it.isNotBlank() }?.let { c.addView(text(it, 13f, ink).apply { setPadding(0, dp(4), 0, 0) }) }
            c.setOnClickListener { caseMenu(o) }
            body.addView(c, lp(10))
        }
    }

    private fun caseMenu(o: JSONObject) {
        AlertDialog.Builder(this).setTitle(o.optString("name"))
            .setItems(arrayOf("Status badlein", "Documents checklist", "Tafseel edit karein", "Case delete karein")) { _, w ->
                when (w) {
                    0 -> statusDialog(o)
                    1 -> docsTab(o)
                    2 -> editCase(o)
                    else -> AlertDialog.Builder(this).setMessage("${o.optString("name")} ka case delete karein?")
                        .setPositiveButton("Delete") { _, _ -> Finance.saveCases(this, Finance.cases(this).filter { it.optLong("id") != o.optLong("id") }); show() }
                        .setNegativeButton("Nahi", null).show()
                }
            }.show()
    }

    private fun statusDialog(o: JSONObject) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        var pick = o.optString("status")
        col.addView(spinner(Finance.STATUSES, pick) { pick = it })
        val note = input("Note (maslan: verification Monday ko)", "")
        col.addView(note, lp(10))
        val hist = o.optJSONArray("history")
        if (hist != null && hist.length() > 0) {
            val f = SimpleDateFormat("d MMM, h:mm a", Locale.US)
            col.addView(text((hist.length() - 1 downTo maxOf(0, hist.length() - 6)).joinToString("\n") { i ->
                val h = hist.getJSONObject(i); "${f.format(Date(h.optLong("at")))}: ${h.optString("status")}" + h.optString("note").let { if (it.isBlank()) "" else " ($it)" }
            }, 12f, Color.DKGRAY), lp(10))
        }
        AlertDialog.Builder(this).setTitle("Status: ${o.optString("name")}").setView(col)
            .setPositiveButton("Save") { _, _ -> Finance.setStatus(o, pick, note.text.toString().trim()); Finance.upsert(this, o); show() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun editCase(o: JSONObject?) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val name = input("Customer ka naam", o?.optString("name") ?: "").apply { setTextColor(Color.BLACK) }
        val phone = input("Phone", o?.optString("phone") ?: "").apply { setTextColor(Color.BLACK); inputType = InputType.TYPE_CLASS_PHONE }
        val car = input("Gaari (maslan Civic Oriel 2025)", o?.optString("car") ?: "").apply { setTextColor(Color.BLACK) }
        val amount = input("Financing raqam", o?.optString("amount") ?: "").apply { setTextColor(Color.BLACK) }
        listOf(name, phone, car, amount).forEach { it.background = null; col.addView(it, lp(4)) }
        var profile = o?.optString("profile")?.ifBlank { null } ?: Finance.PROFILES[0]
        col.addView(Spinner(this).apply {
            adapter = ArrayAdapter(this@FinanceActivity, android.R.layout.simple_spinner_dropdown_item, Finance.PROFILES)
            setSelection(maxOf(0, Finance.PROFILES.indexOf(profile)))
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, i: Int, id: Long) { profile = Finance.PROFILES[i] }
                override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
            }
        }, lp(8))
        AlertDialog.Builder(this).setTitle(if (o == null) "Naya case" else "Case edit").setView(col)
            .setPositiveButton("Save") { _, _ ->
                val n = name.text.toString().trim()
                if (n.isEmpty()) return@setPositiveButton
                val c = o ?: Finance.newCase(n).also { Finance.setStatus(it, Finance.STATUSES[0], "") }
                c.put("name", n).put("phone", phone.text.toString().trim()).put("car", car.text.toString().trim())
                    .put("amount", amount.text.toString().trim()).put("profile", profile)
                Finance.upsert(this, c); show()
            }.setNegativeButton("Cancel", null).show()
    }
}
