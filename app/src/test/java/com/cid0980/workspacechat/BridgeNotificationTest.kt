package com.cid0980.workspacechat

import android.app.Notification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class BridgeNotificationTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val tasks = listOf(AgentTask("Read messages", "done"), AgentTask("Run tests", "active"), AgentTask("Publish the APK", "pending"))

    @Test
    fun stepsAreListedWhileTheAgentWorks() {
        val notice = ChatUi.bridgeNotice(ChatUi.Presence.WORKING, tasks, "Running tests", previews = true)
        assertEquals("Run tests", notice.title)
        assertEquals("1 of 3 done · Next: Publish the APK", notice.text)

        val extras = ChatService.bridgeNotification(app, notice).extras
        assertEquals("Run tests", extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(3, extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        assertEquals(1, extras.getInt(Notification.EXTRA_PROGRESS))
        assertEquals(
            listOf("✓  Read messages", "▸  Run tests", "·  Publish the APK"),
            extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)!!.map { it.toString() },
        )
    }

    @Test
    fun aLongListKeepsTheCurrentStepInView() {
        val many = (1..12).map { AgentTask("Step $it", if (it < 9) "done" else if (it == 9) "active" else "pending") }
        val notice = ChatUi.bridgeNotice(ChatUi.Presence.WORKING, many, "", previews = true)

        assertEquals(listOf("Step 7", "Step 8", "Step 9", "Step 10", "Step 11", "Step 12"), notice.steps.map { it.text })
        assertEquals("6 more in the chat", notice.more)
    }

    @Test
    fun stepTextsStayOutWhenPreviewsAreOff() {
        val notice = ChatUi.bridgeNotice(ChatUi.Presence.WORKING, tasks, "Running tests", previews = false)
        assertEquals(ChatUi.BridgeNotice("Agent working", "1 of 3 done", 1, 3, emptyList(), ""), notice)
        assertNull(ChatService.bridgeNotification(app, notice).extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES))
    }

    @Test
    fun quietWhenNobodyIsWorking() {
        for (presence in listOf(ChatUi.Presence.LISTENING, ChatUi.Presence.AWAY, ChatUi.Presence.NEVER)) {
            val notice = ChatUi.bridgeNotice(presence, tasks, "Running tests", previews = true)
            assertEquals(ChatUi.BridgeNotice("Blossom Bridge", "Secure chat bridge is running", 0, 0, emptyList(), ""), notice)
        }
        val extras = ChatService.bridgeNotification(app, ChatUi.bridgeNotice(ChatUi.Presence.AWAY, tasks, "", true)).extras
        assertEquals(0, extras.getInt(Notification.EXTRA_PROGRESS_MAX))
    }
}
