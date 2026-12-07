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
    class SelectedDraft(val field: AccessibilityNodeInfo, val text: String)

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

    private fun refreshedEditor(): AccessibilityNodeInfo? = editor()?.takeIf { it.refresh() && editable(it) }

    fun overlayAnchor(target: Destination?): Rect? {
        if (target == null) return null
        val field = editor() ?: return null
        if (field.packageName?.toString() != target.packageName || field.windowId != target.windowId) return null
        return Rect().also(field::getBoundsInScreen).takeUnless { it.isEmpty }
    }

    fun dismissVisibleKeyboard(target: Destination?): Boolean {
        if (target == null || service.windows.none {
                it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && !Rect().also(it::getBoundsInScreen).isEmpty
            } || !matches(target)
        ) return false
        return service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
    }

    suspend fun pasteText(target: Destination, text: String): Boolean =
        insert(target, text, send = false, alwaysCopy = false, copyOnFailure = false)

    suspend fun selectAll(target: Destination?): SelectedDraft? {
        if (target == null || !matches(target) || passwordFocused()) return null
        val field = refreshedEditor() ?: return null
        val draft = editorText(field).takeIf { it.isNotEmpty() } ?: return null
        val selected = SelectedDraft(field, draft)

        fun currentField() = refreshedEditor()?.takeIf {
            matches(target) && it == selected.field && editorText(it) == selected.text
        }

        suspend fun confirm(): Boolean {
            repeat(5) {
                val current = currentField() ?: return false
                if (isAllSelected(current, draft.length)) return true
                delay(35)
            }
            return false
        }

        if (isAllSelected(field, draft.length) ||
            (setSelection(field, 0, draft.length) && confirm())
        ) return selected

        if (!field.isFocused && field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) delay(75)
        val current = currentField() ?: return null
        if (Build.VERSION.SDK_INT >= 33 && current.isFocused) {
            val ime = service.inputMethod
            if (ime?.currentInputEditorInfo?.packageName == target.packageName) {
                ime.currentInputConnection?.let {
                    it.setSelection(0, draft.length)
                    if (confirm()) return selected
                }
            }
        }
        return selected.takeIf { setSelection(current, 0, draft.length) && confirm() }
    }

    fun clearSelection(target: Destination?, selected: SelectedDraft) {
        if (target == null || !matches(target) || passwordFocused()) return
        val field = refreshedEditor() ?: return
        if (field == selected.field && editorText(field) == selected.text && isAllSelected(field, selected.text.length)) {
            setSelection(field, selected.text.length, selected.text.length)
        }
    }

    suspend fun insert(
        target: Destination?, text: String, send: Boolean, alwaysCopy: Boolean, copyOnFailure: Boolean = true,
        replace: SelectedDraft? = null,
    ): Boolean {
        fun unavailable(): Boolean {
            if (copyOnFailure) copy(text)
            return false
        }
        if (target == null || !matches(target)) return unavailable()
        if (passwordFocused()) return false
        val original = refreshedEditor() ?: return unavailable()
        fun insertion(field: AccessibilityNodeInfo): Insertion? {
            if (replace != null && (field != replace.field || editorText(field) != replace.text)) return null
            return Insertion(field, text, replaceAll = replace != null)
        }
        var change = insertion(original) ?: return unavailable()
        if (!write(target, change)) {
            if (original.isFocused || !original.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) return unavailable()
            delay(60)
            if (!matches(target) || passwordFocused()) return false
            val focused = refreshedEditor()?.takeIf { sameField(original, it) } ?: return unavailable()
            change = insertion(focused) ?: return unavailable()
            if (!write(target, change)) return unavailable()
        }
        val confirmDeadline = SystemClock.uptimeMillis() + if (target.packageName == CHATGPT) 1_500L else 440L
        var confirmedText: String? = null
        do {
            if (!matches(target) || passwordFocused()) return false
            val field = refreshedEditor()
            if (field != null && sameField(change.field, field) && !field.isShowingHintText) {
                val current = field.text?.toString().orEmpty()
                if ((current != change.before || change.replaceAll) &&
                    (current.trim() == change.after.trim() ||
                        !change.replaceAll && field == change.field && current.contains(text.trim()))
                ) {
                    confirmedText = current
                    break
                }
            }
            delay(60)
        } while (SystemClock.uptimeMillis() < confirmDeadline)
        if (alwaysCopy || (copyOnFailure && confirmedText == null)) copy(text)
        if (confirmedText != null && send) send(target, change.field, confirmedText)
        return confirmedText != null
    }

    private class Insertion(val field: AccessibilityNodeInfo, text: String, val replaceAll: Boolean) {
        val before = editorText(field)
        private val selectionStart = field.textSelectionStart.takeIf { it in 0..before.length } ?: before.length
        private val selectionEnd = field.textSelectionEnd.takeIf { it in 0..before.length } ?: selectionStart
        private val start = if (replaceAll) 0 else minOf(selectionStart, selectionEnd)
        private val end = if (replaceAll) before.length else maxOf(selectionStart, selectionEnd)
        val inserted = if (start > 0 && !before[start - 1].isWhitespace() && !text.first().isWhitespace()) " $text" else text
        val after = before.replaceRange(start, end, inserted)
        val caret = start + inserted.length
    }

    private fun write(target: Destination, change: Insertion): Boolean {
        val field = change.field
        // A composing region can take priority over the selection for commitText.
        if (change.replaceAll && setEditorText(change)) return true
        if (Build.VERSION.SDK_INT >= 33 && field.isFocused &&
            (!change.replaceAll || isAllSelected(field, change.before.length))
        ) {
            val ime = service.inputMethod
            if (ime?.currentInputEditorInfo?.packageName == target.packageName) {
                ime.currentInputConnection?.let {
                    it.commitText(change.inserted, 1, null)
                    return true
                }
            }
        }
        return !change.replaceAll && setEditorText(change)
    }

    private fun setEditorText(change: Insertion): Boolean {
        val changed = change.field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, change.after)
        })
        if (changed) setSelection(change.field, change.caret, change.caret)
        return changed
    }

    private fun sameField(expected: AccessibilityNodeInfo, current: AccessibilityNodeInfo): Boolean {
        if (expected == current) return true
        if (expected.windowId != current.windowId || expected.packageName != current.packageName) return false
        val resource = expected.viewIdResourceName
        if (!resource.isNullOrEmpty()) return resource == current.viewIdResourceName
        return expected.className == current.className && Rect.intersects(
            Rect().also(expected::getBoundsInScreen), Rect().also(current::getBoundsInScreen),
        )
    }

    private suspend fun send(target: Destination, expectedEditor: AccessibilityNodeInfo, draft: String) {
        val pkg = target.packageName
        val knownComposer = pkg == CHATGPT || pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b"
        val deadline = SystemClock.uptimeMillis() + if (pkg == CHATGPT) 1_800L else 450L
        fun hasDraft(field: AccessibilityNodeInfo) =
            sameField(expectedEditor, field) && field.text?.toString() == draft && !field.isShowingHintText
        do {
            if (!matches(target) || passwordFocused()) return
            val field = refreshedEditor()
            if (field != null && !hasDraft(field)) return
            if (knownComposer && field != null) {
                val send = composerSendButton(field, pkg)
                if (send != null && send.refresh() && send.isVisibleToUser && send.isEnabled &&
                    matches(target) && refreshedEditor()?.let(::hasDraft) == true &&
                    send.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                ) {
                    return
                }
            }
            if (!knownComposer) break
            delay(60)
        } while (SystemClock.uptimeMillis() < deadline)

        if (Build.VERSION.SDK_INT >= 33 && matches(target) && refreshedEditor()?.let(::hasDraft) == true) {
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
        val tree = root() ?: return null
        if (pkg == CHATGPT && Build.VERSION.SDK_INT >= 33) {
            // The draft may be fresh while the separately rendered Send button is still cached.
            service.clearCachedSubtree(tree)
            if (!tree.refresh()) return null
        }
        val group = if (pkg == CHATGPT) {
            generateSequence(field.parent) { it.parent }.take(12).takeWhile { node ->
                val bounds = Rect().also(node::getBoundsInScreen)
                node.windowId == field.windowId && !bounds.isEmpty && bounds.height() <= nearby.height()
            }.lastOrNull()
        } else null
        fun candidates(start: AccessibilityNodeInfo) = nodes(start).filter { node ->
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
        }.distinct().take(2).toList()
        val scoped = group?.let(::candidates).orEmpty()
        return scoped.ifEmpty { candidates(tree) }.singleOrNull()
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
        private const val CHATGPT = "com.openai.chatgpt"
        private val SEND_LABELS = setOf("send", "send message", "send prompt")
        private val SEND_IDS = setOf("send_button", "sendMessageButton", "send_message_button", "send")

        private fun editorText(field: AccessibilityNodeInfo) =
            if (field.isShowingHintText) "" else field.text?.toString().orEmpty()

        private fun isAllSelected(field: AccessibilityNodeInfo, length: Int): Boolean {
            val start = field.textSelectionStart
            val end = field.textSelectionEnd
            return minOf(start, end) == 0 && maxOf(start, end) == length
        }

        private fun setSelection(field: AccessibilityNodeInfo, start: Int, end: Int) =
            field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
            })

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
