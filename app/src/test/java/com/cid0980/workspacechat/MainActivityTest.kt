package com.cid0980.workspacechat

import android.graphics.Paint
import android.os.Looper
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class MainActivityTest {
    private lateinit var inbox: Inbox

    private fun texts(view: View, out: MutableList<String> = mutableListOf()): List<String> {
        if (view is TextView && view.visibility == View.VISIBLE) out += view.text.toString()
        if (view is ViewGroup && view.visibility == View.VISIBLE) for (i in 0 until view.childCount) texts(view.getChildAt(i), out)
        return out
    }

    /** Finds a view that is actually shown: nothing above it may be hidden. */
    private fun find(view: View, match: (View) -> Boolean): View? {
        if (view.visibility != View.VISIBLE) return null
        if (match(view)) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i), match)?.let { return it }
        return null
    }

    private fun text(root: View, value: String) = find(root) { it is TextView && it.text.toString() == value } as TextView?

    private fun open(): ViewGroup {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        return activity.findViewById(android.R.id.content)
    }

    @Before
    fun connectedBridge() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("inbox", 0).edit().clear().commit()
        app.getSharedPreferences("settings", 0).edit().clear().commit()
        inbox = Inbox(app)
        ChatService.inbox = inbox
        ChatService.url = "https://example.trycloudflare.com"
        ChatService.state = "Tunnel connected"
        ChatService.lastAgentSeenMs = System.currentTimeMillis()
        ChatService.agentState = "idle"
        ChatService.agentMessage = ""
        ChatService.agentTasks = emptyList()
    }

    @After
    fun reset() {
        ChatService.agentState = "idle"
        ChatService.agentMessage = ""
        ChatService.agentTasks = emptyList()
        ChatService.lastAgentSeenMs = 0L
    }

    @Test
    fun chatScreenShowsMessagesTasksAndKeepsTheDraftBoxFocused() {
        ChatService.agentState = "working"
        ChatService.agentMessage = "Running tests"
        ChatService.agentTasks = AgentTask.parse(
            JSONArray()
                .put(JSONObject().put("text", "Read messages").put("state", "done"))
                .put(JSONObject().put("text", "Run tests").put("state", "active"))
                .put(JSONObject().put("text", "Publish the APK")),
        )
        inbox.add("agent", "See https://example.com/build for the result")
        inbox.add("user", "Attachment: photo.jpg (2048 bytes). Download with GET /attachments/read?id=7")

        val root = open()
        val shown = texts(root)

        assertTrue(shown.toString(), shown.any { it.startsWith("Agent working") })
        // The task bar names the current step and the one after it.
        assertTrue(shown.toString(), "NOW" in shown)
        assertTrue(shown.toString(), "Next: Publish the APK" in shown)
        assertEquals(2, shown.count { it == "Run tests" })
        val finished = text(root, "Read messages")!!
        assertTrue(finished.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG != 0)
        assertEquals(0, text(root, "Publish the APK")!!.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG)
        assertNotNull(find(root) { it.contentDescription == "1 of 3 steps done" })
        assertTrue(shown.toString(), "photo.jpg" in shown)
        assertTrue(shown.toString(), shown.none { it.startsWith("Attachment:") })

        // Tapping the bar folds the step list away and keeps the summary.
        find(root) { it.contentDescription == "Agent working: Run tests" }!!.performClick()
        assertNull(text(root, "Read messages"))
        assertNotNull(text(root, "Next: Publish the APK"))

        val input = find(root) { it is EditText } as EditText
        input.setText("on my way")
        find(root) { it.contentDescription == "Send message" }!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("", input.text.toString())
        assertTrue(input.isFocused)
        assertEquals("on my way", inbox.messages().getJSONObject(2).getString("text"))
    }

    @Test
    fun repliesShowFormattingInsteadOfMarks() {
        inbox.add("agent", "**Build passed.** Next:\n1. Install the APK\n- open `Settings`\n```sh\n./gradlew test\n```\nDetails: https://example.com/run")

        val root = open()
        val shown = texts(root)

        assertTrue(shown.toString(), "Build passed. Next:" in shown)
        assertTrue(shown.toString(), shown.containsAll(listOf("1.", "Install the APK", "•", "open Settings", "sh", "./gradlew test", "Copy")))
        assertTrue(shown.toString(), shown.none { "**" in it || "```" in it || "`" in it })
        val first = text(root, "Build passed. Next:")!!
        val styled = first.text as Spanned
        val bold = styled.getSpans(0, styled.length, StyleSpan::class.java).single()
        assertEquals("Build passed.", styled.substring(styled.getSpanStart(bold), styled.getSpanEnd(bold)))
        assertEquals("https://example.com/run", text(root, "Details: https://example.com/run")!!.urls.single().url)
    }

    @Test
    fun longRepliesStartFoldedAndOpenOnTap() {
        inbox.add("agent", "Short reply")
        inbox.add("agent", (1..40).joinToString("\n") { "Line $it of a long build log" })

        val root = open()

        assertEquals(1, texts(root).count { it == "Show more" })
        text(root, "Show more")!!.performClick()
        assertNull(text(root, "Show more"))
        text(root, "Show less")!!.performClick()
        assertNotNull(text(root, "Show more"))
    }

    @Test
    fun replyOnTheWayShowsOnlyAfterYourNewestMessageWasRead() {
        val waiting = "Your agent read your message and is working on a reply"
        val id = inbox.add("user", "Is the build green?").getLong("id")

        val root = open()
        assertNull(find(root) { it.contentDescription == waiting })

        inbox.ack(setOf(id))
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertNotNull(find(root) { it.contentDescription == waiting })
        assertTrue(texts(root).any { it.endsWith("Read") })

        inbox.add("agent", "Yes, all tests pass.")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertNull(find(root) { it.contentDescription == waiting })
        assertFalse(texts(root).any { it.startsWith("Read ·") })
    }
}
