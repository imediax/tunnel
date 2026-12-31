package com.imediax.tunnel.crypto

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class EncryptedShortCodeBundle(
    val code: String,
    val displayCode: String,
    val lookupId: String,
    val payload: String,
    val iv: String,
)

data class ShortCodeBundle(
    val roomId: String,
    val joinToken: String,
    val hostPubB64u: String,
    val passphraseHint: Boolean,
)

@Serializable
private data class ShortCodeWirePayload(
    val r: String,
    val jt: String,
    val pub: String,
    val p: Int,
)

/**
 * Cross-platform zero-knowledge 10-character short pairing codes (`tunnel-code-v2`).
 * Bit-for-bit compatible with `static/shortcode.js`.
 */
object ShortCodeCrypto {
    const val CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
    const val CODE_LENGTH = 10
    const val CODE_PBKDF2_ITERATIONS = 600_000
    val CODE_RE = Regex("^[2-9A-HJ-KM-NP-Z]{10}$")

    private val ROOM_ID_REGEX = Regex("""^(?!__.*__$)[A-Za-z0-9_-]{12,64}$""")
    private val JOIN_TOKEN_REGEX = Regex("""^[A-Za-z0-9_-]{16,128}$""")
    private val secureRandom = SecureRandom()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun normalizeShortCode(raw: String?): String {
        if (raw == null) return ""
        val cleaned = raw.uppercase().replace(Regex("[\\s-]+"), "")
        return if (CODE_RE.matches(cleaned)) cleaned else ""
    }

    fun formatShortCode(code: String?): String {
        val norm = normalizeShortCode(code)
        if (norm.isEmpty()) return ""
        return "${norm.substring(0, 5)}-${norm.substring(5)}"
    }

