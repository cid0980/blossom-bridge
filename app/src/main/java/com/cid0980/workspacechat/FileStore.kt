package com.cid0980.workspacechat

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONObject

/** Access is limited to one directory explicitly chosen with Android's system picker. */
class FileStore(private val context: Context) {
    fun context(): Context = context
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private fun root(): DocumentFile? = prefs.getString("folder_uri", null)?.let {
        DocumentFile.fromTreeUri(context, Uri.parse(it))?.takeIf { doc -> doc.isDirectory && doc.canRead() }
    }
    fun folderName(): String = root()?.name ?: "No folder selected"
    fun enabled() = root() != null
    fun list(): JSONArray {
        val root = root() ?: throw IllegalStateException("Choose a folder in Settings first")
        return JSONArray().also { out ->
            root.listFiles().filter { it.isFile }.take(200).forEach { file ->
                out.put(JSONObject().put("name",file.name).put("size",file.length()).put("mime",file.type))
            }
        }
    }
    private fun validate(name: String) {
        require(name.length in 1..120 && !name.startsWith('.') && name !in setOf(".","..") &&
            name.all { it.isLetterOrDigit() || it in "._- ()" } && '/' !in name && '\\' !in name) { "Invalid file name" }
    }
    fun read(name: String): JSONObject {
        validate(name)
        val file = root()?.listFiles()?.firstOrNull { it.isFile && it.name == name }
            ?: throw IllegalArgumentException("File not found in selected folder")
        require(file.length() in 0L..8_000_000L) { "File exceeds 8 MB limit" }
        val data = context.contentResolver.openInputStream(file.uri)?.use { stream ->
            val output = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(16_384)
            while (true) {
                val count = stream.read(chunk)
                if (count < 0) break
                require(output.size() + count <= 8_000_000) { "File exceeds 8 MB limit" }
                output.write(chunk, 0, count)
            }
            output.toByteArray()
        } ?: throw IllegalStateException("Cannot open file")
        return JSONObject().put("name",name).put("mime",file.type ?: "application/octet-stream")
            .put("data_base64",Base64.encodeToString(data,Base64.NO_WRAP))
    }
    fun write(name: String, mime: String, encoded: String): JSONObject {
        validate(name)
        require(mime.length in 1..100 && !mime.contains('\n'))
        require(encoded.length <= 11_000_000) { "File exceeds 8 MB limit" }
        val bytes=Base64.decode(encoded,Base64.DEFAULT);require(bytes.size <= 8_000_000)
        val root=root() ?: throw IllegalStateException("Choose a folder in Settings first")
        require(root.listFiles().none { it.name == name }) { "File exists; overwriting is disabled" }
        val file=root.createFile(mime,name) ?: throw IllegalStateException("Cannot create file")
        try {
            context.contentResolver.openOutputStream(file.uri,"w")?.use { it.write(bytes) }
                ?: throw IllegalStateException("Cannot write file")
        } catch(e:Exception) { file.delete();throw e }
        return JSONObject().put("name",file.name).put("size",bytes.size)
    }
    fun revoke() {
        val uri=prefs.getString("folder_uri",null) ?: return
        runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(uri),
            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        prefs.edit().remove("folder_uri").apply()
    }
}
