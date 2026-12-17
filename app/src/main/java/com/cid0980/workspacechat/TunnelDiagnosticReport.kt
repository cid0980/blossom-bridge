package com.cid0980.workspacechat

/** A phone-side summary that distinguishes tunnel registration from remote HTTP reachability. */
internal object TunnelDiagnosticReport {
    /** [history] is the list of the last addresses in words, newest first; it names no address. */
    fun build(state: String, currentUrl: String?, rawLog: String, addressCheck: String = "", history: List<String> = emptyList()): String {
        val log = rawLog.trim().ifBlank { "No Cloudflare diagnostics yet" }
        val hasRegistration = log.contains("Registered tunnel connection", ignoreCase = true)
        val loopbackDnsRefusal = log.contains("on [::1]:53", ignoreCase = true) &&
            log.contains("connection refused", ignoreCase = true)
        val dnsPassed = log.contains("DNS Resolved successfully", ignoreCase = true)
        val icmpWarning = log.contains("ping_group_range", ignoreCase = true) ||
            log.contains("not be able to ping this network", ignoreCase = true) ||
            log.contains("ICMP proxy feature is disabled", ignoreCase = true)
        val reportedConnected = state.equals("Tunnel connected", ignoreCase = true) && !currentUrl.isNullOrBlank()

        val diagnosis = buildList {
            if (reportedConnected) {
                add("Cloudflare tunnel: the phone currently reports Tunnel connected and has a current Quick Tunnel URL.")
                if (addressCheck.startsWith("Answer")) {
                    add("Public address: the bridge requested its own address through Cloudflare and got its own answer back, so the way from the internet to this phone works. The check sends no token; it does not prove bearer-token authentication succeeds.")
                } else {
                    add("This confirms phone-to-Cloudflare registration only; it does not prove an external /health request or bearer-token authentication succeeds.")
                }
            } else if (hasRegistration) {
                add("Cloudflare tunnel: a registration event appears in the phone log, but the current bridge state is not confirmed connected. Treat that event as historical until Bridge status says Tunnel connected and shows a URL.")
            } else {
                add("Cloudflare tunnel: no registered edge connection appears in the recent phone log. Check the latest DNS/edge errors and wait for Bridge status to say Tunnel connected.")
            }
            if (loopbackDnsRefusal && dnsPassed) {
                add("DNS: an earlier lookup through the local IPv6 stub at [::1]:53 was refused, but later DNS resolution passed. The refusal is likely an initial/stale resolver error, not evidence that DNS is still failing.")
            } else if (loopbackDnsRefusal) {
                add("DNS: the log shows a lookup sent to the local IPv6 stub at [::1]:53 being refused. Confirm the latest resolver checks pass; this can prevent tunnel startup.")
            } else if (dnsPassed) {
                add("DNS: the recent log contains a successful resolution check.")
            }
            if (icmpWarning) {
                add("ICMP: the ping_group_range permission warning only disables Cloudflared's optional ICMP proxy; it is not by itself a tunnel failure.")
            }
            add("Remote request: if an agent reports TLS EOF before receiving any HTTP status, the phone log cannot identify that remote-side failure. First use the current URL below (Quick Tunnel URLs change after reconnect), confirm Tunnel connected, and retry /health. An HTTP 401 points to a token mismatch/rotation; HTTP 530/502 usually points to a stale URL or unavailable tunnel.")
        }

        return buildString {
            appendLine("Blossom Bridge · phone-side diagnostic report")
            appendLine("Bridge state: $state")
            appendLine("Current Quick Tunnel URL: ${currentUrl?.takeIf { it.isNotBlank() } ?: "not available"}")
            if (addressCheck.isNotBlank()) appendLine("Public address check: $addressCheck")
            appendLine()
            appendLine("Diagnosis")
            diagnosis.forEach { appendLine("• $it") }
            if (history.isNotEmpty()) {
                appendLine()
                appendLine("Last addresses, newest first")
                history.forEach { appendLine("• $it") }
            }
            appendLine()
            appendLine("Recent sanitized Cloudflare log")
            append(log)
        }
    }
}
