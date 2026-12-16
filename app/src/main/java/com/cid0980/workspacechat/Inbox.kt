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
    @Synchronized fun add(from: String, text: String, urgent: Boolean = false): JSONObject {
        require(from in listOf("user", "agent") && text.trim().length in 1..2000)
        require(rows.size < 500 || rows.any { it.optBoolean("acknowledged", false) }) { "Inbox full" }
        if (rows.size >= 500) rows.removeAt(rows.indexOfFirst { it.optBoolean("acknowledged", false) })
        val row = JSONObject().put("id", next++).put("from", from).put("text", text.trim())
            .put("urgent", urgent).put("time_ms", System.currentTimeMillis()).put("acknowledged", false)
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
}
