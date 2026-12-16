package com.cid0980.workspacechat

import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject
import java.util.concurrent.Semaphore

/** Bearer token is required on EVERY route. Never put it in query strings or logs. */
class ChatServer(
    private val inbox: Inbox, token: String, private val files: FileStore,
    private val storage: PhoneStorage = PhoneStorage(files.context()),
) : NanoHTTPD("127.0.0.1", 8765) {
    @Volatile private var token = token
    private val longPollSlots = Semaphore(4)
    private val maxRequestBytes = 11_500_000L

    fun updateToken(newToken: String) {
        require(newToken.isNotBlank())
        token = newToken
    }

    private fun respond(code: Response.Status, data: JSONObject): Response = newFixedLengthResponse(code, "application/json", data.toString()).apply {
        addHeader("Cache-Control", "no-store")
        addHeader("X-Content-Type-Options", "nosniff")
        addHeader("Access-Control-Allow-Origin", "null")
    }
    override fun serve(session: IHTTPSession): Response {
        if (session.headers["authorization"] != "Bearer $token")
            // The request body was not read, so the connection cannot be reused for another request.
            return respond(Response.Status.UNAUTHORIZED, JSONObject().put("error", "unauthorized")).apply { closeConnection(true) }
        ChatService.lastAgentSeenMs = System.currentTimeMillis()
        ChatService.agentReached(files.context())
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
            val out = when ("$method $path") {
                "GET /health" -> JSONObject().put("ok", true).put("pending", inbox.pending())
                "GET /agent/status" -> JSONObject().put("state", ChatService.agentState).put("message", ChatService.agentMessage)
                    .put("tasks", AgentTask.toJson(ChatService.agentTasks))
                "POST /agent/status" -> {
                    val state = body.getString("state")
                    require(state in setOf("working", "idle", "paused"))
                    val message = body.optString("message", "").take(160)
                    // Each update replaces the whole task list; a list is only shown while working.
                    val tasks = if (state == "working") AgentTask.parse(body.optJSONArray("tasks")) else emptyList()
                    // The clock on the task card starts again whenever the agent moves to another step.
                    val step = ChatUi.currentStep(state, tasks, message)
                    if (step != ChatUi.currentStep(ChatService.agentState, ChatService.agentTasks, ChatService.agentMessage)) {
                        ChatService.agentStepMs = System.currentTimeMillis()
                    }
                    ChatService.agentState = state
                    ChatService.agentMessage = message
                    ChatService.agentTasks = tasks
                    StatusWidget.refresh(files.context())
                    ChatService.refreshBridgeNotification(files.context())
                    JSONObject().put("state", state).put("message", message).put("tasks", AgentTask.toJson(tasks))
                }
                "GET /attachments/read" -> AttachmentStore(files.context()).read(session.parameters["id"]?.firstOrNull()?.toLongOrNull() ?: 0L)
                "GET /files/list" -> JSONObject().put("folder",files.folderName()).put("files",files.list())
                "GET /files/read" -> files.read(session.parameters["name"]?.firstOrNull() ?: "")
                "POST /files/write" -> files.write(body.getString("name"),body.optString("mime","application/octet-stream"),body.getString("data_base64"))
                // All files access: closed until the user switches it on in Settings.
                "GET /storage/status" -> storage.status()
                "GET /storage/list" -> storage.list(session.parameters["path"]?.firstOrNull() ?: "")
                "GET /storage/read" -> storage.read(session.parameters["path"]?.firstOrNull() ?: "")
                "POST /storage/write" -> storage.write(body.getString("path"), body.getString("data_base64"))
                // Deleting is the user's decision: this only puts the list in front of them.
                "POST /storage/delete-request" -> {
                    val named = body.getJSONArray("paths")
                    val request = storage.requestDelete((0 until named.length()).map { named.getString(it) }, body.optString("note", ""))
                    val id = request.getLong("id")
                    val text = ChatUi.deleteCard(request.getString("note"), request.getInt("files"), request.getInt("folders"), request.getLong("bytes"))
                    val message = try {
                        inbox.add("agent", text, deleteRequest = id)
                    } catch (e: Exception) {
                        storage.answerDelete(id, delete = false)
                        throw e
                    }
                    ChatService.notifyReply(files.context(), message.getString("text"))
                    request.put("message_id", message.getLong("id"))
                }
                "GET /storage/delete-request" -> storage.deleteRequest(session.parameters["id"]?.firstOrNull()?.toLongOrNull() ?: 0L)
                "GET /chat/history" -> JSONObject().put("messages", inbox.messages(session.parameters["after"]?.firstOrNull()?.toLongOrNull() ?: 0L))
                "GET /chat/unread" -> JSONObject().put("messages", inbox.messages(unreadOnly = true))
                "POST /chat/ack" -> {
                    val a = body.getJSONArray("ids"); require(a.length() in 1..500)
                    JSONObject().put("acknowledged", inbox.ack((0 until a.length()).map { a.getLong(it) }.toSet()))
                }
                "POST /chat/reply" -> {
                    val offered = body.optJSONArray("choices")
                    val choices = if (offered == null) emptyList() else (0 until offered.length()).map { offered.getString(it).trim() }
                    val message = inbox.add("agent", body.getString("text"), choices = choices, replyTo = body.optLong("reply_to", 0L))
                    ChatService.notifyReply(files.context(), message.getString("text"), choices)
                    JSONObject().put("message", message)
                }
                "POST /chat/image" -> {
                    val name = body.getString("name").filterNot(Char::isISOControl).trim()
                    require(name.length in 1..120) { "Picture name must be 1 to 120 characters" }
                    val data = android.util.Base64.decode(body.getString("data_base64"), android.util.Base64.DEFAULT)
                    require(data.size <= 8_000_000) { "Picture exceeds 8 MB" }
                    // The type comes from the bytes themselves; anything that is not a picture is refused.
                    val mime = ChatUi.imageMime(data) ?: throw IllegalArgumentException("Not a JPEG, PNG, GIF or WebP picture")
                    val store = AttachmentStore(files.context())
                    val saved = store.saveBytes(name, mime, data)
                    val id = saved.getLong("id")
                    val message = try {
                        inbox.add(
                            "agent", ChatUi.pictureText(name, body.optString("caption", "")),
                            image = JSONObject().put("id", id).put("name", name).put("size", data.size),
                        )
                    } catch (e: Exception) {
                        store.delete(id)
                        throw e
                    }
                    ChatService.notifyReply(files.context(), message.getString("text"))
                    JSONObject().put("message", message)
                }
                "POST /chat/listen" -> {
                    if (!longPollSlots.tryAcquire()) {
                        return respond(Response.Status.SERVICE_UNAVAILABLE, JSONObject().put("error", "too many active listeners"))
                    }
                    try {
                        val after = body.optLong("after", 0L)
                        val timeout = body.optLong("timeout_ms", 20000L).coerceIn(0L, 25000L)
                        val deadline = System.currentTimeMillis() + timeout
                        var msgs = inbox.messages(after, unreadOnly = true)
                        while (msgs.length() == 0 && System.currentTimeMillis() < deadline) {
                            Thread.sleep(200)
                            msgs = inbox.messages(after, unreadOnly = true)
                        }
                        ChatService.lastAgentSeenMs = System.currentTimeMillis()
                        JSONObject().put("messages", msgs).put("pending", inbox.pending())
                    } finally {
                        longPollSlots.release()
                    }
                }
                else -> return respond(Response.Status.NOT_FOUND, JSONObject().put("error", "not found"))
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
