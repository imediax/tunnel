package com.imediax.tunnel

import com.imediax.tunnel.contacts.ContactCrypto
import com.imediax.tunnel.contacts.PairedContact
import com.imediax.tunnel.contacts.RingInvitePayload
import com.imediax.tunnel.crypto.SecretCrypto
import com.imediax.tunnel.crypto.ShortCodeCrypto
import com.imediax.tunnel.crypto.TunnelCryptoException
import java.security.MessageDigest
import java.security.Signature
import javax.crypto.KeyGenerator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ContactCryptoTest {
    @Test
    fun contactCardRoundTripRejectsReusedKeyAndPrivateOrigin() {
        val alice = ContactCrypto.generateDeviceIdentity(nowSec = 1000L)
        val url = ContactCrypto.buildContactCardUrl("https://tunnel-me.web.app", alice)
        assertTrue(ContactCrypto.isLikelyContactCard(url))

        val parsed = ContactCrypto.parseContactCard(url)
        assertNotNull(parsed)
        assertEquals(alice.mailboxId, parsed!!.mailboxId)
        assertEquals(alice.sigPubB64u, parsed.sigPubB64u)
        assertEquals(alice.boxPubB64u, parsed.boxPubB64u)
        assertEquals(ContactCrypto.shortIdentityCode(alice.mailboxId), parsed.shortCode)

        val uriParsed = ContactCrypto.parseContactCard(
            "tunnel-contact:v1?sig=${alice.sigPubB64u}&box=${alice.boxPubB64u}",
        )
        assertNotNull(uriParsed)
        assertEquals(alice.mailboxId, uriParsed!!.mailboxId)

        // sig == box key reuse must be rejected
        try {
            ContactCrypto.deriveMailboxId(alice.sigPubB64u, alice.sigPubB64u)
            fail("Expected rejection for sig == box")
        } catch (_: TunnelCryptoException) {
            // Expected
        }
        assertNull(ContactCrypto.parseContactCard("https://tunnel-me.web.app/c/#sig=${alice.sigPubB64u}&box=${alice.sigPubB64u}"))
        assertNull(ContactCrypto.parseContactCard("http://127.0.0.1:8080/c/#sig=${alice.sigPubB64u}&box=${alice.boxPubB64u}", allowCleartextLocal = false))
    }

    @Test
    fun popRegistrationAndRotationSignaturesVerify() {
        val alice = ContactCrypto.generateDeviceIdentity()
        val fcmToken = "fcm-test-token-123"
        val (regSig, regTs) = ContactCrypto.signMailboxRegistration(alice, fcmToken, nowSec = 1_800_000_000L)
        val ah = SecretCrypto.buf2hex(MessageDigest.getInstance("SHA-256").digest(alice.authToken.toByteArray()))
        val fh = SecretCrypto.buf2hex(MessageDigest.getInstance("SHA-256").digest(fcmToken.toByteArray()))
        val pub = SecretCrypto.importRawPublicKey(SecretCrypto.validatePublicKeyB64u(alice.sigPubB64u))
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(pub)
        verifier.update("tunnel-mb-reg-v1|$ah|$fh|$regTs".toByteArray())
        assertTrue(verifier.verify(SecretCrypto.b642buf(regSig)))

        val newToken = ContactCrypto.generateMailboxAuthToken()
        assertTrue(newToken.length >= 43)
        val (rotSig, rotTs) = ContactCrypto.signMailboxTokenRotation(alice, alice.authToken, newToken, nowSec = 1_800_000_001L)
        val nh = SecretCrypto.buf2hex(MessageDigest.getInstance("SHA-256").digest(newToken.toByteArray()))
        val v2 = Signature.getInstance("SHA256withECDSA")
        v2.initVerify(pub)
        v2.update("tunnel-mb-rot-v1|$ah|$nh|$rotTs".toByteArray())
        assertTrue(v2.verify(SecretCrypto.b642buf(rotSig)))
    }

    @Test
    fun contactAddCodeV2IsDomainSeparatedFromRoomCodes() {
        val alice = ContactCrypto.generateDeviceIdentity()
        val code = "K7P4M-9X2NQ"
        val enc = ContactCrypto.encryptContactAddCode(code, alice)
        assertTrue(enc.iv.startsWith("tv2k:"))
        assertNotEquals(ShortCodeCrypto.deriveLookupId(code), enc.lookupId)

        val dec = ContactCrypto.decryptContactAddCode(code, enc.payload, enc.iv)
        assertEquals(alice.mailboxId, dec.mailboxId)
        assertEquals(alice.sigPubB64u, dec.sigPubB64u)
        assertEquals(alice.boxPubB64u, dec.boxPubB64u)
    }

    @Test
    fun sealedRingV2VerifiesSenderBindingsAndBlocklist() {
        val alice = ContactCrypto.generateDeviceIdentity()
        val bob = ContactCrypto.generateDeviceIdentity()
        val mallory = ContactCrypto.generateDeviceIdentity()
        val roomKp = SecretCrypto.generateKeyPair()
        val nowSec = 1_800_000_000L

        val bobAsContact = PairedContact(
            mailboxId = bob.mailboxId,
            nickname = "Bob",
            sigPubB64u = bob.sigPubB64u,
            boxPubB64u = bob.boxPubB64u,
            addedAtSec = nowSec,
        )
        val aliceAsContact = PairedContact(
            mailboxId = alice.mailboxId,
            nickname = "Alice",
            sigPubB64u = alice.sigPubB64u,
            boxPubB64u = alice.boxPubB64u,
            addedAtSec = nowSec,
        )
        val invite = RingInvitePayload(
            origin = "https://tunnel-me.web.app",
            roomId = "ValidRoomId123456",
            joinToken = "ValidJoinToken1234567890",
            hostPubB64u = roomKp.publicKeyB64u,
            passphraseRequired = false,
            ts = nowSec,
        )

        val sealed = ContactCrypto.sealRing(alice, bobAsContact, invite)
        assertTrue(sealed.iv.startsWith("tv1r:"))

        // Valid recipient with Alice in contacts accepts
        val verified = ContactCrypto.openAndVerifyRing(
            recipientIdentity = bob,
            contacts = listOf(aliceAsContact),
            ringId = sealed.ringId,
            ephemPubB64u = sealed.ephemPub,
            ciphertext = sealed.ciphertext,
            iv = sealed.iv,
            expiresAtSec = nowSec + 300,
            nowSec = nowSec + 10,
        )
        assertNotNull(verified)
        assertEquals("Alice", verified!!.contact.nickname)
        assertEquals("ValidRoomId123456", verified.invite.roomId)

        // v2 binds ringId: substituting a different ringId must fail verification
        val badRingId = ContactCrypto.openAndVerifyRingDetailed(
            recipientIdentity = bob,
            contacts = listOf(aliceAsContact),
            ringId = "DIFFERENT_RING_ID_1234",
            ephemPubB64u = sealed.ephemPub,
            ciphertext = sealed.ciphertext,
            iv = sealed.iv,
            expiresAtSec = nowSec + 300,
            nowSec = nowSec + 10,
        )
        assertNull(badRingId.ring)
        assertEquals("bad_signature", badRingId.rejectReason)

        // Blocked sender signature hash is rejected even for known contacts
        val blockedHash = ContactCrypto.sigPubHash(alice.sigPubB64u)
        val blockedRes = ContactCrypto.openAndVerifyRingDetailed(
            recipientIdentity = bob,
            contacts = listOf(aliceAsContact),
            ringId = sealed.ringId,
            ephemPubB64u = sealed.ephemPub,
            ciphertext = sealed.ciphertext,
            iv = sealed.iv,
            expiresAtSec = nowSec + 300,
            nowSec = nowSec + 10,
            blockedSigPubHashes = setOf(blockedHash),
        )
        assertNull(blockedRes.ring)
        assertEquals("blocked_sender", blockedRes.rejectReason)

        // Unknown sender rejected when strict mutual-pairing mode is enabled
        assertNull(
            ContactCrypto.openAndVerifyRing(
                recipientIdentity = bob,
                contacts = emptyList(),
                ringId = sealed.ringId,
                ephemPubB64u = sealed.ephemPub,
                ciphertext = sealed.ciphertext,
                iv = sealed.iv,
                expiresAtSec = nowSec + 300,
                nowSec = nowSec + 10,
                allowUnknownSenders = false,
            ),
        )

        // Unknown sender succeeds as unpaired when opted in
        val unpaired = ContactCrypto.openAndVerifyRing(
            recipientIdentity = bob,
            contacts = emptyList(),
            ringId = sealed.ringId,
            ephemPubB64u = sealed.ephemPub,
            ciphertext = sealed.ciphertext,
            iv = sealed.iv,
            expiresAtSec = nowSec + 300,
            nowSec = nowSec + 10,
            allowUnknownSenders = true,
        )
        assertNotNull(unpaired)
        assertEquals(false, unpaired!!.isKnownContact)
        assertEquals(alice.mailboxId, unpaired.contact.mailboxId)
        assertEquals(alice.boxPubB64u, unpaired.senderBoxPubB64u)
        assertTrue(unpaired.contact.nickname.startsWith("Unpaired ("))

        // Wrong recipient (Mallory) cannot decrypt
        assertNull(
            ContactCrypto.openAndVerifyRing(
                recipientIdentity = mallory,
                contacts = listOf(aliceAsContact),
                ringId = sealed.ringId,
                ephemPubB64u = sealed.ephemPub,
                ciphertext = sealed.ciphertext,
                iv = sealed.iv,
                expiresAtSec = nowSec + 300,
                nowSec = nowSec + 10,
            ),
        )

        // Stale / clock-skewed timestamp rejected
        assertNull(
            ContactCrypto.openAndVerifyRing(
                recipientIdentity = bob,
                contacts = listOf(aliceAsContact),
                ringId = sealed.ringId,
                ephemPubB64u = sealed.ephemPub,
                ciphertext = sealed.ciphertext,
                iv = sealed.iv,
                expiresAtSec = nowSec + 1000,
                nowSec = nowSec + 400,
            ),
        )
    }

    @Test
    fun vaultEnvelopeRoundTripsCleanly() {
        val kg = KeyGenerator.getInstance("AES")
        kg.init(256)
        val key = kg.generateKey()
        val sample = "{\"hello\":\"tunnel\"}".toByteArray(Charsets.UTF_8)
        val encrypted = ContactCrypto.encryptVaultBytes(key, sample)
        val decrypted = ContactCrypto.decryptVaultBytes(key, encrypted)
        assertArrayEquals(sample, decrypted)
    }
}
