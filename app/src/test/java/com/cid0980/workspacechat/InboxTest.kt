package com.cid0980.workspacechat

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class InboxTest {
    private lateinit var app: Application

    @Before
    fun clearInbox() {
        app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("inbox", 0).edit().clear().commit()
    }

    @Test
    fun persistsMessagesAndAcknowledgementState() {
        val inbox = Inbox(app)
        val userMessage = inbox.add("user", "Please check the build")
        inbox.add("agent", "I am checking")

        assertEquals(1, inbox.pending())
        assertEquals(1, inbox.messages(unreadOnly = true).length())

        val restored = Inbox(app)
        assertEquals(2, restored.messages().length())
        assertEquals(1, restored.pending())
        restored.ack(setOf(userMessage.getLong("id")))

        assertEquals(0, Inbox(app).pending())
        assertEquals(0, Inbox(app).messages(unreadOnly = true).length())
    }

    @Test
    fun acknowledgementOnlyAcceptsExistingUserMessages() {
        val inbox = Inbox(app)
        val userMessage = inbox.add("user", "A user request")
        val agentMessage = inbox.add("agent", "A reply")

        assertThrows(IllegalArgumentException::class.java) {
            inbox.ack(setOf(agentMessage.getLong("id")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            inbox.ack(setOf(userMessage.getLong("id"), 999L))
        }
        assertEquals(1, inbox.pending())
        assertEquals(1, inbox.messages(unreadOnly = true).length())
    }

    @Test
    fun firstAcknowledgementRecordsWhenTheMessageWasRead() {
        val inbox = Inbox(app)
        val id = inbox.add("user", "Are you there?").getLong("id")
        assertEquals(0L, inbox.messages().getJSONObject(0).optLong("ack_ms"))

        val before = System.currentTimeMillis()
        inbox.ack(setOf(id))
        val readAt = inbox.messages().getJSONObject(0).getLong("ack_ms")
        assertTrue(readAt >= before)

        // Acknowledging again keeps the first read time.
        inbox.messages().getJSONObject(0).put("ack_ms", 5L)
        inbox.ack(setOf(id))
        assertEquals(5L, Inbox(app).messages().getJSONObject(0).getLong("ack_ms"))
    }
}
