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
 * switch. Nothing is ever overwritten, and every path is kept inside the storage root. An agent cannot
 * delete: it can only ask, and the files it names go when the user confirms the list on the phone.
 * Android itself keeps other apps' private data out of reach.
 */
class PhoneStorage(
    context: Context,
    private val root: File = Environment.getExternalStorageDirectory(),
    private val granted: () -> Boolean = ::androidGranted,
) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val asked = context.getSharedPreferences("delete_requests", Context.MODE_PRIVATE)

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

    private fun requests(): MutableList<JSONObject> {
        val saved = runCatching { JSONArray(asked.getString("rows", "[]")) }.getOrDefault(JSONArray())
        return (0 until saved.length()).mapTo(ArrayList()) { saved.getJSONObject(it) }
    }

    private fun store(all: List<JSONObject>, next: Long? = null) {
        val edit = asked.edit().putString("rows", JSONArray(all.takeLast(MAX_REQUESTS)).toString())
        if (next != null) edit.putLong("next", next)
        edit.commit()
    }

    /**
     * Asks the user to delete the named files and folders. Nothing is deleted here: the request waits until
     * the user answers it in the app. A folder can only be named when it is empty or everything inside it
     * is named as well, so the list the user sees is everything that would go.
     */
    fun requestDelete(paths: List<String>, note: String = ""): JSONObject = synchronized(LOCK) {
        require(paths.size in 1..MAX_DELETE) { "Name 1 to $MAX_DELETE files or folders" }
        require(note.length <= MAX_NOTE) { "Note exceeds $MAX_NOTE characters" }
        val base = root.canonicalFile
        val chosen = LinkedHashMap<String, File>()
        for (path in paths) resolve(path).let { chosen[it.path] = it }
        val items = JSONArray()
        var files = 0
        var folders = 0
        var bytes = 0L
        for (file in chosen.values) {
            require(file != base) { "The storage itself cannot be deleted" }
            val name = shown(file)
            require(!name.substringBefore(File.separatorChar).equals("Android", ignoreCase = true)) { "Android's own folder cannot be changed" }
            require(file.isFile || file.isDirectory) { "Not found: $name" }
            val item = JSONObject().put("path", name).put("name", file.name).put("modified_ms", file.lastModified())
            if (file.isDirectory) {
                require(file.parentFile != base) { "A folder at the top of the storage cannot be deleted: $name" }
                val inside = file.listFiles() ?: throw IllegalStateException("Android does not allow reading $name")
                require(inside.all { it.canonicalPath in chosen }) { "Folder is not empty; name what is inside it too: $name" }
                folders++
                item.put("type", "folder")
            } else {
                files++
                bytes += file.length()
                item.put("type", "file").put("size", file.length())
            }
            items.put(item)
        }
        val id = asked.getLong("next", 1L)
        val request = JSONObject().put("id", id).put("state", "waiting").put("note", note.trim())
            .put("time_ms", System.currentTimeMillis()).put("files", files).put("folders", folders).put("bytes", bytes).put("items", items)
        store(requests() + request, id + 1)
        JSONObject(request.toString())
    }

    /** A delete request and, once the user has answered it, what happened to each file. */
    fun deleteRequest(id: Long): JSONObject = synchronized(LOCK) {
        requests().firstOrNull { it.getLong("id") == id }?.let { JSONObject(it.toString()) } ?: throw IllegalArgumentException("Unknown delete request")
    }

    /**
     * The user's answer to a delete request. Only a tap in the app calls this; no route of the server does.
     * A file that changed after the user was asked is left alone, and a folder goes only when it is empty.
     */
    fun answerDelete(id: Long, delete: Boolean): JSONObject = synchronized(LOCK) {
        val all = requests()
        val request = all.firstOrNull { it.getLong("id") == id } ?: throw IllegalArgumentException("Unknown delete request")
        check(request.getString("state") == "waiting") { "This request was already answered" }
        var deleted = 0
        var freed = 0L
        if (delete) {
            val saved = request.getJSONArray("items")
            val items = (0 until saved.length()).map { saved.getJSONObject(it) }.map { it to resolve(it.getString("path")) }
            // Files first, then folders from the deepest up, so a folder this request empties can go as well.
            val ordered = items.sortedWith(compareBy<Pair<JSONObject, File>> { it.first.getString("type") == "folder" }.thenByDescending { it.second.path.count { c -> c == File.separatorChar } })
            for ((item, file) in ordered) {
                val folder = item.getString("type") == "folder"
                val result = when {
                    !file.exists() -> "missing"
                    folder && !file.isDirectory -> "changed"
                    !folder && (!file.isFile || file.length() != item.getLong("size") || file.lastModified() != item.getLong("modified_ms")) -> "changed"
                    file.delete() -> "deleted"
                    folder && file.list()?.isNotEmpty() == true -> "not empty"
                    else -> "failed"
                }
                item.put("result", result)
                if (result == "deleted") {
                    deleted++
                    freed += item.optLong("size")
                }
            }
        }
        request.put("state", if (delete) "deleted" else "declined").put("answered_ms", System.currentTimeMillis())
            .put("deleted", deleted).put("freed_bytes", freed)
        store(all)
        JSONObject(request.toString())
    }

    companion object {
        /** Whether Android has granted all files access. A phone without a shared storage volume has nothing to grant. */
        fun androidGranted(): Boolean = try { Environment.isExternalStorageManager() } catch (_: RuntimeException) { false }

        const val KEY_READ = "all_files"
        const val KEY_WRITE = "all_files_write"
        private const val MAX_PATH = 1000
        private const val MAX_ENTRIES = 500
        private const val MAX_BYTES = 8_000_000L
        const val MAX_DELETE = 200
        private const val MAX_NOTE = 300
        private const val MAX_REQUESTS = 20
        /** Requests are kept in one place for the server and the chat screen, which answer from different threads. */
        private val LOCK = Any()
    }
}
