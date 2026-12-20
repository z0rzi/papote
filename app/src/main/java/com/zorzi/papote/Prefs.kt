package com.zorzi.papote

import android.content.Context
import java.io.File

/** What the user set in the app; the build's and install.sh's defaults otherwise. */
class Prefs(context: Context) {
    private val prefs = context.getSharedPreferences("papote", Context.MODE_PRIVATE)
    private val installedKeyFile = File(context.filesDir, INSTALLED_KEY_FILE)

    /** Blank: the key install.sh copied onto the phone is used. */
    var customApiKey: String
        get() = prefs.getString("api_key", "") ?: ""
        set(value) = prefs.edit().putString("api_key", value.trim()).apply()

    val apiKey: String get() = customApiKey.ifBlank { installedKey }

    /** Blank when install.sh hasn't copied one. */
    val installedKey: String
        get() = runCatching { installedKeyFile.readText().trim() }.getOrDefault("")

    /** The OpenAI transcription model. Setting it blank or to the default goes back to following the default. */
    var model: String
        get() = prefs.getString("model", null) ?: Transcriber.DEFAULT_MODEL
        set(value) {
            val custom = value.trim().takeUnless { it.isEmpty() || it == Transcriber.DEFAULT_MODEL }
            prefs.edit().putString("model", custom).apply()
        }

    /** The text of a vocab file: one term per line, `#` comments. */
    var vocabulary: String
        get() = prefs.getString("vocabulary", null) ?: ""
        set(value) = prefs.edit().putString("vocabulary", value).apply()

    /** The screen edge the bubble snapped to; the right one until dragged. */
    var bubbleOnLeft: Boolean
        get() = prefs.getBoolean("bubble_on_left", false)
        set(value) = prefs.edit().putBoolean("bubble_on_left", value).apply()

    /** Gap between the bubble and the keyboard in pixels; -1 until dragged. */
    var bubbleLift: Int
        get() = prefs.getInt("bubble_lift", -1)
        set(value) = prefs.edit().putInt("bubble_lift", value).apply()

    companion object {
        /** In the app's files dir, where install.sh writes it through run-as. */
        private const val INSTALLED_KEY_FILE = "openai_key"
    }
}
