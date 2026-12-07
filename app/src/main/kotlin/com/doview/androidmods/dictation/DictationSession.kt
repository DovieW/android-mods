package com.doview.androidmods.dictation

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.view.Surface
import android.view.WindowManager
import android.widget.Toast
import com.doview.androidmods.core.DictationSettings
import com.doview.androidmods.mods
import com.doview.androidmods.platform.Composer
import com.doview.androidmods.platform.Destination
import dev.patrickgold.florisboard.app.FlorisAppActivity
import dev.patrickgold.florisboard.dictate.overlay.OverlayRearCamera
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal class DictationSession(
    private val service: AccessibilityService,
    private val composer: Composer,
    private val scope: CoroutineScope,
    private val onActivityChanged: () -> Unit,
) {
    private val overlay = WaveOverlay(service)
    private val images = ImagePicker(service)
    private val transcriber by lazy(::Transcriber)
    private var capture: PcmCapture? = null
    private var request: Job? = null
    private var cameraJob: Job? = null
    private var imageJob: Job? = null
    private var imageChoices: List<ClipData> = emptyList()
    private var imageObservation: ContentObserver? = null
    private var imageRefresh: Job? = null
    private var retained: Recording? = null
    private var destination: Destination? = null
    private var generation = 0
    private var foregroundType = 0
    private var previousKeyboardMode: Int? = null
    private var failedStored = false
    private var opened = false
    private var stopping = false

    val recording get() = capture != null || (opened && foregroundType != 0 && !stopping)

    private fun settings() = service.mods.config.value?.dictation ?: DictationSettings(enabled = false)

    fun toggle(allowFallback: Boolean = false): Boolean {
        if (recording) {
            stop()
        } else if (opened) {
            if (request?.isActive != true && retained != null) retry()
        } else {
            return start(allowFallback)
        }
        return true
    }

    private fun start(allowFallback: Boolean): Boolean {
        val settings = settings()
        if (!settings.enabled || composer.passwordFocused()) return true
        if (service.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            notice("Allow microphone access in Android Mods")
            return true
        }
        if (!promote(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)) {
            if (!allowFallback) notice("Android did not allow microphone capture")
            return false
        }
        val id = ++generation
        opened = true
        stopping = false
        failedStored = false
        images.reset()
        imageChoices = emptyList()
        destination = composer.destination()?.takeUnless { it.packageName == service.packageName }
        if (settings.minimizeKeyboard) hideKeyboard()
        if (!overlay.show(WaveOverlay.Actions(::openSettings, ::stop, ::cancel, ::photo, ::image, ::toggleSend, ::retry))) {
            cancel()
            return true
        }
        updateSend()
        onActivityChanged()
        watchImages()
        request = scope.launch {
            try {
                val input = PcmCapture.start(service, service.mods.appScope) { amplitude ->
                    service.mods.appScope.launch {
                        if (generation == id && opened && !stopping) overlay.update(amplitude)
                    }
                }
                if (generation != id || !opened) {
                    delete(input.finish().file)
                    return@launch
                }
                capture = input
                if (stopping) {
                    capture = null
                    complete(id, input)
                }
            } catch (failure: Throwable) {
                if (failure is CancellationException) throw failure
                if (generation == id) {
                    cancel()
                    notice("Microphone capture failed")
                }
            }
        }
        return true
    }

    fun stop() {
        if (!opened || stopping) return
        stopping = true
        cameraJob?.cancel()
        overlay.status("Transcribing")
        val input = capture ?: return
        capture = null
        val id = generation
        request = scope.launch { complete(id, input) }
    }

    private suspend fun complete(id: Int, input: PcmCapture) {
        val result = try {
            input.finish()
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            if (generation == id) {
                cancel()
                notice("Could not finish the recording")
            }
            return
        }
        if (generation != id || !opened) {
            delete(result.file)
            return
        }
        releaseForeground()
        restoreKeyboard()
        onActivityChanged()
        if (settings().skipSilence && result.quiet) {
            delete(result.file)
            finish()
            notice("No speech detected")
            return
        }
        retained = result
        submit(id, result)
    }

    private fun retry() {
        val recording = retained ?: return
        if (request?.isActive == true || !opened) return
        val id = generation
        request = scope.launch { submit(id, recording) }
    }

    private suspend fun submit(id: Int, recording: Recording) {
        overlay.status("Transcribing")
        val settings = settings()
        val text = try {
            val provider = withContext(Dispatchers.IO) { service.mods.settings.provider.read() }
            transcriber.transcribe(provider, recording.file, settings)
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            if (generation != id || !opened) return
            overlay.status("Transcription failed", canRetry = true)
            if (settings.history && settings.saveAudio && !failedStored) {
                failedStored = runCatching {
                    service.mods.history.prepare()
                    service.mods.history.save("Recording awaiting transcription", recording.file, failed = true).audioSaved
                }.getOrDefault(false)
            }
            return
        }
        if (generation != id || !opened) return
        if (text.isNotBlank()) {
            val target = destination
            val paused = service.mods.settings.isAutoSendPaused()
            if (paused) service.mods.settings.extendAutoSendPause(settings.autoSendMinutes)
            composer.insert(target, text, target != null && settings.sendInto(target.packageName, paused), settings.alwaysCopy)
        }
        retained = null
        finish()
        service.mods.appScope.launch {
            try {
                if (text.isNotBlank() && settings.history) {
                    service.mods.history.prepare()
                    val result = service.mods.history.save(text, recording.file.takeIf { settings.saveAudio })
                    if (!result.audioSaved) notice("Transcript saved. Audio could not be kept.")
                }
            } catch (_: Exception) {
                notice("Could not save dictation history")
            } finally {
                delete(recording.file)
            }
        }
    }

    fun cancel() {
        generation++
        cameraJob?.cancel()
        imageJob?.cancel()
        if (stopping) {
            // The recorder's completing coroutine owns the stopped file until it returns.
            if (retained != null) request?.cancel()
        }
        capture?.let { input ->
            input.stop()
            service.mods.appScope.launch {
                runCatching { input.finish() }.getOrNull()?.file?.let { delete(it) }
            }
        }
        capture = null
        retained?.file?.let { file -> service.mods.appScope.launch { delete(file) } }
        retained = null
        finish(animated = false)
    }

    private fun finish(animated: Boolean = true) {
        stopWatchingImages()
        opened = false
        stopping = false
        restoreKeyboard()
        releaseForeground()
        overlay.dismiss(animated)
        onActivityChanged()
    }

    private fun updateSend() {
        overlay.autoSend(destination?.packageName?.let { settings().sendInto(it, service.mods.settings.isAutoSendPaused()) } ?: false)
    }

    private fun toggleSend() {
        service.mods.settings.toggleAutoSendPause(settings().autoSendMinutes)
        updateSend()
    }

    private fun watchImages() {
        val observe = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                imageRefresh?.cancel()
                imageRefresh = scope.launch {
                    delay(120)
                    if (imageChoices.isEmpty()) overlay.imageStatus(images.choices(settings().imageLimit).size, null)
                }
            }
        }
        imageObservation = observe
        runCatching {
            service.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observe)
        }
        imageRefresh = scope.launch { overlay.imageStatus(images.choices(settings().imageLimit).size, null) }
    }

    private fun stopWatchingImages() {
        imageObservation?.let { service.contentResolver.unregisterContentObserver(it) }
        imageObservation = null
        imageRefresh?.cancel()
    }

    private fun image() {
        if (imageJob?.isActive == true) return
        val id = generation
        imageJob = scope.launch {
            if (imageChoices.isEmpty()) {
                val clipboard = overlay.primaryImage()
                imageChoices = images.choices(settings().imageLimit, clipboard)
                overlay.imageStatus(imageChoices.size, null)
            }
            if (!opened || generation != id) return@launch
            val options = imageChoices
            if (options.isEmpty()) {
                notice("No available clipboard image or screenshot")
                return@launch
            }
            val image = options[images.position() % options.size]
            if (composer.pasteImage(destination, image)) {
                images.advance(options.size)
                overlay.imageStatus(options.size, images.position() + 1)
            } else notice("This field could not accept the image")
        }
    }

    private fun photo() {
        if (Build.VERSION.SDK_INT < 28 || !recording || cameraJob?.isActive == true) return
        if (service.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            notice("Allow camera access in Android Mods")
            return
        }
        val target = destination
        cameraJob = scope.launch {
            overlay.photoStatus("Focusing")
            try {
                check(promote(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA))
                @Suppress("DEPRECATION")
                val rotation = service.getSystemService(WindowManager::class.java).defaultDisplay?.rotation ?: Surface.ROTATION_0
                val clip = withTimeout(5000) { OverlayRearCamera.capture(service, rotation) { overlay.photoStatus("Capturing") } }
                if (!composer.pasteImage(target, clip)) {
                    service.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip)
                    notice("Photo copied to the clipboard")
                }
            } catch (failure: Exception) {
                if (failure is CancellationException && !opened) throw failure
                notice("Could not capture a photo")
            } finally {
                if (recording) promote(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                overlay.photoStatus("◉")
            }
        }
    }

    private fun hideKeyboard() {
        val controller = service.softKeyboardController
        previousKeyboardMode = controller.showMode
        controller.showMode = AccessibilityService.SHOW_MODE_HIDDEN
    }

    private fun restoreKeyboard() {
        previousKeyboardMode?.let {
            service.softKeyboardController.showMode = it
            previousKeyboardMode = null
        }
    }

    private fun promote(type: Int): Boolean = runCatching {
        val manager = service.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("dictate_overlay_recording", "Recording", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(service, "dictate_overlay_recording")
            .setContentTitle("Dictation is recording")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) service.startForeground(0xD1C7, notification, type)
        else service.startForeground(0xD1C7, notification)
        foregroundType = type
    }.isSuccess

    private fun releaseForeground() {
        if (foregroundType != 0) service.stopForeground(AccessibilityService.STOP_FOREGROUND_REMOVE)
        foregroundType = 0
    }

    private fun openSettings() {
        cancel()
        service.startActivity(Intent(service, FlorisAppActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("screen", "dictation"))
    }

    private fun notice(message: String) = Toast.makeText(service, message, Toast.LENGTH_SHORT).show()

    private suspend fun delete(file: File) = withContext(Dispatchers.IO) { file.delete() }
}
