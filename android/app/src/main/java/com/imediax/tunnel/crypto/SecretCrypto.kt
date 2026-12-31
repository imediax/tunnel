package com.imediax.tunnel.crypto

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class CryptoErrorCode {
    ENVELOPE_ERROR,
    PAYLOAD_TOO_LARGE,
    SESSION_WIPED,
    SEQUENCE_ERROR,
    DECRYPT_ERROR,
}

class TunnelCryptoException(
    val code: CryptoErrorCode,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

data class EphemeralKeyPair(
    val publicKeyB64u: String,
    val privateKey: PrivateKey,
    val pubFingerprint: String,
)

@Serializable
data class EncryptedEnvelope(
    val seq: Int,
    val ciphertext: String,
    val iv: String,
)

data class DecryptedImage(
    val bytes: ByteArray,
    val mime: String,
    val width: Int,
    val height: Int,
) {
    fun wipe() {
        bytes.fill(0)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DecryptedImage) return false
        return bytes.contentEquals(other.bytes) &&
            mime == other.mime &&
            width == other.width &&
            height == other.height
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + mime.hashCode()
        result = 31 * result + width
        result = 31 * result + height
        return result
    }
}

data class DecryptedMessage(
    val seq: Int,
    val text: String,
    val ts: Long,
    val image: DecryptedImage? = null,
)

@Serializable
internal data class WireMessagePayload(
    val t: String,
    val ts: Long,
    val img: String? = null,
    val mime: String? = null,
    val w: Int? = null,
    val h: Int? = null,
    val cap: Boolean? = null,
)

/**
 * Cross-platform zero-knowledge cryptography for Tunnel (`tunnel-v1`).
 * Bit-for-bit compatible with `static/crypto.js`:
 * - Ephemeral ECDH P-256 (`secp256r1`) with explicit curve validation and all-zero rejection
 * - Optional PBKDF2-HMAC-SHA256 (600,000 iterations, NFC normalized) bound to room + transcript keys
 * - HKDF-SHA256 root (transcript-bound) + dual independent Host->Guest and Guest->Host symmetric ratchets
 * - HMAC-SHA256 per-message key derivation & chain advance with immediate zeroization
 * - AES-256-GCM (12-byte IV, 128-bit tag, tunnel-v1 AAD) + bucketed length padding (256B..720KB)
 * - Optional inline E2EE WebP/JPEG photo attachments (<= 512 KiB) with backward-compatible wire JSON
 * - 6-word BIP-39 Safety Code (66 bits, 5200-round key stretching)
 */
object SecretCrypto {
    const val PROTOCOL_VERSION = "tunnel-v1"
    const val PBKDF2_ITERATIONS = 600_000
    const val SAS_STRETCH_ROUNDS = 5_200
    const val MAX_TEXT_PLAINTEXT_BYTES = 48_000
    const val MAX_PLAINTEXT_BYTES = 720_000
    const val MAX_IMAGE_BYTES = 524_288
    const val MAX_IMAGE_DIM = 4_096
    const val IMAGE_FALLBACK_TEXT = "[Photo — update Tunnel to view]"
    val ALLOWED_IMAGE_MIMES: Set<String> = setOf("image/webp", "image/jpeg")
    private val PAD_BUCKETS = intArrayOf(256, 1024, 4096, 16384, 49152, 131072, 262144, 524288, 720896)
    private val secureRandom = SecureRandom()
    private val json = Json { ignoreUnknownKeys = true }

    private val P256_P = BigInteger(
        "ffffffff00000001000000000000000000000000ffffffffffffffffffffffff",
        16,
    )
    private val P256_A = P256_P.subtract(BigInteger.valueOf(3))
    private val P256_B = BigInteger(
        "5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b",
        16,
    )

