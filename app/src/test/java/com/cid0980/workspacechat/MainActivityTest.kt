package com.cid0980.workspacechat

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Looper
import android.text.Spanned
import android.text.style.StyleSpan
import android.util.Base64
import android.view.MotionEvent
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
        // Android lets the bridge run with the screen off, unless a test is about the card that asks for it.
        batteryRestricted(false)
    }

    private fun batteryRestricted(restricted: Boolean) {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.getSystemService(android.os.PowerManager::class.java)).setIgnoringBatteryOptimizations(app.packageName, !restricted)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
    private fun clip() = (RuntimeEnvironment.getApplication().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text.toString()

    /** The drop-down at the top, which says which chat is open. */
    private fun switchOf(root: View, chat: Int) =
        find(root) { it.contentDescription?.toString()?.startsWith("${ChatUi.chatName(chat)} is open.") == true } as ViewGroup?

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
    fun theDropDownAtTheTopLeadsToChat2WithItsOwnMessagesAndItsOwnDraft() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("settings", 0)
        prefs.edit().putString("token", "first-token").putString("token2", "second-token").commit()
        inbox.add("agent", "This belongs to Chat 1")
        val controller = start()
        var root = contentOf(controller)

        assertNotNull(find(root) { it is TextView && it.text.toString().contains("This belongs to Chat 1") })
        // One drop-down says which chat is open. A tap lists them all.
        val switch = switchOf(root, 0)!!
        assertNotNull(text(switch, "Chat 1"))
        assertEquals(emptyList<String>(), listLines())
        (find(root) { it is EditText } as EditText).setText("Half a thought")
        switch.performClick()
        assertEquals(listOf("Chat 1 · open", "Chat 2", "Chat 3", "Together"), listLines())

        pick("Chat 2")

        // Chat 2 is on screen and remembered. Nothing of Chat 1 is in it.
        assertEquals(1, ChatService.current)
        assertEquals(1, prefs.getInt("current_chat", 0))
        root = contentOf(controller)
        assertNotNull(text(switchOf(root, 1)!!, "Chat 2"))
        assertNull(find(root) { it is TextView && it.text.toString().contains("This belongs to Chat 1") })
        assertNotNull(text(root, "A second conversation"))
        assertNotNull(text(root, ChatUi.chatWelcome(1)))
        assertEquals("", (find(root) { it is EditText } as EditText).text.toString())
        assertEquals("Half a thought", prefs.getString("draft", null))

        // Its welcome hands out its own prompt, with its own token.
        text(root, "Copy Chat 2 prompt")!!.performClick()
        val copied = clip()
        assertTrue(copied, copied.contains("This is my current phone chat connection for Chat 2 of the app."))
        assertTrue(copied, copied.contains("You are Agent 2 there."))
        assertTrue(copied, copied.endsWith("URL: https://example.trycloudflare.com\nToken: second-token"))
        assertFalse(copied, copied.contains("first-token"))
        assertEquals("Prompt 2 copied. Paste it in your second Arena chat, then clear the clipboard.", org.robolectric.shadows.ShadowToast.getTextOfLatestToast())

        // What is typed here stays here, and Chat 1 gets back what was typed there.
        (find(root) { it is EditText } as EditText).setText("For the other agent")
        switchOf(root, 1)!!.performClick()
        assertEquals(listOf("Chat 1", "Chat 2 · open", "Chat 3", "Together"), listLines())
        pick("Chat 1")
        root = contentOf(controller)
        assertEquals(0, ChatService.current)
        assertEquals("Half a thought", (find(root) { it is EditText } as EditText).text.toString())
        assertEquals("For the other agent", prefs.getString("draft2", null))
        assertNotNull(find(root) { it is TextView && it.text.toString().contains("This belongs to Chat 1") })
    }

    @Test
    fun holdingTheDropDownPutsTheChatsInACircleAndSlidingToOneOpensIt() {
        val controller = start()
        var root = contentOf(controller)
        val switch = switchOf(root, 0)!!

        assertNull(controller.get().wheel)
        assertTrue(switch.performLongClick())

        // Every chat has a circle, all of them on the screen and none on top of another.
        val wheel = controller.get().wheel!!
        assertEquals(4, wheel.spots.size)
        assertEquals(-1, wheel.picked)
        wheel.spots.forEach { (x, y) ->
            assertTrue("$x", x >= 0f && x <= root.width)
            assertTrue("$y", y >= 0f && y <= root.height)
        }
        // The list that a tap opens is not there as well.
        assertEquals(emptyList<String>(), listLines())

        // The finger slides onto the last circle, which is Together, and lets go there.
        val (x, y) = wheel.spots[ChatUi.TOGETHER]
        assertTrue(wheel.moveTo(x, y))
        assertEquals(ChatUi.TOGETHER, wheel.picked)
        // Away from every circle nothing is chosen.
        wheel.moveTo(-500f, -500f)
        assertEquals(-1, wheel.picked)
        wheel.moveTo(x, y)
        wheel.onPick(wheel.picked)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(ChatUi.TOGETHER, ChatService.current)
        root = contentOf(controller)
        assertNull(controller.get().wheel)
        assertNotNull(switchOf(root, ChatUi.TOGETHER))
        assertNotNull(text(root, "All your agents in one place"))
    }

    @Test
    fun aCircleThatWasLeftOpenClosesWithBackAndChangesNothing() {
        val controller = start()
        val root = contentOf(controller)
        assertTrue(switchOf(root, 0)!!.performLongClick())
        assertNotNull(controller.get().wheel)

        @Suppress("DEPRECATION")
        controller.get().onBackPressed()

        assertNull(controller.get().wheel)
        assertFalse(controller.get().isFinishing)
        assertEquals(0, ChatService.current)
    }

    @Test
    fun togetherShowsEachAgentByNameAndHandsOutAPromptForEveryArenaChat() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("settings", 0)
        prefs.edit().putString("token", "first-token").putString("token2", "second-token").putString("token3", "third-token").commit()
        ChatService.showChat(app, ChatUi.TOGETHER)
        val room = ChatService.sharedInbox(app, ChatUi.TOGETHER)
        val controller = start()
        val root = contentOf(controller)

        // Empty, it says what it is for and hands out one prompt for each Arena chat.
        assertNotNull(text(root, "All your agents in one place"))
        assertNotNull(text(root, ChatUi.TOGETHER_WELCOME))
        assertEquals(
            listOf("Copy prompt 1", "Paste it in your first Arena chat", "Copy prompt 2", "Paste it in your second Arena chat", "Copy prompt 3", "Paste it in your third Arena chat"),
            texts(root).filter { it.startsWith("Copy prompt") || it.startsWith("Paste it in") },
        )
        text(root, "Copy prompt 3")!!.performClick()
        val copied = clip()
        assertTrue(copied, copied.contains("for Chat 3 of the app"))
        assertTrue(copied, copied.contains("You are Agent 3 there."))
        assertTrue(copied, copied.endsWith("URL: https://example.trycloudflare.com\nToken: third-token"))
        assertEquals("Prompt 3 copied. Paste it in your third Arena chat, then clear the clipboard.", org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
        text(root, "Copy prompt 1")!!.performClick()
        assertTrue(clip(), clip().endsWith("Token: first-token"))
        assertTrue(clip(), clip().contains("You are Agent 1 there."))

        // What you write here goes to Together and to no private chat.
        assertEquals("Write to all your agents", (find(root) { it is EditText } as EditText).hint.toString())
        (find(root) { it is EditText } as EditText).setText("Which of you is right?")
        find(root) { it.contentDescription == "Send message" }!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, inbox.messages().length())
        val asked = room.messages().getJSONObject(0)
        assertEquals("Which of you is right?", asked.getString("text"))
        assertNotNull(find(root) { it is TextView && it.text.toString().endsWith(" · Not read yet") })

        // Each answer carries the name of the agent that wrote it, and your message says who has read it.
        room.add("agent", "The first plan.", agent = 1)
        room.add("agent", "No, the second.", agent = 2)
        room.ackFor(2, setOf(asked.getLong("id")))
        pass(3000)
        assertEquals(listOf("Agent 1", "Agent 2"), texts(root).filter { it.startsWith("Agent ") && it.length == 7 })
        assertNotNull(text(root, "The first plan."))
        assertNotNull(text(root, "No, the second."))
        assertNotNull(find(root) { it is TextView && it.text.toString().endsWith(" · Read by Agent 2") })

        // The line under the title says which agents are around right now.
        ChatService.sides[0].lastAgentSeenMs = 0L
        ChatService.sides[1].lastAgentSeenMs = System.currentTimeMillis()
        ChatService.sides[2].lastAgentSeenMs = System.currentTimeMillis()
        pass(2000)
        assertNotNull(text(root, "Agents 2 and 3 here"))
        // The steps of one agent stay in its own chat.
        ChatService.agentChat = 1
        ChatService.sides[1].agentState = "working"
        ChatService.sides[1].agentTasks = AgentTask.parse(JSONArray("""[{"text":"Private step","state":"active"}]"""))
        pass(2000)
        assertNull(find(root) { it is TextView && it.text.toString().contains("Private step") })
    }

    @Test
    fun optionalSenderNamesShowForEveryMessageAndTogetherProgressStaysOnPhone() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("settings", 0).edit().putBoolean(ChatUi.KEY_SENDER_LABELS, true)
            .putBoolean("steps_open", false).commit()
        ChatService.showChat(app, ChatUi.TOGETHER)
        val room = ChatService.sharedInbox(app, ChatUi.TOGETHER)
        room.add("user", "Hello from the phone")
        room.add("agent", "First line", agent = 2)
        room.add("agent", "Second line", agent = 2)
        ChatService.sides[0].lastAgentSeenMs = 0L
        ChatService.sides[1].lastAgentSeenMs = System.currentTimeMillis()
        ChatService.sides[1].agentState = "working"
        ChatService.sides[1].agentTasks = listOf(AgentTask("Checking the build", "active"))
        val root = open()
        assertNotNull(text(root, "[You] You"))
        assertEquals(2, texts(root).count { it == "[A2] Agent 2" })
        val progress = described(root, "Agents: 1 active. Show progress")
        assertNotNull(progress)
        assertTrue(progress!!.minimumHeight >= (root.resources.displayMetrics.density * 48 + .5f).toInt())
        progress.performClick()
        assertNotNull(find(root) { it is TextView && it.text.toString().startsWith("Agent 2 · Working · Checking the build · last seen") })
    }

    @Test
    fun primaryComposerControlsHaveFortyEightDpTargets() {
        val root = open()
        val target = (root.resources.displayMetrics.density * 48 + .5f).toInt()
        for (description in listOf("Menu", "Attach a file or mark urgent", "Send message")) {
            val control = find(root) { it.contentDescription == description }!!
            assertTrue(description, control.layoutParams.width >= target)
            assertTrue(description, control.layoutParams.height >= target)
        }
        assertTrue((find(root) { it is EditText } as EditText).minHeight >= target)
    }

    @Test
    fun savedPromptPanelsOfferThemedEmptyStateAndEditor() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("saved_prompts", Context.MODE_PRIVATE).edit().clear().commit()
        val root = open()
        text(root, "Saved prompts")!!.performClick()
        var dialog = ShadowDialog.getLatestDialog().window!!.decorView
        assertNotNull(text(dialog, "No saved prompts yet. Add one to use it in any chat."))
        text(dialog, "+ New prompt")!!.performClick()
        dialog = ShadowDialog.getLatestDialog().window!!.decorView
        assertNotNull(text(dialog, "New prompt"))
        assertNotNull(text(dialog, "Save prompt"))
    }

    @Test
    fun savedPromptIsInsertedWithoutSendingOrErasingTheDraft() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("saved_prompts", Context.MODE_PRIVATE).edit().clear().commit()
        val store = SavedPrompts(app)
        assertTrue(store.save(listOf(SavedPrompts.Prompt("Status", "What next?"))))
        val root = open()
        val input = find(root) { it is EditText && it.hint?.toString()?.contains("Reply to your agent") == true } as EditText
        input.setText("Draft: ")
        input.setSelection(input.length())
        text(root, "Saved prompts")!!.performClick()
        val dialog = ShadowDialog.getLatestDialog().window!!.decorView
        assertNotNull(text(dialog, "Status"))
        text(dialog, "Use")!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(input.text.toString().contains("Draft:"))
        assertTrue(input.text.toString().contains("What next?"))
        app.getSharedPreferences("saved_prompts", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun privateChatsUseTheirOwnApprovedHeaderAndTogetherKeepsItsOwn() {
        assertEquals(R.drawable.character_header_chat1, bannerForChat(0))
        assertEquals(R.drawable.character_header_chat2, bannerForChat(1))
        assertEquals(R.drawable.character_header_chat3, bannerForChat(2))
        assertEquals(R.drawable.character_banner, bannerForChat(ChatUi.TOGETHER))
        assertEquals(R.drawable.character_avatar_chat1, headerPortraitForChat(0))
        assertEquals(R.drawable.character_avatar_chat2, headerPortraitForChat(1))
        assertEquals(R.drawable.character_avatar_chat3, headerPortraitForChat(2))
        assertEquals(R.drawable.workspace_avatar, headerPortraitForChat(ChatUi.TOGETHER))
    }

    @Test
    fun firstNewReplyUsesASeparateExplicitTogetherCursor() {
        val app = RuntimeEnvironment.getApplication()
        val room = ChatService.sharedInbox(app, ChatUi.TOGETHER)
        val first = room.add("agent", "Already caught up", agent = 1).getLong("id")
        val key = ChatUi.chatKey("caught_up_reply", ChatUi.TOGETHER)
        app.getSharedPreferences("settings", 0).edit().putLong(key, first).commit()
        val second = room.add("agent", "A newer reply", agent = 2).getLong("id")
        ChatService.showChat(app, ChatUi.TOGETHER)
        val root = open()
        assertNotNull(text(root, "First new reply"))
        val touchTarget = (root.resources.displayMetrics.density * 48 + .5f).toInt()
        assertTrue(text(root, "First new reply")!!.minHeight >= touchTarget)
        assertTrue(text(root, "Mark caught up")!!.minHeight >= touchTarget)
        assertEquals(first, app.getSharedPreferences("settings", 0).getLong(key, -1L))
        text(root, "First new reply")!!.performClick()
        assertEquals(first, app.getSharedPreferences("settings", 0).getLong(key, -1L))
        text(root, "Mark caught up")!!.performClick()
        assertEquals(second, app.getSharedPreferences("settings", 0).getLong(key, -1L))
        assertNull(text(root, "First new reply"))
    }

    @Test
    fun privateChatsDoNotShowTheTogetherReadingControls() {
        val app = RuntimeEnvironment.getApplication()
        for (chat in 0 until ChatUi.CHATS) {
            val box = ChatService.sharedInbox(app, chat)
            val old = box.add("agent", "Earlier private reply $chat").getLong("id")
            app.getSharedPreferences("settings", 0).edit().putLong(ChatUi.chatKey("caught_up_reply", chat), old).commit()
            box.add("agent", "New private reply $chat")
            ChatService.showChat(app, chat)
            val root = open()
            assertNull(text(root, "First new reply"))
            assertNull(text(root, "Mark caught up"))
        }
    }

    @Test
    fun unopenedTogetherKeepsRepliesArrivingAfterInitialCursorSnapshot() {
        val app = RuntimeEnvironment.getApplication()
        val room = ChatService.sharedInbox(app, ChatUi.TOGETHER)
        val old = room.add("agent", "Earlier reply", agent = 1).getLong("id")
        open() // Initializes all chat baselines, not just the visible chat.
        val newer = room.add("agent", "New while another chat is open", agent = 2).getLong("id")
        ChatService.showChat(app, ChatUi.TOGETHER)
        val togetherRoot = open()
        val key = ChatUi.chatKey("caught_up_reply", ChatUi.TOGETHER)
        assertNotNull(text(togetherRoot, "First new reply"))
        assertEquals(old, app.getSharedPreferences("settings", 0).getLong(key, -1L))
        text(togetherRoot, "Mark caught up")!!.performClick()
        assertEquals(newer, app.getSharedPreferences("settings", 0).getLong(key, -1L))
    }

    @Test
    fun aNewReplyWritesItselfOutWordAfterWordAndATapShowsTheRest() {
        inbox.add("agent", "This one was here before.")
        val controller = start()
        val root = contentOf(controller)
        // What was there when the chat was opened stands as it is.
        assertNotNull(text(root, "This one was here before."))

        val words = (1..150).joinToString(" ") { "word$it" }
        inbox.add("agent", words)
        pass(1000)

        val reply = find(root) { it is TextView && it.text.toString().startsWith("word1 ") } as TextView
        val begun = reply.text.toString()
        assertTrue(begun, begun.length < words.length)
        assertTrue(begun, words.startsWith(begun))
        // Whole words only.
        assertEquals(' ', words[begun.length])
        pass(200)
        val more = reply.text.toString()
        assertTrue(more, more.length > begun.length && more.length < words.length && words.startsWith(more))
        assertEquals(' ', words[more.length])
        // The reply before it was not touched.
        assertNotNull(text(root, "This one was here before."))

        // A tap on the reply shows the rest at once.
        val box = Rect()
        assertTrue(reply.getGlobalVisibleRect(box))
        controller.get().dispatchTouchEvent(MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, box.exactCenterX(), box.exactCenterY(), 0))
        assertEquals(words, reply.text.toString())
        pass(500)
        assertEquals(words, reply.text.toString())
    }

    @Test
    fun aReplyWithSeveralPartsWritesThemOutOneAfterTheOther() {
        val controller = start()
        val root = contentOf(controller)
        val first = (1..60).joinToString(" ") { "alpha$it" }
        val code = (1..30).joinToString(" ") { "run$it" }
        val last = (1..60).joinToString(" ") { "omega$it" }

        inbox.add("agent", "$first\n\n```\n$code\n```\n\n$last")
        pass(1000)

        // The first part is under way; what comes after it is not on the page yet.
        assertNotNull(find(root) { it is TextView && it.text.toString().startsWith("alpha1 ") })
        assertNull(find(root) { it is TextView && it.text.toString().contains("run1") })
        assertNull(find(root) { it is TextView && it.text.toString().contains("omega1") })

        // Left alone it finishes by itself, in a few seconds whatever its length.
        pass(6000)
        assertNotNull(text(root, first))
        assertNotNull(text(root, code))
        assertNotNull(text(root, last))
        // Leaving the screen never leaves half a reply behind.
        inbox.add("agent", first.replace("alpha", "beta"))
        pass(1000)
        assertNull(text(root, first.replace("alpha", "beta")))
        controller.pause()
        assertNotNull(text(root, first.replace("alpha", "beta")))
    }

    @Test
    fun aLongReplyThatWritesItselfOutGetsItsShowMoreWhenTheFoldIsFull() {
        val controller = start()
        val root = contentOf(controller)
        val log = (1..40).joinToString("\n") { "Line $it of a long build log" }

        inbox.add("agent", log)
        pass(1000)

        // Nothing to unfold while the first lines are still being written.
        val reply = find(root) { it is TextView && it.text.toString().startsWith("Line 1 of") } as TextView
        assertTrue(reply.text.length < log.length)
        assertNull(text(root, "Show more"))

        // Written or not, what is below the fold is there once the fold is full, behind "Show more".
        pass(6000)
        assertEquals(log, reply.text.toString())
        assertEquals(1, texts(root).count { it == "Show more" })
        text(root, "Show more")!!.performClick()
        assertNull(text(root, "Show more"))
        assertNotNull(text(root, "Show less"))
    }

    @Test
    fun withTheSwitchOffInSettingsANewReplyIsThereAllAtOnce() {
        RuntimeEnvironment.getApplication().getSharedPreferences("settings", 0).edit().putBoolean(ChatUi.KEY_TYPE_OUT, false).commit()
        val controller = start()
        val root = contentOf(controller)
        val words = (1..150).joinToString(" ") { "word$it" }

        inbox.add("agent", words)
        pass(900)

        assertNotNull(text(root, words))
    }

    @Test
    fun aCardAsksForBatteryUseWhileAndroidMayPauseTheBridge() {
        val app = RuntimeEnvironment.getApplication()
        batteryRestricted(true)
        val controller = start()
        var root = contentOf(controller)

        assertNotNull(text(root, Battery.CARD_TITLE))
        assertNotNull(text(root, Battery.CARD_DETAIL))
        text(root, Battery.CARD_BUTTON)!!.performClick()
        val asked = shadowOf(app).nextStartedActivity
        assertEquals(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, asked.action)
        assertEquals("package:${app.packageName}", asked.dataString)

        // Allowed on Android's screen, the card is gone when the chat comes back.
        controller.pause()
        batteryRestricted(false)
        controller.resume()
        pass(1000)
        assertNull(text(root, Battery.CARD_TITLE))

        // Closed, it stays closed, also the next time the app is opened.
        batteryRestricted(true)
        controller.pause().resume()
        pass(1000)
        find(root) { it.contentDescription == "Hide this card" }!!.performClick()
        assertNull(text(root, Battery.CARD_TITLE))
        assertTrue(app.getSharedPreferences("settings", 0).getBoolean(Battery.KEY_CARD_HIDDEN, false))
        root = open()
        assertNull(text(root, Battery.CARD_TITLE))
    }

    @Test
    fun aNewAddressAndAStoppedBridgeComeBeforeTheBatteryCard() {
        batteryRestricted(true)
        ChatService.url = null
        ChatService.state = "Stopped"

        val root = open()

        // A bridge that is off has nothing Android could pause.
        assertNull(text(root, Battery.CARD_TITLE))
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
    fun aDotOnTheDropDownSaysAnotherChatHasNewReplies() {
        val app = RuntimeEnvironment.getApplication()
        val controller = start()
        var root = contentOf(controller)
        val switch = switchOf(root, 0)!!
        assertEquals(View.GONE, switch.getChildAt(1).visibility)

        ChatService.notifyReply(app, "Chat 2 is done.", emptyList(), 1)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))

        assertEquals(View.VISIBLE, switch.getChildAt(1).visibility)
        assertEquals("Chat 1 is open. Tap for the other chats, or hold and slide to one. New replies in Chat 2", switch.contentDescription.toString())
        // The list says which chat it is.
        switch.performClick()
        assertEquals(listOf("Chat 1 · open", "Chat 2 · new reply", "Chat 3", "Together"), listLines())

        // Opening that chat is what clears it.
        pick("Chat 2 · new reply")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        root = contentOf(controller)
        assertEquals(0, ChatService.sides[1].unseenCount)
        assertEquals(View.GONE, switchOf(root, 1)!!.getChildAt(1).visibility)
    }

    @Test
    fun aNotificationOpensTheChatItIsAbout() {
        val app = RuntimeEnvironment.getApplication()
        val controller = start(Intent(app, MainActivity::class.java).putExtra(ChatService.EXTRA_CHAT, 1))

        assertEquals(1, ChatService.current)
        assertNotNull(switchOf(contentOf(controller), 1))
        // It is used once: turning the phone must not jump back to that chat later.
        assertFalse(controller.get().intent.hasExtra(ChatService.EXTRA_CHAT))

        // The app is already open on Chat 2 when a notification of Chat 1 is tapped.
        controller.newIntent(Intent(app, MainActivity::class.java).putExtra(ChatService.EXTRA_CHAT, 0))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, ChatService.current)
        assertNotNull(switchOf(contentOf(controller), 0))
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
        assertTrue(texts(root).any { it.endsWith("Read by agent") })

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

        assertNotNull(text(root, "No recent agent contact"))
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
        assertTrue(texts(root).toString(), texts(root).any { it.endsWith(" · Edited after earlier version was read · Not read yet") })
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
