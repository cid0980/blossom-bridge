package com.cid0980.workspacechat

import android.util.Base64
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
class PhoneStorageTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("settings", 0)
    private lateinit var outside: File
    private lateinit var root: File
    private var granted = true

    private fun storage() = PhoneStorage(app, root) { granted }
    private fun encoded(text: String) = Base64.encodeToString(text.toByteArray(), Base64.NO_WRAP)
    private fun refused(run: () -> Unit): String = try {
        run()
        "not refused"
    } catch (e: IllegalArgumentException) { e.message.orEmpty() } catch (e: IllegalStateException) { e.message.orEmpty() }

    @Before
    fun phoneWithFiles() {
        prefs.edit().clear().putBoolean(PhoneStorage.KEY_READ, true).commit()
        app.getSharedPreferences("delete_requests", 0).edit().clear().commit()
        granted = true
        outside = Files.createTempDirectory("phone").toFile()
        root = File(outside, "storage").apply { mkdirs() }
        File(root, "Download").mkdirs()
        File(root, "Download/notes.txt").writeText("hello")
        File(root, "DCIM/Camera").mkdirs()
        File(outside, "secret.txt").writeText("not for the agent")
    }

    @After
    fun tidy() { outside.deleteRecursively() }

    @Test
    fun closedUntilTheUserSwitchesItOnAndAndroidGrantsIt() {
        prefs.edit().putBoolean(PhoneStorage.KEY_READ, false).commit()
        assertEquals("All files access is off; the user can switch it on in Settings", refused { storage().list("Download") })
        assertFalse(storage().status().getBoolean("read"))

        prefs.edit().putBoolean(PhoneStorage.KEY_READ, true).commit()
        granted = false
        assertEquals("Android has not granted all files access yet", refused { storage().read("Download/notes.txt") })

        granted = true
        assertTrue(storage().status().getBoolean("read"))
        assertFalse(storage().status().getBoolean("write"))
    }

    @Test
    fun foldersAreReachedByName() {
        val top = storage().list("")
        val names = (0 until top.getJSONArray("entries").length()).map { top.getJSONArray("entries").getJSONObject(it) }
        assertEquals(listOf("DCIM" to "folder", "Download" to "folder"), names.map { it.getString("name") to it.getString("type") })

        // A full path from a file manager works as well as a short one.
        val listed = storage().list(root.canonicalPath + "/Download").getJSONArray("entries").getJSONObject(0)
        assertEquals("notes.txt", listed.getString("name"))
        assertEquals(5L, listed.getLong("size"))
        assertEquals("Download", storage().list("/sdcard/Download/").getString("path"))

        val file = storage().read("/Download/notes.txt")
        assertEquals("Download/notes.txt", file.getString("path"))
        assertEquals("hello", String(Base64.decode(file.getString("data_base64"), Base64.DEFAULT)))
        assertEquals("Folder not found", refused { storage().list("Nowhere") })
    }

    @Test
    fun noPathLeavesTheStorage() {
        for (path in listOf("../secret.txt", "Download/../../secret.txt", "..", "Download\\..\\..\\secret.txt")) {
            assertEquals(path, "Invalid path", refused { storage().read(path) })
        }
        // A link inside the storage that points out of it is followed first, then refused.
        Files.createSymbolicLink(File(root, "Download/way-out").toPath(), outside.toPath())
        assertEquals("Path is outside the phone's storage", refused { storage().read("Download/way-out/secret.txt") })
        assertEquals("Path is outside the phone's storage", refused { storage().list("Download/way-out") })
    }

    @Test
    fun addingFilesNeedsItsOwnSwitchAndNeverOverwrites() {
        assertEquals("Adding files is off; the user can switch it on in Settings", refused { storage().write("Download/new.txt", encoded("new")) })
        assertFalse(File(root, "Download/new.txt").exists())

        prefs.edit().putBoolean(PhoneStorage.KEY_WRITE, true).commit()
        assertEquals(3, storage().write("Download/new.txt", encoded("new")).getInt("size"))
        assertEquals("new", File(root, "Download/new.txt").readText())

        assertEquals("File exists; overwriting is disabled", refused { storage().write("Download/notes.txt", encoded("replaced")) })
        assertEquals("hello", File(root, "Download/notes.txt").readText())
        assertEquals("Folder not found", refused { storage().write("Missing/new.txt", encoded("new")) })
        assertEquals("Invalid path", refused { storage().write("../escaped.txt", encoded("new")) })
        assertFalse(File(outside, "escaped.txt").exists())
    }

    @Test
    fun anAgentCanOnlyAskToDeleteAndTheUsersAnswerDecides() {
        val notes = File(root, "Download/notes.txt")
        val asked = storage().requestDelete(listOf("Download/notes.txt", "/sdcard/DCIM/Camera"), "Old things")
        assertEquals("waiting", asked.getString("state"))
        assertEquals(1, asked.getInt("files"))
        assertEquals(1, asked.getInt("folders"))
        assertEquals(5L, asked.getLong("bytes"))
        // Asking deletes nothing, and neither does the answer "keep".
        assertTrue(notes.exists())
        assertEquals("declined", storage().answerDelete(asked.getLong("id"), delete = false).getString("state"))
        assertTrue(notes.exists())
        assertEquals("This request was already answered", refused { storage().answerDelete(asked.getLong("id"), delete = true) })
        assertTrue(notes.exists())

        val again = storage().requestDelete(listOf("Download/notes.txt", "DCIM/Camera")).getLong("id")
        val done = storage().answerDelete(again, delete = true)
        assertEquals("deleted", done.getString("state"))
        assertEquals(2, done.getInt("deleted"))
        assertEquals(5L, done.getLong("freed_bytes"))
        assertFalse(notes.exists())
        assertFalse(File(root, "DCIM/Camera").exists())
        assertTrue(File(root, "DCIM").exists())
        assertEquals("deleted", storage().deleteRequest(again).getJSONArray("items").getJSONObject(0).getString("result"))
        assertEquals("Unknown delete request", refused { storage().deleteRequest(99) })
    }

    @Test
    fun aDeleteRequestNamesEverythingThatWouldGo() {
        File(root, "Download/old/deeper").mkdirs()
        File(root, "Download/old/a.apk").writeText("aaaa")
        File(root, "Download/old/deeper/b.apk").writeText("bb")
        File(root, "Android/data").mkdirs()

        assertEquals("Folder is not empty; name what is inside it too: Download/old", refused { storage().requestDelete(listOf("Download/old")) })
        assertEquals("Folder is not empty; name what is inside it too: Download/old", refused { storage().requestDelete(listOf("Download/old", "Download/old/a.apk")) })
        assertEquals("A folder at the top of the storage cannot be deleted: DCIM", refused { storage().requestDelete(listOf("DCIM", "DCIM/Camera")) })
        assertEquals("The storage itself cannot be deleted", refused { storage().requestDelete(listOf("")) })
        assertEquals("Android's own folder cannot be changed", refused { storage().requestDelete(listOf("Android/data")) })
        assertEquals("Not found: Download/gone.txt", refused { storage().requestDelete(listOf("Download/gone.txt")) })
        assertEquals("Invalid path", refused { storage().requestDelete(listOf("../secret.txt")) })
        prefs.edit().putBoolean(PhoneStorage.KEY_READ, false).commit()
        assertEquals("All files access is off; the user can switch it on in Settings", refused { storage().requestDelete(listOf("Download/notes.txt")) })
        prefs.edit().putBoolean(PhoneStorage.KEY_READ, true).commit()

        // With everything inside it named, a folder goes after its contents.
        val id = storage().requestDelete(listOf("Download/old", "Download/old/deeper", "Download/old/a.apk", "Download/old/deeper/b.apk")).getLong("id")
        val done = storage().answerDelete(id, delete = true)
        assertEquals(4, done.getInt("deleted"))
        assertEquals(6L, done.getLong("freed_bytes"))
        assertFalse(File(root, "Download/old").exists())
        assertTrue(File(root, "Download/notes.txt").exists())
        assertTrue(File(outside, "secret.txt").exists())
    }

    @Test
    fun whatChangedAfterTheUserWasAskedIsLeftAlone() {
        File(root, "Download/empty").mkdirs()
        val id = storage().requestDelete(listOf("Download/notes.txt", "Download/empty")).getLong("id")
        File(root, "Download/notes.txt").writeText("something newer and longer")
        File(root, "Download/empty/arrived.txt").writeText("new")

        // Without all files access the answer changes nothing and the request keeps waiting.
        granted = false
        assertEquals("Android has not granted all files access yet", refused { storage().answerDelete(id, delete = true) })
        assertEquals("waiting", storage().deleteRequest(id).getString("state"))
        granted = true

        val done = storage().answerDelete(id, delete = true)
        val results = (0 until 2).map { done.getJSONArray("items").getJSONObject(it).getString("result") }
        assertEquals(listOf("changed", "not empty"), results)
        assertEquals(0, done.getInt("deleted"))
        assertTrue(File(root, "Download/notes.txt").exists())
        assertTrue(File(root, "Download/empty/arrived.txt").exists())
    }
}
