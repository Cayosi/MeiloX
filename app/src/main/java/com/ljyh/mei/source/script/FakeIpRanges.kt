package com.ljyh.mei.source.script

import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Dns

/**
 * Recognizes the synthetic addresses returned by local fake-IP proxies (Clash / Mihomo / sing-box / Surge ...), so the
 * SSRF address guard does not reject every request when the device is behind such a proxy.
 *
 * Fake-IP ranges are proxy configuration and therefore not fixed, so we combine three sources instead of hard-coding
 * one constant:
 *  1. well-known defaults: IPv4 198.18.0.0/15 (RFC 2544 benchmark range) and IPv6 fdfe:dcba:9876::/64
 *     (Clash / Mihomo / sing-box default);
 *  2. runtime self-probe: a fake-IP proxy answers even for a non-existent domain, so resolving a random `*.invalid`
 *     host through the system resolver reveals the actual synthetic range (assumed /16 for IPv4, /64 for IPv6);
 *  3. user configuration: an on/off switch and extra CIDRs supplied from settings.
 *
 * This is only a compatibility exemption. [ScriptNetworkPolicy.isPublicAddress] still rejects real private, loopback,
 * link-local, CGNAT and ULA addresses, and TLS hostname verification remains the real trust boundary.
 */
internal object FakeIpRanges {
    private class Prefix(private val raw: ByteArray, private val bits: Int) {
        fun matches(address: InetAddress): Boolean {
            val candidate = address.address
            if (candidate.size != raw.size) return false
            val full = bits / 8
            for (i in 0 until full) if (candidate[i] != raw[i]) return false
            val remainder = bits % 8
            if (remainder != 0) {
                val mask = (0xFF shl (8 - remainder)) and 0xFF
                if ((candidate[full].toInt() and mask) != (raw[full].toInt() and mask)) return false
            }
            return true
        }

        fun key(): String = raw.joinToString(",") { (it.toInt() and 255).toString() } + "/" + bits
    }

    private val defaults: List<Prefix> = listOfNotNull(parse("198.18.0.0/15"), parse("fdfe:dcba:9876::/64"))

    @Volatile private var allowLocalProxyFakeIp: Boolean = true
    private val extra = AtomicReference<List<Prefix>>(emptyList())
    private val probed = AtomicReference<List<Prefix>>(emptyList())
    private val lastProbeAt = AtomicLong(0L)
    @Volatile private var probing = false
    private val probeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "fake-ip-probe").apply { isDaemon = true }
    }

    private const val PROBE_TTL_MS = 10 * 60 * 1000L

    fun configure(allowLocalProxyFakeIp: Boolean, extraCidrs: Collection<String>) {
        this.allowLocalProxyFakeIp = allowLocalProxyFakeIp
        extra.set(extraCidrs.mapNotNull { parse(it) })
    }

    fun isFakeIp(address: InetAddress): Boolean {
        if (!allowLocalProxyFakeIp) return false
        scheduleProbe()
        return defaults.any { it.matches(address) } ||
            extra.get().any { it.matches(address) } ||
            probed.get().any { it.matches(address) }
    }

    private fun scheduleProbe() {
        val now = System.currentTimeMillis()
        if (probing || now - lastProbeAt.get() < PROBE_TTL_MS) return
        probing = true
        probeExecutor.execute {
            try {
                val host = "probe-${UUID.randomUUID()}.invalid"
                val answers = runCatching { Dns.SYSTEM.lookup(host) }.getOrDefault(emptyList())
                if (answers.isNotEmpty()) {
                    probed.set(answers.mapNotNull(::derivePrefix).distinctBy { it.key() })
                }
            } finally {
                lastProbeAt.set(System.currentTimeMillis())
                probing = false
            }
        }
    }

    private fun derivePrefix(address: InetAddress): Prefix? = when (address.address.size) {
        4 -> Prefix(address.address.copyOf(), 16)
        16 -> Prefix(address.address.copyOf(), 64)
        else -> null
    }

    private fun parse(cidr: String): Prefix? {
        val value = cidr.trim()
        if (value.isEmpty()) return null
        val slash = value.indexOf('/')
        val host = if (slash >= 0) value.substring(0, slash) else value
        val raw = runCatching { InetAddress.getByName(host).address }.getOrNull() ?: return null
        val declaredBits = if (slash >= 0) value.substring(slash + 1).toIntOrNull() ?: return null else raw.size * 8
        if (declaredBits < 0 || declaredBits > raw.size * 8) return null
        return Prefix(raw, declaredBits)
    }
}
