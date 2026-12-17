package com.cid0980.workspacechat

import android.content.Context

/** What the bridge keeps for the whole process, put back the way a fresh install leaves it. */
internal object TestState {
    fun reset(app: Context) {
        for (name in listOf("inbox", "inbox2", "inbox3", "together", "settings")) app.getSharedPreferences(name, 0).edit().clear().commit()
        ChatService.current = 0
        ChatService.agentChat = 0
        for (side in ChatService.sides) {
            side.inbox = null
            side.agentState = "idle"; side.agentMessage = ""; side.agentTasks = emptyList()
            side.agentStepMs = 0L; side.lastAgentSeenMs = 0L
            synchronized(side.unseen) { side.unseen.clear(); side.unseenCount = 0 }
        }
        ChatService.url = null
        ChatService.state = "Stopped"
        ChatService.addressPending = false
        ChatService.addressCheck = "Not checked yet"
        ChatService.secondUrl = null
        ChatService.secondState = "Off"
        ChatService.lastMainSeenMs = 0L
        ChatService.chatVisible = false
        ChatService.guard.unlock()
        ChatService.guard.restarted()
        ActivityLog.shared(app).clear()
    }
}
