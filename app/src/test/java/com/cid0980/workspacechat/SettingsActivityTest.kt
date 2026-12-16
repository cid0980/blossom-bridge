package com.cid0980.workspacechat

import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class SettingsActivityTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("settings", 0)

    private fun texts(view: View, out: MutableList<String> = mutableListOf()): List<String> {
        if (view is TextView && view.visibility == View.VISIBLE) out += view.text.toString()
        if (view is ViewGroup) for (i in 0 until view.childCount) texts(view.getChildAt(i), out)
        return out
    }

    private fun find(view: View, match: (View) -> Boolean): View? {
        if (match(view)) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i), match)?.let { return it }
        return null
    }

    private fun text(root: View, value: String) = find(root) { it is TextView && it.text.toString() == value } as TextView?

    /** The row a title belongs to: title, its column of text, then the row itself. */
    private fun rowOf(root: View, title: String) = text(root, title)!!.parent.parent as ViewGroup

    private fun open(): ViewGroup {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        return activity.findViewById(android.R.id.content)
    }

    @Before
    fun connectedBridge() {
        prefs.edit().clear().putString("token", "test-token").commit()
        ChatService.url = "https://calm-rose-petal-example.trycloudflare.com"
        ChatService.state = "Tunnel connected"
    }

    @Test
    fun sectionsAreGroupedWithTheirCaptionBelow() {
        val shown = texts(open())

        // Title, then the rows of the section in one container, then the explanation.
        val title = shown.indexOf("Connection")
        val first = shown.indexOf("Bridge status")
        val last = shown.indexOf("Rotate access token")
        val caption = shown.indexOf("Your phone hosts this bridge. Share these details only with an agent you trust.")
        assertTrue(shown.toString(), title in 0 until first && first < last && last < caption)
        assertTrue(shown.indexOf("Only a folder you select in Android's picker. No whole-device storage permission.") > shown.indexOf("Revoke folder access"))
    }

    @Test
    fun switchesFlipInPlace() {
        val root = open()
        val row = rowOf(root, "Message previews")
        assertEquals("On", row.stateDescription)
        assertNotNull(text(root, "Notifications show what the reply says"))

        row.performClick()

        assertFalse(prefs.getBoolean("notify_preview", true))
        assertEquals("Off", row.stateDescription)
        assertNotNull(text(root, "Notifications only say a reply arrived"))

        // Dark mode redraws the screen in the other palette and stays a switch.
        rowOf(root, "Dark mode").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(prefs.getBoolean("dark", false))
        assertEquals("On", rowOf(root, "Dark mode").stateDescription)
    }

    @Test
    fun bridgeStatusIsReadOnlyAndFollowsTheBridge() {
        val root = open()
        val row = rowOf(root, "Bridge status")

        assertFalse(row.isClickable)
        assertNotNull(text(root, "Connected"))
        val address = text(root, "https://calm-rose-petal-example.trycloudflare.com")!!
        assertEquals(1, address.maxLines)
        assertEquals(TextUtils.TruncateAt.MIDDLE, address.ellipsize)

        // The tunnel drops while the screen is open: the row says so without being reopened.
        ChatService.url = null
        ChatService.state = "Connecting: waiting for Cloudflare"
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertNotNull(text(root, "Connecting"))
        assertNotNull(text(root, "Connecting: waiting for Cloudflare"))
    }

    @Test
    fun copyingSaysCopiedForAMoment() {
        val root = open()
        val row = rowOf(root, "Copy connection details")

        row.performClick()

        val clip = (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!
        assertEquals("URL: https://calm-rose-petal-example.trycloudflare.com\nToken: test-token", clip.getItemAt(0).text.toString())
        // Android is told not to show the token in its clipboard preview.
        assertTrue(clip.description.extras.getBoolean("android.content.extra.IS_SENSITIVE"))
        assertTrue(texts(row).toString(), texts(row).any { it.startsWith("Copied") })

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertEquals(listOf("Copy connection details", "The HTTPS address and the token together"), texts(row))
    }

    @Test
    fun revokeIsDimmedUntilAFolderIsShared() {
        val root = open()
        val row = rowOf(root, "Revoke folder access")

        assertFalse(row.isEnabled)
        assertFalse(row.isClickable)
        assertEquals(.4f, row.alpha, .001f)
        assertNotNull(text(root, "No folder selected"))
    }
}
