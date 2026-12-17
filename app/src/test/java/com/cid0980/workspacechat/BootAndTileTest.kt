package com.cid0980.workspacechat

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.service.quicksettings.Tile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class BootAndTileTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("settings", 0)
    private val manager get() = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private fun drain() { while (shadowOf(app).nextStartedService != null) Unit; while (shadowOf(app).nextStartedActivity != null) Unit }

    @Before
    fun reset() {
        TestState.reset(app)
        manager.cancelAll()
        drain()
    }

    @After
    fun tidy() = reset()

    @Test
    fun onlyABridgeThatWasOnComesBackAndOnlyAfterARestartOrAnUpdate() {
        assertTrue(BootReceiver.shouldStart(Intent.ACTION_BOOT_COMPLETED, enabled = true, wasOn = true))
        assertTrue(BootReceiver.shouldStart(Intent.ACTION_MY_PACKAGE_REPLACED, enabled = true, wasOn = true))
        // A bridge the user stopped stays stopped.
        assertFalse(BootReceiver.shouldStart(Intent.ACTION_BOOT_COMPLETED, enabled = true, wasOn = false))
        assertFalse(BootReceiver.shouldStart(Intent.ACTION_BOOT_COMPLETED, enabled = false, wasOn = true))
        assertFalse(BootReceiver.shouldStart(Intent.ACTION_USER_PRESENT, enabled = true, wasOn = true))
        assertFalse(BootReceiver.shouldStart(null, enabled = true, wasOn = true))
    }

    @Test
    fun theReceiverStartsTheBridgeAndNothingElse() {
        // Nothing was running before the restart.
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(shadowOf(app).nextStartedService)

        prefs.edit().putBoolean(BootReceiver.KEY_WANTED, true).commit()
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(ChatService::class.java.name, shadowOf(app).nextStartedService.component!!.className)
        assertNull(shadowOf(app).nextStartedService)
        assertNull(shadowOf(app).nextStartedActivity)

        // The switch under Keep running turns it off.
        prefs.edit().putBoolean(BootReceiver.KEY, false).commit()
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun aStartThatAndroidRefusedIsSaidInANotification() {
        BootReceiver.notifyNotStarted(app)

        val notification = shadowOf(manager).getNotification(BootReceiver.NOT_STARTED_NOTIFICATION)
        assertEquals("The bridge is off", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(
            "Android did not let it start by itself. Tap to open the app and start it.",
            notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        assertEquals(MainActivity::class.java.name, shadowOf(notification.contentIntent).savedIntent.component!!.className)
    }

    @Test
    fun theTileSaysWhetherTheBridgeIsOnAndWhetherTheAddressAnswers() {
        val main = "https://calm-rose.trycloudflare.com"
        assertEquals(BridgeTile.Look(false, "Off"), BridgeTile.look("Stopped", null, false, null))
        assertEquals(BridgeTile.Look(true, "Connecting"), BridgeTile.look("Connecting: waiting for Cloudflare", null, false, null))
        assertEquals(BridgeTile.Look(true, "Not live yet"), BridgeTile.look("Tunnel connected", main, true, null))
        assertEquals(BridgeTile.Look(true, "Stand-in live"), BridgeTile.look("Tunnel connected", main, true, "https://a.lhr.life"))
        assertEquals(BridgeTile.Look(true, "Live"), BridgeTile.look("Tunnel connected", main, false, null))
    }

    @Test
    fun aTapOnTheTileStartsTheBridgeAndNeverStopsIt() {
        val tile = Robolectric.buildService(BridgeTile::class.java).create().get()

        ChatService.state = "Stopped"
        tile.onClick()
        assertEquals(ChatService::class.java.name, shadowOf(app).nextStartedService.component!!.className)

        // While it runs a tap opens the app. Stopping stays in the app, where it asks first.
        ChatService.state = "Tunnel connected"
        ChatService.url = "https://calm-rose.trycloudflare.com"
        tile.onClick()
        assertNull(shadowOf(app).nextStartedService)
        assertNull(shadowOf(app).nextStoppedService)

        tile.onStartListening()
        assertEquals(Tile.STATE_ACTIVE, tile.qsTile.state)
        assertEquals("Live", tile.qsTile.subtitle.toString())
        ChatService.addressPending = true
        BridgeTile.refresh()
        assertEquals("Not live yet", tile.qsTile.subtitle.toString())
        // A panel that closed is not drawn on any more.
        tile.onStopListening()
        ChatService.addressPending = false
        BridgeTile.refresh()
        assertEquals("Not live yet", tile.qsTile.subtitle.toString())
    }

    @Test
    fun theNewPartsAreDeclaredTheWayAndroidNeedsThem() {
        val packages = app.packageManager
        val info = packages.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS or PackageManager.GET_RECEIVERS or PackageManager.GET_SERVICES)
        assertTrue("android.permission.RECEIVE_BOOT_COMPLETED" in info.requestedPermissions!!)
        // Only this app's own widget and notification reach the copy button, and only Android the start after a restart.
        val receivers = info.receivers!!.associateBy { it.name }
        assertFalse(receivers.getValue(CopyReceiver::class.java.name).exported)
        assertFalse(receivers.getValue(BootReceiver::class.java.name).exported)
        // The tile can only be bound by the system's own panel.
        val tile = info.services!!.single { it.name == BridgeTile::class.java.name }
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", tile.permission)
        assertEquals("Blossom Bridge", packages.getServiceInfo(ComponentName(app, BridgeTile::class.java), 0).loadLabel(packages).toString())
        // The app still asks for nothing that reads the screen, messages or the camera.
        val asked = info.requestedPermissions!!.toList()
        for (never in listOf("CAMERA", "READ_SMS", "RECEIVE_SMS", "SEND_SMS", "BIND_ACCESSIBILITY_SERVICE", "RECORD_AUDIO", "READ_CONTACTS")) {
            assertTrue(never, asked.none { it.endsWith(".$never") })
        }
    }
}
