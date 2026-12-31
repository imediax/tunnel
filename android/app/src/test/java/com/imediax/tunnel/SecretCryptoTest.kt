package com.imediax.tunnel

import com.imediax.tunnel.crypto.Bip39Wordlist
import com.imediax.tunnel.crypto.CryptoErrorCode
import com.imediax.tunnel.crypto.DecryptedImage
import com.imediax.tunnel.crypto.EncryptedEnvelope
import com.imediax.tunnel.crypto.ImageCodec
import com.imediax.tunnel.crypto.SecretCrypto
import com.imediax.tunnel.crypto.TunnelCryptoException
import com.imediax.tunnel.data.TunnelApiClient
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SecretCryptoTest {
    private fun expectCode(expected: CryptoErrorCode, block: () -> Unit) {
        try {
            block()
            fail("Expected TunnelCryptoException($expected) but succeeded")
        } catch (e: TunnelCryptoException) {
            assertEquals(expected, e.code)
        }
    }

    @Test
    fun wordlistHas2048Words() {
        assertEquals(2048, Bip39Wordlist.WORDS.size)
        assertEquals("abandon", Bip39Wordlist.WORDS.first())
        assertEquals("zoo", Bip39Wordlist.WORDS.last())
    }

    @Test
    fun webCryptoCrossPlatformV2VectorsMatchBitForBit() {
        // Generated directly by Node + static/crypto.js (tunnel-v1)
        val roomId = "room_vector_tunnel_v1"
        val hostPubB64u = "BGZ1Vy5W_SGFyBS4sYn5VkW7Eby99zNhgBPtGIjZa8y4CD6r1oxeuLohA4FFFoZ_lHKsM-Yz-sOozg1fbnzTMuI"
        val guestPubB64u = "BKpOsS3et3IDZsgtSYrWwWc0I9jmR41UD4ZmXb-T2HvVem--yjDl0v3u342-O0HQ3GGigG7dIeSbNY0tcRTZAEI"
        val hostPkcs8 = "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgou6fX8x7aReMpP/Wt8CDWIMGITsgm2VKdMFQQUeviwahRANCAARmdVcuVv0hhcgUuLGJ+VZFuxG8vfczYYAT7RiI2WvMuAg+q9aMXri6IQOBRRaGf5RyrDPmM/rDqM4NX2580zLi"
        val guestPkcs8 = "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgYIPBoum8AjnnCmrlxVFJw2bC8khl6oEw/MOiHwcQ9l2hRANCAASqTrEt3rdyA2bILUmK1sFnNCPY5keNVA+GZl2/k9h71Xpvvsow5dL97t+NvjtB0NxhooBu3SHkmzWNLXEU2QBC"

        val hostPriv = SecretCrypto.importPkcs8PrivateKey(SecretCrypto.b642buf(hostPkcs8))
        val guestPriv = SecretCrypto.importPkcs8PrivateKey(SecretCrypto.b642buf(guestPkcs8))

        // 1. Passphrase-protected session (NFD normalizes to NFC)
        val androidGuest = SecretCrypto.createRatchetSession(
            role = "guest",
            roomId = roomId,
            selfPrivateKey = guestPriv,
            hostPubB64u = hostPubB64u,
            guestPubB64u = guestPubB64u,
            passphrase = "  cafe\u0301-cross-platform  ",
        )
        assertEquals("tackle · copy · drama · ring · cool · barrel", androidGuest.safetyCode)

        val h1 = EncryptedEnvelope(
            seq = 1,
            ciphertext = "YooxsB5DS3M76OfDvVuBLOoUC650v1piBiiO5/anzyBy4j6Gf/RfTsDwSBYt2EK0NJTTEBNgOlB+CRqC9FttBFHeyYuoGXyqkF8bQD1WCJFCWEMWvI/+ZdOP5AV+lFjmONBmy/W/1gaiMxqvGQ/a+wU435JCP+xRvY2NY/XmR62001ScgJocVGJ6Fd9sKkW8HEnofGAvjE0t6PyKEygbxA2q5uqK0ME33xHdeW1Ba2gBesGTuQzbSqtZy/5qmf1PIfdr/xSnNqmmo+G1unh6TRoDtmJL9sdKySbQdgjLa/WAzZfzgvMEh0tl/7mAD2K5GszU6Z56vQ5FlmDKNcViTJq6eWNFf8+WCRXox96bYtI=",
            iv = "tv1:d76f57ee7d82d7c469aee352",
        )
        val h2 = EncryptedEnvelope(
            seq = 2,
            ciphertext = "aIyH5xFcnOby1n3zw6Izja98xzP3TscKe2IXRBF9iNfk+/70IqYreK+a6qn8WR8O1le/UFtWXsdsqibjxFmlcjsUpOjylVdemw6Ay3DEA+8ilq6dbybd/8lS4kAcUqTVrqDz/7cKT9O1aP3RMzFnCdRzpwlnWvAyQ3RUSWGDN7X5JOQ6FfC+EIFjKnoKb6txDyWSQ3CXC0EPO8cVAKavY3yiV83h1M3m2mZKs1C/YF3wEFZbsGQ4jdm5puVGzUNogKjkB8/WD9+k/WPy4BiM4bKw3Vbkpg0PPycXlz0IXxvzRfPcLLVUYc6rBBNdKWx+GtH1l9Z8BayQvW4LoyTltCI0bzFSfvMXWG06O5fL8CU=",
            iv = "tv1:c0defdbb31d84748bc8863c3",
        )
        assertEquals("Hello tunnel-v1 café-cross-platform vector! \uD83D\uDD10", androidGuest.decryptMessage(h1).text)
        assertEquals("Second ratchet step tunnel-v1 message!", androidGuest.decryptMessage(h2).text)

        val androidHost = SecretCrypto.createRatchetSession(
            role = "host",
            roomId = roomId,
            selfPrivateKey = hostPriv,
            hostPubB64u = hostPubB64u,
            guestPubB64u = guestPubB64u,
            passphrase = "caf\u00e9-cross-platform",
        )
        assertEquals("tackle · copy · drama · ring · cool · barrel", androidHost.safetyCode)
        val g1 = EncryptedEnvelope(
            seq = 1,
            ciphertext = "Hw6hXNMR9uJwiVmQdF4dNEy6thn4Gcse7Zu2pmythDhWkps4UtPHkRfgdYUErwgMGiLQpNgETEnv0m9yr62MA26SgOHz4ybIb94aZPWB/cqhZpThszOZqRIqQ4N7VoZQE372Rmd8kAoa5i3RSTHtGb53eXsPgEPglw100pY6BOsldYPPrrAaw6jARkQrKPpXtNROe/RKXKYAeHW0by45plow5byKunZSzvVDmXcWEg3xzZy/jbWnu/fzD4tR5pFaHEXQcw/VfDoS/12vhLpYbnea41fC3usiA1q79lscpM1ZDmrSwuVUbljXCl26Nr1/hm8yZIcLtsaNbA64z13X6OrvX+M1pzrSe0hBXaWNq+A=",
            iv = "tv1:d59f4cedf8023c96355ff3d8",
        )
        assertEquals("Guest reply under tunnel-v1 transcript binding", androidHost.decryptMessage(g1).text)

        // 2. Zero-passphrase interoperability vector
        val noPassGuest = SecretCrypto.createRatchetSession(
            role = "guest",
            roomId = roomId,
            selfPrivateKey = guestPriv,
            hostPubB64u = hostPubB64u,
            guestPubB64u = guestPubB64u,
            passphrase = "",
        )
        assertEquals("vast · recipe · grocery · gate · tomorrow · prevent", noPassGuest.safetyCode)
        val np1 = EncryptedEnvelope(
            seq = 1,
            ciphertext = "xsIIgXtpDsVa8GdsG377j2zsAB1YKpvnFdbNXYJU08Jzz58Xw5NggqAy23kxlQ6/HKhe/unWXZijSrZAn3y0on7ytdsNs/Ag8bgLKqZx/kQ9L3LIAImJb4jjFotITLLZtOt+NNyHcAUzQoBCbWngztXphNySHdwkdIMClE4DvbYpP1y2K76K/U6si8+w4rynuYC6qvEkoeCn/kFJeP3kqklfcma3aEQqB3N/+zXUW3iJ4gQ07ZPGTM4KBMzD4o9Wag/YGpqSQkF6oL8nWQdYFiUO99mUdf6iSH3DbsgEGwrFodiGK3LCOnFvQNcmQN310w8ziIdtxdcir+IMlhPQk5/l6LO0oGIyYlJcdsYSYC4=",
            iv = "tv1:15f5434082eb786e41dc650e",
        )
        assertEquals("Hello tunnel-v1 no-pass vector \uD83D\uDE80", noPassGuest.decryptMessage(np1).text)

        // 3. Cross-platform WebCrypto -> Android inline photo vector (seq 2)
        val np2Photo = EncryptedEnvelope(
            seq = 2,
            ciphertext = "bhoGU+ITcUkl+QRB0+ixmhY9QnsIH3I74kU1z+3zVOFt5V/xxQm+KyxaRrLPVIx5waYinofQDPpMBLJeHTyk9L+656mpbtEVxPAmaDVeLWxWRM54jfvgk/b2HcE+pSs99z5I2+BWaK3spbweZWOUMhry7Yd+Y0jEGfIq9TwTMnlA2beCdu0pEAoYJ75awNFHnNTZoYW1to8f1piztg+ecrDejioqs8mrPp0vCg7s9IksCnoj9FMYvVcfGjYdDhKvoCP1ET/oSe3iBnnxu5DhxkgYayeuI1pi+K5P9dMUwx3EJ7U6QWyQO4ayhz2Ti6Wlq85/cFibuYmB/a9Kt9BdnKEm2CTpbnpJA/zvRunkiN0=",
            iv = "tv1:708c97c74e56f01f39dc86d0",
        )
        val decPhoto = noPassGuest.decryptMessage(np2Photo)
        assertEquals("Web->Android photo!", decPhoto.text)
        val decImg = requireNotNull(decPhoto.image)
        assertEquals("image/webp", decImg.mime)
        assertEquals(640, decImg.width)
        assertEquals(480, decImg.height)
        assertArrayEquals(
            byteArrayOf(
                0x52, 0x49, 0x46, 0x46, 0x10, 0x00, 0x00, 0x00,
                0x57, 0x45, 0x42, 0x50, 0x56, 0x50, 0x38, 0x20,
                0x04, 0x00, 0x00, 0x00, 0x01, 0x02, 0x03, 0x04,
            ),
            decImg.bytes,
        )
    }

    @Test
    fun bidirectionalRatchetReplayTamperAndCurveChecks() {
        val hostKp = SecretCrypto.generateKeyPair()
        val guestKp = SecretCrypto.generateKeyPair()
        assertEquals(64, hostKp.pubFingerprint.length)
        assertEquals(hostKp.pubFingerprint, SecretCrypto.computeFingerprint(hostKp.publicKeyB64u))

        val roomId = "AndroidUnitTestRoom123"
        val host = SecretCrypto.createRatchetSession(
            role = "host",
            roomId = roomId,
            selfPrivateKey = hostKp.privateKey,
            hostPubB64u = hostKp.publicKeyB64u,
            guestPubB64u = guestKp.publicKeyB64u,
            passphrase = "secret-pass",
        )
        val guest = SecretCrypto.createRatchetSession(
            role = "guest",
            roomId = roomId,
            selfPrivateKey = guestKp.privateKey,
            hostPubB64u = hostKp.publicKeyB64u,
            guestPubB64u = guestKp.publicKeyB64u,
            passphrase = "secret-pass",
        )
        assertEquals(host.safetyCode, guest.safetyCode)
        assertEquals(6, host.safetyCode.split(" · ").size)

        val m1 = host.encryptMessage("First message")
        val m2 = host.encryptMessage("Second message")
        val g1 = guest.encryptMessage("Guest reply")
        assertTrue(m1.iv.startsWith("tv1:"))

        assertEquals("First message", guest.decryptMessage(m1).text)
        assertEquals("Second message", guest.decryptMessage(m2).text)
        assertEquals("Guest reply", host.decryptMessage(g1).text)

        // Replay, skipped sequence, and legacy v1 IV rejected
        expectCode(CryptoErrorCode.SEQUENCE_ERROR) { guest.decryptMessage(m1) }
        expectCode(CryptoErrorCode.SEQUENCE_ERROR) { guest.decryptMessage(m2.copy(seq = 5)) }
        expectCode(CryptoErrorCode.ENVELOPE_ERROR) {
            guest.decryptMessage(m2.copy(seq = 3, iv = "bc1:${"00".repeat(12)}"))
        }

        // Tamper rejection does not corrupt ratchet state
        val m3 = host.encryptMessage("Still works after tamper")
        val tampered = m3.copy(ciphertext = "A".repeat(m3.ciphertext.length))
        expectCode(CryptoErrorCode.DECRYPT_ERROR) { guest.decryptMessage(tampered) }
        assertEquals("Still works after tamper", guest.decryptMessage(m3).text)

        // Wrong passphrase diverges Safety Code and fails decrypt
        val badGuest = SecretCrypto.createRatchetSession(
            role = "guest",
            roomId = roomId,
            selfPrivateKey = guestKp.privateKey,
            hostPubB64u = hostKp.publicKeyB64u,
            guestPubB64u = guestKp.publicKeyB64u,
            passphrase = "wrong-pass",
        )
        assertNotEquals(host.safetyCode, badGuest.safetyCode)
        expectCode(CryptoErrorCode.DECRYPT_ERROR) { badGuest.decryptMessage(m1) }

        // Self-ECDH and off-curve P-256 point rejected
        expectCode(CryptoErrorCode.ENVELOPE_ERROR) {
            SecretCrypto.createRatchetSession(
                role = "host",
                roomId = roomId,
                selfPrivateKey = hostKp.privateKey,
                hostPubB64u = hostKp.publicKeyB64u,
                guestPubB64u = hostKp.publicKeyB64u,
            )
        }
        val offCurve = ByteArray(65).apply { this[0] = 0x04; this[1] = 1; this[33] = 1 }
        expectCode(CryptoErrorCode.ENVELOPE_ERROR) { SecretCrypto.importRawPublicKey(offCurve) }

        // Overflow-safe unpadMessagePayload
        val overflowHeader = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN).putInt(Int.MAX_VALUE).array()
        expectCode(CryptoErrorCode.ENVELOPE_ERROR) { SecretCrypto.unpadMessagePayload(overflowHeader) }

        // Oversized text payload fails before mutating sendSeq
        val seqBefore = host.getSendSeq()
        expectCode(CryptoErrorCode.PAYLOAD_TOO_LARGE) {
            host.encryptMessage("X".repeat(SecretCrypto.MAX_TEXT_PLAINTEXT_BYTES + 100))
        }
        assertEquals(seqBefore, host.getSendSeq())

        // Inline E2EE photo round-trip (caption + captionless 400 KB JPEG) & strict magic-byte validation
        val webpBytes = ByteArray(64).apply {
            byteArrayOf(0x52, 0x49, 0x46, 0x46, 0x38, 0x00, 0x00, 0x00, 0x57, 0x45, 0x42, 0x50).copyInto(this)
        }
        val p1 = host.encryptMessage(
            text = "Android photo caption",
            image = DecryptedImage(bytes = webpBytes, mime = "image/webp", width = 1024, height = 768),
        )
        val dp1 = guest.decryptMessage(p1)
        assertEquals("Android photo caption", dp1.text)
        val dp1Img = requireNotNull(dp1.image)
        assertEquals("image/webp", dp1Img.mime)
        assertEquals(1024, dp1Img.width)
        assertEquals(768, dp1Img.height)
        assertArrayEquals(webpBytes, dp1Img.bytes)

        val largeJpeg = ByteArray(400_000).apply {
            this[0] = 0xFF.toByte()
            this[1] = 0xD8.toByte()
            this[2] = 0xFF.toByte()
            this[3] = 0xE0.toByte()
            this[size - 2] = 0xFF.toByte()
            this[size - 1] = 0xD9.toByte()
        }
        val p2 = host.encryptMessage(
            text = "",
            image = DecryptedImage(bytes = largeJpeg, mime = "image/jpeg", width = 1600, height = 1200),
        )
        assertTrue("Ciphertext exceeded 970,000 chars: ${p2.ciphertext.length}", p2.ciphertext.length <= 970_000)
        val dp2 = guest.decryptMessage(p2)
        assertEquals("", dp2.text)
        val dp2Img = requireNotNull(dp2.image)
        assertEquals("image/jpeg", dp2Img.mime)
        assertEquals(largeJpeg.size, dp2Img.bytes.size)

        val seqBeforeBadImg = host.getSendSeq()
        expectCode(CryptoErrorCode.ENVELOPE_ERROR) {
            host.encryptMessage(
                text = "svg",
                image = DecryptedImage("<svg/>".toByteArray(), "image/svg+xml", 100, 100),
            )
        }
        expectCode(CryptoErrorCode.ENVELOPE_ERROR) {
            host.encryptMessage(
                text = "spoof",
                image = DecryptedImage(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0, 0, 0, 0), "image/jpeg", 100, 100),
            )
        }
        val oversizeJpeg = ByteArray(SecretCrypto.MAX_IMAGE_BYTES + 1).apply {
            this[0] = 0xFF.toByte(); this[1] = 0xD8.toByte(); this[2] = 0xFF.toByte()
        }
        expectCode(CryptoErrorCode.PAYLOAD_TOO_LARGE) {
            host.encryptMessage(
                text = "too big",
                image = DecryptedImage(oversizeJpeg, "image/jpeg", 100, 100),
            )
        }
        assertEquals(seqBeforeBadImg, host.getSendSeq())

        // Wipe destroys session
        host.wipe()
        assertTrue(host.isWiped())
        expectCode(CryptoErrorCode.SESSION_WIPED) { host.encryptMessage("after wipe") }
    }

    @Test
    fun jpegExifOrientationParserHandlesLittleAndBigEndian() {
        // Minimal valid JPEG APP1 Exif header with Little-Endian ("II") Orientation = 6 (90 deg CW)
        val leExif = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), // SOI
            0xFF.toByte(), 0xE1.toByte(), // APP1
            0x00, 0x22, // segment length = 34
            'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0x00, 0x00,
            'I'.code.toByte(), 'I'.code.toByte(), // Little endian
            0x2A, 0x00, // TIFF magic 42
            0x08, 0x00, 0x00, 0x00, // IFD0 offset = 8
            0x01, 0x00, // 1 entry
            0x12, 0x01, // Tag 0x0112 (Orientation)
            0x03, 0x00, // Type SHORT (3)
            0x01, 0x00, 0x00, 0x00, // Count = 1
            0x06, 0x00, 0x00, 0x00, // Value = 6
            0x00, 0x00, 0x00, 0x00, // Next IFD = 0
            0xFF.toByte(), 0xD9.toByte(), // EOI
        )
        assertEquals(6, ImageCodec.parseJpegExifOrientation(leExif))

        // Big-Endian ("MM") Orientation = 8 (270 deg CW)
        val beExif = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xE1.toByte(),
            0x00, 0x22,
            'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0x00, 0x00,
            'M'.code.toByte(), 'M'.code.toByte(),
            0x00, 0x2A,
            0x00, 0x00, 0x00, 0x08,
            0x00, 0x01,
            0x01, 0x12,
            0x00, 0x03,
            0x00, 0x00, 0x00, 0x01,
            0x00, 0x08, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00,
            0xFF.toByte(), 0xD9.toByte(),
        )
        assertEquals(8, ImageCodec.parseJpegExifOrientation(beExif))

        // Non-JPEG or missing EXIF defaults to 1
        assertEquals(1, ImageCodec.parseJpegExifOrientation(byteArrayOf(0x52, 0x49, 0x46, 0x46)))
        assertEquals(1, ImageCodec.parseJpegExifOrientation(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())))
    }

    @Test
    fun canonicalBase64UrlAndShortWordlistFallback() {
        assertEquals(listOf(0.toByte()), SecretCrypto.b64u2buf("AA").toList())
        for (bad in listOf("AB", "AA=", "A+B", "A/B", "A", "")) {
            expectCode(CryptoErrorCode.ENVELOPE_ERROR) { SecretCrypto.b64u2buf(bad) }
        }
        val kp1 = SecretCrypto.generateKeyPair()
        val kp2 = SecretCrypto.generateKeyPair()
        val fallback = SecretCrypto.deriveSafetyCodeFromSeed(
            sasSeed = ByteArray(32) { 1 },
            hostRawPub = SecretCrypto.validatePublicKeyB64u(kp1.publicKeyB64u),
            guestRawPub = SecretCrypto.validatePublicKeyB64u(kp2.publicKeyB64u),
            words = emptyList(),
        )
        // 12 bytes = 24 hex chars = 6 groups of 4 hex chars separated by '-'
        assertEquals(29, fallback.length)
        assertEquals(6, fallback.split('-').size)
    }

    @Test
    fun parseInviteUrlAndNormalizeBaseUrlEnforceSecurity() {
        val kp = SecretCrypto.generateKeyPair()
        val url = "https://tunnel-me.web.app/r/RoomTestId123456#jt=MyJoinToken_12345&pub=${kp.publicKeyB64u}&p=1"
        val parsed = TunnelApiClient.parseInviteUrl(url)
        assertNotNull(parsed)
        assertEquals("https://tunnel-me.web.app", parsed!!.serverOrigin)
        assertEquals("RoomTestId123456", parsed.roomId)
        assertEquals("MyJoinToken_12345", parsed.joinToken)
        assertEquals(kp.publicKeyB64u, parsed.hostPubB64u)
        assertTrue(parsed.passphraseHint)

        // Reject invalid path, missing/short join token, invalid pubkey, and reserved Firestore ID
        assertNull(TunnelApiClient.parseInviteUrl("https://tunnel-me.web.app/not-a-room"))
        assertNull(TunnelApiClient.parseInviteUrl("https://tunnel-me.web.app/r/RoomTestId123456#jt=only"))
        assertNull(TunnelApiClient.parseInviteUrl("https://tunnel-me.web.app/r/RoomTestId123456#jt=short&pub=${kp.publicKeyB64u}"))
        assertNull(TunnelApiClient.parseInviteUrl("https://tunnel-me.web.app/r/RoomTestId123456#jt=MyJoinToken_12345&pub=${"A".repeat(87)}"))
        assertNull(TunnelApiClient.parseInviteUrl("https://tunnel-me.web.app/r/__reserved__#jt=MyJoinToken_12345&pub=${kp.publicKeyB64u}"))

        // Release URL normalization rejects cleartext and private/loopback literals
        assertEquals("https://tunnel-me.web.app", TunnelApiClient.normalizeBaseUrl("https://Tunnel-Me.web.app/"))
        assertEquals("http://localhost:8080", TunnelApiClient.normalizeBaseUrl("http://localhost:8080", allowCleartextLocal = true))
        for (bad in listOf(
            "http://tunnel-me.web.app",
            "https://localhost:8080",
            "https://127.0.0.1:8443",
            "https://169.254.169.254",
            "https://10.0.0.5",
            "https://192.168.1.10",
            "https://[::1]:8443",
            "https://user:pass@tunnel-me.web.app",
        )) {
            try {
                TunnelApiClient.normalizeBaseUrl(bad, allowCleartextLocal = false)
                fail("Expected IllegalArgumentException for $bad")
            } catch (_: IllegalArgumentException) {
                // Expected
            }
        }
    }
}
