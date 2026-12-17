package com.cid0980.workspacechat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What the agent did with files: every file it opened, every folder it listed, every file it added and
 * every delete request, in words. The list lives on the phone. No route reads it or clears it; the user
 * clears it in Settings.
 */
internal class ActivityLog(private val file: File) {
    /** [deleteRequest] is the delete request the entry is about, or 0; the page looks up how it was answered. */
    class Entry(val timeMs: Long, val title: String, val detail: String, val deleteRequest: Long)

    private val entries = ArrayList<Entry>()

    init {
        runCatching {
            val saved = JSONArray(file.readText())
            for (index in 0 until saved.length()) {
                val row = saved.getJSONObject(index)
                entries += Entry(row.getLong("time"), row.getString("title"), row.optString("detail"), row.optLong("delete_request"))
            }
        }
    }

    private fun save() {
        val out = JSONArray()
        entries.forEach { out.put(JSONObject().put("time", it.timeMs).put("title", it.title).put("detail", it.detail).put("delete_request", it.deleteRequest)) }
        // Written beside the list and moved over it, so a crash never leaves half a list.
        runCatching {
            val fresh = File(file.parentFile, file.name + ".new")
            fresh.writeText(out.toString())
            if (!fresh.renameTo(file)) { file.writeText(out.toString()); fresh.delete() }
        }
    }

    @Synchronized fun add(title: String, detail: String, deleteRequest: Long = 0L, now: Long = System.currentTimeMillis()) {
        entries += Entry(now, tidy(title), tidy(detail), deleteRequest)
        while (entries.size > MAX) entries.removeAt(0)
        save()
    }

    /** Newest first. */
    @Synchronized fun list(): List<Entry> = entries.asReversed().toList()

    @Synchronized fun clear() { entries.clear(); save() }

    companion object {
        const val MAX = 200
        private const val MAX_CHARS = 160
        @Volatile private var shared: ActivityLog? = null

        /** One list for the whole process: the bridge writes to it and Settings shows it. */
        fun shared(context: Context): ActivityLog = shared ?: synchronized(this) {
            shared ?: ActivityLog(File(context.applicationContext.filesDir, "activity.json")).also { shared = it }
        }

        /** A name comes from the agent or from the phone's storage: it is shown on one line and never at full length. */
        fun tidy(text: String): String {
            val line = text.filterNot(Char::isISOControl).trim()
            return if (line.length <= MAX_CHARS) line else line.take(MAX_CHARS - 1) + "…"
        }

        /** "Download/notes.txt" as "Download / notes.txt"; the top of the storage has no name of its own. */
        fun place(path: String, top: String = "Phone storage"): String {
            val parts = path.split('/').map { it.trim() }.filter { it.isNotEmpty() }
            return if (parts.isEmpty()) top else parts.joinToString(" / ")
        }

        /** The names of a delete request on one line: the first two in words, the others as a number. */
        fun names(paths: List<String>): String {
            val shown = paths.take(2).joinToString(", ") { place(it) }
            return if (paths.size <= 2) shown else "$shown and ${paths.size - 2} more"
        }

        /** Old entries have no stored type; recognize the stable titles, keeping unknowns visible under Other. */
        fun typeOf(entry: Entry): String = when {
            entry.deleteRequest > 0 || entry.title.startsWith("Asked to delete") || entry.title.startsWith("Tried to ask for a delete") -> "Deletes"
            entry.title == "Five wrong tokens in a minute" -> "Security"
            entry.title.startsWith("Listed ") || entry.title.startsWith("Tried to list ") -> "Folders"
            entry.title.startsWith("Opened ") || entry.title.startsWith("Tried to open ") ||
                entry.title.startsWith("Added ") || entry.title.startsWith("Tried to add ") ||
                entry.title.startsWith("Downloaded ") || entry.title.startsWith("Tried to download ") -> "Files"
            else -> "Other"
        }

        /** How a delete request was answered, as the page says it. */
        fun deleteWords(state: String?): String = when (state) {
            "waiting" -> "Waiting for your answer"
            "deleted" -> "You confirmed the delete"
            "declined" -> "You kept them"
            else -> "No longer on the list"
        }
    }
}
