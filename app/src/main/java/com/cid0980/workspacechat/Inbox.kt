package com.cid0980.workspacechat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Persistent, bounded inbox. ACK means "read by agent", not "acted on". */
/**
 * The messages of one chat. Chat 1 keeps the store the app always had; the others have their own beside it.
 * Together is such a store too: there an agent message says which agent wrote it, and every message
 * remembers which agents have read it.
 */
class Inbox(context: Context, chat: Int = 0) {
    private val prefs = context.getSharedPreferences(
        when (chat) { 0 -> "inbox"; ChatUi.TOGETHER -> "together"; else -> "inbox${chat + 1}" }, Context.MODE_PRIVATE,
    )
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
     * message asks the user to answer. [fixed] marks a message the app wrote itself, which cannot be edited.
     * [agent] is the number of the agent that wrote a message in Together.
     */
    @Synchronized fun add(
        from: String, text: String, urgent: Boolean = false,
        choices: List<String> = emptyList(), replyTo: Long = 0L, image: JSONObject? = null, deleteRequest: Long = 0L,
        fixed: Boolean = false, agent: Int = 0,
    ): JSONObject {
        require(from in listOf("user", "agent") && text.trim().length in 1..2000)
        require(choices.isEmpty() || from == "agent") { "Only an agent can offer choices" }
        require(choices.size <= MAX_CHOICES && choices.all { it.isNotBlank() && it.length <= MAX_CHOICE_CHARS && it.none(Char::isISOControl) }) {
            "Choices: at most $MAX_CHOICES, each 1 to $MAX_CHOICE_CHARS characters on one line"
        }
        val quoted = if (replyTo == 0L) null else
            rows.firstOrNull { it.getLong("id") == replyTo } ?: throw IllegalArgumentException("Unknown reply_to message ID")
        // A full chat lets go of its oldest message, but never of one of yours that no agent has read.
        val oldest = rows.indexOfFirst { it.getString("from") != "user" || it.optBoolean("acknowledged", false) }
        require(rows.size < MAX_ROWS || oldest >= 0) { "Inbox full" }
        if (rows.size >= MAX_ROWS) rows.removeAt(oldest)
        val row = JSONObject().put("id", next++).put("from", from).put("text", text.trim())
            .put("urgent", urgent).put("time_ms", System.currentTimeMillis()).put("acknowledged", false)
        if (from == "agent" && agent > 0) row.put("agent", agent)
        if (choices.isNotEmpty()) row.put("choices", JSONArray(choices))
        if (quoted != null) row.put(
            "reply_to",
            JSONObject().put("id", replyTo).put("from", quoted.getString("from")).also { if (quoted.has("agent")) it.put("agent", quoted.getInt("agent")) }
                .put("text", ChatUi.quoteExcerpt(quoted.getString("text"), quoted.has("image"))),
        )
        if (image != null) row.put("image", JSONObject(image.toString()))
        if (deleteRequest != 0L) row.put("delete_request", deleteRequest)
        if (fixed) row.put("fixed", true)
        rows.add(row); save(); return JSONObject(row.toString())
    }
    /** Whether the user can still change the words of this message: their own text, not a file and not written by the app. */
    @Synchronized fun editable(id: Long): Boolean = rows.firstOrNull { it.getLong("id") == id }?.let(::canEdit) ?: false

    private fun canEdit(row: JSONObject) = row.getString("from") == "user" && !row.optBoolean("fixed") &&
        ChatUi.parseAttachment(row.getString("text")) == null

    /**
     * Replaces the words of a message the user sent. The message becomes unread again, so the agent gets the
     * corrected text; the earlier words are not kept anywhere. Messages that quote it show the new words too.
     */
    @Synchronized fun edit(id: Long, text: String): JSONObject {
        val row = rows.firstOrNull { it.getLong("id") == id } ?: throw IllegalArgumentException("This message is no longer in the chat")
        require(canEdit(row)) { "This message cannot be edited" }
        val words = text.trim()
        require(words.length in 1..2000) { "A message has 1 to 2000 characters" }
        require(ChatUi.parseAttachment(words) == null) { "This message cannot be edited" }
        if (words == row.getString("text")) return JSONObject(row.toString())
        // The agent may have read the earlier words already; it is told so, and reads the message again.
        if (row.optBoolean("acknowledged")) row.put("read_before_edit", true)
        row.put("text", words).put("edited_ms", System.currentTimeMillis()).put("acknowledged", false)
        row.remove("read_by")
        rows.forEach { other ->
            val quote = other.optJSONObject("reply_to")
            if (quote != null && quote.optLong("id") == id) quote.put("text", ChatUi.quoteExcerpt(words, false))
        }
        save(); return JSONObject(row.toString())
    }
    /** With [unreadOnly], a message the user corrected counts as new again, whatever [after] says. */
    @Synchronized fun messages(after: Long = 0, unreadOnly: Boolean = false): JSONArray {
        val out = JSONArray()
        rows.filter {
            if (unreadOnly) it.getString("from") == "user" && !it.optBoolean("acknowledged") && (it.getLong("id") > after || it.has("edited_ms"))
            else it.getLong("id") > after
        }.forEach(out::put)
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

    private fun readBy(row: JSONObject): List<Int> =
        row.optJSONArray("read_by")?.let { list -> (0 until list.length()).map { list.getInt(it) } } ?: emptyList()

    /** Together: whether [reader] still has to read this message. Nobody has to read what they wrote themselves. */
    private fun newFor(row: JSONObject, reader: Int) =
        !(row.getString("from") == "agent" && row.optInt("agent") == reader) && reader !in readBy(row)

    /**
     * Together: what agent [reader] has not read yet, the user's messages and the other agents' alike.
     * A message the user corrected counts as new again, whatever [after] says.
     */
    @Synchronized fun messagesFor(reader: Int, after: Long = 0): JSONArray {
        val out = JSONArray()
        rows.filter { newFor(it, reader) && (it.getLong("id") > after || it.has("edited_ms")) }.forEach(out::put)
        return out
    }

    /** Together: agent [reader] has read these. A message of the user's counts as read once any agent has read it. */
    @Synchronized fun ackFor(reader: Int, ids: Set<Long>): Int {
        val found = rows.filter { it.getLong("id") in ids }
        require(found.size == ids.size) { "Unknown message ID" }
        val now = System.currentTimeMillis()
        var changed = false
        found.filter { newFor(it, reader) }.forEach { row ->
            row.put("read_by", JSONArray(readBy(row) + reader))
            if (row.getString("from") == "user" && !row.optBoolean("acknowledged")) row.put("acknowledged", true).put("ack_ms", now)
            changed = true
        }
        if (changed) save()
        return found.size
    }

    @Synchronized fun pendingFor(reader: Int) = rows.count { newFor(it, reader) }

    /** Together: how many messages agent [agent] has written since the user last wrote. */
    @Synchronized fun turnsSinceUser(agent: Int): Int =
        rows.takeLastWhile { it.getString("from") != "user" }.count { it.optInt("agent") == agent }

    companion object {
        const val MAX_ROWS = 500
        const val MAX_CHOICES = 4
        const val MAX_CHOICE_CHARS = 40
    }
}
