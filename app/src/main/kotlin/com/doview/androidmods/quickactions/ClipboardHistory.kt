package com.doview.androidmods.quickactions

import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.util.AtomicFile
import androidx.core.content.FileProvider
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class ClipboardItem(
    val id: String,
    val text: String? = null,
    val mime: String? = null,
    val pinned: Boolean = false,
) {
    val preview: String get() = text?.lineSequence()?.firstOrNull { it.isNotBlank() }?.take(160) ?: "Image"
}

internal class ClipboardHistory(private val context: Context) {
    private val folder = File(context.filesDir, "mods-clipboard")
    private val images = File(folder, "images")
    private val index = AtomicFile(File(folder, "history.json"))
    private val mutex = Mutex()

    private fun read(): List<ClipboardItem> =
        if (index.baseFile.exists()) Json.decodeFromString(index.readFully().decodeToString()) else emptyList()

    private fun write(items: List<ClipboardItem>) {
        check(folder.isDirectory || folder.mkdirs())
        val output = index.startWrite()
        try {
            output.write(Json.encodeToString(items).encodeToByteArray())
            index.finishWrite(output)
        } catch (failure: Exception) {
            index.failWrite(output)
            throw failure
        }
        val kept = items.filter { it.mime != null }.map { it.id }.toSet()
        images.listFiles()?.filter { it.name.endsWith(".image") && it.nameWithoutExtension !in kept }?.forEach(File::delete)
    }

    suspend fun items(): List<ClipboardItem> = withContext(Dispatchers.IO) { mutex.withLock { read() } }

    suspend fun capture(clip: ClipData): ClipboardItem? = withContext(Dispatchers.IO) {
        if (clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true ||
            clip.itemCount != 1) return@withContext null
        val item = clip.getItemAt(0)
        mutex.withLock {
            val old = read()
            val text = item.text?.toString()?.takeIf { it.isNotBlank() && it.length <= 32_000 }
            val mime = (0 until clip.description.mimeTypeCount).map(clip.description::getMimeType)
                .firstOrNull { it.startsWith("image/") }
            val uri = item.uri
            val incoming = if (mime != null && uri?.scheme == ContentResolver.SCHEME_CONTENT) {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.boundedBytes(8 * 1024 * 1024) }
                    ?: return@withLock null
                val id = hash(bytes)
                val file = imageFile(id)
                if (!file.isFile) {
                    check(images.isDirectory || images.mkdirs())
                    val temp = File.createTempFile("clip-", ".tmp", images)
                    try {
                        temp.writeBytes(bytes)
                        check(temp.renameTo(file))
                    } finally { temp.delete() }
                }
                ClipboardItem(id, mime = mime)
            } else if (text != null) {
                ClipboardItem(hash(text.encodeToByteArray()), text = text)
            } else return@withLock null
            val saved = incoming.copy(pinned = old.any { it.id == incoming.id && it.pinned })
            val ordered = listOf(saved) + old.filterNot { it.id == saved.id }
            write(ordered.filter { it.pinned } + ordered.filterNot { it.pinned }.take(20))
            saved
        }
    }

    suspend fun togglePin(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val items = read()
            val item = items.firstOrNull { it.id == id } ?: return@withLock
            check(item.pinned || items.count { it.pinned } < 20) { "Unpin an item to make room." }
            val updated = items.map { if (it.id == id) it.copy(pinned = !it.pinned) else it }
            write(updated.filter { it.pinned } + updated.filterNot { it.pinned }.take(20))
        }
    }

    suspend fun delete(id: String? = null) = withContext(Dispatchers.IO) {
        mutex.withLock { write(read().filterNot { id == null || it.id == id }) }
    }

    private fun imageFile(id: String) = File(images, "$id.image")

    fun imageFile(item: ClipboardItem): File? =
        item.id.takeIf { item.mime != null && it.matches(Regex("[a-f0-9]{64}")) }?.let(::imageFile)

    fun clip(item: ClipboardItem): ClipData? {
        item.text?.let { return ClipData.newPlainText("Saved text", it) }
        val file = imageFile(item)?.takeIf(File::isFile) ?: return null
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.media_file_provider", file)
        return ClipData("Saved image", arrayOf(requireNotNull(item.mime)), ClipData.Item(uri))
    }

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
}

private suspend fun InputStream.boundedBytes(limit: Int): ByteArray? {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = read(buffer)
        if (count < 0) return out.toByteArray().takeIf { it.isNotEmpty() }
        if (out.size() + count > limit) return null
        out.write(buffer, 0, count)
    }
}
