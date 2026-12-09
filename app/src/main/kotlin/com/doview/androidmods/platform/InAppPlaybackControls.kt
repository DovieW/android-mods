package com.doview.androidmods.platform

import android.media.AudioManager
import android.view.accessibility.AccessibilityNodeInfo
import com.doview.androidmods.core.InAppPlayback

internal object InAppPlaybackControls {
    fun isPlaying(root: AccessibilityNodeInfo, packageName: String, audio: AudioManager): Boolean {
        if (!InAppPlayback.checksControls(packageName)) return false
        if (root.findAccessibilityNodeInfosByText("Pause").any { isPauseControl(it, packageName) }) return true
        // Audio activity limits the tree search. The foreground app's own controls identify the player.
        return (audio.isMusicActive || audio.activePlaybackConfigurations.isNotEmpty()) &&
            hasVisiblePauseControl(root, packageName)
    }

    // Compose can expose virtual children without including them in Android's text search.
    fun hasVisiblePauseControl(root: AccessibilityNodeInfo, packageName: String): Boolean =
        Composer.nodes(root, limit = 200).any { isPauseControl(it, packageName) }

    private fun isPauseControl(node: AccessibilityNodeInfo, packageName: String): Boolean {
        if (node.packageName?.toString() != packageName || !node.isVisibleToUser || !node.isEnabled) return false
        val isButton = node.className?.endsWith("Button") == true
        val description = node.contentDescription
        if (InAppPlayback.isAttachedVoiceNotePlaying(packageName, description)) return true
        if (!InAppPlayback.isPauseControl(description, if (isButton) node.text else null, isButton)) return false
        // Compose can expose the label as a child of the actual button.
        return node.isClickable || isButton || node.parent?.let { parent ->
            parent.packageName?.toString() == packageName && parent.isEnabled && parent.isClickable
        } == true
    }
}
