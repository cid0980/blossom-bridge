package com.cid0980.workspacechat

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.UnknownHostException

/**
 * The bridge asks for its own public address, the way an agent would. Cloudflare can register a tunnel
 * minutes before the address exists in DNS, and a tunnel can stop answering while its process keeps
 * running; only a request that goes out to Cloudflare and comes back through the tunnel shows either.
 *
 * The request carries no token. The bridge's own "unauthorized" answer is the proof, so the check never
 * counts as an agent and never sends the token anywhere.
 */
internal object AddressCheck {
    enum class Outcome {
        /** The request came back through the tunnel. */
        ANSWERED,
        /** No DNS knows the address yet. */
        NOT_PUBLISHED,
        /** Public DNS has the address, but this phone's own DNS does not give it out. */
        PUBLISHED_ELSEWHERE,
        /** Cloudflare or the network answered instead of the bridge, or nothing answered. */
        FAILED,
        /** The phone has no working network, so there is nothing to learn. */
        NO_NETWORK,
    }

    class Result(val outcome: Outcome, val ms: Long = -1L, val detail: String = "")

    private const val TIMEOUT_MS = 8_000

    /** Only the bridge's own server says this; Cloudflare's error pages use other codes. */
    fun isBridgeAnswer(code: Int, body: String): Boolean = code == 401 && body.contains("unauthorized")

    /** True when a DNS-over-HTTPS answer in JSON lists at least one address for the name. */
    fun dnsHasName(json: String): Boolean = runCatching {
        val answer = JSONObject(json)
        answer.optInt("Status", -1) == 0 && (answer.optJSONArray("Answer")?.length() ?: 0) > 0
    }.getOrDefault(false)

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = TIMEOUT_MS; readTimeout = TIMEOUT_MS
        useCaches = false; instanceFollowRedirects = false
        setRequestProperty("Connection", "close")
    }

    private fun read(connection: HttpURLConnection): String =
        (connection.errorStream ?: connection.inputStream)?.use { stream ->
            val buffer = ByteArray(2048)
            val count = stream.read(buffer)
            if (count > 0) String(buffer, 0, count, Charsets.UTF_8) else ""
        } ?: ""

    /** One request to [address]/health without a token. [fetch] is replaced in tests. */
    fun probe(address: String, fetch: (String) -> Pair<Int, String> = ::fetch, published: (String) -> Boolean = ::publishedInPublicDns): Result {
        val start = System.nanoTime()
        fun ms() = (System.nanoTime() - start) / 1_000_000L
        return try {
            val (code, body) = fetch("$address/health")
            if (isBridgeAnswer(code, body)) Result(Outcome.ANSWERED, ms()) else Result(Outcome.FAILED, ms(), "HTTP $code")
        } catch (_: UnknownHostException) {
            val host = address.removePrefix("https://")
            if (runCatching { published(host) }.getOrDefault(false)) Result(Outcome.PUBLISHED_ELSEWHERE, ms(), "this phone's DNS does not know the address")
            else Result(Outcome.NOT_PUBLISHED, ms(), "the address is not in DNS yet")
        } catch (e: Exception) {
            Result(Outcome.FAILED, ms(), e.javaClass.simpleName)
        }
    }

    private fun fetch(url: String): Pair<Int, String> {
        val connection = open(url)
        return try { connection.responseCode to read(connection) } finally { connection.disconnect() }
    }

    /** Asks Cloudflare's public resolver by its IP address, so the phone's own DNS is not involved. */
    private fun publishedInPublicDns(host: String): Boolean {
        val connection = open("https://1.1.1.1/dns-query?name=$host&type=A").apply { setRequestProperty("Accept", "application/dns-json") }
        return try { connection.responseCode == 200 && dnsHasName(read(connection)) } finally { connection.disconnect() }
    }
}

/**
 * Remembers what the checks of one address said and decides what the bridge does with it. It holds no
 * clock and makes no request, so every rule here can be tested.
 */
