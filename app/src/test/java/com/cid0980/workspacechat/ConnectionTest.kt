package com.cid0980.workspacechat

import android.app.Notification
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
class ConnectionTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("settings", 0)
    private val manager get() = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val clipboard get() = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val main = "https://calm-rose-petal-example.trycloudflare.com"
    private val second = "https://3a9f0c1d2b4e56.lhr.life"

    @Before
    fun reset() {
        TestState.reset(app)
        manager.cancelAll()
        clipboard.clearPrimaryClip()
        ShadowToast.reset()
    }

    @After
    fun tidy() = reset()

    @Test
    fun theCopiedWordsFollowTheStateOfTheAddress() {
        assertEquals(ChatUi.GUIDE_NOTE + "\nURL: $main\nToken: abc", Connection.text(main, "abc", pending = false))
        assertEquals(Connection.CHANGED_NOTE + "\n" + ChatUi.GUIDE_NOTE + "\nURL: $main\nToken: abc", Connection.text(main, "abc", pending = false, changed = true))
        // An address that does not answer yet comes with the advice to keep trying.
        assertEquals(ChatUi.GUIDE_NOTE + "\n" + ChatUi.NOT_LIVE_NOTE + "\nURL: $main\nToken: abc", Connection.text(main, "abc", pending = true))
        // While the second route is the one that works, its address is given, with the way back to the main one.
        assertEquals(ChatUi.GUIDE_NOTE + "\nURL: $second\nToken: abc\n" + ChatUi.STAND_IN_NOTE, Connection.text(main, "abc", pending = true, second = second))
        assertEquals(ChatUi.GUIDE_NOTE + "\nURL: $second\nToken: abc\n" + ChatUi.STAND_IN_NOTE, Connection.text(null, "abc", pending = false, second = second))
        // A live main address is always the one that is copied.
        assertEquals(ChatUi.GUIDE_NOTE + "\nURL: $main\nToken: abc", Connection.text(main, "abc", pending = false, second = second))
        assertNull(Connection.text(null, "abc", pending = false))
        assertNull(Connection.text(main, null, pending = false))
    }

    @Test
    fun theButtonOnTheNotificationCopiesWithoutShowingAnything() {
        prefs.edit().putString("token", "test-token").commit()
        ChatService.url = main
        ChatService.notifyAddressLive(app, 400_000)

        val notification = shadowOf(manager).getNotification(ChatService.ADDRESS_NOTIFICATION)
        val copy = notification.actions.single()
        assertEquals("Copy connection", copy.title.toString())
        // Neither the notification nor the intent behind the button carries the address or the token.
        val words = listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT).map { notification.extras.getCharSequence(it).toString() }
        assertTrue(words.none { "trycloudflare" in it || "test-token" in it })
        val sent = shadowOf(copy.actionIntent).savedIntent
        assertEquals(CopyReceiver::class.java.name, sent.component!!.className)
        assertEquals(setOf(Connection.EXTRA_CHANGED, Connection.EXTRA_FROM_NOTIFICATION), sent.extras!!.keySet())
        // A locked phone asks to be unlocked before the button does anything.
        assertTrue(copy.isAuthenticationRequired)

        CopyReceiver().onReceive(app, sent)

        val clip = clipboard.primaryClip!!
        assertEquals(Connection.CHANGED_NOTE + "\n" + ChatUi.GUIDE_NOTE + "\nURL: $main\nToken: test-token", clip.getItemAt(0).text.toString())
        assertTrue(clip.description.extras.getBoolean("android.content.extra.IS_SENSITIVE"))
        assertEquals(Connection.COPIED, ShadowToast.getTextOfLatestToast())
        assertNull(shadowOf(manager).getNotification(ChatService.ADDRESS_NOTIFICATION))
    }

    @Test
    fun theWidgetButtonSaysSoWhenThereIsNothingToCopy() {
        prefs.edit().putString("token", "test-token").commit()

        CopyReceiver().onReceive(app, Intent(Connection.ACTION_COPY))

        assertFalse(clipboard.hasPrimaryClip())
        assertEquals(Connection.NOTHING, ShadowToast.getTextOfLatestToast())
        // Another action is not answered at all.
        ShadowToast.reset()
        ChatService.url = main
        CopyReceiver().onReceive(app, Intent("com.cid0980.workspacechat.SOMETHING_ELSE"))
        assertFalse(clipboard.hasPrimaryClip())
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun theWidgetCopySaysTheAddressChangedOnlyWhenTheAgentHasAnOlderOne() {
        prefs.edit().putString("token", "test-token").commit()
        ChatService.url = main

        // No agent was ever connected: there is no old address to replace.
        CopyReceiver().onReceive(app, Intent(Connection.ACTION_COPY))
        assertEquals(ChatUi.GUIDE_NOTE + "\nURL: $main\nToken: test-token", clipboard.primaryClip!!.getItemAt(0).text.toString())

        // The agent last used another address.
        prefs.edit().putString("agent_url", "https://old-name.trycloudflare.com").commit()
        CopyReceiver().onReceive(app, Intent(Connection.ACTION_COPY))
        assertEquals(Connection.CHANGED_NOTE + "\n" + ChatUi.GUIDE_NOTE + "\nURL: $main\nToken: test-token", clipboard.primaryClip!!.getItemAt(0).text.toString())

        // The agent already uses this one.
        prefs.edit().putString("agent_url", main).commit()
        CopyReceiver().onReceive(app, Intent(Connection.ACTION_COPY))
        assertEquals(ChatUi.GUIDE_NOTE + "\nURL: $main\nToken: test-token", clipboard.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test
    fun aStandInAddressIsAnnouncedAndCopiedWithItsNote() {
        prefs.edit().putString("token", "test-token").commit()
        ChatService.url = main
        ChatService.addressPending = true
        ChatService.secondUrl = second

        ChatService.notifyAddressLive(app, 0L, standIn = true)

        val notification = shadowOf(manager).getNotification(ChatService.ADDRESS_NOTIFICATION)
        assertEquals("A stand-in address is live", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(ChatUi.STAND_IN_NOTICE, notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        CopyReceiver().onReceive(app, shadowOf(notification.actions.single().actionIntent).savedIntent)
        assertEquals(
            Connection.CHANGED_NOTE + "\n" + ChatUi.GUIDE_NOTE + "\nURL: $second\nToken: test-token\n" + ChatUi.STAND_IN_NOTE,
            clipboard.primaryClip!!.getItemAt(0).text.toString(),
        )
    }

    @Test
    fun eachChatCopiesItsOwnToken() {
        prefs.edit().putString("token", "first-token").putString("token2", "second-token").commit()
        ChatService.url = main

        assertEquals(Connection.COPIED, Connection.copiedWords(app))
        ChatService.showChat(app, 1)
        assertTrue(Connection.copy(app))

        assertEquals(ChatUi.GUIDE_NOTE + "\nURL: $main\nToken: second-token", clipboard.primaryClip!!.getItemAt(0).text.toString())
        // Once both chats are in use, the answer names the chat, so the token goes to the right Arena chat.
        assertEquals("Chat 2 connection copied. Paste it in that Arena chat, then clear the clipboard.", Connection.copiedWords(app))
        ChatService.showChat(app, 0)
        assertTrue(Connection.copy(app))
        assertEquals(ChatUi.GUIDE_NOTE + "\nURL: $main\nToken: first-token", clipboard.primaryClip!!.getItemAt(0).text.toString())
        assertEquals("Chat 1 connection copied. Paste it in that Arena chat, then clear the clipboard.", Connection.copiedWords(app))
    }
}