    fun generateShortCode(): String {
        val len = CODE_ALPHABET.length // 31
        val limit = (256 / len) * len // 248 (zero modulo bias)
        val out = StringBuilder(CODE_LENGTH)
        val buf = ByteArray(16)
        try {
            while (out.length < CODE_LENGTH) {
                secureRandom.nextBytes(buf)
                for (b in buf) {
                    if (out.length >= CODE_LENGTH) break
                    val v = b.toInt() and 0xFF
                    if (v < limit) {
                        out.append(CODE_ALPHABET[v % len])
                    }
                }
            }
            return out.toString()
        } finally {
            SecretCrypto.zeroize(buf)
        }
    }

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    fun deriveLookupId(rawCode: String): String {
        val code = normalizeShortCode(rawCode)
        if (code.isEmpty()) {
            throw TunnelCryptoException(
                CryptoErrorCode.ENVELOPE_ERROR,
                "Enter a valid 10-character code (omitting 0/O/1/I/L).",
            )
        }
        val salt = sha256("tunnel-code-lookup-v2|".toByteArray(Charsets.UTF_8))
        val chars = code.toCharArray()
        val spec = PBEKeySpec(chars, salt, CODE_PBKDF2_ITERATIONS, 256)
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

    private fun deriveCodeAesKey(code: String): ByteArray {
        val saltInput = "tunnel-code-enc-v2|$code".toByteArray(Charsets.UTF_8)
        val salt = sha256(saltInput)
        SecretCrypto.zeroize(saltInput)
        val chars = code.toCharArray()
        val spec = PBEKeySpec(chars, salt, CODE_PBKDF2_ITERATIONS, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
            SecretCrypto.zeroize(salt)
        }
    }

    fun encryptBundle(
        code: String,
        roomId: String,
        joinToken: String,
        hostPubB64u: String,
        passphraseRequired: Boolean,
    ): EncryptedShortCodeBundle = encryptBundleInternal(
        code = code,
        roomId = roomId,
        joinToken = joinToken,
        hostPubB64u = hostPubB64u,
        passphraseRequired = passphraseRequired,
        ivOverride = null,
    )

    internal fun encryptBundleWithIv(
        code: String,
        roomId: String,
        joinToken: String,
        hostPubB64u: String,
        passphraseRequired: Boolean,
        ivOverride: ByteArray,
    ): EncryptedShortCodeBundle = encryptBundleInternal(
        code = code,
        roomId = roomId,
        joinToken = joinToken,
        hostPubB64u = hostPubB64u,
        passphraseRequired = passphraseRequired,
        ivOverride = ivOverride,
    )

    private fun encryptBundleInternal(
        code: String,
        roomId: String,
        joinToken: String,
        hostPubB64u: String,
        passphraseRequired: Boolean,
        ivOverride: ByteArray?,
    ): EncryptedShortCodeBundle {
        val norm = normalizeShortCode(code)
        if (norm.isEmpty()) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid short pairing code.")
        }
        val lookupId = deriveLookupId(norm)
        val keyBytes = deriveCodeAesKey(norm)
        val ivBytes = if (ivOverride != null) {
            if (ivOverride.size != 12) {
                throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Short code IV must be 12 bytes.")
            }
            ivOverride.copyOf()
        } else {
            ByteArray(12).also { secureRandom.nextBytes(it) }
        }
        val aad = "tunnel-code-v2|$lookupId".toByteArray(Charsets.UTF_8)
        val plaintext = json.encodeToString(
            ShortCodeWirePayload(
                r = roomId,
                jt = joinToken,
                pub = hostPubB64u,
                p = if (passphraseRequired) 1 else 0,
            ),
        ).toByteArray(Charsets.UTF_8)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(128, ivBytes),
            )
            cipher.updateAAD(aad)
            val ctBytes = cipher.doFinal(plaintext)
            EncryptedShortCodeBundle(
                code = norm,
                displayCode = formatShortCode(norm),
                lookupId = lookupId,
                payload = SecretCrypto.buf2b64(ctBytes),
                iv = "tv2c:${SecretCrypto.buf2hex(ivBytes)}",
            )
        } finally {
            SecretCrypto.zeroize(keyBytes)
            SecretCrypto.zeroize(plaintext)
            SecretCrypto.zeroize(aad)
        }
    }

    fun decryptBundle(
        code: String,
        payload: String,
        iv: String,
    ): ShortCodeBundle {
        val norm = normalizeShortCode(code)
        if (norm.isEmpty()) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid short pairing code.")
        }
        val cleanIv = iv.trim()
        if (!cleanIv.startsWith("tv2c:")) {
            throw TunnelCryptoException(
                CryptoErrorCode.ENVELOPE_ERROR,
                "Unsupported short code bundle version.",
            )
        }
        val ivBytes = SecretCrypto.hex2buf(cleanIv.substring(5))
        if (ivBytes.size != 12) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Invalid short code bundle IV.")
        }
        val ctBytes = SecretCrypto.b642buf(payload)
        val lookupId = deriveLookupId(norm)
        val keyBytes = deriveCodeAesKey(norm)
        val aad = "tunnel-code-v2|$lookupId".toByteArray(Charsets.UTF_8)
        val plainBytes: ByteArray = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(128, ivBytes),
            )
            cipher.updateAAD(aad)
            cipher.doFinal(ctBytes)
        } catch (e: Exception) {
            throw TunnelCryptoException(
                CryptoErrorCode.DECRYPT_ERROR,
                "Could not decrypt pairing bundle for that code.",
                e,
            )
        } finally {
            SecretCrypto.zeroize(keyBytes)
            SecretCrypto.zeroize(aad)
        }
        return try {
            val parsed = json.decodeFromString<ShortCodeWirePayload>(String(plainBytes, Charsets.UTF_8))
            if (!ROOM_ID_REGEX.matches(parsed.r)) {
                throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Malformed pairing bundle room ID.")
            }
            if (!JOIN_TOKEN_REGEX.matches(parsed.jt)) {
                throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Malformed pairing bundle join token.")
            }
            SecretCrypto.validatePublicKeyB64u(parsed.pub)
            ShortCodeBundle(
                roomId = parsed.r,
                joinToken = parsed.jt,
                hostPubB64u = parsed.pub,
                passphraseHint = parsed.p == 1,
            )
        } catch (e: TunnelCryptoException) {
            throw e
        } catch (e: Exception) {
            throw TunnelCryptoException(CryptoErrorCode.ENVELOPE_ERROR, "Malformed pairing bundle.", e)
        } finally {
            SecretCrypto.zeroize(plainBytes)
        }
    }
}
