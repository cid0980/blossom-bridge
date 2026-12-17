package com.cid0980.workspacechat

import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import java.security.MessageDigest
import java.util.Base64

/**
 * A second way in for the time Cloudflare has not published a new address yet: an SSH tunnel to
 * localhost.run, a free service that gives the bridge a second public name. It is used only when its
 * switch in Settings is on, because a second company then carries the messages and the token.
 *
 * The connection is made only to the server whose key is pinned here. A different key is refused, so the
 * route stays closed until an app update carries the new key.
 */
internal class SecondRoute(private val port: Int, private val pinned: ByteArray = Base64.getDecoder().decode(HOST_KEY), private val log: (String) -> Unit = {}) {
    @Volatile private var session: Session? = null
    @Volatile private var channel: ChannelShell? = null

    /** Opens the tunnel and returns its public address. Throws when the service refuses, changed its key or names no address. */
    fun open(timeoutMs: Long = ADDRESS_TIMEOUT_MS): String {
        close()
        val jsch = JSch()
        jsch.hostKeyRepository = object : HostKeyRepository {
            override fun check(host: String?, key: ByteArray?): Int =
                if (key != null && MessageDigest.isEqual(key, pinned)) HostKeyRepository.OK else HostKeyRepository.CHANGED
            override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
            override fun remove(host: String?, type: String?) = Unit
            override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
            override fun getKnownHostsRepositoryID(): String = "pinned"
            override fun getHostKey(): Array<HostKey> = emptyArray()
            override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
        }
        val opened = jsch.getSession(USER, HOST, 22).apply {
            setConfig("StrictHostKeyChecking", "yes")
            // Only what this server is known to offer, so nothing weaker can be negotiated.
            setConfig("kex", "diffie-hellman-group16-sha512,diffie-hellman-group14-sha256")
            setConfig("server_host_key", "rsa-sha2-512,rsa-sha2-256")
            setConfig("cipher.s2c", "aes256-ctr,aes128-ctr"); setConfig("cipher.c2s", "aes256-ctr,aes128-ctr")
            setConfig("mac.s2c", "hmac-sha2-256,hmac-sha2-512"); setConfig("mac.c2s", "hmac-sha2-256,hmac-sha2-512")
            // The list above is fixed, so there is nothing to probe for at start.
            setConfig("CheckCiphers", ""); setConfig("CheckKexes", ""); setConfig("CheckSignatures", ""); setConfig("CheckMacs", "")
            // The service asks for no key and no password.
            setConfig("PreferredAuthentications", "none")
            setServerAliveInterval(30_000)
            setServerAliveCountMax(2)
            setDaemonThread(true)
        }
        session = opened
        try {
            opened.connect(CONNECT_TIMEOUT_MS)
            // The service forwards its port 80 to the bridge on this phone, which still asks for the token.
            opened.setPortForwardingR(80, "127.0.0.1", port)
            val shell = opened.openChannel("shell") as ChannelShell
            shell.setPty(false)
            val output = shell.inputStream
            channel = shell
            shell.connect()
            val found = Object()
            var address: String? = null
            // The service prints the address and then keeps talking for as long as the tunnel is open.
            Thread({
                val chunk = ByteArray(2048)
                var tail = ""
                try {
                    while (true) {
                        val read = output.read(chunk)
                        if (read < 0) break
                        if (address != null) continue
                        tail = (tail + String(chunk, 0, read, Charsets.ISO_8859_1)).takeLast(TAIL_CHARS)
                        address(tail)?.let { synchronized(found) { address = it; found.notifyAll() } }
                    }
                } catch (_: Exception) {
                    // The tunnel closed.
                }
                synchronized(found) { found.notifyAll() }
            }, "second-route-output").apply { isDaemon = true }.start()
            val deadline = System.currentTimeMillis() + timeoutMs
            synchronized(found) {
                while (address == null && opened.isConnected) {
                    val left = deadline - System.currentTimeMillis()
                    if (left <= 0) break
                    found.wait(minOf(left, 500L))
                }
            }
            return address ?: throw IllegalStateException("localhost.run named no address")
        } catch (e: Exception) {
            log("Second route: ${e.message?.take(120) ?: e.javaClass.simpleName}")
            close()
            throw e
        }
    }

    fun alive(): Boolean = session?.isConnected == true && channel?.isClosed == false

    fun close() {
        runCatching { channel?.disconnect() }
        runCatching { session?.disconnect() }
        channel = null
        session = null
    }

    companion object {
        const val HOST = "localhost.run"
        const val USER = "nokey"
        /** Setting: off until the user turns it on. */
        const val KEY = "second_route"
        /** The RSA key localhost.run identifies itself with. A server with another key is not connected to. */
        const val HOST_KEY =
            "AAAAB3NzaC1yc2EAAAADAQABAAABAQC3lJnhW1oCXuAYV9IBdcJA+Vx7AHL5S/ZQvV2fhceOAPgO2kNQZla6xvUwoE4iw" +
            "8lYu3zoE1KtieCU9yInWOVI6W/wFaT/ETH1tn55T2FVsK/zaxPiHZVJGLPPdEEid0vS2p1JDfc9onZ0pNSHLl1QusIOeM" +
            "UyZ2bUMMLLgw46KOT9S3s/LmxgoJ3PocVUn5rVXz/Dng7Y8jYNe4IFrZOAUsi7hNBa+OYja6ceefpDvNDEJ1BdhbYfGol" +
            "BdNA7f+FNl0kfaWru4Cblr843wBe2ckO/sNqgeAMXO/qH+SSgQxUXF2AgAw+TGp3yCIyYoOPvOgvcPsQziJLmDbUuQpnH"
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val ADDRESS_TIMEOUT_MS = 20_000L
        private const val TAIL_CHARS = 4096
        /** The main address has to be missing for this long before the second route opens: most restarts are shorter. */
        const val OPEN_AFTER_MS = 30_000L
        /** After the main address is live the second route stays for this long, so an agent on it can move over. */
        const val KEEP_AFTER_LIVE_MS = 5 * 60_000L
        private val ADDRESS = Regex("https://[a-z0-9][a-z0-9.-]*\\.lhr\\.life")

        /** The public address in what the service printed, or null. */
        fun address(text: String): String? = ADDRESS.find(text)?.value

        /** True for a request that came in through the second route: the service passes its own name as the host. */
        fun isSecondHost(host: String?): Boolean =
            host != null && host.trim().lowercase().substringBefore(':').endsWith(".lhr.life")

        /**
         * Whether the second route should be open. Without a live main address it opens after [OPEN_AFTER_MS];
         * with one it only stays open, for [KEEP_AFTER_LIVE_MS]. [sinceMs] is the time since the main address
         * last changed between live and not live.
         */
        fun wanted(enabled: Boolean, mainLive: Boolean, sinceMs: Long, open: Boolean): Boolean = when {
            !enabled -> false
            mainLive -> open && sinceMs < KEEP_AFTER_LIVE_MS
            else -> open || sinceMs >= OPEN_AFTER_MS
        }
    }
}
