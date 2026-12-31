package com.imediax.tunnel.update

import com.imediax.tunnel.crypto.SecretCrypto
import com.imediax.tunnel.data.TunnelApiClient
import java.net.URI
import java.security.MessageDigest
import java.security.Signature
import kotlinx.serialization.Serializable

enum class UpdateStatus {
    UP_TO_DATE,
    OPTIONAL_UPDATE,
    FORCE_UPDATE,
}

@Serializable
data class UpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val changelog: String = "",
    val minSupportedVersionCode: Int = 1,
    val manifestSig: String = "",
) {
    fun canonicalSigningPayload(): ByteArray {
        val cleanName = versionName.trim()
        val cleanSha = sha256.trim().lowercase()
        val cleanChangelog = changelog.trim().take(2000)
        val changelogHash = SecretCrypto.buf2hex(
            MessageDigest.getInstance("SHA-256").digest(cleanChangelog.toByteArray(Charsets.UTF_8)),
        )
        return "tunnel-manifest-v1|$versionCode|$cleanName|${apkUrl.trim()}|$cleanSha|$minSupportedVersionCode|$changelogHash"
            .toByteArray(Charsets.UTF_8)
    }

    fun verifySignature(pubKeyB64u: String = OFFICIAL_MANIFEST_PUB_B64U): Boolean {
        val sigText = manifestSig.trim()
        if (sigText.isEmpty()) return false
        return try {
            val rawPub = SecretCrypto.validatePublicKeyB64u(pubKeyB64u)
            val ecPub = SecretCrypto.importRawPublicKey(rawPub)
            val sigBytes = SecretCrypto.b642buf(sigText)
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(ecPub)
            verifier.update(canonicalSigningPayload())
            verifier.verify(sigBytes)
        } catch (_: Exception) {
            false
        }
    }

    fun validate(
        serverBaseUrl: String,
        allowCleartextLocal: Boolean = false,
        manifestPubB64u: String = OFFICIAL_MANIFEST_PUB_B64U,
    ): UpdateManifest {
        if (versionCode < 1) {
            throw IllegalArgumentException("Invalid update versionCode.")
        }
        val cleanName = versionName.trim()
        if (cleanName.isEmpty() || cleanName.length > 32) {
            throw IllegalArgumentException("Invalid update versionName.")
        }
        val cleanSha = sha256.trim().lowercase()
        if (!SHA256_REGEX.matches(cleanSha)) {
            throw IllegalArgumentException("Invalid update SHA-256 checksum.")
        }
        val safeBase = TunnelApiClient.normalizeBaseUrl(serverBaseUrl, allowCleartextLocal = allowCleartextLocal)
        val uri = try {
            URI(apkUrl.trim())
        } catch (_: Exception) {
            throw IllegalArgumentException("Invalid update APK URL.")
        }
        if (!uri.rawUserInfo.isNullOrEmpty() || !uri.rawQuery.isNullOrEmpty() || !uri.rawFragment.isNullOrEmpty()) {
            throw IllegalArgumentException("Update APK URL must not include credentials, query, or fragment.")
        }
        val scheme = uri.scheme?.lowercase() ?: throw IllegalArgumentException("Update APK URL missing scheme.")
        val host = uri.host?.lowercase() ?: throw IllegalArgumentException("Update APK URL missing host.")
        val cleanHost = host.removePrefix("[").removeSuffix("]")
        val formattedHost = if (cleanHost.contains(':')) "[$cleanHost]" else cleanHost
        val apkOrigin = buildString {
            append(scheme).append("://").append(formattedHost)
            if (uri.port > 0) append(":").append(uri.port)
        }
        if (apkOrigin != safeBase) {
            throw IllegalArgumentException("Update APK origin must match configured server origin.")
        }
        val path = uri.rawPath.orEmpty()
        if (path.contains("..") || !APK_PATH_REGEX.matches(path)) {
            throw IllegalArgumentException("Update APK path is not allowed.")
        }
        if (minSupportedVersionCode < 1 || minSupportedVersionCode > versionCode) {
            throw IllegalArgumentException("Invalid minSupportedVersionCode.")
        }
        val normalized = copy(
            versionName = cleanName,
            apkUrl = "$apkOrigin$path",
            sha256 = cleanSha,
            changelog = changelog.trim().take(2000),
            manifestSig = manifestSig.trim(),
        )
        val isOfficial = safeBase == OFFICIAL_ORIGIN
        val sigValid = normalized.verifySignature(manifestPubB64u)
        if (isOfficial && !sigValid) {
            throw SecurityException("Official update manifest signature verification failed.")
        }
        return normalized
    }

    fun evaluate(
        currentVersionCode: Int,
        serverBaseUrl: String = OFFICIAL_ORIGIN,
        manifestPubB64u: String = OFFICIAL_MANIFEST_PUB_B64U,
    ): UpdateStatus {
        if (versionCode <= currentVersionCode) return UpdateStatus.UP_TO_DATE
        val isSigned = verifySignature(manifestPubB64u)
        val isOfficial = serverBaseUrl.trimEnd('/') == OFFICIAL_ORIGIN
        // Custom unsigned relays may never force-block the user out of the app.
        if (!isOfficial && !isSigned) return UpdateStatus.OPTIONAL_UPDATE
        return if (currentVersionCode < minSupportedVersionCode) {
            UpdateStatus.FORCE_UPDATE
        } else {
            UpdateStatus.OPTIONAL_UPDATE
        }
    }

    companion object {
        const val OFFICIAL_ORIGIN = "https://tunnel-me.web.app"
        const val OFFICIAL_MANIFEST_PUB_B64U =
            "BP9Gglcip-1dvvNU5I1LcdQ6KeDflVzMK0Rl21ZI_bd6IauKoaXc3YU38gkJjVCDECNhLD0kDWXlLd-Udr3NuI4"
        const val OFFICIAL_RELEASE_CERT_SHA256 =
            "3f6ceb4c435c5c72cde4fcdfd348d5a01e6241b9102e474556233a03287ab525"
        private val SHA256_REGEX = Regex("""^[0-9a-f]{64}$""")
        private val APK_PATH_REGEX = Regex("""^/downloads/[A-Za-z0-9._-]+\.apk$""")
    }
}
