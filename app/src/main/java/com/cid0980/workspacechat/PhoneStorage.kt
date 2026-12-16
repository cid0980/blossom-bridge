package com.cid0980.workspacechat

import android.content.Context
import android.os.Environment
import android.util.Base64
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The phone's shared storage, reached by folder name ("Download", "DCIM/Camera"). It stays closed until
 * the user switches it on in Settings and grants Android's "All files access"; adding files needs a second
 * switch. Nothing is ever overwritten or deleted, and every path is kept inside the storage root.
 * Android itself keeps other apps' private data out of reach.
 */
class PhoneStorage(
    context: Context,
    private val root: File = Environment.getExternalStorageDirectory(),
    private val granted: () -> Boolean = ::androidGranted,
) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun switchedOn() = prefs.getBoolean(KEY_READ, false)
    fun readable() = switchedOn() && granted()
    fun writable() = readable() && prefs.getBoolean(KEY_WRITE, false)

    fun status(): JSONObject = JSONObject().put("read", readable()).put("write", writable())
        .put("hint", if (readable()) "Paths are relative to the phone's storage, for example Download" else "The user can switch on all files access in Settings")

    /** Turns what the agent sent into a file that is certain to lie inside the storage root. */
    private fun resolve(path: String): File {
        check(switchedOn()) { "All files access is off; the user can switch it on in Settings" }
        check(granted()) { "Android has not granted all files access yet" }
        require(path.length <= MAX_PATH && '\u0000' !in path && '\\' !in path) { "Invalid path" }
        val base = root.canonicalFile
        // A full path as a file manager shows it means the same place as the short one.
        val prefix = listOf(base.path, root.path, "/sdcard").firstOrNull { path == it || path.startsWith("$it/") }
        val parts = path.substring(prefix?.length ?: 0).split('/').filter { it.isNotEmpty() }
        require(parts.none { it == "." || it == ".." }) { "Invalid path" }
        // Canonical form follows links, so a link inside the storage cannot lead out of it.
        val file = File(base, parts.joinToString(File.separator)).canonicalFile
        require(file == base || file.path.startsWith(base.path + File.separator)) { "Path is outside the phone's storage" }
        return file
    }

    private fun shown(file: File): String = file.path.removePrefix(root.canonicalFile.path).trimStart(File.separatorChar)

    fun list(path: String): JSONObject {
        val folder = resolve(path)
        require(folder.isDirectory) { "Folder not found" }
        val all = folder.listFiles() ?: throw IllegalStateException("Android does not allow reading this folder")
        val sorted = all.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
        val entries = JSONArray()
        sorted.take(MAX_ENTRIES).forEach { file ->
            val entry = JSONObject().put("name", file.name).put("type", if (file.isDirectory) "folder" else "file")
                .put("modified_ms", file.lastModified())
            if (file.isFile) entry.put("size", file.length())
            entries.put(entry)
        }
        return JSONObject().put("path", shown(folder)).put("entries", entries).put("truncated", sorted.size > MAX_ENTRIES)
    }

    fun read(path: String): JSONObject {
        val file = resolve(path)
        require(file.isFile) { "File not found" }
        require(file.length() <= MAX_BYTES) { "File exceeds 8 MB limit" }
        val data = file.inputStream().use { stream ->
            val output = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(16_384)
            while (true) {
                val count = stream.read(chunk)
                if (count < 0) break
                require(output.size() + count <= MAX_BYTES) { "File exceeds 8 MB limit" }
                output.write(chunk, 0, count)
            }
            output.toByteArray()
        }
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "application/octet-stream"
        return JSONObject().put("path", shown(file)).put("name", file.name).put("mime", mime).put("size", data.size)
            .put("data_base64", Base64.encodeToString(data, Base64.NO_WRAP))
    }

    /** Adds one new file to a folder that already exists. An existing file is never replaced. */
    fun write(path: String, encoded: String): JSONObject {
        val file = resolve(path)
        check(writable()) { "Adding files is off; the user can switch it on in Settings" }
        require(file.name.length in 1..120 && !file.name.startsWith('.')) { "Invalid file name" }
        require(file.parentFile?.isDirectory == true) { "Folder not found" }
        require(encoded.length <= 11_000_000) { "File exceeds 8 MB limit" }
        val bytes = Base64.decode(encoded, Base64.DEFAULT)
        require(bytes.size <= MAX_BYTES) { "File exceeds 8 MB limit" }
        // createNewFile is atomic: it fails when the name is taken, so nothing can be overwritten.
        require(file.createNewFile()) { "File exists; overwriting is disabled" }
        try {
            file.outputStream().use { it.write(bytes) }
        } catch (e: Exception) {
            file.delete()
            throw IllegalStateException("Cannot write file")
        }
        return JSONObject().put("path", shown(file)).put("size", bytes.size)
    }

    companion object {
        /** Whether Android has granted all files access. A phone without a shared storage volume has nothing to grant. */
        fun androidGranted(): Boolean = try { Environment.isExternalStorageManager() } catch (_: RuntimeException) { false }

        const val KEY_READ = "all_files"
        const val KEY_WRITE = "all_files_write"
        private const val MAX_PATH = 1000
        private const val MAX_ENTRIES = 500
        private const val MAX_BYTES = 8_000_000L
    }
}
