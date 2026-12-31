package com.imediax.tunnel.contacts

import com.imediax.tunnel.crypto.CryptoErrorCode
import com.imediax.tunnel.crypto.SecretCrypto
import com.imediax.tunnel.crypto.ShortCodeCrypto
import com.imediax.tunnel.crypto.TunnelCryptoException
import com.imediax.tunnel.data.TunnelApiClient
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class DeviceIdentity(
    val mailboxId: String,
    val authToken: String,
    val sigPubB64u: String,
    val sigPrivPkcs8B64: String,
    val boxPubB64u: String,
    val boxPrivPkcs8B64: String,
    val createdAtSec: Long,
    val lastSyncedFcmToken: String = "",
    val registeredServerUrl: String = "",
    val lastFcmSyncAtSec: Long = 0L,
)

@Serializable
data class PairedContact(
    val mailboxId: String,
    val nickname: String,
    val sigPubB64u: String,
    val boxPubB64u: String,
    val addedAtSec: Long,
)

@Serializable
data class VaultData(
    val identity: DeviceIdentity,
    val contacts: List<PairedContact> = emptyList(),
    val blockedSigPubHashes: List<String> = emptyList(),
)

data class ParsedContactCard(
    val sigPubB64u: String,
    val boxPubB64u: String,
    val mailboxId: String,
    val shortCode: String,
    val serverOrigin: String? = null,
)

@Serializable
data class RingInvitePayload(
    val origin: String,
    @SerialName("r") val roomId: String,
    @SerialName("jt") val joinToken: String,
    @SerialName("pub") val hostPubB64u: String,
    @SerialName("p") val passphraseRequired: Boolean = false,
    val ts: Long,
)

@Serializable
private data class RingOuterEnvelope(
    val s: String,
    val sig: String,
    val p: String,
    val sb: String = "",
    val v: Int = 1,
)

data class SealedRingEnvelope(
    val ringId: String,
    val ephemPub: String,
    val ciphertext: String,
    val iv: String,
)

data class VerifiedIncomingRing(
    val ringId: String,
    val contact: PairedContact,
    val invite: RingInvitePayload,
    val expiresAtSec: Long,
    val isKnownContact: Boolean = true,
    val senderBoxPubB64u: String = "",
)

data class RingOpenResult(
    val ring: VerifiedIncomingRing? = null,
    val rejectReason: String = "",
)

data class EncryptedContactAddCode(
    val code: String,
    val displayCode: String,
    val lookupId: String,
    val payload: String,
    val iv: String,
)

@Serializable
private data class ContactCardWirePayload(
    val sig: String,
    val box: String,
)

/**
 * Pure JVM Kotlin zero-knowledge cryptography for Paired Contacts + FCM Ring.
 *
 * Security invariants:
 * - Separate EC P-256 keys for ECDSA signatures (`sig`) and ECDH ring sealing (`box`).
 * - Rejects `sig == box` key reuse across derivation, card parsing, and ring opening.
 * - Opaque `mailboxId = SHA-256("tunnel-mb-v1|" || rawSigPub || rawBoxPub)` reveals zero identity.
 * - Incoming rings are ECIES-encrypted (ephemeral ECDH + HKDF-SHA256 + AES-256-GCM with AAD)
 *   and ECDSA-signed (`v2` binds `recipientMailboxId`, `ringId`, `ephemPub`, `senderBoxPub`, payload).
 * - Contact add codes use domain-separated 600k PBKDF2 + AES-256-GCM (`tv2k:`).
 */
object ContactCrypto {
    private const val VAULT_AAD = "tunnel-vault-v1"
    private const val RING_IV_PREFIX = "tv1r:"
    private const val CONTACT_CODE_IV_PREFIX = "tv2k:"
    private const val MAX_RING_CLOCK_SKEW_SEC = 360L
    private const val CONTACT_CODE_PBKDF2_ITERATIONS = 600_000
    private val ROOM_ID_REGEX = Regex("""^(?!__.*__$)[A-Za-z0-9_-]{12,64}$""")
    private val JOIN_TOKEN_REGEX = Regex("""^[A-Za-z0-9_-]{16,128}$""")
    private val PUB_REGEX = Regex("""^[A-Za-z0-9_-]{87}$""")
    private val secureRandom = SecureRandom()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun sha256Hex(text: String): String =
        SecretCrypto.buf2hex(sha256(text.toByteArray(Charsets.UTF_8)))

