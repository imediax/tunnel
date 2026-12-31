package com.imediax.tunnel

import com.imediax.tunnel.crypto.SecretCrypto
import com.imediax.tunnel.crypto.ShortCodeCrypto
import com.imediax.tunnel.crypto.TunnelCryptoException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ShortCodeCryptoTest {
    // Exact vector produced by static/shortcode.js (tunnel-code-v2, WebCrypto AES-256-GCM + 600k PBKDF2-SHA256)
    private val vecCode = "K7P4M9X2NQ"
    private val vecDisplay = "K7P4M-9X2NQ"
    private val vecLookupId = "9a6fb208f5a8b0af0ea3ee5b66b1f59f55b332f0c266e53be12eafc551fd8cd0"
    private val vecPayload =
        "T2MBH5z+kiVUyB19kgHZzoOYAMGwnyHsmp+O0kS+Qsb2nYU3lITGSSVS8rTGR5Y7RLsR05uEhbcvyURtCvZMgEffSUq/B19KTliTH801QQr9encrDxBl331HSszN7sIforJhCOS/RqPl/oyfnidOK4rXlfWNPA0HP90W0ftLrbXw15TXeqaopUILoc59WosusFC/ruh/o3VO+iNO5iPX59H2HOkv/KWulzN/ikc2rKFO272N"
    private val vecIv = "tv2c:ad09154d5234f81a0d52f2ef"

    @Test
    fun normalizeAndFormatRejectAmbiguousCharacters() {
        assertEquals("K7P4M9X2NQ", ShortCodeCrypto.normalizeShortCode(" k7p4m - 9x2nq "))
        assertEquals("K7P4M-9X2NQ", ShortCodeCrypto.formatShortCode("k7p4m9x2nq"))
        for (bad in listOf("0000000000", "1111111111", "IIIIIIIIII", "LLLLLLLLLL", "OOOOOOOOOO", "K7P4M9", "K7P4M9X2NQX", "")) {
            assertEquals("Should reject $bad", "", ShortCodeCrypto.normalizeShortCode(bad))
        }
    }

    @Test
    fun generateShortCodeUsesOnlyAllowedAlphabet() {
        repeat(25) {
            val code = ShortCodeCrypto.generateShortCode()
            assertEquals(10, code.length)
            assertTrue("Unexpected code $code", ShortCodeCrypto.CODE_RE.matches(code))
            assertFalse(code.any { it in "01ILO" })
        }
    }

    @Test
    fun crossPlatformVectorLookupAndDecryptMatchesWebCrypto() {
        assertEquals(vecLookupId, ShortCodeCrypto.deriveLookupId(vecDisplay))
        val bundle = ShortCodeCrypto.decryptBundle(
            code = "k7p4m-9x2nq",
            payload = vecPayload,
            iv = vecIv,
        )
        assertEquals("room_vector_tunnel_v2", bundle.roomId)
        assertEquals("JoinTok_Vector_1234567890", bundle.joinToken)
        assertTrue(bundle.hostPubB64u.isNotBlank())
        assertTrue(bundle.passphraseHint)

        // Re-encrypting the same payload with the vector's IV must yield identical ciphertext & lookupId
        val reencrypted = ShortCodeCrypto.encryptBundleWithIv(
            code = vecCode,
            roomId = bundle.roomId,
            joinToken = bundle.joinToken,
            hostPubB64u = bundle.hostPubB64u,
            passphraseRequired = bundle.passphraseHint,
            ivOverride = SecretCrypto.hex2buf(vecIv.removePrefix("tv2c:")),
        )
        assertEquals(vecLookupId, reencrypted.lookupId)
        assertEquals(vecDisplay, reencrypted.displayCode)
        assertEquals(vecIv, reencrypted.iv)
        assertEquals(vecPayload, reencrypted.payload)
    }

    @Test
    fun decryptRejectsWrongCodeLegacyIvAndInvalidFields() {
        try {
            ShortCodeCrypto.decryptBundle(
                code = "K7P4M9X2NP",
                payload = vecPayload,
                iv = vecIv,
            )
            fail("Expected decryption failure for wrong short code")
        } catch (_: TunnelCryptoException) {
            // Expected
        }
        try {
            ShortCodeCrypto.decryptBundle(
                code = vecCode,
                payload = vecPayload,
                iv = "tv1c:ad09154d5234f81a0d52f2ef",
            )
            fail("Expected rejection for legacy tv1c: IV")
        } catch (_: TunnelCryptoException) {
            // Expected
        }
        val badEnc = ShortCodeCrypto.encryptBundle(
            code = vecCode,
            roomId = "__reserved__",
            joinToken = "ValidJoinToken_1234567890",
            hostPubB64u = SecretCrypto.generateKeyPair().publicKeyB64u,
            passphraseRequired = false,
        )
        try {
            ShortCodeCrypto.decryptBundle(vecCode, badEnc.payload, badEnc.iv)
            fail("Expected rejection for reserved roomId inside bundle")
        } catch (_: TunnelCryptoException) {
            // Expected
        }
    }
}
