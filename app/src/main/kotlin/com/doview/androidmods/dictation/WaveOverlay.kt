package com.doview.androidmods.dictation

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.doview.androidmods.core.PopupStyle
import com.doview.androidmods.mods
import dev.patrickgold.florisboard.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

internal class WaveOverlay(private val service: AccessibilityService) {
    private val windows = service.getSystemService(WindowManager::class.java)
    private val settings get() = service.mods.settings
    private var overlay: Controls? = null
    private var closing: View? = null

    data class Actions(
        val settings: () -> Unit, val stop: () -> Unit, val cancel: () -> Unit,
        val photo: () -> Unit, val image: () -> Unit, val text: () -> Unit, val selectAll: () -> Unit,
        val send: () -> Unit, val retry: () -> Unit,
    )

    private class Controls(
        val style: PopupStyle,
        val root: FrameLayout,
        val layout: WindowManager.LayoutParams,
        val main: LinearLayout,
        val waveform: Wave,
        val progress: ProgressBar,
        val label: TextView,
        val shutter: FrameLayout,
        val camera: ImageView,
        val cameraProgress: ProgressBar,
        val image: FrameLayout,
        val badge: TextView,
        val pasteText: FrameLayout,
        val textBadge: TextView,
        val selectAll: FrameLayout,
        val selectIcon: ImageView,
        val send: FrameLayout,
        val sendIcon: ImageView,
        val actions: Actions,
    ) {
        var gesture: Drag? = null
    }

    private class Drag(
        val fingerX: Float, val fingerY: Float, val startX: Int, val startY: Int, val area: Placement,
    ) {
        var moving = false
    }

    private data class Placement(
        val left: Int, val top: Int, val right: Int, val bottom: Int, val visibleBottom: Int,
    )

