package com.cid0980.workspacechat

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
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

    /** The category on the first page with this title. */
    private fun tileOf(root: View, title: String) = text(root, title)!!.parent as ViewGroup

    private fun start(page: String? = null): ActivityController<SettingsActivity> {
        val intent = Intent(app, SettingsActivity::class.java)
        if (page != null) intent.putExtra(SettingsActivity.EXTRA_PAGE, page)
        val controller = Robolectric.buildActivity(SettingsActivity::class.java, intent).setup()
        shadowOf(Looper.getMainLooper()).idle()
        return controller
    }

    private fun open(page: String? = null): ViewGroup = start(page).get().findViewById(android.R.id.content)

    /** The page the last tap led to. */
    private fun openedPage(): String? {
        val next = shadowOf(app).nextStartedActivity ?: return null
        assertEquals(SettingsActivity::class.java.name, next.component!!.className)
        return next.getStringExtra(SettingsActivity.EXTRA_PAGE)
    }

    /** The question that is open under a row: its text, then its two buttons. */
    private fun questionUnder(row: ViewGroup): ViewGroup {
        val group = row.parent as ViewGroup
        return group.getChildAt(group.indexOfChild(row) + 1) as ViewGroup
    }

    @Before
    fun connectedBridge() {
        prefs.edit().clear().putString("token", "test-token").commit()
        ChatService.url = "https://calm-rose-petal-example.trycloudflare.com"
        ChatService.state = "Tunnel connected"
        ChatService.addressCheck = "Not checked yet"
        ChatService.addressPending = false
        ShadowDialog.reset()
        ShadowToast.reset()
        val store = AttachmentStore(app)
        store.listSaved().forEach { store.delete(it.id) }
    }

    @After
    fun noPopUpWasShown() {
        // Settings asks and answers on the page. No test may leave a dialog or a toast behind.
        assertNull(ShadowDialog.getLatestDialog())
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun theFirstPageIsAGridOfCategories() {
        val root = open()
        val shown = texts(root)

        val titles = listOf("Appearance", "Notifications", "Connection", "Keep running", "Files", "Attachments", "Updates", "About")
        assertEquals(titles, shown.filter { it in titles })
        // Two categories side by side.
        assertSame(tileOf(root, "Appearance").parent, tileOf(root, "Notifications").parent)
        assertNotEquals(tileOf(root, "Appearance").parent, tileOf(root, "Connection").parent)
        // A category says what is chosen in it.
        assertEquals(listOf("Appearance", "Light · plain replies"), texts(tileOf(root, "Appearance")))
        assertEquals(listOf("Notifications", "Previews shown"), texts(tileOf(root, "Notifications")))
        assertEquals(listOf("Keep running", "Stays awake · battery restricted"), texts(tileOf(root, "Keep running")))
        assertEquals(listOf("Files", "Nothing shared"), texts(tileOf(root, "Files")))
        assertEquals(listOf("Attachments", "None saved"), texts(tileOf(root, "Attachments")))
        // The rows themselves live on the pages, not here.
        assertNull(text(root, "Dark mode"))
        assertNull(text(root, "Rotate access token"))
        assertNull(text(root, "Open any folder by name"))

        for ((title, page) in listOf(
            "Appearance" to SettingsActivity.APPEARANCE, "Notifications" to SettingsActivity.NOTIFICATIONS,
            "Connection" to SettingsActivity.CONNECTION, "Keep running" to SettingsActivity.RUNNING,
            "Files" to SettingsActivity.FILES, "Attachments" to SettingsActivity.ATTACHMENTS,
            "Updates" to SettingsActivity.UPDATES, "About" to SettingsActivity.ABOUT,
        )) {
            tileOf(root, title).performClick()
            assertEquals(title, page, openedPage())
        }
    }

    @Test
    fun theFirstPageKeepsTheBridgeStatusAndTheCopyButton() {
        val root = open()

        assertNotNull(text(root, "Connected"))
        assertNotNull(text(root, "https://calm-rose-petal-example.trycloudflare.com"))
        // A tap on the status leads to everything about the connection.
        rowOf(root, "Bridge status").performClick()
        assertEquals(SettingsActivity.CONNECTION, openedPage())

        rowOf(root, "Copy connection details").performClick()
        val clip = (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!
        assertEquals("URL: https://calm-rose-petal-example.trycloudflare.com\nToken: test-token", clip.getItemAt(0).text.toString())
    }

    @Test
    fun theGridSaysWhatWasChosenInACategory() {
        val controller = start()
        val root = controller.get().findViewById<ViewGroup>(android.R.id.content)
        assertNotNull(text(root, "Light · plain replies"))

        // The user goes into Appearance and Notifications, changes things, and comes back.
        controller.pause()
        prefs.edit().putBoolean("dark", true).putBoolean(ChatUi.KEY_REPLY_BUBBLES, true).putBoolean("notify_preview", false)
            .putBoolean(ChatService.KEY_STAY_AWAKE, false).putBoolean(PhoneStorage.KEY_READ, true).commit()
        AttachmentStore(app).saveBytes("notes.txt", "text/plain", ByteArray(2_000))
        controller.resume()
        shadowOf(Looper.getMainLooper()).idle()

        assertNotNull(text(root, "Dark · replies in bubbles"))
        assertNotNull(text(root, "Previews hidden"))
        assertNotNull(text(root, "May sleep · battery restricted"))
        assertNotNull(text(root, "Waiting for Android's permission"))
        assertNotNull(text(root, "1 file · 2 kB"))
        // The page is drawn in the palette that was chosen.
        assertEquals(Palette(true).ink, text(root, "Appearance")!!.currentTextColor)
    }

    @Test
    fun aPageHasItsNameAtTheTopAndGoesBack() {
        val controller = start(SettingsActivity.CONNECTION)
        val root = controller.get().findViewById<ViewGroup>(android.R.id.content)

        val title = text(root, "‹  Connection")!!
        assertEquals("Back", title.contentDescription)
        title.performClick()
        assertTrue(controller.get().isFinishing)

        assertEquals("Back to the chat", text(open(), "‹  Settings")!!.contentDescription)
    }

    @Test
    fun groupsHaveTheirRowsTogetherAndTheirCaptionBelow() {
        val shown = texts(open(SettingsActivity.CONNECTION))

        val order = listOf(
            "Now", "Bridge status", "Address check", "For your agent", "Copy connection details", "Copy prompt for a new Arena chat",
            "Your phone hosts this bridge. Share these details only with an agent you trust.",
            "Bridge", "Stop the bridge", "Rotate access token", "A restarted bridge gets a new address. A rotated token keeps the address.",
        )
        assertEquals(shown.toString(), order, shown.filter { it in order })

        val files = texts(open(SettingsActivity.FILES))
        assertTrue(files.indexOf("One folder you select in Android's picker. The agent reaches nothing else through it.") > files.indexOf("Revoke folder access"))
    }

    @Test
    fun switchesFlipInPlace() {
        val root = open(SettingsActivity.NOTIFICATIONS)
        val row = rowOf(root, "Message previews")
        assertEquals("On", row.stateDescription)
        assertNotNull(text(root, "Notifications show what the reply says"))

        row.performClick()

        assertFalse(prefs.getBoolean("notify_preview", true))
        assertEquals("Off", row.stateDescription)
        assertNotNull(text(root, "Notifications only say a reply arrived"))

        // Being told that a new address answers is on until it is switched off.
        val live = rowOf(root, "New address is live")
        assertEquals("On", live.stateDescription)
        live.performClick()
        assertFalse(prefs.getBoolean(ChatService.KEY_NOTIFY_LIVE, true))
        assertNotNull(text(root, "No notification; the chat and Settings still say so"))

        // Replies are plain text on the page until bubbles are asked for.
        val look = open(SettingsActivity.APPEARANCE)
        val bubbles = rowOf(look, "Replies in bubbles")
        assertEquals("Off", bubbles.stateDescription)
        assertNotNull(text(look, "Replies are plain text on the page"))
        bubbles.performClick()
        assertTrue(prefs.getBoolean(ChatUi.KEY_REPLY_BUBBLES, false))
        assertNotNull(text(look, "Replies sit in bubbles beside the portrait"))

        // Dark mode redraws the page in the other palette and stays a switch.
        rowOf(look, "Dark mode").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(prefs.getBoolean("dark", false))
        assertEquals("On", rowOf(look, "Dark mode").stateDescription)
        assertEquals(Palette(true).ink, text(look, "Dark mode")!!.currentTextColor)
    }

    @Test
    fun bridgeStatusIsReadOnlyAndFollowsTheBridge() {
        val root = open(SettingsActivity.CONNECTION)
        val row = rowOf(root, "Bridge status")

        assertFalse(row.isClickable)
        assertNotNull(text(root, "Connected"))
        val address = text(root, "https://calm-rose-petal-example.trycloudflare.com")!!
        assertEquals(1, address.maxLines)
        assertEquals(TextUtils.TruncateAt.MIDDLE, address.ellipsize)

        // The tunnel drops while the page is open: the row says so without being reopened.
        ChatService.url = null
        ChatService.state = "Connecting: waiting for Cloudflare"
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertNotNull(text(root, "Connecting"))
        assertNotNull(text(root, "Connecting: waiting for Cloudflare"))
    }

    @Test
    fun copyingSaysCopiedForAMoment() {
        val root = open(SettingsActivity.CONNECTION)
        val row = rowOf(root, "Copy connection details")

        row.performClick()

        val clip = (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!
        assertEquals("URL: https://calm-rose-petal-example.trycloudflare.com\nToken: test-token", clip.getItemAt(0).text.toString())
        // Android is told not to show the token in its clipboard preview.
        assertTrue(clip.description.extras.getBoolean("android.content.extra.IS_SENSITIVE"))
        assertTrue(texts(row).toString(), texts(row).any { it.startsWith("Copied") })

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertEquals(listOf("Copy connection details", "The HTTPS address and the token together"), texts(row))

        // With nothing to copy the row says why, and then says what it does again.
        ChatService.url = null
        val prompt = rowOf(root, "Copy prompt for a new Arena chat")
        prompt.performClick()
        assertEquals(listOf("Copy prompt for a new Arena chat", "Wait for a connected tunnel, then copy the prompt"), texts(prompt))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertEquals(listOf("Copy prompt for a new Arena chat", "Project handoff, current address and token"), texts(prompt))
    }

    @Test
    fun aQuestionIsAskedUnderItsRowAndWearsTheAppsColours() {
        prefs.edit().putBoolean("dark", true).commit()
        val root = open(SettingsActivity.CONNECTION)
        val row = rowOf(root, "Rotate access token")

        row.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        // The question sits in the same container, directly under the row that asked it.
        val asked = questionUnder(row)
        val body = asked.getChildAt(0) as TextView
        assertEquals("The old token stops working at once. The address stays the same; give the new token to your agent privately.", body.text.toString())
        assertEquals(Palette(true).ink, body.currentTextColor)
        assertEquals(listOf("Cancel", "Rotate"), texts(asked).drop(1))

        // Cancel closes it and changes nothing.
        text(asked, "Cancel")!!.performClick()
        assertNull(text(root, "Cancel"))
        assertEquals("test-token", prefs.getString("token", null))

        // A second tap on the row takes an open question back.
        row.performClick()
        assertNotNull(text(root, "Rotate"))
        row.performClick()
        assertNull(text(root, "Rotate"))

        // Only one question is open at a time.
        row.performClick()
        rowOf(root, "Stop the bridge").performClick()
        assertNull(text(root, "Rotate"))
        assertNotNull(text(root, "Keep running"))

        // The answer is said in the row.
        row.performClick()
        text(root, "Rotate")!!.performClick()
        assertNotEquals("test-token", prefs.getString("token", null))
        assertEquals("rotate_token", shadowOf(app).nextStartedService.action)
        assertEquals(listOf("Rotate access token", "Token rotated. Copy the new connection for your agent."), texts(row))
        assertNull(text(root, "Cancel"))
    }

    @Test
    fun stoppingTheBridgeAsksFirstAndTheRowFollowsTheBridge() {
        val root = open(SettingsActivity.CONNECTION)

        rowOf(root, "Stop the bridge").performClick()
        text(root, "Keep running")!!.performClick()
        assertNull(shadowOf(app).nextStoppedService)

        rowOf(root, "Stop the bridge").performClick()
        text(root, "Stop")!!.performClick()
        assertEquals(ChatService::class.java.name, shadowOf(app).nextStoppedService.component!!.className)

        // The bridge has stopped: the same place now offers to start it, and starting needs no question.
        ChatService.url = null
        ChatService.state = "Stopped"
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertNull(text(root, "Stop the bridge"))
        assertNotNull(text(root, "The bridge is stopped"))
        rowOf(root, "Start the bridge").performClick()
        assertEquals(ChatService::class.java.name, shadowOf(app).nextStartedService.component!!.className)
        assertEquals(listOf("Start the bridge", "Starting…"), texts(rowOf(root, "Start the bridge")))
    }

    @Test
    fun allFilesAccessStartsOffAndAsksFirst() {
        val root = open(SettingsActivity.FILES)
        val row = rowOf(root, "Open any folder by name")
        assertEquals("Off", row.stateDescription)
        // Adding files cannot be switched on while reading is off.
        assertFalse(rowOf(root, "Let the agent add files").isEnabled)

        row.performClick()
        val asked = questionUnder(row)
        assertTrue(texts(asked).first().startsWith("Your agent can then open any folder in this phone's storage by name."))
        assertFalse(prefs.getBoolean(PhoneStorage.KEY_READ, false))

        text(asked, "Allow")!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(prefs.getBoolean(PhoneStorage.KEY_READ, false))
        // Android has not granted it yet, so the row says so and a second row leads to Android's screen.
        assertNotNull(text(root, "Waiting for Android's permission"))
        assertNotNull(text(root, "Grant it in Android"))
        assertTrue(rowOf(root, "Let the agent add files").isEnabled)
        assertFalse(prefs.getBoolean(PhoneStorage.KEY_WRITE, false))
        assertEquals(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, shadowOf(app).nextStartedActivity.action)

        // Switching it off again needs no question.
        rowOf(root, "Open any folder by name").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(prefs.getBoolean(PhoneStorage.KEY_READ, false))
    }

    @Test
    fun revokeIsDimmedUntilAFolderIsShared() {
        val root = open(SettingsActivity.FILES)
        val row = rowOf(root, "Revoke folder access")

        assertFalse(row.isEnabled)
        assertFalse(row.isClickable)
        assertEquals(.4f, row.alpha, .001f)
        assertNotNull(text(root, "No folder selected"))
    }

    @Test
    fun connectionSaysWhatTheAddressCheckFound() {
        ChatService.addressCheck = "Answered in 23 ms"
        val root = open(SettingsActivity.CONNECTION)
        val shown = texts(root)

        assertTrue(shown.toString(), shown.indexOf("Address check") == shown.indexOf("Bridge status") + 2 + 1)
        assertNotNull(text(root, "Answered in 23 ms"))
        assertFalse(rowOf(root, "Address check").isClickable)

        // A new address is on screen before it answers, and the badge says that it is not live yet.
        assertNotNull(text(root, "Connected"))
        ChatService.addressPending = true
        ChatService.addressCheck = "Not live yet: Cloudflare has not published it (2 min)"
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertNotNull(text(root, "Not live yet"))
        assertNull(text(root, "Connected"))
        assertNotNull(text(root, "Not live yet: Cloudflare has not published it (2 min)"))
    }

    @Test
    fun keepRunningHoldsTheWakeLockTheBatteryQuestionAndTheDiagnostics() {
        val root = open(SettingsActivity.RUNNING)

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

        // The diagnostics are a page of their own.
        rowOf(root, "Cloudflare diagnostics").performClick()
        assertEquals(SettingsActivity.DIAGNOSTICS, openedPage())
    }

    @Test
    fun diagnosticsAreAPageWithTheReportAndACopyButton() {
        ChatService.addressCheck = "Answered in 23 ms"
        val root = open(SettingsActivity.DIAGNOSTICS)
        val report = TunnelDiagnosticReport.build(ChatService.state, ChatService.url, ChatService.tunnelDiagnostics, ChatService.addressCheck)

        val shown = text(root, report)!!
        assertTrue(shown.isTextSelectable)
        assertFalse(report, "test-token" in report)

        val row = rowOf(root, "Copy report")
        row.performClick()
        val clip = (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!
        assertEquals(report, clip.getItemAt(0).text.toString())
        assertEquals(listOf("Copy report", "Copied"), texts(row))
    }

    @Test
    fun savedAttachmentsAreListedAndDeletedOnlyAfterTheQuestion() {
        val store = AttachmentStore(app)
        assertNotNull(text(open(SettingsActivity.ATTACHMENTS), "No saved attachments"))

        store.saveBytes("holiday.jpg", "image/jpeg", ByteArray(300_000))
        store.saveBytes("notes.txt", "text/plain", ByteArray(2_000))
        val root = open(SettingsActivity.ATTACHMENTS)
        assertNotNull(text(root, "2 files · 302 kB of 100 MB"))
        val row = rowOf(root, "holiday.jpg")
        assertEquals(listOf("holiday.jpg", "300 kB"), texts(row))
        assertEquals(TextUtils.TruncateAt.MIDDLE, text(root, "holiday.jpg")!!.ellipsize)

        // Keep keeps it.
        row.performClick()
        assertEquals("holiday.jpg will no longer be downloadable. Its chat announcement will remain.", texts(questionUnder(row)).first())
        text(root, "Keep")!!.performClick()
        assertEquals(2, store.listSaved().size)

        // Delete removes that one file and the page shows what is left.
        row.performClick()
        text(root, "Delete")!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("notes.txt"), store.listSaved().map { it.name })
        assertNull(text(root, "holiday.jpg"))
        assertNotNull(text(root, "1 file · 2 kB of 100 MB"))
    }

    @Test
    fun updatesAndAboutSayWhatIsInstalledAndWhatTheAppCanReach() {
        val updates = open(SettingsActivity.UPDATES)
        assertFalse(rowOf(updates, "Installed version").isClickable)
        assertTrue(rowOf(updates, "Check for update").isClickable)
        assertNotNull(text(updates, "Android asks before anything is installed"))

        val about = open(SettingsActivity.ABOUT)
        assertNotNull(text(about, "cid0980"))
        assertNotNull(text(about, "Only what you confirm with Delete in the chat"))
        assertNotNull(text(about, "Chat bridge only: no Accessibility service, no overlay, no screen capture, no camera and no SMS."))
        rowOf(about, "Source").performClick()
        assertEquals("https://github.com/cid0980/workspace-live-chat", shadowOf(app).nextStartedActivity.dataString)
    }
}
