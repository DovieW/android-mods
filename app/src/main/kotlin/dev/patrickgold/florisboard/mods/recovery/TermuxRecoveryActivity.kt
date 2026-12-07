package dev.patrickgold.florisboard.mods.recovery

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import dev.patrickgold.florisboard.R

/** Invoked by the user's notification tap or the recovery settings screen. */
class TermuxRecoveryActivity : Activity() {
    override fun onPostResume() {
        super.onPostResume()
        if (isFinishing) return
        if (startBackgroundTask()) {
            Toast.makeText(this, R.string.recovery__starting_termux, Toast.LENGTH_SHORT).show()
        } else {
            try {
                val launcher = RecoveryReminders.launchApp(this, RecoveryReminders.TERMUX)
                if (launcher != null) startActivity(launcher)
            } catch (_: ActivityNotFoundException) {
                // Termux may have been removed since the notification was posted.
            }
        }
        RecoveryReminders.recheck(this, delayMs = 10_000L)
        finish()
    }

    private fun startBackgroundTask(): Boolean {
        if (!RecoveryReminders.canStartTermux(this)) return false
        val intent = Intent("com.termux.RUN_COMMAND")
            .setClassName(RecoveryReminders.TERMUX, "com.termux.app.RunCommandService")
            .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/home/.local/bin/termux-mods-start")
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
        return try {
            startService(intent) != null
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
    }
}
