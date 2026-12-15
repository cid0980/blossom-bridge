package com.cid0980.workspacechat

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import org.json.JSONObject
import java.io.File

/** Files selected individually by the user; no general storage permission. */
class AttachmentStore(private val context: Context) {
    private val directory = File(context.filesDir, "attachments").also { it.mkdirs() }
    fun save(uri: Uri, id: Long): JSONObject {
        val resolver = context.contentResolver
        var name = "attachment"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE),null,null,null)?.use { cursor ->
            if(cursor.moveToFirst()) {
                name=cursor.getString(0)?.take(120) ?: name
                val size=cursor.getLong(1)
                require(size in 0L..8_000_000L) { "Attachment exceeds 8 MB" }
            }
        }
        name=name.replace(Regex("[\\r\\n\\t]")," ")
        val mime=resolver.getType(uri) ?: "application/octet-stream"
        val data=resolver.openInputStream(uri)?.use { stream ->
            val buffer=java.io.ByteArrayOutputStream()
            val chunk=ByteArray(16384)
            while(true) {
                val read=stream.read(chunk)
                if(read<0) break
                require(buffer.size()+read<=8_000_000) { "Attachment exceeds 8 MB" }
                buffer.write(chunk,0,read)
            }
            buffer.toByteArray()
        } ?: throw IllegalStateException("Cannot open attachment")
        val existing = directory.listFiles()?.filter { it.extension == "bin" }.orEmpty()
        require(existing.size < 30 && existing.sumOf { it.length() } + data.size <= 100_000_000L) {
            "Attachment storage full (30 files or 100 MB). Do not delete unread files automatically"
        }
        File(directory,"$id.bin").writeBytes(data)
        val meta=JSONObject().put("id",id).put("name",name).put("mime",mime).put("size",data.size)
        File(directory,"$id.json").writeText(meta.toString())
        return meta
    }
    fun read(id:Long):JSONObject {
        require(id>0)
        val info=File(directory,"$id.json")
        val bytes=File(directory,"$id.bin")
        require(info.exists() && bytes.exists()) { "Attachment not found" }
        return JSONObject(info.readText()).put("data_base64",Base64.encodeToString(bytes.readBytes(),Base64.NO_WRAP))
    }
}
