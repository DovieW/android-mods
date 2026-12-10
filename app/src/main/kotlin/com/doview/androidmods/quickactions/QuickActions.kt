package com.doview.androidmods.quickactions

import android.accessibilityservice.AccessibilityService
import android.app.Dialog
import android.app.KeyguardManager
import android.content.ClipboardManager
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.Window
import dev.patrickgold.florisboard.R
import android.view.ContextThemeWrapper
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.Toast
import com.doview.androidmods.mods
import com.doview.androidmods.remotesend.RemoteSendActivity
import com.doview.androidmods.platform.Composer
import com.doview.androidmods.platform.Destination
import com.doview.androidmods.platform.captureWindowJpeg
import androidx.core.content.FileProvider
import java.io.File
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
    private var dialog: Dialog? = null
    private var dockPosition: QuickDockPosition? = null
    private var loading: Job? = null

    val isOpen get() = dialog?.isShowing == true

    private fun allowed() = service.mods.config.value?.clipboardEnabled == true &&
        !service.getSystemService(KeyguardManager::class.java).isKeyguardLocked && !composer.passwordFocused()

    fun show(origin: Destination?) {
        val config = service.mods.config.value ?: return
        if (service.getSystemService(KeyguardManager::class.java).isKeyguardLocked || composer.passwordFocused()) return
        val panel = QuickPanel(themedContext())
        val buttons = buildList {
            if (config.clipboardEnabled) add(panel.dockButton("Clipboard", R.drawable.mods_overlay_text) {
                showClipboard(origin)
            })
            if (config.remoteSendEnabled) add(panel.dockButton("Remote Send", R.drawable.mods_overlay_send) {
                close()
                RemoteSendActivity.open(service)
            })
        }
        if (buttons.isEmpty()) return
        val handle = panel.dockHandle()
        showDialog(panel.dock(handle, buttons), panel, handle)
    }

    fun showClipboard(origin: Destination?, readCurrent: Boolean = true) {
        if (!allowed()) return
        val panel = QuickPanel(themedContext())
        val frame = panel.frame("Clipboard", back = { show(origin) }, close = ::close)
        val content = panel.column().apply { addView(panel.note("Opening clipboard…")) }
        frame.addView(panel.scroll(content))
        val clear = panel.action("Clear history", destructive = true) { confirmClear(origin) }
        clear.visibility = android.view.View.GONE
        panel.addActions(frame, panel.action("Choose image") {
            if (allowed()) {
                close()
                ImageToolsActivity.open(service, origin)
            }
        }, clear)
        if (origin != null && Build.VERSION.SDK_INT >= 34) panel.addActions(frame, panel.action("Capture current app") {
            captureImage(origin)
        })
        val window = showDialog(frame, panel) ?: return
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
                clear.visibility = if (saved.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
                if (saved.isEmpty()) content.addView(panel.note("No clips yet. Copy text or an image, then open Clipboard."))
                val groups = listOf(
                    "Current" to listOfNotNull(current),
                    "Pinned" to saved.filter { it.pinned && it.id != current?.id },
                    "Recent" to saved.filter { !it.pinned && it.id != current?.id },
                )
                for ((title, items) in groups) {
                    if (items.isEmpty()) continue
                    content.addView(panel.section(title))
                    for (item in items) {
                        val icon = if (item.text != null) R.drawable.mods_overlay_text else R.drawable.mods_overlay_image
                        panel.addCard(content, item.preview, icon, highlighted = item.id == current?.id) {
                            showItem(origin, item)
                        }
                    }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                if (dialog === window) {
                    content.removeAllViews()
                    content.addView(panel.note("Clipboard history couldn’t open."))
                }
            }
        }
    }

    private fun showItem(origin: Destination?, item: ClipboardItem) {
        if (!allowed()) return
        val panel = QuickPanel(themedContext())
        val frame = panel.frame(if (item.text != null) "Saved text" else "Saved image",
            back = { showClipboard(origin) }, close = ::close)
        val content = panel.column()
        if (item.text != null) content.addView(panel.preview(item.text))
        val image = history.imageFile(item)?.let { panel.imagePreview().also(content::addView) }
        frame.addView(panel.scroll(content))
        val copy = panel.action("Copy", primary = origin == null) { useItem(origin, item, paste = false) }
        if (origin != null) {
            val paste = panel.action("Paste", primary = true) { useItem(origin, item, paste = true) }
            panel.addActions(frame, copy, paste)
        } else panel.addActions(frame, copy)
        panel.addActions(frame,
            panel.action(if (item.pinned) "Unpin" else "Pin") { updateHistory(origin) { history.togglePin(item.id) } },
            panel.action("Delete", destructive = true) { updateHistory(origin) { history.delete(item.id) } },
        )
        if (service.mods.config.value?.remoteSendEnabled == true) panel.addActions(frame, panel.action("Remote Send") {
            if (allowed()) {
                val itemClip = history.clip(item)
                if (itemClip != null) {
                    close()
                    RemoteSendActivity.fromClipboard(service, itemClip)
                } else notice("This item is no longer available.")
            }
        })
        if (image != null) panel.addActions(frame, panel.action("Image tools") {
            if (allowed()) {
                val uri = history.clip(item)?.getItemAt(0)?.uri
                if (uri != null) {
                    close()
                    ImageToolsActivity.open(service, origin, uri)
                } else notice("This image is no longer available.")
            }
        })
        val window = showDialog(frame, panel) ?: return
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

    private fun captureImage(origin: Destination) {
        if (!allowed()) return
        close()
        scope.launch {
            val image = captureWindowJpeg(service, origin, maxEdge = 2_200, maxBytes = 2_000_000, quality = 90)
            if (image == null || !allowed() || composer.destination() != origin) {
                notice("This app’s screenshot is unavailable.")
                return@launch
            }
            val uri = withContext(Dispatchers.IO) {
                runCatching {
                    val directory = File(service.cacheDir, "mods-image-tools").apply { mkdirs() }
                    directory.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 60 * 60 * 1000 }
                        ?.forEach { it.delete() }
                    val file = File.createTempFile("capture-", ".jpg", directory).apply { writeBytes(image) }
                    FileProvider.getUriForFile(service, "${service.packageName}.media_file_provider", file)
                }.getOrNull()
            }
            if (uri == null) notice("Couldn’t open the screenshot.")
            else if (allowed() && composer.destination() == origin) ImageToolsActivity.open(service, origin, uri)
        }
    }

    private fun confirmClear(origin: Destination?) {
        val panel = QuickPanel(themedContext())
        val frame = panel.frame("Clear clipboard history?", back = null, close = ::close)
        frame.addView(panel.note("This removes saved items and pins from Android Mods."))
        panel.addActions(frame,
            panel.action("Cancel") { showClipboard(origin) },
            panel.action("Clear", destructive = true) { updateHistory(origin) { history.delete() } },
        )
        showDialog(frame, panel)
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

    private fun themedContext(): ContextThemeWrapper {
        val night = service.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val theme = if (night == Configuration.UI_MODE_NIGHT_YES) android.R.style.Theme_Material_Dialog_Alert
        else android.R.style.Theme_Material_Light_Dialog_Alert
        return ContextThemeWrapper(service, theme)
    }

    private fun showDialog(frame: LinearLayout, panel: QuickPanel, handle: View? = null): Dialog? {
        close()
        return runCatching {
            val next = Dialog(themedContext())
            next.requestWindowFeature(Window.FEATURE_NO_TITLE)
            next.setContentView(frame)
            next.setCanceledOnTouchOutside(true)
            next.window?.apply {
                setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                    WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setDimAmount(if (handle != null) .16f else .28f)
                if (handle == null) {
                    setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                    attributes = attributes.apply {
                        y = panel.dp(12)
                        width = minOf(panel.dp(420), service.resources.displayMetrics.widthPixels - panel.dp(28))
                        height = WindowManager.LayoutParams.WRAP_CONTENT
                    }
                }
            }
            val position = handle?.let { QuickDockPosition(service, requireNotNull(next.window), frame, it) }
            position?.restore()
            next.setOnDismissListener {
                if (dialog === next) {
                    dialog = null
                    dockPosition = null
                    loading?.cancel()
                    loading = null
                }
            }
            next.show()
            dialog = next
            dockPosition = position
            next
        }.getOrElse { notice("Quick Actions couldn’t open."); null }
    }

    fun repositionDock() { dockPosition?.restore() }

    fun close() {
        loading?.cancel()
        loading = null
        val old = dialog
        dialog = null
        dockPosition = null
        old?.dismiss()
    }

    private fun notice(value: String) = Toast.makeText(service, value, Toast.LENGTH_SHORT).show()
}
