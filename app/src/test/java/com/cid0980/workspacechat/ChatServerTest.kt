package com.cid0980.workspacechat

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.net.HttpURLConnection
import java.net.URL

/** Talks to the real server over the loopback address, the way an agent does through the tunnel. */
@RunWith(RobolectricTestRunner::class)
class ChatServerTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var inbox: Inbox
    private lateinit var server: ChatServer
    private lateinit var phone: java.io.File

    private class Reply(val code: Int, val body: JSONObject)

    private fun post(path: String, body: JSONObject, token: String? = "secret"): Reply {
        val connection = URL("http://127.0.0.1:8765$path").openConnection() as HttpURLConnection
        val data = body.toString().toByteArray()
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
        connection.outputStream.use { it.write(data) }
        val code = connection.responseCode
        val text = (if (code < 400) connection.inputStream else connection.errorStream).bufferedReader().use { it.readText() }
        return Reply(code, JSONObject(text))
    }

    @Before
    fun start() {
        app.getSharedPreferences("inbox", 0).edit().clear().commit()
        app.getSharedPreferences("settings", 0).edit().clear().commit()
        inbox = Inbox(app)
        ChatService.inbox = inbox
        ChatService.chatVisible = true
        app.getSharedPreferences("delete_requests", 0).edit().clear().commit()
        phone = java.nio.file.Files.createTempDirectory("phone").toFile()
        java.io.File(phone, "Download").mkdirs()
        java.io.File(phone, "Download/old.apk").writeText("installer")
        server = ChatServer(inbox, "secret", FileStore(app), PhoneStorage(app, phone) { true })
        server.start()
    }

    @After
    fun stop() {
        server.stop()
        phone.deleteRecursively()
        ChatService.chatVisible = false
        ChatService.lastAgentSeenMs = 0L
    }

    private fun get(path: String): Reply {
        val connection = URL("http://127.0.0.1:8765$path").openConnection() as HttpURLConnection
        connection.setRequestProperty("Authorization", "Bearer secret")
        val code = connection.responseCode
        val text = (if (code < 400) connection.inputStream else connection.errorStream).bufferedReader().use { it.readText() }
        return Reply(code, JSONObject(text))
    }

    @Test
    fun phoneStorageIsClosedUntilTheUserOpensIt() {
        assertFalse(get("/storage/status").body.getBoolean("read"))

        val listing = get("/storage/list?path=Download")
        assertEquals(400, listing.code)
        assertEquals("All files access is off; the user can switch it on in Settings", listing.body.getString("detail"))

        val write = post("/storage/write", JSONObject().put("path", "Download/a.txt").put("data_base64", "aGk="))
        assertEquals(400, write.code)
    }

    @Test
    fun aDeleteRequestOnlyPutsTheListInTheChat() {
        val paths = JSONObject().put("paths", JSONArray().put("Download/old.apk")).put("note", "Old installer")
        assertEquals("All files access is off; the user can switch it on in Settings", post("/storage/delete-request", paths).body.getString("detail"))
        app.getSharedPreferences("settings", 0).edit().putBoolean(PhoneStorage.KEY_READ, true).commit()

        val asked = post("/storage/delete-request", paths)
        assertEquals(200, asked.code)
        assertEquals("waiting", asked.body.getString("state"))
        val card = inbox.messages().getJSONObject(0)
        assertEquals(asked.body.getLong("id"), card.getLong("delete_request"))
        assertEquals("agent", card.getString("from"))
        assertEquals("Old installer\n\n**Delete request:** 1 file, 9 B.\nTap Review to see every name. Nothing is deleted until you confirm.", card.getString("text"))

        // No route answers the request for the user: the file stays until they tap Delete on the phone.
        for (path in listOf("/storage/delete-request/confirm", "/storage/delete", "/storage/delete-request/answer")) {
            assertEquals(404, post(path, JSONObject().put("id", asked.body.getLong("id")).put("delete", true)).code)
        }
        assertTrue(java.io.File(phone, "Download/old.apk").exists())
        assertEquals("waiting", get("/storage/delete-request?id=${asked.body.getLong("id")}").body.getString("state"))
        assertEquals("Unknown delete request", get("/storage/delete-request?id=42").body.getString("detail"))
        assertEquals("Not found: Download/missing.apk", post("/storage/delete-request", JSONObject().put("paths", JSONArray().put("Download/missing.apk"))).body.getString("detail"))
    }

    @Test
    fun everyRouteNeedsTheToken() {
        assertEquals(401, post("/chat/reply", JSONObject().put("text", "Hello"), token = null).code)
        assertEquals(401, post("/chat/reply", JSONObject().put("text", "Hello"), token = "wrong").code)
        assertEquals(0, inbox.messages().length())
    }

    @Test
    fun replyCanOfferAnswersAndQuoteTheMessageItAnswers() {
        val question = inbox.add("user", "Which build should I install?").getLong("id")

        val reply = post("/chat/reply", JSONObject().put("text", "The newest one. Install it now?")
            .put("choices", JSONArray().put("Yes").put(" Later ")).put("reply_to", question))

        assertEquals(200, reply.code)
        val saved = inbox.messages().getJSONObject(1)
        assertEquals("Later", saved.getJSONArray("choices").getString(1))
        assertEquals(question, saved.getJSONObject("reply_to").getLong("id"))
        assertEquals("Which build should I install?", saved.getJSONObject("reply_to").getString("text"))
    }

    @Test
    fun refusedRepliesSayWhyAndSaveNothing() {
        val unknown = post("/chat/reply", JSONObject().put("text", "Hello").put("reply_to", 999))
        assertEquals(400, unknown.code)
        assertEquals("Unknown reply_to message ID", unknown.body.getString("detail"))

        val tooMany = post("/chat/reply", JSONObject().put("text", "Pick").put("choices", JSONArray(List(5) { "Option $it" })))
        assertEquals(400, tooMany.code)
        assertTrue(tooMany.body.has("detail"))
        assertEquals(0, inbox.messages().length())
    }

    @Test
    fun pictureIsSavedAndShownAsAMessage() {
        val png = Base64.decode(TINY_PNG, Base64.DEFAULT)

        val reply = post("/chat/image", JSONObject().put("name", "chart.png").put("data_base64", TINY_PNG).put("caption", "Build times"))

        assertEquals(200, reply.code)
        val saved = inbox.messages().getJSONObject(0)
        assertEquals("agent", saved.getString("from"))
        assertEquals("Build times", saved.getString("text"))
        val image = saved.getJSONObject("image")
        assertEquals("chart.png", image.getString("name"))
        assertEquals(png.size, image.getInt("size"))
        val stored = AttachmentStore(app).read(image.getLong("id"))
        assertEquals("image/png", stored.getString("mime"))
    }

    @Test
    fun onlyRealPicturesAreAccepted() {
        val page = Base64.encodeToString("<html><script>alert(1)</script></html>".toByteArray(), Base64.NO_WRAP)

        val reply = post("/chat/image", JSONObject().put("name", "chart.png").put("data_base64", page))

        assertEquals(400, reply.code)
        assertEquals("Not a JPEG, PNG, GIF or WebP picture", reply.body.getString("detail"))
        assertEquals(0, inbox.messages().length())
        assertFalse(AttachmentStore(app).listSaved().any { it.name == "chart.png" })
    }

    companion object {
        /** A 40 by 30 pixel rose rectangle. */
        const val TINY_PNG = "iVBORw0KGgoAAAANSUhEUgAAACgAAAAeAQMAAABkE86eAAAAA1BMVEXZaoxePn9DAAAADElEQVQI12NgGHoAAAC0AAFecZC/AAAAAElFTkSuQmCC"
    }

    @Test
    fun aCorrectedMessageReachesAnAgentThatIsListening() {
        val first = inbox.add("user", "Delete the fisrt one").getLong("id")
        val newest = inbox.add("user", "Thanks").getLong("id")
        post("/chat/ack", JSONObject().put("ids", JSONArray().put(first).put(newest)))
        assertEquals(0, post("/chat/listen", JSONObject().put("after", newest).put("timeout_ms", 0)).body.getJSONArray("messages").length())

        inbox.edit(first, "Delete the first one")

        val heard = post("/chat/listen", JSONObject().put("after", newest).put("timeout_ms", 0)).body.getJSONArray("messages")
        assertEquals(1, heard.length())
        assertEquals("Delete the first one", heard.getJSONObject(0).getString("text"))
        assertTrue(heard.getJSONObject(0).getBoolean("read_before_edit"))
        assertTrue(heard.getJSONObject(0).getLong("edited_ms") > 0)
        assertEquals(1, get("/chat/unread").body.getJSONArray("messages").length())
    }

    @Test
    fun theStepClockStartsAgainOnlyWhenTheAgentMovesOn() {
        fun status(active: String, message: String = "Working") = post("/agent/status", JSONObject().put("state", "working").put("message", message)
            .put("tasks", JSONArray().put(JSONObject().put("text", "Read").put("state", "done")).put(JSONObject().put("text", active).put("state", "active"))))
        ChatService.agentState = "idle"; ChatService.agentTasks = emptyList(); ChatService.agentMessage = ""; ChatService.agentStepMs = 0L
        try {
            assertEquals(200, status("Build").code)
            val started = ChatService.agentStepMs
            assertTrue(started > 0)
            Thread.sleep(15)
            // The same step with another note is still the same step.
            status("Build", "Compiling")
            assertEquals(started, ChatService.agentStepMs)
            status("Publish")
            assertTrue(ChatService.agentStepMs > started)
        } finally {
            ChatService.agentState = "idle"; ChatService.agentTasks = emptyList(); ChatService.agentMessage = ""; ChatService.agentStepMs = 0L
        }
    }

    @Test
    fun aRequestWithoutTheTokenIsNotAnAgent() {
        // The bridge's own address check arrives like this; it must not look like an agent at work.
        ChatService.lastAgentSeenMs = 0L
        val connection = URL("http://127.0.0.1:8765/health").openConnection() as HttpURLConnection
        val code = connection.responseCode
        val body = connection.errorStream.bufferedReader().use { it.readText() }
        assertTrue(AddressCheck.isBridgeAnswer(code, body))
        assertEquals(0L, ChatService.lastAgentSeenMs)
    }
}
