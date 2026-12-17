package com.cid0980.workspacechat

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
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

@RunWith(RobolectricTestRunner::class)
class UpdateNoticeTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("settings", 0)
    private val manager get() = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private fun shown(): Notification? = shadowOf(manager).getNotification(UpdateNotice.NOTIFICATION)
    private val installed get() = app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode
    private fun runs(build: Long) = """{"total_count":40,"workflow_runs":[{"id":1,"run_number":$build,"conclusion":"success"}]}"""
    private val day = UpdateNotice.INTERVAL_MS

    @Before
    fun reset() {
        prefs.edit().clear().commit()
        manager.cancelAll()
    }

    @After
    fun tidy() = reset()

    @Test
    fun itAsksOnceADayAndOnlyWhenSwitchedOn() {
        assertFalse(UpdateNotice.due(false, 5 * day, 0L))
        assertTrue(UpdateNotice.due(true, 5 * day, 0L))
        assertFalse(UpdateNotice.due(true, 5 * day, 5 * day - 60_000L))
        assertTrue(UpdateNotice.due(true, 6 * day, 5 * day))
        // A clock that was set back does not silence it for good.
        assertTrue(UpdateNotice.due(true, 2 * day, 5 * day))
        // It is off until the user turns it on.
        assertFalse(prefs.getBoolean(UpdateNotice.KEY, false))
    }

    @Test
    fun theNewestBuildIsReadFromTheListOfRuns() {
        assertEquals(47L, UpdateNotice.newestBuild(runs(47)))
        assertNull(UpdateNotice.newestBuild("""{"total_count":0,"workflow_runs":[]}"""))
        assertNull(UpdateNotice.newestBuild("<html>rate limited</html>"))
        assertNull(UpdateNotice.newestBuild(runs(0)))
    }

    @Test
    fun aVersionIsAnnouncedOnceAndOnlyWhenItIsNewer() {
        assertTrue(UpdateNotice.shouldTell(47, 46, 0))
        assertFalse(UpdateNotice.shouldTell(46, 46, 0))
        assertFalse(UpdateNotice.shouldTell(45, 46, 0))
        assertFalse(UpdateNotice.shouldTell(47, 46, 47))
        assertTrue(UpdateNotice.shouldTell(48, 46, 47))
        assertFalse(UpdateNotice.shouldTell(null, 46, 0))
    }

    @Test
    fun aNewVersionIsSaidQuietlyAndNothingIsDownloaded() {
        val newer = installed + 3

        assertTrue(UpdateNotice.check(app, 9 * day) { runs(newer) })

        val notification = shown()!!
        assertEquals("A new version is ready", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(
            "Version 1.0.$newer is on GitHub. Tap to open Updates; nothing is installed without your tap.",
            notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        // The channel makes no sound, and the tap leads to the Updates page, where installing asks first.
        assertEquals("updates", notification.channelId)
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel("updates").importance)
        val opens = shadowOf(notification.contentIntent).savedIntent
        assertEquals(SettingsActivity::class.java.name, opens.component!!.className)
        assertEquals(SettingsActivity.UPDATES, opens.getStringExtra(SettingsActivity.EXTRA_PAGE))
        assertEquals(0, notification.actions?.size ?: 0)

        // The same version is not announced a second time, and the next look is a day later.
        manager.cancelAll()
        assertFalse(UpdateNotice.check(app, 10 * day) { runs(newer) })
        assertNull(shown())
        assertFalse(UpdateNotice.due(true, 10 * day + 60_000L, prefs.getLong("update_checked_ms", 0L)))
        assertTrue(UpdateNotice.due(true, 11 * day, prefs.getLong("update_checked_ms", 0L)))
    }

    @Test
    fun noAnswerFromGitHubIsTriedAgainInAnHour() {
        assertFalse(UpdateNotice.check(app, 9 * day) { throw java.io.IOException("no network") })

        assertNull(shown())
        val last = prefs.getLong("update_checked_ms", 0L)
        assertFalse(UpdateNotice.due(true, 9 * day + UpdateNotice.RETRY_MS - 1, last))
        assertTrue(UpdateNotice.due(true, 9 * day + UpdateNotice.RETRY_MS, last))
        // The installed version itself is no news.
        assertFalse(UpdateNotice.check(app, 10 * day) { runs(installed) })
        assertNull(shown())
    }
}
