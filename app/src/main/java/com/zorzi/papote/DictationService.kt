package com.zorzi.papote

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import com.zorzi.papote.BubbleView.State
import java.util.concurrent.Executors

/**
 * Shows the bubble while a keyboard is up, records when it is tapped or held,
 * then transcribes and types into the focused field (see Bubble for the gestures).
 */
class DictationService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private val network = Executors.newSingleThreadExecutor()
    private lateinit var prefs: Prefs
    private lateinit var bubble: Bubble

    private var recorder: Recorder? = null
    /** The field focused when the recording started, in case the focus is lost meanwhile. */
    private var startField: AccessibilityNodeInfo? = null
    private var precedingText = ""
    /** Bumped by every cancel, so a late transcription is dropped. */
    private var generation = 0
    private val stopAtLimit = Runnable { guarded { if (bubble.state == State.RECORDING) stop() } }

    override fun onServiceConnected() {
        guarded {
            prefs = Prefs(this)
            bubble = Bubble(this, prefs, ::guarded, object : Bubble.Listener {
                override fun onStart() = guarded { if (bubble.state == State.IDLE) start() }
                override fun onConfirm() = guarded { if (bubble.state == State.RECORDING) stop() }
                override fun onCancel() = guarded { if (bubble.state != State.IDLE) cancel() }
                override fun onSettings() = guarded {
                    if (bubble.state != State.IDLE) cancel()
                    openApp()
                }
            })
            Watchdog.schedule(this)
        }
        guarded(::refresh)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (::bubble.isInitialized) guarded(::refresh)
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        if (::bubble.isInitialized) guarded {
            cancel()
            bubble.hide()
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        network.shutdownNow()
        super.onDestroy()
    }

    /** Android turns off an accessibility service that crashes: never let one escape. */
    private fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.e(TAG, "Papote failed", e)
        }
    }

    private fun refresh() {
        val keyboard = keyboard()
        when {
            keyboard != null && docked(keyboard) -> bubble.showAbove(keyboard.top)
            // Not while a recording or transcription is on: it stays put.
            bubble.state == State.IDLE -> bubble.fadeOut()
        }
    }

    /** The keyboard's area on screen. */
    private fun keyboard(): Rect? {
        val keyboard = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } ?: return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val region = Region()
            keyboard.getRegionInScreen(region)
            return widestRect(region)
        }
        val bounds = Rect()
        keyboard.getBoundsInScreen(bounds)
        return bounds.takeIf { !it.isEmpty }
    }

    /**
     * At rest against the bottom of the screen, where the bubble can follow it.
     * Otherwise it is reported at each step of a move, and the bubble would
     * jump along with it: below the screen while it slides in or out, shrunk
     * and lifted with its app while a swipe up from the bottom goes to the
     * recent apps.
     */
    private fun docked(keyboard: Rect) = keyboard.bottom == screenBottom()

    private fun screenBottom(): Int {
        val windowManager = getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return windowManager.maximumWindowMetrics.bounds.bottom
        @Suppress("DEPRECATION")
        return DisplayMetrics().also(windowManager.defaultDisplay::getRealMetrics).heightPixels
    }

    /**
     * The keyboard itself, without what sticks out of it: Gboard adds the
     * popup of a pressed top-row key to its window's region, above the keys,
     * and the bounds of that region rose with every such keystroke, and the
     * bubble with them.
     */
    private fun widestRect(region: Region): Rect? {
        val iterator = RegionIterator(region)
        val rect = Rect()
        var widest: Rect? = null
        while (iterator.next(rect)) {
            if (widest == null || rect.width() > widest.width()) widest = Rect(rect)
        }
        return widest
    }

    private fun start() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            toast("Papote needs the microphone")
            return openApp()
        }
        if (prefs.apiKey.isBlank()) {
            toast("Set your OpenAI API key in Papote")
            return openApp()
        }
        startField = TextInserter.focusedField(this)
        precedingText = TextInserter.textBeforeCursor(this)
        val r = Recorder(bubble::setLevel)
        try {
            r.start()
        } catch (e: Exception) {
            return toast(e.message ?: "Microphone unavailable")
        }
        recorder = r
        bubble.recording()
        main.postDelayed(stopAtLimit, Recorder.MAX_MILLIS)
    }

    private fun stop() {
        main.removeCallbacks(stopAtLimit)
        val recording = recorder?.stop() ?: return
        recorder = null
        when {
            // A tap-tap by mistake.
            recording.durationMs < 400 -> return finish()
            recording.peak == 0 -> {
                toast("The microphone only gave silence: is another app using it?")
                return finish()
            }
        }
        bubble.transcribing()
        val ticket = ++generation
        val prompt = Prompt.build(prefs.vocabulary, precedingText)
        val model = prefs.model
        val apiKey = prefs.apiKey
        network.execute {
            val result = runCatching { Transcriber.transcribe(recording.wav, prompt, model, apiKey) }
            main.post { guarded { if (ticket == generation) deliver(result) } }
        }
    }

    private fun deliver(result: Result<String>) {
        result
            .onSuccess { text ->
                when {
                    text.isBlank() -> toast("Nothing heard")
                    !TextInserter.insert(this, startField, text) -> {
                        TextInserter.copy(this, text)
                        toast("No text field: copied to the clipboard")
                    }
                }
            }
            .onFailure { toast(it.message ?: "Transcription failed") }
        finish()
    }

    private fun cancel() {
        main.removeCallbacks(stopAtLimit)
        generation++
        recorder?.cancel()
        recorder = null
        finish()
    }

    private fun finish() {
        startField = null
        precedingText = ""
        bubble.idle()
        refresh()
    }

    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        const val TAG = "Papote"
    }
}
