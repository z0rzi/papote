package com.zorzi.papote

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.max
import kotlin.math.min

/** Reads and writes the text field the user is typing in, in any app. */
object TextInserter {
    private const val NO_SPACE_BEFORE = ".,;:!?)]}…"
    /** Of the nodes searched for a field inside a focused host view. */
    private const val MAX_NODES = 2000
    private const val VERIFY_TRIES = 7
    private const val VERIFY_DELAY_MS = 50L

    private class Field(val text: String, val start: Int, val end: Int) {
        val before get() = text.substring(0, start)
        val after get() = text.substring(end)
    }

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

    fun textBeforeCursor(node: AccessibilityNodeInfo): String =
        if (node.isPassword) "" else field(node)?.before ?: ""

    /**
     * Types `text` at the cursor of the focused field, else of `fallback` (the
     * field focused when the recording started), replacing the selection.
     * False when there is no field to type in.
     */
    fun insert(service: AccessibilityService, fallback: AccessibilityNodeInfo?, text: String): Boolean {
        val node = focusedField(service)
            ?: fallback?.takeIf { it.refresh() && it.isEditable }
            ?: return false
        // Without a cursor to place it, the text is pasted unspaced: the
        // field puts it at its real cursor, and nothing in it is replaced.
        val field = field(node) ?: return paste(service, node, text)
        val piece = spaced(field.before, text, field.after)
        if (!node.isPassword && setText(node, field, piece)) return true
        return paste(service, node, piece)
    }

    fun copy(context: Context, text: String) {
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("Papote", text))
    }

    private fun paste(service: AccessibilityService, node: AccessibilityNodeInfo, text: String): Boolean {
        copy(service, text)
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    /**
     * Null when the selection does not fit the text: the text is then not what
     * the user typed (Telegram reports its placeholder as the text of an empty
     * field, with no selection), and setting it would replace the field's content.
     */
    private fun field(node: AccessibilityNodeInfo): Field? {
        val text = shownText(node)
        val start = node.textSelectionStart
        val end = node.textSelectionEnd
        if (start !in 0..text.length || end !in 0..text.length) return null
        return Field(text, min(start, end), max(start, end))
    }

    private fun shownText(node: AccessibilityNodeInfo): String =
        if (node.isShowingHintText) "" else node.text?.toString() ?: ""

    /** Sets the whole text with `piece` at the cursor, then puts the cursor after it. */
    private fun setText(node: AccessibilityNodeInfo, field: Field, piece: String): Boolean {
        val full = field.before + piece + field.after
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, full)
        }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        // Some fields accept the action and ignore it: then the caller pastes.
        // Compose shows the new text only on its next frame: give it a moment,
        // or the text would be pasted a second time.
        if (!showsText(node, field.text, piece.trim())) return false
        val cursor = field.before.length + piece.length
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
        })
        return true
    }

    /**
     * Whether, within about 300 ms, `node` no longer shows `old` and shows
     * `words`. Containing the words is not enough: a field that already held
     * them would pass while ignoring the action. Not an exact match of the text
     * set either, as some fields trim or filter what they receive.
     */
    private fun showsText(node: AccessibilityNodeInfo, old: String, words: String): Boolean {
        repeat(VERIFY_TRIES) { attempt ->
            if (attempt > 0) Thread.sleep(VERIFY_DELAY_MS)
            node.refresh()
            val shown = shownText(node)
            if (shown != old && shown.contains(words)) return true
        }
        return false
    }

    /** A space before `text` when it follows a word, and after it when a word follows. */
    private fun spaced(before: String, text: String, after: String): String {
        var piece = text
        if (before.isNotEmpty() && !before.last().isWhitespace() && piece.first() !in NO_SPACE_BEFORE) piece = " $piece"
        if (after.isNotEmpty() && !after.first().isWhitespace() && after.first() !in NO_SPACE_BEFORE) piece = "$piece "
        return piece
    }
}
