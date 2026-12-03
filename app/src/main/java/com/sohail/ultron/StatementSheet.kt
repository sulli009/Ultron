package com.sohail.ultron

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The user's "6-month average balance" Excel sheet (sheet "Input"): header block, month columns with the
 * end-of-day balance of every transaction date, per-month averages and the 6-month average.
 * Written as a real .xlsx file without any library.
 */
object StatementSheet {

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun col(i: Int) = ('A' + i).toString() // 0 -> A

    fun run(ctx: Context, a: JSONObject): String {
        val months = a.optJSONArray("months")
            ?: try { org.json.JSONArray(a.optString("months")) } catch (_: Exception) { null }
            ?: return "Give months as JSON: [{\"month\":\"MAY\",\"balances\":[...]}, ...]."
        if (months.length() == 0) return "No months given."
        val names = ArrayList<String>()
        val cols = ArrayList<List<Double>>()
        for (i in 0 until minOf(months.length(), 6)) {
            val o = months.optJSONObject(i) ?: continue
            names.add(o.optString("month").uppercase(Locale.ROOT).take(9))
            val b = o.optJSONArray("balances")
            cols.add(if (b == null) emptyList() else (0 until b.length()).map { Math.round(b.optDouble(it, 0.0) * 100) / 100.0 })
        }
        val customer = a.optString("customer")
        val bank = a.optString("bank")
        val account = a.optString("account")
        val ref = a.optString("reference")
        val period = a.optString("period")

        val rows = StringBuilder()
        fun strCell(ref: String, v: String, style: Int) =
            "<c r=\"$ref\" t=\"inlineStr\" s=\"$style\"><is><t xml:space=\"preserve\">${esc(v)}</t></is></c>"
        fun numCell(ref: String, v: Double, style: Int) = "<c r=\"$ref\" s=\"$style\"><v>$v</v></c>"
        fun fCell(ref: String, f: String, v: Double, style: Int) = "<c r=\"$ref\" s=\"$style\"><f>${esc(f)}</f><v>$v</v></c>"

        val header = listOf(
            "Application Reference Number" to ref, "Customer Name" to customer, "Bank" to bank, "Account Number" to account
        )
        header.forEachIndexed { i, (label, value) ->
            val r = i + 1
            rows.append("<row r=\"$r\">").append(strCell("A$r", label, 1)).append(strCell("B$r", "", 1)).append(strCell("C$r", "", 1))
            if (value.isNotBlank()) rows.append(strCell("D$r", value, 5))
            rows.append("</row>")
        }
        // month headers, row 7
        rows.append("<row r=\"7\">")
        names.forEachIndexed { i, n -> rows.append(strCell("${col(i + 1)}7", n, 2)) }
        rows.append("</row>")
        val maxLen = cols.maxOfOrNull { it.size } ?: 0
        for (k in 0 until maxLen) {
            val r = 8 + k
            rows.append("<row r=\"$r\">")
            cols.forEachIndexed { i, c -> if (k < c.size) rows.append(numCell("${col(i + 1)}$r", c[k], 3)) }
            rows.append("</row>")
        }
        val last = 7 + maxLen
        val avgRow = last + 2
        val avgs = cols.map { if (it.isEmpty()) 0.0 else it.average() }
        rows.append("<row r=\"$avgRow\">").append(strCell("A$avgRow", "Avg", 4))
        cols.forEachIndexed { i, _ ->
            val L = col(i + 1)
            rows.append(fCell("$L$avgRow", "AVERAGE(${L}8:$L$last)", Math.round(avgs[i] * 100) / 100.0, 4))
        }
        rows.append("</row>")
        val totRow = avgRow + 1
        val six = if (avgs.isEmpty()) 0.0 else avgs.average()
        rows.append("<row r=\"$totRow\">")
            .append(strCell("B$totRow", "${names.size}-Month Average Balance", 4))
            .append(fCell("D$totRow", "AVERAGE(B$avgRow:${col(names.size)}$avgRow)", Math.round(six * 100) / 100.0, 4))
            .append("</row>")
        val noteRow = totRow + 2
        rows.append("<row r=\"$noteRow\">").append(
            strCell(
                "B$noteRow",
                "Har column me us mahine ki har transaction date ka aakhri (end-of-day) balance, date ke hisaab se upar se neeche." +
                    (if (bank.isNotBlank() || period.isNotBlank()) " Source: $bank statement $period." else ""), 0
            )
        ).append("</row>")

        val sheet = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><cols><col min="1" max="1" width="4" customWidth="1"/><col min="2" max="7" width="16" customWidth="1"/></cols><sheetData>$rows</sheetData><mergeCells count="4"><mergeCell ref="A1:C1"/><mergeCell ref="A2:C2"/><mergeCell ref="A3:C3"/><mergeCell ref="A4:C4"/></mergeCells></worksheet>"""
        val styles = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><numFmts count="1"><numFmt numFmtId="164" formatCode="#,##0.00"/></numFmts><fonts count="3"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><color rgb="FFFFFFFF"/><name val="Calibri"/></font></fonts><fills count="4"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FFBFBFBF"/><bgColor indexed="64"/></patternFill></fill><fill><patternFill patternType="solid"><fgColor rgb="FF1F2A55"/><bgColor indexed="64"/></patternFill></fill></fills><borders count="1"><border/></borders><cellStyleXfs count="1"><xf/></cellStyleXfs><cellXfs count="6"><xf/><xf fontId="1" fillId="2" applyFont="1" applyFill="1"/><xf fontId="2" fillId="3" applyFont="1" applyFill="1" applyAlignment="1"><alignment horizontal="center"/></xf><xf numFmtId="164" applyNumberFormat="1"/><xf numFmtId="164" fontId="1" applyNumberFormat="1" applyFont="1"/><xf numFmtId="49" applyNumberFormat="1"/></cellXfs></styleSheet>"""
        val files = linkedMapOf(
            "[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>""",
            "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""",
            "xl/workbook.xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Input" sheetId="1" r:id="rId1"/></sheets><calcPr fullCalcOnLoad="1"/></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>""",
            "xl/worksheets/sheet1.xml" to sheet,
            "xl/styles.xml" to styles
        )
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, body) in files) {
                z.putNextEntry(ZipEntry(name))
                z.write(body.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
        }
        val fileName = "Average Calculation - ${customer.ifBlank { "Customer" }}.xlsx".replace(Regex("[\\\\/:*?\"<>|]"), "")
        val mime = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        val bytes = out.toByteArray()
        val monthly = names.indices.joinToString(", ") { "${names[it]} ${String.format(Locale.US, "%,.0f", avgs[it])}" }
        val summary = "Monthly averages: $monthly. ${names.size}-month average balance: Rs ${String.format(Locale.US, "%,.2f", six)}."

        // Send straight to someone on WhatsApp (used by the auto flow when a statement arrives there).
        val sendTo = a.optString("send_to").trim()
        if (sendTo.isNotEmpty()) {
            val uri = saveToDownloads(ctx, fileName, mime, bytes) ?: return "Could not save the sheet."
            return summary + " " + sendWhatsApp(ctx, uri, sendTo, fileName)
        }
        val saved = FileTools.saveBytesPublic(ctx, fileName, mime, bytes, a.optString("open", "true"))
        return "$saved $summary"
    }

    private fun saveToDownloads(ctx: Context, name: String, mime: String, bytes: ByteArray): Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/Jarvis")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            uri
        } catch (_: Exception) {
            null
        }
    }

    private fun sendWhatsApp(ctx: Context, uri: Uri, who: String, caption: String): String {
        val phone = CarSchedule.phoneFor(ctx, who) ?: return "but I could not find a number for $who."
        val pkg = WhatsAppSend.pkg(ctx) ?: return "but WhatsApp is not installed."
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            setPackage(pkg)
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, caption)
            putExtra("jid", "$phone@s.whatsapp.net")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (!Unlocker.ensureUnlocked(ctx, "sending a statement sheet to $who")) return "but the phone is locked (${Unlocker.lastReport})."
        try { ctx.startActivity(i) } catch (e: Exception) { Unlocker.relockIfWeUnlocked(); return "but WhatsApp could not be opened." }
        val svc = JarvisAccessibilityService.instance ?: return "WhatsApp is open with the sheet; press Send (screen control is off)."
        try {
            for (t in 0 until 16) {
                Thread.sleep(500)
                if (svc.clickWhatsAppSend()) { Thread.sleep(1200); return "Sent to $who on WhatsApp." }
            }
            return "WhatsApp is open with the sheet but I could not press Send."
        } finally {
            Unlocker.relockIfWeUnlocked()
        }
    }
}
