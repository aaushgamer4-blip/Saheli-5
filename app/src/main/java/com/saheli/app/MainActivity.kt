package com.saheli.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var prefs: SharedPreferences
    private var pageReady = false
    private var pendingListen = false
    private var greetingSent = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Mem.prefs(this)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) { pageReady = true; syncUi() }
            // The page only ever needs its own local file and the Three.js CDN module; never navigate elsewhere.
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true
        }
        web.addJavascriptInterface(Bridge(), "Android")
        Bus.runJs = { js -> runOnUiThread { if (pageReady) web.evaluateJavascript(js, null) } }
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")
        askPermissions()
    }

    override fun onResume() { super.onResume(); Bus.visible = true; syncUi() }
    override fun onPause() { Bus.visible = false; super.onPause() }
    override fun onDestroy() { Bus.runJs = null; super.onDestroy() }

    private fun syncUi() {
        Bus.state(Bus.lastState)
        if (Bus.lastCaption.isNotEmpty()) Bus.caption(Bus.lastCaption)
    }

    private fun hasMic() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun askPermissions() {
        val need = mutableListOf<String>()
        if (!hasMic()) need.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (need.isNotEmpty()) ActivityCompat.requestPermissions(this, need.toTypedArray(), 71)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (pendingListen && hasMic()) { pendingListen = false; svc(SaheliService.ACTION_LISTEN, true) }
    }

    private fun svc(action: String, foreground: Boolean = false) {
        val i = Intent(this, SaheliService::class.java).setAction(action)
        if (foreground) ContextCompat.startForegroundService(this, i) else startService(i)
    }

    private fun mask(s: String) = if (s.isBlank()) "" else "********"

    inner class Bridge {
        @JavascriptInterface fun listen() = runOnUiThread {
            if (!hasMic()) { pendingListen = true; askPermissions() } else svc(SaheliService.ACTION_LISTEN, true)
        }

        @JavascriptInterface fun stop() = runOnUiThread { svc(SaheliService.ACTION_STOP) }

        // API keys are never sent to the page; it only sees a mask.
        @JavascriptInterface fun load(): String = JSONObject()
            .put("gemini", mask(prefs.getString("gemini", "").orEmpty()))
            .put("eleven", mask(prefs.getString("eleven", "").orEmpty()))
            .put("voice", prefs.getString("voice", "").orEmpty())
            .put("continuous", prefs.getBoolean("continuous", true))
            .put("wake", prefs.getBoolean("wake", true))
            .put("greet", prefs.getBoolean("greet", true)).toString()

        @JavascriptInterface fun status(): String = JSONObject()
            .put("acc", AccService.inst != null)
            .put("overlay", Settings.canDrawOverlays(this@MainActivity)).toString()

        @JavascriptInterface fun save(g: String, e: String, v: String, c: Boolean, w: Boolean, gr: Boolean) {
            val ed = prefs.edit()
            if (g.trim() != "********") ed.putString("gemini", g.trim())
            if (e.trim() != "********") ed.putString("eleven", e.trim())
            ed.putString("voice", v.trim()).putBoolean("continuous", c).putBoolean("wake", w).putBoolean("greet", gr).apply()
        }

        @JavascriptInterface fun openAcc() = runOnUiThread { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        @JavascriptInterface fun openOverlay() = runOnUiThread {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        @JavascriptInterface fun openBattery() = runOnUiThread {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
        @JavascriptInterface fun clearChat() { Mem.clearHistory(this@MainActivity); Bus.caption("पुरानी बातचीत मिटा दी।") }
        @JavascriptInterface fun clearNotes() { Mem.clearNotes(this@MainActivity); Bus.caption("याद रखी बातें मिटा दीं।") }
        @JavascriptInterface fun greet() {
            if (!greetingSent && prefs.getBoolean("greet", true)) {
                greetingSent = true
                runOnUiThread { svc(SaheliService.ACTION_GREET) }
            }
        }
    }
}
