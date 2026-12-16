package com.cid0980.workspacechat

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun agentRepliesCanOfferUpToFourShortAnswers() {
        val inbox = Inbox(app)
        val question = inbox.add("agent", "Which look?", choices = listOf("Look A", "Look B"))
        assertEquals("Look B", question.getJSONArray("choices").getString(1))
        assertEquals(2, Inbox(app).messages().getJSONObject(0).getJSONArray("choices").length())

        assertThrows(IllegalArgumentException::class.java) { inbox.add("user", "Pick one", choices = listOf("Yes")) }
        assertThrows(IllegalArgumentException::class.java) { inbox.add("agent", "Too many", choices = List(Inbox.MAX_CHOICES + 1) { "Option $it" }) }
        assertThrows(IllegalArgumentException::class.java) { inbox.add("agent", "Empty", choices = listOf(" ")) }
        assertThrows(IllegalArgumentException::class.java) { inbox.add("agent", "Long", choices = listOf("x".repeat(Inbox.MAX_CHOICE_CHARS + 1))) }
        assertEquals(1, inbox.messages().length())
    }

    @Test
    fun aReplyCarriesAShortCopyOfTheMessageItAnswers() {
        val inbox = Inbox(app)
        val question = inbox.add("agent", "**Which** look do you want? " + "More detail. ".repeat(30))
        val answer = inbox.add("user", "The second one", replyTo = question.getLong("id"))

        val quoted = answer.getJSONObject("reply_to")
        assertEquals(question.getLong("id"), quoted.getLong("id"))
        assertEquals("agent", quoted.getString("from"))
        assertTrue(quoted.getString("text").startsWith("Which look do you want?"))
        assertEquals(ChatUi.QUOTE_CHARS, quoted.getString("text").length)
        assertFalse(inbox.add("user", "No quote").has("reply_to"))
        assertThrows(IllegalArgumentException::class.java) { inbox.add("user", "To nothing", replyTo = 999L) }
    }

    @Test
    fun picturesKeepTheirAttachmentDetails() {
        val inbox = Inbox(app)
        val picture = inbox.add("agent", ChatUi.pictureText("chart.png", ""), image = JSONObject().put("id", 4).put("name", "chart.png").put("size", 2048))

        assertEquals("Picture: chart.png", picture.getString("text"))
        assertEquals(4L, Inbox(app).messages().getJSONObject(0).getJSONObject("image").getLong("id"))
        val answer = inbox.add("user", "Nice chart", replyTo = picture.getLong("id"))
        assertEquals("Picture", answer.getJSONObject("reply_to").getString("text"))
    }
}
