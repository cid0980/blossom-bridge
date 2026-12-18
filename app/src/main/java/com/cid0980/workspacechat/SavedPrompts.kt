package com.cid0980.workspacechat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Stored privately on the phone, shared by the chats, and never sent until the user sends a message. */
internal class SavedPrompts(context: Context) {
    data class Prompt(val name: String, val text: String)
    private val prefs = context.getSharedPreferences("saved_prompts", Context.MODE_PRIVATE)

    fun all(): List<Prompt> = try {
        val json = JSONArray(prefs.getString("prompts", "[]"))
        (0 until json.length()).mapNotNull { i ->
            val item = json.optJSONObject(i) ?: return@mapNotNull null
            val name = item.optString("name")
            val text = item.optString("text")
            if (name.isBlank() || text.isBlank()) null else Prompt(name, text)
        }
    } catch (_: org.json.JSONException) { emptyList() }

    fun save(prompts: List<Prompt>): Boolean {
        val json = JSONArray()
        prompts.forEach { json.put(JSONObject().put("name", it.name).put("text", it.text)) }
        return prefs.edit().putString("prompts", json.toString()).commit()
    }
}
