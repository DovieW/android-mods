package com.doview.androidmods.core

/** Recognizes playback controls for messaging apps that may play audio outside a media session. */
object InAppPlayback {
    private val messagingApps = setOf(
        "com.whatsapp", "com.whatsapp.w4b",
        "com.google.android.apps.messaging", "com.microsoft.teams",
        "org.telegram.messenger", "org.telegram.messenger.web",
    )
    private val pauseLabels = setOf(
        "pause", "pause audio", "pause audio attachment", "pause audio message", "pause audio playback",
        "pause media", "pause message", "pause playback", "pause video",
        "pause voice message", "pause voice note", "pause voice recording",
    )

    fun checksControls(packageName: String) = packageName in messagingApps

    fun isPauseControl(description: CharSequence?, text: CharSequence?, isButton: Boolean): Boolean =
        description.isPauseLabel() || (isButton && text.isPauseLabel())

    private fun CharSequence?.isPauseLabel() = this?.trim()?.toString()?.lowercase() in pauseLabels
}
