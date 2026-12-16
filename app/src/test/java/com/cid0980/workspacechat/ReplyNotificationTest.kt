package com.cid0980.workspacechat

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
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
}
