package com.imediax.tunnel

import com.imediax.tunnel.data.TunnelApiClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class TunnelApiClientTest {
    @Test
    fun parseInviteUrlRejectsMalformedPercentEncodingWithoutCrashing() {
        assertNull(
            TunnelApiClient.parseInviteUrl(
                "https://tunnel-me.web.app/r/abcdefghijklmnop#jt=%ZZ&pub=%QQ",
            ),
        )
    }

    @Test
    fun extractInviteUrlTrimsTrailingPunctuation() {
        val raw = "Join me at (https://tunnel-me.web.app/r/abcdefghijklmnop#jt=1234567890abcdef&pub=AAAA)."
        assertEquals(
            "https://tunnel-me.web.app/r/abcdefghijklmnop#jt=1234567890abcdef&pub=AAAA",
            TunnelApiClient.extractInviteUrlFromText(raw),
        )
    }

    @Test
    fun normalizeBaseUrlRejectsNonEmptyPathsAndPrivateAddresses() {
        val rejected = listOf(
            "https://tunnel-me.web.app/api",
            "https://tunnel-me.web.app/sub/path/",
            "https://224.0.0.1",
            "https://240.0.0.1",
            "https://100.64.0.1",
            "https://172.16.0.1",
            "https://[::]",
            "https://[::1]",
            "https://[0:0:0:0:0:0:0:1]",
            "https://[::127.0.0.1]",
            "https://[::ffff:127.0.0.1]",
            "https://[::ffff:7f00:1]",
            "https://[::ffff:007f:0001]",
            "https://[::ffff:0a00:1]",
            "https://[::ffff:a00:1]",
            "https://[::ffff:ac10:1]",
            "https://[::ffff:c0a8:101]",
            "https://[::ffff:a9fe:101]",
            "https://[::ffff:6440:1]",
            "https://[::ffff:e000:1]",
            "https://[0:0:0:0:0:ffff:7f00:1]",
            "https://[fc00::1]",
            "https://[fd12:3456::1]",
            "https://[fe80::1]",
            "https://[ff02::1]",
            "https://[::ffff:0:0]",
            "https://[::ffff:bad]",
            "https://0177.0.0.1",
            "https://0x7f000001",
            "https://2130706433",
            "https://127.1",
            "https://localhost.",
            "https://127.0.0.1.",
        )
        for (url in rejected) {
            try {
                TunnelApiClient.normalizeBaseUrl(url, allowCleartextLocal = false)
                fail("Expected rejection for $url")
            } catch (_: IllegalArgumentException) {
                // Expected
            }
        }
        assertEquals(
            "https://tunnel-me.web.app",
            TunnelApiClient.normalizeBaseUrl("https://tunnel-me.web.app/", allowCleartextLocal = false),
        )
        // Public IPv4 mapped into IPv6 (160.0.0.1 = a000:1) must not be falsely rejected by prefix "a"
        assertEquals(
            "https://[::ffff:a000:1]",
            TunnelApiClient.normalizeBaseUrl("https://[::ffff:a000:1]", allowCleartextLocal = false),
        )
    }
}
