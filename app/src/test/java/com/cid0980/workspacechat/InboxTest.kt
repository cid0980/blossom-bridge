package com.cid0980.workspacechat

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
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
}