    private val p256Params: ECParameterSpec by lazy {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), secureRandom)
        (kpg.generateKeyPair().public as ECPublicKey).params
    }

    fun zeroize(bytes: ByteArray?) {
        bytes?.fill(0)
    }

    fun buf2hex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        val hex = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = hex[v ushr 4]
            chars[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(chars)
    }

    fun hex2buf(hex: String): ByteArray {
        val clean = hex.trim()
        if (clean.isEmpty() || clean.length % 2 != 0) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid hex encoding.")
        }
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(clean[i * 2], 16)
            val lo = Character.digit(clean[i * 2 + 1], 16)
            if (hi == -1 || lo == -1) {
                throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid hex encoding.")
            }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    fun buf2b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun b642buf(b64: String): ByteArray {
        return try {
            Base64.getDecoder().decode(b64.trim())
        } catch (e: IllegalArgumentException) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Corrupted base64 data.", e)
        }
    }

    fun buf2b64u(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun b64u2buf(b64u: String): ByteArray {
        val raw = b64u.trim()
        val unpadded = raw.trimEnd('=')
        if (
            unpadded.isEmpty() ||
            unpadded.length % 4 == 1 ||
            !unpadded.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }
        ) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid base64url data.")
        }
        if (raw.length != unpadded.length && raw.length % 4 != 0) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid base64url padding.")
        }
        val decoded = try {
            Base64.getUrlDecoder().decode(unpadded)
        } catch (e: IllegalArgumentException) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid base64url data.", e)
        }
        if (buf2b64u(decoded) != unpadded) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Non-canonical base64url data.")
        }
        return decoded
    }

    private fun uint32be(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(value).array()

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

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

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
                zeroize(input)
                val toCopy = minOf(block.size, lengthBytes - offset)
                System.arraycopy(block, 0, out, offset, toCopy)
                offset += toCopy
                zeroize(previous)
                previous = block
                counter = (counter + 1).toByte()
            }
            return out
        } finally {
            zeroize(prk)
            zeroize(previous)
        }
    }

    private fun derivePassphraseSaltMix(
        passphrase: String,
        roomId: String,
        hostRawPub: ByteArray,
        guestRawPub: ByteArray,
    ): ByteArray? {
        val normalized = Normalizer.normalize(passphrase.trim(), Normalizer.Form.NFC)
        if (normalized.isEmpty()) return null
        val chars = normalized.toCharArray()
        val saltInput = concatBytes(
            "tunnel-pass-v1|$roomId|".toByteArray(Charsets.UTF_8),
            hostRawPub,
            guestRawPub,
        )
        val passSalt = sha256(saltInput)
        zeroize(saltInput)
        val spec = PBEKeySpec(chars, passSalt, PBKDF2_ITERATIONS, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
            zeroize(passSalt)
        }
    }

    private fun toUnsigned32(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        return when {
            raw.size == 32 -> raw
            raw.size == 33 && raw[0] == 0.toByte() -> raw.copyOfRange(1, 33)
            raw.size < 32 -> ByteArray(32).also { dst ->
                System.arraycopy(raw, 0, dst, 32 - raw.size, raw.size)
            }
            else -> throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid P-256 coordinate length.")
        }
    }

    fun exportRawPublicKey(publicKey: PublicKey): ByteArray {
        val ecPub = publicKey as? ECPublicKey
            ?: throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Expected EC public key.")
        val x = toUnsigned32(ecPub.w.affineX)
        val y = toUnsigned32(ecPub.w.affineY)
        return concatBytes(byteArrayOf(0x04), x, y)
    }

    fun importRawPublicKey(rawPub: ByteArray): ECPublicKey {
        if (rawPub.size != 65 || rawPub[0] != 0x04.toByte()) {
            throw TunnelCryptoException(
                CryptoErrorCode.ENVELOPE_ERROR,
                "Invalid uncompressed P-256 public key.",
            )
        }
        val x = BigInteger(1, rawPub.copyOfRange(1, 33))
        val y = BigInteger(1, rawPub.copyOfRange(33, 65))
        if (x >= P256_P || y >= P256_P) {
            throw TunnelCryptoException(
                CryptoErrorCode.ENVELOPE_ERROR,
                "P-256 public key coordinate out of field range.",
            )
        }
        val lhs = y.modPow(BigInteger.valueOf(2), P256_P)
        val rhs = x.modPow(BigInteger.valueOf(3), P256_P)
            .add(P256_A.multiply(x))
            .add(P256_B)
            .mod(P256_P)
        if (lhs != rhs) {
            throw TunnelCryptoException(
                CryptoErrorCode.ENVELOPE_ERROR,
                "Public key point does not lie on P-256 curve.",
            )
        }
        return try {
            val spec = ECPublicKeySpec(ECPoint(x, y), p256Params)
            KeyFactory.getInstance("EC").generatePublic(spec) as ECPublicKey
        } catch (e: Exception) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid P-256 public key point.", e)
        }
    }

    fun validatePublicKeyB64u(pubB64u: String): ByteArray {
        val raw = b64u2buf(pubB64u)
        importRawPublicKey(raw)
        return raw
    }

    fun importPkcs8PrivateKey(pkcs8Bytes: ByteArray): PrivateKey {
        return try {
            KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8Bytes))
        } catch (e: Exception) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid EC private key.", e)
        }
    }

    fun generateKeyPair(): EphemeralKeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), secureRandom)
        val kp = kpg.generateKeyPair()
        val rawPub = exportRawPublicKey(kp.public)
        val fp = buf2hex(sha256(rawPub))
        return EphemeralKeyPair(
            publicKeyB64u = buf2b64u(rawPub),
            privateKey = kp.private,
            pubFingerprint = fp,
        )
    }

    fun computeFingerprint(publicKeyB64u: String): String {
        val rawPub = b64u2buf(publicKeyB64u)
        return buf2hex(sha256(rawPub))
    }

    fun deriveSafetyCodeFromSeed(
        sasSeed: ByteArray,
        hostRawPub: ByteArray,
        guestRawPub: ByteArray,
        words: List<String> = Bip39Wordlist.WORDS,
    ): String {
        var d = sasSeed.copyOf()
        try {
            for (round in 0 until SAS_STRETCH_ROUNDS) {
                val input = concatBytes(d, hostRawPub, guestRawPub)
                val next = sha256(input)
                zeroize(input)
                zeroize(d)
                d = next
            }
            if (words.size < 2048) {
                return buf2hex(d.copyOfRange(0, 12)).chunked(4).joinToString("-")
            }
            val b0 = d[0].toInt() and 0xFF
            val b1 = d[1].toInt() and 0xFF
            val b2 = d[2].toInt() and 0xFF
            val b3 = d[3].toInt() and 0xFF
            val b4 = d[4].toInt() and 0xFF
            val b5 = d[5].toInt() and 0xFF
            val b6 = d[6].toInt() and 0xFF
            val b7 = d[7].toInt() and 0xFF
            val b8 = d[8].toInt() and 0xFF

            val i0 = ((b0 shl 3) or (b1 ushr 5)) and 0x7FF
            val i1 = (((b1 and 0x1F) shl 6) or (b2 ushr 2)) and 0x7FF
            val i2 = (((b2 and 0x03) shl 9) or (b3 shl 1) or (b4 ushr 7)) and 0x7FF
            val i3 = (((b4 and 0x7F) shl 4) or (b5 ushr 4)) and 0x7FF
            val i4 = (((b5 and 0x0F) shl 7) or (b6 ushr 1)) and 0x7FF
            val i5 = (((b6 and 0x01) shl 10) or (b7 shl 2) or (b8 ushr 6)) and 0x7FF
            return "${words[i0]} · ${words[i1]} · ${words[i2]} · ${words[i3]} · ${words[i4]} · ${words[i5]}"
        } finally {
            zeroize(d)
        }
    }

    internal fun padMessagePayload(jsonBytes: ByteArray): ByteArray {
        if (jsonBytes.size > MAX_PLAINTEXT_BYTES) {
            throw TunnelCryptoException(
                CryptoErrorCode.PAYLOAD_TOO_LARGE,
                "Message exceeds maximum allowed length.",
            )
        }
        val minNeeded = 4 + jsonBytes.size
        val bucket = PAD_BUCKETS.firstOrNull { it >= minNeeded } ?: minNeeded
        val padded = ByteArray(bucket)
        System.arraycopy(uint32be(jsonBytes.size), 0, padded, 0, 4)
        System.arraycopy(jsonBytes, 0, padded, 4, jsonBytes.size)
        val padLen = bucket - minNeeded
        if (padLen > 0) {
            val randPad = ByteArray(padLen)
            try {
                secureRandom.nextBytes(randPad)
                System.arraycopy(randPad, 0, padded, minNeeded, padLen)
            } finally {
                zeroize(randPad)
            }
        }
        return padded
    }

    internal fun unpadMessagePayload(paddedBytes: ByteArray): ByteArray {
        if (paddedBytes.size < 4) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Decrypted payload too short.")
        }
        val len = ByteBuffer.wrap(paddedBytes, 0, 4).order(ByteOrder.BIG_ENDIAN).int
        if (len <= 0 || len > paddedBytes.size - 4) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Corrupted message padding length.")
        }
        return paddedBytes.copyOfRange(4, 4 + len)
    }

    fun validateImageBytes(bytes: ByteArray, mime: String) {
        if (mime !in ALLOWED_IMAGE_MIMES) {
            throw TunnelCryptoException(
                CryptoErrorCode.ENVELOPE_ERROR,
                "Unsupported image format (only WebP and JPEG are allowed).",
            )
        }
        if (bytes.isEmpty()) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Image attachment is empty.")
        }
        if (bytes.size > MAX_IMAGE_BYTES) {
            throw TunnelCryptoException(
                CryptoErrorCode.PAYLOAD_TOO_LARGE,
                "Image attachment exceeds the 512 KB limit.",
            )
        }
        if (mime == "image/jpeg") {
            val isJpeg = bytes.size >= 3 &&
                (bytes[0].toInt() and 0xFF) == 0xFF &&
                (bytes[1].toInt() and 0xFF) == 0xD8 &&
                (bytes[2].toInt() and 0xFF) == 0xFF
            if (!isJpeg) {
                throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid JPEG image header.")
            }
        } else if (mime == "image/webp") {
            val isWebp = bytes.size >= 12 &&
                bytes[0] == 'R'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() &&
                bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() &&
                bytes[9] == 'E'.code.toByte() &&
                bytes[10] == 'B'.code.toByte() &&
                bytes[11] == 'P'.code.toByte()
            if (!isWebp) {
                throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid WebP image header.")
            }
        }
    }

    fun createRatchetSession(
        role: String,
        roomId: String,
        selfPrivateKey: PrivateKey,
        hostPubB64u: String,
        guestPubB64u: String,
        passphrase: String = "",
        wordlist: List<String> = Bip39Wordlist.WORDS,
    ): RatchetSession {
        if (role != "host" && role != "guest") {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Role must be 'host' or 'guest'.")
        }
        val peerRole = if (role == "host") "guest" else "host"
        val hostRawPub = validatePublicKeyB64u(hostPubB64u)
        val guestRawPub = validatePublicKeyB64u(guestPubB64u)
        if (hostRawPub.contentEquals(guestRawPub)) {
            throw TunnelCryptoException(
                CryptoErrorCode.ENVELOPE_ERROR,
                "Peer public key must differ from local ephemeral key.",
            )
        }
        val peerPubKey = importRawPublicKey(if (role == "host") guestRawPub else hostRawPub)

        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(selfPrivateKey)
        ka.doPhase(peerPubKey, true)
        val ecdhBits = ka.generateSecret()

        var transcriptHash: ByteArray? = null
        var passMix: ByteArray? = null
        var saltBytes: ByteArray? = null
        var rootKey: ByteArray? = null
        var sasSeed: ByteArray? = null
        var rootInfo: ByteArray? = null

        try {
            if (ecdhBits.all { it == 0.toByte() }) {
                throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid all-zero ECDH secret.")
            }

            val txInput = concatBytes(
                "tunnel-tx-v1|$roomId|".toByteArray(Charsets.UTF_8),
                hostRawPub,
                guestRawPub,
            )
            transcriptHash = sha256(txInput)
            zeroize(txInput)

            passMix = derivePassphraseSaltMix(passphrase, roomId, hostRawPub, guestRawPub)
            val roomIdBytes = roomId.toByteArray(Charsets.UTF_8)
            saltBytes = if (passMix != null) concatBytes(roomIdBytes, passMix) else roomIdBytes
            rootInfo = concatBytes("tunnel-v1-root|".toByteArray(Charsets.UTF_8), transcriptHash)

            rootKey = hkdfSha256(ecdhBits, saltBytes, rootInfo, 32)
            val h2gChain = hkdfSha256(rootKey, ByteArray(0), "tunnel-v1-h2g".toByteArray(Charsets.UTF_8), 32)
            val g2hChain = hkdfSha256(rootKey, ByteArray(0), "tunnel-v1-g2h".toByteArray(Charsets.UTF_8), 32)
            sasSeed = hkdfSha256(rootKey, ByteArray(0), "tunnel-v1-sas".toByteArray(Charsets.UTF_8), 32)

            val sendChain = if (role == "host") h2gChain else g2hChain
            val recvChain = if (role == "host") g2hChain else h2gChain
            val safetyCode = deriveSafetyCodeFromSeed(sasSeed, hostRawPub, guestRawPub, wordlist)

            return RatchetSession(
                role = role,
                peerRole = peerRole,
                roomId = roomId,
                safetyCode = safetyCode,
                initialSendChain = sendChain,
                initialRecvChain = recvChain,
            )
        } finally {
            zeroize(ecdhBits)
            zeroize(transcriptHash)
            zeroize(passMix)
            zeroize(saltBytes)
            zeroize(rootKey)
            zeroize(sasSeed)
            zeroize(rootInfo)
        }
    }

    class RatchetSession internal constructor(
        val role: String,
        private val peerRole: String,
        val roomId: String,
        val safetyCode: String,
        initialSendChain: ByteArray,
        initialRecvChain: ByteArray,
    ) {
        private val lock = Any()
        private var sendChain: ByteArray = initialSendChain
        private var recvChain: ByteArray = initialRecvChain
        private var sendSeq: Int = 0
        private var recvSeq: Int = 0
        @Volatile
        private var wiped: Boolean = false

        fun getSendSeq(): Int = synchronized(lock) { sendSeq }
        fun getRecvSeq(): Int = synchronized(lock) { recvSeq }
        fun isWiped(): Boolean = wiped

        fun encryptMessage(
            text: String,
            nowMs: Long = System.currentTimeMillis(),
            image: DecryptedImage? = null,
        ): EncryptedEnvelope =
            synchronized(lock) {
                if (wiped) {
                    throw TunnelCryptoException(CryptoErrorCode.SESSION_WIPED, "Chat session has been burned.")
                }
                val wirePayload = if (image != null) {
                    validateImageBytes(image.bytes, image.mime)
                    val trimmedCaption = text.trim()
                    val hasCaption = trimmedCaption.isNotEmpty()
                    WireMessagePayload(
                        t = if (hasCaption) trimmedCaption else IMAGE_FALLBACK_TEXT,
                        ts = nowMs,
                        img = buf2b64(image.bytes),
                        mime = image.mime,
                        w = image.width.coerceIn(0, MAX_IMAGE_DIM),
                        h = image.height.coerceIn(0, MAX_IMAGE_DIM),
                        cap = hasCaption,
                    )
                } else {
                    WireMessagePayload(t = text, ts = nowMs)
                }
                val wireJsonBytes = json.encodeToString(wirePayload)
                    .toByteArray(Charsets.UTF_8)
                val payloadBytes: ByteArray = try {
                    if (image == null && wireJsonBytes.size > MAX_TEXT_PLAINTEXT_BYTES) {
                        throw TunnelCryptoException(
                            CryptoErrorCode.PAYLOAD_TOO_LARGE,
                            "Message exceeds maximum allowed length.",
                        )
                    }
                    padMessagePayload(wireJsonBytes)
                } finally {
                    zeroize(wireJsonBytes)
                }

                val nextSeq = sendSeq + 1
                var msgKey: ByteArray? = null
                var nextChain: ByteArray? = null
                val ivBytes = ByteArray(12).also { secureRandom.nextBytes(it) }
                val aad = "tunnel-v1|$roomId|$role|$nextSeq".toByteArray(Charsets.UTF_8)
                var advanced = false

                try {
                    msgKey = hmacSha256(
                        sendChain,
                        concatBytes("msg|".toByteArray(Charsets.UTF_8), uint32be(nextSeq)),
                    )
                    nextChain = hmacSha256(sendChain, "next".toByteArray(Charsets.UTF_8))

                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(
                        Cipher.ENCRYPT_MODE,
                        SecretKeySpec(msgKey, "AES"),
                        GCMParameterSpec(128, ivBytes),
                    )
                    cipher.updateAAD(aad)
                    val ctBytes = cipher.doFinal(payloadBytes)

                    if (wiped) {
                        throw TunnelCryptoException(CryptoErrorCode.SESSION_WIPED, "Chat session has been burned.")
                    }
                    zeroize(sendChain)
                    sendChain = nextChain
                    sendSeq = nextSeq
                    advanced = true

                    EncryptedEnvelope(
                        seq = nextSeq,
                        ciphertext = buf2b64(ctBytes),
                        iv = "tv1:${buf2hex(ivBytes)}",
                    )
                } finally {
                    if (!advanced) {
                        zeroize(nextChain)
                    }
                    zeroize(msgKey)
                    zeroize(payloadBytes)
                }
            }

        fun decryptMessage(envelope: EncryptedEnvelope): DecryptedMessage =
            synchronized(lock) {
                if (wiped) {
                    throw TunnelCryptoException(CryptoErrorCode.SESSION_WIPED, "Chat session has been burned.")
                }
                if (envelope.seq != recvSeq + 1) {
                    throw TunnelCryptoException(
                        CryptoErrorCode.SEQUENCE_ERROR,
                        "Unexpected message sequence ${envelope.seq} (expected ${recvSeq + 1}).",
                    )
                }
                if (!envelope.iv.startsWith("tv1:")) {
                    throw TunnelCryptoException(
                        CryptoErrorCode.ENVELOPE_ERROR,
                        "Unsupported Tunnel IV version.",
                    )
                }
                val ivBytes = hex2buf(envelope.iv.substring(4))
                if (ivBytes.size != 12) {
                    throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid IV byte length.")
                }
                val ctBytes = b642buf(envelope.ciphertext)
                val aad = "tunnel-v1|$roomId|$peerRole|${envelope.seq}".toByteArray(Charsets.UTF_8)

                val msgKey = hmacSha256(
                    recvChain,
                    concatBytes("msg|".toByteArray(Charsets.UTF_8), uint32be(envelope.seq)),
                )
                val nextChain = hmacSha256(recvChain, "next".toByteArray(Charsets.UTF_8))

                val plainBytes: ByteArray = try {
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(
                        Cipher.DECRYPT_MODE,
                        SecretKeySpec(msgKey, "AES"),
                        GCMParameterSpec(128, ivBytes),
                    )
                    cipher.updateAAD(aad)
                    cipher.doFinal(ctBytes)
                } catch (e: Exception) {
                    zeroize(msgKey)
                    zeroize(nextChain)
                    throw TunnelCryptoException(
                        CryptoErrorCode.DECRYPT_ERROR,
                        "Failed to decrypt message (wrong passphrase or tampered ciphertext).",
                        e,
                    )
                }

                zeroize(msgKey)
                var advanced = false
                var jsonBytes: ByteArray? = null
                try {
                    jsonBytes = unpadMessagePayload(plainBytes)
                    val parsed = json.decodeFromString<WireMessagePayload>(String(jsonBytes, Charsets.UTF_8))
                    val decryptedImage: DecryptedImage? = if (parsed.img != null) {
                        val mime = parsed.mime ?: ""
                        val imgBytes = b642buf(parsed.img)
                        validateImageBytes(imgBytes, mime)
                        DecryptedImage(
                            bytes = imgBytes,
                            mime = mime,
                            width = parsed.w?.takeIf { it in 1..MAX_IMAGE_DIM } ?: 0,
                            height = parsed.h?.takeIf { it in 1..MAX_IMAGE_DIM } ?: 0,
                        )
                    } else {
                        null
                    }
                    val displayText = if (decryptedImage != null) {
                        if (parsed.cap == false || (parsed.cap == null && parsed.t == IMAGE_FALLBACK_TEXT)) {
                            ""
                        } else {
                            parsed.t
                        }
                    } else {
                        parsed.t
                    }
                    if (wiped) {
                        decryptedImage?.wipe()
                        throw TunnelCryptoException(CryptoErrorCode.SESSION_WIPED, "Chat session has been burned.")
                    }
                    zeroize(recvChain)
                    recvChain = nextChain
                    recvSeq = envelope.seq
                    advanced = true
                    DecryptedMessage(
                        seq = envelope.seq,
                        text = displayText,
                        ts = parsed.ts,
                        image = decryptedImage,
                    )
                } catch (e: TunnelCryptoException) {
                    throw e
                } catch (e: Exception) {
                    throw TunnelCryptoException(
                        CryptoErrorCode.ENVELOPE_ERROR,
                        "Malformed decrypted message payload.",
                        e,
                    )
                } finally {
                    if (!advanced) {
                        zeroize(nextChain)
                    }
                    zeroize(jsonBytes)
                    zeroize(plainBytes)
                }
            }

        fun wipe() = synchronized(lock) {
            wiped = true
            zeroize(sendChain)
            zeroize(recvChain)
        }
    }
}
