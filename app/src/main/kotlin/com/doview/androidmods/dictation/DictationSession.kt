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
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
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
    private var textJob: Job? = null
    private var selectionJob: Job? = null
    private var selectedDraft: Composer.SelectedDraft? = null
    private var textHistory: Deferred<List<String>>? = null
    private var textChoices: List<String>? = null
    private var nextText = 0
    private var imageChoices: List<ClipData> = emptyList()
    private var imageObservation: ContentObserver? = null
    private var imageRefresh: Job? = null
    private var retained: Recording? = null
    private var destination: Destination? = null
    private var generation = 0
    private var foregroundType = 0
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
        val actions = WaveOverlay.Actions(
            settings = ::openSettings, stop = ::stop, cancel = { cancel() },
            photo = ::photo, image = ::image, text = ::pasteText, selectAll = ::selectAll,
            send = ::toggleSend, retry = ::retry,
        )
        if (!overlay.show(settings.popupStyle, settings.dockSizePercent, actions, composer.overlayAnchor(destination))) {
            cancel()
            return true
        }
        if (settings.minimizeKeyboard && destination != null) scope.launch {
            // Let the transient launcher shortcut return control to the composer before sending Back.
            delay(150)
            if (generation == id && recording && selectedDraft == null && selectionJob?.isActive != true &&
                composer.dismissVisibleKeyboard(destination)
            ) {
                delay(180)
                if (opened && generation == id) repositionOverlay()
            }
        }
        updateSend()
        onActivityChanged()
        watchImages()
        if (settings.history) textHistory = scope.async {
            val latest = try {
                service.mods.history.recentTexts(TEXT_LIMIT).distinct()
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                emptyList()
            }
            if (opened && generation == id && textChoices == null) overlay.textStatus(latest.size, null)
            latest
        }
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
        imageJob?.cancel()
        textJob?.cancel()
        overlay.processing()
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
        overlay.processing()
        val settings = settings()
        val text = try {
            val provider = withContext(Dispatchers.IO) { service.mods.settings.provider.read() }
            transcriber.transcribe(provider, recording.file, settings)
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            if (generation != id || !opened) return
            overlay.failed()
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
            selectionJob?.join()
            if (generation != id || !opened) return
            val target = destination
            val paused = service.mods.settings.isAutoSendPaused()
            if (paused) service.mods.settings.extendAutoSendPause(settings.autoSendMinutes)
            composer.insert(
                target, text, target != null && settings.sendInto(target.packageName, paused), settings.alwaysCopy,
                replace = selectedDraft,
            )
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

    fun cancel(animated: Boolean = true) {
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
        finish(animated = animated)
    }

    private fun finish(animated: Boolean = true) {
        stopWatchingImages()
        textJob?.cancel()
        selectionJob?.cancel()
        selectedDraft = null
        textHistory?.cancel()
        textHistory = null
        textChoices = null
        nextText = 0
        opened = false
        stopping = false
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
        if (!opened || stopping || imageJob?.isActive == true || textJob?.isActive == true ||
            selectionJob?.isActive == true
        ) return
        val id = generation
        imageJob = scope.launch {
            if (imageChoices.isEmpty()) {
                val clipboard = overlay.primaryImage()
                imageChoices = images.choices(settings().imageLimit, clipboard)
                overlay.imageStatus(imageChoices.size, null)
            }
            if (!opened || stopping || generation != id) return@launch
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

    private fun pasteText() {
        if (!opened || stopping || textJob?.isActive == true || imageJob?.isActive == true ||
            cameraJob?.isActive == true || selectionJob?.isActive == true
        ) return
        val target = destination
        if (target == null || composer.destination() != target || composer.passwordFocused()) {
            notice("Open a text field before pasting")
            return
        }
        val id = generation
        textJob = scope.launch {
            val choices = textChoices ?: run {
                val clipboard = overlay.primaryText()
                val recent = textHistory?.await().orEmpty()
                (listOfNotNull(clipboard) + recent).distinct().take(TEXT_LIMIT).also {
                    if (it.isNotEmpty()) textChoices = it
                }
            }
            if (!opened || generation != id) return@launch
            if (choices.isEmpty()) {
                overlay.textStatus(0, null)
                notice("No clipboard text or saved dictations")
                return@launch
            }
            overlay.textStatus(choices.size, nextText + 1)
            if (composer.pasteText(target, choices[nextText])) {
                nextText = (nextText + 1) % choices.size
                overlay.textStatus(choices.size, nextText + 1)
                selectedDraft = null
                overlay.selectionActive(false)
            } else notice("This field could not accept the text")
        }
    }

    private fun selectAll() {
        if (!opened || stopping || selectionJob?.isActive == true || imageJob?.isActive == true ||
            textJob?.isActive == true || cameraJob?.isActive == true
        ) return
        val target = destination
        val selected = selectedDraft
        if (selected != null) {
            composer.clearSelection(target, selected)
            selectedDraft = null
            overlay.selectionActive(false)
            return
        }
        val id = generation
        selectionJob = scope.launch {
            val draft = composer.selectAll(target)
            if (!opened || generation != id) return@launch
            selectedDraft = draft
            overlay.selectionActive(draft != null)
            if (draft == null) notice("Could not select text in this field")
        }
    }

    private fun photo() {
        if (Build.VERSION.SDK_INT < 28 || !recording || cameraJob?.isActive == true ||
            textJob?.isActive == true || selectionJob?.isActive == true
        ) return
        if (service.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            notice("Allow camera access in Android Mods")
            return
        }
        val target = destination
        cameraJob = scope.launch {
            overlay.takingPhoto(true)
            try {
                check(promote(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA))
                @Suppress("DEPRECATION")
                val rotation = service.getSystemService(WindowManager::class.java).defaultDisplay?.rotation ?: Surface.ROTATION_0
                val clip = withTimeout(5000) { OverlayRearCamera.capture(service, rotation) {} }
                if (!composer.pasteImage(target, clip)) {
                    service.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip)
                    notice("Photo copied to the clipboard")
                }
            } catch (failure: Exception) {
                if (failure is CancellationException && !opened) throw failure
                notice("Could not capture a photo")
            } finally {
                if (recording) promote(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                overlay.takingPhoto(false)
            }
        }
    }

    fun repositionOverlay() {
        if (opened) overlay.reposition(composer.overlayAnchor(destination))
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

    private companion object {
        const val TEXT_LIMIT = 10
    }
}