internal class AddressWatch(val address: String, val startedMs: Long) {
    enum class Action {
        NONE,
        /** The address answers: for the first time, or again after it was hidden. */
        SHOW,
        /** Take the address off the screen while it does not answer. */
        HIDE,
        /** The address stayed dead; start a new tunnel. */
        RESTART,
    }

    /** The address has answered at least once. */
    var confirmed = false; private set
    /**
     * The address is on screen for the user to copy. A new one is there from the start, marked as not live
     * yet, so it can be pasted in Arena while Cloudflare is still publishing it.
     */
    var shown = true; private set
    private var fails = 0
    private var failingSince = 0L
    @Volatile private var settlingUntil = 0L
    private var lastOutcome: AddressCheck.Outcome? = null
    private var lastMs = -1L
    private var lastDetail = ""

    /**
     * The network under the tunnel changed, from Wi-Fi to mobile data or back. The tunnel finds its way back
     * by itself and keeps its address, so it gets more time before it is replaced, not less: a new tunnel
     * means a new address, which has to be pasted in Arena again.
     */
    fun networkChanged(now: Long) { settlingUntil = now + SETTLE_AFTER_CHANGE_MS }

    fun record(now: Long, result: AddressCheck.Result): Action {
        if (result.outcome == AddressCheck.Outcome.NO_NETWORK) return Action.NONE
        lastOutcome = result.outcome; lastMs = result.ms; lastDetail = result.detail
        if (result.outcome == AddressCheck.Outcome.ANSWERED) {
            val news = !confirmed || !shown
            confirmed = true; shown = true; fails = 0; failingSince = 0L
            return if (news) Action.SHOW else Action.NONE
        }
        // A new address: Cloudflare has not published it yet, or this phone cannot look it up. It stays on
        // screen and is never thrown away for a new one, because a new one starts the same wait again.
        if (!confirmed) return Action.NONE
        fails++
        if (failingSince == 0L) failingSince = now
        if (fails >= RESTART_FAILS && now - failingSince >= RESTART_AFTER_MS && now >= settlingUntil) return Action.RESTART
        if (fails >= HIDE_FAILS && shown) { shown = false; return Action.HIDE }
        return Action.NONE
    }

    /** How long to wait before the next check. */
    fun nextDelayMs(now: Long): Long = when {
        !confirmed -> if (now - startedMs < 60_000L) 5_000L else if (now - startedMs < PATIENT_AFTER_MS) 10_000L else 60_000L
        fails > 0 -> 15_000L
        else -> INTERVAL_MS
    }

    /** One line for the status row and the diagnostic report. */
    fun words(now: Long): String = when {
        lastOutcome == null -> "Not checked yet"
        lastOutcome == AddressCheck.Outcome.ANSWERED -> if (lastMs >= 0) "Answered in $lastMs ms" else "Answering: your agent just used it"
        !confirmed && lastOutcome == AddressCheck.Outcome.NOT_PUBLISHED -> "Not live yet: Cloudflare has not published it (${ChatUi.waited(now - startedMs)})"
        !confirmed && lastOutcome == AddressCheck.Outcome.PUBLISHED_ELSEWHERE -> "Published, but this phone's DNS does not know it yet (${ChatUi.waited(now - startedMs)})"
        !confirmed -> "Not live yet: $lastDetail (${ChatUi.waited(now - startedMs)})"
        else -> "No answer for ${ChatUi.waited(now - failingSince)} ($lastDetail)"
    }

    /** What the bridge status says while a new address does not answer yet. */
    fun waitingState(now: Long): String = "New address, not live yet (${ChatUi.waited(now - startedMs)})"

    companion object {
        const val INTERVAL_MS = 60_000L
        /** Requests from the agent come through the same address, so a recent one is an answer already. */
        const val AGENT_PROOF_MS = 45_000L
        const val HIDE_FAILS = 2
        const val RESTART_FAILS = 3
        const val RESTART_AFTER_MS = 180_000L
        /** After a switch between Wi-Fi and mobile data the tunnel has this long to come back with the same address. */
        const val SETTLE_AFTER_CHANGE_MS = 300_000L
        /** An address that still has not answered after this long is checked once a minute, like any other. */
        const val PATIENT_AFTER_MS = 900_000L
    }
}
