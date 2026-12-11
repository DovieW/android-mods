package com.doview.androidmods.platform

import android.app.ActivityManager
import android.content.ComponentName
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private val checkedTasks = mutableSetOf<ComponentName>()

internal fun ComponentActivity.removeEmptyTaskCards() {
    if (Build.VERSION.SDK_INT < 29 || !checkedTasks.add(componentName)) return
    val component = componentName
    lifecycleScope.launch(Dispatchers.IO) {
        getSystemService(ActivityManager::class.java).appTasks.forEach { task ->
            runCatching {
                val info = task.taskInfo
                if (info.baseIntent.component == component && info.numActivities == 0) task.finishAndRemoveTask()
            }
        }
    }
}

internal fun ComponentActivity.closeTransientTask() {
    if (isTaskRoot) finishAndRemoveTask() else finish()
}
