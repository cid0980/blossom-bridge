package com.cid0980.workspacechat

import android.app.NotificationManager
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

    /** Every row with this title, from the top of the page down. */
    private fun rowsOf(view: View, title: String, out: MutableList<ViewGroup> = mutableListOf()): List<ViewGroup> {
        if (view is TextView && view.text.toString() == title) out += view.parent.parent as ViewGroup
        if (view is ViewGroup) for (i in 0 until view.childCount) rowsOf(view.getChildAt(i), title, out)
        return out
    }

    private val notifications get() = shadowOf(app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
    private fun pass(seconds: Long = 2) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
    private fun clip() = (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text.toString()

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
        TestState.reset(app)
        (app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancelAll()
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
        TestState.reset(app)
    }

    @Test
    fun theFirstPageIsAGridOfCategories() {
        val root = open()
        val shown = texts(root)

        val titles = listOf("Appearance", "Notifications", "Connection", "Keep running", "Files", "Attachments", "Activity", "Updates", "About")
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
        assertEquals(listOf("Activity", "Nothing opened yet"), texts(tileOf(root, "Activity")))
        // The rows themselves live on the pages, not here.
        assertNull(text(root, "Dark mode"))
        assertNull(text(root, "Rotate access token"))
        assertNull(text(root, "Open any folder by name"))

        for ((title, page) in listOf(
            "Appearance" to SettingsActivity.APPEARANCE, "Notifications" to SettingsActivity.NOTIFICATIONS,
            "Connection" to SettingsActivity.CONNECTION, "Keep running" to SettingsActivity.RUNNING,
            "Files" to SettingsActivity.FILES, "Attachments" to SettingsActivity.ATTACHMENTS,
            "Activity" to SettingsActivity.ACTIVITY, "Updates" to SettingsActivity.UPDATES, "About" to SettingsActivity.ABOUT,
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
        assertEquals(ChatUi.GUIDE_NOTE + "\nURL: https://calm-rose-petal-example.trycloudflare.com\nToken: test-token", clip.getItemAt(0).text.toString())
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
            "Now", "Bridge status", "Address check", "For the agent in Chat 1", "Copy Chat 1 prompt", "Copy Chat 1 connection",
            "For the agent in Chat 2", "Copy Chat 2 prompt", "Copy Chat 2 connection",
            "For the agent in Chat 3", "Copy Chat 3 prompt", "Copy Chat 3 connection",
            "Each chat has its own token, so an Arena chat only sees the conversation you gave it, and Together, which all of them share. " +
                "Give each Arena chat its own prompt, and share these details only with an agent you trust.",
            "Bridge", "Stop the bridge", "Rotate access token", "A restarted bridge gets a new address. A rotated token keeps the address.",
        )
        assertEquals(shown.toString(), order, shown.filter { it in order })

        val files = texts(open(SettingsActivity.FILES))
        assertTrue(files.indexOf("One folder you select in Android's picker. The agent reaches nothing else through it.") > files.indexOf("Revoke folder access"))
    }

    @Test
    fun quietTapAfterExpiryStartsANewHour() {
        val key = ChatUi.chatKey(ChatUi.KEY_QUIET_UNTIL, 0)
        prefs.edit().putLong(key, System.currentTimeMillis() + 60_000L).commit()
        val root = open(SettingsActivity.NOTIFICATIONS)
        val row = rowOf(root, "Chat 1 quiet for one hour")
        // The page was drawn while quiet, but the period expires before the tap.
        prefs.edit().putLong(key, System.currentTimeMillis() - 1L).commit()
        row.performClick()
        assertTrue(prefs.getLong(key, 0L) > System.currentTimeMillis() + 59 * 60_000L)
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
        val row = rowOf(root, "Copy Chat 1 connection")

        row.performClick()

        val clip = (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!
        assertEquals(ChatUi.GUIDE_NOTE + "\nURL: https://calm-rose-petal-example.trycloudflare.com\nToken: test-token", clip.getItemAt(0).text.toString())
        // Android is told not to show the token in its clipboard preview.
        assertTrue(clip.description.extras.getBoolean("android.content.extra.IS_SENSITIVE"))
        assertTrue(texts(row).toString(), texts(row).any { it.startsWith("Copied") })

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertEquals(listOf("Copy Chat 1 connection", "The address and the token of Chat 1"), texts(row))

        // With nothing to copy the row says why, and then says what it does again.
        ChatService.url = null
        val prompt = rowOf(root, "Copy Chat 1 prompt")
        prompt.performClick()
        assertEquals(listOf("Copy Chat 1 prompt", "Wait for a connected tunnel, then copy the prompt"), texts(prompt))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertEquals(listOf("Copy Chat 1 prompt", "For a new Arena chat: handoff, address and token"), texts(prompt))
    }

    @Test
    fun thePromptForANewChatAsksTheAgentToStayAndCarriesTheConnection() {
        val root = open(SettingsActivity.CONNECTION)

        rowOf(root, "Copy Chat 1 prompt").performClick()

        val copied = clip()
        assertEquals(ChatUi.newChatPrompt("https://calm-rose-petal-example.trycloudflare.com", "test-token", chat = 0), copied)
        assertTrue(copied, copied.contains("This is my current phone chat connection for Chat 1 of the app. Use it to check /health"))
        assertTrue(copied, copied.contains("keep waiting on /chat/listen until 50 minutes have passed since my last message"))
        assertTrue(copied, copied.endsWith("URL: https://calm-rose-petal-example.trycloudflare.com\nToken: test-token"))
    }

    @Test
    fun openArenaCopiesTheChosenChatPromptWithoutPuttingSecretsInTheIntent() {
        prefs.edit().putString("token2", "second-token").putString("token3", "third-token").commit()
        val root = open(SettingsActivity.CONNECTION)
        for ((chat, token) in listOf("test-token", "second-token", "third-token").withIndex()) {
            rowOf(root, "Open Arena for Chat ${chat + 1}").performClick()
            assertEquals(ChatUi.newChatPrompt("https://calm-rose-petal-example.trycloudflare.com", token, chat = chat), clip())
            val primary = (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!
            assertTrue(primary.description.extras.getBoolean("android.content.extra.IS_SENSITIVE"))
            val launched = shadowOf(app).nextStartedActivity!!
            assertEquals(Intent.ACTION_VIEW, launched.action)
            assertEquals("https://arena.ai/agent", launched.dataString)
            assertNull(launched.extras)
        }
        assertTrue(ChatService.severalChatsInUse(app))
        assertNotNull(text(root, "Copy Chat 1 connection"))
        assertNotNull(text(root, "Copy Chat 2 connection"))
        assertNotNull(text(root, "Copy Chat 3 connection"))
    }

    @Test
    fun updatesPageShowsAnAlreadyRunningDownload() {
        UpdateDownloadProgress.finish("")
        try {
            assertTrue(UpdateDownloadProgress.begin())
            UpdateDownloadProgress.report(25, 100)
            val root = open(SettingsActivity.UPDATES)
            assertNotNull(text(root, "Downloading update: 25%"))
            assertNotNull(find(root) { it.contentDescription == "Assistant working on the update" && it.visibility == View.VISIBLE })
            UpdateDownloadProgress.report(50, 100)
            pass()
            assertNotNull(text(root, "Downloading update: 50%"))
        } finally {
            UpdateDownloadProgress.finish("")
        }
    }

    @Test
    fun openArenaDoesNotLaunchOrOverwriteClipboardWithoutAConnection() {
        val root = open(SettingsActivity.CONNECTION)
        rowOf(root, "Copy Chat 1 connection").performClick()
        val previous = clip()
        ChatService.url = null
        rowOf(root, "Open Arena for Chat 1").performClick()
        assertEquals(previous, clip())
        assertNull(shadowOf(app).nextStartedActivity)
        assertNotNull(text(root, "Wait for a connection before opening Arena"))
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

    @Test
    fun activitySearchOnlyFiltersTheLocalList() {
        val log = ActivityLog.shared(app)
        log.add("Listed a folder", "Download", now = 1L)
        log.add("Opened a file", "Download / Notes.txt", now = 2L)
        val root = open(SettingsActivity.ACTIVITY)
        val search = find(root) { it is android.widget.EditText && it.contentDescription == "Search local activity" } as android.widget.EditText
        val opened = rowOf(root, "Opened a file").parent as View
        val listed = rowOf(root, "Listed a folder").parent as View
        search.setText("NOTES")
        assertEquals(View.VISIBLE, opened.visibility)
        assertEquals(View.GONE, listed.visibility)
        assertNotNull(text(root, "1 of 2 entries"))
        assertEquals(2, log.list().size)
        search.setText("not found")
        assertEquals(View.GONE, opened.visibility)
        assertNotNull(text(root, "No matching activity"))
        search.setText("")
        assertEquals(View.VISIBLE, opened.visibility)
        assertEquals(View.VISIBLE, listed.visibility)
        assertEquals(2, log.list().size)
    }

    @Test
    fun activityTypeAndSearchFiltersCombineWithoutDeletingEntries() {
        val log = ActivityLog.shared(app)
        log.add("Listed a folder", "Download", now = 1L)
        log.add("Opened a file", "Download / Notes.txt", now = 2L)
        log.add("Tried to add a file", "Download / Other.txt · refused", now = 3L)
        val root = open(SettingsActivity.ACTIVITY)
        val search = find(root) { it is android.widget.EditText && it.contentDescription == "Search local activity" } as android.widget.EditText
        val opened = rowOf(root, "Opened a file").parent as View
        val listed = rowOf(root, "Listed a folder").parent as View
        val tried = rowOf(root, "Tried to add a file").parent as View
        rowOf(root, "Type").performClick() // Files
        assertEquals(View.VISIBLE, opened.visibility)
        assertEquals(View.GONE, listed.visibility)
        assertEquals(View.VISIBLE, tried.visibility)
        search.setText("notes")
        assertEquals(View.VISIBLE, opened.visibility)
        assertEquals(View.GONE, tried.visibility)
        assertNotNull(text(root, "1 of 3 entries"))
        rowOf(root, "Type").performClick() // Folders
        assertEquals(View.GONE, opened.visibility)
        assertEquals(View.GONE, listed.visibility)
        search.setText("")
        assertEquals(View.VISIBLE, listed.visibility)
        assertEquals(3, log.list().size)
    }

    @Test
    fun activityListsWhatTheAgentDidAndOnlyYouClearIt() {
        val empty = open(SettingsActivity.ACTIVITY)
        assertNotNull(text(empty, "Nothing yet"))
        assertNull(text(empty, "Clear the list"))
        assertTrue(texts(empty).any { it.endsWith("your agent cannot read this list or clear it.") })

        val log = ActivityLog.shared(app)
        val now = System.currentTimeMillis()
        log.add("Listed a folder", "Download", now = now - 120_000)
        log.add("Opened a file", "Download / notes.txt", now = now - 60_000)
        val root = open(SettingsActivity.ACTIVITY)
        val shown = texts(root)

        // Newest first, each with where and when, and none of them does anything when tapped.
        assertTrue(shown.toString(), shown.indexOf("Opened a file") in 0 until shown.indexOf("Listed a folder"))
        val opened = rowOf(root, "Opened a file")
        assertEquals(listOf("Opened a file", "Download / notes.txt · ${ChatUi.clock(now - 60_000, now)}"), texts(opened))
        assertFalse(opened.isClickable)
        assertEquals(listOf("Activity", "Last: ${ChatUi.clock(now - 60_000, now)}"), texts(tileOf(open(), "Activity")))

        // Clearing asks first, under the row.
        val clear = rowOf(root, "Clear the list")
        assertEquals(listOf("Clear the list", "2 entries"), texts(clear))
        clear.performClick()
        assertEquals(listOf("The list is emptied. No file is touched.", "Keep", "Clear"), texts(questionUnder(clear)))
        text(root, "Keep")!!.performClick()
        assertEquals(2, log.list().size)

        clear.performClick()
        text(root, "Clear")!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, log.list().size)
        assertNotNull(text(root, "Nothing yet"))
        assertNull(text(root, "Opened a file"))
    }

    @Test
    fun textSizeIsOneOfThreeAndTheSampleFollowsTheChoice() {
        val root = open(SettingsActivity.APPEARANCE)
        val sample = text(root, "This is how a message in the chat looks.")!!
        val normal = sample.textSize
        assertEquals("Selected", rowOf(root, "Normal").stateDescription)
        assertEquals("Not selected", rowOf(root, "Small").stateDescription)
        assertEquals("Not selected", rowOf(root, "Large").stateDescription)

        rowOf(root, "Large").performClick()
        assertEquals("large", prefs.getString(ChatUi.KEY_TEXT_SIZE, null))
        assertTrue(sample.textSize > normal)
        assertEquals("Selected", rowOf(root, "Large").stateDescription)
        assertEquals("Not selected", rowOf(root, "Normal").stateDescription)

        rowOf(root, "Small").performClick()
        assertEquals("small", prefs.getString(ChatUi.KEY_TEXT_SIZE, null))
        assertTrue(sample.textSize < normal)

        rowOf(root, "Normal").performClick()
        assertEquals(normal, sample.textSize)
        // The choice is still marked when the page is opened again.
        prefs.edit().putString(ChatUi.KEY_TEXT_SIZE, "large").commit()
        assertEquals("Selected", rowOf(open(SettingsActivity.APPEARANCE), "Large").stateDescription)
    }

    @Test
    fun theSecondRouteStaysOffUntilTheQuestionIsAnswered() {
        val root = open(SettingsActivity.CONNECTION)
        val row = rowOf(root, "Second route")
        assertEquals("Off", row.stateDescription)
        assertEquals(listOf("Second route", "Off"), texts(row))
        // Switched off, it has no row among the things that are happening now.
        assertEquals(1, rowsOf(root, "Second route").size)

        row.performClick()
        assertFalse(prefs.getBoolean(SecondRoute.KEY, false))
        val asked = questionUnder(row)
        val body = texts(asked)[0]
        assertTrue(body, body.contains("localhost.run, a free service of another company"))
        assertTrue(body, body.contains("pass through that company's servers and it can read them"))
        assertEquals(listOf("Cancel", "Turn on"), texts(asked).drop(1))
        text(asked, "Cancel")!!.performClick()
        assertFalse(prefs.getBoolean(SecondRoute.KEY, false))
        assertEquals("Off", row.stateDescription)

        row.performClick()
        text(root, "Turn on")!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(prefs.getBoolean(SecondRoute.KEY, false))
        val rows = rowsOf(root, "Second route")
        assertEquals(2, rows.size)
        assertEquals("On", rows[1].stateDescription)
        assertEquals(listOf("Second route", "Opens a stand-in address through localhost.run"), texts(rows[1]))

        // The row under "Now" says what the route is doing.
        ChatService.secondState = "Ready"
        pass()
        assertEquals(listOf("Second route", "Not needed: the Cloudflare address is live"), texts(rows[0]))
        rows[0].performClick()
        assertEquals(listOf("Second route", "Not open, so there is nothing to copy"), texts(rows[0]))

        // A new Cloudflare address does not answer yet and the second route does: that is the address to use.
        ChatService.addressPending = true
        ChatService.secondUrl = "https://abc123def.lhr.life"
        ChatService.secondState = "Open"
        pass(5)
        assertEquals(listOf("Second route", "Live · use this for now"), texts(rows[0]))
        assertNotNull(text(root, "Stand-in live"))
        assertNotNull(text(root, "https://abc123def.lhr.life"))
        rows[0].performClick()
        assertEquals(ChatUi.GUIDE_NOTE + "\nURL: https://abc123def.lhr.life\nToken: test-token\n" + ChatUi.STAND_IN_NOTE, clip())
        assertTrue(texts(rows[0]).toString(), texts(rows[0])[1].startsWith("Copied"))

        // Switching it off needs no question.
        rows[1].performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(prefs.getBoolean(SecondRoute.KEY, true))
        assertEquals(1, rowsOf(root, "Second route").size)
    }

    @Test
    fun wrongTokensAreCountedAndALockEndsOnlyAfterTheQuestion() {
        val root = open(SettingsActivity.CONNECTION)
        assertEquals(listOf("Wrong tokens", "None since the bridge started"), texts(rowOf(root, "Wrong tokens")))
        assertFalse(rowOf(root, "Wrong tokens").isClickable)

        val now = System.currentTimeMillis()
        repeat(2) { ChatService.guard.wrong(now) }
        pass()
        assertEquals(
            listOf("Wrong tokens", "2 since the bridge started · the last one today ${ChatUi.clock(now, now)}"),
            texts(rowOf(root, "Wrong tokens")),
        )

        // The fifth within a minute locks the bridge. The page says so and offers to end the lock.
        repeat(3) { ChatService.guard.wrong(now) }
        ChatService.notifyLocked(app, ChatService.guard.lockMs)
        assertNotNull(notifications.getNotification(ChatService.LOCK_NOTIFICATION))
        pass()
        val row = rowOf(root, "Wrong tokens")
        assertEquals(
            listOf("Wrong tokens", "Locked until ${ChatUi.clock(ChatService.guard.lockedUntil, now)}: every request is refused"),
            texts(row),
        )
        assertTrue(row.isClickable)

        row.performClick()
        val asked = questionUnder(row)
        assertTrue(texts(asked)[0], texts(asked)[0].startsWith("Requests with the right token are answered again at once."))
        assertEquals(listOf("Keep it", "End the lock"), texts(asked).drop(1))
        text(asked, "Keep it")!!.performClick()
        assertTrue(ChatService.guard.locked(System.currentTimeMillis()))

        row.performClick()
        text(root, "End the lock")!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(ChatService.guard.locked(System.currentTimeMillis()))
        assertNull(notifications.getNotification(ChatService.LOCK_NOTIFICATION))
        assertFalse(rowOf(root, "Wrong tokens").isClickable)
        assertTrue(texts(rowOf(root, "Wrong tokens"))[1].startsWith("5 since the bridge started"))
        // The token was not touched: ending a lock and rotating are two different answers.
        assertEquals("test-token", prefs.getString("token", null))
    }

    @Test
    fun theLockWarningOpensTheRotateQuestionAndRotatingStillNeedsTheTap() {
        val intent = Intent(app, SettingsActivity::class.java)
            .putExtra(SettingsActivity.EXTRA_PAGE, SettingsActivity.CONNECTION).putExtra(SettingsActivity.EXTRA_ASK, SettingsActivity.ASK_ROTATE)
        val root = Robolectric.buildActivity(SettingsActivity::class.java, intent).setup().get().findViewById<ViewGroup>(android.R.id.content)
        shadowOf(Looper.getMainLooper()).idle()

        val asked = questionUnder(rowOf(root, "Rotate access token"))
        assertEquals(listOf("Cancel", "Rotate"), texts(asked).drop(1))
        assertEquals("test-token", prefs.getString("token", null))

        // The question is opened once. Closed, it stays closed when the page is drawn again.
        text(asked, "Cancel")!!.performClick()
        ChatService.state = "Stopped"
        ChatService.url = null
        pass()
        assertNotNull(text(root, "Start the bridge"))
        assertNull(text(root, "Rotate"))
        assertEquals("test-token", prefs.getString("token", null))
    }

    @Test
    fun startAfterARestartIsOnUntilSwitchedOff() {
        val root = open(SettingsActivity.RUNNING)
        val row = rowOf(root, "Start after a restart")
        assertEquals("On", row.stateDescription)
        assertEquals(listOf("Start after a restart", "The bridge comes back by itself"), texts(row))

        row.performClick()

        assertFalse(prefs.getBoolean(BootReceiver.KEY, true))
        assertEquals("Off", row.stateDescription)
        assertEquals(listOf("Start after a restart", "The bridge stays off until you open the app"), texts(row))
        assertTrue(texts(root).any { it.contains("one you stopped stays stopped") })
    }

    @Test
    fun beingToldAboutAnUpdateIsOffUntilSwitchedOn() {
        val root = open(SettingsActivity.UPDATES)
        val row = rowOf(root, "Tell me when an update is ready")
        assertEquals("Off", row.stateDescription)
        assertEquals(listOf("Tell me when an update is ready", "Off"), texts(row))
        assertFalse(prefs.getBoolean(UpdateNotice.KEY, false))

        row.performClick()

        assertTrue(prefs.getBoolean(UpdateNotice.KEY, false))
        assertEquals(listOf("Tell me when an update is ready", "Asks GitHub once a day while the bridge is on"), texts(row))
        assertTrue(texts(root).any { it.contains("it downloads nothing and installs nothing") })
    }

    @Test
    fun diagnosticsListTheLastAddresses() {
        assertNull(text(open(SettingsActivity.DIAGNOSTICS), "Your last addresses"))

        val now = System.currentTimeMillis()
        val minute = 60_000L
        val history = ChatService.addressHistory(app)
        history.started("https://old-name.trycloudflare.com", now - 20 * minute)
        history.answered(now - 18 * minute)
        history.started("https://new-name.trycloudflare.com", now - 10 * minute)

        val shown = texts(open(SettingsActivity.DIAGNOSTICS))
        assertTrue(shown.toString(), shown.contains("Your last addresses"))
        val newest = shown.indexOf("Not live yet · waiting 10 min")
        val older = shown.indexOf("Live after 2 min · used for 8 min · ended: a new address replaced it")
        assertTrue(shown.toString(), newest in 0 until older)
        assertEquals(ChatUi.dayTime(now - 10 * minute, now), shown[newest - 1])
        // The report that is copied has the same list.
        assertTrue(shown.last(), shown.last().contains("Last addresses, newest first\n• "))
        assertTrue(shown.last(), shown.last().contains("Live after 2 min · used for 8 min · ended: a new address replaced it"))
    }

    @Test
    fun eachChatHasItsOwnPromptAndConnectionToCopyWhicheverChatIsOpen() {
        prefs.edit().putString("token2", "second-token").commit()
        val root = open(SettingsActivity.CONNECTION)
        val address = "https://calm-rose-petal-example.trycloudflare.com"

        // Chat 1 is open in the app, and Chat 2 was never opened: its rows are there all the same.
        assertFalse(ChatService.severalChatsInUse(app))
        rowOf(root, "Copy Chat 1 connection").performClick()
        assertEquals(ChatUi.GUIDE_NOTE + "\nURL: $address\nToken: test-token", clip())
        assertFalse(ChatService.severalChatsInUse(app))

        val second = rowOf(root, "Copy Chat 2 connection")
        assertEquals(listOf("Copy Chat 2 connection", "The address and the token of Chat 2"), texts(second))
        second.performClick()
        assertEquals(ChatUi.GUIDE_NOTE + "\nURL: $address\nToken: second-token", clip())
        // A chat that was handed to an agent is in use, so notifications say which chat they are about.
        assertTrue(ChatService.severalChatsInUse(app))
        assertEquals(0, ChatService.current)

        rowOf(root, "Copy Chat 2 prompt").performClick()
        assertEquals(ChatUi.newChatPrompt(address, "second-token", chat = 1), clip())
        assertTrue(clip(), clip().contains("for Chat 2 of the app"))
        rowOf(root, "Copy Chat 1 prompt").performClick()
        assertTrue(clip(), clip().endsWith("URL: $address\nToken: test-token"))

        // Chat 3 has the same two rows, with its own token and its own place in Together.
        prefs.edit().putString("token3", "third-token").commit()
        rowOf(root, "Copy Chat 3 connection").performClick()
        assertEquals(ChatUi.GUIDE_NOTE + "\nURL: $address\nToken: third-token", clip())
        val third = rowOf(root, "Copy Chat 3 prompt")
        third.performClick()
        assertEquals(ChatUi.newChatPrompt(address, "third-token", chat = 2), clip())
        assertTrue(clip(), clip().contains("You are Agent 3 there."))
        assertEquals(listOf("Copy Chat 3 prompt", "Copied · clear the clipboard after pasting"), texts(third))
    }

    @Test
    fun repliesWriteThemselvesOutUntilTheSwitchInAppearanceIsTurnedOff() {
        val root = open(SettingsActivity.APPEARANCE)
        val row = rowOf(root, "Replies write themselves out")
        assertEquals("On", row.stateDescription)
        assertNotNull(text(root, "A new reply appears word after word; a tap shows the rest"))

        row.performClick()

        assertFalse(prefs.getBoolean(ChatUi.KEY_TYPE_OUT, true))
        assertEquals("Off", row.stateDescription)
        assertNotNull(text(root, "A new reply appears all at once"))
    }

    @Test
    fun keepRunningSaysWhatThisMakeOfPhoneNeedsAndOpensItsPageForTheApp() {
        // A phone without a battery saver of its own has nothing more to switch.
        assertNull(text(open(SettingsActivity.RUNNING), "This phone's own battery saver"))

        val maker = android.os.Build.MANUFACTURER
        org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build::class.java, "MANUFACTURER", "OPPO")
        try {
            val root = open(SettingsActivity.RUNNING)
            assertNotNull(text(root, "This phone's own battery saver"))
            assertNotNull(text(root, Battery.makerSteps("oppo")!!))
            val row = rowOf(root, "Open the phone's page for this app")
            assertEquals(listOf("Open the phone's page for this app", "Its battery and background switches are there"), texts(row))

            row.performClick()

            val opened = shadowOf(app).nextStartedActivity
            assertEquals(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, opened.action)
            assertEquals("package:${app.packageName}", opened.dataString)
        } finally {
            org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build::class.java, "MANUFACTURER", maker)
        }
    }

    @Test
    fun aChatWithoutATokenYetSaysSoInsteadOfCopying() {
        val root = open(SettingsActivity.CONNECTION)
        rowOf(root, "Copy Chat 1 connection").performClick()

        // Chat 2 gets its token when the bridge next starts.
        val second = rowOf(root, "Copy Chat 2 prompt")
        second.performClick()

        assertEquals(listOf("Copy Chat 2 prompt", "Wait for a connected tunnel, then copy the prompt"), texts(second))
        assertTrue(clip(), clip().endsWith("Token: test-token"))
        assertFalse(ChatService.severalChatsInUse(app))
    }

    @Test
    fun withTwoChatsSettingsSaysWhichChatTheDetailsBelongTo() {
        prefs.edit().putString("token2", "second-token").commit()
        ChatService.showChat(app, 1)
        // The copy row on the first page is for the chat that is open.
        val copy = rowOf(open(), "Copy connection details")
        assertEquals(listOf("Copy connection details", "The address and the token of Chat 2"), texts(copy))
        copy.performClick()
        assertEquals(ChatUi.GUIDE_NOTE + "\nURL: https://calm-rose-petal-example.trycloudflare.com\nToken: second-token", clip())

        val root = open(SettingsActivity.CONNECTION)

        // A new token for Chat 2 leaves Chat 1 with the one it has.
        val rotate = rowOf(root, "Rotate access token")
        assertEquals(listOf("Rotate access token", "Replaces the token of Chat 2 without restarting the tunnel"), texts(rotate))
        rotate.performClick()
        assertEquals(
            "The old token of Chat 2 stops working at once. The address stays the same; give the new token to your agent privately.",
            texts(questionUnder(rotate))[0],
        )
        text(root, "Rotate")!!.performClick()
        assertNotEquals("second-token", prefs.getString("token2", null))
        assertEquals("test-token", prefs.getString("token", null))
    }
}
