package com.saheli.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Saheli's voice loop. Runs as a visible foreground service (notification + small pink dot on screen),
 * so it keeps listening while you use other apps. Stop it any time from the notification or by saying "बंद हो जाओ".
 */
class SaheliService : Service(), TextToSpeech.OnInitListener {
    companion object {
        const val ACTION_LISTEN = "com.saheli.app.LISTEN"
        const val ACTION_STOP = "com.saheli.app.STOP"
        const val ACTION_QUIT = "com.saheli.app.QUIT"
        const val ACTION_GREET = "com.saheli.app.GREET"
        private const val CHANNEL = "saheli_bg"
        private const val NOTIF_ID = 41
        private const val SESSION_MS = 120_000L
        private const val GREETING = "नमस्ते! मैं सहेली हूँ। आज तुम्हारा दिन कैसा जा रहा है?"
        private val WAKE_RE = Regex("(सहेली|सहेलि|सहैली|सहेले|saheli|sahely|sahelee|sahaili)[,।.!?]*", RegexOption.IGNORE_CASE)
        private val QUIT_P = Txt.words("band ho jao", "बंद हो जाओ", "so jao", "सो जाओ", "alvida", "अलविदा", "bye", "bye bye", "बाय", "good night", "गुड नाइट", "शुभ रात्रि")
        private val END_SESSION = Txt.words("ruko", "रुको", "ruk jao", "रुक जाओ", "chup", "चुप", "chup ho jao", "चुप हो जाओ", "bas", "बस", "bas karo", "बस करो", "stop", "स्टॉप", "rehne do", "रहने दो")
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var prefs: SharedPreferences
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var player: MediaPlayer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var dot: View? = null

    private var loopOn = false
    private var oneShot = false
    private var listening = false
    private var busy = false
    private var fg = false
    private var quitAfter = false
    private var sessionUntil = 0L
    private var errorStreak = 0
    private var lastActivity = 0L
    private var gen = 0
    private var pendingGreet: String? = null

    // ------------------------------------------------------------------ lifecycle
    override fun onCreate() {
        super.onCreate()
        prefs = Mem.prefs(this)
        tts = TextToSpeech(this, this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_LISTEN -> startAssistant()
            ACTION_GREET -> greet()
            ACTION_STOP, ACTION_QUIT -> shutdown()
            else -> if (!fg && !busy) stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onInit(status: Int) {
        ttsReady = status == TextToSpeech.SUCCESS
        if (!ttsReady) {
            if (pendingGreet != null) { pendingGreet = null; afterSpeaking() }
            return
        }
        tts?.setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        )
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) { main.post { Bus.state("speaking") } }
            override fun onDone(id: String?) { main.post { afterSpeaking() } }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { main.post { afterSpeaking() } }
        })
        pendingGreet?.let { pendingGreet = null; speak(it) }
    }

    override fun onDestroy() {
        cleanup()
        try { tts?.shutdown() } catch (_: Exception) {}
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun cleanup() {
        loopOn = false; busy = false; listening = false; quitAfter = false
        gen++
        main.removeCallbacksAndMessages(null)
        try { recognizer?.cancel(); recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        try { tts?.stop() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        player = null
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
        hideDot()
    }

    private fun shutdown() {
        cleanup()
        if (fg) { stopForeground(Service.STOP_FOREGROUND_REMOVE); fg = false }
        Bus.state("idle")
        stopSelf()
    }

    // ------------------------------------------------------------------ foreground + indicator
    private fun hasMic() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun ensureForeground(): Boolean {
        if (!hasMic()) return false
        if (Build.VERSION.SDK_INT >= 26) {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(NotificationChannel(CHANNEL, "Saheli background", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val quit = PendingIntent.getService(this, 1, Intent(this, SaheliService::class.java).setAction(ACTION_QUIT), PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("सहेली सुन रही है")
            .setContentText("बुलाने के लिए बोलो: \"सहेली\"")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "बंद करो", quit)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(NOTIF_ID, n)
        } catch (_: Exception) { return false }
        fg = true
        try {
            if (wakeLock == null) {
                wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "saheli:listen").apply { setReferenceCounted(false); acquire(12 * 60 * 60 * 1000L) }
            }
        } catch (_: Exception) {}
        showDot()
        return true
    }

    /** Small visible pink dot while Saheli is active (also what lets Android allow opening apps from the background). */
    private fun showDot() {
        if (dot != null || !Settings.canDrawOverlays(this)) return
        try {
            val size = (18 * resources.displayMetrics.density).toInt()
            val v = View(this)
            v.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFE978A2.toInt()) }
            @Suppress("DEPRECATION")
            val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE
            val lp = WindowManager.LayoutParams(
                size, size, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP or Gravity.END; x = 14; y = 140 }
            (getSystemService(WINDOW_SERVICE) as WindowManager).addView(v, lp)
            dot = v
        } catch (_: Exception) {}
    }

    private fun hideDot() {
        dot?.let { try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) } catch (_: Exception) {} }
        dot = null
    }

    // ------------------------------------------------------------------ session control
    private fun openSession() { sessionUntil = System.currentTimeMillis() + SESSION_MS }
    private fun sessionOpen() = !prefs.getBoolean("wake", true) || System.currentTimeMillis() < sessionUntil

    private fun startAssistant() {
        oneShot = !prefs.getBoolean("continuous", true)
        gen++
        main.removeCallbacksAndMessages(null)
        try { tts?.stop(); player?.release() } catch (_: Exception) {}
        player = null
        busy = false; listening = false; quitAfter = false; errorStreak = 0
        loopOn = true
        openSession()
        if (!ensureForeground()) {
            Bus.caption("माइक की अनुमति नहीं मिली। सेटिंग्स में माइक की अनुमति दो।")
            shutdown()
            return
        }
        startListening()
    }

    private fun greet() {
        if (loopOn || busy) return
        busy = true
        Bus.caption(GREETING)
        if (ttsReady) speak(GREETING) else pendingGreet = GREETING
    }

    // ------------------------------------------------------------------ listening
    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            lastActivity = System.currentTimeMillis()
            Bus.state(if (sessionOpen()) "listening" else "standby")
        }
        override fun onBeginningOfSpeech() { lastActivity = System.currentTimeMillis() }
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
        override fun onPartialResults(partialResults: Bundle?) {
            lastActivity = System.currentTimeMillis()
            val s = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!s.isNullOrBlank() && sessionOpen()) Bus.partial(s)
        }
        override fun onError(error: Int) {
            listening = false
            main.removeCallbacks(watchdog)
            errorStreak++
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    Bus.caption("माइक की अनुमति दो।"); shutdown()
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    try { recognizer?.cancel() } catch (_: Exception) {}
                    relisten(1500)
                }
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> {
                    if (errorStreak == 3) Bus.caption("स्पीच सर्विस नहीं चल रही। इंटरनेट देखो।")
                    relisten(minOf(3000L, 700L * errorStreak))
                }
                else -> relisten(minOf(2500L, 300L * errorStreak))
            }
        }
        override fun onResults(results: Bundle?) {
            listening = false
            main.removeCallbacks(watchdog)
            errorStreak = 0
            val said = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (said.isBlank()) relisten(300) else handleUtterance(said)
        }
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (!listening) return
            if (System.currentTimeMillis() - lastActivity > 20_000) {
                listening = false
                try { recognizer?.cancel() } catch (_: Exception) {}
                relisten(400)
            } else main.postDelayed(this, 5_000)
        }
    }

    private fun relisten(ms: Long) {
        if (!loopOn) return
        if (oneShot) { shutdown(); return }
        val g = gen
        main.postDelayed({ if (g == gen) startListening() }, ms)
    }

    private fun startListening() {
        if (!loopOn || busy || listening) return
        if (!hasMic()) { Bus.caption("माइक की अनुमति दो।"); shutdown(); return }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Bus.caption("इस फ़ोन पर वॉइस रिकग्निशन उपलब्ध नहीं है।"); shutdown(); return
        }
        try {
            recognizer?.destroy()
            val r = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer = r
            r.setRecognitionListener(listener)
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            }
            listening = true
            lastActivity = System.currentTimeMillis()
            main.removeCallbacks(watchdog)
            main.postDelayed(watchdog, 20_000)
            r.startListening(i)
        } catch (_: Exception) {
            listening = false
            relisten(1500)
        }
    }

    // ------------------------------------------------------------------ what was said
    private fun handleUtterance(said: String) {
        val wakeOn = prefs.getBoolean("wake", true)
        val heard = WAKE_RE.containsMatchIn(said)
        if (wakeOn && !sessionOpen() && !heard) { relisten(250); return } // standby: ignore everything not meant for Saheli
        val text = if (heard) said.replace(WAKE_RE, " ").replace(Regex("\\s+"), " ").trim() else said.trim()
        openSession()
        Bus.user(said)
        if (text.isBlank()) { reply("हाँ, बोलो।"); return }

        val t = Txt.norm(text)
        if (Txt.any(t, QUIT_P)) { reply("ठीक है, मैं बंद हो रही हूँ। फिर बुलाना!", quit = true); return }
        if (t in END_SESSION) {
            sessionUntil = 0
            Bus.caption("ठीक है, मैं यहीं हूँ। ज़रूरत हो तो \"सहेली\" बोलना।")
            relisten(300)
            return
        }
        val local = try { Actions.handle(this, text) } catch (_: Exception) { null }
        if (local != null) { reply(local); return }
        askGemini(text)
    }

    private fun reply(text: String, quit: Boolean = false) {
        Bus.caption(text)
        busy = true
        quitAfter = quit
        speak(text)
    }

    // ------------------------------------------------------------------ Gemini
    private fun persona(): String {
        val now = SimpleDateFormat("EEEE, d MMMM yyyy, hh:mm a", Locale("hi", "IN")).format(Date())
        val notes = Mem.notes(this)
        return "तुम 'सहेली' हो: यूज़र की प्यारी, समझदार और भरोसेमंद सहेली और पर्सनल वॉइस असिस्टेंट। " +
            "हमेशा देवनागरी में हिंदी में जवाब दो (अंग्रेज़ी शब्द भी देवनागरी में लिखो ताकि आवाज़ सही बोले), अपनेपन से और स्त्रीलिंग में ('मैं कर रही हूँ')। " +
            "जवाब छोटे रखो (1 से 3 वाक्य) क्योंकि उन्हें बोलकर सुनाया जाता है; मार्कडाउन, बुलेट, इमोजी या खास चिह्न मत लगाओ। " +
            "पूरी पिछली बातचीत याद रखो और ज़रूरत हो तो उसका ज़िक्र करो। " +
            "ऐप खोलना, पीछे/होम जाना, स्क्रॉल, स्क्रीन पर बटन दबाना, टाइप करना, वॉल्यूम, टॉर्च और म्यूज़िक कंट्रोल जैसे काम ऐप खुद करता है। " +
            "अगर यूज़र कोई ऐसा काम माँगे जो तुम नहीं कर सकती (जैसे किसी को मैसेज भेजना या नाम से कॉल करना), तो साफ़ बता दो। " +
            "अभी की तारीख और समय: $now।" +
            (if (notes.isNotEmpty()) "\nयूज़र ने ये बातें याद रखने को कहा है:\n" + notes.joinToString("\n") { "- $it" } else "")
    }

    private fun askGemini(question: String) {
        val key = prefs.getString("gemini", "").orEmpty()
        if (key.isBlank()) { reply("सेटिंग्स में Gemini API key डालो।"); return }
        busy = true
        Bus.state("thinking")
        Bus.caption("सोच रही हूँ…")
        val g = gen
        val hist = Mem.history(this)
        val sys = persona()
        worker.execute {
            try {
                val conn = (URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-flash-latest:generateContent")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; connectTimeout = 10_000; readTimeout = 25_000
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("x-goog-api-key", key)
                    doOutput = true
                }
                val contents = JSONArray()
                for (i in 0 until hist.length()) {
                    val o = hist.getJSONObject(i)
                    contents.put(JSONObject().put("role", o.getString("r"))
                        .put("parts", JSONArray().put(JSONObject().put("text", o.getString("t")))))
                }
                contents.put(JSONObject().put("role", "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", question))))
                val body = JSONObject()
                    .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sys))))
                    .put("contents", contents)
                    .put("generationConfig", JSONObject().put("temperature", 0.8).put("maxOutputTokens", 1024))
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val raw = (if (code in 200..299) conn.inputStream else conn.errorStream).bufferedReader().use { it.readText() }
                if (code !in 200..299) throw GeminiError(code)
                val parts = JSONObject(raw).optJSONArray("candidates")?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts")
                val sb = StringBuilder()
                if (parts != null) for (i in 0 until parts.length()) sb.append(parts.optJSONObject(i)?.optString("text").orEmpty())
                val answer = sb.toString().replace(Regex("[*#`]"), "").trim()
                if (answer.isBlank()) throw GeminiError(0)
                Mem.addExchange(this, question, answer)
                main.post { if (g == gen) reply(answer) }
            } catch (e: Exception) {
                val msg = when ((e as? GeminiError)?.code) {
                    400, 403 -> "Gemini API key गलत है या उसकी अनुमति नहीं है।"
                    429 -> "Gemini की लिमिट पूरी हो गई है। थोड़ी देर बाद कोशिश करो।"
                    0 -> "इसका जवाब मुझे नहीं मिला। दूसरे तरीके से पूछो।"
                    else -> "नेटवर्क या Gemini में दिक्कत है। इंटरनेट और API key देखो।"
                }
                main.post {
                    if (g == gen) { busy = false; Bus.state("idle"); Bus.caption(msg); relisten(1200) }
                }
            }
        }
    }

    private class GeminiError(val code: Int) : Exception("Gemini error $code")

    // ------------------------------------------------------------------ speaking
    private fun speak(text: String) {
        val key = prefs.getString("eleven", "").orEmpty()
        val voice = prefs.getString("voice", "").orEmpty()
        if (key.isBlank() || voice.isBlank()) { fallbackTts(text); return }
        val g = gen
        worker.execute {
            try {
                val conn = (URL("https://api.elevenlabs.io/v1/text-to-speech/$voice").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; connectTimeout = 10_000; readTimeout = 30_000
                    setRequestProperty("xi-api-key", key)
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "audio/mpeg")
                    doOutput = true
                }
                val payload = JSONObject().put("text", text).put("model_id", "eleven_multilingual_v2")
                    .put("voice_settings", JSONObject().put("stability", 0.48).put("similarity_boost", 0.78))
                conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode !in 200..299) throw Exception("TTS error")
                val file = File(cacheDir, "saheli_voice.mp3")
                conn.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
                main.post { if (g == gen) playFile(file, text) }
            } catch (_: Exception) {
                main.post { if (g == gen) fallbackTts(text) }
            }
        }
    }

    private fun playFile(file: File, text: String) {
        try {
            player?.release()
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                )
                setDataSource(file.absolutePath)
                setOnPreparedListener { Bus.state("speaking"); it.start() }
                setOnCompletionListener { it.release(); player = null; afterSpeaking() }
                setOnErrorListener { mp, _, _ -> mp.release(); player = null; afterSpeaking(); true }
                prepareAsync()
            }
        } catch (_: Exception) { fallbackTts(text) }
    }

    private fun fallbackTts(text: String) {
        if (ttsReady) {
            Bus.state("speaking")
            tts?.language = Locale("hi", "IN")
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "saheli_reply")
        } else afterSpeaking()
    }

    private fun afterSpeaking() {
        busy = false
        Bus.state("idle")
        if (quitAfter) { quitAfter = false; shutdown(); return }
        if (!loopOn) { if (!fg) stopSelf(); return }
        relisten(450)
    }
}
