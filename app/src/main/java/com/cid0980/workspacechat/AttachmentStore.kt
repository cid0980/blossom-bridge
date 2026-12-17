package com.cid0980.workspacechat

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import org.json.JSONObject
import java.io.File

/** Files selected individually by the user; no general storage permission. */
class AttachmentStore(private val context: Context) {
    data class Info(val id: Long, val name: String, val size: Long)

    private val directory = File(context.filesDir, "attachments").also { it.mkdirs() }

    fun allocateId(): Long = synchronized(storageLock) {
        var candidate = maxOf(System.currentTimeMillis(), lastAllocatedId + 1L)
        while (File(directory, "$candidate.bin").exists() || File(directory, "$candidate.json").exists()) {
            candidate++
        }
        lastAllocatedId = candidate
        candidate
    }

    /** [unnamed] is the name used when the source does not give one, as a pasted picture often does not. */
    fun save(uri: Uri, id: Long, unnamed: String = "attachment", chat: Int = 0): JSONObject {
        require(id > 0)
        val resolver = context.contentResolver
        var name = unnamed
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                name = cursor.getString(0)?.take(120) ?: name
                val size = cursor.getLong(1)
                require(size in 0L..8_000_000L) { "Attachment exceeds 8 MB" }
            }
        }
        name = name.replace(Regex("[\\r\\n\\t]"), " ")
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val data = resolver.openInputStream(uri)?.use { stream ->
            val buffer = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(16_384)
            while (true) {
                val read = stream.read(chunk)
                if (read < 0) break
                require(buffer.size() + read <= 8_000_000) { "Attachment exceeds 8 MB" }
                buffer.write(chunk, 0, read)
            }
            buffer.toByteArray()
        } ?: throw IllegalStateException("Cannot open attachment")

        return store(id, name, mime, data, chat)
    }

    /** Stores a picture an agent sent to the chat. It shares the user's attachment limits and shows up in Settings. */
    fun saveBytes(name: String, mime: String, data: ByteArray, chat: Int = 0): JSONObject {
        require(data.size in 1..8_000_000) { "Picture exceeds 8 MB" }
        return store(allocateId(), name, mime, data, chat)
    }

    /** [chat] is the conversation the attachment belongs to; the agent of the other one cannot read it. */
    private fun store(id: Long, name: String, mime: String, data: ByteArray, chat: Int): JSONObject {
        synchronized(storageLock) {
            val existing = directory.listFiles()?.filter { it.extension == "bin" }.orEmpty()
            require(existing.size < 30 && existing.sumOf { it.length() } + data.size <= 100_000_000L) {
                "Attachment storage full (30 files or 100 MB). Delete saved attachments in Settings to free space"
            }
            val bytesFile = File(directory, "$id.bin")
            val infoFile = File(directory, "$id.json")
            require(!bytesFile.exists() && !infoFile.exists()) { "Attachment ID already exists" }
            val meta = JSONObject().put("id", id).put("name", name).put("mime", mime).put("size", data.size)
            if (chat != 0) meta.put("chat", chat)
            try {
                bytesFile.writeBytes(data)
                infoFile.writeText(meta.toString())
            } catch (e: Exception) {
                bytesFile.delete()
                infoFile.delete()
                throw e
            }
            return meta
        }
    }

    /** With [chat] given, an attachment of the other chat is answered exactly like one that does not exist. */
    fun read(id: Long, chat: Int? = null): JSONObject {
        require(id > 0)
        val info = File(directory, "$id.json")
        val bytes = File(directory, "$id.bin")
        require(info.exists() && bytes.exists()) { "Attachment not found" }
        val meta = JSONObject(info.readText())
        // What was sent in Together belongs to every agent.
        require(chat == null || meta.optInt("chat", 0).let { it == chat || it == ChatUi.TOGETHER }) { "Attachment not found" }
        meta.remove("chat")
        return meta.put("data_base64", Base64.encodeToString(bytes.readBytes(), Base64.NO_WRAP))
    }

    private fun imageFile(id: Long): File? {
        if (id <= 0) return null
        val info = File(directory, "$id.json")
        val bytes = File(directory, "$id.bin")
        if (!info.exists() || !bytes.exists()) return null
        val mime = runCatching { JSONObject(info.readText()).optString("mime") }.getOrDefault("")
        return bytes.takeIf { mime.startsWith("image/") }
    }

    /** Width and height of a saved picture without decoding it; null for other files or deleted attachments. */
    fun imageSize(id: Long): Pair<Int, Int>? {
        val file = imageFile(id) ?: return null
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds) }
        return if (bounds.outWidth > 0 && bounds.outHeight > 0) bounds.outWidth to bounds.outHeight else null
    }

    /** A saved picture decoded near [maxPx] on its longer side; null for other files or deleted attachments. */
    fun thumbnail(id: Long, maxPx: Int): android.graphics.Bitmap? {
        if (maxPx <= 0) return null
        val file = imageFile(id) ?: return null
        return runCatching {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
            android.graphics.BitmapFactory.decodeFile(
                file.absolutePath,
                android.graphics.BitmapFactory.Options().apply { inSampleSize = sample },
            )
        }.getOrNull()
    }

    /** A saved picture for full-screen viewing, scaled down only as far as needed to keep its longer side within [limitPx]. */
    fun picture(id: Long, limitPx: Int): android.graphics.Bitmap? {
        val (width, height) = imageSize(id) ?: return null
        val file = imageFile(id) ?: return null
        var sample = 1
        while (maxOf(width, height) / sample > limitPx) sample *= 2
        return runCatching {
            android.graphics.BitmapFactory.decodeFile(file.absolutePath, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()
    }

    fun listSaved(): List<Info> = directory.listFiles()?.asSequence()
        ?.filter { it.extension == "bin" }
        ?.mapNotNull { bytesFile ->
            val id = bytesFile.nameWithoutExtension.toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            val metadataFile = File(directory, "$id.json")
            val metadata = runCatching { JSONObject(metadataFile.readText()) }.getOrNull()
            Info(id, metadata?.optString("name", "attachment") ?: "Orphaned attachment $id", bytesFile.length())
        }
        ?.sortedByDescending { it.id }
        ?.toList()
        .orEmpty()

    fun storageUsageBytes(): Long = directory.listFiles()?.filter { it.extension == "bin" }?.sumOf { it.length() } ?: 0L

    fun delete(id: Long): Boolean {
        require(id > 0)
        synchronized(storageLock) {
            val info = File(directory, "$id.json")
            val bytes = File(directory, "$id.bin")
            if (!info.exists() && !bytes.exists()) return false
            val bytesRemoved = !bytes.exists() || bytes.delete()
            val infoRemoved = !info.exists() || info.delete()
            return bytesRemoved && infoRemoved
        }
    }

    companion object {
        private val storageLock = Any()
        private var lastAllocatedId = 0L
    }
}
