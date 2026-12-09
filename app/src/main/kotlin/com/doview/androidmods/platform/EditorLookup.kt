package com.doview.androidmods.platform

/** All candidates supplied by the Android adapter must already be visible, writable editors. */
internal fun <T : Any> findInsertionEditor(
    packageName: String,
    focused: T?,
    byId: (String) -> List<T>,
    candidates: () -> Sequence<T>,
    resourceId: (T) -> String?,
): T? {
    if (focused != null) return focused
    if (packageName == "com.google.android.apps.messaging") {
        val composers = byId("$packageName:id/compose_message_text")
        if (composers.isNotEmpty()) return composers.singleOrNull()
    }
    return candidates().filter { field ->
        val id = resourceId(field).orEmpty().substringAfterLast('/')
        id != "url_bar" && (id != "search_src_text" || packageName == "bitpit.launcher")
    }.take(2).singleOrNull()
}
