package com.doview.androidmods.dictation

import android.content.ClipData
import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class DockImageSource(val label: String) {
    RECENT("Recent images"), CLIPBOARD("Clipboard & screenshots"), CAMERA("Camera roll"),
}

internal class ImagePicker(private val context: Context) {
    private var next = 0

    suspend fun choices(
        limit: Int, clipboard: ClipData? = null, source: DockImageSource = DockImageSource.CLIPBOARD,
    ): List<ClipData> = withContext(Dispatchers.IO) {
        val images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val media = runCatching {
            val location = if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH
                else MediaStore.MediaColumns.DATA
            val camera = if (Build.VERSION.SDK_INT >= 29) "DCIM/%" else "%/DCIM/%"
            val (selection, args) = when (source) {
                DockImageSource.CLIPBOARD -> "$location LIKE ?" to arrayOf("%Screenshot%")
                DockImageSource.CAMERA -> "$location LIKE ? AND $location NOT LIKE ?" to arrayOf(camera, "%Screenshot%")
                DockImageSource.RECENT -> "($location LIKE ? OR $location LIKE ?)" to arrayOf("%Screenshot%", camera)
            }
            context.contentResolver.query(
                images,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.MIME_TYPE),
                Bundle().apply {
                    putString("android:query-arg-sql-selection", selection)
                    putStringArray("android:query-arg-sql-selection-args", args)
                    putString("android:query-arg-sql-sort-order", "date_added DESC, _id DESC")
                    putInt("android:query-arg-limit", limit)
                },
                null,
            )?.use { cursor ->
                buildList {
                    while (size < limit && cursor.moveToNext()) {
                        add(ClipData("Recent image", arrayOf(cursor.getString(1) ?: "image/png"),
                            ClipData.Item(ContentUris.withAppendedId(images, cursor.getLong(0)))))
                    }
                }
            }.orEmpty()
        }.getOrDefault(emptyList())
        (listOfNotNull(clipboard.takeUnless { source == DockImageSource.CAMERA }) + media).distinctBy { it.getItemAt(0).uri }.take(limit)
    }

    fun position() = next
    fun advance(count: Int) { next = (next + 1) % count }
    fun reset() { next = 0 }
}
