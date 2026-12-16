package com.cid0980.workspacechat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelDiagnosticReportTest {
    @Test
    fun explainsRegisteredTunnelAndEarlierLocalDnsFailure() {
        val report = TunnelDiagnosticReport.build(
            "Tunnel connected",
            "https://current-name.trycloudflare.com",
            """ERR Failed to initialize DNS local resolver error="lookup region1.v2.argotunnel.com on [::1]:53: connection refused"
                2026-12-16T05:43:34Z INF Registered tunnel connection connIndex=0
                DNS Resolved successfully
                open /proc/sys/net/ipv4/ping_group_range: permission denied""".trimIndent()
        )

        assertTrue(report.contains("phone currently reports Tunnel connected"))
        assertTrue(report.contains("does not prove an external /health request"))
        assertTrue(report.contains("earlier lookup through the local IPv6 stub"))
        assertTrue(report.contains("later DNS resolution passed"))
        assertTrue(report.contains("optional ICMP proxy"))
        assertTrue(report.contains("https://current-name.trycloudflare.com"))
        assertFalse(report.contains("Token:"))
    }

    @Test
    fun doesNotTreatOldRegistrationAsCurrentConnection() {
        val report = TunnelDiagnosticReport.build(
            "Connecting to Cloudflare (auto)",
            null,
            "Registered tunnel connection"
        )

        assertTrue(report.contains("registration event appears in the phone log"))
        assertTrue(report.contains("Treat that event as historical"))
        assertTrue(report.contains("Current Quick Tunnel URL: not available"))
    }

    @Test
    fun saysWhatTheBridgesOwnRequestFound() {
        val answered = TunnelDiagnosticReport.build("Tunnel connected", "https://current-name.trycloudflare.com", "Registered tunnel connection", "Answered in 231 ms")
        assertTrue(answered.contains("Public address check: Answered in 231 ms"))
        assertTrue(answered.contains("got its own answer back"))
        assertFalse(answered.contains("does not prove an external /health request"))

        val waiting = TunnelDiagnosticReport.build("Waiting for Cloudflare to publish the new address (4 min)", null, "Registered tunnel connection", "Waiting for Cloudflare to publish it (4 min)")
        assertTrue(waiting.contains("Public address check: Waiting for Cloudflare to publish it (4 min)"))
        assertTrue(waiting.contains("Current Quick Tunnel URL: not available"))
    }
}
