package com.cid0980.workspacechat

import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject

/** Bearer token is required on EVERY route. Never put it in query strings or logs. */
class ChatServer(private val inbox: Inbox, private val token: String, private val files: FileStore) : NanoHTTPD("127.0.0.1", 8765) {
    private fun respond(code: Response.Status, data: JSONObject): Response = newFixedLengthResponse(code, "application/json", data.toString()).apply {
        addHeader("Cache-Control", "no-store")
        addHeader("X-Content-Type-Options", "nosniff")
        addHeader("Access-Control-Allow-Origin", "null")
    }
    override fun serve(session: IHTTPSession): Response {
        if (session.headers["authorization"] != "Bearer $token")
            return respond(Response.Status.UNAUTHORIZED, JSONObject().put("error", "unauthorized"))
        return try {
            val length = session.headers["content-length"]?.toLongOrNull() ?: 0L
            require(length in 0L..11_500_000L) { "Request exceeds size limit" }
            val method = session.method.name
            val path = session.uri
            val body = if (method == "POST") {
                val files = HashMap<String, String>()
                session.parseBody(files)
                JSONObject(files["postData"] ?: "{}")
            } else JSONObject()
            val out = when ("$method $path") {
                "GET /health" -> JSONObject().put("ok", true).put("pending", inbox.pending())
                "GET /agent/status" -> JSONObject().put("state", ChatService.agentState).put("message", ChatService.agentMessage)
                "POST /agent/status" -> {
                    val state = body.getString("state")
                    require(state in setOf("working", "idle", "paused"))
                    val message = body.optString("message", "").take(160)
                    ChatService.agentState = state
                    ChatService.agentMessage = message
                    JSONObject().put("state", state).put("message", message)
                }
                "GET /attachments/read" -> AttachmentStore(files.context()).read(session.parameters["id"]?.firstOrNull()?.toLongOrNull() ?: 0L)
                "GET /files/list" -> JSONObject().put("folder",files.folderName()).put("files",files.list())
                "GET /files/read" -> files.read(session.parameters["name"]?.firstOrNull() ?: "")
                "POST /files/write" -> files.write(body.getString("name"),body.optString("mime","application/octet-stream"),body.getString("data_base64"))
                "GET /chat/history" -> JSONObject().put("messages", inbox.messages(session.parameters["after"]?.firstOrNull()?.toLongOrNull() ?: 0L))
                "GET /chat/unread" -> JSONObject().put("messages", inbox.messages(unreadOnly = true))
                "POST /chat/ack" -> {
                    val a = body.getJSONArray("ids"); require(a.length() in 1..500)
                    JSONObject().put("acknowledged", inbox.ack((0 until a.length()).map { a.getLong(it) }.toSet()))
                }
                "POST /chat/reply" -> {
                    val message = inbox.add("agent", body.getString("text"))
                    ChatService.notifyReply(files.context())
                    JSONObject().put("message", message)
                }
                "POST /chat/listen" -> {
                    val after = body.optLong("after", 0L)
                    val timeout = body.optLong("timeout_ms", 20000L).coerceIn(0L, 25000L)
                    val deadline = System.currentTimeMillis() + timeout
                    var msgs = inbox.messages(after, unreadOnly = true)
                    while (msgs.length() == 0 && System.currentTimeMillis() < deadline) {
                        Thread.sleep(200)
                        msgs = inbox.messages(after, unreadOnly = true)
                    }
                    JSONObject().put("messages", msgs).put("pending", inbox.pending())
                }
                else -> return respond(Response.Status.NOT_FOUND, JSONObject().put("error", "not found"))
            }
            respond(Response.Status.OK, out.put("ok", true))
        } catch (e: Exception) {
            respond(Response.Status.BAD_REQUEST, JSONObject().put("error", "invalid request"))
        }
    }
}
