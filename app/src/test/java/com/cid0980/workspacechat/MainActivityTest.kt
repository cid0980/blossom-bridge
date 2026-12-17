package com.cid0980.workspacechat

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Looper
import android.text.Spanned
import android.text.style.StyleSpan
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
class MainActivityTest {
    private lateinit var inbox: Inbox

    private fun texts(view: View, out: MutableList<String> = mutableListOf()): List<String> {
        if (view is TextView && view.visibility == View.VISIBLE) out += view.text.toString()
        if (view is ViewGroup && view.visibility == View.VISIBLE) for (i in 0 until view.childCount) texts(view.getChildAt(i), out)
        return out
    }

    /** Finds a view that is actually shown: nothing above it may be hidden. */
    private fun find(view: View, match: (View) -> Boolean): View? {
        if (view.visibility != View.VISIBLE) return null
        if (match(view)) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i), match)?.let { return it }
        return null
    }

    private fun text(root: View, value: String) = find(root) { it is TextView && it.text.toString() == value } as TextView?

    /** The lines of the pop-up list that is open, or nothing when none is. */
    private fun listLines(): List<String> {
        val list = shadowOf(RuntimeEnvironment.getApplication()).latestPopupWindow
        return if (list != null && list.isShowing) texts(list.contentView) else emptyList()
    }

    private fun pick(line: String) {
        val list = shadowOf(RuntimeEnvironment.getApplication()).latestPopupWindow
        (text(list.contentView, line)!!.parent as View).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun open(): ViewGroup {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        return activity.findViewById(android.R.id.content)
    }

    @Before
    fun connectedBridge() {
        val app = RuntimeEnvironment.getApplication()
        TestState.reset(app)
        inbox = Inbox(app)
        ChatService.inbox = inbox
        ChatService.url = "https://example.trycloudflare.com"
        ChatService.state = "Tunnel connected"
        ChatService.lastAgentSeenMs = System.currentTimeMillis()
        ChatService.agentState = "idle"
        ChatService.agentMessage = ""
        ChatService.agentTasks = emptyList()
    }

    @After
    fun reset() {
        ChatService.agentState = "idle"
        ChatService.agentMessage = ""
        ChatService.agentTasks = emptyList()
        ChatService.lastAgentSeenMs = 0L
        TestState.reset(RuntimeEnvironment.getApplication())
    }

    private fun start(intent: Intent? = null): ActivityController<MainActivity> {
        val controller = if (intent == null) Robolectric.buildActivity(MainActivity::class.java) else Robolectric.buildActivity(MainActivity::class.java, intent)
        controller.setup()
        shadowOf(Looper.getMainLooper()).idle()
        return controller
    }

    private fun contentOf(controller: ActivityController<MainActivity>): ViewGroup = controller.get().findViewById(android.R.id.content)
    private fun described(root: View, words: String) = find(root) { it.contentDescription?.toString() == words }

    @Test
    fun theSwitchAtTheTopLeadsToChat2WithItsOwnMessagesAndItsOwnDraft() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("settings", 0)
        prefs.edit().putString("token", "first-token").putString("token2", "second-token").commit()
        inbox.add("agent", "This belongs to Chat 1")
        val controller = start()
        var root = contentOf(controller)

        assertNotNull(find(root) { it is TextView && it.text.toString().contains("This belongs to Chat 1") })
        assertTrue(described(root, "Chat 1, selected")!!.isSelected)
        assertFalse(described(root, "Chat 2")!!.isSelected)
        (find(root) { it is EditText } as EditText).setText("Half a thought")

        described(root, "Chat 2")!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        // Chat 2 is on screen and remembered. Nothing of Chat 1 is in it.
        assertEquals(1, ChatService.current)
        assertEquals(1, prefs.getInt("current_chat", 0))
        root = contentOf(controller)
        assertTrue(described(root, "Chat 2, selected")!!.isSelected)
        assertNull(find(root) { it is TextView && it.text.toString().contains("This belongs to Chat 1") })
        assertNotNull(text(root, "A second conversation"))
        assertNotNull(text(root, ChatUi.CHAT_2_WELCOME))
        assertEquals("", (find(root) { it is EditText } as EditText).text.toString())
        assertEquals("Half a thought", prefs.getString("draft", null))

        // Its welcome hands out its own connection.
        text(root, "Copy Chat 2 connection")!!.performClick()
        val copied = (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text.toString()
        assertTrue(copied, copied.endsWith("URL: https://example.trycloudflare.com\nToken: second-token"))
        assertFalse(copied, copied.contains("first-token"))

        // What is typed here stays here, and Chat 1 gets back what was typed there.
        (find(root) { it is EditText } as EditText).setText("For the other agent")
        described(root, "Chat 1")!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        root = contentOf(controller)
        assertEquals(0, ChatService.current)
        assertEquals("Half a thought", (find(root) { it is EditText } as EditText).text.toString())
        assertEquals("For the other agent", prefs.getString("draft2", null))
        assertNotNull(find(root) { it is TextView && it.text.toString().contains("This belongs to Chat 1") })
    }

    @Test
    fun aMessageIsSentToTheChatThatIsOpen() {
        val app = RuntimeEnvironment.getApplication()
        ChatService.showChat(app, 1)
        val second = ChatService.sharedInbox(app, 1)
        second.add("agent", "Ship it now?", choices = listOf("Yes", "No"))

        val root = open()
        described(root, "Answer: Yes")!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, inbox.messages().length())
        val sent = second.messages(unreadOnly = true)
        assertEquals(1, sent.length())
        assertEquals("Yes", sent.getJSONObject(0).getString("text"))
    }

    @Test
    fun aDotOnTheSwitchSaysTheOtherChatHasNewReplies() {
        val app = RuntimeEnvironment.getApplication()
        val controller = start()
        var root = contentOf(controller)
        assertNotNull(described(root, "Chat 2"))

        ChatService.notifyReply(app, "Chat 2 is done.", emptyList(), 1)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))

        val other = described(root, "Chat 2, new messages") as ViewGroup
        assertEquals(View.VISIBLE, other.getChildAt(1).visibility)
        // The chat on screen never gets a dot.
        assertEquals(View.GONE, (described(root, "Chat 1, selected") as ViewGroup).getChildAt(1).visibility)

        // Opening that chat is what clears it.
        other.performClick()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        root = contentOf(controller)
        assertEquals(0, ChatService.sides[1].unseenCount)
        assertNotNull(described(root, "Chat 2, selected"))
        assertNotNull(described(root, "Chat 1"))
    }

    @Test
    fun aNotificationOpensTheChatItIsAbout() {
        val app = RuntimeEnvironment.getApplication()
        val controller = start(Intent(app, MainActivity::class.java).putExtra(ChatService.EXTRA_CHAT, 1))

        assertEquals(1, ChatService.current)
        assertNotNull(described(contentOf(controller), "Chat 2, selected"))
        // It is used once: turning the phone must not jump back to that chat later.
        assertFalse(controller.get().intent.hasExtra(ChatService.EXTRA_CHAT))

        // The app is already open on Chat 2 when a notification of Chat 1 is tapped.
        controller.newIntent(Intent(app, MainActivity::class.java).putExtra(ChatService.EXTRA_CHAT, 0))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, ChatService.current)
        assertNotNull(described(contentOf(controller), "Chat 1, selected"))
    }

    @Test
    fun theChosenTextSizeAppliesToTheMessages() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("settings", 0)
        inbox.add("agent", "A plain line")
        inbox.add("user", "My own line")
        fun sizes(): Pair<Float, Float> {
            val root = open()
            return (find(root) { it is TextView && it.text.toString() == "A plain line" } as TextView).textSize to
                (find(root) { it is TextView && it.text.toString() == "My own line" } as TextView).textSize
        }

        val normal = sizes()
        prefs.edit().putString(ChatUi.KEY_TEXT_SIZE, "large").commit()
        val large = sizes()
        prefs.edit().putString(ChatUi.KEY_TEXT_SIZE, "small").commit()
        val small = sizes()

        assertEquals(normal.first * ChatUi.textScale("large"), large.first, .6f)
        assertEquals(normal.second * ChatUi.textScale("large"), large.second, .6f)
        assertEquals(normal.first * ChatUi.textScale("small"), small.first, .6f)
        assertTrue(small.second < normal.second && normal.second < large.second)
    }

    @Test
    fun chatScreenShowsMessagesTasksAndKeepsTheDraftBoxFocused() {
        ChatService.agentState = "working"
        ChatService.agentMessage = "Running tests"
        ChatService.agentTasks = AgentTask.parse(
            JSONArray()
                .put(JSONObject().put("text", "Read messages").put("state", "done"))
                .put(JSONObject().put("text", "Run tests").put("state", "active"))
                .put(JSONObject().put("text", "Publish the APK")),
        )
        inbox.add("agent", "See https://example.com/build for the result")
        inbox.add("user", "Attachment: photo.jpg (2048 bytes). Download with GET /attachments/read?id=7")

        val root = open()
        val shown = texts(root)

        assertTrue(shown.toString(), shown.any { it.startsWith("Agent working") })
        // Closed, the task bar names the current step and the one after it; the steps are not listed.
        assertTrue(shown.toString(), "NOW" in shown)
        assertTrue(shown.toString(), "Next: Publish the APK" in shown)
        assertEquals(1, shown.count { it == "Run tests" })
        assertNull(text(root, "Read messages"))
        assertNotNull(find(root) { it.contentDescription == "1 of 3 steps done" })
        assertNotNull(find(root) { it.contentDescription == "Show steps" })
        // Nothing sits under the composer any more.
        assertTrue(shown.toString(), ChatUi.WORKING_HINT !in shown)
        assertTrue(shown.toString(), "photo.jpg" in shown)
        assertTrue(shown.toString(), shown.none { it.startsWith("Attachment:") })

        // Tapping the bar opens the list below it. The header then only counts, so no step is named twice.
        find(root) { it.contentDescription == "Agent working: Run tests" }!!.performClick()
        val open = texts(root)
        assertTrue(open.toString(), "Tasks · 1 of 3 done" in open)
        assertTrue(open.toString(), "NOW" !in open && "Next: Publish the APK" !in open)
        assertEquals(1, open.count { it == "Run tests" })
        val finished = text(root, "Read messages")!!
        assertTrue(finished.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG != 0)
        assertEquals(0, text(root, "Publish the APK")!!.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG)
        assertNotNull(find(root) { it.contentDescription == "In progress: Run tests" })
        assertNotNull(find(root) { it.contentDescription == "Hide steps" })
        assertTrue(open.toString(), ChatUi.WORKING_HINT in open)

        // Tapping again folds the step list away and brings the summary back.
        find(root) { it.contentDescription == "Agent working: Run tests" }!!.performClick()
        assertNull(text(root, "Read messages"))
        assertNotNull(text(root, "Next: Publish the APK"))

        val input = find(root) { it is EditText } as EditText
        input.setText("on my way")
        find(root) { it.contentDescription == "Send message" }!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("", input.text.toString())
        assertTrue(input.isFocused)
        assertEquals("on my way", inbox.messages().getJSONObject(2).getString("text"))
    }

    @Test
    fun repliesShowFormattingInsteadOfMarks() {
        inbox.add("agent", "**Build passed.** Next:\n1. Install the APK\n- open `Settings`\n```sh\n./gradlew test\n```\nDetails: https://example.com/run")

        val root = open()
        val shown = texts(root)

        assertTrue(shown.toString(), "Build passed. Next:" in shown)
        assertTrue(shown.toString(), shown.containsAll(listOf("1.", "Install the APK", "•", "open Settings", "sh", "./gradlew test", "Copy")))
        assertTrue(shown.toString(), shown.none { "**" in it || "```" in it || "`" in it })
        val first = text(root, "Build passed. Next:")!!
        val styled = first.text as Spanned
        val bold = styled.getSpans(0, styled.length, StyleSpan::class.java).single()
        assertEquals("Build passed.", styled.substring(styled.getSpanStart(bold), styled.getSpanEnd(bold)))
        assertEquals("https://example.com/run", text(root, "Details: https://example.com/run")!!.urls.single().url)
    }

    @Test
    fun longRepliesStartFoldedAndOpenOnTap() {
        inbox.add("agent", "Short reply")
        inbox.add("agent", (1..40).joinToString("\n") { "Line $it of a long build log" })

        val root = open()

        assertEquals(1, texts(root).count { it == "Show more" })
        text(root, "Show more")!!.performClick()
        assertNull(text(root, "Show more"))
        text(root, "Show less")!!.performClick()
        assertNotNull(text(root, "Show more"))
    }

    @Test
    fun replyOnTheWayShowsOnlyAfterYourNewestMessageWasRead() {
        val waiting = "Your agent read your message and is working on a reply"
        val id = inbox.add("user", "Is the build green?").getLong("id")

        val root = open()
        assertNull(find(root) { it.contentDescription == waiting })

        inbox.ack(setOf(id))
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertNotNull(find(root) { it.contentDescription == waiting })
        assertTrue(texts(root).any { it.endsWith("Read") })

        inbox.add("agent", "Yes, all tests pass.")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertNull(find(root) { it.contentDescription == waiting })
        assertFalse(texts(root).any { it.startsWith("Read ·") })
    }

    private fun marks(root: View, value: String): Int {
        val styled = text(root, value)!!.text as? Spanned ?: return 0
        return styled.getSpans(0, styled.length, SearchSpan::class.java).size
    }

    private fun openSearch(root: View): EditText {
        find(root) { it.contentDescription == "Menu" }!!.performClick()
        pick("Search the chat")
        return find(root) { it is EditText && it.hint == "Search the chat" } as EditText
    }

    @Test
    fun menusAreTheAppsOwnLists() {
        inbox.add("agent", "The build passed.")
        val root = open()

        find(root) { it.contentDescription == "Menu" }!!.performClick()
        assertEquals(listOf("Search the chat", "Settings", "Dark mode"), listLines())

        find(root) { it.contentDescription == "Attach a file or mark urgent" }!!.performClick()
        assertEquals(listOf("Attach files", "Mark the next message urgent"), listLines())
        pick("Mark the next message urgent")
        assertTrue(listLines().isEmpty())
        assertNotNull(text(root, "Urgent: the next message is marked urgent"))
        find(root) { it.contentDescription == "Attach a file or mark urgent" }!!.performClick()
        assertEquals(listOf("Attach files", "Remove the urgent mark"), listLines())
        pick("Remove the urgent mark")
        assertNull(text(root, "Urgent: the next message is marked urgent"))

        text(root, "The build passed.")!!.performLongClick()
        assertEquals(listOf("Reply", "Copy", "Select text"), listLines())
        pick("Copy")
        val clipboard = RuntimeEnvironment.getApplication().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("The build passed.", clipboard.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test
    fun partOfAMessageCanBeSelectedAndCopied() {
        inbox.add("agent", "The code is **2EC2-1FFA**, valid for 15 minutes.")
        val root = open()
        val clipboard = RuntimeEnvironment.getApplication().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        fun openSelectable(): View {
            find(root) { it is TextView && it.text.toString().startsWith("The code is") }!!.performLongClick()
            pick("Select text")
            return ShadowDialog.getLatestDialog().window!!.decorView
        }

        // The pop-up holds the message as plain text that can be marked.
        var popup = openSelectable()
        val body = find(popup) { it.contentDescription == "Message text" } as TextView
        assertEquals("The code is 2EC2-1FFA, valid for 15 minutes.", body.text.toString())
        assertTrue(body.isTextSelectable)
        android.text.Selection.setSelection(body.text as android.text.Spannable, 12, 21)
        text(popup, "Copy")!!.performClick()
        assertEquals("2EC2-1FFA", clipboard.primaryClip!!.getItemAt(0).text.toString())
        assertEquals("Selected text copied", org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
        assertFalse(ShadowDialog.getLatestDialog().isShowing)

        // With nothing marked, Copy takes the whole message.
        popup = openSelectable()
        text(popup, "Copy")!!.performClick()
        assertEquals("The code is 2EC2-1FFA, valid for 15 minutes.", clipboard.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test
    fun aCopiedPictureCanBePastedFromTheAddList() {
        val clipboard = RuntimeEnvironment.getApplication().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(
            android.content.ClipData("screenshot", arrayOf("image/png"), android.content.ClipData.Item(android.net.Uri.parse("content://media/picture/1"))),
        )
        val root = open()

        find(root) { it.contentDescription == "Attach a file or mark urgent" }!!.performClick()
        assertEquals(listOf("Attach files", "Paste a picture", "Mark the next message urgent"), listLines())

        // Copied text is not offered as a picture.
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("note", "just words"))
        find(root) { it.contentDescription == "Attach a file or mark urgent" }!!.performClick()
        assertEquals(listOf("Attach files", "Mark the next message urgent"), listLines())
    }

    @Test
    fun severalPickedFilesAreAttachedInTheOrderChosen() {
        val app = RuntimeEnvironment.getApplication()
        val picked = (1..3).map { android.net.Uri.parse("content://documents/file$it") }
        picked.forEachIndexed { i, uri -> shadowOf(app.contentResolver).registerInputStream(uri, java.io.ByteArrayInputStream(ByteArray(i + 1))) }
        val root = open()
        val activity = root.context as android.app.Activity

        find(root) { it.contentDescription == "Attach a file or mark urgent" }!!.performClick()
        pick("Attach files")
        val asked = shadowOf(activity).nextStartedActivityForResult
        assertTrue(asked.intent.getBooleanExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, false))

        // Android hands several files back as a clip.
        val clip = android.content.ClipData.newRawUri("", picked[0])
        picked.drop(1).forEach { clip.addItem(android.content.ClipData.Item(it)) }
        shadowOf(activity).receiveResult(asked.intent, android.app.Activity.RESULT_OK, android.content.Intent().apply { clipData = clip })
        val deadline = System.currentTimeMillis() + 5_000
        // The files are saved on another thread, which says so on this one when the last is in.
        while (System.currentTimeMillis() < deadline && (inbox.messages().length() < 3 || org.robolectric.shadows.ShadowToast.getLatestToast() == null)) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }

        val sent = inbox.messages()
        assertEquals(
            listOf(1, 2, 3).map { "Attachment: attachment ($it bytes)." },
            (0 until sent.length()).map { sent.getJSONObject(it).getString("text").substringBefore(" Download") },
        )
        assertEquals("3 files attached", org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun aDeleteRequestIsReviewedByNameAndOnlyDeleteDeletes() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("settings", 0).edit().putBoolean(PhoneStorage.KEY_READ, true).commit()
        app.getSharedPreferences("delete_requests", 0).edit().clear().commit()
        val phone = java.nio.file.Files.createTempDirectory("phone").toFile()
        java.io.File(phone, "Download/Old builds").mkdirs()
        val installer = java.io.File(phone, "Download/shop-manager (1).apk").apply { writeText("installer") }
        val keep = java.io.File(phone, "Download/passport.pdf").apply { writeText("keep") }
        val storage = PhoneStorage(app, phone) { true }
        fun ask() = storage.requestDelete(listOf("Download/shop-manager (1).apk", "Download/Old builds")).getLong("id")
        fun waitForAnswer(count: Int) {
            val deadline = System.currentTimeMillis() + 5_000
            while (inbox.messages().length() < count && System.currentTimeMillis() < deadline) Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
        val first = ask()
        inbox.add("agent", ChatUi.deleteCard("", 1, 1, 9), deleteRequest = first)
        val root = open()
        (root.context as MainActivity).storage = storage

        // The pop-up names every file and folder; "Keep all" leaves them where they are.
        text(root, "Review and delete")!!.performClick()
        val popup = ShadowDialog.getLatestDialog().window!!.decorView
        val listed = texts(popup)
        assertTrue(listed.toString(), listed.containsAll(listOf("Delete 1 file and 1 folder?", "9 B will be freed. This cannot be undone.", "shop-manager (1).apk", "9 B · Download", "Old builds", "Folder · Download")))
        text(popup, "Keep all")!!.performClick()
        waitForAnswer(2)
        assertTrue(installer.exists())
        assertEquals("Kept everything (delete request $first).", inbox.messages().getJSONObject(1).getString("text"))
        assertEquals("user", inbox.messages().getJSONObject(1).getString("from"))
        assertNull(text(root, "Review and delete"))
        assertNotNull(text(root, "You kept everything"))

        val second = ask()
        inbox.add("agent", ChatUi.deleteCard("", 1, 1, 9), deleteRequest = second)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        text(root, "Review and delete")!!.performClick()
        text(ShadowDialog.getLatestDialog().window!!.decorView, "Delete")!!.performClick()
        waitForAnswer(4)
        assertFalse(installer.exists())
        assertFalse(java.io.File(phone, "Download/Old builds").exists())
        assertTrue(keep.exists())
        assertEquals("Deleted 1 file and 1 folder, 9 B freed (delete request $second).", inbox.messages().getJSONObject(3).getString("text"))
        assertNotNull(text(root, "Deleted 2 of 2 · 9 B freed"))
        phone.deleteRecursively()
    }

    @Test
    fun answerButtonsSendTheChoiceAsAReplyToTheQuestion() {
        inbox.add("agent", "Light or dark?", choices = listOf("Light", "Dark"))
        val question = inbox.add("agent", "Which look do you want?", choices = listOf("Look A", "Look B")).getLong("id")

        val root = open()
        // Only the newest question can still be answered with a button.
        assertNull(find(root) { it.contentDescription == "Answer: Dark" })
        find(root) { it.contentDescription == "Answer: Look B" }!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val sent = inbox.messages().getJSONObject(2)
        assertEquals("user", sent.getString("from"))
        assertEquals("Look B", sent.getString("text"))
        assertEquals(question, sent.getJSONObject("reply_to").getLong("id"))
        assertNull(find(root) { it.contentDescription == "Answer: Look A" })
        assertNotNull(find(root) { it.contentDescription == "In reply to your agent: Which look do you want?" })
    }

    @Test
    fun answerButtonsGoAwayOnceYouWriteYourOwnAnswer() {
        inbox.add("agent", "Ship it now?", choices = listOf("Yes", "No"))
        inbox.add("user", "Give me ten minutes")

        assertNull(find(open()) { it.contentDescription == "Answer: Yes" })
    }

    @Test
    fun swipingAMessageQuotesItInTheNextMessage() {
        val first = inbox.add("agent", "The build **passed**.").getLong("id")
        inbox.add("agent", "The APK is published.")

        val root = open()
        (find(root) { it is SwipeRow } as SwipeRow).onSwipe!!.invoke()

        assertNotNull(text(root, "Replying to your agent"))
        assertNotNull(text(root, "The build passed."))
        val input = find(root) { it is EditText } as EditText
        assertTrue(input.isFocused)
        input.setText("Great, thank you")
        find(root) { it.contentDescription == "Send message" }!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val sent = inbox.messages().getJSONObject(2)
        assertEquals(first, sent.getJSONObject("reply_to").getLong("id"))
        assertNull(text(root, "Replying to your agent"))
        assertNotNull(find(root) { it.contentDescription == "In reply to your agent: The build passed." })

        // The next message is a plain one again, and a started reply can be cancelled.
        (find(root) { it is SwipeRow } as SwipeRow).onSwipe!!.invoke()
        find(root) { it.contentDescription == "Cancel the reply" }!!.performClick()
        assertNull(text(root, "Replying to your agent"))
        input.setText("One more thing")
        find(root) { it.contentDescription == "Send message" }!!.performClick()
        assertFalse(inbox.messages().getJSONObject(3).has("reply_to"))
    }

    @Test
    fun searchMarksMatchesAndStepsFromTheNewestToOlderOnes() {
        inbox.add("agent", "The build passed.")
        inbox.add("user", "Publish it")
        inbox.add("agent", "Rebuild queued after your change.")

        val root = open()
        val search = openSearch(root)
        search.setText("BUILD")
        shadowOf(Looper.getMainLooper()).idle()

        assertNotNull(text(root, "2 of 2"))
        assertEquals(1, marks(root, "The build passed."))
        assertEquals(1, marks(root, "Rebuild queued after your change."))
        assertEquals(0, marks(root, "Publish it"))
        find(root) { it.contentDescription == "Older match" }!!.performClick()
        assertNotNull(text(root, "1 of 2"))
        find(root) { it.contentDescription == "Older match" }!!.performClick()
        assertNotNull(text(root, "2 of 2"))

        search.setText("deploy")
        assertNotNull(text(root, "No matches"))
        assertEquals(0, marks(root, "The build passed."))

        search.setText("build")
        find(root) { it.contentDescription == "Close search" }!!.performClick()
        assertEquals(0, marks(root, "The build passed."))
        assertNull(find(root) { it is EditText && it.hint == "Search the chat" })
        assertTrue((find(root) { it is EditText } as EditText).isFocused)
    }

    @Test
    fun searchOpensAFoldedReplyThatHoldsTheMatch() {
        inbox.add("agent", (1..40).joinToString("\n") { if (it == 37) "The needle is here" else "Line $it of a long build log" })

        val root = open()
        assertNotNull(text(root, "Show more"))
        openSearch(root).setText("needle")
        shadowOf(Looper.getMainLooper()).idle()

        assertNotNull(text(root, "1 of 1"))
        assertNotNull(text(root, "Show less"))
    }

    @Test
    fun newAddressCardCopiesTheConnectionAndCanBeHidden() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("settings", 0).edit()
            .putString("agent_url", "https://old.trycloudflare.com").putString("token", "test-token").commit()

        val root = open()
        assertNotNull(text(root, "The bridge has a new address"))
        text(root, "Copy new connection")!!.performClick()

        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val copied = clipboard.primaryClip!!
        assertTrue(copied.getItemAt(0).text.toString().endsWith("URL: https://example.trycloudflare.com\nToken: test-token"))
        assertTrue(copied.description.extras.getBoolean("android.content.extra.IS_SENSITIVE"))

        find(root) { it.contentDescription == "Hide this card" }!!.performClick()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        assertNull(text(root, "The bridge has a new address"))
    }

    @Test
    fun aNewAddressCanBeCopiedBeforeItIsLiveAndSaysSo() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("settings", 0).edit()
            .putString("agent_url", "https://old.trycloudflare.com").putString("token", "test-token").commit()
        ChatService.addressPending = true
        ChatService.state = "New address, not live yet (2 min)"
        try {
            val root = open()
            // The header does not talk about an agent that cannot be there yet.
            assertNotNull(text(root, "New address, not live yet (2 min)"))
            assertNotNull(text(root, ChatUi.addressCardDetail(true)))
            text(root, "Copy new connection")!!.performClick()
            val copied = (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text.toString()
            // The agent is told to keep trying, and the secret still comes last.
            assertTrue(copied, ChatUi.NOT_LIVE_NOTE in copied)
            assertTrue(copied.endsWith("URL: https://example.trycloudflare.com\nToken: test-token"))

            // Once it answers, the card goes back to its usual words.
            ChatService.addressPending = false
            ChatService.state = "Tunnel connected"
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
            assertNull(text(root, ChatUi.addressCardDetail(true)))
            assertNotNull(text(root, ChatUi.addressCardDetail(false)))
        } finally {
            ChatService.addressPending = false
            ChatService.state = "Tunnel connected"
        }
    }

    @Test
    fun waitingMessagesWithNoAgentShowTheAwayCard() {
        ChatService.lastAgentSeenMs = 0L
        inbox.add("user", "Anyone there?")

        val root = open()

        assertNotNull(text(root, "No agent is listening right now"))
        assertNull(text(root, "The bridge has a new address"))
    }

    @Test
    fun finishedStepListShowsTheDonePose() {
        ChatService.agentState = "working"
        ChatService.agentTasks = listOf(AgentTask("Build", "done"), AgentTask("Publish", "done"))

        val root = open()

        assertNotNull(find(root) { it.contentDescription == "All steps finished" })
        assertNotNull(text(root, "DONE"))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun pictureFromTheAgentShowsInTheChatAndOpensFullScreen() {
        val app = RuntimeEnvironment.getApplication()
        val data = Base64.decode(ChatServerTest.TINY_PNG, Base64.DEFAULT)
        val id = AttachmentStore(app).saveBytes("chart.png", "image/png", data).getLong("id")
        inbox.add("agent", ChatUi.pictureText("chart.png", ""), image = JSONObject().put("id", id).put("name", "chart.png").put("size", data.size))
        inbox.add("agent", "Build times this week", image = JSONObject().put("id", id).put("name", "chart.png").put("size", data.size))

        val root = open()

        // The picture stands in for the file announcement; a caption is shown under it.
        assertTrue(texts(root).none { it.startsWith(ChatUi.PICTURE_PREFIX) })
        assertNotNull(text(root, "Build times this week"))
        find(root) { it.contentDescription == "Picture chart.png. Tap to view it full screen" }!!.performClick()
        val viewer = ShadowDialog.getLatestDialog()
        assertTrue(viewer.isShowing)
        find(viewer.window!!.decorView) { it.contentDescription == "Close the picture" }!!.performClick()
        assertFalse(viewer.isShowing)
    }

    @Test
    fun aSentMessageCanBeEditedFromItsMenu() {
        inbox.add("agent", "Which one should go?")
        val sent = inbox.add("user", "Delete the fisrt one").getLong("id")
        inbox.ack(setOf(sent))
        val root = open()
        val input = find(root) { it is EditText } as EditText
        input.setText("half typed")

        // An agent's message has no Edit; your own has.
        text(root, "Which one should go?")!!.performLongClick()
        assertEquals(listOf("Reply", "Copy", "Select text"), listLines())
        text(root, "Delete the fisrt one")!!.performLongClick()
        assertEquals(listOf("Reply", "Copy", "Select text", "Edit"), listLines())
        pick("Edit")

        assertNotNull(text(root, "Editing your message"))
        assertEquals("Delete the fisrt one", input.text.toString())
        assertTrue(input.isFocused)
        assertNotNull(find(root) { it.contentDescription == "Save the edit" })
        assertNull(find(root) { it.contentDescription == "Send message" })

        input.setText("Delete the first one")
        find(root) { it.contentDescription == "Save the edit" }!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        // Corrected in place: no new message, unread again, and what was being typed is back.
        assertEquals(2, inbox.messages().length())
        assertEquals("Delete the first one", inbox.messages().getJSONObject(1).getString("text"))
        assertEquals(1, inbox.pending())
        assertNotNull(text(root, "Delete the first one"))
        assertNull(text(root, "Delete the fisrt one"))
        assertTrue(texts(root).toString(), texts(root).any { it.endsWith(" · Edited · Not read yet") })
        assertNull(text(root, "Editing your message"))
        assertEquals("half typed", input.text.toString())
        assertTrue(input.isFocused)
        assertNotNull(find(root) { it.contentDescription == "Send message" })
        assertEquals("Message edited", org.robolectric.shadows.ShadowToast.getTextOfLatestToast())

        // The cross leaves the message as it was.
        text(root, "Delete the first one")!!.performLongClick()
        pick("Edit")
        input.setText("Something else")
        find(root) { it.contentDescription == "Cancel the edit" }!!.performClick()
        assertEquals("half typed", input.text.toString())
        assertEquals("Delete the first one", inbox.messages().getJSONObject(1).getString("text"))
        assertNull(text(root, "Editing your message"))
    }

    @Test
    fun whatTheAppWroteForYouAndFilesHaveNoEdit() {
        inbox.add("user", "Deleted 3 files, 444 KB freed (delete request 1).", fixed = true)
        val root = open()

        text(root, "Deleted 3 files, 444 KB freed (delete request 1).")!!.performLongClick()
        assertEquals(listOf("Reply", "Copy", "Select text"), listLines())
    }

    @Test
    fun repliesArePlainTextOnThePageUnlessBubblesAreChosen() {
        inbox.add("agent", "Here is the plan")
        inbox.add("user", "Thanks")
        fun bubbleOf(view: View): View {
            var at = view
            while (at !is BoundedColumn) at = at.parent as View
            return at
        }

        var root = open()
        val reply = text(root, "Here is the plan")!!
        assertEquals(Typeface.SERIF, reply.typeface)
        assertNull(bubbleOf(reply).background)
        // The reply may use the whole line; your own message keeps its bubble.
        assertEquals(-1, bubbleOf(reply).layoutParams.width)
        assertNotNull(bubbleOf(text(root, "Thanks")!!).background)

        RuntimeEnvironment.getApplication().getSharedPreferences("settings", 0).edit().putBoolean(ChatUi.KEY_REPLY_BUBBLES, true).commit()
        root = open()
        val boxed = text(root, "Here is the plan")!!
        assertFalse(boxed.typeface == Typeface.SERIF)
        assertNotNull(bubbleOf(boxed).background)
        assertEquals(-2, bubbleOf(boxed).layoutParams.width)
    }

    @Test
    fun tappingTheTaskCardWithTheKeyboardOpenShowsTheSteps() {
        ChatService.agentState = "working"
        ChatService.agentMessage = "Running tests"
        ChatService.agentTasks = AgentTask.parse(
            JSONArray()
                .put(JSONObject().put("text", "Read messages").put("state", "done"))
                .put(JSONObject().put("text", "Run tests").put("state", "active")),
        )
        ChatService.agentStepMs = System.currentTimeMillis() - 6 * 60_000L - 2_000L
        try {
            val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
            shadowOf(Looper.getMainLooper()).idle()
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            // The card says how long the step has been running.
            assertNotNull(text(root, "NOW · 6 MIN"))

            activity.setCompact(true)
            assertNull(text(root, "Read messages"))
            find(root) { it.contentDescription == "Agent working: Run tests" }!!.performClick()
            // The tap asks for the steps; they appear as soon as the keyboard is away.
            activity.setCompact(false)
            assertNotNull(text(root, "Read messages"))
            assertNotNull(text(root, ChatUi.workingHint(6 * 60_000L)))
            assertTrue(RuntimeEnvironment.getApplication().getSharedPreferences("settings", 0).getBoolean("steps_open", false))
        } finally {
            ChatService.agentStepMs = 0L
        }
    }
}
