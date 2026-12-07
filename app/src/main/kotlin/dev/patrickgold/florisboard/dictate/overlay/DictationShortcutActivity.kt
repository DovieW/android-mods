package dev.patrickgold.florisboard.dictate.overlay

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.doview.androidmods.mods
import com.doview.androidmods.platform.ModsAccessibilityService
import dev.patrickgold.florisboard.app.FlorisAppActivity

class DictationShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (mods.config.value?.dictation?.launchShortcut != true || !ModsAccessibilityService.launchShortcut()) {
            startActivity(Intent(this, FlorisAppActivity::class.java))
        }
        finish()
    }
}
