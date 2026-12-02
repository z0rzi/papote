package com.zorzi.papote

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod.AccessibilityInputConnection
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import kotlin.math.max
import kotlin.math.min

/**
 * Types into the text field the user is typing in, in any app, the way a
 * keyboard does: through the input connection Android 13 gives the service
 * (`flagInputMethodEditor`). The app then edits its own text and tells the
 * keyboard where the cursor went. Setting a field's text from outside instead
 * bypasses both: Keep saved its own copy without the dictation, Gboard kept
 * typing at the old cursor, and Obsidian rewrote the whole note from what its
 * page drew.
 */
object TextInserter {
    private const val NO_SPACE_BEFORE = ".,;:!?)]}…"
    /** Of the nodes searched for a field inside a focused host view. */
    private const val MAX_NODES = 2000
    /** Of the text read before the cursor: enough for the prompt. */
    private const val CONTEXT_CHARS = 200

    private class Field(val before: String, val after: String)

    fun focusedField(service: AccessibilityService): AccessibilityNodeInfo? {
        val focus = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return null
        return if (focus.isEditable) focus else focusedFieldUnder(focus)
    }

    /**
     * Compose (and some other toolkits) report their host view as focused; the
     * field is a node inside it, focused and editable.
     */
    private fun focusedFieldUnder(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque(listOf(root))
        var visited = 0
        while (queue.isNotEmpty() && visited++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isEditable && node.isFocused) return node
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
        }
        return null
    }

    /** Of the field the keyboard types in; empty for a password, or without a connection. */
    fun textBeforeCursor(service: AccessibilityService): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || isPassword(service)) return ""
        return connection(service)?.let(::field)?.before ?: ""
    }

    /**
     * Types `text` at the cursor of the field the keyboard types in, replacing
     * the selection. Without a connection (before Android 13, or once the focus
     * has left every field), the focused field, else `fallback` (the field
     * focused when the recording started), gets it pasted, unspaced. False when
     * there is no field to type in.
     */
    fun insert(service: AccessibilityService, fallback: AccessibilityNodeInfo?, text: String): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            connection(service)?.let { return type(it, text) }
        }
        val node = focusedField(service)
            ?: fallback?.takeIf { it.refresh() && it.isEditable }
            ?: return false
        return paste(service, node, text)
    }

    fun copy(context: Context, text: String) {
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("Papote", text))
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun type(connection: AccessibilityInputConnection, text: String): Boolean {
        val piece = field(connection)?.let { spaced(it.before, text, it.after) } ?: text
        connection.commitText(piece, 1, null)
        return true
    }

    /** Null when no field has the input: a keyboard would have nowhere to type either. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun connection(service: AccessibilityService): AccessibilityInputConnection? {
        val ime = service.inputMethod ?: return null
        return if (ime.currentInputStarted) ime.currentInputConnection else null
    }

    /** The text around the cursor, as the app holds it (not as it draws it). */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun field(connection: AccessibilityInputConnection): Field? {
        val around = connection.getSurroundingText(CONTEXT_CHARS, 1, 0) ?: return null
        val text = around.text.toString()
        val start = min(around.selectionStart, around.selectionEnd)
        val end = max(around.selectionStart, around.selectionEnd)
        if (start < 0 || end > text.length) return null
        return Field(text.substring(0, start), text.substring(end))
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun isPassword(service: AccessibilityService): Boolean {
        val type = service.inputMethod?.currentInputEditorInfo?.inputType ?: return false
        val variation = type and InputType.TYPE_MASK_VARIATION
        return when (type and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    private fun paste(service: AccessibilityService, node: AccessibilityNodeInfo, text: String): Boolean {
        copy(service, text)
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    /** A space before `text` when it follows a word, and after it when a word follows. */
    private fun spaced(before: String, text: String, after: String): String {
        var piece = text
        if (before.isNotEmpty() && !before.last().isWhitespace() && piece.first() !in NO_SPACE_BEFORE) piece = " $piece"
        if (after.isNotEmpty() && !after.first().isWhitespace() && after.first() !in NO_SPACE_BEFORE) piece = "$piece "
        return piece
    }
}
