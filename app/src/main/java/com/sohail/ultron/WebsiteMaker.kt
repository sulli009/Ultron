package com.sohail.ultron

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.io.File

/**
 * "Ultron, Shah Motors ke liye website banao": writes a complete one-page website (HTML + CSS, mobile
 * friendly, AI pictures from Pollinations), shows it in a preview screen, saves it in Downloads/Ultron
 * (so "ye Ali ko bhej do" can send it) and remembers it, so "rang neela kar do" changes the same site.
 */
object WebsiteMaker {
    private fun dir(c: Context) = File(c.filesDir, "websites").apply { mkdirs() }
    private fun lastFile(c: Context) = File(dir(c), "last.html")
    private fun lastName(c: Context) = c.getSharedPreferences("jarvis_web", Context.MODE_PRIVATE).getString("name", "website") ?: "website"

    private const val SYSTEM =
        "You are an award-winning web design director. Output ONLY one complete HTML file (<!DOCTYPE html> ... </html>), " +
            "nothing before or after it, no markdown fences. Everything in one file: <style> in the head, small <script> only if needed. " +
            "The site must look DESIGNED for this one business, not AI-generated. Before writing, silently pick a tone that fits " +
            "(editorial, luxury, playful, utilitarian, bold...), one real Google Fonts pairing (a characterful display face + a " +
            "readable body face; never Arial/Impact/Inter-only), and a palette of 1 dark, 1 light and ONE accent colour taken " +
            "from the business (car showroom != bakery). " +
            "HARD RULES: every colour and font is a CSS variable in :root and used through var(); never 'transition: all', only " +
            "animate transform/opacity; html, body {overflow-x: clip}; every link/button has a visible :focus-visible style; " +
            "all animation has a @media (prefers-reduced-motion: reduce) fallback and content is visible without JavaScript; " +
            "NO purple-to-blue gradients, NO gradient text, NO cards inside cards, NO emoji used as icons (use simple inline SVG), " +
            "NO small uppercase 'eyebrow' labels above headings, NO 01/02/03 section numbers, NO glass blur for decoration, " +
            "NO grid of identical icon+heading+text cards as the whole page; NEVER invent testimonials, ratings, client logos, " +
            "awards or numbers like '500+ happy customers' unless the user gave them. " +
            "LAYOUT: hero first with a headline of at most 7 words, one sentence under 12 words and one or two buttons " +
            "(primary = call or WhatsApp), all visible on a phone without scrolling; 5 to 8 sections the business really needs " +
            "(a menu for food, cars with prices for a showroom, services with rates, gallery, location, contact) and about " +
            "450 visible words in total; body text 16-18px with line length about 65 characters; text contrast at least 4.5:1; " +
            "buttons and links at least 48px tall; more space above a heading than below; container max-width centred. " +
            "Mobile first, perfect at 375px wide and fine on desktop. A sticky WhatsApp/call button on phones. " +
            "One tasteful motion moment (e.g. hero fade-up), nothing scattered. " +
            "For pictures use AI images: <img src=\"https://image.pollinations.ai/prompt/<url-encoded English description>" +
            "?width=1200&height=800&nologo=true\" loading=\"lazy\" alt=\"...\"> with descriptions that match the business; use " +
            "them in the hero and gallery. Real-looking text in the business's own words, no lorem ipsum. Keep it under about 500 lines. " +
            "Before you output, check every hard rule above once more and fix anything that breaks it."

    fun tool(c: Context, a: JSONObject): String {
        val change = a.optString("change").trim()
        val desc = a.optString("description").trim()
        val old = lastFile(c).takeIf { it.exists() && change.isNotEmpty() }?.readText()
        if (old == null && desc.isEmpty() && change.isEmpty()) return "Tell me what website to make (business, name, style)."
        val brain = ClaudeClient(Prefs.claudeKey(c), false, Prefs.model(c))
        val steps = listOf(if (old != null) "Understand the change" else "Understand the business", "Write the website", "Save and show it")
        TaskPanel.start(c, if (old != null) "Updating website" else "Building website", steps)
        TaskPanel.done(0)
        val prompt = if (old != null) {
            "Here is the current website:\n\n$old\n\nChange it like this: $change" +
                (if (desc.isNotEmpty()) "\nAlso: $desc" else "") + "\nReturn the whole updated HTML file."
        } else {
            "Make a website for: $desc"
        }
        val html0 = try {
            brain.complete(SYSTEM, prompt)
        } catch (e: Exception) {
            TaskPanel.fail(1, "AI did not answer")
            return "Could not write the website: ${if (BuildConfig.FREE) FreeBrain.friendly(e.message ?: "") else e.message}"
        }
        val html = clean(html0)
        if (!html.contains("<html", true) || html.length < 400) {
            TaskPanel.fail(1, "No website came back")
            return "The AI did not return a website, try again."
        }
        TaskPanel.done(1)
        val name = (a.optString("name").ifBlank { if (old != null) lastName(c) else desc.take(30) })
            .replace(Regex("[^A-Za-z0-9 _-]"), "").trim().replace(' ', '-').ifBlank { "website" }.lowercase()
        lastFile(c).writeText(html)
        c.getSharedPreferences("jarvis_web", Context.MODE_PRIVATE).edit().putString("name", name).apply()
        val saved = FileTools.saveBytesPublic(c, "$name.html", "text/html", html.toByteArray(), "")
        try {
            c.startActivity(Intent(c, WebsitePreviewActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
        TaskPanel.done(2)
        TaskPanel.finish()
        return "Website ready and open on the screen. $saved The user can say what to change (it updates this " +
            "same site) or ask to send it on WhatsApp (whatsapp_send_file)."
    }

    /** Removes ``` fences / chatter around the HTML. */
    private fun clean(s: String): String {
        var t = s.trim()
        val start = t.indexOf("<!DOCTYPE", ignoreCase = true).takeIf { it >= 0 } ?: t.indexOf("<html", ignoreCase = true)
        if (start > 0) t = t.substring(start)
        val end = t.lastIndexOf("</html>", ignoreCase = true)
        if (end > 0) t = t.substring(0, end + 7)
        return t
    }

    fun lastHtml(c: Context): String? = lastFile(c).takeIf { it.exists() }?.readText()
}

/** Full-screen preview of the last website, with Share and Open-in-browser buttons. */
class WebsitePreviewActivity : Activity() {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(10, 14, 22)) }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        bar.addView(TextView(this).apply {
            text = "🌐 Ultron website"; textSize = 15f; setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fun btn(t: String, click: () -> Unit) = TextView(this).apply {
            text = t; textSize = 14f; setTextColor(Color.rgb(90, 200, 255)); setPadding(dp(12), dp(6), dp(4), dp(6))
            setOnClickListener { click() }
        }
        bar.addView(btn("Share") {
            val m = Media.last
            if (m != null && m.mime == "text/html") {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/html"
                    putExtra(Intent.EXTRA_STREAM, Uri.parse(m.uri))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, "Website bhejein"))
            }
        })
        bar.addView(btn("Browser") {
            val m = Media.last
            if (m != null) try {
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(m.uri), "text/html")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } catch (_: Exception) {
            }
        })
        bar.addView(btn("✕") { finish() })
        col.addView(bar)
        val web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = WebViewClient()
        }
        web.loadDataWithBaseURL("https://jarvis.local/", WebsiteMaker.lastHtml(this) ?: "<h2>No website yet</h2>", "text/html", "utf-8", null)
        col.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(col)
    }
}
