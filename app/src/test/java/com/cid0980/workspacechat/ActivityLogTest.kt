package com.cid0980.workspacechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class ActivityLogTest {
    private fun file() = File.createTempFile("activity", ".json").also { it.delete(); it.deleteOnExit() }

    @Test fun classifiesOldEntriesAndRefusalsWithoutLosingUnknowns() {
        fun type(title: String, request: Long = 0L) = ActivityLog.typeOf(ActivityLog.Entry(1, title, "", request))
        assertEquals("Files", type("Opened a file"))
        assertEquals("Files", type("Tried to add a file"))
        assertEquals("Files", type("Downloaded an attachment"))
        assertEquals("Files", type("Tried to download an attachment"))
        assertEquals("Folders", type("Listed your shared folder"))
        assertEquals("Folders", type("Tried to list a folder"))
        assertEquals("Deletes", type("Asked to delete 2 files", 5))
        assertEquals("Deletes", type("Tried to ask for a delete"))
        assertEquals("Security", type("Five wrong tokens in a minute"))
        assertEquals("Other", type("Future event"))
    }

    @Test
    fun entriesAreKeptNewestFirstAndSurviveARestartOfTheApp() {
        val file = file()
        val log = ActivityLog(file)
        log.add("Listed a folder", "Phone storage / Download", now = 1_000L)
        log.add("Asked to delete 2 files", "", deleteRequest = 7L, now = 2_000L)

        val again = ActivityLog(file).list()
        assertEquals(listOf("Asked to delete 2 files", "Listed a folder"), again.map { it.title })
        assertEquals(7L, again[0].deleteRequest)
        assertEquals(2_000L, again[0].timeMs)
        assertEquals("Phone storage / Download", again[1].detail)
        assertEquals(0L, again[1].deleteRequest)
    }

    @Test
    fun theListHasAnEndAndOnlyTheUserEmptiesIt() {
        val file = file()
        val log = ActivityLog(file)
        repeat(ActivityLog.MAX + 5) { log.add("Opened a file", "notes-$it.txt", now = it.toLong()) }

        assertEquals(ActivityLog.MAX, log.list().size)
        assertEquals("notes-${ActivityLog.MAX + 4}.txt", log.list().first().detail)
        assertEquals("notes-5.txt", log.list().last().detail)

        log.clear()
        assertTrue(log.list().isEmpty())
        assertTrue(ActivityLog(file).list().isEmpty())
    }

    @Test
    fun aDamagedFileIsAnEmptyListAndNotACrash() {
        val file = file()
        file.writeText("{ this is not a list")

        val log = ActivityLog(file)
        assertTrue(log.list().isEmpty())
        log.add("Listed a folder", "Download", now = 1L)
        assertEquals(1, ActivityLog(file).list().size)
    }

    @Test
    fun namesAreShownInWordsOnOneLine() {
        assertEquals("Download / notes.txt", ActivityLog.place("Download/notes.txt"))
        assertEquals("Phone storage", ActivityLog.place(""))
        assertEquals("Phone storage", ActivityLog.place("/"))
        assertEquals("DCIM / Camera", ActivityLog.place("/DCIM//Camera/"))
        // A name is whatever the agent sent: no line breaks, and never longer than a line or two.
        assertEquals("one two", ActivityLog.tidy(" one\n\u0007 two\r"))
        // A delete request says what it named: two names in words, the others as a number.
        assertEquals("Download / old.apk", ActivityLog.names(listOf("Download/old.apk")))
        assertEquals("Download / old.apk, Download / Old builds", ActivityLog.names(listOf("Download/old.apk", "Download/Old builds")))
        assertEquals("Download / a.apk, Download / b.apk and 3 more", ActivityLog.names(listOf("Download/a.apk", "Download/b.apk", "c", "d", "e")))
        val long = ActivityLog.tidy("x".repeat(500))
        assertEquals(160, long.length)
        assertTrue(long.endsWith("…"))
        assertFalse(ActivityLog.tidy("short name.txt").endsWith("…"))
    }

    @Test
    fun aDeleteRequestSaysHowItWasAnswered() {
        assertEquals("Waiting for your answer", ActivityLog.deleteWords("waiting"))
        assertEquals("You confirmed the delete", ActivityLog.deleteWords("deleted"))
        assertEquals("You kept them", ActivityLog.deleteWords("declined"))
        assertEquals("No longer on the list", ActivityLog.deleteWords(null))
    }
}
