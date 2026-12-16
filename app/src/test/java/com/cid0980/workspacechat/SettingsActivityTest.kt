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
import org.junit.Assert.assertNull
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
        assertTrue(shown.indexOf("One folder you select in Android's picker. The agent reaches nothing else through it.") > shown.indexOf("Revoke folder access"))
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

        // Replies are plain text on the page until bubbles are asked for.
        val bubbles = rowOf(root, "Replies in bubbles")
        assertEquals("Off", bubbles.stateDescription)
        assertNotNull(text(root, "Replies are plain text on the page"))
        bubbles.performClick()
        assertTrue(prefs.getBoolean(ChatUi.KEY_REPLY_BUBBLES, false))
        assertNotNull(text(root, "Replies sit in bubbles beside the portrait"))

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

    /** The content of the pop-up that is open now. */
    private fun popup(): View = org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView

    @Test
    fun popupsWearTheAppsColours() {
        prefs.edit().putBoolean("dark", true).commit()
        val root = open()
        rowOf(root, "Start or stop the bridge").performClick()

        val shown = popup()
        val title = text(shown, "Bridge")!!
        assertEquals(Palette(true).ink, title.currentTextColor)
        // The card is the dark surface of the app, not Android's white dialog.
        val card = title.parent as View
        assertEquals(Palette(true).surface, (card.background as android.graphics.drawable.GradientDrawable).color!!.defaultColor)
        assertNotNull(text(shown, "Start bridge"))
        assertNotNull(text(shown, "Stop bridge"))
        assertEquals(Palette(true).accent, text(shown, "Close")!!.currentTextColor)

        text(shown, "Close")!!.performClick()
        assertFalse(org.robolectric.shadows.ShadowDialog.getLatestDialog().isShowing)
    }

    @Test
    fun allFilesAccessStartsOffAndAsksFirst() {
        val root = open()
        val row = rowOf(root, "Open any folder by name")
        assertEquals("Off", row.stateDescription)
        // Adding files cannot be switched on while reading is off.
        assertFalse(rowOf(root, "Let the agent add files").isEnabled)

        row.performClick()
        val asked = popup()
        assertNotNull(text(asked, "Allow all files access?"))
        assertFalse(prefs.getBoolean(PhoneStorage.KEY_READ, false))

        text(asked, "Allow")!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(prefs.getBoolean(PhoneStorage.KEY_READ, false))
        // Android has not granted it yet, so the row says so and a second row leads to Android's screen.
        assertNotNull(text(root, "Waiting for Android's permission"))
        assertNotNull(text(root, "Grant it in Android"))
        assertTrue(rowOf(root, "Let the agent add files").isEnabled)
        assertFalse(prefs.getBoolean(PhoneStorage.KEY_WRITE, false))

        // Switching it off again needs no question.
        rowOf(root, "Open any folder by name").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(prefs.getBoolean(PhoneStorage.KEY_READ, false))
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

    @Test
    fun connectionSaysWhatTheAddressCheckFoundAndHowThePhoneStaysAwake() {
        ChatService.addressCheck = "Answered in 23 ms"
        try {
            val root = open()
            val shown = texts(root)

            assertTrue(shown.toString(), shown.indexOf("Address check") == shown.indexOf("Bridge status") + 2 + 1)
            assertNotNull(text(root, "Answered in 23 ms"))
            assertFalse(rowOf(root, "Address check").isClickable)

            // A new address is on screen before it answers, and the badge says that it is not live yet.
            assertNotNull(text(root, "Connected"))
            ChatService.addressPending = true
            ChatService.addressCheck = "Not live yet: Cloudflare has not published it (2 min)"
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
            assertNotNull(text(root, "Not live yet"))
            assertNull(text(root, "Connected"))
            assertNotNull(text(root, "Not live yet: Cloudflare has not published it (2 min)"))
            ChatService.addressPending = false

            // On unless you switch it off; the choice is saved for the bridge to read.
            val awake = rowOf(root, "Keep the phone awake")
            assertEquals("On", awake.stateDescription)
            assertNotNull(text(root, "The bridge stays reachable with the screen off"))
            ChatService.state = "Stopped"
            awake.performClick()
            assertFalse(prefs.getBoolean(ChatService.KEY_STAY_AWAKE, true))
            assertNotNull(text(root, "The tunnel can drop while the phone sleeps"))

            // Android decides about the battery on its own dialog; the row opens it.
            assertNotNull(text(root, "Restricted: Android may pause the bridge while the phone rests"))
            rowOf(root, "Battery use").performClick()
            val asked = shadowOf(app).nextStartedActivity
            assertEquals(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, asked.action)
            assertEquals("package:${app.packageName}", asked.dataString)
        } finally {
            ChatService.addressCheck = "Not checked yet"
            ChatService.addressPending = false
            ChatService.state = "Tunnel connected"
        }
    }
}
