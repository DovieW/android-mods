package dev.patrickgold.florisboard.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import com.doview.androidmods.core.ModId
import com.doview.androidmods.obsidian.OBSIDIAN_QUERY
import com.doview.androidmods.ui.ModsRoot

/** Legacy launcher and settings component. The UI and its navigation are owned by Android Mods. */
class FlorisAppActivity : ComponentActivity() {
    private val destination = mutableStateOf<String?>(null)
    private val obsidianQuery = mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        select(intent)
        setContent {
            ModsRoot(destination.value, obsidianQuery.value) { next ->
                obsidianQuery.value = ""
                destination.value = next
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        select(intent)
    }

    private fun select(intent: Intent) {
        destination.value = screen(intent)
        obsidianQuery.value = if (destination.value == ModId.OBSIDIAN.id) {
            intent.getStringExtra(OBSIDIAN_QUERY).orEmpty().take(500)
        } else ""
    }

    private fun screen(intent: Intent): String? {
        val paths = mapOf(
            "/settings/mods/rotation" to ModId.ROTATION.id,
            "/settings/mods/brightness" to ModId.BRIGHTNESS.id,
            "/settings/mods/recovery" to ModId.RECOVERY.id,
            "/settings/dictate" to ModId.DICTATION.id,
            "/settings/dictate/history" to "history",
        )
        val uri = intent.data
        if (intent.action == Intent.ACTION_VIEW && uri?.scheme == "ui" && uri.host == "florisboard") {
            return paths[uri.path]
        }
        return intent.getStringExtra("screen")?.takeIf { value -> ModId.entries.any { it.id == value } }
    }
}
