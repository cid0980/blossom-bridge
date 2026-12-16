package com.cid0980.workspacechat

import android.graphics.Paint
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class MainActivityTest {
    private fun texts(view: View, out: MutableList<String> = mutableListOf()): List<String> {
        if (view is TextView && view.visibility == View.VISIBLE) out += view.text.toString()
        if (view is ViewGroup && view.visibility == View.VISIBLE) for (i in 0 until view.childCount) texts(view.getChildAt(i), out)
        return out
    }

    private fun find(view: View, match: (View) -> Boolean): View? {
        if (match(view)) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i), match)?.let { return it }
        return null
    }

    @Test
    fun chatScreenShowsMessagesTasksAndKeepsTheDraftBoxFocused() {
        val app = RuntimeEnvironment.getApplication()
        val inbox = Inbox(app)
        ChatService.inbox = inbox
        ChatService.url = "https://example.trycloudflare.com"
        ChatService.state = "Tunnel connected"
        ChatService.lastAgentSeenMs = System.currentTimeMillis()
        ChatService.agentState = "working"
        ChatService.agentMessage = "Running tests"
        ChatService.agentTasks = AgentTask.parse(
            JSONArray()
                .put(JSONObject().put("text", "Read messages").put("state", "done"))
                .put(JSONObject().put("text", "Run tests").put("state", "active")),
        )
        inbox.add("agent", "See https://example.com/build for the result")
        inbox.add("user", "Attachment: photo.jpg (2048 bytes). Download with GET /attachments/read?id=7")

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        val root = activity.findViewById<ViewGroup>(android.R.id.content)
        val shown = texts(root)

        assertTrue(shown.toString(), shown.any { it.startsWith("Agent working") })
        assertTrue(shown.toString(), "Running tests" in shown)
        assertTrue(shown.toString(), shown.any { it.startsWith("1/2") })
        val finished = find(root) { it is TextView && it.text.toString() == "Read messages" } as TextView
        val current = find(root) { it is TextView && it.text.toString() == "Run tests" } as TextView
        assertTrue(finished.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG != 0)
        assertEquals(0, current.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG)
        assertTrue(find(root) { it.contentDescription == "1 of 2 steps done" } != null)
        assertTrue(shown.toString(), "photo.jpg" in shown)
        assertTrue(shown.toString(), shown.none { it.startsWith("Attachment:") })

        val input = find(root) { it is EditText } as EditText
        input.setText("on my way")
        val send = find(root) { it.contentDescription == "Send message" }!!
        send.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("", input.text.toString())
        assertTrue(input.isFocused)
        assertEquals("on my way", inbox.messages().getJSONObject(2).getString("text"))

        ChatService.agentState = "idle"
        ChatService.agentTasks = emptyList()
        ChatService.lastAgentSeenMs = 0L
    }
}
