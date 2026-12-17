package com.cid0980.workspacechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
class AddressHistoryTest {
    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("history-test", 0)
    private val zone = ZoneId.of("UTC")
    private val minute = 60_000L
    private val start = 1_797_435_180_000L // 16 Dec 2026, 15:33 UTC

    @Before
    fun empty() { prefs.edit().clear().commit() }

    @Test
    fun anAddressIsFollowedFromItsStartToItsEnd() {
        val history = AddressHistory(prefs)

        history.started("https://first-name.trycloudflare.com", start)
        assertEquals("Not live yet · waiting 3 min", AddressHistory.detail(history.list()[0], start + 3 * minute))

        history.answered(start + 7 * minute)
        // Only the first answer counts as the moment it went live.
        history.answered(start + 9 * minute)
        assertEquals("Live after 7 min · in use", AddressHistory.detail(history.list()[0], start + 20 * minute))

        history.ended(start + 127 * minute, "the network changed")
        val record = history.list()[0]
        assertFalse(record.open)
        assertEquals("first-name.trycloudflare.com", record.host)
        assertEquals("Live after 7 min · used for 2 h · ended: the network changed", AddressHistory.detail(record, start + 200 * minute))
        assertEquals("Today 15:33", AddressHistory.title(record, start + 200 * minute, zone))
        // An address that is already closed is not closed a second time.
        history.ended(start + 300 * minute, "you stopped the bridge")
        assertEquals("the network changed", history.list()[0].reason)
    }

    @Test
    fun aNewAddressClosesTheOneBeforeAndTheListIsNewestFirst() {
        val history = AddressHistory(prefs)
        history.started("https://first-name.trycloudflare.com", start)
        history.started("https://second-name.trycloudflare.com", start + 4 * minute)
        history.ended(-1L, "the app or the phone restarted")
        history.started("https://third-name.trycloudflare.com", start + 1500 * minute)

        assertEquals(
            listOf(
                "Today 16:33 · Not live yet · waiting 1 min",
                "Yesterday 15:37 · Never answered · ended: the app or the phone restarted",
                "Yesterday 15:33 · Never answered in 4 min · ended: a new address replaced it",
            ),
            AddressHistory.lines(history.list(), start + 1501 * minute, zone),
        )
    }

    @Test
    fun onlyTheLastTenAreKeptAndTheySurviveARestartOfTheApp() {
        val history = AddressHistory(prefs)
        repeat(13) { history.started("https://name-$it.trycloudflare.com", start + it * minute) }

        val kept = AddressHistory(prefs).list()
        assertEquals(AddressHistory.MAX, kept.size)
        assertEquals("name-12.trycloudflare.com", kept.first().host)
        assertEquals("name-3.trycloudflare.com", kept.last().host)
        assertTrue(kept.first().open)
        assertTrue(kept.drop(1).none { it.open })
    }

    @Test
    fun theDiagnosticReportCarriesTheListWithoutAFullAddress() {
        val history = AddressHistory(prefs)
        history.started("https://first-name.trycloudflare.com", start)
        history.answered(start + 2 * minute)

        val lines = AddressHistory.lines(history.list(), start + 5 * minute, zone)
        val report = TunnelDiagnosticReport.build("Tunnel connected", "https://first-name.trycloudflare.com", "", "Answered in 20 ms", lines)

        assertTrue(report, "Last addresses, newest first\n• Today 15:33 · Live after 2 min · in use" in report)
        // Without a list the report has no such heading.
        assertFalse("Last addresses" in TunnelDiagnosticReport.build("Tunnel connected", null, "", "Not checked yet"))
    }
}
