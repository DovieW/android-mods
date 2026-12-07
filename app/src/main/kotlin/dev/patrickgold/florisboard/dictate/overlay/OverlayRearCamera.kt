package dev.patrickgold.florisboard.dictate.overlay

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.view.Surface
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@androidx.annotation.RequiresApi(28)
object OverlayRearCamera {
    private const val METERING_TIMEOUT_MS = 1_500L

    suspend fun capture(context: Context, displayRotation: Int, onTakingPhoto: () -> Unit): ClipData {
        val manager = context.getSystemService(CameraManager::class.java) ?: throw IOException("Camera unavailable")
        val rear = manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_BACK
        } ?: throw IOException("No rear camera")
        val characteristics = manager.getCameraCharacteristics(rear)
        val outputs = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val size = outputs?.getOutputSizes(ImageFormat.JPEG)?.minByOrNull { abs(maxOf(it.width, it.height) - 1600) }
            ?: throw IOException("Rear camera has no JPEG output")
        val previewSize = outputs.getOutputSizes(ImageFormat.YUV_420_888)
            ?.minByOrNull { abs(it.width - 640) + abs(it.height - 480) }
        val afModes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        val afMode = when {
            afModes == null -> null
            CaptureRequest.CONTROL_AF_MODE_AUTO in afModes -> CaptureRequest.CONTROL_AF_MODE_AUTO
            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE in afModes -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            else -> null
        }
        val afRegion = if (afMode != null && (characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0) > 0) {
            characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let { sensor ->
                val halfWidth = (sensor.width() / 6).coerceAtLeast(1)
                val halfHeight = (sensor.height() / 6).coerceAtLeast(1)
                MeteringRectangle(Rect(
                    sensor.centerX() - halfWidth, sensor.centerY() - halfHeight,
                    sensor.centerX() + halfWidth, sensor.centerY() + halfHeight,
                ), MeteringRectangle.METERING_WEIGHT_MAX)
            }
        } else null
        val sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        val rotationDegrees = when (displayRotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val orientation = (sensorOrientation - rotationDegrees + 360) % 360
        val jpeg = openCamera(manager, rear, context).use { device ->
            ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 2).use { reader ->
                val metered = previewSize?.let {
                    captureWithMetering(context, device, reader, it, orientation, afMode, afRegion, onTakingPhoto)
                }
                metered ?: startSession(device, listOf(reader.surface), context).use { session ->
                    captureJpeg(device, session, reader, orientation, onTakingPhoto)
                }
            }
        }
        return withContext(Dispatchers.IO) {
            val directory = File(context.cacheDir, "dictation-camera").apply { mkdirs() }
            // Keep the few most recent image URIs readable while receiving apps import them.
            directory.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(3).forEach { it.delete() }
            val photo = File.createTempFile("rear-", ".jpg", directory)
            try {
                photo.writeBytes(jpeg)
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.media_file_provider", photo)
                ClipData("Photo", arrayOf("image/jpeg"), ClipData.Item(uri))
            } catch (e: Exception) {
                photo.delete()
                throw e
            }
        }
    }

    private suspend fun captureWithMetering(
        context: Context,
        camera: CameraDevice,
        jpeg: ImageReader,
        previewSize: Size,
        orientation: Int,
        afMode: Int?,
        afRegion: MeteringRectangle?,
        onTakingPhoto: () -> Unit,
    ): ByteArray? {
        val handler = Handler(Looper.getMainLooper())
        return ImageReader.newInstance(previewSize.width, previewSize.height, ImageFormat.YUV_420_888, 3).use { preview ->
            // Drain preview buffers without displaying or saving them so the camera can meter each frame.
            preview.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, handler)
            val session = try {
                startSession(camera, listOf(preview.surface, jpeg.surface), context)
            } catch (_: SessionUnavailable) {
                return null
            }
            session.use {
                val settled = withTimeoutOrNull(METERING_TIMEOUT_MS) {
                    awaitMetering(camera, session, preview.surface, afMode, afRegion, handler)
                    true
                } == true
                captureJpeg(camera, session, jpeg, orientation, onTakingPhoto, afMode, afRegion)
            }
        }
    }

    private suspend fun awaitMetering(
        camera: CameraDevice,
        session: CameraCaptureSession,
        surface: Surface,
        afMode: Int?,
        afRegion: MeteringRectangle?,
        handler: Handler,
    ): Unit = suspendCancellableCoroutine { continuation ->
        val preview = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(surface)
            applyFocus(afMode, afRegion)
        }
        val repeating = preview.build()
        val trigger = if (afMode != null) {
            preview.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
            preview.build()
        } else null
        var triggerProcessed = trigger == null
        val callback = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(
                session: CameraCaptureSession,
                request: CaptureRequest,
                result: TotalCaptureResult,
            ) {
                if (request === trigger) triggerProcessed = true
                if (continuation.isActive && triggerProcessed && meteringSettled(
                    autofocus = afMode != null,
                    focus = result.get(CaptureResult.CONTROL_AF_STATE),
                    exposure = result.get(CaptureResult.CONTROL_AE_STATE),
                )) continuation.resume(Unit)
            }
        }
        session.setRepeatingRequest(repeating, callback, handler)
        if (trigger != null) session.capture(trigger, callback, handler)
    }

    internal fun meteringSettled(autofocus: Boolean, focus: Int?, exposure: Int?): Boolean {
        val focusFinished = !autofocus || focus == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
            focus == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
        val exposed = exposure == null || exposure == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
            exposure == CaptureResult.CONTROL_AE_STATE_LOCKED || exposure == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED
        return focusFinished && exposed
    }

    private fun CaptureRequest.Builder.applyFocus(mode: Int?, region: MeteringRectangle?) {
        if (mode != null) set(CaptureRequest.CONTROL_AF_MODE, mode)
        if (region != null) set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
    }

    private class SessionUnavailable : IOException("Camera session unavailable")

    @SuppressLint("MissingPermission")
    private suspend fun openCamera(manager: CameraManager, id: String, context: Context): CameraDevice =
        suspendCancellableCoroutine { continuation ->
            manager.openCamera(id, context.mainExecutor, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    continuation.resume(camera) { _, device, _ -> device.close() }
                }

                override fun onDisconnected(camera: CameraDevice) = onError(camera, ERROR_CAMERA_DEVICE)

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (continuation.isActive) continuation.resumeWithException(IOException("Camera error $error"))
                }
            })
        }

    private suspend fun startSession(camera: CameraDevice, surfaces: List<Surface>, context: Context): CameraCaptureSession =
        suspendCancellableCoroutine { continuation ->
            val callback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    continuation.resume(session) { _, unused, _ -> unused.close() }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    session.close()
                    if (continuation.isActive) continuation.resumeWithException(SessionUnavailable())
                }
            }
            camera.createCaptureSession(SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                surfaces.map { OutputConfiguration(it) },
                context.mainExecutor,
                callback,
            ))
        }

    private suspend fun captureJpeg(
        camera: CameraDevice,
        session: CameraCaptureSession,
        reader: ImageReader,
        orientation: Int,
        onTakingPhoto: () -> Unit,
        afMode: Int? = null,
        afRegion: MeteringRectangle? = null,
    ): ByteArray = suspendCancellableCoroutine { continuation ->
        val handler = Handler(Looper.getMainLooper())
        reader.setOnImageAvailableListener({ source ->
            if (continuation.isActive) {
                val bytes = source.acquireNextImage()?.use { image ->
                    val buffer = image.planes[0].buffer
                    ByteArray(buffer.remaining()).also { buffer.get(it) }
                }
                if (bytes != null) continuation.resume(bytes)
            }
        }, handler)
        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            addTarget(reader.surface)
            applyFocus(afMode, afRegion)
            set(CaptureRequest.JPEG_ORIENTATION, orientation)
        }.build()
        onTakingPhoto()
        session.capture(request, object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                if (continuation.isActive) continuation.resumeWithException(IOException("Still capture failed"))
            }
        }, handler)
    }
}
