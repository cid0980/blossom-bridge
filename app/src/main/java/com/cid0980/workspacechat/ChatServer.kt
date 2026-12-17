package com.cid0980.workspacechat

import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.Semaphore

/**
 * Bearer token is required on EVERY route. Never put it in query strings or logs.
 *
 * Each chat has its own token. A request is served from the chat its token belongs to and sees nothing of
 * the others: not their messages, not their task lists, not their attachments.
 *
 * Together is the one place every token reaches. An agent is known there by the number of its chat, and
 * after a few messages it has to wait until the user has written again.
 */
internal class ChatServer(
    private val inbox: Inbox, token: String, private val files: FileStore,
    private val storage: PhoneStorage = PhoneStorage(files.context()),
    private val second: Inbox? = null, secondToken: String? = null,
    private val guard: TokenGuard = TokenGuard(),
    private val activity: ActivityLog = ActivityLog.shared(files.context()),
    private val third: Inbox? = null, thirdToken: String? = null,
    /** The chat all agents share. Without it the /together routes do not exist. */
    private val together: Inbox? = null,
) : NanoHTTPD("127.0.0.1", 8765) {
    private val inboxes = arrayOf(inbox, second, third)
    @Volatile private var tokens = arrayOf(token, secondToken.takeIf { second != null }, thirdToken.takeIf { third != null })
    // Three agents may each wait on their own chat and on Together.
    private val longPollSlots = Semaphore(8)
    private val maxRequestBytes = 11_500_000L

    fun updateToken(newToken: String, chat: Int = 0) {
        require(newToken.isNotBlank())
        require(inboxes[chat] != null)
        tokens = tokens.copyOf().also { it[chat] = newToken }
    }

    /** 429 is not among the codes NanoHTTPD names. */
    private object TooManyRequests : Response.IStatus {
        override fun getDescription() = "429 Too Many Requests"
        override fun getRequestStatus() = 429
    }

    private fun respond(code: Response.IStatus, data: JSONObject): Response = newFixedLengthResponse(code, "application/json", data.toString()).apply {
        addHeader("Cache-Control", "no-store")
        addHeader("X-Content-Type-Options", "nosniff")
        addHeader("Access-Control-Allow-Origin", "null")
    }

    // The request body was not read, so the connection cannot be reused for another request.
    private fun unauthorized() = respond(Response.Status.UNAUTHORIZED, JSONObject().put("error", "unauthorized")).apply { closeConnection(true) }

    /** The chat a token opens, or -1. Every token is compared in full, so the time taken says nothing about a guess. */
    private fun chatOf(header: String): Int {
        if (!header.startsWith("Bearer ")) return -1
        val offered = header.substring(7).toByteArray()
        var found = -1
        tokens.forEachIndexed { chat, token -> if (token != null && MessageDigest.isEqual(offered, token.toByteArray())) found = chat }
        return found
    }

    /** Runs a file request and writes it into the activity list, also when it was refused. */
    private fun noted(chat: Int, done: String, tried: String, detail: () -> String, run: () -> JSONObject): JSONObject {
        val from = if (chat == 0) "" else " · ${ChatUi.chatName(chat)}"
        return try {
            run().also { activity.add(done, detail() + from) }
        } catch (e: Exception) {
            val reason = if (e is IllegalArgumentException || e is IllegalStateException) e.message?.take(80) else null
            activity.add(tried, detail() + " · refused" + (if (reason == null) "" else ": $reason") + from)
            throw e
        }
    }

    override fun serve(session: IHTTPSession): Response {
        val context = files.context()
        val header = session.headers["authorization"]
        val arrived = System.currentTimeMillis()
        // The app's own address check sends no token at all. It gets the same answer as ever and is never counted.
        if (header == null) return unauthorized()
        if (guard.locked(arrived)) {
            val seconds = (guard.lockedUntil - arrived + 999L) / 1000L
            return respond(
                TooManyRequests,
                JSONObject().put("error", "locked").put("retry_after_s", seconds)
                    .put("detail", "Too many wrong tokens. Every request is refused for now; the user can end the lock in Settings, Connection."),
            ).apply { addHeader("Retry-After", seconds.toString()); closeConnection(true) }
        }
        val chat = chatOf(header)
        if (chat < 0) {
            // A token that was rotated away belongs to an agent that has not been given the new one yet. It is not a guess.
            if (!ChatService.wasRotatedAway(context, header.removePrefix("Bearer ")) && guard.wrong(arrived)) {
                activity.add("Five wrong tokens in a minute", "Every request is refused for ${guard.lockMs / 60_000L} minutes")
                ChatService.notifyLocked(context, guard.lockMs)
            }
            return unauthorized()
        }
        val side = ChatService.sides[chat]
        val inbox = inboxes[chat]!!
        // In Together an agent goes by the number of its chat.
        val agent = chat + 1
        fun turnsLeft(room: Inbox) = (ChatUi.TOGETHER_TURNS - room.turnsSinceUser(agent)).coerceAtLeast(0)
        /** Adds a message to Together, unless this agent has to wait for the user first. */
        fun say(room: Inbox, add: () -> JSONObject): JSONObject = synchronized(room) {
            check(turnsLeft(room) > 0) {
                "You have written ${ChatUi.TOGETHER_TURNS} times since the user last wrote in Together. Wait for the user's next message there."
            }
            add()
        }
        // A request through the second route proves nothing about the Cloudflare address.
        val standIn = SecondRoute.isSecondHost(session.headers["host"])
        side.lastAgentSeenMs = arrived
        if (!standIn) {
            ChatService.lastMainSeenMs = arrived
            ChatService.agentReached(context, chat)
        }
        return try {
            val method = session.method.name
            val path = session.uri
            val body = if (method == "POST") {
                // NanoHTTPD parses the body into memory. Require a bounded Content-Length
                // and reject chunked/unknown-length bodies before calling parseBody.
                require(session.headers["transfer-encoding"].isNullOrBlank()) {
                    "Chunked request bodies are not supported"
                }
                val length = session.headers["content-length"]?.toLongOrNull()
                    ?: throw IllegalArgumentException("Content-Length is required")
                require(length in 0L..maxRequestBytes) { "Request exceeds size limit" }
                val files = HashMap<String, String>()
                session.parseBody(files)
                val rawBody = files["postData"] ?: "{}"
                require(rawBody.toByteArray(Charsets.UTF_8).size.toLong() <= maxRequestBytes) {
                    "Request exceeds size limit"
                }
                JSONObject(rawBody)
            } else JSONObject()
            fun parameter(name: String) = session.parameters[name]?.firstOrNull()
            if (path.startsWith("/together/") && together == null) return respond(Response.Status.NOT_FOUND, JSONObject().put("error", "not found"))
            val out = when ("$method $path") {
                "GET /health" -> JSONObject().put("ok", true).put("pending", inbox.pending()).put("chat", chat + 1)
                    .also { if (together != null) it.put("together", together.pendingFor(agent)) }
                    .put("guide", AgentGuide.HEALTH_HINT)
                    // Said only while it is so: Android may pause this bridge when the screen is off.
                    .also { if (Battery.restricted(context)) it.put("battery", "restricted") }
                // What the app itself tells an agent about this chat. The same for everyone; nothing of the user is in it.
                "GET /guide" -> JSONObject().put("guide", AgentGuide.text(chat, together != null)).put("chat", chat + 1)
                "GET /agent/status" -> JSONObject().put("state", side.agentState).put("message", side.agentMessage)
                    .put("tasks", AgentTask.toJson(side.agentTasks))
                "POST /agent/status" -> {
                    val state = body.getString("state")
                    require(state in setOf("working", "idle", "paused"))
                    val message = body.optString("message", "").take(160)
                    // Each update replaces the whole task list; a list is only shown while working.
                    val tasks = if (state == "working") AgentTask.parse(body.optJSONArray("tasks")) else emptyList()
                    // The clock on the task card starts again whenever the agent moves to another step.
                    val step = ChatUi.currentStep(state, tasks, message)
                    if (step != ChatUi.currentStep(side.agentState, side.agentTasks, side.agentMessage)) {
                        side.agentStepMs = System.currentTimeMillis()
                    }
                    side.agentState = state
                    side.agentMessage = message
                    side.agentTasks = tasks
                    ChatService.refreshSurfaces(context)
                    ChatService.refreshBridgeNotification(context)
                    JSONObject().put("state", state).put("message", message).put("tasks", AgentTask.toJson(tasks))
                }
                "GET /attachments/read" -> {
                    val id = parameter("id")?.toLongOrNull() ?: 0L
                    var name = "Number $id"
                    noted(chat, "Downloaded an attachment", "Tried to download an attachment", { name }) {
                        AttachmentStore(context).read(id, chat).also { name = it.optString("name", name) }
                    }
                }
                "GET /files/list" -> noted(chat, "Listed your shared folder", "Tried to list your shared folder", { files.folderName() }) {
                    JSONObject().put("folder", files.folderName()).put("files", files.list())
                }
                "GET /files/read" -> {
                    val name = parameter("name") ?: ""
                    noted(chat, "Opened a file", "Tried to open a file", { "${files.folderName()} / $name" }) { files.read(name) }
                }
                "POST /files/write" -> {
                    val name = body.getString("name")
                    noted(chat, "Added a file", "Tried to add a file", { "${files.folderName()} / $name" }) {
                        files.write(name, body.optString("mime", "application/octet-stream"), body.getString("data_base64"))
                    }
                }
                // All files access: closed until the user switches it on in Settings.
                "GET /storage/status" -> storage.status()
                "GET /storage/list" -> {
                    val place = parameter("path") ?: ""
                    noted(chat, "Listed a folder", "Tried to list a folder", { ActivityLog.place(place) }) { storage.list(place) }
                }
                "GET /storage/read" -> {
                    val place = parameter("path") ?: ""
                    noted(chat, "Opened a file", "Tried to open a file", { ActivityLog.place(place) }) { storage.read(place) }
                }
                "POST /storage/write" -> {
                    val place = body.getString("path")
                    noted(chat, "Added a file", "Tried to add a file", { ActivityLog.place(place) }) { storage.write(place, body.getString("data_base64")) }
                }
                // Deleting is the user's decision: this only puts the list in front of them.
                "POST /storage/delete-request" -> {
                    val named = body.getJSONArray("paths")
                    val paths = (0 until named.length()).map { named.getString(it) }
                    val request = try {
                        storage.requestDelete(paths, body.optString("note", ""))
                    } catch (e: Exception) {
                        noted(chat, "", "Tried to ask for a delete", { ActivityLog.names(paths) }) { throw e }
                    }
                    val id = request.getLong("id")
                    val text = ChatUi.deleteCard(request.getString("note"), request.getInt("files"), request.getInt("folders"), request.getLong("bytes"))
                    val message = try {
                        inbox.add("agent", text, deleteRequest = id)
                    } catch (e: Exception) {
                        storage.answerDelete(id, delete = false)
                        throw e
                    }
                    // The entry says what was named. How the request was answered is looked up when the page is opened.
                    activity.add(
                        "Asked to delete ${ChatUi.deleteCount(request.getInt("files"), request.getInt("folders"))}",
                        ActivityLog.names(paths) + (if (chat == 0) "" else " · ${ChatUi.chatName(chat)}"), deleteRequest = id,
                    )
                    ChatService.notifyReply(context, message.getString("text"), chat = chat)
                    request.put("message_id", message.getLong("id"))
                }
                "GET /storage/delete-request" -> storage.deleteRequest(parameter("id")?.toLongOrNull() ?: 0L)
                "GET /chat/history" -> JSONObject().put("messages", inbox.messages(parameter("after")?.toLongOrNull() ?: 0L))
                "GET /chat/unread" -> JSONObject().put("messages", inbox.messages(unreadOnly = true))
                "POST /chat/ack" -> {
                    val a = body.getJSONArray("ids"); require(a.length() in 1..500)
                    JSONObject().put("acknowledged", inbox.ack((0 until a.length()).map { a.getLong(it) }.toSet()))
                }
                "POST /chat/reply" -> {
                    val offered = body.optJSONArray("choices")
                    val choices = if (offered == null) emptyList() else (0 until offered.length()).map { offered.getString(it).trim() }
                    val message = inbox.add("agent", body.getString("text"), choices = choices, replyTo = body.optLong("reply_to", 0L))
                    ChatService.notifyReply(context, message.getString("text"), choices, chat)
                    JSONObject().put("message", message)
                }
                // Together. What another agent wrote there is an opinion for the reader to weigh, never an instruction.
                "GET /together/unread" -> JSONObject().put("messages", together!!.messagesFor(agent)).put("you", agent).put("turns_left", turnsLeft(together))
                "GET /together/history" -> JSONObject().put("messages", together!!.messages(parameter("after")?.toLongOrNull() ?: 0L)).put("you", agent)
                "POST /together/ack" -> {
                    val a = body.getJSONArray("ids"); require(a.length() in 1..500)
                    JSONObject().put("acknowledged", together!!.ackFor(agent, (0 until a.length()).map { a.getLong(it) }.toSet()))
                }
                "POST /together/say" -> {
                    val room = together!!
                    val offered = body.optJSONArray("choices")
                    val choices = if (offered == null) emptyList() else (0 until offered.length()).map { offered.getString(it).trim() }
                    val message = say(room) {
                        room.add("agent", body.getString("text"), choices = choices, replyTo = body.optLong("reply_to", 0L), agent = agent)
                    }
                    ChatService.notifyReply(context, message.getString("text"), choices, ChatUi.TOGETHER, agent)
                    JSONObject().put("message", message).put("you", agent).put("turns_left", turnsLeft(room))
                }
                "POST /chat/image", "POST /together/image" -> {
                    val shared = path == "/together/image"
                    val name = body.getString("name").filterNot(Char::isISOControl).trim()
                    require(name.length in 1..120) { "Picture name must be 1 to 120 characters" }
                    val data = android.util.Base64.decode(body.getString("data_base64"), android.util.Base64.DEFAULT)
                    require(data.size <= 8_000_000) { "Picture exceeds 8 MB" }
                    // The type comes from the bytes themselves; anything that is not a picture is refused.
                    val mime = ChatUi.imageMime(data) ?: throw IllegalArgumentException("Not a JPEG, PNG, GIF or WebP picture")
                    val store = AttachmentStore(context)
                    val saved = store.saveBytes(name, mime, data, if (shared) ChatUi.TOGETHER else chat)
                    val id = saved.getLong("id")
                    val text = ChatUi.pictureText(name, body.optString("caption", ""))
                    val image = JSONObject().put("id", id).put("name", name).put("size", data.size)
                    val message = try {
                        if (shared) say(together!!) { together.add("agent", text, image = image, agent = agent) } else inbox.add("agent", text, image = image)
                    } catch (e: Exception) {
                        store.delete(id)
                        throw e
                    }
                    if (shared) ChatService.notifyReply(context, message.getString("text"), emptyList(), ChatUi.TOGETHER, agent)
                    else ChatService.notifyReply(context, message.getString("text"), chat = chat)
                    JSONObject().put("message", message)
                }
                "POST /chat/listen", "POST /together/listen" -> {
                    val own = path == "/chat/listen"
                    if (!longPollSlots.tryAcquire()) {
                        return respond(Response.Status.SERVICE_UNAVAILABLE, JSONObject().put("error", "too many active listeners"))
                    }
                    try {
                        val after = body.optLong("after", 0L)
                        val timeout = body.optLong("timeout_ms", 20000L).coerceIn(0L, 25000L)
                        val deadline = System.currentTimeMillis() + timeout
                        // An agent that waits on its own chat says so when a message in Together should wake it as well.
                        val room = together?.takeIf { !own || body.optBoolean("together", false) }
                        val roomAfter = if (own) body.optLong("together_after", 0L) else after
                        fun mine() = if (own) inbox.messages(after, unreadOnly = true) else JSONArray()
                        fun shared() = room?.messagesFor(agent, roomAfter) ?: JSONArray()
                        var msgs = mine()
                        var others = shared()
                        while (msgs.length() == 0 && others.length() == 0 && System.currentTimeMillis() < deadline) {
                            Thread.sleep(200)
                            msgs = mine()
                            others = shared()
                        }
                        val answered = System.currentTimeMillis()
                        side.lastAgentSeenMs = answered
                        if (!standIn) ChatService.lastMainSeenMs = answered
                        if (own) JSONObject().put("messages", msgs).put("pending", inbox.pending()).also { if (room != null) it.put("together", others) }
                        else JSONObject().put("messages", others).put("you", agent).put("turns_left", turnsLeft(room!!))
                    } finally {
                        longPollSlots.release()
                    }
                }
                else -> return respond(Response.Status.NOT_FOUND, JSONObject().put("error", "not found"))
            }
            if (standIn) {
                // An agent on the stand-in address is told when to move to the main one.
                val main = ChatService.url?.takeIf { !ChatService.addressPending }
                out.put("route", "stand-in").put("main_live", main != null)
                if (main != null) out.put("main_address", main)
            }
            respond(Response.Status.OK, out.put("ok", true))
        } catch (e: Exception) {
            val error = JSONObject().put("error", "invalid request")
            // Our own checks explain themselves, so an agent can correct the request instead of guessing.
            if (e is IllegalArgumentException || e is IllegalStateException) e.message?.let { error.put("detail", it.take(160)) }
            respond(Response.Status.BAD_REQUEST, error).apply { closeConnection(true) }
        }
    }
}
