package com.cid0980.workspacechat

import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ChatUiTest {
    private val now = 1_000_000_000L

    @Test
    fun presenceDistinguishesListeningWorkingAndAway() {
        assertEquals(ChatUi.Presence.NEVER, ChatUi.presence(now, 0L, "working"))
        assertEquals(ChatUi.Presence.LISTENING, ChatUi.presence(now, now - 30_000L, "idle"))
        assertEquals(ChatUi.Presence.WORKING, ChatUi.presence(now, now - 30_000L, "working"))
        // A long tool call between requests still counts as working for a bounded time.
        assertEquals(ChatUi.Presence.WORKING, ChatUi.presence(now, now - 5 * 60_000L, "working"))
        // A stale "working" status must not claim an agent that stopped making requests.
        assertEquals(ChatUi.Presence.AWAY, ChatUi.presence(now, now - 11 * 60_000L, "working"))
        assertEquals(ChatUi.Presence.AWAY, ChatUi.presence(now, now - 2 * 60_000L, "idle"))
    }

    @Test
    fun headerSaysWhenNobodyIsListening() {
        assertEquals(
            "No agent listening · last seen 12 min ago",
            ChatUi.headerStatus(true, "Tunnel connected", ChatUi.Presence.AWAY, now, now - 12 * 60_000L, 3),
        )
        assertEquals(
            "Agent listening · 2 unread",
            ChatUi.headerStatus(true, "Tunnel connected", ChatUi.Presence.LISTENING, now, now, 2),
        )
        assertEquals(
            "Offline · messages are saved",
            ChatUi.headerStatus(false, "Stopped", ChatUi.Presence.LISTENING, now, now, 0),
        )
        assertEquals("3 h ago", ChatUi.ago(now, now - 3 * 3_600_000L))
    }

    @Test
    fun attachmentAnnouncementBecomesACard() {
        val parsed = ChatUi.parseAttachment(
            "Attachment: Screenshot (1).jpg (441006 bytes). Download with GET /attachments/read?id=1797358412502",
        )
        assertEquals(ChatUi.Attachment("Screenshot (1).jpg", 441006L, 1797358412502L), parsed)
        assertEquals("441 KB", ChatUi.fileSize(parsed!!.size))
        assertEquals("Image", ChatUi.fileKind(parsed.name))
        assertEquals("PDF", ChatUi.fileKind("report.pdf"))
        assertEquals("JPG", ChatUi.fileBadge(parsed.name))
        assertEquals("FILE", ChatUi.fileBadge("notes"))
        assertEquals("2.5 MB", ChatUi.fileSize(2_500_000L))
        assertNull(ChatUi.parseAttachment("Attachment: please look at the build"))
    }

    @Test
    fun consecutiveMessagesShareOneStatusLine() {
        assertTrue(ChatUi.groupedWithNext(false, now, false, false, false, now + 60_000L, false, false))
        // A read message is not grouped with an unread one, so each state stays visible.
        assertFalse(ChatUi.groupedWithNext(false, now, false, true, false, now + 60_000L, false, false))
        assertFalse(ChatUi.groupedWithNext(false, now, false, false, true, now + 60_000L, false, false))
        assertFalse(ChatUi.groupedWithNext(true, now, false, false, true, now + 10 * 60_000L, false, false))
    }

    @Test
    fun taskListIsValidatedAndSummarised() {
        val tasks = AgentTask.parse(
            JSONArray()
                .put(JSONObject().put("text", "Read  the\nmessages").put("state", "done"))
                .put(JSONObject().put("text", "Build the app").put("state", "active"))
                .put(JSONObject().put("text", "Publish")),
        )
        assertEquals(listOf(AgentTask("Read the messages", "done"), AgentTask("Build the app", "active"), AgentTask("Publish", "pending")), tasks)
        assertEquals("1/3", ChatUi.taskProgress(tasks))
        assertEquals(3, AgentTask.toJson(tasks).length())
        assertTrue(AgentTask.parse(null).isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            AgentTask.parse(JSONArray().put(JSONObject().put("text", "Step").put("state", "finished")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AgentTask.parse(JSONArray().apply { repeat(13) { put(JSONObject().put("text", "Step $it")) } })
        }
    }

    @Test
    fun webLinksInMessagesAreDetected() {
        val view = TextView(RuntimeEnvironment.getApplication())
        ChatUi.setLinkedText(view, "Install https://github.com/cid0980/workspace-live-chat/releases when ready")
        assertEquals(1, view.urls.size)
        assertEquals("https://github.com/cid0980/workspace-live-chat/releases", view.urls[0].url)
    }

    @Test
    fun notificationShowsWhatTheReplySays() {
        assertEquals("Build passed.\nAPK is ready.", ChatUi.notificationPreview("  Build passed.  \n\n  APK is ready. "))
        assertEquals(
            "Sent a file: report.pdf",
            ChatUi.notificationPreview("Attachment: report.pdf (2048 bytes). Download with GET /attachments/read?id=7"),
        )
        val long = ChatUi.notificationPreview("word ".repeat(200))
        assertEquals(ChatUi.NOTIFICATION_PREVIEW_CHARS, long.length)
        assertTrue(long.endsWith("…"))
    }

    @Test
    fun taskBarNamesTheCurrentStepAndWhatFollows() {
        val tasks = listOf(AgentTask("Read messages", "done"), AgentTask("Build", "active"), AgentTask("Publish", "pending"))
        assertEquals(ChatUi.TaskHeadline("NOW", "Build", "Next: Publish"), ChatUi.taskHeadline(tasks, "Compiling"))
        val last = listOf(AgentTask("Read messages", "done"), AgentTask("Publish", "active"))
        assertEquals(ChatUi.TaskHeadline("NOW", "Publish", "Uploading the APK"), ChatUi.taskHeadline(last, "Uploading the APK"))
        assertEquals(ChatUi.TaskHeadline("NOW", "Publish", "Last step"), ChatUi.taskHeadline(last, ""))
        assertEquals(ChatUi.TaskHeadline("DONE", "All steps finished", ""), ChatUi.taskHeadline(listOf(AgentTask("Build", "done")), ""))
        assertEquals(ChatUi.TaskHeadline("NOW", "Working on your request", ""), ChatUi.taskHeadline(emptyList(), " "))
        assertEquals(ChatUi.TaskHeadline("NOW", "Getting ready", "Next: Build"), ChatUi.taskHeadline(listOf(AgentTask("Build", "pending")), ""))
    }

    @Test
    fun onlyLongRepliesFold() {
        assertFalse(ChatUi.shouldFold("Short answer.\nTwo lines."))
        assertTrue(ChatUi.shouldFold("x".repeat(ChatUi.FOLD_CHARS + 1)))
        assertTrue(ChatUi.shouldFold("line\n".repeat(ChatUi.FOLD_LINES)))
    }

    @Test
    fun replyIsOnTheWayOnlyAfterAReadReceiptWhileAnAgentIsThere() {
        val readAt = now - 20_000L
        assertTrue(ChatUi.replyComing(now, ChatUi.Presence.LISTENING, readAt, false))
        assertTrue(ChatUi.replyComing(now, ChatUi.Presence.WORKING, readAt, false))
        // Not read yet, already answered, nobody there, or read too long ago.
        assertFalse(ChatUi.replyComing(now, ChatUi.Presence.WORKING, 0L, false))
        assertFalse(ChatUi.replyComing(now, ChatUi.Presence.WORKING, readAt, true))
        assertFalse(ChatUi.replyComing(now, ChatUi.Presence.AWAY, readAt, false))
        assertFalse(ChatUi.replyComing(now, ChatUi.Presence.WORKING, now - ChatUi.REPLY_COMING_WINDOW_MS - 1, false))
    }
}
