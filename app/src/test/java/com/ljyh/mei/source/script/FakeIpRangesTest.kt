package com.ljyh.mei.source.script

import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeIpRangesTest {
    @Test
    fun allowsProxyFakeIpButStillBlocksRealPrivateAddresses() {
        // Well-known local proxy fake-IP pools: IPv4 RFC2544 + IPv6 Clash/Mihomo default.
        for (fake in listOf("198.18.0.1", "198.19.255.255", "fdfe:dcba:9876::1", "fdfe:dcba:9876::abcd")) {
            ScriptNetworkPolicy.validateResolvedAddresses(listOf(InetAddress.getByName(fake)))
            assertTrue(fake, ScriptNetworkPolicy.isFakeIp(InetAddress.getByName(fake)))
        }
        assertFalse("198.18.0.1 stays non-public for real SSRF checks",
            ScriptNetworkPolicy.isPublicAddress(InetAddress.getByName("198.18.0.1")))
        // Real private / loopback / link-local / CGNAT / ULA must still be rejected.
        for (blocked in listOf("10.0.0.1", "192.168.1.1", "172.16.0.1", "100.64.0.1",
                "169.254.169.254", "127.0.0.1", "::1", "fc00::1", "fe80::1")) {
            assertEquals(blocked, SourceErrorCode.NETWORK, assertThrows(SourceException::class.java) {
                ScriptNetworkPolicy.validateResolvedAddresses(listOf(InetAddress.getByName(blocked)))
            }.code)
        }
    }

    @Test
    fun configuredExtraRangeIsHonoured() {
        try {
            ScriptNetworkPolicy.configureFakeIpRanges(true, listOf("10.20.0.0/16"))
            ScriptNetworkPolicy.validateResolvedAddresses(listOf(InetAddress.getByName("10.20.3.4")))
        } finally {
            ScriptNetworkPolicy.configureFakeIpRanges(true, emptyList())
        }
    }
}
