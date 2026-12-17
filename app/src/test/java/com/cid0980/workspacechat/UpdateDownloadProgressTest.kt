package com.cid0980.workspacechat

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class UpdateDownloadProgressTest {
    @After fun reset() { UpdateDownloadProgress.finish("") }

    @Test fun knownAndUnknownSizesAreReportedWithoutInventingAPercentage() {
        assertEquals("Downloading update: 25%", UpdateDownloadProgress.words(25, 100))
        assertEquals("Downloading update: 2 KB", UpdateDownloadProgress.words(2048, -1))
        assertNull(UpdateDownloadProgress.percent(2048, -1))
        assertEquals(100, UpdateDownloadProgress.percent(150, 100))
        assertEquals(0, UpdateDownloadProgress.percent(-1, 100))
    }

    @Test fun onlyOneDownloadMayStartAndCompletionReleasesIt() {
        UpdateDownloadProgress.finish("")
        assertTrue(UpdateDownloadProgress.begin())
        assertFalse(UpdateDownloadProgress.begin())
        UpdateDownloadProgress.report(40, 100)
        assertEquals(UpdateDownloadProgress.State(true, "Downloading update: 40%"), UpdateDownloadProgress.current())
        UpdateDownloadProgress.verifying()
        assertTrue(UpdateDownloadProgress.current().text.contains("signature"))
        UpdateDownloadProgress.finish("Done")
        assertEquals(UpdateDownloadProgress.State(false, "Done"), UpdateDownloadProgress.current())
        assertTrue(UpdateDownloadProgress.begin())
    }
}
