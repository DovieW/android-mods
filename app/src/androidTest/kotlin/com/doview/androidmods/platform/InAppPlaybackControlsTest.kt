package com.doview.androidmods.platform

import android.app.UiAutomation
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.patrickgold.florisboard.app.FlorisAppActivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InAppPlaybackControlsTest {
    @Test
    fun findsComposePlaybackControlInTheVisibleTree() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val playing = mutableStateOf(true)
        ActivityScenario.launch(FlorisAppActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    val label = if (playing.value) "Pause audio attachment" else "Play audio attachment"
                    Button(onClick = {}, modifier = Modifier.semantics { contentDescription = label }) {
                        Text("Voice message")
                    }
                }
            }
            val packageName = instrumentation.targetContext.packageName
            val playingRoot = awaitControl(automation, packageName, "Pause audio attachment")
            assertTrue("The visible Compose button should indicate active playback",
                InAppPlaybackControls.hasVisiblePauseControl(playingRoot, packageName))
            scenario.onActivity { playing.value = false }
            val pausedRoot = awaitControl(automation, packageName, "Play audio attachment")
            assertFalse(InAppPlaybackControls.hasVisiblePauseControl(pausedRoot, packageName))
        }
    }

    private fun awaitControl(automation: UiAutomation, packageName: String, label: String): AccessibilityNodeInfo {
        val timeout = SystemClock.uptimeMillis() + 5_000
        do {
            val root = automation.rootInActiveWindow
            if (root?.packageName?.toString() == packageName &&
                Composer.nodes(root, limit = 60).any { it.contentDescription?.toString() == label }
            ) return root
            SystemClock.sleep(75)
        } while (SystemClock.uptimeMillis() < timeout)
        error("The fixture did not expose the $label control")
    }
}