    fun show(style: PopupStyle, dockSizePercent: Int, actions: Actions, anchor: Rect?): Boolean {
        dismiss()
        val dock = style == PopupStyle.DOCK
        val scale = if (dock) dockSizePercent / 100f else 1f
        fun size(value: Int) = (value * scale).roundToInt()
        val iconSize = size(15)
        val selectSize = size(16)
        val cameraProgressSize = size(13)
        val root = FrameLayout(service).apply {
            clipChildren = false
            // Receive temporary clipboard window focus without highlighting the first button.
            isFocusableInTouchMode = true
            defaultFocusHighlightEnabled = false
            descendantFocusability = FrameLayout.FOCUS_BEFORE_DESCENDANTS
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val capsule = FrameLayout(service).apply {
            background = surface(CAPSULE, BORDER, radius = if (dock) size(22) else 28)
            elevation = dp(size(5)).toFloat()
            clipToOutline = true
        }
        val gear = control("Dictation settings", actions.settings)
        gear.addView(icon(R.drawable.mods_overlay_settings, iconSize).apply { setColorFilter(MUTED) }, centered(iconSize))

        val cancel = control("Cancel dictation", actions.cancel)
        cancel.addView(icon(R.drawable.mods_overlay_close, iconSize).apply { setColorFilter(MUTED) }, centered(iconSize))

        val wave = Wave(service, scale)
        val progress = progress(iconSize)
        val label = text().apply {
            textSize = 13f * scale
            maxLines = 2
            includeFontPadding = false
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        val waveformWidth = when (style) {
            PopupStyle.CARD -> 96
            PopupStyle.BAR -> 50
            PopupStyle.DOCK -> 64
        }
        val main = LinearLayout(service).apply {
            gravity = Gravity.CENTER
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(size(3)), 0, dp(size(3)), 0)
            contentDescription = "Recording. Stop and transcribe"
            setOnClickListener { actions.stop() }
            addView(wave, LinearLayout.LayoutParams(dp(size(waveformWidth)), dp(size(if (dock) 28 else 34))))
            addView(progress, LinearLayout.LayoutParams(dp(iconSize), dp(iconSize)).apply {
                if (style == PopupStyle.CARD) marginEnd = dp(6)
            })
            addView(label, LinearLayout.LayoutParams(-2, -2))
        }

        val camera = icon(R.drawable.mods_overlay_photo, iconSize)
        val cameraProgress = progress(cameraProgressSize)
        val shutter = control("Take a rear-camera photo", actions.photo).apply {
            addView(camera, centered(iconSize))
            addView(cameraProgress, centered(cameraProgressSize))
        }

        val badge = pasteBadge(scale)
        val image = historyControl("Paste a recent image", actions.image, R.drawable.mods_overlay_image, iconSize, badge, stacked = dock)
        val textBadge = pasteBadge(scale)
        val pasteText = historyControl("Paste recent text", actions.text, R.drawable.mods_overlay_text, iconSize, textBadge, stacked = dock)
        val selectIcon = icon(R.drawable.mods_overlay_select_all, selectSize)
        val selectAll = control("Select all draft text", actions.selectAll).apply { addView(selectIcon, centered(selectSize)) }

        val sendIcon = icon(R.drawable.mods_overlay_send, iconSize)
        val send = control("Auto Send off", actions.send).apply { addView(sendIcon, centered(iconSize)) }
        when (style) {
            PopupStyle.CARD -> {
                root.place(capsule, 206, 94, x = 4, y = 4)
                capsule.place(gear, 44, 46, x = 0, y = 2)
                capsule.place(main, 118, 48, x = 44, y = 0)
                capsule.place(cancel, 44, 46, x = 162, y = 2)
                capsule.place(View(service).apply {
                    setBackgroundColor(DIVIDER)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, 158, 1, x = 24, y = 47)
                capsule.place(shutter, 36, 44, x = 3, y = 48)
                capsule.place(image, 46, 44, x = 39, y = 48)
                capsule.place(pasteText, 46, 44, x = 85, y = 48)
                capsule.place(selectAll, 36, 44, x = 131, y = 48)
                capsule.place(send, 36, 44, x = 167, y = 48)
            }
            PopupStyle.BAR -> {
                root.place(capsule, 296, 48, x = 4, y = 4)
                capsule.place(gear, 28, 48, x = 0, y = 0)
                capsule.place(main, 58, 48, x = 28, y = 0)
                capsule.place(shutter, 30, 48, x = 86, y = 0)
                capsule.place(image, 46, 48, x = 116, y = 0)
                capsule.place(pasteText, 46, 48, x = 162, y = 0)
                capsule.place(selectAll, 30, 48, x = 208, y = 0)
                capsule.place(send, 30, 48, x = 238, y = 0)
                capsule.place(cancel, 28, 48, x = 268, y = 0)
            }
            PopupStyle.DOCK -> {
                val density = service.resources.displayMetrics.density
                val labelWidth = ceil(badge.paint.measureText("30/30") / density).toInt()
                val labelHeight = ceil(badge.lineHeight / density).toInt()
                val columnWidth = maxOf(size(48), labelWidth + size(8))
                val dockWidth = columnWidth * 2
                val headerHeight = size(38)
                val waveformPadding = size(3)
                val waveformRowHeight = size(32) + 2 * waveformPadding
                val waveformBottom = headerHeight + waveformRowHeight
                val historyTop = waveformBottom + size(4)
                val historyHeight = maxOf(size(44), labelHeight + size(24))
                val toolsHeight = size(44)
                val toolsTop = historyTop + historyHeight
                val sendTop = toolsTop + toolsHeight
                val sendHeight = size(40)
                val inset = size(4)
                root.place(capsule, dockWidth, sendTop + sendHeight, x = inset, y = inset)
                capsule.place(gear, columnWidth, headerHeight, x = 0, y = 0)
                capsule.place(cancel, columnWidth, headerHeight, x = columnWidth, y = 0)
                main.background = InsetDrawable(
                    surface(DOCK_WAVE, radius = size(18)),
                    dp(size(8)), dp(waveformPadding), dp(size(8)), dp(waveformPadding),
                )
                main.setPadding(0, 0, 0, 0)
                capsule.place(main, dockWidth, waveformRowHeight, x = 0, y = headerHeight)
                capsule.place(image, columnWidth, historyHeight, x = 0, y = historyTop)
                capsule.place(pasteText, columnWidth, historyHeight, x = columnWidth, y = historyTop)
                capsule.place(shutter, columnWidth, toolsHeight, x = 0, y = toolsTop)
                capsule.place(selectAll, columnWidth, toolsHeight, x = columnWidth, y = toolsTop)
                capsule.place(send, dockWidth, sendHeight, x = 0, y = sendTop)
                val dividerInset = size(16)
                capsule.place(View(service).apply {
                    setBackgroundColor(DIVIDER)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, dockWidth - 2 * dividerInset, 1, x = dividerInset, y = sendTop)
            }
        }

        val layout = WindowManager.LayoutParams(
            capsule.layoutParams.width + dp(size(4)) * 2, capsule.layoutParams.height + dp(size(4)) * 2,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            title = "Dictation popup"
            gravity = Gravity.TOP or Gravity.LEFT
            if (Build.VERSION.SDK_INT >= 30) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            val position = position(this, anchor)
            x = position.x
            y = position.y
        }
        val current = Controls(style, root, layout, main, wave, progress, label, shutter, camera,
            cameraProgress, image, badge, pasteText, textBadge, selectAll, selectIcon, send, sendIcon, actions)
        bindDrag(current)
        return try {
            root.alpha = 0f
            root.translationY = dp(5).toFloat()
            windows.addView(root, layout)
            overlay = current
            root.animate().alpha(1f).translationY(0f).setDuration(140).start()
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    fun reposition(anchor: Rect?) {
        val current = overlay ?: return
        if (current.gesture != null) return
        val position = position(current.layout, anchor)
        move(current, position.x, position.y)
    }

    private fun placement(layout: WindowManager.LayoutParams): Placement {
        val edge = dp(10)
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = windows.currentWindowMetrics
            val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            val left = bars.left + edge
            val top = bars.top + edge
            val bottom = (metrics.bounds.height() - bars.bottom - edge - layout.height).coerceAtLeast(top)
            val keyboard = metrics.windowInsets.getInsets(WindowInsets.Type.ime()).bottom
            return Placement(
                left, top,
                (metrics.bounds.width() - bars.right - edge - layout.width).coerceAtLeast(left),
                bottom,
                (metrics.bounds.height() - keyboard - edge - layout.height).coerceIn(top, bottom),
            )
        }
        val display = service.resources.displayMetrics
        val bottom = (display.heightPixels - edge - layout.height).coerceAtLeast(edge)
        return Placement(edge, edge, (display.widthPixels - edge - layout.width).coerceAtLeast(edge), bottom, bottom)
    }

    private fun position(layout: WindowManager.LayoutParams, anchor: Rect?): Point {
        val area = placement(layout)
        val saved = settings.popupPosition()
        val x = saved?.let { area.left + ((area.right - area.left) * it.x).roundToInt() } ?: area.right
        val y = saved?.let { area.top + ((area.bottom - area.top) * it.y).roundToInt() }
            ?: minOf(area.bottom - dp(64), anchor?.let { it.top - layout.height - dp(6) } ?: Int.MAX_VALUE)
        return Point(x, y.coerceIn(area.top, area.visibleBottom))
    }

    private fun move(current: Controls, x: Int, y: Int) {
        val layout = current.layout
        if (layout.x == x && layout.y == y) return
        layout.x = x
        layout.y = y
        runCatching { windows.updateViewLayout(current.root, layout) }
    }

    private fun bindDrag(current: Controls) {
        val slop = ViewConfiguration.get(service).scaledTouchSlop
        current.main.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    current.gesture = Drag(event.rawX, event.rawY, current.layout.x, current.layout.y, placement(current.layout))
                    view.isPressed = view.isClickable
                }
                MotionEvent.ACTION_MOVE -> current.gesture?.let { drag ->
                    val dx = event.rawX - drag.fingerX
                    val dy = event.rawY - drag.fingerY
                    if (!drag.moving && (abs(dx) > slop || abs(dy) > slop)) {
                        drag.moving = true
                        view.isPressed = false
                    }
                    if (drag.moving) {
                        val area = drag.area
                        move(current, (drag.startX + dx.roundToInt()).coerceIn(area.left, area.right),
                            (drag.startY + dy.roundToInt()).coerceIn(area.top, area.visibleBottom))
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val drag = current.gesture
                    current.gesture = null
                    view.isPressed = false
                    if (drag?.moving == true) {
                        val layout = current.layout
                        val area = drag.area
                        settings.savePopupPosition(
                            (layout.x - area.left).toFloat() / (area.right - area.left).coerceAtLeast(1),
                            (layout.y - area.top).toFloat() / (area.bottom - area.top).coerceAtLeast(1),
                        )
                    } else if (drag != null && view.isClickable) {
                        view.performClick()
                    }
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                    current.gesture?.let { if (it.moving) move(current, it.startX, it.startY) }
                    current.gesture = null
                    view.isPressed = false
                }
            }
            true
        }
    }

    suspend fun primaryImage(): ClipData? = primaryClip()
        ?.takeIf { it.description.hasMimeType("image/*") && it.getItemAt(0).uri != null }

    suspend fun primaryText(): String? = primaryClip()
        ?.takeUnless { it.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true }
        ?.getItemAt(0)?.text?.toString()?.takeIf(String::isNotBlank)

    private suspend fun primaryClip(): ClipData? {
        val current = overlay ?: return null
        val view = current.root
        val layout = current.layout
        val flags = layout.flags
        val clip = try {
            layout.flags = (flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()) or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            windows.updateViewLayout(view, layout)
            withTimeoutOrNull(330) {
                while (!view.hasWindowFocus()) delay(16)
                service.getSystemService(ClipboardManager::class.java).primaryClip
            }
        } catch (_: RuntimeException) {
            null
        } finally {
            layout.flags = flags
            if (overlay === current && view.isAttachedToWindow) runCatching { windows.updateViewLayout(view, layout) }
        }
        withTimeoutOrNull(150) {
            while (overlay === current && view.hasWindowFocus()) delay(16)
        }
        return clip
    }

    fun processing() = phase("Transcribing", retry = false)

    fun failed() = phase("Retry transcription", retry = true)

    private fun phase(value: String, retry: Boolean) {
        val current = overlay ?: return
        current.waveform.visibility = View.GONE
        current.progress.visibility = if (retry) View.GONE else View.VISIBLE
        current.label.text = if (retry && current.style != PopupStyle.CARD) "Retry" else value
        current.label.visibility = if (retry || current.style == PopupStyle.CARD) View.VISIBLE else View.GONE
        current.main.contentDescription = if (retry) "Transcription failed. Retry transcription" else value
        current.main.setOnClickListener(if (retry) View.OnClickListener { current.actions.retry() } else null)
        current.main.isClickable = retry
        for (button in listOf(current.shutter, current.image, current.pasteText, current.selectAll)) {
            button.isEnabled = false
            button.alpha = .45f
        }
    }

    fun update(level: Float) { overlay?.waveform?.add(level) }

    fun autoSend(enabled: Boolean) {
        val current = overlay ?: return
        current.sendIcon.setColorFilter(if (enabled) ACCENT else MUTED)
        val description = if (enabled) "Auto Send on" else "Auto Send off"
        current.send.contentDescription = description
        current.send.tooltipText = description
    }

    fun takingPhoto(busy: Boolean) {
        val current = overlay ?: return
        current.camera.visibility = if (busy) View.GONE else View.VISIBLE
        current.cameraProgress.visibility = if (busy) View.VISIBLE else View.GONE
        current.shutter.contentDescription = if (busy) "Taking photo" else "Take a rear-camera photo"
    }

    fun imageStatus(count: Int, position: Int?) {
        val current = overlay ?: return
        current.badge.text = if (position == null) count.toString() else "$position/$count"
        current.badge.setTextColor(if (position == null) MUTED else AMBER)
        val description = if (position == null) "Paste a recent image. $count available"
            else "Paste image $position of $count"
        current.image.contentDescription = description
        current.image.tooltipText = description
    }

    fun selectionActive(active: Boolean) {
        val current = overlay ?: return
        current.selectIcon.setColorFilter(if (active) ACCENT else INK)
        current.selectAll.isSelected = active
        val description = if (active) "Replace selected draft. Tap to deselect" else "Select all draft text"
        current.selectAll.contentDescription = description
        current.selectAll.tooltipText = description
    }

    fun textStatus(count: Int, position: Int?) {
        val current = overlay ?: return
        current.textBadge.text = if (position == null) count.toString() else "$position/$count"
        current.textBadge.setTextColor(if (position == null) MUTED else AMBER)
        val description = if (position == null) "Paste recent text. $count saved"
            else "Paste text $position of $count"
        current.pasteText.contentDescription = description
        current.pasteText.tooltipText = description
    }

    fun dismiss(animated: Boolean = false) {
        removeClosing()
        val old = overlay?.root ?: return
        overlay = null
        old.animate().cancel()
        if (!animated) {
            remove(old)
            return
        }
        closing = old
        val params = old.layoutParams as? WindowManager.LayoutParams
        if (params != null) {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            runCatching { windows.updateViewLayout(old, params) }
        }
        old.animate().alpha(0f).translationY(dp(4).toFloat()).setDuration(105).withEndAction {
            if (closing === old) {
                closing = null
                remove(old)
            }
        }.start()
    }

    private fun removeClosing() {
        val view = closing ?: return
        closing = null
        view.animate().cancel()
        remove(view)
    }

    private fun remove(view: View) {
        runCatching { windows.removeViewImmediate(view) }
    }

    private fun FrameLayout.place(view: View, width: Int, height: Int, x: Int, y: Int) {
        addView(view, FrameLayout.LayoutParams(dp(width), dp(height), Gravity.TOP or Gravity.LEFT).apply {
            leftMargin = dp(x)
            topMargin = dp(y)
        })
    }

    private fun centered(size: Int) = FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER)

    private fun control(description: String, click: () -> Unit) =
        FrameLayout(service).apply {
            contentDescription = description
            tooltipText = description
            isFocusable = true
            background = RippleDrawable(ColorStateList.valueOf(RIPPLE), null, surface(Color.WHITE))
            setOnClickListener { click() }
        }

    private fun pasteBadge(scale: Float) = text().apply {
        text = "0"
        maxLines = 1
        textSize = 10f * scale
        setTextColor(MUTED)
        fontFeatureSettings = "tnum"
    }

    private fun historyControl(description: String, click: () -> Unit, glyph: Int, glyphSize: Int, badge: TextView, stacked: Boolean) =
        control(description, click).apply {
            addView(LinearLayout(service).apply {
                orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                addView(icon(glyph, glyphSize), LinearLayout.LayoutParams(dp(glyphSize), dp(glyphSize)))
                addView(badge, LinearLayout.LayoutParams(-2, -2).apply {
                    if (stacked) topMargin = dp(3) else marginStart = dp(3)
                })
            }, FrameLayout.LayoutParams(-2, -1, Gravity.CENTER))
        }

    private fun icon(resource: Int, size: Int) = ImageView(service).apply {
        setImageResource(resource)
        maxWidth = dp(size)
        maxHeight = dp(size)
        setColorFilter(INK)
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun text() = TextView(service).apply {
        setTextColor(INK)
        textSize = 13f
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun progress(size: Int) = ProgressBar(service).apply {
        minimumWidth = dp(size)
        minimumHeight = dp(size)
        indeterminateTintList = ColorStateList.valueOf(ACCENT)
        visibility = View.GONE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun surface(color: Int, stroke: Int? = null, radius: Int = 28) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1).coerceAtLeast(1), stroke)
    }

    private fun dp(value: Int) = (service.resources.displayMetrics.density * value + 0.5f).toInt()

    private class Wave(context: Context, scale: Float) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ACCENT
            strokeWidth = resources.displayMetrics.density * 2 * scale
            strokeCap = Paint.Cap.ROUND
        }
        private val samples = FloatArray(23)
        private var cursor = 0

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        fun add(level: Float) {
            samples[cursor] = level
            cursor = (cursor + 1) % samples.size
            postInvalidateOnAnimation()
        }

        override fun onDraw(canvas: Canvas) {
            val center = height / 2f
            val step = width / (samples.size + 1f)
            for (index in samples.indices) {
                val x = step * (index + 1)
                val level = samples[(cursor + index) % samples.size]
                val amplitude = height * (.035f + level * .35f)
                paint.alpha = (142 + index * 4).coerceAtMost(255)
                canvas.drawLine(x, center - amplitude, x, center + amplitude, paint)
            }
        }
    }

    private companion object {
        val CAPSULE = 0xff141b24.toInt()
        val DOCK_WAVE = 0xff202d3a.toInt()
        val BORDER = 0xff364555.toInt()
        val DIVIDER = 0xff293541.toInt()
        val ACCENT = 0xff87d5ff.toInt()
        val INK = 0xfff0f5fc.toInt()
        val MUTED = 0xffa5b2c2.toInt()
        val AMBER = 0xffffd481.toInt()
        val RIPPLE = 0x315db7ff
    }
}
