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
class AddressNotificationTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("settings", 0)
    private val manager get() = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private fun shown(): Notification? = shadowOf(manager).getNotification(ChatService.ADDRESS_NOTIFICATION)

    @Before
    fun reset() {
        prefs.edit().clear().commit()
        ChatService.chatVisible = false
        ChatService.chatOpened(app)
    }

    @After
    fun tidy() = reset()

    @Test
    fun aUserWhoLeftTheChatIsToldWhenTheNewAddressAnswers() {
        ChatService.notifyAddressLive(app, 400_000)

        val notification = shown()!!
        assertEquals("Your new address is live", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(
            "It answered after 6 min. Your agent can use it now; copy the connection if it does not have it yet.",
            notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        // It carries neither the address nor the token.
        assertEquals("address", notification.channelId)

        // Opening the chat shows the same thing in the header, so the notification goes away.
        ChatService.chatOpened(app)
        assertNull(shown())
    }

    @Test
    fun nothingIsSentWhileTheChatIsOnScreenOrWhenItIsSwitchedOff() {
        ChatService.chatVisible = true
        ChatService.notifyAddressLive(app, 12_000)
        assertNull(shown())

        ChatService.chatVisible = false
        prefs.edit().putBoolean(ChatService.KEY_NOTIFY_LIVE, false).commit()
        ChatService.notifyAddressLive(app, 12_000)
        assertNull(shown())
    }
}
