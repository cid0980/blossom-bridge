package com.cid0980.workspacechat

import android.app.Notification
import android.app.NotificationManager
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class TwoChatsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val manager get() = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private fun shown(id: Int): Notification? = shadowOf(manager).getNotification(id)

    @Before
    fun start() {
        TestState.reset(app)
        manager.cancelAll()
    }

    @After
    fun tidy() {
        manager.cancelAll()
        TestState.reset(app)
    }

    @Test
    fun eachChatKeepsItsOwnMessages() {
        val first = Inbox(app)
        val second = Inbox(app, 1)
        first.add("user", "For the first agent")
        second.add("user", "For the second agent")
        second.add("agent", "Only Chat 2 sees this")

        assertEquals(1, first.messages().length())
        assertEquals(2, second.messages().length())
        assertEquals("For the first agent", first.messages(unreadOnly = true).getJSONObject(0).getString("text"))
        assertEquals("For the second agent", second.messages(unreadOnly = true).getJSONObject(0).getString("text"))
        // What was written is still there for a new process, each in its own place.
        assertEquals(1, Inbox(app).messages().length())
        assertEquals(2, Inbox(app, 1).messages().length())
        assertTrue(app.getSharedPreferences("inbox2", Context.MODE_PRIVATE).all.isNotEmpty())
    }

    @Test
    fun theProcessHoldsOneInboxPerChat() {
        val first = ChatService.sharedInbox(app, 0)
        val second = ChatService.sharedInbox(app, 1)
        assertTrue(first !== second)
        assertTrue(first === ChatService.sharedInbox(app, 0))
        assertTrue(second === ChatService.sharedInbox(app, 1))

        second.add("user", "Second")
        assertEquals(0, first.messages().length())
    }

    @Test
    fun switchingChatsIsRememberedAndMarksChat2AsUsed() {
        assertEquals(0, ChatService.current)
        assertFalse(ChatService.severalChatsInUse(app))

        ChatService.showChat(app, 1)
        assertEquals(1, ChatService.current)
        assertEquals(1, prefs.getInt("current_chat", 0))
        assertTrue(ChatService.severalChatsInUse(app))
        // The fields the widget and the task card read follow the chat on screen.
        ChatService.agentMessage = "Working for Chat 2"
        assertEquals("Working for Chat 2", ChatService.sides[1].agentMessage)
        assertEquals("", ChatService.sides[0].agentMessage)

        ChatService.showChat(app, 0)
        assertEquals(0, prefs.getInt("current_chat", 1))
        assertEquals("", ChatService.agentMessage)
        // Going back does not hide Chat 2 again.
        assertTrue(ChatService.severalChatsInUse(app))
        // A number that is not a chat cannot be shown.
        ChatService.showChat(app, 7)
        assertEquals(ChatUi.TOGETHER, ChatService.current)
        // Together has no agent of its own: the steps and the connection stay those of the chat that was open before it.
        ChatService.showChat(app, 2)
        ChatService.showChat(app, ChatUi.TOGETHER)
        assertEquals(2, ChatService.agentChat)
        assertEquals(2, prefs.getInt("agent_chat", 0))
        assertEquals(ChatUi.TOGETHER, prefs.getInt("current_chat", 0))
    }

    @Test
    fun aNewTokenForOneChatLeavesTheOtherAlone() {
        prefs.edit().putString("token", "first-token").putString("token2", "second-token").commit()
        assertEquals("first-token", ChatService.token(app, 0))
        assertEquals("second-token", ChatService.token(app, 1))

        val fresh = ChatService.rotateToken(app, 1)

        assertEquals(fresh, ChatService.token(app, 1))
        assertNotEquals("second-token", fresh)
        assertEquals("first-token", ChatService.token(app, 0))
        // The old token is remembered as a fingerprint only, never as itself.
        assertTrue(ChatService.wasRotatedAway(app, "second-token"))
        assertFalse(ChatService.wasRotatedAway(app, "first-token"))
        assertFalse(prefs.all.values.any { it.toString().contains("second-token") })
    }

    @Test
    fun aReplyInChat2HasItsOwnNotificationThatOpensChat2() {
        ChatService.showChat(app, 1)
        ChatService.showChat(app, 0)
        ChatService.notifyReply(app, "Chat 2 is done.", emptyList(), 1)

        assertNull(shown(ChatService.REPLY_NOTIFICATION))
        val notification = shown(ChatService.REPLY_NOTIFICATION_2)!!
        assertEquals("Your agent · Chat 2", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("Chat 2 is done.", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals("New message in Chat 2", notification.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals("Reply in Chat 2", notification.actions[0].remoteInputs.single().label.toString())
        val open = shadowOf(notification.contentIntent).savedIntent
        assertEquals(MainActivity::class.java.name, open.component!!.className)
        assertEquals(1, open.getIntExtra(ChatService.EXTRA_CHAT, 0))
        notification.actions.forEach { action ->
            assertEquals(1, shadowOf(action.actionIntent).savedIntent.getIntExtra(ChatService.EXTRA_CHAT, 0))
        }

        // Chat 1 gets its own, next to it.
        ChatService.notifyReply(app, "Chat 1 is done.", emptyList(), 0)
        val first = shown(ChatService.REPLY_NOTIFICATION)!!
        assertEquals("Your agent · Chat 1", first.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(0, shadowOf(first.contentIntent).savedIntent.getIntExtra(ChatService.EXTRA_CHAT, 0))
        assertEquals("Chat 2 is done.", shown(ChatService.REPLY_NOTIFICATION_2)!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(1, ChatService.sides[0].unseenCount)
        assertEquals(1, ChatService.sides[1].unseenCount)
    }

    @Test
    fun nothingMentionsASecondChatUntilItWasOpened() {
        ChatService.notifyReply(app, "Build passed.")

        val notification = shown(ChatService.REPLY_NOTIFICATION)!!
        assertEquals("Your agent", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("Reply to your agent", notification.actions[0].remoteInputs.single().label.toString())
        assertEquals(
            "New message from your workspace agent",
            notification.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
    }

    @Test
    fun aReplyInTheChatOnScreenIsQuietButTheOtherChatStillNotifies() {
        ChatService.chatVisible = true
        ChatService.notifyReply(app, "You are reading this", emptyList(), 0)
        assertNull(shown(ChatService.REPLY_NOTIFICATION))

        ChatService.notifyReply(app, "This one is in the other chat", emptyList(), 1)
        assertEquals("This one is in the other chat", shown(ChatService.REPLY_NOTIFICATION_2)!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    }

    private fun answerFromNotification(text: String, chat: Int) {
        val intent = Intent(app, NotificationReplyReceiver::class.java).setAction(ChatService.ACTION_REPLY).putExtra(ChatService.EXTRA_CHAT, chat)
        RemoteInput.addResultsToIntent(
            arrayOf(RemoteInput.Builder(ChatService.KEY_REPLY_TEXT).build()), intent,
            Bundle().apply { putCharSequence(ChatService.KEY_REPLY_TEXT, text) },
        )
        NotificationReplyReceiver().onReceive(app, intent)
    }

    @Test
    fun anAnswerTypedInANotificationGoesToTheChatItWasAbout() {
        ChatService.notifyReply(app, "Ready to publish?", emptyList(), 1)

        answerFromNotification("Yes, go ahead", 1)

        assertEquals(0, ChatService.sharedInbox(app, 0).messages().length())
        val saved = ChatService.sharedInbox(app, 1).messages()
        assertEquals(1, saved.length())
        assertEquals("Yes, go ahead", saved.getJSONObject(0).getString("text"))
        assertEquals(2, shown(ChatService.REPLY_NOTIFICATION_2)!!.extras.getParcelableArray(Notification.EXTRA_MESSAGES)!!.size)
        assertNull(shown(ChatService.REPLY_NOTIFICATION))
    }

    @Test
    fun openingOneChatClearsOnlyItsOwnNotification() {
        ChatService.notifyReply(app, "First", emptyList(), 0)
        ChatService.notifyReply(app, "Second", emptyList(), 1)

        ChatService.chatOpened(app, 1)
        assertNull(shown(ChatService.REPLY_NOTIFICATION_2))
        assertEquals(0, ChatService.sides[1].unseenCount)
        assertEquals("First", shown(ChatService.REPLY_NOTIFICATION)!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(1, ChatService.sides[0].unseenCount)

        // Mark as read on a notification clears the chat it belongs to.
        NotificationReplyReceiver().onReceive(app, Intent(app, NotificationReplyReceiver::class.java).setAction(ChatService.ACTION_MARK_READ).putExtra(ChatService.EXTRA_CHAT, 0))
        assertNull(shown(ChatService.REPLY_NOTIFICATION))
    }

    @Test
    fun eachChatRemembersWhichAddressItsOwnAgentReached() {
        ChatService.url = "https://new-name.trycloudflare.com"
        ChatService.agentReached(app, 1)

        assertEquals("https://new-name.trycloudflare.com", ChatService.agentUrl(app, 1))
        // Chat 1's agent has not used the new address yet, so Chat 1 still offers it.
        assertNull(ChatService.agentUrl(app, 0))
        assertEquals("https://new-name.trycloudflare.com", prefs.getString("agent_url2", null))
    }

    @Test
    fun wordsForTheSwitchAndTheSettings() {
        assertEquals("token", ChatUi.chatKey("token", 0))
        assertEquals("token2", ChatUi.chatKey("token", 1))
        assertEquals("draft2", ChatUi.chatKey("draft", 1))
        assertEquals("Chat 1", ChatUi.chatName(0))
        assertEquals("Chat 2", ChatUi.chatName(1))
        assertEquals("Your agent", ChatUi.agentName(1, false))
        assertEquals("Your agent · Chat 2", ChatUi.agentName(1, true))
        assertEquals("token3", ChatUi.chatKey("token", 2))
        assertEquals("draft_together", ChatUi.chatKey("draft", ChatUi.TOGETHER))
        assertEquals("Chat 3", ChatUi.chatName(2))
        assertEquals("Together", ChatUi.chatName(ChatUi.TOGETHER))
        assertEquals("Your agent · Chat 3", ChatUi.agentName(2, true))
        assertEquals("Your agents · Together", ChatUi.agentName(ChatUi.TOGETHER, true))
        assertEquals("Agent 2 · Together", ChatUi.agentName(ChatUi.TOGETHER, true, 2))
        assertEquals("Chat 1 is open. Tap for the other chats, or hold and slide to one", ChatUi.chatSwitchWords(0, emptyList()))
        assertEquals(
            "Chat 2 is open. Tap for the other chats, or hold and slide to one. New replies in Chat 1 and Together",
            ChatUi.chatSwitchWords(1, listOf(0, ChatUi.TOGETHER)),
        )
        assertEquals("Chat 1 · open", ChatUi.chatListLine(0, open = true, unseen = false))
        assertEquals("Chat 3 · new reply", ChatUi.chatListLine(2, open = false, unseen = true))
        assertEquals("Together", ChatUi.chatListLine(ChatUi.TOGETHER, open = false, unseen = false))
        assertEquals("Prompt 3 copied. Paste it in your third Arena chat, then clear the clipboard.", ChatUi.promptCopied(2))
    }

    @Test
    fun textSizeAndTimes() {
        assertEquals(listOf("Small", "Normal", "Large"), ChatUi.TEXT_SIZES.map { it.second })
        assertTrue(ChatUi.textScale("small") < 1f)
        assertEquals(1f, ChatUi.textScale("normal"))
        assertEquals(1f, ChatUi.textScale(null))
        assertEquals(1f, ChatUi.textScale("something else"))
        assertTrue(ChatUi.textScale("large") > 1f)

        // 16 Dec 2026 15:33 UTC.
        val now = 1_797_435_180_000L
        val minute = 60_000L
        val day = 24 * 60 * minute
        assertEquals("Today 15:03", ChatUi.dayTime(now - 30 * minute, now, ZoneOffset.UTC))
        assertEquals("Yesterday 15:33", ChatUi.dayTime(now - day, now, ZoneOffset.UTC))
        assertEquals("14 Dec 15:33", ChatUi.dayTime(now - 2 * day, now, ZoneOffset.UTC))
        assertEquals("15:03", ChatUi.clock(now - 30 * minute, now, ZoneOffset.UTC))
        assertEquals("Yesterday 15:33", ChatUi.clock(now - day, now, ZoneOffset.UTC))
    }
}
