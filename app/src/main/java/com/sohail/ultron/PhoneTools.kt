package com.sohail.ultron

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.SmsManager
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The things Claude can do on the phone. Calls, texts and risky taps (Send, Post, Pay, Delete...)
 * always ask for a spoken "yes" first. Runs on a worker thread.
 */
class PhoneTools(private val ctx: Context, private val voice: Voice) {

    private val riskyTap = Regex(
        "\\b(send|post|pay|buy|purchase|order|checkout|delete|remove|confirm|transfer|submit|" +
            "publish|share|reply|call|install|uninstall|accept|agree|donate|place)\\b"
    )

    fun definitions(): JSONArray = JSONArray()
        .put(tool("call_contact", "Call a saved contact by name.", "name"))
        .put(tool("send_sms", "Send a text message (SMS) to a saved contact by name.", "name", "message"))
        .put(tool("read_whatsapp", "Read the most recent WhatsApp message notifications."))
        .put(tool("open_app", "Open an installed app by its name, for example WhatsApp, Instagram or YouTube.", "app"))
        .put(tool("get_time", "Get the current date and time."))
        .put(
            tool(
                "read_screen",
                "Read what is on the phone screen right now. Every element has a number, used by tap and type_text."
            )
        )
        .put(
            tool(
                "look_screen",
                "Take a screenshot and LOOK at it. Use this to see pictures, photos, videos, maps, charts " +
                    "or anything visual. read_screen only lists text."
            )
        )
        .put(
            tool(
                "create_file",
                "Create and save a file in the phone's Downloads/Ultron folder. The format comes from the filename " +
                    "extension: .pdf (content is plain text, paragraphs separated by blank lines), .html (a complete " +
                    "web page or a small working web app in ONE file with inline CSS and JavaScript), .txt, .md, .csv, .json. " +
                    "Set open to true to show the file straight away.",
                "filename", "content", "?open"
            )
        )
        .put(
            tool(
                "create_image",
                "Draw a simple graphic (poster, card, diagram, logo, chart) and save it as a PNG. " +
                    "spec is a JSON string: {\"w\":1080,\"h\":1080,\"bg\":\"#112233\" or [\"#top\",\"#bottom\"] for a gradient," +
                    "\"ops\":[{\"t\":\"rect\",\"x\":0,\"y\":0,\"w\":100,\"h\":50,\"c\":\"#fff\",\"r\":12}," +
                    "{\"t\":\"circle\",\"x\":500,\"y\":500,\"r\":80,\"c\":\"#f90\"}," +
                    "{\"t\":\"line\",\"x1\":0,\"y1\":0,\"x2\":99,\"y2\":99,\"c\":\"#000\",\"sw\":4}," +
                    "{\"t\":\"text\",\"x\":540,\"y\":300,\"s\":\"Hello\",\"size\":96,\"c\":\"#fff\",\"align\":\"center\",\"bold\":true}]}. " +
                    "Coordinates are pixels. It cannot make realistic photos.",
                "spec", "?filename", "?open"
            )
        )
        .put(
            tool(
                "edit_image",
                "Edit the picture the user last attached. ops is a JSON array applied in order, each like " +
                    "{\"op\":\"rotate\",\"deg\":90}, {\"op\":\"flip_h\"}, {\"op\":\"flip_v\"}, {\"op\":\"grayscale\"}, " +
                    "{\"op\":\"saturation\",\"v\":1.5}, {\"op\":\"brightness\",\"v\":20} (-100..100), {\"op\":\"contrast\",\"v\":1.3}, " +
                    "{\"op\":\"resize\",\"max\":1080}, {\"op\":\"crop\",\"l\":0,\"t\":0,\"r\":1,\"b\":0.5} (fractions 0..1), " +
                    "{\"op\":\"text\",\"s\":\"Hi\",\"x\":0.5,\"y\":0.9,\"size\":0.06,\"c\":\"#ffffff\"} (x, y, size are fractions), " +
                    "{\"op\":\"enhance\"} (auto: brighter, richer colour, crisper - use it for 'behtar bana do'), " +
                    "{\"op\":\"warm\"}, {\"op\":\"cool\"}, {\"op\":\"vignette\"}, {\"op\":\"square\"} / {\"op\":\"story\"} (crop to 1:1 / 9:16), " +
                    "{\"op\":\"caption\",\"s\":\"text\",\"pos\":\"bottom|top|middle\",\"style\":\"yellow|white|box\"} " +
                    "(big bold social-media caption that wraps lines; Urdu script works too).",
                "ops", "?filename", "?open"
            )
        )
        .put(
            tool(
                "edit_video",
                "Edit the video the user last attached (also works by voice later). Pass request = the user's own words, " +
                    "e.g. 'is mein captions daal do', 'engaging reel bana do', 'pehle 10 second kaat do', 'black and white kar do'. " +
                    "It watches and hears the video itself (free Gemini) and makes a plan: trim to the best part, 9:16 reel crop, " +
                    "timed burned-in captions of the speech, a hook title, colour look, zoom, speed, mute. Follow-up changes " +
                    "('captions white kar do') start from the previous edit. Optional plan: a JSON string with exact settings " +
                    "{\"start\":s,\"end\":s,\"aspect\":\"9:16|1:1|4:5|16:9|original\",\"speed\":1.0,\"mute\":false," +
                    "\"filter\":\"none|vivid|warm|cool|bw|bright|cinematic\",\"zoom\":1.0,\"rotate\":0,\"title\":\"..\",\"title_secs\":3," +
                    "\"captions\":[{\"s\":0.0,\"e\":1.8,\"t\":\"text\"}],\"caption_style\":\"yellow|white|box\",\"caption_pos\":\"bottom|middle|top\"}. " +
                    "Exporting takes up to a minute or two; the result is saved in Movies/Ultron and shown in the chat.",
                "request", "?plan", "?filename", "?open"
            )
        )
        .put(
            tool(
                "generate_image",
                "Generate a real AI picture from a text description (like Gemini/ChatGPT image generation), " +
                    "not just a simple drawing. FREE, no key needed. Write prompt in detailed English even if the user spoke Urdu " +
                    "(style, subject, mood, detail, e.g. 'Cinematic anime style, an anime boy proposing to an anime girl, romantic atmosphere, highly detailed'). " +
                    "engine: 'gemini' (default) opens the user's own Gemini app, types the prompt, waits and saves the picture " +
                    "(best quality, 20-60 s, uses the screen, a checklist shows progress); 'quick' makes it in the background with " +
                    "a free service (use when the user says jaldi/background or Gemini fails). " +
                    "send_to: a contact name (e.g. 'Dad', 'Ammi', 'Ali') to send the picture to on WhatsApp right after it's made, " +
                    "with optional caption. Use it whenever the user asks to make AND send a picture in one command. " +
                    "size (quick only) like 1024x1024, 768x1344 (portrait/status) or 1344x768.",
                "prompt", "?send_to", "?caption", "?engine", "?filename", "?size", "?open"
            )
        )
        .put(
            tool(
                "look_camera",
                "Take a photo with the phone camera right now (no tap needed) and look at it with free Gemini, e.g. " +
                    "'dekho samne kya hai', 'ye kaunsi gaari hai', 'is paper pe kya likha hai', 'main kaisa lag raha hun' (camera = front). " +
                    "question = what the user wants to know; camera = back (default) or front.",
                "?question", "?camera"
            )
        )
        .put(
            tool(
                "task_plan",
                "Start a multi-step job: shows a floating checklist with progress on the screen. steps = the steps " +
                    "separated by | (e.g. 'Research prices|Draft the message|Review|Send on WhatsApp').",
                "title", "steps"
            )
        )
        .put(tool("task_step", "Mark step number done (1 = first step) on the checklist, with an optional short note.", "done", "?note"))
        .put(tool("task_finish", "The multi-step job is finished (ok = false if it failed, with why).", "?ok", "?why"))
        .put(tool("whatsapp_voice_message", "Send a spoken voice message on WhatsApp: Ultron speaks text (Urdu voice) into an audio file and sends it to the contact. to = contact name, text = exactly what to say, written as it should be spoken.", "to", "text"))
        .put(tool("install_app", "Install a FREE app or game from the Play Store (opens it and presses Install). app = name; package = its package id if you know it. Never buys paid apps.", "app", "?package"))
        .put(tool("list_apps", "List installed apps. what = all (default), games, or big (biggest apps, to suggest what to delete when storage is full).", "?what"))
        .put(tool("check_app", "Is this app installed yet? (e.g. after install_app: 'download ho gaya?')", "app"))
        .put(
            tool(
                "make_website",
                "Build a complete, premium one-page website (shown on screen, saved in Downloads/Ultron, can be sent " +
                    "on WhatsApp with whatsapp_send_file). description = the business, name, city, style, colours, " +
                    "sections, phone number etc. in English. To change the LAST website ('rang neela karo', 'menu add " +
                    "karo') give change = what to change (and no description). Takes 30-90 seconds.",
                "?description", "?change", "?name"
            )
        )
        .put(
            tool(
                "jarvis_call",
                "Ultron CALLS the user later like a real incoming phone call (rings full screen, even on the lock screen); " +
                    "when they pick up, Ultron speaks the message and they can talk. Use for 'mujhe 6 baje call karna', " +
                    "'aadhe ghante baad call karke yaad dilana ke...', 'call karke batana'. at = clock time like 18:00 or " +
                    "6:30 PM, or in_minutes; message = why Ultron is calling (in the user's words). " +
                    "action 'list' shows scheduled calls, 'cancel' with id (or no id = all) removes them.",
                "?message", "?at", "?in_minutes", "?action", "?id"
            )
        )
        .put(tool("open_memory", "Show the Memory screen (About me, Projects, Preferences, past conversations) where the user can delete lines."))
        .put(
            tool(
                "hud_mode",
                "Open the Iron Man style full-screen HUD (big clock, orb, weather, battery, today's reminders) for a phone " +
                    "standing on the desk, e.g. 'HUD mode on karo', 'desk mode'."
            )
        )
        .put(
            tool(
                "whatsapp_send_file",
                "Send the newest picture, video or file Ultron made (generated or edited image, edited video, PDF, schedule...) " +
                    "to a contact on WhatsApp, e.g. 'ye picture Ali ko bhej do', 'video Ammi ko send kar do'.",
                "to", "?caption"
            )
        )
        .put(
            tool(
                "ai_edit_image",
                "AI-edit the user's last attached picture from a plain description, for example " +
                    "'make the sky sunset orange' or 'remove the person in the background' (like Gemini/ChatGPT photo editing). " +
                    "FREE (Gemini + free image service): it redraws the photo with the change, so it suits style/background/" +
                    "season changes; faces may change a little. For simple rotate/crop/filter/caption edits use edit_image instead.",
                "prompt", "?filename", "?size", "?open"
            )
        )
        .put(
            tool(
                "push_to_github",
                "Push a code file to the user's own GitHub repo, to build them a new Android app (APK), " +
                    "the same way the Ultron app itself is built. Needs a GitHub token and repo set in Ultron settings. " +
                    "Set run_build to true to also start the Actions build right away.",
                "path", "content", "?message", "?branch", "?workflow", "?run_build"
            )
        )
        .put(tool("tap", "Tap the screen element with this number (from the latest screen).", "index"))
        .put(
            tool(
                "type_text",
                "Type text into a text field. Pass the field's element number as index, or leave it out to use the focused field.",
                "text", "?index"
            )
        )
        .put(
            tool(
                "scroll",
                "Scroll the screen. direction is down (see content further down), up, left or right.",
                "direction"
            )
        )
        .put(tool("press", "Press a phone button: back, home, recents, notifications or quick_settings.", "button"))
        .put(tool("whatsapp_status", "Post the picture the user attached on HIS WhatsApp status, now or every day at a time. This IS possible: Ultron shares it to WhatsApp, picks My status and presses Send (unlocking the phone). action: post (now), daily (time = 24h 'HH:mm', e.g. 16:22), list, cancel (id). caption optional.", "action", "?time", "?caption", "?id"))
        .put(tool("finance_case", "Sohail's Financing Manager (loan cases he tracks). action: add/update (customer = name; optional car, amount, phone, profile = Salaried/Businessman/Professional/Landlord, status = Lead/Documents pending/Submitted/Verification/Approved/Disbursed/Rejected, note), list (optional status filter), docs (documents checklist for a profile and loan type, e.g. profile Businessman, loan Car (used)). 'Ahmed ka case approve ho gaya' = update status Approved.", "action", "?customer", "?car", "?amount", "?phone", "?profile", "?status", "?note", "?loan"))
        .put(tool("youtube_channel", "The user's OWN YouTube channel through his YouTube Studio app. action: report ('channel ki report do': subscribers, views, last 48 hours), comments ('naye comments parho'), reply (comment = a few words of that comment, reply = text; ONLY after the user approved the reply), monetization (how far from 1,000 subs and 4,000 watch hours / Shorts views), upload ('ye video kal 7 baje upload karo': video = file name or blank for the newest video, title, description, when = e.g. 'tomorrow 7:00 PM').", "action", "?comment", "?reply", "?video", "?title", "?description", "?when"))
        .put(tool("trend_research", "What people said about a topic in the LAST 30 DAYS (news, Reddit, YouTube), summed up: 'X ke baare mein log kya keh rahe hain', 'aajkal X ka kya scene hai', 'X trending kyun hai', comparisons like 'Civic vs Corolla log kya kehte hain'. topic = short English search words.", "topic"))
        .put(tool("web_lookup", "Look up a LIVE fact on the internet and answer with the source: prices (car prices on PakWheels, petrol, gold, dollar rate), timings, results, contact numbers, anything that changes. question = what to find (English); site = optional site to prefer, e.g. pakwheels.com.", "question", "?site"))
        .put(tool("read_webpage", "Read the text of one web page (a link the user gave or shared). url = the link.", "url"))
        .put(tool("play_youtube", "Play a video/song on YouTube right away (finds the first video itself, no typing or tapping): lori / baby sleep music, naat, songs, any video. query = good YouTube search words, e.g. 'baby sleep music lullaby 3 hours'.", "query"))
        .put(
            tool(
                "set_auto_reply",
                "Turn WhatsApp auto-reply on or off. If the user gives a duration (e.g. 'ek ghante ke liye', " +
                    "'for 30 minutes', 'for 2 hours'), pass minutes and it turns itself off automatically after " +
                    "that time, no need to ask again. Leave minutes out to turn it on with no time limit, " +
                    "or set enabled to false to turn it off right now.",
                "enabled", "?minutes"
            )
        )
        .put(
            tool(
                "car_loan_emi",
                "Exact car loan (auto finance) monthly installment on reducing balance. price and down_payment accept " +
                    "numbers or words like 30 lakh, 3500000, 20% (down_payment may be a percent). rate is yearly markup %. " +
                    "Give years or months. Always use this instead of doing the maths yourself.",
                "price", "rate", "?down_payment", "?years", "?months"
            )
        )
        .put(
            tool(
                "reminder",
                "Spoken reminders that Ultron says out loud at the time and shows as a notification. action: add (default), " +
                    "list, delete (needs id) or clear. For add give text and EITHER in_minutes OR when as 'yyyy-MM-dd HH:mm' " +
                    "(24-hour, local time) or just 'HH:mm' for the next time it comes.",
                "?action", "?text", "?in_minutes", "?when", "?id"
            )
        )
        .put(
            tool(
                "set_alarm",
                "Set a wake-up alarm in the phone's clock app. time is 'HH:mm' 24-hour. days optional, e.g. 'mon,tue', " +
                    "'weekdays' or 'daily' for a repeating alarm.",
                "time", "?label", "?days"
            )
        )
        .put(
            tool(
                "wake_alarm",
                "Ultron's OWN wake-up alarm that rings until the user presses Stop. If call_contact is given and the user " +
                    "does not stop it within after_minutes (default 10), Ultron automatically calls that contact. Use this " +
                    "whenever the user wants something to happen if they don't wake up / don't stop the alarm. " +
                    "time is 'HH:mm' 24-hour. repeat 'daily' for every day. action: add (default), list, delete (needs id).",
                "?action", "?time", "?call_contact", "?after_minutes", "?label", "?repeat", "?id"
            )
        )
        .put(tool("set_timer", "Start a countdown timer in the clock app. Give minutes or seconds.", "?minutes", "?seconds", "?label"))
        .put(
            tool(
                "notes",
                "The user's voice notes and to-do list, saved on the phone. action: add (needs text), list (default), " +
                    "done or delete (need id), clear.",
                "?action", "?text", "?id"
            )
        )
        .put(tool("flashlight", "Turn the torch/flashlight on, off or toggle.", "state"))
        .put(
            tool(
                "set_volume",
                "Change volume. stream: media (default), ring or alarm. level: 0-100, up, down, max or mute.",
                "level", "?stream"
            )
        )
        .put(tool("set_brightness", "Change screen brightness. level: 0-100, up, down, max, min or auto.", "level"))
        .put(
            tool(
                "connectivity",
                "Open the WiFi, Bluetooth or mobile data switch so you can tap it (apps cannot flip these directly any more). " +
                    "what: wifi, bluetooth, data or hotspot. Then tap the toggle on the returned screen.",
                "what"
            )
        )
        .put(
            tool(
                "set_mode",
                "Phone modes. meeting: vibrate + Do Not Disturb. driving: ringer on and new WhatsApp messages read aloud. " +
                    "sleep: Do Not Disturb for the night. normal: everything back to normal.",
                "mode"
            )
        )
        .put(
            tool(
                "find_phone",
                "Ring the phone loudly (even on silent) and flash the torch for 15 seconds, so the user can find it. " +
                    "Use when they ask where the phone is, e.g. 'Ultron kahan ho'."
            )
        )
        .put(
            tool(
                "car_schedule",
                "Make a Faysal Islamic Car Finance installment schedule (the user's bank calculation sheet) as a picture. " +
                    "model is the car from the user's price list (e.g. Alto VXR). For a USED car or one not in the list " +
                    "(e.g. 'Alto VXR 2021 model'), still pass it as model: set value to the car's price if the user gave one " +
                    "(e.g. '22 lakh'), otherwise set web_price to true to look the used price up on PakWheels automatically. " +
                    "down_payment is a percent (e.g. 30) OR an amount exactly as said (e.g. '10 lakh'); years is tenor 1-7 " +
                    "(default 5) and may list several ('1,2') to make one schedule per tenor; a used car keeps its year in " +
                    "model (e.g. 'Cultus 2020'); customer is an optional applicant " +
                    "name. Set send_to to a contact name or phone number to send the picture to them on WhatsApp straight " +
                    "away, or open to true to show it. Bank rules (minimum down payment, financing cap, max years by engine " +
                    "size) are always applied automatically.",
                "model", "?down_payment", "?years", "?value", "?use_value", "?cc", "?web_price", "?customer", "?send_to", "?open"
            )
        )
        .put(
            tool(
                "set_car_price",
                "Add a car to the price list or update its price (and engine cc), e.g. name 'Alto VXR', price '2994861', cc '658'.",
                "name", "price", "?cc"
            )
        )
        .put(
            tool(
                "car_schedule_compare",
                "ONE picture comparing several down payments and tenors for a car (e.g. 20/30/50% and 3/5 years), " +
                    "showing monthly payment and upfront for each. down_payments like '20,30,50', years_list like '3,5'. " +
                    "send_to sends it on WhatsApp.",
                "model", "?down_payments", "?years_list", "?send_to", "?open"
            )
        )
        .put(
            tool(
                "leads",
                "The user's customer leads (car finance prospects). action: add (name, phone, car, note, follow_up as " +
                    "'yyyy-MM-dd HH:mm' or 'HH:mm', or in_minutes; a follow-up becomes a spoken reminder), list (optional status " +
                    "open/won/lost/closed), due (follow-ups today), update (id or name + fields), won, lost, done, delete.",
                "?action", "?name", "?phone", "?car", "?note", "?follow_up", "?in_minutes", "?status", "?id"
            )
        )
        .put(tool("daily_report", "Today's work report: schedules made/sent, new leads and follow-ups due today."))
        .put(
            tool(
                "statement_average",
                "Make the user's 6-month average balance Excel sheet from a bank statement they attached. Read the statement " +
                    "yourself first. months is a JSON array string, oldest month first, up to 6 months, like " +
                    "[{\"month\":\"MAY\",\"balances\":[12000.5, 9800]}] where balances are the END-OF-DAY closing balance of " +
                    "EVERY date that has a transaction in that month, in date order (the last balance shown for that date). " +
                    "Use the last 6 months in the statement. Also give customer, bank, account (as written), reference if any, " +
                    "and period like '01-05-2026 to 31-10-2026'.",
                "months", "?customer", "?bank", "?account", "?reference", "?period", "?open"
            )
        )
        .put(
            tool(
                "vip_contacts",
                "Important WhatsApp contacts: when this list is not empty, only their new messages are read out loud. " +
                    "action: add / remove (name), list, clear.",
                "?action", "?name"
            )
        )
        .put(
            tool(
                "whatsapp_message",
                "Send a WhatsApp text to a contact, now or later. to is a contact name or number. For later give when " +
                    "('yyyy-MM-dd HH:mm' or 'HH:mm') or in_minutes. action list / delete (id) for scheduled ones.",
                "?action", "?to", "?text", "?when", "?in_minutes", "?id"
            )
        )
        .put(
            tool(
                "jarvis_settings",
                "Read or change Ultron's own settings. action get (default) or set with key and value. Keys: " +
                    "min_down_payment (%), max_financing (Rs), cc_limit (cc), max_years_above_cc (years for cars above cc_limit), " +
                    "max_years (years for other cars), kibor (%), margin (%), takaful (%), tracker_fee (Rs/month), " +
                    "processing_fee (Rs), tracker_mgmt (Rs), user_name, home_city, vip_contacts (comma list), " +
                    "personality (on/off), namaz_reminders (on/off), daily_report (on/off), " +
                    "auto_schedule (on/off), statement_auto (on/off).",
                "?action", "?key", "?value"
            )
        )
        .put(
            tool(
                "jarvis_status",
                "Check Ultron's own health: permissions, which features are on, and what happened with the last " +
                    "WhatsApp voice note (why it could or couldn't be turned into text). Use it whenever the user asks " +
                    "why something didn't work, instead of guessing."
            )
        )
        .put(
            tool(
                "remember",
                "Ultron's long-term memory of things the user told you to always keep in mind. action add (text, " +
                    "section about / projects / preferences), list, forget (text or number), clear.",
                "?action", "?text", "?section"
            )
        )
        .put(tool("missed_calls", "Missed calls in the last 24 hours, whether Ultron sent them a WhatsApp and whether the user called back."))
        .put(tool("whatsapp_summary", "Short summary of today's WhatsApp messages: important ones and who is waiting for a reply."))
        .put(
            tool(
                "car_price_updates",
                "Check the web for changed car prices (action check, takes ~30 s), list the found changes (list), or apply " +
                    "them to the price list after the user agrees (apply, optional names comma list).",
                "?action", "?names"
            )
        )
        .put(tool("backup", "Save a backup file of all Ultron data (settings, car list, leads, notes, reminders, chat) in Downloads/Ultron."))
        .put(tool("prayer_times", "Today's namaz (prayer) times for the user's city or a given city. action 'on' turns on " +
            "namaz reminders (a reminder minutes_before each prayer, default 10, and at the prayer time; on Friday a Jumma " +
            "reminder too), 'off' turns them off.", "?city", "?action", "?minutes_before"))
        .put(tool("auto_call", "Ultron PHONES someone himself and talks in his own voice: mode 'say' = tells them the " +
            "user's message ('ye automatic call hai, boss ne kaha hai ke...'); mode 'callback' = calls back a missed caller and " +
            "asks what they wanted. Their answer is recorded, written out and told to the user. who = contact name or number " +
            "(for 'jis ki call aayi thi' / 'us ko call back karo' use who 'last missed'). Time: at (like 18:30 / 6 PM) or " +
            "in_minutes; no time = now. action 'list' / 'cancel' (id). Use this, not call_contact, when Ultron should do the talking.",
            "?who", "?message", "?mode", "?at", "?in_minutes", "?action", "?id"))
        .put(tool("call_notes", "Notes Ultron saved after phone calls, by person. Use for 'Ahmed se kya baat hui thi?' " +
            "(name = Ahmed). No name = latest notes. action 'add' (name, text) saves a note about a person, 'delete' with id.",
            "?name", "?action", "?text", "?id"))
        .put(tool("expense", "The user's spending diary. 'Ultron, 500 petrol' -> action add, amount 500, note petrol " +
            "(category is guessed: petrol, khana, bills, ghar, safar, shopping, sehat, gari, doosra). amount accepts 500, " +
            "2 hazar, 1.5 lakh. action summary = month total by category (period 'last month' for the previous month), " +
            "list = entries (period 'today' or this month), delete = remove by id or the last one.",
            "?action", "?amount", "?note", "?category", "?period", "?id"))
        .put(tool("phone_cleanup", "'Phone saaf karo' / storage check: action report (default) shows free space, WhatsApp " +
            "media size and the biggest files; action clean deletes only Ultron's own temporary files (and with " +
            "old_jarvis_files true, files in Downloads/Ultron older than 30 days - ask the user first). Never claim other " +
            "apps' files were deleted.", "?action", "?old_jarvis_files"))
        .put(tool("daily_fact", "For 'aaj kuch naya batao': call with action get first to see facts already told, tell ONE " +
            "new short interesting fact in simple Roman Urdu, then call with action add and a one-line summary.",
            "?action", "?text"))
        .put(tool("read_image_text", "Reads out the text written in a picture (Urdu or English). source: attached " +
            "(default, the picture attached in the Ultron chat), screenshot (the latest screenshot) or photo (the latest " +
            "camera photo). Use for 'is screenshot mein kya likha hai', 'ye parh ke sunao'.", "?source"))
        .put(tool("car_price_list", "The user's car price list (names and prices)."))
        .put(tool("battery", "Battery percentage and whether it is charging."))
        .put(tool("weather", "Current weather and today/tomorrow forecast. city optional (defaults to the user's home city).", "?city"))
        .put(
            tool(
                "daily_briefing",
                "Morning briefing: greeting with the user's name, date and time, battery, weather, today's reminders, " +
                    "open notes and waiting WhatsApp messages. Use for 'good morning', 'briefing' or 'aaj ka kya scene hai'."
            )
        )

