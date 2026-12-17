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

    @Test
    fun pictureTypeComesFromTheBytesNotTheName() {
        fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
        assertEquals("image/jpeg", ChatUi.imageMime(bytes(0xFF, 0xD8, 0xFF, 0xE0)))
        assertEquals("image/png", ChatUi.imageMime(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)))
        assertEquals("image/gif", ChatUi.imageMime("GIF89a".toByteArray()))
        assertEquals("image/webp", ChatUi.imageMime("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.ISO_8859_1)))
        assertNull(ChatUi.imageMime("<svg onload=alert(1)>".toByteArray()))
        assertNull(ChatUi.imageMime("RIFF\u0000\u0000\u0000\u0000WAVE".toByteArray(Charsets.ISO_8859_1)))
        assertNull(ChatUi.imageMime(ByteArray(0)))
    }

    @Test
    fun pictureWithoutACaptionHasAPlainNameForPreviews() {
        assertEquals("Picture: chart.png", ChatUi.pictureText("chart.png", "  "))
        assertEquals("Build times this week", ChatUi.pictureText("chart.png", " Build times this week "))
        assertEquals("Sent a picture: chart.png", ChatUi.notificationPreview("Picture: chart.png"))
    }

    @Test
    fun quotesAreShortAndFreeOfFormattingMarks() {
        assertEquals("Build passed. Run ./gradlew test", ChatUi.quoteExcerpt("**Build passed.**\nRun `./gradlew test`"))
        assertEquals("File: report.pdf", ChatUi.quoteExcerpt("Attachment: report.pdf (2048 bytes). Download with GET /attachments/read?id=7"))
        assertEquals("Picture", ChatUi.quoteExcerpt("Picture: chart.png", picture = true))
        assertEquals("Build times this week", ChatUi.quoteExcerpt("Build times this week", picture = true))
        val long = ChatUi.quoteExcerpt("word ".repeat(100))
        assertEquals(ChatUi.QUOTE_CHARS, long.length)
        assertTrue(long.endsWith("…"))
    }

    @Test
    fun searchIgnoresCaseAndCountsFromTheNewestMatch() {
        // "rebuild" contains the word too, at its own place.
        assertEquals(listOf(0..4, 16..20), ChatUi.matches("Build passed, rebuild queued", "BUILD"))
        assertEquals(2, ChatUi.matches("aaaa", "aa").size)
        assertTrue(ChatUi.matches("anything", "").isEmpty())
        assertTrue(ChatUi.matches("Build", "test").isEmpty())
        assertEquals("No matches", ChatUi.searchCount(-1, 0))
        assertEquals("3 of 7", ChatUi.searchCount(2, 7))
    }

    @Test
    fun newAddressIsOfferedOnlyWhenTheAgentHasTheOldOne() {
        val old = "https://old.trycloudflare.com"
        val new = "https://new.trycloudflare.com"
        assertTrue(ChatUi.addressChanged(new, old, null))
        assertFalse(ChatUi.addressChanged(new, new, null))
        // Never reached by an agent, offline, or already dismissed for this address.
        assertFalse(ChatUi.addressChanged(new, null, null))
        assertFalse(ChatUi.addressChanged(null, old, null))
        assertFalse(ChatUi.addressChanged(new, old, new))
        assertTrue(ChatUi.addressChanged(new, old, old))
    }

    @Test
    fun oneCardAtATimeAndOnlyWhenSomethingNeedsYou() {
        val wait = ChatUi.OFFLINE_CARD_AFTER_MS
        assertEquals(ChatUi.Notice.NONE, ChatUi.notice(false, true, 0, true, 3))
        assertEquals(ChatUi.Notice.AWAY, ChatUi.notice(false, true, 0, false, 1))
        assertEquals(ChatUi.Notice.NONE, ChatUi.notice(false, true, 0, false, 0))
        // A short drop reconnects by itself and stays quiet.
        assertEquals(ChatUi.Notice.NONE, ChatUi.notice(false, false, wait - 1, false, 2))
        assertEquals(ChatUi.Notice.OFFLINE, ChatUi.notice(false, false, wait, false, 2))
        assertEquals(ChatUi.Notice.ADDRESS, ChatUi.notice(true, true, 0, false, 2))
    }

    @Test
    fun widgetSaysWhatTheAgentIsDoing() {
        val tasks = listOf(AgentTask("Read messages", "done"), AgentTask("Build", "active"), AgentTask("Publish", "pending"))
        assertEquals(
            ChatUi.WidgetSummary("Build", "1 of 3 steps · 2 new replies", 33, ChatUi.Pose.WORKING),
            ChatUi.widgetSummary(true, ChatUi.Presence.WORKING, tasks, "Compiling", 0, 2),
        )
        assertEquals(
            ChatUi.WidgetSummary("All steps finished", "1 of 1 steps", 100, ChatUi.Pose.DONE),
            ChatUi.widgetSummary(true, ChatUi.Presence.WORKING, listOf(AgentTask("Build", "done")), "", 0, 0),
        )
        assertEquals(
            ChatUi.WidgetSummary("Compiling", "Agent working", -1, ChatUi.Pose.WORKING),
            ChatUi.widgetSummary(true, ChatUi.Presence.WORKING, emptyList(), "Compiling", 0, 0),
        )
        assertEquals(
            ChatUi.WidgetSummary("Agent listening", "Ready for your message", -1, ChatUi.Pose.CALM),
            ChatUi.widgetSummary(true, ChatUi.Presence.LISTENING, emptyList(), "", 0, 0),
        )
        assertEquals(
            ChatUi.WidgetSummary("No agent listening", "1 new reply · 2 messages waiting", -1, ChatUi.Pose.WAITING),
            ChatUi.widgetSummary(true, ChatUi.Presence.AWAY, emptyList(), "", 2, 1),
        )
        assertEquals(
            ChatUi.WidgetSummary("No agent listening", "Say resume in Arena", -1, ChatUi.Pose.CALM),
            ChatUi.widgetSummary(true, ChatUi.Presence.NEVER, emptyList(), "", 0, 0),
        )
        assertEquals(
            ChatUi.WidgetSummary("Bridge offline", "Open the app to reconnect", -1, ChatUi.Pose.ASLEEP),
            ChatUi.widgetSummary(false, ChatUi.Presence.WORKING, tasks, "Compiling", 1, 0),
        )
    }

    @Test
    fun attachNoticeCountsWhatArrived() {
        assertEquals("File attached", ChatUi.attachNotice(1, 1, 1, false, null))
        assertEquals("Picture attached", ChatUi.attachNotice(1, 1, 1, true, null))
        assertEquals("3 files attached", ChatUi.attachNotice(3, 3, 3, false, null))
        assertEquals("2 pictures attached. 1 failed: that is not a picture", ChatUi.attachNotice(2, 3, 3, true, "that is not a picture"))
        assertEquals("Attachment failed: too large", ChatUi.attachNotice(0, 2, 2, false, "too large"))
        assertEquals("10 files attached. Only 10 at a time; choose the rest again", ChatUi.attachNotice(10, 10, 14, false, null))
    }

    @Test
    fun deleteRequestsAreDescribedInWords() {
        assertEquals("22 files and 18 folders", ChatUi.deleteCount(22, 18))
        assertEquals("1 file", ChatUi.deleteCount(1, 0))
        assertEquals("1 folder", ChatUi.deleteCount(0, 1))
        assertEquals(
            "**Delete request:** 2 folders.\nTap Review to see every name. Nothing is deleted until you confirm.",
            ChatUi.deleteCard(" ", 0, 2, 0),
        )
        assertEquals("Kept everything (delete request 3).", ChatUi.deleteAnswer(3, false, 0, 0, 0, emptyList()))
        assertEquals("Deleted 22 files and 18 folders, 664.5 MB freed (delete request 3).", ChatUi.deleteAnswer(3, true, 22, 18, 664_465_493, emptyList()))
        assertEquals(
            "Deleted 1 file, 5 B freed (delete request 4). Not deleted: a.apk (changed); old (not empty).",
            ChatUi.deleteAnswer(4, true, 1, 0, 5, listOf("a.apk (changed)", "old (not empty)")),
        )
        assertEquals("Nothing was deleted (delete request 5). Not deleted: a.apk (missing).", ChatUi.deleteAnswer(5, true, 0, 0, 0, listOf("a.apk (missing)")))
        assertEquals("Deleted 40 of 40 · 664.5 MB freed", ChatUi.deleteState("deleted", 40, 40, 664_465_493))
        assertEquals("You kept everything", ChatUi.deleteState("declined", 0, 40, 0))
        assertEquals("This request is no longer available", ChatUi.deleteState(null, 0, 0, 0))
    }

    @Test
    fun aStepThatRunsLongSaysForHowLong() {
        val tasks = listOf(AgentTask("Read", "done"), AgentTask("Build", "active"), AgentTask("Publish", "pending"))
        assertEquals("NOW", ChatUi.taskHeadline(tasks, "", 59_000L).label)
        assertEquals("NOW · 6 MIN", ChatUi.taskHeadline(tasks, "", 6 * 60_000L + 5_000L).label)
        assertEquals("NOW · 2 H", ChatUi.taskHeadline(emptyList(), "Thinking", 2 * 3_600_000L).label)
        assertEquals("DONE", ChatUi.taskHeadline(listOf(AgentTask("Read", "done")), "", 6 * 60_000L).label)
        assertEquals(ChatUi.WORKING_HINT, ChatUi.workingHint(30_000L))
        assertEquals("This step has been running for 6 min. ${ChatUi.WORKING_HINT}", ChatUi.workingHint(6 * 60_000L))
        assertEquals("40 s", ChatUi.waited(40_500L))
        assertEquals("0 s", ChatUi.waited(-5L))

        assertEquals("Build", ChatUi.currentStep("working", tasks, "Compiling"))
        assertEquals("note: Compiling", ChatUi.currentStep("working", emptyList(), " Compiling "))
        assertEquals("", ChatUi.currentStep("idle", tasks, "Compiling"))
    }

    @Test
    fun thePromptForANewChatSaysHowLongToStayAndPutsTheNoteBeforeTheConnection() {
        val plain = ChatUi.newChatPrompt("https://example.trycloudflare.com", "abc")
        val paragraphs = plain.split("\n\n")
        assertEquals(4, paragraphs.size)
        assertTrue(paragraphs[0].endsWith("https://github.com/cid0980/workspace-live-chat/blob/main/AGENTS.md"))
        assertTrue(paragraphs[2], paragraphs[2].startsWith("Stay in this turn and keep listening. I may take 10 to 40 minutes to answer."))
        assertTrue(paragraphs[2], paragraphs[2].contains("each new message starts the 50 minutes again"))
        assertTrue(paragraphs[2], paragraphs[2].endsWith("Say in the app before you stop listening."))
        assertEquals("URL: https://example.trycloudflare.com\nToken: abc", paragraphs[3])

        val pending = ChatUi.newChatPrompt("https://example.trycloudflare.com", "abc", ChatUi.NOT_LIVE_NOTE).split("\n\n")
        assertEquals(5, pending.size)
        assertEquals(ChatUi.NOT_LIVE_NOTE, pending[3])
        assertEquals(paragraphs[3], pending[4])

        val named = ChatUi.newChatPrompt("https://example.trycloudflare.com", "abc", chat = "Chat 2").split("\n\n")
        assertTrue(named[1], named[1].startsWith("This is my current phone chat connection for Chat 2 of the app. Use it to check /health and /chat/unread"))
        assertTrue(paragraphs[1], paragraphs[1].startsWith("This is my current phone chat connection. Use it to check /health and /chat/unread"))
    }

    @Test
    fun theLineUnderYourMessageSaysEditedAndRead() {
        assertEquals("9:41 AM · Not read yet", ChatUi.sentFooter("9:41 AM", urgent = false, edited = false, read = false))
        assertEquals("9:41 AM · Edited · Not read yet", ChatUi.sentFooter("9:41 AM", urgent = false, edited = true, read = false))
        assertEquals("Urgent · 9:41 AM · Edited · Read", ChatUi.sentFooter("9:41 AM", urgent = true, edited = true, read = true))
    }
}
