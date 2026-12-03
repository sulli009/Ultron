package com.sohail.ultron

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognizerIntent
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    // Gemini-style dark theme.
    private val bg = Color.rgb(10, 9, 11)
    private val surface = Color.rgb(20, 18, 21)
    private val surfaceLight = Color.rgb(32, 29, 33)
    private val ink = Color.rgb(236, 236, 240)
    private val muted = Color.rgb(154, 160, 172)
    private val accent = Color.rgb(230, 40, 62)
    private val accent2 = Color.rgb(170, 176, 188)
    private val good = Color.rgb(70, 196, 128)
    private val bad = Color.rgb(235, 100, 100)
    private val line = Color.rgb(64, 38, 44)

    private lateinit var claudeKey: EditText
    private lateinit var language: EditText
    private lateinit var textCmd: EditText
    private lateinit var chatBox: LinearLayout
    private lateinit var attachChip: TextView
    private var attachName: String? = null
    private var attachBlock: org.json.JSONObject? = null
    private var attachThumb: String? = null
    private var attachMime: String = ""

    private fun clearAttachment() {
        attachName = null
        attachBlock = null
        attachThumb = null
        attachMime = ""
        attachChip.visibility = View.GONE
    }

    /** Shows a picked/shared file in the chip above the text box, ready to send with the next message. */
    private fun setAttachment(r: Attachments.Result) {
        attachName = r.name
        attachBlock = r.block
        attachThumb = r.thumb
        attachMime = r.mime
        val icon = when {
            r.mime.startsWith("video/") -> "🎬"
            r.mime.startsWith("image/") -> "🖼"
            else -> "📎"
        }
        attachChip.text = "$icon ${r.name}  ×"
        attachChip.visibility = View.VISIBLE
        if (r.mime.startsWith("video/") && textCmd.text.isBlank()) {
            val t = "Is video ko engaging reel bana do, captions ke saath"
            textCmd.setText(t)
            textCmd.setSelection(t.length)
        }
    }

    private fun pickFile() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "*/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*", "application/pdf", "text/*"))
        }
        try {
            startActivityForResult(intent, 78)
        } catch (e: Exception) {
            toast("No file picker found")
        }
    }

    private lateinit var modelField: EditText
    private lateinit var confirmSwitch: android.widget.Switch
    private lateinit var autoReplySwitch: android.widget.Switch
    private lateinit var monitorSwitch: android.widget.Switch
    private lateinit var autoReplyField: EditText
    private lateinit var autoReplyUntilField: EditText
    private lateinit var openaiField: EditText
    private lateinit var githubTokenField: EditText
    private lateinit var githubRepoField: EditText
    private lateinit var statePill: TextView
    private lateinit var greeting: TextView
    private lateinit var earStatus: TextView
    private lateinit var beepSwitch: android.widget.Switch
    private lateinit var personalitySwitch: android.widget.Switch
    private lateinit var emotionalSwitch: android.widget.Switch
    private lateinit var reminderCallSwitch: android.widget.Switch
    private lateinit var callsMeSwitch: android.widget.Switch
    private lateinit var shareVoiceSwitch: android.widget.Switch
    private lateinit var liveSwitch: android.widget.Switch
    private lateinit var briefSwitch: android.widget.Switch
    private lateinit var callNoteSwitch: android.widget.Switch
    private lateinit var reportSwitch: android.widget.Switch
    private lateinit var namazSwitch: android.widget.Switch
    private lateinit var vipField: EditText
    private lateinit var voiceNoteSwitch: android.widget.Switch
    private lateinit var geminiField: EditText
    private var groqField: EditText? = null
    private lateinit var elevenKeyField: EditText
    private lateinit var elevenVoiceField: EditText
    private lateinit var elevenSwitch: android.widget.Switch
    private var cerebrasField: EditText? = null
    private var openRouterField: EditText? = null
    private lateinit var urgentSwitch: android.widget.Switch
    private lateinit var missedSwitch: android.widget.Switch
    private lateinit var missedContactsSwitch: android.widget.Switch
    private lateinit var missedMsgField: EditText
    private lateinit var callbackField: EditText
    private lateinit var priceSwitch: android.widget.Switch
    private lateinit var autoBackupSwitch: android.widget.Switch
    private lateinit var autoUnlockSwitch: android.widget.Switch
    private lateinit var pinField: EditText
    private lateinit var voiceSwitch: android.widget.Switch
    private lateinit var voiceStatus: TextView
    @Volatile private var training = false

    private fun refreshVoiceStatus() {
        if (!::voiceStatus.isInitialized) return
        val trained = Prefs.voicePrint(this) != null
        val last = Prefs.voiceLast(this)
        voiceStatus.text = (if (trained) "✅ Your voice is trained." else "⚪ Not trained yet.") +
            (if (last.isNotBlank()) "\n$last" else "")
    }

    /** Records "Ultron" 5 times with the offline detector and saves the user's voice print. */
    private fun trainVoice() {
        if (training) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askPermissions(); return
        }
        training = true
        val wasRunning = JarvisService.running
        if (wasRunning) stopService(Intent(this, JarvisService::class.java)) // free the microphone
        val appCtx = applicationContext
        voiceStatus.text = "Getting ready… (first time takes a few seconds)"
        Thread {
            Thread.sleep(1200)
            val ww = WakeWord(appCtx)
            val prints = ArrayList<FloatArray>()
            var tries = 0
            var failed = false
            while (prints.size < 8 && tries < 18) {
                tries++
                runOnUiThread { voiceStatus.text = "🎙 Say \"Ultron\" clearly… (${prints.size + 1}/8)" }
                val d = ww.listen({ false }, withVoice = true, maxMs = 8000)
                if (d.code == WakeWord.UNAVAILABLE) { failed = true; break }
                if (d.code == WakeWord.HEARD && d.spk != null) {
                    prints.add(d.spk)
                    runOnUiThread { voiceStatus.text = "👍 Got it (${prints.size}/8)" }
                    Thread.sleep(700)
                }
            }
            val ok = !failed && prints.size >= 5
            if (ok) {
                VoiceLock.train(appCtx, prints)
                Prefs.setVoiceLock(appCtx, true)
                Prefs.setVoiceLast(appCtx, "")
            }
            runOnUiThread {
                training = false
                if (ok) voiceSwitch.isChecked = true
                refreshVoiceStatus()
                if (!ok) voiceStatus.text = if (failed) "The offline detector isn't available on this phone." else
                    "Couldn't hear \"Ultron\" clearly enough. Try again in a quiet place."
                toast(if (ok) "Voice trained. Ultron will only answer you." else "Training did not finish")
                if (wasRunning) startForegroundService(Intent(this, JarvisService::class.java))
            }
        }.start()
    }
    private lateinit var offlineSwitch: android.widget.Switch
    private lateinit var beepStrongSwitch: android.widget.Switch
    private lateinit var lastReply: TextView
    private lateinit var chatScroll: ScrollView
    private lateinit var inputBar: View
    private var pages: List<View> = emptyList()
    private val tabs = ArrayList<TextView>()
    private var currentTab = 0

    private fun showTab(i: Int) {
        currentTab = i
        pages.forEachIndexed { k, v -> v.visibility = if (k == i) View.VISIBLE else View.GONE }
        tabs.forEachIndexed { k, t ->
            t.setTextColor(if (k == i) Color.WHITE else muted)
            t.background = if (k == i) shape(accent, 16) else null
        }
        // The message box belongs to Home and Chat, not Settings.
        if (::inputBar.isInitialized) inputBar.visibility = if (i == 2) View.GONE else View.VISIBLE
        if (i == 1) scrollChatToEnd()
    }

    private fun scrollChatToEnd() {
        if (::chatScroll.isInitialized) chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
    }

    /** A card with a tappable header that opens and closes its contents. Returns the contents. */
    private fun section(parent: LinearLayout, icon: String, title: String, open: Boolean = false): LinearLayout {
        val c = card()
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (open) View.VISIBLE else View.GONE
            setPadding(0, dp(4), 0, 0)
        }
        val arrow = TextView(this).apply {
            text = if (open) "▴" else "▾"
            textSize = 18f
            setTextColor(muted)
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(2))
            addView(TextView(this@MainActivity).apply {
                text = "$icon   $title"
                textSize = 17f
                setTextColor(ink)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(arrow)
            setOnClickListener {
                val show = body.visibility != View.VISIBLE
                body.visibility = if (show) View.VISIBLE else View.GONE
                arrow.text = if (show) "▴" else "▾"
            }
        }
        c.addView(head)
        c.addView(body)
        parent.addView(c, spaced(top = 12))
        return body
    }
    private lateinit var carListField: EditText
    private lateinit var scheduleSwitch: android.widget.Switch
    private lateinit var statementSwitch: android.widget.Switch
    private val rateFields = HashMap<String, EditText>()
    private lateinit var nameField: EditText
    private lateinit var cityField: EditText
    private lateinit var mainButton: Button

    private class Row(val dot: View, val state: TextView, val ok: () -> Boolean)

    private val rows = ArrayList<Row>()

    private var textVoice: Voice? = null
    private var textTools: PhoneTools? = null
    private var textClient: ClaudeClient? = null
    private var textKey = ""
    private var textBusy = false
    private var offlineStatus: TextView? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun shape(color: Int, radiusDp: Int, strokeColor: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
        if (strokeColor != null) setStroke(dp(1), strokeColor)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()
        window.statusBarColor = bg
        window.navigationBarColor = surface
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        // First open: Ultron and Jarvis must not run together (both use the mic and both would answer WhatsApp).
        val firstRun = getSharedPreferences("ultron_first_run", MODE_PRIVATE)
        if (!firstRun.getBoolean("jarvis_notice", false)) {
            window.decorView.post {
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("Ultron aur Jarvis")
                    .setMessage("Ultron aur Jarvis ek saath on na karein. Dono mic istemal karte hain aur dono WhatsApp ka jawab dene lagenge (dugne jawab).\n\nUltron chalane se pehle Jarvis band kar dein (Jarvis app mein Stop).")
                    .setPositiveButton("Samajh gaya") { _, _ -> firstRun.edit().putBoolean("jarvis_notice", true).apply() }
                    .setCancelable(false)
                    .show()
            }
        }

        // ---------- Home page ----------
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(22), dp(16), dp(20))
        }

        // Ultron wordmark
        col.addView(TextView(this).apply {
            text = "◆ ULTRON"
            textSize = 15f
            letterSpacing = 0.35f
            setTextColor(accent)
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
        })
        greeting = TextView(this).apply {
            text = "What can I help with?"
            textSize = 30f
            setTextColor(ink)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setPadding(0, dp(6), 0, dp(4))
        }
        col.addView(greeting)
        // What Ultron's ears are doing: whose voice it accepts and why it last woke / stayed quiet.
        earStatus = TextView(this).apply {
            textSize = 13.5f
            setPadding(dp(12), dp(9), dp(12), dp(9))
            setOnClickListener { if (Prefs.voicePrint(this@MainActivity) == null) trainVoice() }
        }
        col.addView(earStatus, spaced(top = 8))

        // Status + main button
        val top = card()
        statePill = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(6), dp(14), dp(6))
        }
        top.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.rgb(32, 12, 16), surface)
        ).apply { cornerRadius = dp(18).toFloat(); setStroke(dp(1), line) }
        top.addView(ParticleOrb(this).apply { setOnClickListener { talkToJarvis() } },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(290)))
        // Status pill right under the orb (like "MIC ON · LISTENING")
        top.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addView(statePill)
        }, spaced(top = 2))

        // Quick action tiles: 3 per row, icon + title + small hint
        // Only a few tiles: everything else is just said or typed to Ultron (its brain picks the right tool).
        val tiles = listOf(
            Triple("🚗", "Schedule", "Car finance") to "Alto VXR ka 30% mein 5 saal ka schedule bana ke dikhao",
            Triple("💼", "Financing", "EMI, docs, cases") to "FINANCE_OPEN",
            Triple("🎙", "Live", "Lagatar baat") to "LIVE_OPEN",
            Triple("📋", "Missed", "Rehe hue schedules") to "MISSED_OPEN",
        )
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tiles.chunked(2).forEach { row ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEach { (info, cmd) ->
                r.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = shape(surfaceLight, 16, line)
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    addView(TextView(this@MainActivity).apply { text = info.first; textSize = 20f })
                    addView(TextView(this@MainActivity).apply {
                        text = info.second; textSize = 13.5f; setTextColor(ink)
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setPadding(0, dp(4), 0, 0)
                    })
                    addView(TextView(this@MainActivity).apply {
                        text = info.third; textSize = 11f; setTextColor(muted); maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    setOnClickListener {
                        when (cmd) {
                            "HUD_OPEN" -> startActivity(Intent(this@MainActivity, HudActivity::class.java))
                            "CHAT_OPEN" -> showTab(1)
                            "CHARACTER" -> pickCharacter()
                            "MEMORY_OPEN" -> startActivity(Intent(this@MainActivity, MemoryActivity::class.java))
                            "MISSED_OPEN" -> startActivity(Intent(this@MainActivity, MissedSchedulesActivity::class.java))
                            "FINANCE_OPEN" -> startActivity(Intent(this@MainActivity, FinanceActivity::class.java))
                            "LIVE_OPEN" -> startActivity(Intent(this@MainActivity, LiveActivity::class.java))
                            "CALL_JARVIS" -> {
                                if (!granted(Manifest.permission.RECORD_AUDIO)) askPermissions()
                                else startActivity(Intent(this@MainActivity, JarvisCallActivity::class.java).putExtra("outgoing", true))
                            }
                            "SHARE_TOGGLE" -> {
                                val on = !ScreenShare.isOn(this@MainActivity)
                                ScreenShare.set(this@MainActivity, on)
                                if (on && !JarvisService.running) toggleJarvis()
                                toast(
                                    if (on) "Screen share ON: video chalti rahegi, \"Ultron\" bol kar kaam batayein"
                                    else "Screen share OFF"
                                )
                                mainButton.postDelayed({ ScreenShare.refreshBadge(this@MainActivity) }, 1800)
                            }
                            else -> { textCmd.setText(cmd); textCmd.setSelection(cmd.length); sendText() }
                        }
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(4); marginEnd = dp(4)
                })
            }
            grid.addView(r, spaced(top = 8))
        }
        top.addView(grid, spaced(top = 6))

        // ✋ Haath mode: a separate on/off option (it keeps the front camera on)
        val hand = TextView(this).apply {
            textSize = 14.5f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        fun paintHand() {
            val on = HandControlService.running
            hand.text = if (on) "✋  Haath se chalana: ON  (band karne ke liye dabayein)" else "✋  Haath se chalana: OFF"
            hand.setTextColor(if (on) Color.WHITE else ink)
            hand.background = shape(if (on) Color.rgb(30, 140, 80) else surfaceLight, 14, line)
        }
        paintHand()
        hand.setOnClickListener {
            val on = !HandControlService.running
            if (on) {
                if (!granted(Manifest.permission.CAMERA)) { askPermissions(); return@setOnClickListener }
                if (JarvisAccessibilityService.instance == null) {
                    toast("Pehle Ultron ka screen control (Accessibility) on karein")
                    return@setOnClickListener
                }
                Prefs.setHandMode(this, true)
                HandControlService.start(this)
                toast("Haath mode ON: haath upar = agla, neeche = pichla, muthi = tap, ✌ = back")
            } else {
                Prefs.setHandMode(this, false)
                HandControlService.stop(this)
            }
            hand.postDelayed({ paintHand() }, 400)
        }
        top.addView(hand, spaced(top = 8))
        // Two clear buttons: talk to Ultron by voice (keeps the conversation going), and switch Ultron on/off.
        val talk = primary("🎙  Ultron se baat karein") { talkToJarvis() }
        mainButton = Button(this).apply {
            textSize = 14f
            isAllCaps = false
            setTextColor(ink)
            background = shape(surfaceLight, 14, line)
            setOnClickListener { toggleJarvis() }
        }
        top.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(talk, LinearLayout.LayoutParams(0, dp(50), 1.6f))
            addView(mainButton, LinearLayout.LayoutParams(0, dp(50), 1f).apply { leftMargin = dp(8) })
        }, spaced(top = 12))
        top.addView(small("Baat karein = awaaz se lagataar baat (\"bas\" kehne tak).  Neeche 🎤 = sirf likhne ke liye bolein.").apply {
            gravity = Gravity.CENTER
        }, spaced(top = 6))
        col.addView(top, spaced(top = 18))

        // Weather card (free Open-Meteo), loaded in the background
        val weatherCard = card()
        weatherCard.orientation = LinearLayout.HORIZONTAL
        weatherCard.gravity = Gravity.CENTER_VERTICAL
        val temp = TextView(this).apply {
            text = "--°C"; textSize = 30f; setTextColor(ink)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        val wInfo = TextView(this).apply { text = "Weather loading…"; textSize = 13f; setTextColor(muted); setPadding(dp(14), 0, 0, 0) }
        val wIcon = TextView(this).apply { text = "⛅"; textSize = 26f }
        weatherCard.addView(temp)
        weatherCard.addView(wInfo, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        weatherCard.addView(wIcon)
        weatherCard.setOnClickListener { textCmd.setText("Aaj ka mausam batao"); sendText() }
        col.addView(weatherCard, spaced(top = 14))
        Thread {
            val w = try { Extras.weather(applicationContext, "") } catch (_: Exception) { "" }
            val m = Regex("Weather in (.+?): now (-?\\d+)°C \\(feels (-?\\d+)°C\\), (.+?), humidity (\\d+)%").find(w)
            runOnUiThread {
                if (m == null) { wInfo.text = "Weather not available"; return@runOnUiThread }
                val (city, t, feels, word, hum) = m.destructured
                temp.text = "$t°C"
                wInfo.text = "${word.replaceFirstChar { it.uppercase() }} · $city\nFeels $feels° · $hum% humidity"
                wIcon.text = when {
                    "thunder" in word -> "⛈"; "rain" in word || "drizzle" in word -> "🌧"; "snow" in word -> "❄"
                    "fog" in word -> "🌫"; "cloudy" == word -> "☁"; "partly" in word -> "⛅"
                    else -> if (java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) in 6..18) "☀" else "🌙"
                }
            }
        }.start()

        // Latest reply preview (tap to open the full chat)
        val last = card()
        last.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = "Latest"
                textSize = 13f
                setTextColor(muted)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(this@MainActivity).apply {
                text = "Open chat  ›"
                textSize = 13f
                setTextColor(accent)
            })
        })
        lastReply = TextView(this).apply {
            textSize = 15f
            setTextColor(ink)
            maxLines = 4
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(8), 0, 0)
        }
        last.addView(lastReply)
        last.setOnClickListener { showTab(1) }
        col.addView(last, spaced(top = 14))

        // ---------- Chat page ----------
        chatBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(12))
        }
        chatScroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            isFillViewport = true
            addView(chatBox)
        }
        val chatPage = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(18), dp(20), dp(18), dp(10))
                addView(TextView(this@MainActivity).apply {
                    text = "Chat"
                    textSize = 24f
                    setTextColor(ink)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(TextView(this@MainActivity).apply {
                    text = "Clear"
                    textSize = 14f
                    setTextColor(accent)
                    background = shape(surfaceLight, 14)
                    setPadding(dp(14), dp(7), dp(14), dp(7))
                    setOnClickListener { ChatLog.clear(this@MainActivity); renderChat() }
                })
            })
            addView(chatScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }

        // ---------- Settings page ----------
        val settingsCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(24))
        }
        settingsCol.addView(TextView(this).apply {
            text = "Settings"
            textSize = 24f
            setTextColor(ink)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        settingsCol.addView(small("Tap a section to open it."), spaced(top = 4))

        // Setup / permissions
        val setup = section(settingsCol, "🔐", "Permissions & setup")
        addRow(setup, "Microphone", { granted(Manifest.permission.RECORD_AUDIO) }) { askPermissions() }
        addRow(setup, "Contacts", { granted(Manifest.permission.READ_CONTACTS) }) { askPermissions() }
        addRow(setup, "Phone calls", { granted(Manifest.permission.CALL_PHONE) }) { askPermissions() }
        addRow(setup, "SMS (optional)", { granted(Manifest.permission.SEND_SMS) }) { askPermissions() }
        addRow(setup, "Phone state (notes after calls)", { granted(Manifest.permission.READ_PHONE_STATE) }) { askPermissions() }
        addRow(setup, "Call log (missed calls)", { granted(Manifest.permission.READ_CALL_LOG) }) { askPermissions() }
        addRow(setup, "Camera (\"dekho samne kya hai\")", { granted(Manifest.permission.CAMERA) }) { askPermissions() }
        addRow(setup, "Ultron call screen (full screen, also when screen is off)", { JarvisCall.fullScreenAllowed(this) }) {
            try {
                if (Build.VERSION.SDK_INT >= 34) startActivity(
                    Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, android.net.Uri.parse("package:$packageName"))
                ) else startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName))
            } catch (_: Exception) {
                startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            addRow(setup, "Photos (Gemini pictures)", { granted(Manifest.permission.READ_MEDIA_IMAGES) }) { askPermissions() }
        }
        addRow(setup, "All files access (WhatsApp voice notes)", { VoiceNotes.hasFileAccess() }) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        }
        addRow(setup, "Display over other apps", { Settings.canDrawOverlays(this) }) {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        }
        addRow(setup, "WhatsApp notification access", {
            (Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: "")
                .contains(packageName)
        }) { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        addRow(setup, "Screen control (Accessibility)", {
            (Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
                .contains(packageName)
        }) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        addRow(setup, "Brightness control (Modify system settings)", { Settings.System.canWrite(this) }) {
            startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
        }
        addLink(setup, "Battery: set to Unrestricted") {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        }
        addLink(setup, "Voice settings: pick a natural voice") {
            try {
                startActivity(Intent("com.android.settings.TTS_SETTINGS"))
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
        var settings = section(settingsCol, "👤", "General")
        settings.addView(small("Your name (Ultron greets you with it)"), spaced(top = 8))
        nameField = field { setText(Prefs.userName(this@MainActivity)); hint = "e.g. Sohail"; setHintTextColor(muted) }
        settings.addView(nameField, spaced(top = 6))
        settings.addView(small("Home city (for weather in the briefing)"), spaced(top = 14))
        cityField = field { setText(Prefs.homeCity(this@MainActivity)) }
        settings.addView(cityField, spaced(top = 6))
        settings.addView(small(if (BuildConfig.FREE) "Free Gemini API key (aistudio.google.com → Get API key)" else "Claude API key (console.anthropic.com)"), spaced(top = 14))
        claudeKey = field { setText(Prefs.claudeKey(this@MainActivity)); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        settings.addView(claudeKey, spaced(top = 6))
        if (BuildConfig.FREE) {
            settings.addView(small("Free Groq API key (console.groq.com → API Keys). Backup: used when Gemini's free daily limit runs out."), spaced(top = 14))
            groqField = field { setText(Prefs.groqKey(this@MainActivity)); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
            settings.addView(groqField, spaced(top = 6))
            settings.addView(small("Free Cerebras API key (cloud.cerebras.ai → API Keys). 2nd backup, big free daily limit."), spaced(top = 14))
            cerebrasField = field { setText(Prefs.cerebrasKey(this@MainActivity)); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
            settings.addView(cerebrasField, spaced(top = 6))
            settings.addView(small("Free OpenRouter API key (openrouter.ai → Keys). 3rd backup, uses only free models."), spaced(top = 14))
            openRouterField = field { setText(Prefs.openRouterKey(this@MainActivity)); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
            settings.addView(openRouterField, spaced(top = 6))
        }
        settings.addView(small("Zabaan: Ultron hamesha Urdu mein sunta hai (English alfaaz bhi samajhta hai), Roman Urdu mein likhta hai aur saaf Urdu mein bolta hai."), spaced(top = 14))
        settings.addView(small(if (Voice.urduVoice) "Urdu awaaz: mojood ✅"
            else "Urdu awaaz: phone mein nahi mili ❌  Saaf Urdu ke liye: Settings → Text-to-speech → Google → Install voice data → Urdu (Pakistan)."), spaced(top = 4))
        language = field { setText("ur-PK") }
        language.visibility = View.GONE
        settings.addView(language, spaced(top = 6))
        settings.addView(small(if (BuildConfig.FREE) "Brain: chosen automatically (newest free Gemini Flash, then Groq)" else "Brain: claude-haiku-5-5 = fast, claude-sonnet-5-5 = smarter but slower"), spaced(top = 14))
        modelField = field { setText(Prefs.model(this@MainActivity)) }
        settings.addView(modelField, spaced(top = 6))

        // Saathi's offline brain: answers when there is no internet or Claude gives no answer.
        settings.addView(sectionTitle("Offline dimagh (Saathi AI)"), spaced(top = 18))
        settings.addView(small("Internet na ho ya Claude jawab na de to ye phone ke andar chalne wala AI jawab deta hai. Model APK mein nahi hai: ek dafa download karein (~1.6 GB, WiFi behtar) ya Saathi wali .task file chunein."), spaced(top = 4))
        val offStat = small(OfflineModel.status(this))
        offlineStatus = offStat
        settings.addView(offStat, spaced(top = 6))
        settings.addView(primary("⬇  Offline AI download karein (~1.6 GB)") {
            toast(OfflineModel.download(this@MainActivity))
            offlineStatus?.postDelayed({ offlineStatus?.text = OfflineModel.status(this@MainActivity) }, 1500)
        }, spaced(top = 8))
        settings.addView(Button(this).apply {
            text = "📁  Model file chunein (.task)"
            isAllCaps = false
            setTextColor(ink)
            background = shape(surfaceLight, 14, line)
            stateListAnimator = null
            setOnClickListener {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                try { startActivityForResult(i, 80) } catch (_: Exception) { toast("No file picker found") }
            }
        }, spaced(top = 8))

        settings.addView(switchRow("Confirm before calls/SMS", Prefs.confirmCallsSms(this)) { confirmSwitch = it }, spaced(top = 16))
        settings.addView(switchRow("Live chat (keeps listening after each answer)", Prefs.liveChat(this)) { liveSwitch = it }, spaced(top = 14))
        settings.addView(switchRow("Screen share: speak replies (off = silent, text + vibration)", Prefs.screenShareVoice(this)) { shareVoiceSwitch = it }, spaced(top = 14))
        settings.addView(small("Talk back and forth like a phone call. Say \"bas\" or \"shukriya\" to end, or just stay quiet. Say \"screen share karo\" and Ultron looks at your screen while you talk."), spaced(top = 4))
        settings.addView(switchRow("Iron Man style (calls you Sir)", Prefs.personality(this)) { personalitySwitch = it }, spaced(top = 14))
        settings.addView(switchRow("Emotional character (moods, remembers your days, always obeys)", Prefs.emotional(this)) { emotionalSwitch = it }, spaced(top = 14))
        settings.addView(switchRow("Reminders ring like a Ultron phone call", Prefs.reminderCall(this)) { reminderCallSwitch = it }, spaced(top = 14))
        settings.addView(switchRow("Ultron calls me for important things (urgent/VIP messages, repeated missed calls, low battery)", Prefs.jarvisCallsMe(this)) { callsMeSwitch = it }, spaced(top = 14))
        settings.addView(switchRow("Morning briefing after the alarm", Prefs.briefingAfterAlarm(this)) { briefSwitch = it }, spaced(top = 14))
        settings.addView(switchRow("Offer a note after every call", Prefs.callNotes(this)) { callNoteSwitch = it }, spaced(top = 14))
        settings.addView(small("Needs the Phone permission (Setup). Ultron must be running."), spaced(top = 4))
        settings.addView(switchRow("Evening work report (7 PM)", Prefs.dailyReport(this)) { reportSwitch = it }, spaced(top = 14))
        settings.addView(switchRow("Namaz reminders", Prefs.namazReminders(this)) { namazSwitch = it }, spaced(top = 14))
        settings.addView(small("Times for your home city (Karachi method, Hanafi Asr), spoken at each prayer time."), spaced(top = 4))
        settings.addView(switchRow("Offline \"Ultron\" detector (no beep)", Prefs.offlineWake(this)) { offlineSwitch = it }, spaced(top = 14))
        settings.addView(small("The phone itself listens for \"Ultron\", without internet and without any beep. Google's mic only starts after you say Ultron (one short beep = I'm listening). Turn off to use the old way."), spaced(top = 4))
        settings.addView(switchRow("Hide the mic beep (old way)", Prefs.hideBeep(this)) { beepSwitch = it }, spaced(top = 14))
        settings.addView(small("Mutes media and touch sounds only while Ultron waits for its name. Calls and notifications still ring; media comes back as soon as you play something."), spaced(top = 4))
        settings.addView(switchRow("Strong beep hiding", Prefs.hideBeepStrong(this)) { beepStrongSwitch = it }, spaced(top = 12))
        settings.addView(small("Only if you still hear the beep: also silences notification sounds while waiting (calls still ring)."), spaced(top = 4))

        // ---- Voice lock ----
        settings = section(settingsCol, "🎙", "Only my voice")
        settings.addView(small("Teach Ultron your voice: say \"Ultron\" 5 times. Then, with the lock on, Ultron only wakes up for you and ignores everyone else (TV, people around you)."), spaced(top = 6))
        voiceStatus = TextView(this).apply { textSize = 14f; setTextColor(ink) }
        settings.addView(voiceStatus, spaced(top = 10))
        settings.addView(primary("Train my voice") { trainVoice() }, spaced(top = 12))
        settings.addView(switchRow("Only respond to my voice", Prefs.voiceLock(this)) { voiceSwitch = it }, spaced(top = 14))
        settings.addView(small("Strictness: Low = wakes more easily, High = harder for others (may sometimes miss you too)."), spaced(top = 10))
        val strictRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val strictChips = ArrayList<TextView>()
        fun paintStrict() {
            val cur = Prefs.voiceStrict(this)
            for (ch in strictChips) {
                val on = ch.tag == cur
                ch.setTextColor(if (on) Color.WHITE else ink)
                ch.background = shape(if (on) accent else surfaceLight, 14, line)
            }
        }
        for ((key, label) in listOf("low" to "Low", "medium" to "Medium", "high" to "High")) {
            val ch = TextView(this).apply {
                text = label
                tag = key
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(9), dp(8), dp(9))
                setOnClickListener { Prefs.setVoiceStrict(this@MainActivity, key); paintStrict() }
            }
            strictChips.add(ch)
            strictRow.addView(ch, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(3); marginEnd = dp(3)
            })
        }
        paintStrict()
        settings.addView(strictRow, spaced(top = 8))
        settings.addView(TextView(this).apply {
            text = "Delete my trained voice"
            textSize = 13f
            setTextColor(bad)
            setPadding(0, dp(14), 0, dp(4))
            setOnClickListener {
                Prefs.clearVoicePrint(this@MainActivity)
                voiceSwitch.isChecked = false
                Prefs.setVoiceLock(this@MainActivity, false)
                refreshVoiceStatus()
            }
        })
        refreshVoiceStatus()

        settings = section(settingsCol, "💬", "WhatsApp")
        settings.addView(sectionTitle("Auto-monitor"), spaced(top = 8))
        settings.addView(
            switchRow("Read WhatsApp messages out loud", Prefs.monitorEnabled(this)) { monitorSwitch = it },
            spaced(top = 8)
        )
        settings.addView(
            small("Off = Ultron reads messages silently and only saves them in Chat (schedule requests are still answered automatically). On = it also speaks them."),
            spaced(top = 4)
        )

        settings.addView(small("Important contacts only (comma separated). Leave empty to announce everyone:"), spaced(top = 10))
        vipField = field { setText(Prefs.vipContacts(this@MainActivity)); hint = "e.g. Wife, Boss, Ammi"; setHintTextColor(muted) }
        settings.addView(vipField, spaced(top = 6))
        settings.addView(switchRow("Alert me for urgent messages", Prefs.urgentAlerts(this)) { urgentSwitch = it }, spaced(top = 14))
        settings.addView(small("Words like urgent, accident, hospital, jaldi call karo: Ultron speaks and shows a loud notification even when messages are silent."), spaced(top = 4))
        settings.addView(sectionTitle("Missed calls"), spaced(top = 18))
        settings.addView(switchRow("WhatsApp the caller when I miss a call", Prefs.missedReply(this)) { missedSwitch = it }, spaced(top = 8))
        missedMsgField = field {
            setText(Prefs.missedMsg(this@MainActivity))
            hint = "Assalam o Alaikum! Main abhi busy hoon, thori der mein aap ko call karta hoon."
            setHintTextColor(muted)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        settings.addView(missedMsgField, spaced(top = 8))
        settings.addView(switchRow("Only saved contacts", Prefs.missedOnlyContacts(this)) { missedContactsSwitch = it }, spaced(top = 10))
        settings.addView(small("Remind me to call back after (minutes, 0 = never). A second reminder comes at 3x the time."), spaced(top = 10))
        callbackField = field { setText(Prefs.callbackRemindMin(this@MainActivity).toString()); inputType = InputType.TYPE_CLASS_NUMBER }
        settings.addView(callbackField, spaced(top = 6))
        settings.addView(small("Needs Call log + Phone state permissions (Setup). If the phone is locked, the WhatsApp goes out as soon as you unlock it."), spaced(top = 4))
        settings.addView(switchRow("Understand WhatsApp voice notes", Prefs.voiceNotes(this)) { voiceNoteSwitch = it }, spaced(top = 18))
        settings.addView(small("Voice notes are turned into text (Google speech, free), so schedule requests and announcements work for them too. Needs 'All files access' in Setup."), spaced(top = 4))

        settings.addView(sectionTitle("Auto-reply"), spaced(top = 18))
        settings.addView(
            switchRow("Auto-reply to every WhatsApp message", Prefs.autoReplyEnabled(this)) { autoReplySwitch = it },
            spaced(top = 8)
        )
        settings.addView(
            small("Needs notification access (setup above). With a Claude key, Ultron writes a short reply itself; " +
                "without one, it sends the message below as-is."),
            spaced(top = 4)
        )
        autoReplyField = field {
            setText(Prefs.autoReplyMessage(this@MainActivity))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            hint = "I'm away from my phone right now, I'll reply as soon as I can."
            setHintTextColor(muted)
        }
        settings.addView(autoReplyField, spaced(top = 8))
        settings.addView(small("Only until this time each day (24-hour, e.g. 12:00) — leave blank for always"), spaced(top = 10))
        autoReplyUntilField = field { setText(Prefs.autoReplyUntil(this@MainActivity)); hint = "e.g. 12:00"; setHintTextColor(muted) }
        settings.addView(autoReplyUntilField, spaced(top = 6))

        settings = section(settingsCol, "🚗", "Car finance schedule")
        settings.addView(
            small("Say: \"Ultron, Alto VXR ka 30% mein 5 saal ka schedule bana ke Ahmed ko WhatsApp kar do\". " +
                "Car price list, one per line as Name = Price:"),
            spaced(top = 6)
        )
        carListField = field {
            setText(Prefs.carList(this@MainActivity))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 4
            maxLines = 14
            gravity = Gravity.TOP
        }
        settings.addView(carListField, spaced(top = 8))
        val rateRow = { label: String, key: String, def: String ->
            settings.addView(small(label), spaced(top = 10))
            val f = field {
                setText(Prefs.rate(this@MainActivity, key, def.toDouble()).let { v ->
                    if (v == Math.floor(v)) v.toLong().toString() else v.toString()
                })
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            }
            settings.addView(f, spaced(top = 4))
            rateFields[key] = f
        }
        rateRow("KIBOR %", "kibor", "13.3")
        rateRow("Margin / spread %", "margin", "6")
        rateRow("Takaful rate %", "takaful", "1.5")
        rateRow("Monthly tracker fee (Rs)", "tracker_fee", "1500")
        rateRow("Processing fee (Rs)", "processing_fee", "8000")
        rateRow("Tracker management fee (Rs)", "tracker_mgmt", "22000")
        settings.addView(
            switchRow("Auto-send schedule when someone asks on WhatsApp", Prefs.scheduleAutoSend(this)) { scheduleSwitch = it },
            spaced(top = 14)
        )
        settings.addView(
            small("Needs WhatsApp notification access and Screen control on, and the phone unlocked, so Ultron can press Send."),
            spaced(top = 4)
        )
        settings.addView(
            switchRow("Auto-make the average sheet when someone sends a statement", Prefs.statementAutoSend(this)) { statementSwitch = it },
            spaced(top = 14)
        )
        settings.addView(small("When a customer sends a bank statement PDF on WhatsApp, Ultron reads it and sends back the 6-month average Excel. Needs 'All files access'. Password-protected PDFs won't work; ask for an unlocked copy."), spaced(top = 4))
        settings.addView(switchRow("Check car prices online every Monday", Prefs.priceWatch(this)) { priceSwitch = it }, spaced(top = 14))
        settings.addView(small("Ultron searches the web and tells you which prices changed. Nothing changes until you say yes."), spaced(top = 4))

        settings = section(settingsCol, "🔓", "Auto-unlock")
        settings.addView(small("For important tasks (sending a schedule, missed-call messages, scheduled WhatsApps, or something you ask by voice) Ultron types your PIN on the lock screen, does the job and locks the phone again. Works with a number PIN only (not a pattern)."), spaced(top = 6))
        settings.addView(small("⚠️ Your PIN is stored on this phone, encrypted with Android Keystore (never in backups). While Ultron works, the phone is unlocked for a few seconds."), spaced(top = 8))
        settings.addView(switchRow("Let Ultron unlock the phone", Prefs.autoUnlock(this)) { autoUnlockSwitch = it }, spaced(top = 12))
        pinField = field {
            hint = if (PinVault.isSet(this@MainActivity)) "PIN saved ✓ (type a new one to change)" else "Your phone PIN (numbers)"
            setHintTextColor(muted)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        settings.addView(pinField, spaced(top = 8))
        settings.addView(small("Needs Screen control on. Test: lock the phone and ask Ultron (by voice) to open WhatsApp."), spaced(top = 4))

        settings = section(settingsCol, "💾", "Backup")
        settings.addView(small("Saves settings, car list, leads, notes, reminders and chat to Downloads/Ultron (API keys are not included). Restore it after changing phones or reinstalling."), spaced(top = 6))
        settings.addView(primary("Backup now") {
            val appCtx = applicationContext
            Thread { val r = Backup.export(appCtx); runOnUiThread { toast(r.take(120)) } }.start()
        }, spaced(top = 10))
        settings.addView(primary("Restore from a backup file") {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }
            try { startActivityForResult(i, 79) } catch (_: Exception) { toast("No file picker found") }
        }, spaced(top = 10))
        settings.addView(switchRow("Automatic weekly backup", Prefs.autoBackup(this)) { autoBackupSwitch = it }, spaced(top = 12))

        settings = section(settingsCol, "🧩", "Advanced (optional)")
        geminiField = field { setText(Prefs.geminiKey(this@MainActivity)); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        if (!BuildConfig.FREE) { // in Ultron Free the Gemini key is already the main key in General
            settings.addView(sectionTitle("Voice notes to text (free)"), spaced(top = 8))
            settings.addView(small("Free Google Gemini key from aistudio.google.com → Get API key. Makes WhatsApp voice notes turn into text reliably (Urdu + English)."), spaced(top = 6))
            settings.addView(geminiField, spaced(top = 6))
        }
        settings.addView(sectionTitle("ElevenLabs awaaz"), spaced(top = 18))
        settings.addView(small("elevenlabs.io → Developers → API Keys se key yahan paste karein. Ultron isi awaaz mein bolega; internet na ho ya credits khatam hon to phone ki awaaz."), spaced(top = 6))
        settings.addView(switchRow("ElevenLabs awaaz istemal karo", Prefs.elevenOn(this)) { elevenSwitch = it }, spaced(top = 8))
        elevenKeyField = field { setText(Prefs.elevenKey(this@MainActivity)); hint = "ElevenLabs API key"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        settings.addView(elevenKeyField, spaced(top = 6))
        settings.addView(small("Voice ID (khali = George, gehri mardana awaaz)"), spaced(top = 8))
        elevenVoiceField = field { setText(Prefs.elevenVoice(this@MainActivity)); hint = "Voice ID" }
        settings.addView(elevenVoiceField, spaced(top = 6))
        settings.addView(small(ElevenVoice.usageText(this)), spaced(top = 6))
        settings.addView(primary("Awaaz test karo") {
            Prefs.setElevenKey(this, elevenKeyField.text.toString())
            Prefs.setElevenVoice(this, elevenVoiceField.text.toString())
            Prefs.setElevenOn(this, true)
            Prefs.clearElevenOut(this)
            val appC = applicationContext
            Thread {
                val ok = ElevenVoice.speakAndWait(appC, "Assalam o alaikum. Main Ultron hoon, aap ki khidmat mein haazir.")
                runOnUiThread { toast(if (ok) "ElevenLabs awaaz chal gayi" else "Nahi chali: ${ElevenVoice.lastError.take(140)}") }
            }.start()
        }, spaced(top = 8))

        settings.addView(sectionTitle("AI picture editing"), spaced(top = 18))
        settings.addView(small("OpenAI API key (optional - AI pictures are free without it; only add a key that has credit)"), spaced(top = 6))
        openaiField = field { setText(Prefs.openaiKey(this@MainActivity)); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        settings.addView(openaiField, spaced(top = 6))

        settings.addView(sectionTitle("App building"), spaced(top = 18))
        settings.addView(small("GitHub token (repo + workflow access) and repo as owner/name"), spaced(top = 6))
        githubTokenField = field { setText(Prefs.githubToken(this@MainActivity)); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        settings.addView(githubTokenField, spaced(top = 6))
        githubRepoField = field { setText(Prefs.githubRepo(this@MainActivity)); hint = "e.g. sulli009/jarvis"; setHintTextColor(muted) }
        settings.addView(githubRepoField, spaced(top = 8))

        settingsCol.addView(primary("Save settings") { save(); toast("Saved"); refresh() }, spaced(top = 18))

        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            addView(col)
        }
        val settingsScroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            addView(settingsCol)
        }
        pages = listOf(scroll, chatPage, settingsScroll)

        // Pinned bottom bar, Gemini-style: attach, text field, mic, send.
        attachChip = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.WHITE)
            background = shape(surfaceLight, 20)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            visibility = View.GONE
            setOnClickListener { clearAttachment() }
        }
        val attachChipParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(8)
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = shape(surface, 28, line)
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        bar.addView(iconButton("＋") { pickFile() })
        textCmd = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            hint = "Ask Ultron"
            setHintTextColor(muted)
            setTextColor(ink)
            textSize = 16f
            background = null
            maxLines = 4
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        bar.addView(textCmd, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(iconButton("🎤") { dictate() }.also { micBtn = it })
        bar.addView(
            iconButton("➤", filled = true) { sendText() },
            LinearLayout.LayoutParams(dp(46), dp(46)).apply { leftMargin = dp(4) }
        )
        inputBar = bar

        val content = FrameLayout(this).apply {
            for (pg in pages) addView(pg, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(attachChip, attachChipParams)
        }

        // Bottom navigation: Home / Chat / Settings
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(surface)
            setPadding(dp(10), dp(6), dp(10), dp(8))
        }
        tabs.clear()
        listOf("◉" to "Home", "💬" to "Chat", "⚙" to "Settings").forEachIndexed { i, (icon, label) ->
            val tab = TextView(this).apply {
                text = "$icon\n$label"
                textSize = 12.5f
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, dp(6))
                setOnClickListener { showTab(i) }
            }
            tabs.add(tab)
            nav.addView(tab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(4); marginEnd = dp(4)
            })
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            replyChip = TextView(this@MainActivity).apply {
                textSize = 13f
                setTextColor(ink)
                maxLines = 2
                background = shape(surfaceLight, 14, accent)
                setPadding(dp(14), dp(9), dp(14), dp(9))
                visibility = View.GONE
                setOnClickListener { clearReply() }
            }
            addView(replyChip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(14); rightMargin = dp(14); topMargin = dp(6)
            })
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(12); rightMargin = dp(12); topMargin = dp(6); bottomMargin = dp(8)
            })
            addView(View(this@MainActivity).apply { setBackgroundColor(line) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
            addView(nav)
        }
        setContentView(root)
        showTab(0)
        Daily.arm(applicationContext)
        handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    /** A PDF / picture shared to Ultron from WhatsApp, Files etc. arrives as an attachment in the chat. */
    private fun handleShare(i: Intent?) {
        if (i?.action != Intent.ACTION_SEND) return
        @Suppress("DEPRECATION")
        val uri = i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: return
        i.action = null
        showTab(1)
        toast("Reading file...")
        val appCtx = applicationContext
        Thread {
            val r = Attachments.load(appCtx, uri)
            runOnUiThread {
                if (r == null) {
                    toast("Only photos, videos, PDFs and text files work (PDF under 8 MB, video under 500 MB). Password-protected PDFs can't be read.")
                } else {
                    setAttachment(r)
                    if (r.name.lowercase().endsWith(".pdf") && textCmd.text.isBlank()) {
                        val t = "Is PDF ka kaam kar do: bank statement ho to 6 mahine ka average sheet, gaariyon ki list ho to har gaari ka alag schedule"
                        textCmd.setText(t)
                        textCmd.setSelection(t.length)
                    }
                }
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        try { dictRec?.destroy() } catch (_: Exception) {}
        dictRec = null
        textVoice?.shutdown()
        super.onDestroy()
    }

    // ---------- small view helpers ----------

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = shape(surface, 18, line)
        setPadding(dp(16), dp(16), dp(16), dp(16))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun spaced(top: Int) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top) }

    private fun sectionTitle(t: String) = TextView(this).apply {
        text = t
        textSize = 17f
        setTextColor(ink)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun small(t: String) = TextView(this).apply {
        text = t
        textSize = 13f
        setTextColor(muted)
    }

    private fun field(configure: EditText.() -> Unit) = EditText(this).apply {
        setTextColor(ink)
        textSize = 15f
        background = shape(surfaceLight, 12, line)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        configure()
    }

    private fun primary(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t
        isAllCaps = false
        textSize = 16f
        setTextColor(Color.WHITE)
        background = shape(accent, 14)
        stateListAnimator = null
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(50)
        )
    }

    private fun iconButton(glyph: String, filled: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        text = glyph
        isAllCaps = false
        textSize = 18f
        setTextColor(if (filled) Color.WHITE else ink)
        background = shape(if (filled) accent else surfaceLight, 23)
        stateListAnimator = null
        setPadding(0, 0, 0, 0)
        gravity = Gravity.CENTER
        minWidth = 0
        minimumWidth = 0
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(2) }
    }

    private var dictRec: android.speech.SpeechRecognizer? = null
    private var micBtn: Button? = null

    /** Listens right here (no pop-up) and writes your words into the text box live, as you speak. Tap again to stop. */
    private fun dictate() {
        dictRec?.let { it.stopListening(); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ||
            !android.speech.SpeechRecognizer.isRecognitionAvailable(this)) {
            dictateDialog(); return
        }
        val before = textCmd.text.toString().trimEnd().let { if (it.isEmpty()) "" else "$it " }
        val rec = android.speech.SpeechRecognizer.createSpeechRecognizer(this)
        dictRec = rec
        micBtn?.background = shape(Color.rgb(229, 57, 53), 23)
        textCmd.hint = "Bolen… main likh raha hun"
        fun show(t: String) { val all = before + t; textCmd.setText(all); textCmd.setSelection(all.length) }
        fun finish() {
            try { rec.destroy() } catch (_: Exception) {}
            if (dictRec === rec) dictRec = null
            micBtn?.background = shape(surfaceLight, 23)
            textCmd.hint = "Ask Ultron"
        }
        rec.setRecognitionListener(object : android.speech.RecognitionListener {
            override fun onPartialResults(b: Bundle?) {
                b?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { if (it.isNotBlank()) show(it) }
            }
            override fun onResults(b: Bundle?) {
                b?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { if (it.isNotBlank()) show(it) }
                finish()
            }
            override fun onError(error: Int) { finish() }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(r: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(t: Int, p: Bundle?) {}
        })
        rec.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Prefs.language(this@MainActivity))
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
            putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", arrayOf("en-US", "ur-PK"))
        })
    }

    /** Fallback: Google's speech pop-up. */
    private fun dictateDialog() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Prefs.language(this@MainActivity))
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak")
        }
        try {
            startActivityForResult(intent, 77)
        } catch (e: Exception) {
            toast("Speech input is not available on this phone")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 80 && resultCode == RESULT_OK) {
            val uri = data?.data
            if (uri != null) {
                val appCtx = applicationContext
                offlineStatus?.text = "Offline AI: copy ho raha hai… 0%"
                Thread {
                    val r = OfflineModel.import(appCtx, uri) { p -> runOnUiThread { offlineStatus?.text = "Offline AI: copy ho raha hai… $p%" } }
                    runOnUiThread { toast(r.take(140)); offlineStatus?.text = OfflineModel.status(appCtx) }
                }.start()
            }
        }
        if (requestCode == 79 && resultCode == RESULT_OK) {
            val uri = data?.data
            if (uri != null) {
                val appCtx = applicationContext
                Thread {
                    val r = try {
                        val txt = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                        Backup.restore(appCtx, txt)
                    } catch (e: Exception) {
                        "Could not read that file."
                    }
                    runOnUiThread { toast(r.take(140)); recreate() }
                }.start()
            }
        }
        if (requestCode == 78 && resultCode == RESULT_OK) {
            val uri = data?.data
            if (uri != null) {
                toast("Reading file...")
                val appCtx = applicationContext
                Thread {
                    val r = Attachments.load(appCtx, uri)
                    runOnUiThread {
                        if (r == null) {
                            toast("Only photos, videos, PDFs and text files work (PDF under 8 MB, video under 500 MB)")
                        } else {
                            setAttachment(r)
                        }
                    }
                }.start()
            }
        }
        if (requestCode == 77 && resultCode == RESULT_OK) {
            val said = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!said.isNullOrBlank()) {
                textCmd.setText(said)
                textCmd.setSelection(said.length)
            }
        }
    }

    private fun switchRow(label: String, checked: Boolean, bind: (android.widget.Switch) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(ink)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sw = android.widget.Switch(this).apply { isChecked = checked }
        bind(sw)
        row.addView(sw)
        return row
    }

    private fun addRow(parent: LinearLayout, name: String, ok: () -> Boolean, action: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
            setOnClickListener { action() }
        }
        val dot = View(this)
        row.addView(dot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(12) })
        row.addView(TextView(this).apply {
            text = name
            textSize = 15f
            setTextColor(ink)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val state = TextView(this).apply { textSize = 14f }
        row.addView(state)
        parent.addView(divider())
        parent.addView(row)
        rows.add(Row(dot, state, ok))
    }

    private fun addLink(parent: LinearLayout, name: String, action: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
            setOnClickListener { action() }
        }
        row.addView(TextView(this).apply {
            text = name
            textSize = 15f
            setTextColor(ink)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            text = "Open  ›"
            textSize = 14f
            setTextColor(accent)
        })
        parent.addView(divider())
        parent.addView(row)
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(line)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
            topMargin = dp(4)
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    // ---------- actions ----------

    private fun save() {
        Prefs.save(this, claudeKey.text.toString(), language.text.toString())
        Prefs.saveModel(this, modelField.text.toString())
        Prefs.saveProfile(this, nameField.text.toString(), cityField.text.toString())
        Prefs.setCarList(this, carListField.text.toString())
        for ((k, f) in rateFields) Prefs.setRate(this, k, f.text.toString())
        Prefs.setScheduleAutoSend(this, scheduleSwitch.isChecked)
        Prefs.setStatementAutoSend(this, statementSwitch.isChecked)
        Prefs.setHideBeep(this, beepSwitch.isChecked)
        Prefs.setOfflineWake(this, offlineSwitch.isChecked)
        Prefs.setPersonality(this, personalitySwitch.isChecked)
        Prefs.setEmotional(this, emotionalSwitch.isChecked)
        Prefs.setReminderCall(this, reminderCallSwitch.isChecked)
        Prefs.setJarvisCallsMe(this, callsMeSwitch.isChecked)
        Prefs.setLiveChat(this, liveSwitch.isChecked)
        Prefs.setScreenShareVoice(this, shareVoiceSwitch.isChecked)
        Prefs.setBriefingAfterAlarm(this, briefSwitch.isChecked)
        Prefs.setCallNotes(this, callNoteSwitch.isChecked)
        Prefs.setDailyReport(this, reportSwitch.isChecked)
        Prefs.setNamazReminders(this, namazSwitch.isChecked)
        Prefs.setVipContacts(this, vipField.text.toString())
        Prefs.setVoiceNotes(this, voiceNoteSwitch.isChecked)
        if (!BuildConfig.FREE) Prefs.setGeminiKey(this, geminiField.text.toString())
        groqField?.let { Prefs.setGroqKey(this, it.text.toString()) }
        Prefs.setElevenKey(this, elevenKeyField.text.toString())
        Prefs.setElevenVoice(this, elevenVoiceField.text.toString())
        Prefs.setElevenOn(this, elevenSwitch.isChecked)
        cerebrasField?.let { Prefs.setCerebrasKey(this, it.text.toString()) }
        openRouterField?.let { Prefs.setOpenRouterKey(this, it.text.toString()) }
        Prefs.setUrgentAlerts(this, urgentSwitch.isChecked)
        Prefs.setMissedReply(this, missedSwitch.isChecked)
        Prefs.setMissedOnlyContacts(this, missedContactsSwitch.isChecked)
        Prefs.setMissedMsg(this, missedMsgField.text.toString())
        Prefs.setCallbackRemindMin(this, callbackField.text.toString().trim().toIntOrNull()?.coerceIn(0, 1440) ?: 60)
        Prefs.setPriceWatch(this, priceSwitch.isChecked)
        Prefs.setAutoBackup(this, autoBackupSwitch.isChecked)
        val newPin = pinField.text.toString().filter { it.isDigit() }
        if (newPin.length in 4..16) {
            try { PinVault.save(this, newPin); pinField.setText(""); pinField.hint = "PIN saved ✓ (type a new one to change)" } catch (_: Exception) { toast("Could not save the PIN") }
        } else if (newPin.isNotEmpty()) toast("PIN must be 4 to 16 digits")
        Prefs.setAutoUnlock(this, autoUnlockSwitch.isChecked && PinVault.isSet(this))
        Daily.arm(applicationContext)
        Prefs.setVoiceLock(this, voiceSwitch.isChecked && Prefs.voicePrint(this) != null)
        Prefs.setHideBeepStrong(this, beepStrongSwitch.isChecked)
        Prefs.setConfirmCallsSms(this, confirmSwitch.isChecked)
        Prefs.setMonitorEnabled(this, monitorSwitch.isChecked)
        Prefs.setAutoReplyEnabled(this, autoReplySwitch.isChecked)
        Prefs.setAutoReplyMessage(this, autoReplyField.text.toString())
        Prefs.setAutoReplyUntil(this, autoReplyUntilField.text.toString())
        Prefs.saveExtra(this, openaiField.text.toString(), githubTokenField.text.toString(), githubRepoField.text.toString())
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun askPermissions() {
        val list = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.CAMERA
        )
        if (Build.VERSION.SDK_INT >= 28) list.add(Manifest.permission.ANSWER_PHONE_CALLS) // Ultron ends his own automatic calls
        if (Build.VERSION.SDK_INT >= 33) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
            list.add(Manifest.permission.READ_MEDIA_IMAGES) // pick up pictures saved from the Gemini app
        } else {
            list.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        requestPermissions(list.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    /** Simple / Iron Man / Emotional character picker. */
    private fun pickCharacter() {
        val names = arrayOf(
            "Simple assistant",
            "Iron Man Ultron (calls you Sir)",
            "Emotional character (moods + remembers your days, always obeys)",
            "Emotional + Iron Man"
        )
        val cur = (if (Prefs.emotional(this@MainActivity)) 2 else 0) + (if (Prefs.personality(this@MainActivity)) 1 else 0)
        android.app.AlertDialog.Builder(this@MainActivity)
            .setTitle("Ultron character")
            .setSingleChoiceItems(names, cur) { d, which ->
                Prefs.setEmotional(this@MainActivity, which >= 2)
                Prefs.setPersonality(this@MainActivity, which % 2 == 1)
                personalitySwitch.isChecked = which % 2 == 1
                emotionalSwitch.isChecked = which >= 2
                toast("Character: " + names[which])
                d.dismiss()
            }
            .setNeutralButton("Forget my notes") { _, _ ->
                JarvisMood.clearNotes(this@MainActivity)
                toast("Ultron's notes about your days are cleared")
            }
            .show()
    }

    /** Opens a voice conversation with Ultron that keeps going until the user says "bas" or stays quiet. */
    private fun talkToJarvis() {
        if (!granted(Manifest.permission.RECORD_AUDIO)) { askPermissions(); return }
        if (JarvisService.running) {
            startService(Intent(this, JarvisService::class.java).setAction(JarvisService.ACTION_TALK))
        } else {
            startForegroundService(Intent(this, JarvisService::class.java).setAction(JarvisService.ACTION_CALL))
        }
    }

    private fun toggleJarvis() {
        if (JarvisService.running) {
            stopService(Intent(this, JarvisService::class.java))
            toast("Stopped")
            mainButton.postDelayed({ refresh() }, 500)
            return
        }
        save()
        if (!granted(Manifest.permission.RECORD_AUDIO)) {
            toast("Allow the microphone first")
            askPermissions()
            return
        }
        if (Prefs.claudeKey(this).isBlank()) {
            toast(if (BuildConfig.FREE) "Enter your free Gemini API key first" else "Enter your Claude API key first")
            return
        }
        startForegroundService(Intent(this, JarvisService::class.java))
        toast("Starting. Say \"Ultron\"")
        mainButton.postDelayed({ refresh() }, 1500)
    }

    /** Runs a typed command through the same brain and tools as voice commands. */
    private fun sendText() {
        val cmd = textCmd.text.toString().trim()
        val block = attachBlock
        val blockName = attachName
        val blockThumb = attachThumb
        val blockMime = attachMime
        if ((cmd.isEmpty() && block == null) || textBusy) return
        save()
        val key = Prefs.claudeKey(this)
        if (key.isBlank()) {
            toast(if (BuildConfig.FREE) "Enter your free Gemini API key first" else "Enter your Claude API key first")
            return
        }
        textBusy = true
        busySince = System.currentTimeMillis()
        JarvisState.progress = ""
        textCmd.setText("")
        showTab(1)
        val appCtx = applicationContext
        val quote = replyTo
        clearReply()
        val shown = (if (quote != null) "↩ " + quote.substringAfter(": ").take(120) + "\n" else "") +
            (if (blockName != null) "[$blockName]\n$cmd".trim() else cmd)
        if (blockThumb != null) ChatLog.addMedia(appCtx, "you", shown, null, blockMime, blockThumb)
        else ChatLog.add(appCtx, "you", shown)
        val askText = if (quote != null) "(The user swiped to reply to $quote)\n$cmd" else cmd
        clearAttachment()
        renderChat()
        Thread {
            val raw = try {
                if (textVoice == null) {
                    textVoice = Voice(appCtx).also { it.init() }
                    textTools = PhoneTools(appCtx, textVoice!!)
                }
                val modelName = Prefs.model(appCtx)
                if (textClient == null || textKey != key + modelName) {
                    textClient = ClaudeClient(key, requireService = false, model = modelName)
                    textKey = key + modelName
                }
                textClient!!.userName = Prefs.userName(appCtx)
                textClient!!.personality = Prefs.personality(appCtx)
                textClient!!.appCtx = appCtx
                JarvisState.mode = "thinking"
                // Keep the conversation going (answers to Ultron's own questions), fresh after 15 min or when long.
                textClient!!.freshen()
                Media.begin()
                // Saathi's instant commands first (only when the code is fully sure), then Claude.
                val fast = if (block == null && quote == null) FastCommands.tryRun(appCtx, cmd, textTools!!, false) else null
                when {
                    fast != null -> fast
                    block == null && OfflineBrain.noInternet(appCtx) && OfflineBrain.ready(appCtx) ->
                        OfflineBrain.answer(appCtx, cmd, textTools!!, false) ?: textClient!!.ask(askText, textTools!!, true, block)
                    else -> textClient!!.ask(askText, textTools!!, true, block)
                }
            } catch (e: Exception) {
                textClient?.reset()
                // No internet / Claude busy: Saathi's offline brain answers instead.
                val offline = if (block == null && OfflineBrain.shouldTake(e) && textTools != null) OfflineBrain.answer(appCtx, cmd, textTools!!, false) else null
                offline ?: if (BuildConfig.FREE) FreeBrain.friendly(e.message ?: "") else "Error: ${e.message}"
            }
            // Never leave the user with no answer at all.
            val reply = raw.trim().let { r ->
                if (r.isNotBlank() && r != "...") r
                else "Jawab nahi aaya (${FreeBrain.lastReport.take(80)}). Dobara bhejein."
            }
            val made = Media.take()
            ChatLog.add(appCtx, "jarvis", if (made.isNotEmpty() && reply.startsWith("Jawab nahi aaya")) "Ho gaya, file neeche hai." else reply)
            for (m in made) Media.logToChat(appCtx, m)
            runOnUiThread {
                textBusy = false
                renderChat()
            }
            try {
                JarvisState.mode = "speaking"
                textVoice?.speakAndWait(reply)
            } catch (_: Exception) {
            } finally {
                JarvisState.mode = if (JarvisService.running) "idle" else "off"
            }
        }.start()
    }

    /** A chat bubble with a picture: tap to open (videos play), long-press to share. */
    private fun mediaBubble(e: ChatLog.Entry): View {
        val mine = e.who == "you"
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(if (mine) accent else surfaceLight, 16)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = if (mine) Gravity.END else Gravity.START
                topMargin = dp(8)
                if (mine) leftMargin = dp(40) else rightMargin = dp(40)
            }
        }
        val bmp = e.thumb?.let { try { android.graphics.BitmapFactory.decodeFile(it) } catch (_: Exception) { null } }
        if (bmp != null) {
            val frame = FrameLayout(this)
            val maxW = dp(230)
            val w = minOf(maxW, bmp.width * 3)
            val h = (w.toFloat() * bmp.height / bmp.width).toInt().coerceAtMost(dp(320))
            frame.addView(android.widget.ImageView(this).apply {
                setImageBitmap(bmp)
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                background = shape(Color.BLACK, 12)
            }, FrameLayout.LayoutParams(w, h))
            if (e.mime?.startsWith("video/") == true) {
                frame.addView(TextView(this).apply {
                    text = "▶"
                    textSize = 30f
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    setShadowLayer(8f, 0f, 0f, Color.BLACK)
                }, FrameLayout.LayoutParams(w, h))
            }
            box.addView(frame)
        }
        val caption = e.text.trim()
        if (caption.isNotBlank()) box.addView(TextView(this).apply {
            text = caption
            textSize = 13f
            setTextColor(ink)
            setPadding(dp(6), dp(6), dp(6), dp(2))
        })
        if (e.uri != null) {
            box.setOnClickListener { if (!Media.open(this, e.uri, e.mime ?: "*/*")) toast("No app found to open it") }
            box.setOnLongClickListener { if (!Media.share(this, e.uri, e.mime ?: "*/*")) toast("Could not share"); true }
        }
        return box
    }

    // ---------- swipe a message to reply to it (WhatsApp style) ----------

    private var replyTo: String? = null
    private lateinit var replyChip: TextView

    private fun setReply(text: String, mine: Boolean) {
        replyTo = (if (mine) "my earlier message" else "your (Ultron's) earlier message") + ": \"" + text.take(600) + "\""
        replyChip.text = "↩  " + text.replace("\n", " ").take(70) + (if (text.length > 70) "…" else "") + "   ×"
        replyChip.visibility = View.VISIBLE
        textCmd.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .showSoftInput(textCmd, 0)
    }

    private fun clearReply() {
        replyTo = null
        if (::replyChip.isInitialized) replyChip.visibility = View.GONE
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun bubble(text: String, mine: Boolean): TextView {
        val tv = TextView(this).apply {
            this.text = text
            textSize = 15f
            setTextColor(ink)
            // readable: white on deep blue (the old bright cyan made white text hard to read)
            background = shape(if (mine) Color.rgb(120, 18, 34) else surfaceLight, 18, if (mine) null else line)
            setTextColor(Color.WHITE.takeIf { mine } ?: ink)
            setLineSpacing(0f, 1.12f)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = if (mine) Gravity.END else Gravity.START
                topMargin = dp(8)
                if (mine) leftMargin = dp(40) else rightMargin = dp(40)
            }
        }
        // Swipe right to reply; long-press to copy.
        var downX = 0f
        var downY = 0f
        var swiping = false
        val limit = dp(110).toFloat()
        val trigger = dp(70).toFloat()
        val longPress = Runnable {
            if (!swiping) {
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Ultron", text))
                toast("Copied")
            }
        }
        tv.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; swiping = false
                    v.postDelayed(longPress, 550)
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!swiping && dx > dp(12) && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                        swiping = true
                        v.removeCallbacks(longPress)
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (Math.abs(dy) > dp(12) && !swiping) v.removeCallbacks(longPress)
                    if (swiping) v.translationX = dx.coerceIn(0f, limit)
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(longPress)
                    if (swiping && v.translationX >= trigger) setReply(text, mine)
                    v.animate().translationX(0f).setDuration(180).start()
                    swiping = false
                    true
                }
                else -> false
            }
        }
        return tv
    }

    private var busySince = 0L
    private var busyTick = false

    private fun renderChat() {
        chatBox.removeAllViews()
        val items = ChatLog.entries(this)
        if (items.isEmpty() && !textBusy) {
            chatBox.addView(small("No messages yet. Say \"Ultron\" or type below."))
        }
        val recent = items.takeLast(60)
        if (items.size > recent.size) {
            chatBox.addView(small("Showing the latest ${recent.size} messages").apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, dp(4))
            }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        for (e in recent) {
            chatBox.addView(if (e.thumb != null || e.uri != null) mediaBubble(e) else bubble(e.text, e.who == "you"))
        }
        if (textBusy) {
            // live "what am I doing" line instead of a silent "..." (it used to sit there for a minute with no clue)
            val secs = (System.currentTimeMillis() - busySince) / 1000
            chatBox.addView(bubble("… " + JarvisState.progress.ifBlank { "Soch raha hoon…" } + "  (${secs}s)", false))
            if (!busyTick) {
                busyTick = true
                chatBox.postDelayed({ busyTick = false; if (textBusy) renderChat() }, 1000)
            }
        }
        if (::lastReply.isInitialized) {
            lastReply.text = items.lastOrNull { it.who == "jarvis" }?.text
                ?: "Nothing yet. Tap the orb or type a message below."
        }
        scrollChatToEnd()
    }

    private fun refresh() {
        renderChat()
        refreshVoiceStatus()
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val part = when (h) { in 4..11 -> "Good morning"; in 12..16 -> "Good afternoon"; in 17..20 -> "Good evening"; else -> "Good night" }
        val name = Prefs.userName(this)
        greeting.text = if (name.isBlank()) "$part!" else "$part, $name"
        val trained = Prefs.voicePrint(this) != null && Prefs.voiceLock(this)
        val last = Prefs.voiceLast(this)
        earStatus.text = if (trained) "Sirf aap ki awaaz par jaagta hai" + (if (last.isNotBlank()) "\n$last" else "")
            else "Abhi koi bhi \"Ultron\" bol kar jaga sakta hai. Apni awaaz sikhane ke liye yahan dabayein"
        earStatus.setTextColor(if (trained) muted else Color.WHITE)
        earStatus.background = shape(if (trained) surfaceLight else Color.rgb(150, 60, 40), 12, if (trained) line else null)
        for (r in rows) {
            val ok = r.ok()
            r.dot.background = shape(if (ok) good else bad, 5)
            r.state.text = if (ok) "On" else "Tap to allow  ›"
            r.state.setTextColor(if (ok) good else accent)
        }
        val running = JarvisService.running
        statePill.text = if (running) "●  ON · \"Ultron\" bolein" else "●  ULTRON OFF"
        statePill.background = shape(if (running) good else muted, 20)
        mainButton.text = if (running) "⏻  Band karein" else "⏻  Start"
    }
}