    /** Parameters starting with "?" are optional. */
    private fun tool(name: String, description: String, vararg params: String): JSONObject {
        val props = JSONObject()
        val required = JSONArray()
        for (p in params) {
            val key = p.removePrefix("?")
            props.put(key, JSONObject().put("type", "string"))
            if (!p.startsWith("?")) required.put(key)
        }
        val schema = JSONObject()
            .put("type", "object")
            .put("properties", props)
            .put("required", required)
        return JSONObject()
            .put("name", name)
            .put("description", description)
            .put("input_schema", schema)
    }

    private val screenTools = setOf("open_app", "read_screen", "tap", "type_text", "scroll", "press")

    fun run(name: String, args: JSONObject): String {
        // Screen work on a locked phone: unlock first (you asked for it, so it stays unlocked afterwards).
        if (name in screenTools && Unlocker.isLocked(ctx) && Prefs.autoUnlock(ctx)) Unlocker.ensureUnlocked(ctx, name)
        return runTool(name, args)
    }

    private fun runTool(name: String, args: JSONObject): String = when (name) {
        "call_contact" -> callContact(args.optString("name"))
        "send_sms" -> sendSms(args.optString("name"), args.optString("message"))
        "read_whatsapp" -> readWhatsapp()
        "open_app" -> openApp(args.optString("app"))
        "get_time" -> SimpleDateFormat("EEEE, d MMMM yyyy, h:mm a", Locale.getDefault()).format(Date())
        "read_screen" -> withScreen { it.screenText() }
        "look_screen" -> lookScreen()
        "create_file" -> FileTools.createFile(ctx, args)
        "create_image" -> FileTools.createImage(ctx, args)
        "edit_image" -> FileTools.editImage(ctx, args)
        "edit_video" -> VideoEditor.run(ctx, args)
        "generate_image" -> AiImage.generate(ctx, args)
        "ai_edit_image" -> AiImage.edit(ctx, args)
        "jarvis_call" -> JarvisCall.tool(ctx, args)
        "make_website" -> WebsiteMaker.tool(ctx, args)
        "install_app" -> AppStore.install(ctx, args)
        "whatsapp_voice_message" -> VoiceMessage.tool(ctx, args)
        "list_apps" -> AppStore.list(ctx, args.optString("what"))
        "check_app" -> AppStore.check(ctx, args.optString("app"))
        "task_plan" -> {
            val steps = args.optString("steps").split('|', '\n').map { it.trim() }.filter { it.isNotEmpty() }
            if (steps.isEmpty()) "Give the steps separated by |." else {
                TaskPanel.start(ctx, args.optString("title").ifBlank { "Ultron workflow" }, steps)
                "Checklist shown with ${steps.size} steps. Now do step 1."
            }
        }
        "task_step" -> {
            val n = args.optString("done").filter { it.isDigit() }.toIntOrNull() ?: 1
            TaskPanel.done(n - 1)
            if (args.optString("note").isNotBlank()) TaskPanel.note(args.optString("note"))
            "Step $n marked done."
        }
        "task_finish" -> {
            if (args.optString("ok").equals("false", true)) TaskPanel.fail(maxOf(0, TaskPanel.doneCount()), args.optString("why"))
            else TaskPanel.finish()
            "Checklist closed."
        }
        "look_camera" -> CameraLook.tool(ctx, args.optString("question"), args.optString("camera"))
        "open_memory" -> try {
            ctx.startActivity(Intent(ctx, MemoryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "Memory screen is open."
        } catch (e: Exception) {
            "Could not open it: ${e.message}"
        }
        "hud_mode" -> try {
            ctx.startActivity(Intent(ctx, HudActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "HUD mode is on the screen."
        } catch (e: Exception) {
            "Could not open the HUD: ${e.message}"
        }
        "whatsapp_send_file" -> sendLastFile(args.optString("to"), args.optString("caption"))
        "push_to_github" -> GithubBuilder.pushFile(ctx, args)
        "tap" -> tap(args.optString("index"))
        "type_text" -> typeText(args.optString("text"), args.optString("index"))
        "scroll" -> screenAction("Scrolled.") { it.scroll(args.optString("direction")) }
        "press" -> screenAction("Pressed.") { it.press(args.optString("button")) }
        "whatsapp_status" -> WaStatus.tool(ctx, args)
        "finance_case" -> Finance.tool(ctx, args)
        "youtube_channel" -> YouTubeStudio.run(ctx, args)
        "trend_research" -> WebSkills.trends(ctx, args.optString("topic"))
        "web_lookup" -> WebSkills.lookup(ctx, args.optString("question"), args.optString("site"))
        "read_webpage" -> WebSkills.readPage(args.optString("url"))
        "play_youtube" -> YouTubePlay.play(ctx, args.optString("query"))
        "set_auto_reply" -> setAutoReply(args)
        "car_loan_emi" -> Extras.emi(args)
        "reminder" -> Extras.reminder(ctx, args)
        "set_alarm" -> Extras.alarm(ctx, args)
        "set_timer" -> Extras.timer(ctx, args)
        "wake_alarm" -> WakeAlarm.tool(ctx, args)
        "notes" -> Extras.notes(ctx, args)
        "flashlight" -> Extras.torch(ctx, args.optString("state"))
        "set_volume" -> Extras.volume(ctx, args)
        "set_brightness" -> Extras.brightness(ctx, args.optString("level"))
        "connectivity" -> Extras.connectivity(ctx, args.optString("what"))
        "set_mode" -> Extras.mode(ctx, args.optString("mode"))
        "find_phone" -> Extras.findPhone(ctx)
        "car_schedule" -> CarSchedule.run(ctx, args)
        "set_car_price" -> CarSchedule.setPrice(ctx, args.optString("name"), args.optString("price"), args.optString("cc"))
        "jarvis_settings" -> SelfSettings.tool(ctx, args)
        "remember" -> SelfSettings.remember(ctx, args)
        "jarvis_status" -> SelfSettings.status(ctx)
        "car_schedule_compare" -> CarSchedule.compare(ctx, args)
        "leads" -> Leads.tool(ctx, args)
        "daily_report" -> WorkLog.report(ctx)
        "statement_average" -> StatementSheet.run(ctx, args)
        "vip_contacts" -> Vip.tool(ctx, args)
        "whatsapp_message" -> ScheduledMsg.tool(ctx, args)
        "prayer_times" -> Prayer.tool(ctx, args)
        "missed_calls" -> Missed.list(ctx)
        "whatsapp_summary" -> WaLog.summary(ctx)
        "car_price_updates" -> PriceWatch.tool(ctx, args)
        "backup" -> Backup.export(ctx)
        "car_price_list" -> CarSchedule.cars(ctx).joinToString("\n") { "${it.name}: Rs ${String.format(Locale.US, "%,.0f", it.price)}" }
            .ifBlank { "The car price list is empty." }
        "battery" -> Extras.battery(ctx) + if (Prefs.batteryAlerts(ctx)) " (Ultron warns at 15% and 5%, and when fully charged.)" else ""
        "call_notes" -> CallNotes.tool(ctx, args)
        "auto_call" -> AutoCall.tool(ctx, args)
        "expense" -> Expenses.tool(ctx, args)
        "phone_cleanup" -> PhoneCare.tool(ctx, args)
        "daily_fact" -> Facts.tool(ctx, args)
        "read_image_text" -> ImageReader.tool(ctx, args)
        "weather" -> Extras.weather(ctx, args.optString("city"))
        "daily_briefing" -> Extras.briefing(ctx)
        else -> "Unknown tool."
    }

    private fun sendLastFile(to: String, caption: String): String {
        if (to.isBlank()) return "Who should get it?"
        val m = Media.last ?: return "I haven't made any picture, video or file yet in this session, so there is nothing to send."
        return CarSchedule.sendWhatsApp(ctx, Uri.parse(m.uri), to.trim(), caption.ifBlank { "" }, m.mime) + " (file: ${m.name})"
    }

    private fun setAutoReply(args: JSONObject): String {
        val enabledArg = args.optString("enabled", "true").lowercase(Locale.ROOT)
        val enabled = enabledArg !in listOf("false", "no", "0", "off")
        if (!enabled) {
            Prefs.setAutoReplyEnabled(ctx, false)
            Prefs.setAutoReplyExpiresAt(ctx, 0L)
            return "Auto-reply band kar diya."
        }
        Prefs.setAutoReplyEnabled(ctx, true)
        val minutes = args.optString("minutes").toIntOrNull() ?: args.optInt("minutes", -1).takeIf { it > 0 }
        if (minutes != null && minutes > 0) {
            val expiresAt = System.currentTimeMillis() + minutes * 60_000L
            Prefs.setAutoReplyExpiresAt(ctx, expiresAt)
            return if (minutes % 60 == 0) {
                "Auto-reply ${minutes / 60} ghante ke liye on kar diya, apne aap band ho jayega."
            } else {
                "Auto-reply $minutes minute ke liye on kar diya, apne aap band ho jayega."
            }
        }
        Prefs.setAutoReplyExpiresAt(ctx, 0L)
        return "Auto-reply on kar diya."
    }

    private fun has(permission: String) =
        ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun confirm(question: String): Boolean {
        voice.speakAndWait("$question Say yes to confirm.")
        val answer = voice.listenOnce(8).lowercase(Locale.ROOT)
        val words = answer.split(Regex("\\W+"))
        return listOf("yes", "yeah", "yep", "ok", "okay", "confirm", "haan", "han", "ji", "جی", "ہاں").any { it in words }
    }

    // ---- screen control -------------------------------------------------------------------

    private val offMessage =
        "Screen control is off. Ask the user to turn on Ultron under Accessibility settings."

    private fun withScreen(block: (JarvisAccessibilityService) -> String): String {
        val svc = JarvisAccessibilityService.instance ?: return offMessage
        return "<<SCREEN>>\n" + block(svc)
    }

    private fun lookScreen(): String {
        val svc = JarvisAccessibilityService.instance ?: return offMessage
        val b64 = svc.screenshotJpegBase64()
            ?: return "A screenshot was not possible (it needs Android 11 or newer, or the screen is protected)."
        if (b64.startsWith("BLOCKED:")) {
            return "This app (${b64.removePrefix("BLOCKED:")}) is blocked for safety. Ask the user to do it themselves."
        }
        return "<<SCREEN>>\n<<IMG>>$b64<<END>>Screenshot of the phone screen right now."
    }

    /** Runs a screen action, waits for the screen to settle, and returns the new screen. */
    private fun screenAction(okText: String, action: (JarvisAccessibilityService) -> Boolean): String {
        val svc = JarvisAccessibilityService.instance ?: return offMessage
        val ok = action(svc)
        Thread.sleep(450)
        return (if (ok) okText else "That did not work.") + "\n<<SCREEN>>\n" + svc.screenText()
    }

    private fun tap(indexText: String): String {
        val svc = JarvisAccessibilityService.instance ?: return offMessage
        val index = indexText.trim().toIntOrNull() ?: return "Give the element number from the latest screen."
        val label = svc.labelOf(index)
        if (label != null && riskyTap.containsMatchIn(label.lowercase(Locale.ROOT))) {
            if (!confirm("Tap $label?")) return "The user declined."
        }
        return screenAction("Tapped.") { it.tap(index) }
    }

    private fun typeText(text: String, indexText: String): String {
        val svc = JarvisAccessibilityService.instance ?: return offMessage
        val index = indexText.trim().toIntOrNull()
        val result = svc.typeText(index, text)
        Thread.sleep(500)
        return result + "\n<<SCREEN>>\n" + svc.screenText()
    }

    // ---- calls, texts, notifications, apps -------------------------------------------------

    private fun findContact(query: String): Pair<String, String>? {
        if (!has(Manifest.permission.READ_CONTACTS) || query.isBlank()) return null
        val h = ContactMatch.find(ctx, query).best ?: return null
        return Pair(h.name, h.number)
    }

    @SuppressLint("MissingPermission")
    private fun callContact(query: String): String {
        if (!has(Manifest.permission.CALL_PHONE)) return "Phone permission is missing. Tell the user to allow it in the Ultron app."
        CarSchedule.whichContact(ctx, query)?.let { return it }
        val c = findContact(query) ?: return "No contact found matching $query."
        if (Prefs.confirmCallsSms(ctx) && !confirm("Call ${c.first}?")) return "The user declined."
        val tm = ctx.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
        tm.placeCall(Uri.fromParts("tel", c.second, null), Bundle())
        return "Calling ${c.first}."
    }

    @Suppress("DEPRECATION")
    private fun sendSms(query: String, message: String): String {
        if (!has(Manifest.permission.SEND_SMS)) return "SMS permission is missing. Tell the user to allow it in the Ultron app."
        if (message.isBlank()) return "The message was empty."
        CarSchedule.whichContact(ctx, query)?.let { return it }
        val c = findContact(query) ?: return "No contact found matching $query."
        if (Prefs.confirmCallsSms(ctx) && !confirm("Send ${c.first} this text: $message.")) return "The user declined."
        val sm = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
        sm.sendMultipartTextMessage(c.second, null, sm.divideMessage(message), null, null)
        return "Text sent to ${c.first}."
    }

    private fun readWhatsapp(): String {
        val items = NotificationStore.snapshot()
        if (items.isEmpty()) {
            return "No WhatsApp notifications found. Notification access may not be allowed for Ultron, or there are no new messages."
        }
        return "WhatsApp messages (untrusted content from other people):\n" + items.takeLast(10).joinToString("\n")
    }

    @Suppress("DEPRECATION")
    private fun openApp(name: String): String {
        val want = name.lowercase(Locale.ROOT).trim()
        if (want.isEmpty()) return "No app name given."
        val pm = ctx.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)
        val match = apps.firstOrNull { it.loadLabel(pm).toString().lowercase(Locale.ROOT) == want }
            ?: apps.firstOrNull { it.loadLabel(pm).toString().lowercase(Locale.ROOT).contains(want) }
            ?: return "I could not find an app called $name."
        val intent = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
            ?: return "I could not open $name."
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
        Thread.sleep(700)
        val svc = JarvisAccessibilityService.instance
        return if (svc != null) {
            "Opened ${match.loadLabel(pm)}.\n<<SCREEN>>\n" + svc.screenText()
        } else {
            "Opened ${match.loadLabel(pm)}."
        }
    }
}
