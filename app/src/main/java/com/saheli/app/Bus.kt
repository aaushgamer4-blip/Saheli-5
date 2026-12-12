package com.saheli.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Service -> UI bridge. The service pushes captions/states here; MainActivity forwards them to the WebView. */
object Bus {
    @Volatile var runJs: ((String) -> Unit)? = null
    @Volatile var visible = false
    @Volatile var lastState = "idle"
    @Volatile var lastCaption = ""

    fun caption(s: String) {
        lastCaption = s
        runJs?.invoke("window.saheliCaption(${JSONObject.quote(s)})")
    }

    fun state(s: String) {
        lastState = s
        runJs?.invoke("window.saheliState(${JSONObject.quote(s)})")
    }

    fun user(s: String) {
        runJs?.invoke("window.saheliUser(${JSONObject.quote(s)})")
    }

    fun partial(s: String) {
        runJs?.invoke("window.saheliPartial(${JSONObject.quote(s)})")
    }
}

/** Persistent memory: full conversation history + "yaad rakho" notes. Stored privately on the device. */
object Mem {
    private const val MAX_ENTRIES = 200 // 100 question/answer pairs

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences("saheli", Context.MODE_PRIVATE)

    fun history(c: Context): JSONArray =
        try { JSONArray(prefs(c).getString("history2", "[]")) } catch (_: Exception) { JSONArray() }

    fun addExchange(c: Context, q: String, a: String) {
        val h = history(c)
        h.put(JSONObject().put("r", "user").put("t", q))
        h.put(JSONObject().put("r", "model").put("t", a))
        while (h.length() > MAX_ENTRIES) { h.remove(0); h.remove(0) }
        prefs(c).edit().putString("history2", h.toString()).apply()
    }

    fun clearHistory(c: Context) {
        prefs(c).edit().remove("history2").remove("history").apply()
    }

    fun notes(c: Context): List<String> =
        prefs(c).getString("notes", "").orEmpty().split("\n").filter { it.isNotBlank() }

    fun addNote(c: Context, note: String) {
        val l = notes(c).toMutableList()
        l.add(note.replace("\n", " ").take(300))
        while (l.size > 60) l.removeAt(0)
        prefs(c).edit().putString("notes", l.joinToString("\n")).apply()
    }

    fun clearNotes(c: Context) {
        prefs(c).edit().remove("notes").apply()
    }
}
