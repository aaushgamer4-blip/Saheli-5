package com.saheli.app

import android.accessibilityservice.AccessibilityService
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import android.view.KeyEvent
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Calendar

/** Text normaliser shared by command matching (handles Hindi/Hinglish spelling variants). */
object Txt {
    fun norm(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD).lowercase()
        .replace("\u093C", "")          // nukta
        .replace("\u0901", "\u0902")    // chandrabindu -> anusvara
        .replace(Regex("[^\\p{L}\\p{M}\\p{N} ]"), " ")
        .replace(Regex("\\s+"), " ").trim()

    fun words(vararg a: String): Set<String> = a.map { norm(it) }.toSet()
    fun has(t: String, p: String): Boolean = " $t ".contains(" $p ")
    fun any(t: String, s: Set<String>): Boolean = s.any { has(t, it) }
}

data class App(val label: String, val pkg: String)

/** Finds installed launcher apps by (fuzzy / Hindi) name. */
object Apps {
    private var cache: List<App> = emptyList()
    private var at = 0L

    private fun k(s: String) = Txt.norm(s).replace(" ", "")

    private val ALIAS: Map<String, String> = buildMap {
        fun a(key: String, vararg names: String) { names.forEach { put(k(it), key) } }
        a("youtube", "youtube", "यूट्यूब", "यूटूब", "यू ट्यूब", "utube", "you tube", "यूट्यब")
        a("whatsapp", "whatsapp", "व्हाट्सएप", "वाट्सएप", "व्हाट्सऐप", "वाट्सऐप", "व्हाट्स एप", "वॉट्सएप", "whats app")
        a("chrome", "chrome", "क्रोम", "ब्राउज़र", "browser")
        a("google", "google", "गूगल")
        a("gmail", "gmail", "जीमेल", "जी मेल")
        a("maps", "maps", "मैप्स", "मैप", "गूगल मैप्स", "google maps", "नक्शा")
        a("camera", "camera", "कैमरा")
        a("photos|gallery", "photos", "photo", "फोटो", "फोटोज", "गैलरी", "gallery")
        a("settings", "settings", "सेटिंग", "सेटिंग्स")
        a("facebook", "facebook", "फेसबुक")
        a("instagram", "instagram", "insta", "इंस्टाग्राम", "इंस्टा")
        a("telegram", "telegram", "टेलीग्राम")
        a("snapchat", "snapchat", "स्नैपचैट")
        a("spotify", "spotify", "स्पॉटिफाई", "स्पोटिफाई")
        a("netflix", "netflix", "नेटफ्लिक्स")
        a("amazon", "amazon", "अमेज़न", "अमेजन")
        a("flipkart", "flipkart", "फ्लिपकार्ट")
        a("phonepe", "phonepe", "phone pe", "फोनपे", "फोन पे")
        a("paytm", "paytm", "पेटीएम")
        a("google pay|gpay", "gpay", "google pay", "जीपे", "गूगल पे")
        a("calculator", "calculator", "कैलकुलेटर", "कैल्कुलेटर")
        a("clock|alarm", "clock", "alarm", "घड़ी", "क्लॉक", "अलार्म")
        a("calendar", "calendar", "कैलेंडर")
        a("messages|messaging", "messages", "message", "sms", "मैसेज", "मैसेजेस", "संदेश")
        a("phone|dialer", "phone", "dialer", "फोन", "डायलर")
        a("contacts", "contacts", "कॉन्टैक्ट", "कॉन्टैक्ट्स", "संपर्क")
        a("files|file manager", "files", "फाइल", "फाइल्स", "फाइल मैनेजर")
        a("play store", "play store", "प्ले स्टोर", "प्लेस्टोर")
        a("x|twitter", "twitter", "ट्विटर", "एक्स")
        a("linkedin", "linkedin", "लिंक्डइन")
        a("zoom", "zoom", "ज़ूम", "जूम")
        a("meet", "meet", "मीट")
        a("drive", "drive", "ड्राइव")
        a("keep|notes", "keep", "notes", "नोट्स", "कीप")
        a("music|spotify|youtube music", "music", "म्यूजिक", "गाना")
        a("hotstar", "hotstar", "हॉटस्टार")
        a("prime video", "prime video", "प्राइम वीडियो")
        a("zomato", "zomato", "ज़ोमैटो", "जोमैटो")
        a("swiggy", "swiggy", "स्विगी")
        a("uber", "uber", "उबर")
        a("ola", "ola", "ओला")
        a("meesho", "meesho", "मीशो")
        a("truecaller", "truecaller", "ट्रूकॉलर")
        a("sharechat", "sharechat", "शेयरचैट")
    }

