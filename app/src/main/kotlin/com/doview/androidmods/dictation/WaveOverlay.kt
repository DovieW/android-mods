package com.doview.androidmods.dictation

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

internal class WaveOverlay(private val service: AccessibilityService) {
    private val windows = service.getSystemService(WindowManager::class.java)
    private var root: LinearLayout? = null
    private var parameters: WindowManager.LayoutParams? = null
    private var volume: Wave? = null
    private var status: TextView? = null
    private var send: TextView? = null
    private var image: TextView? = null
    private var camera: TextView? = null
    private var retry: TextView? = null

    data class Actions(
        val settings: () -> Unit, val stop: () -> Unit, val cancel: () -> Unit,
        val photo: () -> Unit, val image: () -> Unit, val send: () -> Unit, val retry: () -> Unit,
    )

    fun show(actions: Actions): Boolean {
        dismiss()
        val container = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val top = LinearLayout(service).apply { gravity = Gravity.CENTER }
        top.addView(button("×", "Cancel", actions.cancel))
        val row = LinearLayout(service).apply { gravity = Gravity.CENTER }
        row.addView(button("⚙", "Settings", actions.settings))
        row.addView(LinearLayout(service).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            background = rounded(0xff202735.toInt())
            setOnClickListener { actions.stop() }
            addView(Wave(service).also { volume = it }, LinearLayout.LayoutParams(dp(92), dp(40)))
            addView(label("Listening").also { status = it })
        })
        val tools = LinearLayout(service).apply { gravity = Gravity.CENTER }
        tools.addView(button("◉", "Take photo", actions.photo).also { camera = it })
        tools.addView(button("▧", "Paste image", actions.image).also { image = it })
        tools.addView(button("↵", "Toggle Auto Send", actions.send).also { send = it })
        tools.addView(button("Retry", "Retry transcription", actions.retry).also {
            retry = it
            it.visibility = View.GONE
        })
        container.addView(top)
        container.addView(row)
        container.addView(tools)
        val layout = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(60)
        }
        return try {
            container.alpha = 0f
            windows.addView(container, layout)
            root = container
            parameters = layout
            container.animate().alpha(1f).setDuration(120).start()
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    suspend fun primaryImage(): ClipData? {
        val view = root ?: return null
        val layout = parameters ?: return null
        val flags = layout.flags
        return try {
            layout.flags = (flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()) or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            windows.updateViewLayout(view, layout)
            withTimeoutOrNull(330) {
                while (!view.hasWindowFocus()) delay(16)
                service.getSystemService(ClipboardManager::class.java).primaryClip
                    ?.takeIf { it.description.hasMimeType("image/*") && it.getItemAt(0).uri != null }
            }
        } catch (_: RuntimeException) {
            null
        } finally {
            layout.flags = flags
            if (view === root && view.isAttachedToWindow) runCatching { windows.updateViewLayout(view, layout) }
        }
    }

    private fun label(text: String) = TextView(service).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 14f
        gravity = Gravity.CENTER
        minHeight = dp(43)
    }

    private fun button(text: String, description: String, click: () -> Unit) =
        label(text).apply {
            contentDescription = description
            setPadding(dp(12), 0, dp(12), 0)
            background = rounded(0xff202735.toInt())
            setOnClickListener { click() }
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
        }

    fun status(value: String, canRetry: Boolean = false) {
        status?.text = value
        retry?.visibility = if (canRetry) View.VISIBLE else View.GONE
    }

    fun update(level: Float) { volume?.add(level) }

    fun autoSend(enabled: Boolean) { send?.setTextColor(if (enabled) 0xff69bbff.toInt() else Color.WHITE) }

    fun photoStatus(value: String) { camera?.text = value }

    fun imageStatus(count: Int, position: Int?) {
        image?.text = "▧ ${position ?: count}"
        image?.setTextColor(if (position == null) Color.WHITE else 0xffffdb84.toInt())
    }

    fun dismiss(animated: Boolean = false) {
        val old = root
        root = null
        parameters = null
        volume = null
        status = null
        image = null
        camera = null
        send = null
        retry = null
        if (old == null) return
        old.animate().cancel()
        if (animated) old.animate().alpha(0f).setDuration(100)
            .withEndAction { runCatching { windows.removeViewImmediate(old) } }.start()
        else runCatching { windows.removeViewImmediate(old) }
    }

    private fun rounded(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(24).toFloat()
    }

    private fun dp(value: Int) = (service.resources.displayMetrics.density * value).toInt()

    private class Wave(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xff72c5ff.toInt()
            strokeWidth = resources.displayMetrics.density * 2
            strokeCap = Paint.Cap.ROUND
        }
        private val samples = FloatArray(20)
        private var cursor = 0

        fun add(level: Float) {
            samples[cursor] = level
            cursor = (cursor + 1) % samples.size
            postInvalidateOnAnimation()
        }

        override fun onDraw(canvas: Canvas) {
            val center = height / 2f
            for (index in samples.indices) {
                val x = width * (index + 1f) / (samples.size + 1)
                val amplitude = (1f + samples[(cursor + index) % samples.size] * height * .37f)
                canvas.drawLine(x, center - amplitude, x, center + amplitude, paint)
            }
        }
    }
}
