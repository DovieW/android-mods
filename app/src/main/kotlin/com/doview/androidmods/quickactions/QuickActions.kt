package com.doview.androidmods.quickactions

import android.accessibilityservice.AccessibilityService
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.view.ContextThemeWrapper
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.doview.androidmods.mods
import com.doview.androidmods.platform.Composer
import com.doview.androidmods.platform.Destination
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class QuickActions(
    private val service: AccessibilityService,
    private val composer: Composer,
    private val scope: CoroutineScope,
) {
    private val history get() = service.mods.clipboardHistory
    private val clipboard get() = service.getSystemService(ClipboardManager::class.java)
    private var dialog: AlertDialog? = null
    private var loading: Job? = null

    val isOpen get() = dialog?.isShowing == true

    private fun allowed() = service.mods.config.value?.clipboardEnabled == true &&
        !service.getSystemService(KeyguardManager::class.java).isKeyguardLocked && !composer.passwordFocused()

    fun show(origin: Destination?) {
        if (!allowed()) return
        showDialog(builder().setTitle("Quick Actions")
            .setItems(arrayOf("Clipboard", "Transcribe voice note")) { _, which ->
                if (which == 0) showClipboard(origin) else openAudioPicker()
            }.setNegativeButton("Close", null))
    }

    fun showClipboard(origin: Destination?, readCurrent: Boolean = true) {
        if (!allowed()) return
        val content = column()
        content.addView(label("Opening clipboard…"))
        val window = showDialog(builder().setTitle("Clipboard")
            .setView(ScrollView(themedContext()).apply { addView(content) })
            .setNeutralButton("Clear history") { _, _ -> confirmClear(origin) }
            .setNegativeButton("Close", null)) ?: return
        loading = scope.launch {
            try {
                withTimeoutOrNull(500) {
                    while (window.window?.decorView?.hasWindowFocus() != true) delay(16)
                }
                val current = if (readCurrent && allowed() && window.window?.decorView?.hasWindowFocus() == true) {
                    val clip = runCatching { clipboard.primaryClip }.getOrNull()
                    clip?.let {
                        try { history.capture(it) }
                        catch (failure: CancellationException) { throw failure }
                        catch (_: Exception) { null }
                    }
                } else null
                val saved = history.items()
                if (dialog !== window) return@launch
                content.removeAllViews()
                if (saved.isEmpty()) content.addView(label("No saved clips. Copy text or an image, then open Clipboard."))
                val ordered = listOfNotNull(current) + saved.filterNot { it.id == current?.id }
                for (item in ordered) {
                    val prefix = if (current?.id == item.id) "Current · " else if (item.pinned) "Pinned · " else ""
                    content.addView(Button(themedContext()).apply {
                        text = prefix + item.preview
                        isAllCaps = false
                        maxLines = 2
                        setOnClickListener { showItem(origin, item) }
                    })
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                if (dialog === window) {
                    content.removeAllViews()
                    content.addView(label("Clipboard history couldn’t open."))
                }
            }
        }
    }

    private fun showItem(origin: Destination?, item: ClipboardItem) {
        if (!allowed()) return
        val content = column()
        if (item.text != null) content.addView(label(item.text))
        val actions = buildList<Pair<String, () -> Unit>> {
            add("Copy" to { useItem(origin, item, paste = false) })
            if (origin != null) add("Paste" to { useItem(origin, item, paste = true) })
            add((if (item.pinned) "Unpin" else "Pin") to { updateHistory(origin) { history.togglePin(item.id) } })
            add("Delete" to { updateHistory(origin) { history.delete(item.id) } })
        }
        val image = history.imageFile(item)?.let {
            ImageView(themedContext()).apply {
                contentDescription = "Clipboard image preview"
                adjustViewBounds = true
                maxHeight = dp(180)
                scaleType = ImageView.ScaleType.FIT_CENTER
                content.addView(this)
            }
        }
        for ((name, handle) in actions) {
            content.addView(Button(themedContext()).apply {
                text = name
                isAllCaps = false
                setOnClickListener { handle() }
            })
        }
        val window = showDialog(builder().setTitle(if (item.text != null) "Saved text" else "Saved image")
            .setView(ScrollView(themedContext()).apply { addView(content) })
            .setNegativeButton("Back") { _, _ -> showClipboard(origin) }) ?: return
        if (image != null) loading = scope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                val file = history.imageFile(item) ?: return@withContext null
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, options)
                var sample = 1
                while (maxOf(options.outWidth, options.outHeight) / sample > 480) sample *= 2
                BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            }
            if (dialog === window) image.setImageBitmap(bitmap)
        }
    }

    private fun confirmClear(origin: Destination?) {
        showDialog(builder().setTitle("Clear clipboard history?")
            .setMessage("This removes saved items and pins from Android Mods.")
            .setPositiveButton("Clear") { _, _ -> updateHistory(origin) { history.delete() } }
            .setNegativeButton("Back") { _, _ -> showClipboard(origin) })
    }

    private fun updateHistory(origin: Destination?, update: suspend () -> Unit) {
        close()
        scope.launch {
            try { update() }
            catch (failure: CancellationException) { throw failure }
            catch (_: Exception) { notice("Clipboard history couldn’t be updated.") }
            showClipboard(origin, readCurrent = false)
        }
    }

    private fun useItem(origin: Destination?, item: ClipboardItem, paste: Boolean) {
        if (!allowed()) return
        val clip = runCatching { history.clip(item) }.getOrNull() ?: run {
            notice("This item is no longer available.")
            return
        }
        if (!paste) {
            clipboard.setPrimaryClip(clip)
            notice("Copied")
            close()
            return
        }
        close()
        scope.launch {
            // Wait for the original editor to regain focus after the dialog window closes.
            if (origin == null || withTimeoutOrNull(500) {
                    while (composer.destination() != origin) delay(16)
                    true
                } != true || !allowed()
            ) {
                notice("The original app is no longer active.")
                return@launch
            }
            val inserted = if (item.text != null) composer.pasteText(origin, item.text) { _, _ -> }
            else composer.pasteImage(origin, clip) { _, _ -> }
            if (!inserted) notice("This app couldn’t paste the item.")
        }
    }

    private fun openAudioPicker() {
        if (!allowed()) return
        service.startActivity(Intent(service, VoiceNoteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun themedContext(): ContextThemeWrapper {
        val night = service.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val theme = if (night == Configuration.UI_MODE_NIGHT_YES) android.R.style.Theme_Material_Dialog_Alert
        else android.R.style.Theme_Material_Light_Dialog_Alert
        return ContextThemeWrapper(service, theme)
    }

    private fun builder() = AlertDialog.Builder(themedContext())

    private fun showDialog(builder: AlertDialog.Builder): AlertDialog? {
        close()
        return runCatching {
            val next = builder.create()
            next.setCanceledOnTouchOutside(true)
            next.window?.apply {
                setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
                addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or WindowManager.LayoutParams.FLAG_SECURE)
            }
            next.setOnDismissListener {
                if (dialog === next) {
                    dialog = null
                    loading?.cancel()
                    loading = null
                }
            }
            next.show()
            dialog = next
            next
        }.getOrElse { notice("Quick Actions couldn’t open."); null }
    }

    fun close() {
        loading?.cancel()
        loading = null
        val old = dialog
        dialog = null
        old?.dismiss()
    }

    private fun column() = LinearLayout(themedContext()).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(8), dp(16), dp(8))
    }

    private fun label(value: String) = TextView(themedContext()).apply { text = value; textSize = 16f }
    private fun dp(value: Int) = (value * service.resources.displayMetrics.density).toInt()
    private fun notice(value: String) = Toast.makeText(service, value, Toast.LENGTH_SHORT).show()
}
