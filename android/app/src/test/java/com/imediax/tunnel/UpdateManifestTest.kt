package com.imediax.tunnel

import com.imediax.tunnel.crypto.SecretCrypto
import com.imediax.tunnel.update.UpdateManifest
import com.imediax.tunnel.update.UpdateStatus
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class UpdateManifestTest {
    private val validSha = "a".repeat(64)
    private val baseOrigin = "https://tunnel-me.web.app"

    private fun makeSignedManifest(origin: String, minSupported: Int = 2): Pair<UpdateManifest, String> {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val kp = kpg.generateKeyPair()
        val pubB64u = SecretCrypto.buf2b64u(SecretCrypto.exportRawPublicKey(kp.public))
        val unsigned = UpdateManifest(
            versionCode = 4,
            versionName = "1.2.0",
            apkUrl = "$origin/downloads/tunnel-v1.2.0.apk",
            sha256 = validSha.uppercase(),
            changelog = "Security hardening",
            minSupportedVersionCode = minSupported,
        )
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(kp.private)
        signer.update(unsigned.canonicalSigningPayload())
        val sig = SecretCrypto.buf2b64(signer.sign())
        return unsigned.copy(manifestSig = sig) to pubB64u
    }

    @Test
    fun officialManifestPubKeyIsValidP256() {
        val raw = SecretCrypto.validatePublicKeyB64u(UpdateManifest.OFFICIAL_MANIFEST_PUB_B64U)
        assertEquals(65, raw.size)
        assertEquals(64, UpdateManifest.OFFICIAL_RELEASE_CERT_SHA256.length)
    }

    @Test
    fun validSignedManifestEvaluatesUpToDateOptionalAndForce() {
        val (signed, pubB64u) = makeSignedManifest(baseOrigin, minSupported = 2)
        val m = signed.validate(baseOrigin, manifestPubB64u = pubB64u)

        assertEquals(validSha, m.sha256)
        assertTrue(m.verifySignature(pubB64u))
        assertEquals(UpdateStatus.UP_TO_DATE, m.evaluate(4, baseOrigin, pubB64u))
        assertEquals(UpdateStatus.UP_TO_DATE, m.evaluate(5, baseOrigin, pubB64u))
        assertEquals(UpdateStatus.OPTIONAL_UPDATE, m.evaluate(2, baseOrigin, pubB64u))
        assertEquals(UpdateStatus.FORCE_UPDATE, m.evaluate(1, baseOrigin, pubB64u))
    }

    @Test
    fun rejectsUnsignedOfficialManifestAndCapsUnsignedCustomRelay() {
        val unsignedOfficial = UpdateManifest(
            versionCode = 4,
            versionName = "1.2.0",
            apkUrl = "$baseOrigin/downloads/tunnel-v1.2.0.apk",
            sha256 = validSha,
            minSupportedVersionCode = 4,
        )
        try {
            unsignedOfficial.validate(baseOrigin)
            fail("Expected SecurityException for unsigned official manifest")
        } catch (_: SecurityException) {
            // Expected
        }

        val customOrigin = "https://relay.example.com"
        val unsignedCustom = UpdateManifest(
            versionCode = 9,
            versionName = "9.0.0",
            apkUrl = "$customOrigin/downloads/tunnel-v9.0.0.apk",
            sha256 = validSha,
            minSupportedVersionCode = 9,
        ).validate(customOrigin)
        assertEquals(
            UpdateStatus.OPTIONAL_UPDATE,
            unsignedCustom.evaluate(currentVersionCode = 4, serverBaseUrl = customOrigin),
        )
    }

    @Test
    fun rejectsCrossOriginApkUrl() {
        val m = UpdateManifest(
            versionCode = 2,
            versionName = "1.1.0",
            apkUrl = "https://evil.example.com/downloads/tunnel-v1.1.0.apk",
            sha256 = validSha,
        )
        assertThrowsIllegal { m.validate(baseOrigin) }
    }

    @Test
    fun rejectsInvalidPathTraversalQueryAndChecksum() {
        assertThrowsIllegal {
            UpdateManifest(
                versionCode = 2,
                versionName = "1.1.0",
                apkUrl = "https://tunnel-me.web.app/downloads/../evil.apk",
                sha256 = validSha,
            ).validate(baseOrigin)
        }
        assertThrowsIllegal {
            UpdateManifest(
                versionCode = 2,
                versionName = "1.1.0",
                apkUrl = "https://tunnel-me.web.app/downloads/tunnel-v1.1.0.apk?x=1",
                sha256 = validSha,
            ).validate(baseOrigin)
        }
        assertThrowsIllegal {
            UpdateManifest(
                versionCode = 2,
                versionName = "1.1.0",
                apkUrl = "https://tunnel-me.web.app/other/tunnel.apk",
                sha256 = validSha,
            ).validate(baseOrigin)
        }
        assertThrowsIllegal {
            UpdateManifest(
                versionCode = 2,
                versionName = "1.1.0",
                apkUrl = "https://tunnel-me.web.app/downloads/tunnel-v1.1.0.apk",
                sha256 = "not-a-sha256",
            ).validate(baseOrigin)
        }
        assertThrowsIllegal {
            UpdateManifest(
                versionCode = 2,
                versionName = "1.1.0",
                apkUrl = "https://tunnel-me.web.app/downloads/tunnel-v1.1.0.apk",
                sha256 = validSha,
                minSupportedVersionCode = 5,
            ).validate(baseOrigin)
        }
    }

    private fun assertThrowsIllegal(block: () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // Expected
        }
    }
}
