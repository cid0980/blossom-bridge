package com.cid0980.workspacechat

import android.view.View
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class StatusWidgetTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun draw(summary: ChatUi.WidgetSummary): View = StatusWidget.views(app, summary).apply(app, FrameLayout(app))

    @Before
    fun emptyInbox() {
        TestState.reset(app)
        ChatService.inbox = Inbox(app)
        ChatService.chatVisible = false
        ChatService.chatOpened(app)
    }

    @After
    fun reset() {
        ChatService.url = null
        ChatService.agentState = "idle"
        ChatService.agentMessage = ""
        ChatService.agentTasks = emptyList()
        ChatService.lastAgentSeenMs = 0L
        ChatService.chatOpened(app)
        TestState.reset(app)
    }

    @Test
    fun widgetShowsTheStepTheProgressAndWaitingReplies() {
        val widget = draw(ChatUi.WidgetSummary("Run tests", "1 of 3 steps · 2 new replies", 33, ChatUi.Pose.WORKING))

        assertEquals("Run tests", widget.findViewById<TextView>(R.id.widget_title).text.toString())
        assertEquals("1 of 3 steps · 2 new replies", widget.findViewById<TextView>(R.id.widget_detail).text.toString())
        val progress = widget.findViewById<ProgressBar>(R.id.widget_progress)
        assertEquals(View.VISIBLE, progress.visibility)
        assertEquals(33, progress.progress)
    }

    @Test
    fun widgetHidesTheProgressBarWhenThereIsNoStepList() {
        val widget = draw(ChatUi.WidgetSummary("Agent listening", "Ready for your message", -1, ChatUi.Pose.CALM))

        assertEquals(View.GONE, widget.findViewById<View>(R.id.widget_progress).visibility)
    }

    @Test
    fun widgetReadsTheStatusTheBridgeAlreadyHolds() {
        ChatService.url = null
        assertEquals("Bridge offline", StatusWidget.summary(app).title)

        ChatService.url = "https://example.trycloudflare.com"
        ChatService.lastAgentSeenMs = System.currentTimeMillis()
        ChatService.agentState = "working"
        ChatService.agentTasks = listOf(AgentTask("Read messages", "done"), AgentTask("Run tests", "active"))
        ChatService.notifyReply(app, "Half way there")

        assertEquals(
            ChatUi.WidgetSummary("Run tests", "1 of 2 steps · 1 new reply", 50, ChatUi.Pose.WORKING, ChatUi.AddressState.LIVE),
            StatusWidget.summary(app),
        )
    }

    @Test
    fun widgetSaysWhetherTheAddressIsLiveAndOffersCopyOnlyWithAnAddress() {
        fun drawn(state: ChatUi.AddressState) = draw(ChatUi.WidgetSummary("Agent listening", "Ready for your message", -1, ChatUi.Pose.CALM, state))
        fun word(widget: View) = widget.findViewById<TextView>(R.id.widget_address)

        val live = drawn(ChatUi.AddressState.LIVE)
        assertEquals("Address live", word(live).text.toString())
        assertEquals(app.getColor(R.color.widget_live), word(live).currentTextColor)
        assertEquals("Copy", live.findViewById<TextView>(R.id.widget_copy).text.toString())
        assertEquals("Copy the connection for your agent", live.findViewById<View>(R.id.widget_copy).contentDescription.toString())
        assertEquals(View.VISIBLE, live.findViewById<View>(R.id.widget_copy).visibility)

        val pending = drawn(ChatUi.AddressState.PENDING)
        assertEquals("Not live yet", word(pending).text.toString())
        assertEquals(app.getColor(R.color.widget_wait), word(pending).currentTextColor)
        // An address that is not live yet can already be copied; the copy says that it is not live.
        assertEquals(View.VISIBLE, pending.findViewById<View>(R.id.widget_copy).visibility)

        val standIn = drawn(ChatUi.AddressState.STAND_IN)
        assertEquals("Stand-in live", word(standIn).text.toString())
        assertEquals(View.VISIBLE, standIn.findViewById<View>(R.id.widget_copy).visibility)

        val none = drawn(ChatUi.AddressState.NONE)
        assertEquals("No address", word(none).text.toString())
        assertEquals(app.getColor(R.color.widget_muted), word(none).currentTextColor)
        assertEquals(View.INVISIBLE, none.findViewById<View>(R.id.widget_copy).visibility)
    }

    @Test
    fun widgetFollowsTheChatThatIsOpenAndTheRouteThatAnswers() {
        ChatService.url = "https://example.trycloudflare.com"
        ChatService.addressPending = true
        assertEquals(ChatUi.AddressState.PENDING, StatusWidget.summary(app).address)

        // The second route answers while the main address does not: the bridge is reachable.
        ChatService.url = null
        ChatService.addressPending = false
        ChatService.secondUrl = "https://abc123def.lhr.life"
        val standIn = StatusWidget.summary(app)
        assertEquals(ChatUi.AddressState.STAND_IN, standIn.address)
        assertNotEquals("Bridge offline", standIn.title)
        assertNotEquals(ChatUi.Pose.ASLEEP, standIn.pose)

        // Chat 2's agent is working; Chat 1's is not. The widget shows the chat that is open in the app.
        ChatService.sides[1].lastAgentSeenMs = System.currentTimeMillis()
        ChatService.sides[1].agentState = "working"
        ChatService.sides[1].agentTasks = listOf(AgentTask("Draw the icon", "active"))
        assertNotEquals("Draw the icon", StatusWidget.summary(app).title)
        ChatService.showChat(app, 1)
        assertEquals("Draw the icon", StatusWidget.summary(app).title)
    }

    @Test
    fun everyPoseHasItsOwnPicture() {
        assertEquals(ChatUi.Pose.values().size, ChatUi.Pose.values().map(StatusWidget::poseArt).toSet().size)
    }
}
