package com.cid0980.workspacechat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Persistent, bounded inbox. ACK means "read by agent", not "acted on". */
class Inbox(context: Context) {
    private val prefs = context.getSharedPreferences("inbox", Context.MODE_PRIVATE)
    private val rows = mutableListOf<JSONObject>()
    private var next = prefs.getLong("next", 1L)
    @Volatile var revision = 0L; private set
    init {
        val saved = runCatching { JSONArray(prefs.getString("rows", "[]")) }.getOrDefault(JSONArray())
        for (i in 0 until saved.length()) rows.add(saved.getJSONObject(i))
    }
    private fun save() {
        prefs.edit().putLong("next", next).putString("rows", JSONArray(rows).toString()).commit()
        revision++
    }
    /**
     * [choices] are quick answers an agent offers under its message. [replyTo] quotes an earlier message;
     * a short copy of it is stored with the new one, so the quote survives when old messages are trimmed.
     * [image] names a picture saved in the attachment store. [deleteRequest] is the delete request this
     * message asks the user to answer.
     */
    @Synchronized fun add(
        from: String, text: String, urgent: Boolean = false,
        choices: List<String> = emptyList(), replyTo: Long = 0L, image: JSONObject? = null, deleteRequest: Long = 0L,
    ): JSONObject {
        require(from in listOf("user", "agent") && text.trim().length in 1..2000)
        require(choices.isEmpty() || from == "agent") { "Only an agent can offer choices" }
        require(choices.size <= MAX_CHOICES && choices.all { it.isNotBlank() && it.length <= MAX_CHOICE_CHARS && it.none(Char::isISOControl) }) {
            "Choices: at most $MAX_CHOICES, each 1 to $MAX_CHOICE_CHARS characters on one line"
        }
        val quoted = if (replyTo == 0L) null else
            rows.firstOrNull { it.getLong("id") == replyTo } ?: throw IllegalArgumentException("Unknown reply_to message ID")
        require(rows.size < 500 || rows.any { it.optBoolean("acknowledged", false) }) { "Inbox full" }
        if (rows.size >= 500) rows.removeAt(rows.indexOfFirst { it.optBoolean("acknowledged", false) })
        val row = JSONObject().put("id", next++).put("from", from).put("text", text.trim())
            .put("urgent", urgent).put("time_ms", System.currentTimeMillis()).put("acknowledged", false)
        if (choices.isNotEmpty()) row.put("choices", JSONArray(choices))
        if (quoted != null) row.put(
            "reply_to",
            JSONObject().put("id", replyTo).put("from", quoted.getString("from"))
                .put("text", ChatUi.quoteExcerpt(quoted.getString("text"), quoted.has("image"))),
        )
        if (image != null) row.put("image", JSONObject(image.toString()))
        if (deleteRequest != 0L) row.put("delete_request", deleteRequest)
        rows.add(row); save(); return JSONObject(row.toString())
    }
    @Synchronized fun messages(after: Long = 0, unreadOnly: Boolean = false): JSONArray {
        val out = JSONArray()
        rows.filter { it.getLong("id") > after && (!unreadOnly || (it.getString("from") == "user" && !it.optBoolean("acknowledged"))) }.forEach(out::put)
        return out
    }
    @Synchronized fun ack(ids: Set<Long>): Int {
        val found = rows.filter { it.getLong("id") in ids && it.getString("from") == "user" }
        require(found.size == ids.size) { "Unknown message ID" }
        val now = System.currentTimeMillis()
        // ack_ms records when the agent first read a message; the chat uses it for "reply on the way".
        found.filterNot { it.optBoolean("acknowledged") }.forEach { it.put("acknowledged", true).put("ack_ms", now) }
        save(); return found.size
    }
    @Synchronized fun pending() = rows.count { it.getString("from") == "user" && !it.optBoolean("acknowledged") }

    companion object {
        const val MAX_CHOICES = 4
        const val MAX_CHOICE_CHARS = 40
    }
}
