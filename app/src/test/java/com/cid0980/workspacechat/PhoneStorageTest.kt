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
}