    private fun concatBytes(vararg arrays: ByteArray): ByteArray {
        val total = arrays.sumOf { it.size }
        val out = ByteArray(total)
        var offset = 0
        for (arr in arrays) {
            System.arraycopy(arr, 0, out, offset, arr.size)
            offset += arr.size
        }
        return out
    }

    private fun hmacSha256(keyBytes: ByteArray, dataBytes: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(keyBytes, "HmacSHA256"))
        return mac.doFinal(dataBytes)
    }

    private fun hkdfSha256(
        ikm: ByteArray,
        salt: ByteArray,
        infoBytes: ByteArray,
        lengthBytes: Int = 32,
    ): ByteArray {
        val actualSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(actualSalt, ikm)
        val out = ByteArray(lengthBytes)
        var previous = ByteArray(0)
        var offset = 0
        var counter: Byte = 1
        try {
            while (offset < lengthBytes) {
                val input = concatBytes(previous, infoBytes, byteArrayOf(counter))
                val block = hmacSha256(prk, input)
                SecretCrypto.zeroize(input)
                val toCopy = minOf(block.size, lengthBytes - offset)
                System.arraycopy(block, 0, out, offset, toCopy)
                offset += toCopy
                SecretCrypto.zeroize(previous)
                previous = block
                counter = (counter + 1).toByte()
            }
            return out
        } finally {
            SecretCrypto.zeroize(prk)
            SecretCrypto.zeroize(previous)
        }
    }

    private fun destroyQuietly(key: PrivateKey?) {
        if (key == null) return
        try {
            key.destroy()
        } catch (_: Throwable) {
            // Standard JVM EC private keys may throw DestroyFailedException / UnsupportedOperationException
        }
    }

    private fun importPkcs8PrivateKey(pkcs8B64: String): PrivateKey {
        val bytes = SecretCrypto.b642buf(pkcs8B64)
        return try {
            KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(bytes))
        } catch (e: Exception) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid EC private key.", e)
        } finally {
            SecretCrypto.zeroize(bytes)
        }
    }

    private fun generateEcKeyPair(): java.security.KeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), secureRandom)
        return kpg.generateKeyPair()
    }

    fun sigPubHash(sigPubB64u: String): String =
        SecretCrypto.buf2hex(sha256(SecretCrypto.validatePublicKeyB64u(sigPubB64u)))

    fun deriveMailboxId(sigPubB64u: String, boxPubB64u: String): String {
        val rawSig = SecretCrypto.validatePublicKeyB64u(sigPubB64u)
        val rawBox = SecretCrypto.validatePublicKeyB64u(boxPubB64u)
        if (rawSig.contentEquals(rawBox)) {
            throw TunnelCryptoException(
                CryptoErrorCode.ENVELOPE_ERROR,
                "Signing and encryption keys must differ.",
            )
        }
        val input = concatBytes("tunnel-mb-v1|".toByteArray(Charsets.UTF_8), rawSig, rawBox)
        return try {
            SecretCrypto.buf2hex(sha256(input))
        } finally {
            SecretCrypto.zeroize(input)
        }
    }

    fun shortIdentityCode(mailboxId: String): String {
        val clean = mailboxId.trim().uppercase()
        return if (clean.length >= 8) {
            "${clean.substring(0, 4)}-${clean.substring(4, 8)}"
        } else {
            clean
        }
    }

    fun generateDeviceIdentity(nowSec: Long = System.currentTimeMillis() / 1000L): DeviceIdentity {
        val sigKp = generateEcKeyPair()
        val boxKp = generateEcKeyPair()
        val sigPubB64u = SecretCrypto.buf2b64u(SecretCrypto.exportRawPublicKey(sigKp.public))
        val boxPubB64u = SecretCrypto.buf2b64u(SecretCrypto.exportRawPublicKey(boxKp.public))
        val authBytes = ByteArray(32).also { secureRandom.nextBytes(it) }
        val sigPrivBytes = sigKp.private.encoded
        val boxPrivBytes = boxKp.private.encoded
        return try {
            DeviceIdentity(
                mailboxId = deriveMailboxId(sigPubB64u, boxPubB64u),
                authToken = SecretCrypto.buf2b64u(authBytes),
                sigPubB64u = sigPubB64u,
                sigPrivPkcs8B64 = SecretCrypto.buf2b64(sigPrivBytes),
                boxPubB64u = boxPubB64u,
                boxPrivPkcs8B64 = SecretCrypto.buf2b64(boxPrivBytes),
                createdAtSec = nowSec,
            )
        } finally {
            SecretCrypto.zeroize(authBytes)
            SecretCrypto.zeroize(sigPrivBytes)
            SecretCrypto.zeroize(boxPrivBytes)
            destroyQuietly(sigKp.private)
            destroyQuietly(boxKp.private)
        }
    }

    fun generateMailboxAuthToken(): String {
        val authBytes = ByteArray(32).also { secureRandom.nextBytes(it) }
        return try {
            SecretCrypto.buf2b64u(authBytes)
        } finally {
            SecretCrypto.zeroize(authBytes)
        }
    }

    fun signMailboxRegistration(
        identity: DeviceIdentity,
        fcmToken: String,
        nowSec: Long = System.currentTimeMillis() / 1000L,
    ): Pair<String, Long> {
        val authHash = sha256Hex(identity.authToken)
        val fcmHash = sha256Hex(fcmToken.trim())
        val sigInput = "tunnel-mb-reg-v1|$authHash|$fcmHash|$nowSec".toByteArray(Charsets.UTF_8)
        val priv = importPkcs8PrivateKey(identity.sigPrivPkcs8B64)
        return try {
            val signer = Signature.getInstance("SHA256withECDSA")
            signer.initSign(priv, secureRandom)
            signer.update(sigInput)
            SecretCrypto.buf2b64(signer.sign()) to nowSec
        } finally {
            SecretCrypto.zeroize(sigInput)
            destroyQuietly(priv)
        }
    }

    fun signMailboxTokenRotation(
        identity: DeviceIdentity,
        oldAuthToken: String,
        newAuthToken: String,
        nowSec: Long = System.currentTimeMillis() / 1000L,
    ): Pair<String, Long> {
        val oldHash = sha256Hex(oldAuthToken)
        val newHash = sha256Hex(newAuthToken)
        val sigInput = "tunnel-mb-rot-v1|$oldHash|$newHash|$nowSec".toByteArray(Charsets.UTF_8)
        val priv = importPkcs8PrivateKey(identity.sigPrivPkcs8B64)
        return try {
            val signer = Signature.getInstance("SHA256withECDSA")
            signer.initSign(priv, secureRandom)
            signer.update(sigInput)
            SecretCrypto.buf2b64(signer.sign()) to nowSec
        } finally {
            SecretCrypto.zeroize(sigInput)
            destroyQuietly(priv)
        }
    }

    fun buildContactCardUrl(baseUrl: String, identity: DeviceIdentity): String {
        val cleanBase = baseUrl.trimEnd('/')
        val sig = URLEncoder.encode(identity.sigPubB64u, "UTF-8")
        val box = URLEncoder.encode(identity.boxPubB64u, "UTF-8")
        return "$cleanBase/c/#sig=$sig&box=$box"
    }

    fun isLikelyContactCard(raw: String): Boolean {
        val trimmed = raw.trim()
        return trimmed.contains("/c/#") || trimmed.startsWith("tunnel-contact:v1?", ignoreCase = true)
    }

    fun parseContactCard(raw: String, allowCleartextLocal: Boolean = false): ParsedContactCard? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > 2048) return null
        val paramString: String
        val serverOrigin: String?
        if (trimmed.startsWith("tunnel-contact:v1?", ignoreCase = true)) {
            paramString = trimmed.substringAfter('?', "")
            serverOrigin = null
        } else {
            val uri = try {
                URI(trimmed)
            } catch (_: Exception) {
                return null
            }
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "https" && scheme != "http") return null
            val path = uri.rawPath.orEmpty()
            if (path != "/c/" && path != "/c" && !path.startsWith("/c/")) return null
            paramString = uri.rawFragment ?: return null
            val host = uri.host?.lowercase() ?: return null
            val rawOrigin = buildString {
                append(scheme).append("://").append(host)
                if (uri.port > 0) append(":").append(uri.port)
            }
            serverOrigin = try {
                TunnelApiClient.normalizeBaseUrl(rawOrigin, allowCleartextLocal = allowCleartextLocal)
            } catch (_: Exception) {
                return null
            }
        }
        val params = mutableMapOf<String, String>()
        for (part in paramString.split('&')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val k = try {
                URLDecoder.decode(part.substring(0, eq), "UTF-8")
            } catch (_: Exception) {
                return null
            }
            val v = try {
                URLDecoder.decode(part.substring(eq + 1), "UTF-8")
            } catch (_: Exception) {
                return null
            }
            params[k] = v
        }
        val sigPub = params["sig"].orEmpty().trim()
        val boxPub = params["box"].orEmpty().trim()
        if (!PUB_REGEX.matches(sigPub) || !PUB_REGEX.matches(boxPub)) return null
        val mailboxId = try {
            deriveMailboxId(sigPub, boxPub)
        } catch (_: Exception) {
            return null
        }
        return ParsedContactCard(
            sigPubB64u = sigPub,
            boxPubB64u = boxPub,
            mailboxId = mailboxId,
            shortCode = shortIdentityCode(mailboxId),
            serverOrigin = serverOrigin,
        )
    }

    // --- 10-Char Contact Add Code (domain-separated from room codes, v2) ---

    fun deriveContactCodeLookupId(rawCode: String): String {
        val code = ShortCodeCrypto.normalizeShortCode(rawCode)
        if (code.isEmpty()) {
            throw TunnelCryptoException(
                CryptoErrorCode.ENVELOPE_ERROR,
                "Enter a valid 10-character contact code (omitting 0/O/1/I/L).",
            )
        }
        val salt = sha256("tunnel-ccode-lookup-v2|".toByteArray(Charsets.UTF_8))
        val chars = code.toCharArray()
        val spec = PBEKeySpec(chars, salt, CONTACT_CODE_PBKDF2_ITERATIONS, 256)
        return try {
            val out = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            try {
                SecretCrypto.buf2hex(out)
            } finally {
                SecretCrypto.zeroize(out)
            }
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
            SecretCrypto.zeroize(salt)
        }
    }

    private fun deriveContactCodeKey(code: String): ByteArray {
        val saltInput = "tunnel-ccode-enc-v2|$code".toByteArray(Charsets.UTF_8)
        val salt = sha256(saltInput)
        SecretCrypto.zeroize(saltInput)
        val chars = code.toCharArray()
        val spec = PBEKeySpec(chars, salt, CONTACT_CODE_PBKDF2_ITERATIONS, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
            SecretCrypto.zeroize(salt)
        }
    }

    fun encryptContactAddCode(
        code: String,
        identity: DeviceIdentity,
    ): EncryptedContactAddCode = encryptContactAddCodeInternal(code, identity, ivOverride = null)

    internal fun encryptContactAddCodeWithIv(
        code: String,
        identity: DeviceIdentity,
        ivOverride: ByteArray,
    ): EncryptedContactAddCode = encryptContactAddCodeInternal(code, identity, ivOverride = ivOverride)

    private fun encryptContactAddCodeInternal(
        code: String,
        identity: DeviceIdentity,
        ivOverride: ByteArray?,
    ): EncryptedContactAddCode {
        val norm = ShortCodeCrypto.normalizeShortCode(code)
        if (norm.isEmpty()) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid contact add code.")
        }
        val lookupId = deriveContactCodeLookupId(norm)
        val keyBytes = deriveContactCodeKey(norm)
        val ivBytes = if (ivOverride != null) {
            require(ivOverride.size == 12) { "Contact code IV must be 12 bytes." }
            ivOverride.copyOf()
        } else {
            ByteArray(12).also { secureRandom.nextBytes(it) }
        }
        val aad = "tunnel-ccode-v2|$lookupId".toByteArray(Charsets.UTF_8)
        val plain = json.encodeToString(
            ContactCardWirePayload(sig = identity.sigPubB64u, box = identity.boxPubB64u),
        ).toByteArray(Charsets.UTF_8)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, ivBytes))
            cipher.updateAAD(aad)
            val ct = cipher.doFinal(plain)
            EncryptedContactAddCode(
                code = norm,
                displayCode = ShortCodeCrypto.formatShortCode(norm),
                lookupId = lookupId,
                payload = SecretCrypto.buf2b64(ct),
                iv = "$CONTACT_CODE_IV_PREFIX${SecretCrypto.buf2hex(ivBytes)}",
            )
        } finally {
            SecretCrypto.zeroize(keyBytes)
            SecretCrypto.zeroize(plain)
            SecretCrypto.zeroize(aad)
        }
    }

    fun decryptContactAddCode(code: String, payload: String, iv: String): ParsedContactCard {
        val norm = ShortCodeCrypto.normalizeShortCode(code)
        if (norm.isEmpty()) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid contact add code.")
        }
        val cleanIv = iv.trim()
        if (!cleanIv.startsWith(CONTACT_CODE_IV_PREFIX)) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Unsupported contact code version.")
        }
        val ivBytes = SecretCrypto.hex2buf(cleanIv.substring(CONTACT_CODE_IV_PREFIX.length))
        if (ivBytes.size != 12) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid contact code IV length.")
        }
        val ctBytes = SecretCrypto.b642buf(payload)
        val lookupId = deriveContactCodeLookupId(norm)
        val keyBytes = deriveContactCodeKey(norm)
        val aad = "tunnel-ccode-v2|$lookupId".toByteArray(Charsets.UTF_8)
        val plainBytes = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, ivBytes))
            cipher.updateAAD(aad)
            cipher.doFinal(ctBytes)
        } catch (e: Exception) {
            throw TunnelCryptoException(
                CryptoErrorCode.DECRYPT_ERROR,
                "Could not decrypt contact card for that code.",
                e,
            )
        } finally {
            SecretCrypto.zeroize(keyBytes)
            SecretCrypto.zeroize(aad)
        }
        return try {
            val wire = json.decodeFromString<ContactCardWirePayload>(String(plainBytes, Charsets.UTF_8))
            val mailboxId = deriveMailboxId(wire.sig, wire.box)
            ParsedContactCard(
                sigPubB64u = wire.sig,
                boxPubB64u = wire.box,
                mailboxId = mailboxId,
                shortCode = shortIdentityCode(mailboxId),
            )
        } finally {
            SecretCrypto.zeroize(plainBytes)
        }
    }

    // --- Ring Sealing & Verification (ECIES + ECDSA v2) ---

    private fun deriveRingAesKey(
        ecdhBits: ByteArray,
        recipientMailboxId: String,
        ephemRawPub: ByteArray,
        recipientRawBoxPub: ByteArray,
    ): ByteArray {
        val salt = recipientMailboxId.toByteArray(Charsets.UTF_8)
        val info = concatBytes(
            "tunnel-ring-ecies-v1|".toByteArray(Charsets.UTF_8),
            ephemRawPub,
            recipientRawBoxPub,
        )
        return try {
            hkdfSha256(ikm = ecdhBits, salt = salt, infoBytes = info, lengthBytes = 32)
        } finally {
            SecretCrypto.zeroize(info)
        }
    }

    fun sealRing(
        senderIdentity: DeviceIdentity,
        recipient: PairedContact,
        invite: RingInvitePayload,
    ): SealedRingEnvelope {
        val ringIdBytes = ByteArray(16).also { secureRandom.nextBytes(it) }
        val ringId = SecretCrypto.buf2b64u(ringIdBytes)
        val ephemKp = generateEcKeyPair()
        val ephemRawPub = SecretCrypto.exportRawPublicKey(ephemKp.public)
        val ephemPubB64u = SecretCrypto.buf2b64u(ephemRawPub)
        val payloadJson = json.encodeToString(invite)
        val sigInput = "tunnel-ring-sig-v2|${recipient.mailboxId}|$ringId|$ephemPubB64u|${senderIdentity.boxPubB64u}|$payloadJson"
            .toByteArray(Charsets.UTF_8)
        val senderSigPriv = importPkcs8PrivateKey(senderIdentity.sigPrivPkcs8B64)
        var outerBytes: ByteArray? = null
        var ecdhBits: ByteArray? = null
        var aesKey: ByteArray? = null
        val ivBytes = ByteArray(12).also { secureRandom.nextBytes(it) }
        val aad = "tunnel-ring-v1|${recipient.mailboxId}|$ephemPubB64u".toByteArray(Charsets.UTF_8)

        return try {
            val signatureBytes = try {
                val signer = Signature.getInstance("SHA256withECDSA")
                signer.initSign(senderSigPriv, secureRandom)
                signer.update(sigInput)
                signer.sign()
            } finally {
                SecretCrypto.zeroize(sigInput)
                destroyQuietly(senderSigPriv)
            }

            outerBytes = json.encodeToString(
                RingOuterEnvelope(
                    s = senderIdentity.sigPubB64u,
                    sig = SecretCrypto.buf2b64(signatureBytes),
                    p = payloadJson,
                    sb = senderIdentity.boxPubB64u,
                    v = 2,
                ),
            ).toByteArray(Charsets.UTF_8)

            val recipientRawBoxPub = SecretCrypto.validatePublicKeyB64u(recipient.boxPubB64u)
            val recipientBoxPubKey = SecretCrypto.importRawPublicKey(recipientRawBoxPub)

            val ka = KeyAgreement.getInstance("ECDH")
            ka.init(ephemKp.private)
            ka.doPhase(recipientBoxPubKey, true)
            ecdhBits = ka.generateSecret()
            if (ecdhBits.all { it == 0.toByte() }) {
                throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid all-zero ECDH secret.")
            }
            aesKey = deriveRingAesKey(ecdhBits, recipient.mailboxId, ephemRawPub, recipientRawBoxPub)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, ivBytes))
            cipher.updateAAD(aad)
            val ctBytes = cipher.doFinal(outerBytes)
            SealedRingEnvelope(
                ringId = ringId,
                ephemPub = ephemPubB64u,
                ciphertext = SecretCrypto.buf2b64(ctBytes),
                iv = "$RING_IV_PREFIX${SecretCrypto.buf2hex(ivBytes)}",
            )
        } finally {
            destroyQuietly(senderSigPriv)
            destroyQuietly(ephemKp.private)
            SecretCrypto.zeroize(ecdhBits)
            SecretCrypto.zeroize(aesKey)
            SecretCrypto.zeroize(outerBytes)
            SecretCrypto.zeroize(aad)
            SecretCrypto.zeroize(ringIdBytes)
        }
    }

    fun openAndVerifyRing(
        recipientIdentity: DeviceIdentity,
        contacts: List<PairedContact>,
        ringId: String,
        ephemPubB64u: String,
        ciphertext: String,
        iv: String,
        expiresAtSec: Long,
        nowSec: Long = System.currentTimeMillis() / 1000L,
        allowCleartextLocal: Boolean = false,
        allowUnknownSenders: Boolean = true,
        blockedSigPubHashes: Set<String> = emptySet(),
    ): VerifiedIncomingRing? = openAndVerifyRingDetailed(
        recipientIdentity = recipientIdentity,
        contacts = contacts,
        ringId = ringId,
        ephemPubB64u = ephemPubB64u,
        ciphertext = ciphertext,
        iv = iv,
        expiresAtSec = expiresAtSec,
        nowSec = nowSec,
        allowCleartextLocal = allowCleartextLocal,
        allowUnknownSenders = allowUnknownSenders,
        blockedSigPubHashes = blockedSigPubHashes,
    ).ring

    fun openAndVerifyRingDetailed(
        recipientIdentity: DeviceIdentity,
        contacts: List<PairedContact>,
        ringId: String,
        ephemPubB64u: String,
        ciphertext: String,
        iv: String,
        expiresAtSec: Long,
        nowSec: Long = System.currentTimeMillis() / 1000L,
        allowCleartextLocal: Boolean = false,
        allowUnknownSenders: Boolean = true,
        blockedSigPubHashes: Set<String> = emptySet(),
    ): RingOpenResult {
        if (contacts.isEmpty() && !allowUnknownSenders) {
            return RingOpenResult(rejectReason = "no_contacts")
        }
        val cleanIv = iv.trim()
        if (!cleanIv.startsWith(RING_IV_PREFIX)) return RingOpenResult(rejectReason = "bad_iv_prefix")
        val ivBytes = try {
            SecretCrypto.hex2buf(cleanIv.substring(RING_IV_PREFIX.length))
        } catch (_: Exception) {
            return RingOpenResult(rejectReason = "bad_iv_hex")
        }
        if (ivBytes.size != 12) return RingOpenResult(rejectReason = "bad_iv_len")

        val ephemRawPub = try {
            SecretCrypto.validatePublicKeyB64u(ephemPubB64u)
        } catch (_: Exception) {
            return RingOpenResult(rejectReason = "bad_ephem_pub")
        }
        val ephemPubKey = try {
            SecretCrypto.importRawPublicKey(ephemRawPub)
        } catch (_: Exception) {
            return RingOpenResult(rejectReason = "bad_ephem_point")
        }
        val recipientRawBoxPub = try {
            SecretCrypto.validatePublicKeyB64u(recipientIdentity.boxPubB64u)
        } catch (_: Exception) {
            return RingOpenResult(rejectReason = "bad_recipient_pub")
        }
        val ctBytes = try {
            SecretCrypto.b642buf(ciphertext)
        } catch (_: Exception) {
            return RingOpenResult(rejectReason = "bad_ciphertext_b64")
        }
        val recipientBoxPriv = try {
            importPkcs8PrivateKey(recipientIdentity.boxPrivPkcs8B64)
        } catch (_: Exception) {
            return RingOpenResult(rejectReason = "bad_recipient_priv")
        }

        val ecdhBits = try {
            val ka = KeyAgreement.getInstance("ECDH")
            ka.init(recipientBoxPriv)
            ka.doPhase(ephemPubKey, true)
            ka.generateSecret()
        } catch (_: Exception) {
            destroyQuietly(recipientBoxPriv)
            return RingOpenResult(rejectReason = "ecdh_error")
        }
        if (ecdhBits.all { it == 0.toByte() }) {
            SecretCrypto.zeroize(ecdhBits)
            destroyQuietly(recipientBoxPriv)
            return RingOpenResult(rejectReason = "zero_ecdh")
        }

        var aesKey: ByteArray? = null
        var plainBytes: ByteArray? = null
        val aad = "tunnel-ring-v1|${recipientIdentity.mailboxId}|$ephemPubB64u".toByteArray(Charsets.UTF_8)
        return try {
            aesKey = deriveRingAesKey(ecdhBits, recipientIdentity.mailboxId, ephemRawPub, recipientRawBoxPub)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, ivBytes))
            cipher.updateAAD(aad)
            plainBytes = cipher.doFinal(ctBytes)

            val outer = json.decodeFromString<RingOuterEnvelope>(String(plainBytes, Charsets.UTF_8))
            val senderRawSigPub = SecretCrypto.validatePublicKeyB64u(outer.s)
            val senderSigHash = SecretCrypto.buf2hex(sha256(senderRawSigPub))
            if (senderSigHash in blockedSigPubHashes) {
                return RingOpenResult(rejectReason = "blocked_sender")
            }

            val matchedContact = contacts.firstOrNull { c ->
                try {
                    SecretCrypto.validatePublicKeyB64u(c.sigPubB64u).contentEquals(senderRawSigPub)
                } catch (_: Exception) {
                    false
                }
            }
            if (matchedContact == null && !allowUnknownSenders) {
                return RingOpenResult(rejectReason = "unknown_sender")
            }
            if (matchedContact == null && outer.v < 2) {
                return RingOpenResult(rejectReason = "legacy_ring_version")
            }

            val cleanSenderBoxPub = outer.sb.trim().takeIf { it.isNotEmpty() }?.let { candidate ->
                if (!PUB_REGEX.matches(candidate)) {
                    return RingOpenResult(rejectReason = "bad_sender_box")
                }
                val senderRawBoxPub = try {
                    SecretCrypto.validatePublicKeyB64u(candidate)
                } catch (_: Exception) {
                    return RingOpenResult(rejectReason = "bad_sender_box")
                }
                if (senderRawBoxPub.contentEquals(senderRawSigPub)) {
                    return RingOpenResult(rejectReason = "reused_sender_key")
                }
                candidate
            }.orEmpty()

            val senderSigPubKey = SecretCrypto.importRawPublicKey(senderRawSigPub)
            val sigBytes = SecretCrypto.b642buf(outer.sig)
            val sigInput = if (outer.v >= 2) {
                "tunnel-ring-sig-v2|${recipientIdentity.mailboxId}|$ringId|$ephemPubB64u|${outer.sb}|${outer.p}"
            } else {
                "tunnel-ring-sig-v1|${recipientIdentity.mailboxId}|${outer.p}"
            }.toByteArray(Charsets.UTF_8)
            val sigValid = try {
                val verifier = Signature.getInstance("SHA256withECDSA")
                verifier.initVerify(senderSigPubKey)
                verifier.update(sigInput)
                verifier.verify(sigBytes)
            } finally {
                SecretCrypto.zeroize(sigInput)
            }
            if (!sigValid) return RingOpenResult(rejectReason = "bad_signature")

            val invite = json.decodeFromString<RingInvitePayload>(outer.p)
            if (kotlin.math.abs(nowSec - invite.ts) > MAX_RING_CLOCK_SKEW_SEC) {
                return RingOpenResult(rejectReason = "clock_skew")
            }
            if (!ROOM_ID_REGEX.matches(invite.roomId) || (invite.roomId.startsWith("__") && invite.roomId.endsWith("__"))) {
                return RingOpenResult(rejectReason = "bad_room_id")
            }
            if (!JOIN_TOKEN_REGEX.matches(invite.joinToken)) {
                return RingOpenResult(rejectReason = "bad_join_token")
            }
            SecretCrypto.validatePublicKeyB64u(invite.hostPubB64u)
            val safeOrigin = TunnelApiClient.normalizeBaseUrl(invite.origin, allowCleartextLocal = allowCleartextLocal)

            val effectiveContact = if (matchedContact != null) {
                matchedContact
            } else {
                val derivedMailboxId = if (cleanSenderBoxPub.isNotEmpty()) {
                    deriveMailboxId(outer.s, cleanSenderBoxPub)
                } else {
                    senderSigHash
                }
                val shortCode = shortIdentityCode(derivedMailboxId)
                PairedContact(
                    mailboxId = derivedMailboxId,
                    nickname = "Unpaired ($shortCode)",
                    sigPubB64u = outer.s,
                    boxPubB64u = cleanSenderBoxPub,
                    addedAtSec = nowSec,
                )
            }

            RingOpenResult(
                ring = VerifiedIncomingRing(
                    ringId = ringId,
                    contact = effectiveContact,
                    invite = invite.copy(origin = safeOrigin),
                    expiresAtSec = expiresAtSec,
                    isKnownContact = matchedContact != null,
                    senderBoxPubB64u = if (matchedContact != null) matchedContact.boxPubB64u else cleanSenderBoxPub,
                ),
            )
        } catch (_: Exception) {
            RingOpenResult(rejectReason = "decrypt_or_parse_error")
        } finally {
            destroyQuietly(recipientBoxPriv)
            SecretCrypto.zeroize(ecdhBits)
            SecretCrypto.zeroize(aesKey)
            SecretCrypto.zeroize(plainBytes)
            SecretCrypto.zeroize(aad)
        }
    }

    // --- Local Vault AES-GCM Envelope Helpers ---

    fun encryptVaultBytes(secretKey: SecretKey, plainBytes: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        cipher.updateAAD(VAULT_AAD.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        require(iv != null && iv.size == 12) { "Expected 12-byte GCM IV for vault encryption." }
        val ct = cipher.doFinal(plainBytes)
        return concatBytes(iv, ct)
    }

    fun decryptVaultBytes(secretKey: SecretKey, blob: ByteArray): ByteArray {
        if (blob.size <= 12 + 16) {
            throw TunnelCryptoException(CryptoErrorCode.DECRYPT_ERROR, "Corrupted contact vault blob.")
        }
        val iv = blob.copyOfRange(0, 12)
        val ct = blob.copyOfRange(12, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
        cipher.updateAAD(VAULT_AAD.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(ct)
    }
}
