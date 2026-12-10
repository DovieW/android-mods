package dev.patrickgold.florisboard.mods.recovery

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Runs the already-paired Shizuku flow through its own Wireless debugging card. */
internal class ShizukuRecovery(
    private val service: AccessibilityService,
    private val available: () -> Boolean,
) {
    suspend fun start(launch: Intent, ready: suspend () -> Boolean): Boolean? {
        val component = launch.component ?: return null
        if (component.packageName != RecoveryReminders.SHIZUKU ||
            component.className != "moe.shizuku.manager.MainActivity"
        ) return null
        val labels = wirelessLabels() ?: return null
        val previous = service.rootInActiveWindow ?: return null
        if (isShizuku(previous) || !canContinue()) return null
        val previousWindow = previous.windowId
        if (runCatching { service.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)) }.isFailure) {
            return false
        }

        val homeWindow = withTimeoutOrNull(3_500L) {
            while (canContinue()) {
                val root = service.rootInActiveWindow
                if (root != null && isShizuku(root)) {
                    val button = wirelessStartButton(root, labels.first, labels.second)
                    if (button != null && canContinue()) {
                        return@withTimeoutOrNull root.windowId.takeIf { pressWirelessStart(button) }
                    }
                } else if (root != null && root.windowId != previousWindow) {
                    break
                }
                delay(125)
            }
            null
        } ?: return false

        val started = withTimeoutOrNull(10_000L) {
            while (canContinue()) {
                if (ready()) return@withTimeoutOrNull true
                if (service.rootInActiveWindow?.let(::isShizuku) == false) break
                delay(500)
            }
            false
        } == true
        if (!started) return false

        // Shizuku closes its own progress activity on success. Leave its home screen only.
        withTimeoutOrNull(4_000L) {
            while (canContinue()) {
                val root = service.rootInActiveWindow
                if (root != null) {
                    if (!isShizuku(root)) break
                    if (root.windowId == homeWindow && hasHeading(root, labels.first)) {
                        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                        break
                    }
                }
                delay(125)
            }
        }
        return true
    }

    private fun canContinue() = available() && RecoveryReminders.onWifi(service)

    private fun isShizuku(node: AccessibilityNodeInfo) =
        node.packageName?.toString() == RecoveryReminders.SHIZUKU

    private fun pressWirelessStart(button: AccessibilityNodeInfo): Boolean = button.performAction(AccessibilityNodeInfo.ACTION_CLICK)

    private fun wirelessStartButton(root: AccessibilityNodeInfo, heading: String, label: String) =
        root.findAccessibilityNodeInfosByViewId("android:id/button1").singleOrNull { button ->
            isShizuku(button) && button.windowId == root.windowId && button.isEnabled &&
                button.isVisibleToUser && button.isClickable && button.text?.toString().equals(label, ignoreCase = true) &&
                button.parent?.let { isShizuku(it) && hasHeading(it, heading) } == true
        }

    private fun hasHeading(root: AccessibilityNodeInfo, heading: String) =
        root.findAccessibilityNodeInfosByText(heading).any {
            isShizuku(it) && it.isVisibleToUser && it.text?.toString() == heading
        }

    @SuppressLint("DiscouragedApi") // Use the installed app's localized labels for its fixed Settings card.
    private fun wirelessLabels(): Pair<String, String>? = runCatching {
        val pkg = RecoveryReminders.SHIZUKU
        val resources = service.packageManager.getResourcesForApplication(pkg)
        fun label(name: String) = resources.getString(resources.getIdentifier(name, "string", pkg))
        label("home_wireless_adb_title") to label("home_root_button_start")
    }.getOrNull()
}
