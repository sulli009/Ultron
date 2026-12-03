package com.sohail.ultron

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * "Missed schedules": Ultron keeps every WhatsApp text (and voice-note text) for 7 days and remembers every
 * schedule it sent. The button finds people who asked for a schedule and never got one, shows them in a
 * list (car, value, down payment, years filled in, all editable), and sends only the ones the user ticks.
 * Messages that arrived while Ultron was off are not known.
 */
object MissedSchedules {
    private const val DAYS = 7
    private fun sp(c: Context) = c.getSharedPreferences("jarvis_inbox", Context.MODE_PRIVATE)

    private fun load(c: Context, key: String): JSONArray = try { JSONArray(sp(c).getString(key, "[]")) } catch (_: Exception) { JSONArray() }

    private fun keepRecent(a: JSONArray, max: Int): JSONArray {
        val cut = System.currentTimeMillis() - DAYS * 86_400_000L
        val out = JSONArray()
        val items = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optLong("t") > cut }.takeLast(max)
        items.forEach { out.put(it) }
        return out
    }

    /** Every incoming WhatsApp text (or voice-note text). */
    @Synchronized
    fun incoming(c: Context, from: String, text: String) {
        if (from.isBlank() || text.isBlank()) return
        val a = load(c, "in")
        a.put(JSONObject().put("t", System.currentTimeMillis()).put("from", from.trim()).put("text", text.take(500)))
        sp(c).edit().putString("in", keepRecent(a, 1500).toString()).apply()
    }

    /** A schedule was sent to this person (by the auto reply, by voice, or from this list). */
    @Synchronized
    fun sent(c: Context, to: String) {
        if (to.isBlank()) return
        val a = load(c, "sent")
        a.put(JSONObject().put("t", System.currentTimeMillis()).put("to", to.trim()))
        sp(c).edit().putString("sent", keepRecent(a, 1000).toString()).apply()
    }

    class Missed(val from: String, val time: Long, val text: String, val ask: JSONObject)

    fun scan(c: Context): List<Missed> {
        val sent = load(c, "sent").let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
        val inbox = load(c, "in").let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
        val latest = LinkedHashMap<String, Missed>()
        for (m in inbox) {
            val ask = ScheduleReader.read(c, m.optString("text")) ?: continue
            val from = m.optString("from")
            val t = m.optLong("t")
            val answered = sent.any { it.optString("to").equals(from, true) && it.optLong("t") >= t }
            if (answered) { latest.remove(from.lowercase()); continue }
            latest[from.lowercase()] = Missed(from, t, m.optString("text"), ask) // keep the newest ask per person
        }
        return latest.values.sortedByDescending { it.time }
    }
}

/** The app's own reading of a clear schedule ask (car + EMI/schedule/saal/%). Null if it isn't clearly one. */
object ScheduleReader {
    fun read(c: Context, text: String): JSONObject? {
        val t = text.lowercase()
        val families = CarSchedule.cars(c).map { it.name.substringBefore(" ") }.filter { it.length >= 3 }.distinct()
        val fam = families.firstOrNull { Regex("(^|[^a-z])" + Regex.escape(it.lowercase()) + "([^a-z]|$)").containsMatchIn(t) } ?: return null
        if (!Regex("(emi|schedule|shedule|qist|kist|installment|instalment|plan|quotation|saal|year|%|down)").containsMatchIn(t)) return null
        val o = JSONObject().put("request", true).put("family", fam)
        val yr = Regex("\\b(19[89]\\d|20[0-3]\\d)\\b").find(t)?.value
            ?: Regex("\\b(\\d{2})\\s*(model|modal)").find(t)?.groupValues?.get(1)?.let { "20$it" }
        if (yr != null) o.put("other_car", "$fam $yr")
        // exact variant for a new car, e.g. "alto vxr ags"
        if (yr == null) {
            // every list car named, longest names first (so "Alto VXL AGS" isn't also counted as "Alto VXL")
            var rest = t
            val named = ArrayList<String>()
            for (car in CarSchedule.cars(c).sortedByDescending { it.name.length }) {
                val nm = car.name.lowercase()
                if (rest.contains(nm)) { named.add(car.name); rest = rest.replace(nm, " ") }
            }
            if (named.size == 1) o.put("model", named[0])
            if (named.size > 1) o.put("models", JSONArray(named))
        }
        Regex("(\\d+(?:\\.\\d+)?)\\s*(lac|lacs|lakh|lakhs|lk)").findAll(t).forEach { m ->
            val near = t.substring(maxOf(0, m.range.first - 15), minOf(t.length, m.range.last + 15))
            if (Regex("(down|advance|dp)").containsMatchIn(near)) o.put("down_payment_amount", m.value)
            else if (!o.has("value")) o.put("value", m.value)
        }
        Regex("(\\d{1,2})\\s*%").find(t)?.let { o.put("down_payment", it.groupValues[1].toInt()) }
        // "3 saal 5 saal", and also "2 pr 3 saal" / "2 aur 3 saal" / "2,3 saal"
        val ys = (Regex("(\\d)\\s*(saal|sal|year|years|yrs|yr)").findAll(t).map { it.groupValues[1].toInt() } +
            Regex("(\\d)\\s*(pr|par|aur|or|,|/|&)\\s*(\\d)\\s*(saal|sal|year|years|yrs|yr)").findAll(t)
                .flatMap { sequenceOf(it.groupValues[1].toInt(), it.groupValues[3].toInt()) })
            .filter { it in 1..7 }.distinct().sorted().toList()
        if (ys.size == 1) o.put("years", ys[0])
        if (ys.size > 1) { o.put("years", ys[0]); o.put("years_list", JSONArray(ys)) }
        return o
    }
}

