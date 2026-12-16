package com.cid0980.workspacechat

import android.graphics.Color
import android.text.util.Linkify
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Warm paper palette shared by the chat and settings screens. */
class Palette(dark: Boolean) {
    val canvas = if (dark) Color.rgb(38, 38, 36) else Color.rgb(250, 249, 245)
    val surface = if (dark) Color.rgb(48, 48, 46) else Color.WHITE
    val bubble = if (dark) Color.rgb(24, 24, 23) else Color.rgb(240, 238, 230)
    val chip = if (dark) Color.rgb(58, 57, 53) else Color.rgb(240, 238, 230)
    val line = if (dark) Color.rgb(64, 63, 59) else Color.rgb(229, 226, 216)
    val ink = if (dark) Color.rgb(250, 249, 245) else Color.rgb(41, 38, 35)
    val muted = if (dark) Color.rgb(176, 174, 165) else Color.rgb(115, 114, 108)
    val accent = if (dark) Color.rgb(224, 138, 146) else Color.rgb(193, 95, 104)
    val accentSoft = if (dark) Color.rgb(78, 52, 56) else Color.rgb(248, 228, 229)
    val onAccent = if (dark) Color.rgb(38, 38, 36) else Color.WHITE
    val link = if (dark) Color.rgb(148, 174, 210) else Color.rgb(72, 104, 150)
    val online = if (dark) Color.rgb(120, 190, 160) else Color.rgb(47, 125, 95)
    val away = if (dark) Color.rgb(214, 170, 96) else Color.rgb(176, 122, 36)
}

/** One step of the agent's optional task list. Display only; it is not proof of background work. */
data class AgentTask(val text: String, val state: String) {
    companion object {
        const val MAX_TASKS = 12
        private val states = setOf("pending", "active", "done")

        fun parse(array: JSONArray?): List<AgentTask> {
            if (array == null) return emptyList()
            require(array.length() <= MAX_TASKS) { "Too many tasks" }
            return (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                val text = item.getString("text").replace(Regex("\\s+"), " ").trim().take(100)
                val state = item.optString("state", "pending")
                require(text.isNotEmpty() && state in states) { "Invalid task" }
                AgentTask(text, state)
            }
        }

        fun toJson(tasks: List<AgentTask>): JSONArray = JSONArray().also { out ->
            tasks.forEach { out.put(JSONObject().put("text", it.text).put("state", it.state)) }
        }
    }
}

/** Presentation rules for the chat screen, kept out of the activity so they can be unit tested. */
object ChatUi {
    enum class Presence { NEVER, AWAY, LISTENING, WORKING }
    data class Attachment(val name: String, val size: Long, val id: Long)

    const val LISTENING_WINDOW_MS = 60_000L
    const val WORKING_WINDOW_MS = 10 * 60_000L
    const val GROUP_WINDOW_MS = 3 * 60_000L

    private val attachmentPattern =
        Regex("^Attachment: (.+) \\((\\d+) bytes\\)\\. Download with GET /attachments/read\\?id=(\\d+)$")

    /**
     * An agent only exists while an Arena turn is making authenticated requests. A recent request
     * means it is listening; a "working" status is trusted for a bounded time between requests.
     */
    fun presence(now: Long, lastSeen: Long, agentState: String): Presence {
        if (lastSeen <= 0L) return Presence.NEVER
        val age = now - lastSeen
        val working = agentState == "working"
        return when {
            age <= LISTENING_WINDOW_MS -> if (working) Presence.WORKING else Presence.LISTENING
            working && age <= WORKING_WINDOW_MS -> Presence.WORKING
            else -> Presence.AWAY
        }
    }

    fun ago(now: Long, then: Long): String {
        val minutes = ((now - then).coerceAtLeast(0L)) / 60_000L
        return when {
            minutes < 1 -> "moments ago"
            minutes < 60 -> "$minutes min ago"
            minutes < 48 * 60 -> "${minutes / 60} h ago"
            else -> "${minutes / (24 * 60)} days ago"
        }
    }

    fun headerStatus(online: Boolean, serviceState: String, presence: Presence, now: Long, lastSeen: Long, unread: Int): String {
        if (!online) return if (serviceState == "Stopped") "Offline · messages are saved" else serviceState
        val waiting = if (unread > 0) " · $unread unread" else ""
        return when (presence) {
            Presence.WORKING -> "Agent working$waiting"
            Presence.LISTENING -> "Agent listening$waiting"
            Presence.AWAY -> "No agent listening · last seen ${ago(now, lastSeen)}"
            Presence.NEVER -> "Bridge ready · no agent connected yet"
        }
    }

    fun composerHint(online: Boolean, presence: Presence): String = when {
        !online -> "Offline. Messages are saved on this phone."
        presence == Presence.WORKING || presence == Presence.LISTENING -> "Your agent reads new messages between steps."
        else -> "No agent is listening. Messages are saved; say resume in Arena."
    }

    fun parseAttachment(text: String): Attachment? {
        val match = attachmentPattern.matchEntire(text) ?: return null
        val size = match.groupValues[2].toLongOrNull() ?: return null
        val id = match.groupValues[3].toLongOrNull() ?: return null
        return Attachment(match.groupValues[1], size, id)
    }

    fun fileSize(bytes: Long): String = when {
        bytes < 1_000L -> "$bytes B"
        bytes < 1_000_000L -> "${(bytes + 500L) / 1_000L} KB"
        else -> String.format(Locale.US, "%.1f MB", bytes / 1_000_000.0)
    }

    fun fileKind(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase(Locale.US)
        return when {
            extension in setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "bmp") -> "Image"
            extension.isEmpty() || extension.length > 5 -> "File"
            else -> extension.uppercase(Locale.US)
        }
    }

    const val NOTIFICATION_PREVIEW_CHARS = 300

    /** What a reply notification shows: the message itself, tidied to a few lines. */
    fun notificationPreview(text: String): String {
        val attachment = parseAttachment(text)
        if (attachment != null) return "Sent a file: ${attachment.name}"
        val tidy = text.trim().replace(Regex("[ \\t]*\\n\\s*"), "\n").replace(Regex("[ \\t]{2,}"), " ")
        return if (tidy.length <= NOTIFICATION_PREVIEW_CHARS) tidy else tidy.take(NOTIFICATION_PREVIEW_CHARS - 1).trimEnd() + "…"
    }

    /** Short label for the square file tile, shown until a thumbnail loads. */
    fun fileBadge(name: String): String {
        val extension = name.substringAfterLast('.', "").uppercase(Locale.US)
        return if (extension.isEmpty() || extension.length > 4) "FILE" else extension
    }

    /** Consecutive messages from one sender share a single time/status line. */
    fun groupedWithNext(
        agent: Boolean, timeMs: Long, urgent: Boolean, acknowledged: Boolean,
        nextAgent: Boolean, nextTimeMs: Long, nextUrgent: Boolean, nextAcknowledged: Boolean,
    ): Boolean = agent == nextAgent && urgent == nextUrgent && (agent || acknowledged == nextAcknowledged) &&
        nextTimeMs - timeMs in 0..GROUP_WINDOW_MS

    /** The link mask must be set before the text: TextView only detects links inside setText. */
    fun setLinkedText(view: TextView, text: String) {
        view.autoLinkMask = Linkify.WEB_URLS
        view.linksClickable = true
        view.text = text
    }

    fun taskProgress(tasks: List<AgentTask>): String =
        if (tasks.isEmpty()) "" else "${tasks.count { it.state == "done" }}/${tasks.size}"
}
