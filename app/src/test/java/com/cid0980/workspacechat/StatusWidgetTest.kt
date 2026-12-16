package com.cid0980.workspacechat

import android.view.View
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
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
        app.getSharedPreferences("inbox", 0).edit().clear().commit()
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

        assertEquals(ChatUi.WidgetSummary("Run tests", "1 of 2 steps · 1 new reply", 50, ChatUi.Pose.WORKING), StatusWidget.summary(app))
    }

    @Test
    fun everyPoseHasItsOwnPicture() {
        assertEquals(ChatUi.Pose.values().size, ChatUi.Pose.values().map(StatusWidget::poseArt).toSet().size)
    }
}
