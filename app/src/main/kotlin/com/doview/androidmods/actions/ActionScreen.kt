package com.doview.androidmods.actions

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.Base64
import com.doview.androidmods.platform.Destination
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class ActionImage(val dataUrl: String)

internal suspend fun captureActionWindow(service: AccessibilityService, window: Destination?): ActionImage? {
    if (Build.VERSION.SDK_INT < 34 || window == null || window.windowId < 0 ||
        service.getSystemService(KeyguardManager::class.java).isKeyguardLocked
    ) return null
    return withTimeoutOrNull(650) {
        suspendCancellableCoroutine { result ->
            try {
                service.takeScreenshotOfWindow(window.windowId, Dispatchers.Default.asExecutor(),
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                            val image = screenshot.hardwareBuffer.use { buffer ->
                                if (!result.isActive) return
                                runCatching {
                                    val bitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                                        ?: return@runCatching null
                                    try { encodeActionImage(bitmap) } finally { bitmap.recycle() }
                                }.getOrNull()
                            }
                            result.resume(image)
                        }

                        override fun onFailure(errorCode: Int) { result.resume(null) }
                    },
                )
            } catch (_: SecurityException) {
                result.resume(null)
            } catch (_: IllegalStateException) {
                result.resume(null)
            }
        }
    }
}

internal suspend fun readActionEvalImage(context: Context, uri: Uri): ActionImage? = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    if (longest <= 0) return@withContext null
    var sample = 1
    while (longest / sample > 1_800) sample *= 2
    val bitmap = resolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: return@withContext null
    try { encodeActionImage(bitmap) } finally { bitmap.recycle() }
}

private fun encodeActionImage(source: Bitmap): ActionImage? {
    val copy = source.copy(Bitmap.Config.ARGB_8888, false) ?: return null
    val ratio = (900f / maxOf(copy.width, copy.height)).coerceAtMost(1f)
    val scaled = if (ratio < 1f) Bitmap.createScaledBitmap(
        copy, (copy.width * ratio).roundToInt().coerceAtLeast(1), (copy.height * ratio).roundToInt().coerceAtLeast(1), true,
    ) else copy
    return try {
        val output = ByteArrayOutputStream()
        if (scaled.compress(Bitmap.CompressFormat.JPEG, 66, output) && output.size() <= 160_000) {
            ActionImage("data:image/jpeg;base64," + Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP))
        } else null
    } finally {
        if (scaled !== copy) scaled.recycle()
        copy.recycle()
    }
}
