package com.doview.androidmods.platform

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.SystemClock
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import kotlinx.coroutines.delay

internal data class Destination(val packageName: String, val windowId: Int)

internal class Composer(private val service: AccessibilityService) {
    private val clipboard get() = service.getSystemService(ClipboardManager::class.java)

    fun appWindow(): AccessibilityWindowInfo? = service.windows.firstOrNull {
        it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused
    } ?: service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive }

    fun root(): AccessibilityNodeInfo? = appWindow()?.root
        ?: service.rootInActiveWindow?.takeUnless { it.packageName == service.packageName }

    fun destination(): Destination? = root()?.let {
        Destination(it.packageName?.toString() ?: return null, it.windowId)
    }

    fun passwordFocused(): Boolean = root()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.isPassword == true

    private fun matches(target: Destination) = destination() == target

    private fun editable(node: AccessibilityNodeInfo) =
        node.isEditable && node.isEnabled && node.isVisibleToUser && !node.isPassword

    private fun editor(): AccessibilityNodeInfo? {
        val root = root() ?: return null
        root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { if (editable(it)) return it }
        return nodes(root).filter(::editable).filterNot {
            val id = it.viewIdResourceName.orEmpty()
            id.endsWith("/url_bar") || id.endsWith("/search_src_text")
        }.take(2).toList().singleOrNull()
    }

    suspend fun insert(target: Destination?, text: String, send: Boolean, alwaysCopy: Boolean) {
        if (target == null || !matches(target)) {
            copy(text)
            return
        }
        if (passwordFocused()) return
        var node = editor()
        if (node == null) {
            copy(text)
            return
        }
        if (!node.isFocused) {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            delay(60)
            if (!matches(target) || passwordFocused()) return
            node = editor()
        }
        if (node == null) {
            copy(text)
            return
        }
        val old = node.text?.toString().orEmpty()
        val start = node.textSelectionStart.takeIf { it in 0..old.length } ?: old.length
        val end = node.textSelectionEnd.takeIf { it in start..old.length } ?: start
        val separator = if (start > 0 && !old[start - 1].isWhitespace() && !text.first().isWhitespace()) " " else ""
        val insertion = separator + text
        val expected = old.replaceRange(start, end, insertion)
        val hasConnection = Build.VERSION.SDK_INT >= 33 &&
            node.isFocused && service.inputMethod?.currentInputEditorInfo?.packageName == target.packageName &&
            service.inputMethod?.currentInputConnection != null

        if (hasConnection && Build.VERSION.SDK_INT >= 33) {
            service.inputMethod?.currentInputConnection?.commitText(insertion, 1, null)
        } else {
            val arguments = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, expected)
            }
            if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) {
                copy(text)
                return
            }
            val caret = start + insertion.length
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, caret)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, caret)
            })
        }

        var confirmed = false
        for (attempt in 0 until 7) {
            if (!matches(target) || passwordFocused()) return
            val current = editor()?.text?.toString()
            if (editor() == node && current != old && (current == expected || current?.contains(insertion.trim()) == true)) {
                confirmed = true
                break
            }
            delay(40)
        }
        if (alwaysCopy || !confirmed) copy(text)
        if (confirmed && send) send(target, node, insertion.trim())
    }

    private suspend fun send(target: Destination, expectedEditor: AccessibilityNodeInfo, inserted: String) {
        val pkg = target.packageName
        val knownComposer = pkg == "com.openai.chatgpt" || pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b"
        val deadline = SystemClock.uptimeMillis() + if (pkg == "com.openai.chatgpt") 1_800L else 450L
        do {
            if (!matches(target) || passwordFocused()) return
            val field = editor()
            if (field != expectedEditor || field.text?.contains(inserted) != true) return
            if (knownComposer) {
                val send = composerSendButton(field, pkg)
                if (send != null && send.refresh() && send.isVisibleToUser && send.isEnabled &&
                    matches(target) && editor() == expectedEditor
                ) {
                    send.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    return
                }
            }
            if (!knownComposer) break
            delay(60)
        } while (SystemClock.uptimeMillis() < deadline)

        if (Build.VERSION.SDK_INT >= 33 && matches(target) && editor() == expectedEditor) {
            val ime = service.inputMethod ?: return
            val info = ime.currentInputEditorInfo ?: return
            if (info.packageName != pkg) return
            val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
            val explicitSend = info.actionId.takeIf { it != 0 && info.actionLabel?.toString()?.trim()?.lowercase() in SEND_LABELS }
            if (explicitSend != null || action == EditorInfo.IME_ACTION_SEND ||
                (pkg == "bitpit.launcher" && action in setOf(EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_GO))
            ) {
                ime.currentInputConnection?.performEditorAction(explicitSend ?: action)
            }
        }
    }

    private fun composerSendButton(field: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        val nearby = Rect().also(field::getBoundsInScreen)
        if (nearby.isEmpty) return null
        val padding = (96 * service.resources.displayMetrics.density).toInt()
        nearby.inset(-padding, -padding)
        val group = if (pkg == "com.openai.chatgpt") {
            generateSequence(field.parent) { it.parent }.take(12).takeWhile { node ->
                val bounds = Rect().also(node::getBoundsInScreen)
                node.windowId == field.windowId && !bounds.isEmpty && bounds.height() <= nearby.height()
            }.lastOrNull()
        } else null
        return nodes(group ?: root() ?: return null, 200).filter { node ->
            val label = node.contentDescription?.toString()?.trim()?.lowercase()
            val text = node.text?.toString()?.trim()?.lowercase()
            val id = node.viewIdResourceName.orEmpty().substringAfterLast('/')
            node != field && node.packageName?.toString() == pkg && node.windowId == field.windowId &&
                node.isEnabled && Rect.intersects(nearby, Rect().also(node::getBoundsInScreen)) &&
                (label in SEND_LABELS || text in SEND_LABELS || id in SEND_IDS)
        }.mapNotNull { label ->
            generateSequence(label) { it.parent }.take(6).firstOrNull { it.isClickable }?.takeIf {
                val bounds = Rect().also(it::getBoundsInScreen)
                it.windowId == field.windowId && bounds.contains(Rect().also(label::getBoundsInScreen)) &&
                    bounds.width() <= padding && bounds.height() <= padding
            }
        }.distinct().take(2).toList().singleOrNull()
    }

    suspend fun pasteImage(target: Destination?, clip: ClipData): Boolean {
        if (target == null || !matches(target) || passwordFocused()) return false
        val editor = editor() ?: return false
        if (!editor.isFocused) {
            editor.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            delay(110)
        }
        if (!matches(target) || passwordFocused()) return false
        if (Build.VERSION.SDK_INT >= 33) {
            val ime = service.inputMethod
            val info = ime?.currentInputEditorInfo
            if (info?.packageName == target.packageName &&
                info.contentMimeTypes.orEmpty().any(clip.description::hasMimeType)
            ) {
                val connection = ime.currentInputConnection ?: return false
                clipboard.setPrimaryClip(clip)
                connection.performContextMenuAction(android.R.id.paste)
                return true
            }
        }
        clipboard.setPrimaryClip(clip)
        return editor.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    fun copy(text: String) = clipboard.setPrimaryClip(ClipData.newPlainText("Dictation", text))

    companion object {
        private val SEND_LABELS = setOf("send", "send message", "send prompt")
        private val SEND_IDS = setOf("send_button", "sendMessageButton", "send_message_button", "send")

        fun nodes(root: AccessibilityNodeInfo, limit: Int = 350): Sequence<AccessibilityNodeInfo> = sequence {
            val queue = ArrayDeque(listOf(root))
            var remaining = limit
            while (queue.isNotEmpty() && remaining-- > 0) {
                val node = queue.removeFirst()
                if (!node.isVisibleToUser) continue
                yield(node)
                for (index in 0 until node.childCount) node.getChild(index)?.let(queue::addLast)
            }
        }
    }
}