class MissedSchedulesActivity : Activity() {
    private lateinit var col: LinearLayout
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val rows = ArrayList<Triple<CheckBox, MissedSchedules.Missed, List<EditText>>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(22), dp(16), dp(30)) }
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.rgb(10, 9, 11)); addView(col) })
        build()
    }

    private fun label(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun field(hint: String, value: String) = EditText(this).apply {
        this.hint = hint; setText(value); textSize = 14f; setTextColor(Color.WHITE)
        setHintTextColor(Color.rgb(110, 125, 150)); setSingleLine()
    }

    private fun build() {
        col.removeAllViews()
        rows.clear()
        col.addView(label("📋  Missed schedules", 20f, Color.WHITE, true))
        col.addView(label("Pichle 7 din mein jinhon ne schedule maanga aur nahi gaya. Jo bhejna ho us par ✓ lagayein, " +
            "zaroorat ho to car / value / down payment / saal theek karein, phir \"Bhejo\".", 13f, Color.rgb(150, 165, 190)).apply {
            setPadding(0, dp(4), 0, dp(10))
        })
        val list = MissedSchedules.scan(this)
        if (list.isEmpty()) {
            col.addView(label("Koi missed darkhwast nahi mili. ✅\n(Jis waqt Ultron band tha, us waqt ke messages yahan nahi hote.)", 14f, Color.rgb(170, 185, 205)))
            return
        }
        val fmt = SimpleDateFormat("d MMM, h:mm a", Locale.US)
        for (m in list) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat(); setColor(Color.rgb(20, 18, 21)); setStroke(dp(1), Color.rgb(64, 38, 44))
                }
            }
            val cb = CheckBox(this).apply {
                text = "${m.from}  ·  ${fmt.format(Date(m.time))}"; setTextColor(Color.WHITE); textSize = 15f; isChecked = true
            }
            box.addView(cb)
            box.addView(label("\"${m.text.take(200)}\"", 13f, Color.rgb(170, 185, 205)).apply { setPadding(dp(8), 0, 0, dp(6)) })
            val a = m.ask
            val car = a.optString("model").ifBlank { a.optString("other_car").ifBlank { a.optString("family") } }
            val dpV = a.optString("down_payment").takeIf { it.isNotBlank() }?.let { "$it%" } ?: a.optString("down_payment_amount").ifBlank { "30%" }
            val yrs = a.optJSONArray("years_list")?.let { l -> (0 until l.length()).joinToString(",") { l.optInt(it).toString() } }
                ?: a.optString("years").ifBlank { "5" }
            val fCar = field("Car (jaise Alto VXR ya Alto 2020)", car)
            val fVal = field("Value (purani gaari ke liye, jaise 22 lac)", a.optString("value"))
            val fDp = field("Down payment (35% ya 10 lac)", dpV)
            val fYrs = field("Saal (3 ya 3,5)", yrs)
            listOf(fCar, fVal, fDp, fYrs).forEach { box.addView(it) }
            rows.add(Triple(cb, m, listOf(fCar, fVal, fDp, fYrs)))
            col.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            })
        }
        val status = label("", 14f, Color.rgb(120, 230, 160)).apply { setPadding(0, dp(10), 0, 0) }
        col.addView(Button(this).apply {
            text = "Bhejo (✓ wale)"
            setOnClickListener {
                isEnabled = false
                val todo = rows.filter { it.first.isChecked }
                status.text = "Bhej raha hoon… (${todo.size})"
                Thread {
                    var ok = 0
                    for ((_, m, f) in todo) {
                        val args = JSONObject().put("model", f[0].text.toString().trim()).put("send_to", m.from)
                            .put("down_payment", f[2].text.toString().trim()).put("years", f[3].text.toString().trim())
                        f[1].text.toString().trim().takeIf { it.isNotEmpty() }?.let { args.put("value", it) }
                        val r = try { CarSchedule.run(applicationContext, args) } catch (e: Exception) { "Error: ${e.message}" }
                        if (!r.startsWith("RULE") && !r.startsWith("Error") && !r.startsWith("Could")) ok++
                        ChatLog.add(applicationContext, "jarvis", "📋 Missed schedule -> ${m.from}: $r")
                        runOnUiThread { status.text = "Bheje: $ok / ${todo.size}" }
                    }
                    runOnUiThread {
                        android.widget.Toast.makeText(this@MissedSchedulesActivity, "Ho gaya: $ok / ${todo.size} bheje", android.widget.Toast.LENGTH_LONG).show()
                        build()
                    }
                }.start()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(14) })
        col.addView(status)
    }
}
