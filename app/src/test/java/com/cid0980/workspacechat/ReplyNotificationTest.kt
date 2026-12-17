package com.cid0980.workspacechat

import android.app.Notification
import android.app.NotificationManager
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class ReplyNotificationTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val manager get() = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private fun shown(): Notification? = shadowOf(manager).getNotification(ChatService.REPLY_NOTIFICATION)

    @Before
    fun reset() {
        ChatService.chatVisible = false
        ChatService.chatOpened(app)
    }

    @After
    fun tidy() = reset()

    @Test
    fun notificationCarriesTheReplyText() {
        ChatService.notifyReply(app, "Build passed.")
        ChatService.notifyReply(app, "The APK is ready to install.")

        val notification = shown()!!
        assertEquals("The APK is ready to install.", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(2, notification.number)
        assertEquals(2, notification.extras.getParcelableArray(Notification.EXTRA_MESSAGES)!!.size)
        // The lock-screen version never contains the message.
        assertEquals(
            "New message from your workspace agent",
            notification.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
    }

    @Test
    fun openingTheChatClearsTheNotificationAndStartsACleanCount() {
        ChatService.notifyReply(app, "First")
        ChatService.chatOpened(app)
        assertNull(shown())

        ChatService.notifyReply(app, "Second")
        assertEquals(1, shown()!!.extras.getParcelableArray(Notification.EXTRA_MESSAGES)!!.size)
    }

    @Test
    fun noNotificationWhileTheChatIsOnScreen() {
        ChatService.chatVisible = true
        ChatService.notifyReply(app, "You are already reading this")
        assertNull(shown())
    }

    @Test
    fun quietModeKeepsTheUnseenCountAndDoesNotSuppressOtherChats() {
        val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val key = ChatUi.chatKey(ChatUi.KEY_QUIET_UNTIL, 0)
        val enabledKey = ChatUi.chatKey(ChatUi.KEY_CHAT_NOTIFICATIONS, 0)
        val otherEnabledKey = ChatUi.chatKey(ChatUi.KEY_CHAT_NOTIFICATIONS, 1)
        val otherQuietKey = ChatUi.chatKey(ChatUi.KEY_QUIET_UNTIL, 1)
        prefs.edit().putLong(key, System.currentTimeMillis() + 60_000L)
            .putBoolean(otherEnabledKey, true).putLong(otherQuietKey, 0L).commit()
        try {
            ChatService.notifyReply(app, "Quiet reply", chat = 0)
            assertNull(shown())
            assertEquals(1, ChatService.sides[0].unseenCount)
            ChatService.chatOpened(app, 1)
            ChatService.notifyReply(app, "Other chat alerts", chat = 1)
            assertEquals("Other chat alerts", shadowOf(manager).getNotification(ChatService.REPLY_NOTIFICATION_2)!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            ChatService.chatOpened(app, 1)
            prefs.edit().putLong(key, 0L).commit()
            ChatService.notifyReply(app, "Alert after quiet", chat = 0)
            assertEquals(2, shown()!!.number)
            val lines = shown()!!.extras.getParcelableArray(Notification.EXTRA_MESSAGES)!!
            assertEquals(1, lines.size)
            assertEquals("Alert after quiet", (lines[0] as Bundle).getCharSequence("text").toString())
            ChatService.chatOpened(app, 0)
            prefs.edit().putBoolean(enabledKey, false).commit()
            ChatService.notifyReply(app, "Disabled", chat = 0)
            assertNull(shown())
            assertEquals(1, ChatService.sides[0].unseenCount)
            prefs.edit().putBoolean(enabledKey, true).commit()
            ChatService.notifyReply(app, "Enabled again", chat = 0)
            val enabledLines = shown()!!.extras.getParcelableArray(Notification.EXTRA_MESSAGES)!!
            assertEquals(1, enabledLines.size)
            assertEquals("Enabled again", (enabledLines[0] as Bundle).getCharSequence("text").toString())
        } finally {
            prefs.edit().remove(key).remove(enabledKey).remove(otherEnabledKey).remove(otherQuietKey).commit()
            ChatService.chatOpened(app, 0)
            ChatService.chatOpened(app, 1)
        }
    }

    @Test
    fun previewsCanBeTurnedOff() {
        val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("notify_preview", false).commit()
        try {
            ChatService.notifyReply(app, "Private detail")
            assertEquals("New message from your workspace agent", shown()!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        } finally {
            prefs.edit().remove("notify_preview").commit()
        }
    }

    private fun answerFromNotification(text: String) {
        val intent = Intent(app, NotificationReplyReceiver::class.java).setAction(ChatService.ACTION_REPLY)
        RemoteInput.addResultsToIntent(
            arrayOf(RemoteInput.Builder(ChatService.KEY_REPLY_TEXT).build()), intent,
            Bundle().apply { putCharSequence(ChatService.KEY_REPLY_TEXT, text) },
        )
        NotificationReplyReceiver().onReceive(app, intent)
    }

    @Test
    fun notificationOffersReplyWithTheAgentsAnswersAndMarkAsRead() {
        ChatService.notifyReply(app, "Which look do you want?", listOf("Look A", "Look B"))

        val actions = shown()!!.actions
        assertEquals(listOf("Reply", "Mark as read"), actions.map { it.title.toString() })
        val field = actions[0].remoteInputs.single()
        assertEquals(ChatService.KEY_REPLY_TEXT, field.resultKey)
        assertEquals(listOf("Look A", "Look B"), field.choices.map { it.toString() })
        // The lock-screen version offers no way to answer.
        assertNull(shown()!!.publicVersion.actions)
    }

    @Test
    fun answerTypedInTheNotificationIsSavedAndJoinsTheConversation() {
        app.getSharedPreferences("inbox", Context.MODE_PRIVATE).edit().clear().commit()
        ChatService.inbox = Inbox(app)
        ChatService.notifyReply(app, "Ready to publish?")

        answerFromNotification("  Yes, go ahead  ")

        val saved = ChatService.sharedInbox(app).messages()
        assertEquals(1, saved.length())
        assertEquals("user", saved.getJSONObject(0).getString("from"))
        assertEquals("Yes, go ahead", saved.getJSONObject(0).getString("text"))
        val lines = shown()!!.extras.getParcelableArray(Notification.EXTRA_MESSAGES)!!
        assertEquals(2, lines.size)
        assertEquals("Yes, go ahead", (lines[1] as Bundle).getCharSequence("text").toString())
        // Your own line does not count as a new reply.
        assertEquals(1, shown()!!.number)
    }

    @Test
    fun answeringAnOldNotificationAfterMutingKeepsRepliesUnseen() {
        val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val key = ChatUi.chatKey(ChatUi.KEY_CHAT_NOTIFICATIONS, 0)
        app.getSharedPreferences("inbox", Context.MODE_PRIVATE).edit().clear().commit()
        ChatService.inbox = Inbox(app)
        try {
            ChatService.notifyReply(app, "Earlier reply")
            prefs.edit().putBoolean(key, false).commit()
            answerFromNotification("My answer")
            assertEquals("My answer", ChatService.sharedInbox(app).messages().getJSONObject(0).getString("text"))
            assertNull(shown())
            assertEquals(1, ChatService.sides[0].unseenCount)
        } finally {
            prefs.edit().remove(key).commit()
            ChatService.chatOpened(app, 0)
        }
    }

    @Test
    fun emptyAnswerSendsNothingAndMarkAsReadClearsTheNotification() {
        app.getSharedPreferences("inbox", Context.MODE_PRIVATE).edit().clear().commit()
        ChatService.inbox = Inbox(app)
        ChatService.notifyReply(app, "Ready to publish?")
        answerFromNotification("   ")
        assertEquals(0, ChatService.sharedInbox(app).messages().length())
        assertNull(shown())

        ChatService.notifyReply(app, "Still there?")
        NotificationReplyReceiver().onReceive(app, Intent(app, NotificationReplyReceiver::class.java).setAction(ChatService.ACTION_MARK_READ))
        assertNull(shown())
        assertEquals(0, ChatService.unseenReplyCount)
    }

    @Test
    fun oversizedReplyIsNotSilentlyCutOrMarkedRead() {
        app.getSharedPreferences("inbox", Context.MODE_PRIVATE).edit().clear().commit()
        ChatService.inbox = Inbox(app)
        ChatService.notifyReply(app, "Question")
        answerFromNotification("x".repeat(2001))
        assertEquals(0, ChatService.sharedInbox(app).messages().length())
        assertEquals(1, ChatService.sides[0].unseenCount)
        answerFromNotification("x".repeat(2000))
        assertEquals(2000, ChatService.sharedInbox(app).messages().getJSONObject(0).getString("text").length)
    }
}
