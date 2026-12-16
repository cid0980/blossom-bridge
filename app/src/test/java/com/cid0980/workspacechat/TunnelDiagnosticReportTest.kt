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
}