    fun canonical(name: String): String? = ALIAS[k(name)]?.split("|")?.first()

    fun all(ctx: Context): List<App> {
        val now = System.currentTimeMillis()
        if (cache.isEmpty() || now - at > 60_000) {
            val pm = ctx.packageManager
            val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            cache = pm.queryIntentActivities(i, 0)
                .map { App(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
                .distinctBy { it.pkg }
            at = now
        }
        return cache
    }

    fun exact(ctx: Context, name: String): App? {
        val q = k(name)
        return all(ctx).firstOrNull { k(it.label) == q }
    }

    fun find(ctx: Context, name: String): App? {
        val apps = all(ctx)
        val q0 = k(name)
        if (q0.isEmpty()) return null
        val keys = (ALIAS[q0]?.split("|") ?: listOf(q0)).map { k(it) }
        for (key in keys) best(apps, key)?.let { return it }
        return null
    }

    private fun best(apps: List<App>, q: String): App? {
        var bestApp: App? = null
        var bestScore = 99
        for (a in apps) {
            val l = k(a.label)
            if (l.isEmpty()) continue
            val s = when {
                l == q -> 0
                q.length < 3 -> 99
                l.startsWith(q) -> 1
                l.contains(q) -> 2
                l.length >= 4 && q.contains(l) -> 3
                q.length >= 4 && lev(l, q) <= maxOf(1, q.length / 4) -> 4
                else -> 99
            }
            if (s < bestScore) { bestScore = s; bestApp = a }
        }
        return if (bestScore < 99) bestApp else null
    }

    private fun lev(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[b.length]
    }
}

/**
 * Local (on-device) voice commands. Returns the sentence Saheli should say, or null when the
 * utterance is not a command and should go to Gemini as normal conversation.
 */
object Actions {
    const val NEED_ACC = "फ़ोन कंट्रोल के लिए सेटिंग्स में सहेली का एक्सेसिबिलिटी चालू करो।"
    const val NEED_OVERLAY = "बैकग्राउंड में ऐप खोलने के लिए सेटिंग्स में, दूसरे ऐप्स के ऊपर दिखने की अनुमति चालू करो।"

    private val FILL = Txt.words(
        "do", "de", "dena", "karo", "kar", "kijiye", "kijiyega", "karna", "na", "please", "plz", "pls", "ji", "ek",
        "zara", "jara", "jaldi", "mujhe", "mere", "meri", "liye", "ke", "ka", "ki", "ko", "se", "app", "apps",
        "application", "aur", "phir", "abhi", "ab", "tum", "aap", "tu", "hai", "hain", "hoon", "to", "toh", "bhi",
        "yaar", "dijiye", "the", "a",
        "दो", "दे", "देना", "करो", "कर", "कीजिए", "करना", "ना", "प्लीज", "जी", "एक", "ज़रा", "जरा", "जल्दी",
        "मुझे", "मेरे", "मेरी", "लिए", "के", "का", "की", "को", "से", "ऐप", "एप", "एप्लीकेशन", "और", "फिर",
        "अभी", "अब", "तुम", "आप", "तू", "है", "हैं", "हूं", "तो", "भी", "यार", "दीजिए", "एप्प", "ऐप्प"
    )
    private val PART = Txt.words("par", "pe", "me", "mein", "mai", "में", "पर", "पे", "मे")
    private val STRICT_OPEN = Txt.words(
        "khol", "kholo", "kholna", "kholiye", "kholen", "open", "launch",
        "खोल", "खोलो", "खोलना", "खोलिए", "खोलें", "ओपन", "लॉन्च"
    )
    private val LOOSE_OPEN = STRICT_OPEN + Txt.words(
        "chalao", "chala", "chalu", "shuru", "start", "lagao", "laga", "bajao", "baja", "dikhao", "dikha", "play",
        "चलाओ", "चला", "चालू", "शुरू", "स्टार्ट", "लगाओ", "लगा", "बजाओ", "बजा", "दिखाओ", "दिखा", "प्ले"
    )
    private val SEARCH_V = Txt.words("search", "serch", "khojo", "dhundo", "dhoondo", "सर्च", "खोजो", "ढूंढो", "ढूंढ")
    private val CLICK_V = Txt.words(
        "click", "tap", "dabao", "dabana", "daba", "press", "select", "chuno", "chunna",
        "क्लिक", "टैप", "दबाओ", "दबा", "दबाना", "चुनो", "चुनना", "प्रेस"
    )
    private val TYPE_V = Txt.words("type", "likho", "likh", "लिखो", "लिख", "टाइप")

    private var torchOn = false

    fun handle(ctx: Context, raw: String): String? {
        val t = Txt.norm(raw)
        if (t.isEmpty()) return null
        val toks = t.split(" ")
        memory(ctx, t)?.let { return it }
        info(ctx, t)?.let { return it }
        device(ctx, t, raw)?.let { return it }
        screen(ctx, t, toks)?.let { return it }
        return apps(ctx, t, toks)
    }

    // ---------------------------------------------------------------- memory
    private val REMEMBER = listOf("yaad rakho", "yad rakho", "yaad rakhna", "याद रखो", "याद रखना", "याद रखिए", "remember", "note kar lo", "नोट कर लो").map { Txt.norm(it) }
    private val RECALL = Txt.words("kya yaad hai", "kya yaad rakha", "क्या याद है", "क्या याद रखा", "kya kya yaad hai")
    private val FORGET = Txt.words("sab bhula do", "sab bhool jao", "sab bhul jao", "सब भुला दो", "सब भूल जाओ", "yaadein mita do", "याद मिटा दो", "chat clear karo", "चैट क्लियर करो")

    private fun memory(ctx: Context, t: String): String? {
        if (Txt.any(t, FORGET)) {
            Mem.clearHistory(ctx); Mem.clearNotes(ctx)
            return "ठीक है, मैंने सब कुछ भुला दिया।"
        }
        if (Txt.any(t, RECALL)) {
            val n = Mem.notes(ctx)
            return if (n.isEmpty()) "अभी तुमने मुझे कुछ खास याद रखने को नहीं कहा।"
            else "मुझे ये याद है: " + n.takeLast(5).joinToString("। ")
        }
        for (p in REMEMBER) {
            val s = " $t "
            val idx = s.indexOf(" $p ")
            if (idx >= 0) {
                val before = s.substring(0, idx).trim()
                val after = s.substring(idx + p.length + 2).trim()
                val note = (before + " " + after).trim()
                if (note.isEmpty()) return "क्या याद रखूँ? बताओ।"
                Mem.addNote(ctx, note)
                return "ठीक है, मैंने याद रख लिया।"
            }
        }
        return null
    }

    // ---------------------------------------------------------------- time / date / battery
    private val TIME_Q = Txt.words("time kya hai", "time kya", "kitne baje", "टाइम क्या", "समय क्या", "कितने बजे", "abhi time", "अभी टाइम", "time batao", "टाइम बताओ", "kya time")
    private val DATE_Q = Txt.words("aaj ki tareekh", "आज की तारीख", "date kya", "तारीख क्या", "आज कौन सा दिन", "aaj kaun sa din", "aaj kya date")
    private val BAT_Q = Txt.words("battery kitni", "battery kitna", "बैटरी कितनी", "बैटरी कितना", "battery level", "बैटरी लेवल")
    private val DAYS = listOf("रविवार", "सोमवार", "मंगलवार", "बुधवार", "गुरुवार", "शुक्रवार", "शनिवार")
    private val MONTHS = listOf("जनवरी", "फ़रवरी", "मार्च", "अप्रैल", "मई", "जून", "जुलाई", "अगस्त", "सितंबर", "अक्टूबर", "नवंबर", "दिसंबर")

    private fun info(ctx: Context, t: String): String? {
        if (Txt.any(t, TIME_Q)) {
            val c = Calendar.getInstance()
            val h = c.get(Calendar.HOUR_OF_DAY)
            val m = c.get(Calendar.MINUTE)
            val h12 = if (h % 12 == 0) 12 else h % 12
            val part = when (h) { in 4..11 -> "सुबह"; in 12..15 -> "दोपहर"; in 16..19 -> "शाम"; else -> "रात" }
            return if (m == 0) "अभी $part के $h12 बजे हैं।" else "अभी $part के $h12 बजकर $m मिनट हुए हैं।"
        }
        if (Txt.any(t, DATE_Q)) {
            val c = Calendar.getInstance()
            return "आज ${DAYS[c.get(Calendar.DAY_OF_WEEK) - 1]} है, ${c.get(Calendar.DAY_OF_MONTH)} ${MONTHS[c.get(Calendar.MONTH)]} ${c.get(Calendar.YEAR)}।"
        }
        if (Txt.any(t, BAT_Q)) {
            val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            return "बैटरी ${bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)} प्रतिशत है।"
        }
        return null
    }

    // ---------------------------------------------------------------- device controls
    private val TORCH_W = Txt.words("torch", "tarch", "flashlight", "flash light", "टॉर्च", "टार्च", "फ्लैशलाइट", "फ्लैश लाइट")
    private val ON_W = Txt.words("on", "chalu", "jalao", "jala", "start", "kholo", "चालू", "जलाओ", "जला", "ऑन", "खोलो")
    private val OFF_W = Txt.words("off", "band", "bujhao", "bujha", "बंद", "बुझाओ", "बुझा", "ऑफ")
    private val VOL_W = Txt.words("volume", "वॉल्यूम", "awaz", "awaaz", "aawaz", "आवाज", "sound")
    private val UP_V = Txt.words("badhao", "badha", "tez", "zyada", "jyada", "up", "increase", "बढाओ", "बढा", "तेज", "ज्यादा", "अधिक")
    private val DOWN_V = Txt.words("kam", "ghatao", "ghata", "dheere", "down", "decrease", "घटाओ", "घटा", "कम", "धीरे")
    private val FULL_V = Txt.words("full", "max", "फुल", "मैक्स")
    private val MUTE_W = Txt.words("mute", "म्यूट")
    private val UNMUTE_W = Txt.words("unmute", "अनम्यूट")
    private val PAUSE_W = Txt.words("pause", "पॉज", "roko", "रोको")
    private val PLAY_WHOLE = Txt.words("play", "प्ले", "resume", "रिज्यूम", "play karo", "प्ले करो", "phir se chalao", "फिर से चलाओ", "chalu karo", "चालू करो")
    private val NEXT_SONG = Txt.words("agla gaana", "agla gana", "next song", "next gaana", "next track", "अगला गाना", "अगला गाने", "अगला गीत")
    private val PREV_SONG = Txt.words("pichla gaana", "pichla gana", "previous song", "previous track", "पिछला गाना", "पिछला गीत")
    private val CALL_W = Txt.words("call", "कॉल", "phone", "फोन", "dial", "डायल")
    private val WIFI_W = Txt.words("wifi", "wi fi", "वाईफाई", "वाई फाई", "वायफाय")
    private val BT_W = Txt.words("bluetooth", "ब्लूटूथ")

    private fun digits(s: String): String =
        s.mapNotNull { c -> Character.digit(c, 10).takeIf { it >= 0 } }.joinToString("")

    private fun canLaunch(ctx: Context) = Bus.visible || Settings.canDrawOverlays(ctx)

    private fun start(ctx: Context, i: Intent): Boolean = try {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
        true
    } catch (_: Exception) { false }

    private fun mediaKey(ctx: Context, code: Int) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun setTorch(ctx: Context, on: Boolean): Boolean = try {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
        if (id == null) false else { cm.setTorchMode(id, on); torchOn = on; true }
    } catch (_: Exception) { false }

    private fun device(ctx: Context, t: String, raw: String): String? {
        // torch
        if (Txt.any(t, TORCH_W)) {
            val on = when { Txt.any(t, OFF_W) -> false; Txt.any(t, ON_W) -> true; else -> !torchOn }
            return if (setTorch(ctx, on)) (if (on) "टॉर्च चालू कर दी।" else "टॉर्च बंद कर दी।") else "इस फ़ोन में टॉर्च नहीं चल पाई।"
        }
        // volume
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val fl = AudioManager.FLAG_SHOW_UI
        if (Txt.any(t, UNMUTE_W)) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, fl); return "आवाज़ वापस चालू कर दी।" }
        if (Txt.any(t, MUTE_W)) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, fl); return "आवाज़ म्यूट कर दी।" }
        if (Txt.any(t, VOL_W)) {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val d = digits(raw)
            when {
                Txt.any(t, FULL_V) -> { am.setStreamVolume(AudioManager.STREAM_MUSIC, max, fl); return "आवाज़ फुल कर दी।" }
                d.length in 1..3 -> {
                    val p = d.toInt().coerceIn(0, 100)
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, (max * p / 100), fl)
                    return "आवाज़ $p प्रतिशत कर दी।"
                }
                Txt.any(t, UP_V) -> { repeat(2) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, fl) }; return "आवाज़ बढ़ा दी।" }
                Txt.any(t, DOWN_V) -> { repeat(2) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, fl) }; return "आवाज़ कम कर दी।" }
            }
        }
        // media
        if (Txt.any(t, NEXT_SONG)) { mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_NEXT); return "अगला गाना।" }
        if (Txt.any(t, PREV_SONG)) { mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PREVIOUS); return "पिछला गाना।" }
        if (Txt.any(t, PAUSE_W)) { mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PAUSE); return "रोक दिया।" }
        if (t in PLAY_WHOLE) { mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PLAY); return "चला दिया।" }
        // dial a spoken number (user presses the green call button themselves)
        val d = digits(raw)
        if (d.length in 7..13 && Txt.any(t, CALL_W)) {
            if (!canLaunch(ctx)) return NEED_OVERLAY
            return if (start(ctx, Intent(Intent.ACTION_DIAL, Uri.parse("tel:$d")))) "डायलर में नंबर लगा दिया है, कॉल का बटन दबा दो।" else "डायलर नहीं खुल पाया।"
        }
        // wifi / bluetooth panels (Android doesn't let apps flip these directly)
        val panel = when {
            Txt.any(t, WIFI_W) -> Settings.ACTION_WIFI_SETTINGS to "वाईफ़ाई"
            Txt.any(t, BT_W) -> Settings.ACTION_BLUETOOTH_SETTINGS to "ब्लूटूथ"
            else -> null
        }
        if (panel != null && (toksHaveOpenOrToggle(t))) {
            if (!canLaunch(ctx)) return NEED_OVERLAY
            return if (start(ctx, Intent(panel.first))) "${panel.second} की सेटिंग खोल दी है, यहाँ से चालू या बंद कर लो।" else null
        }
        return null
    }

    private fun toksHaveOpenOrToggle(t: String) =
        Txt.any(t, LOOSE_OPEN) || Txt.any(t, ON_W) || Txt.any(t, OFF_W) || Txt.any(t, Txt.words("settings", "सेटिंग"))

    // ---------------------------------------------------------------- on-screen control (accessibility)
    private val BACK_P = Txt.words("peeche jao", "piche jao", "pichhe jao", "wapas jao", "back jao", "back karo", "go back", "पीछे जाओ", "वापस जाओ", "बैक करो", "बैक जाओ")
    private val BACK_W = Txt.words("back", "बैक", "पीछे")
    private val HOME_P = Txt.words("home screen", "homescreen", "home jao", "home par jao", "होम स्क्रीन", "होम जाओ", "होम पर जाओ")
    private val HOME_W = Txt.words("home", "होम")
    private val RECENT_P = Txt.words("recent apps", "recents", "recent", "रीसेंट", "रिसेंट", "रीसेंट्स")
    private val NOTIF_W = Txt.words("notification", "notifications", "नोटिफिकेशन", "नोटिफिकेशंस")
    private val NOTIF_V = Txt.words("dikhao", "kholo", "dekho", "neeche", "दिखाओ", "खोलो", "देखो", "नीचे")
    private val QUICK_P = Txt.words("quick settings", "क्विक सेटिंग", "क्विक सेटिंग्स")
    private val LOCK_P = Txt.words("lock karo", "lock kar do", "phone lock", "screen lock", "लॉक करो", "लॉक कर दो", "फोन लॉक", "स्क्रीन लॉक")
    private val SHOT_P = Txt.words("screenshot", "screen shot", "स्क्रीनशॉट", "स्क्रीन शॉट")
    private val SCROLL_W = Txt.words("scroll", "स्क्रॉल", "स्क्रोल")
    private val SWIPE_W = Txt.words("swipe", "स्वाइप")
    private val UP_W = Txt.words("up", "upar", "uper", "ऊपर", "उपर")
    private val DOWN_W = Txt.words("down", "neeche", "niche", "नीचे")
    private val LEFT_W = Txt.words("left", "baen", "बाएं", "बायें")
    private val RIGHT_W = Txt.words("right", "daen", "दाएं", "दायें")
    private val NEXT_V = Txt.words("agla video", "next video", "next reel", "next short", "agli reel", "अगला वीडियो", "नेक्स्ट वीडियो", "अगली रील", "नेक्स्ट रील", "अगला शॉर्ट")
    private val PREV_V = Txt.words("pichla video", "previous video", "previous reel", "pichli reel", "पिछला वीडियो", "पिछली रील")

    private fun global(code: Int, ok: String): String {
        val a = AccService.inst ?: return NEED_ACC
        return if (a.performGlobalAction(code)) ok else "ये अभी नहीं हो पाया।"
    }

    private fun screen(ctx: Context, t: String, toks: List<String>): String? {
        if (Txt.any(t, BACK_P) || t in BACK_W) return global(AccessibilityService.GLOBAL_ACTION_BACK, "पीछे आ गई।")
        if (Txt.any(t, HOME_P) || t in HOME_W) return global(AccessibilityService.GLOBAL_ACTION_HOME, "होम स्क्रीन पर आ गई।")
        if (Txt.any(t, RECENT_P)) return global(AccessibilityService.GLOBAL_ACTION_RECENTS, "रीसेंट ऐप्स खोल दिए।")
        if (Txt.any(t, QUICK_P)) return global(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS, "क्विक सेटिंग्स खोल दी।")
        if (Txt.any(t, NOTIF_W) && Txt.any(t, NOTIF_V)) return global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "नोटिफिकेशन खोल दिए।")
        if (Txt.any(t, LOCK_P)) {
            if (Build.VERSION.SDK_INT < 28) return "इस फ़ोन में ये सुविधा नहीं है।"
            return global(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN, "फ़ोन लॉक कर रही हूँ।")
        }
        if (Txt.any(t, SHOT_P)) {
            if (Build.VERSION.SDK_INT < 28) return "इस फ़ोन में ये सुविधा नहीं है।"
            return global(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT, "स्क्रीनशॉट ले लिया।")
        }

        // scroll / swipe / next-previous video
        val swipeDir: String? = when {
            Txt.any(t, NEXT_V) -> "up"
            Txt.any(t, PREV_V) -> "down"
            Txt.any(t, SCROLL_W) -> if (Txt.any(t, UP_W)) "down" else "up"
            Txt.any(t, SWIPE_W) -> when {
                Txt.any(t, LEFT_W) -> "left"
                Txt.any(t, RIGHT_W) -> "right"
                Txt.any(t, DOWN_W) -> "down"
                else -> "up"
            }
            else -> null
        }
        if (swipeDir != null) {
            val a = AccService.inst ?: return NEED_ACC
            return if (a.swipe(swipeDir)) "ठीक है।" else "ये नहीं हो पाया।"
        }

        // type into the focused box
        val tv = toks.indexOfFirst { it in TYPE_V }
        if (tv >= 0) {
            val text = toks.drop(tv + 1).filter { it !in FILL }.joinToString(" ")
            val a = AccService.inst
            if (text.isNotEmpty() && a != null && a.typeText(text)) return "लिख दिया।"
            return null // not in a text box -> treat as normal conversation
        }

        // tap something visible on the screen
        if (toks.any { it in CLICK_V } && toks.size <= 7) {
            val target = toks.filter { it !in CLICK_V && it !in FILL && it !in PART }.joinToString(" ")
            if (target.isNotEmpty()) {
                val a = AccService.inst ?: return NEED_ACC
                return if (a.clickText(target)) "ठीक है, $target दबा दिया।" else "$target स्क्रीन पर नहीं दिख रहा।"
            }
        }
        return null
    }

    // ---------------------------------------------------------------- apps / search
    private fun ytQuery(nt: List<String>): String? {
        val one = Apps.canonical(nt[0])
        val two = if (nt.size > 1) Apps.canonical(nt[0] + nt[1]) else null
        return when {
            two == "youtube" -> nt.drop(2).joinToString(" ")
            one == "youtube" -> nt.drop(1).joinToString(" ")
            else -> null
        }
    }

    private fun apps(ctx: Context, t: String, toks: List<String>): String? {
        val hasStrict = toks.any { it in STRICT_OPEN }
        val hasLoose = toks.any { it in LOOSE_OPEN }
        val hasSearch = toks.any { it in SEARCH_V }
        if (!hasLoose && !hasSearch) return null
        val nt = toks.filter { it !in LOOSE_OPEN && it !in SEARCH_V && it !in FILL && it !in PART }
        if (nt.isEmpty()) return null

        // "YouTube par <something> chalao" -> search inside YouTube
        val yq = ytQuery(nt)
        if (yq != null && yq.isNotBlank() && Apps.exact(ctx, nt.joinToString(" ")) == null) {
            if (!canLaunch(ctx)) return NEED_OVERLAY
            val enc = URLEncoder.encode(yq, "UTF-8")
            val ok = start(ctx, Intent(Intent.ACTION_SEARCH).setPackage("com.google.android.youtube").putExtra("query", yq)) ||
                start(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$enc")))
            return if (ok) "यूट्यूब पर $yq खोज रही हूँ।" else "यूट्यूब नहीं खुल पाया।"
        }

        // "<something> search karo" -> web search
        if (hasSearch) {
            val q = nt.filter { it != Txt.norm("google") && it != Txt.norm("गूगल") }.joinToString(" ")
            if (q.isNotBlank()) {
                if (!canLaunch(ctx)) return NEED_OVERLAY
                val enc = URLEncoder.encode(q, "UTF-8")
                val ok = start(ctx, Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, q)) ||
                    start(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$enc")))
                return if (ok) "$q सर्च कर रही हूँ।" else "सर्च नहीं खुल पाया।"
            }
        }

        // open an app
        val name = nt.joinToString(" ")
        val app = Apps.find(ctx, name)
        if (app == null) {
            return if (hasStrict && nt.size <= 3) "मुझे $name नाम का ऐप नहीं मिला।" else null
        }
        if (!canLaunch(ctx)) return NEED_OVERLAY
        val i = ctx.packageManager.getLaunchIntentForPackage(app.pkg) ?: return "${app.label} नहीं खुल पाया।"
        return if (start(ctx, i)) "${app.label} खोल रही हूँ।" else "${app.label} नहीं खुल पाया।"
    }
}
