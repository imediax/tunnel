package com.imediax.tunnel.data

import com.imediax.tunnel.crypto.EncryptedEnvelope
import com.imediax.tunnel.crypto.SecretCrypto
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class CreateRoomRequest(
    @SerialName("ttl_seconds") val ttlSeconds: Int,
    @SerialName("host_pub_fp") val hostPubFp: String,
    @SerialName("passphrase_required") val passphraseRequired: Boolean,
)

@Serializable
data class CreateRoomResponse(
    @SerialName("room_id") val roomId: String,
    @SerialName("host_token") val hostToken: String,
    @SerialName("join_token") val joinToken: String,
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("server_time") val serverTime: Long = 0L,
)

@Serializable
data class RoomMetaResponse(
    val id: String,
    val status: String,
    @SerialName("host_pub_fp") val hostPubFp: String,
    @SerialName("passphrase_required") val passphraseRequired: Boolean = false,
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("server_time") val serverTime: Long = 0L,
)

@Serializable
data class JoinRoomRequest(
    @SerialName("guest_pub") val guestPub: String,
)

@Serializable
data class JoinRoomResponse(
    @SerialName("guest_token") val guestToken: String,
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("server_time") val serverTime: Long = 0L,
)

@Serializable
data class PollRoomRequest(
    @SerialName("ack_seq") val ackSeq: Int,
)

@Serializable
data class PollRoomResponse(
    val status: String,
    val role: String,
    @SerialName("peer_ack_seq") val peerAckSeq: Int = 0,
    @SerialName("my_ack_seq") val myAckSeq: Int = 0,
    val messages: List<EncryptedEnvelope> = emptyList(),
    @SerialName("expires_at") val expiresAt: Long = 0L,
    @SerialName("server_time") val serverTime: Long = 0L,
    @SerialName("guest_pub") val guestPub: String? = null,
)

@Serializable
data class SendMessageResponse(
    val seq: Int,
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("server_time") val serverTime: Long = 0L,
)

@Serializable
data class RegisterShortCodeRequest(
    @SerialName("lookup_id") val lookupId: String,
    val payload: String,
    val iv: String,
)

@Serializable
data class RegisterShortCodeResponse(
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("server_time") val serverTime: Long = 0L,
)

@Serializable
data class LookupShortCodeRequest(
    @SerialName("lookup_id") val lookupId: String,
)

@Serializable
data class LookupShortCodeResponse(
    val payload: String,
    val iv: String,
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("server_time") val serverTime: Long = 0L,
)

@Serializable
data class RegisterMailboxRequest(
    @SerialName("mailbox_id") val mailboxId: String,
    @SerialName("fcm_token") val fcmToken: String = "",
    @SerialName("sig_pub") val sigPub: String,
    @SerialName("box_pub") val boxPub: String,
    val ts: Long,
    @SerialName("pop_sig") val popSig: String,
)

@Serializable
data class RotateMailboxTokenRequest(
    @SerialName("new_auth_token") val newAuthToken: String,
    @SerialName("sig_pub") val sigPub: String,
    @SerialName("box_pub") val boxPub: String,
    val ts: Long,
    @SerialName("pop_sig") val popSig: String,
)

@Serializable
data class RotateMailboxTokenResponse(
    @SerialName("mailbox_id") val mailboxId: String = "",
    @SerialName("expires_at") val expiresAt: Long = 0L,
    @SerialName("server_time") val serverTime: Long = 0L,
)

@Serializable
data class RegisterMailboxResponse(
    @SerialName("mailbox_id") val mailboxId: String,
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("server_time") val serverTime: Long = 0L,
)

@Serializable
data class SendRingRequest(
    @SerialName("ring_id") val ringId: String,
    @SerialName("ephem_pub") val ephemPub: String,
    val ciphertext: String,
    val iv: String,
)

@Serializable
data class SendRingResponse(
    @SerialName("ring_id") val ringId: String,
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("server_time") val serverTime: Long = 0L,
    val push: String = "disabled",
)

@Serializable
data class PollMailboxRequest(
    @SerialName("ack_ring_ids") val ackRingIds: List<String> = emptyList(),
)

@Serializable
data class RingWireEntry(
    @SerialName("ring_id") val ringId: String,
    @SerialName("ephem_pub") val ephemPub: String,
    val ciphertext: String,
    val iv: String,
    @SerialName("expires_at") val expiresAt: Long,
)

@Serializable
data class PollMailboxResponse(
    val rings: List<RingWireEntry> = emptyList(),
    @SerialName("server_time") val serverTime: Long = 0L,
)

@Serializable
data class RegisterContactCodeRequest(
    @SerialName("lookup_id") val lookupId: String,
    val payload: String,
    val iv: String,
)

@Serializable
data class RegisterContactCodeResponse(
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("server_time") val serverTime: Long = 0L,
)

@Serializable
private data class ErrorBody(
    val error: String? = null,
)

data class ParsedInviteLink(
    val serverOrigin: String,
    val roomId: String,
    val joinToken: String,
    val hostPubB64u: String,
    val passphraseHint: Boolean,
)

class TunnelHttpException(
    val statusCode: Int,
    override val message: String,
) : IOException(message)

object TunnelApiClient {
    private const val DEFAULT_MAX_RESPONSE_BYTES = 65_536
    private const val POLL_MAX_RESPONSE_BYTES = 2_097_152
    private const val REQUEST_TIMEOUT_MS = 30_000L

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val httpExecutor = ThreadPoolExecutor(
        4,
        12,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(32),
        { runnable -> Thread(runnable, "tunnel-http").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy(),
    ).apply { allowCoreThreadTimeOut(true) }

    private val disconnectExecutor = ThreadPoolExecutor(
        1,
        2,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(64),
        { runnable -> Thread(runnable, "tunnel-http-close").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy(),
    ).apply { allowCoreThreadTimeOut(true) }

    private val ROOM_PATH_REGEX = Regex("""^/r/([A-Za-z0-9_-]{12,64})$""")
    private val JOIN_TOKEN_REGEX = Regex("""^[A-Za-z0-9_-]{16,128}$""")
    private val HOST_PUB_REGEX = Regex("""^[A-Za-z0-9_-]{87}$""")
    private val INVITE_IN_TEXT_REGEX =
        Regex("""https?://[^\s?#/]+/r/[A-Za-z0-9_-]{12,64}#[^\s]{1,512}""", RegexOption.IGNORE_CASE)

    private fun isPrivateIpv4Bytes(b0: Int, b1: Int): Boolean =
        b0 == 0 ||
            b0 == 10 ||
            b0 == 127 ||
            (b0 == 169 && b1 == 254) ||
            (b0 == 172 && b1 in 16..31) ||
            (b0 == 192 && b1 == 168) ||
            (b0 == 100 && b1 in 64..127) ||
            b0 >= 224

    private fun parseIpv4Literal(raw: String): IntArray? {
        val parts = raw.split('.')
        if (parts.size != 4) return null
        val out = IntArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || !part.all(Char::isDigit)) return null
            if (part.length > 1 && part[0] == '0') return null
            val v = part.toIntOrNull() ?: return null
            if (v !in 0..255) return null
            out[i] = v
        }
        return out
    }

    private fun isNonCanonicalNumericHost(host: String): Boolean {
        val parts = host.split('.')
        if (parts.isEmpty()) return true
        val looksAllNumericOrHex = parts.all { p ->
            p.isNotEmpty() && (
                p.all(Char::isDigit) ||
                    (p.startsWith("0x") && p.length > 2 && p.drop(2).all { it in '0'..'9' || it in 'a'..'f' })
                )
        }
        return looksAllNumericOrHex && parseIpv4Literal(host) == null
    }

    private fun isDisallowedInetAddress(addr: InetAddress): Boolean {
        if (
            addr.isAnyLocalAddress ||
            addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress
        ) {
            return true
        }
        when (addr) {
            is Inet4Address -> {
                val raw = addr.address
                if (raw.size == 4) {
                    val b0 = raw[0].toInt() and 0xFF
                    val b1 = raw[1].toInt() and 0xFF
                    return isPrivateIpv4Bytes(b0, b1)
                }
            }
            is Inet6Address -> {
                val raw = addr.address
                if (raw.size == 16) {
                    val v6 = IntArray(16) { raw[it].toInt() and 0xFF }
                    val first10Zero = (0 until 10).all { v6[it] == 0 }
                    if (first10Zero && v6[10] == 0 && v6[11] == 0) return true
                    if (first10Zero && v6[10] == 0xFF && v6[11] == 0xFF) {
                        return isPrivateIpv4Bytes(v6[12], v6[13])
                    }
                    if ((v6[0] and 0xFE) == 0xFC) return true
                    if (v6[0] == 0xFE && (v6[1] and 0xC0) == 0x80) return true
                    if (v6[0] == 0xFF) return true
                }
            }
        }
        return false
    }

    internal fun assertResolvedHostPublic(url: String, allowCleartextLocal: Boolean = false) {
        val uri = try {
            URI(url)
        } catch (_: Exception) {
            throw IllegalArgumentException("Invalid server URL.")
        }
        val cleanHost = uri.host?.lowercase()?.removePrefix("[")?.removeSuffix("]")
            ?: throw IllegalArgumentException("Server URL must include a host.")
        if (allowCleartextLocal && (cleanHost == "localhost" || cleanHost == "127.0.0.1" || cleanHost == "10.0.2.2")) {
            return
        }
        if (isLocalOrPrivateHost(cleanHost)) {
            throw IllegalArgumentException("Private or loopback server addresses are not allowed.")
        }
        val addresses = InetAddress.getAllByName(cleanHost)
        if (addresses.isEmpty()) {
            throw IOException("Could not resolve server host.")
        }
        for (addr in addresses) {
            if (isDisallowedInetAddress(addr)) {
                throw SecurityException("Server host resolved to a private or reserved IP address.")
            }
        }
    }

    private fun parseIpv6Literal(raw: String): IntArray? {
        if (!raw.contains(':')) return null
        var addr = raw
        val trailingIpv4: IntArray? = if (addr.contains('.')) {
            val lastColon = addr.lastIndexOf(':')
            if (lastColon < 0) return null
            val ipv4Part = addr.substring(lastColon + 1)
            val parsedV4 = parseIpv4Literal(ipv4Part) ?: return null
            addr = addr.substring(0, lastColon + 1) + "0:0"
            parsedV4
        } else {
            null
        }

        val doubleColonIdx = addr.indexOf("::")
        if (doubleColonIdx != -1 && addr.indexOf("::", doubleColonIdx + 2) != -1) {
            return null
        }

        val leftGroups = if (doubleColonIdx >= 0) {
            val left = addr.substring(0, doubleColonIdx)
            if (left.isEmpty()) emptyList() else left.split(':')
        } else {
            addr.split(':')
        }
        val rightGroups = if (doubleColonIdx >= 0) {
            val right = addr.substring(doubleColonIdx + 2)
            if (right.isEmpty()) emptyList() else right.split(':')
        } else {
            emptyList()
        }

        val missing = 8 - (leftGroups.size + rightGroups.size)
        if ((doubleColonIdx >= 0 && missing < 1) || (doubleColonIdx < 0 && missing != 0)) {
            return null
        }

        val groups = ArrayList<String>(8)
        groups.addAll(leftGroups)
        if (doubleColonIdx >= 0) {
            repeat(missing) { groups.add("0") }
        }
        groups.addAll(rightGroups)
        if (groups.size != 8) return null

        val bytes = IntArray(16)
        for (i in 0 until 8) {
            val g = groups[i]
            if (g.isEmpty() || g.length > 4 || !g.all { it in '0'..'9' || it in 'a'..'f' }) return null
            val word = g.toIntOrNull(16) ?: return null
            bytes[i * 2] = (word ushr 8) and 0xFF
            bytes[i * 2 + 1] = word and 0xFF
        }
        if (trailingIpv4 != null) {
            for (i in 0 until 4) {
                bytes[12 + i] = trailingIpv4[i]
            }
        }
        return bytes
    }

    private fun isLocalOrPrivateHost(rawHost: String): Boolean {
        val host = rawHost.lowercase().removePrefix("[").removeSuffix("]").substringBefore('%').trimEnd('.')
        if (host.isEmpty()) return true
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) {
            return true
        }
        if (isNonCanonicalNumericHost(host)) {
            return true
        }
        parseIpv4Literal(host)?.let { v4 ->
            return isPrivateIpv4Bytes(v4[0], v4[1])
        }
        if (host.contains(':')) {
            val v6 = parseIpv6Literal(host) ?: return true
            val first10Zero = (0 until 10).all { v6[it] == 0 }
            // ::/96 (covers ::, ::1, and deprecated IPv4-compatible IPv6)
            if (first10Zero && v6[10] == 0 && v6[11] == 0) return true
            // ::ffff:0:0/96 (IPv4-mapped IPv6)
            if (first10Zero && v6[10] == 0xFF && v6[11] == 0xFF) {
                return isPrivateIpv4Bytes(v6[12], v6[13])
            }
            // fc00::/7 (unique local), fe80::/10 (link-local), ff00::/8 (multicast)
            if ((v6[0] and 0xFE) == 0xFC) return true
            if (v6[0] == 0xFE && (v6[1] and 0xC0) == 0x80) return true
            if (v6[0] == 0xFF) return true
            return false
        }
        return false
    }

    fun normalizeBaseUrl(raw: String, allowCleartextLocal: Boolean = false): String {
        val trimmed = raw.trim().trimEnd('/')
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            throw IllegalArgumentException("Invalid server URL.")
        }
        if (!uri.rawUserInfo.isNullOrEmpty() || !uri.rawQuery.isNullOrEmpty() || !uri.rawFragment.isNullOrEmpty()) {
            throw IllegalArgumentException("Server URL must be an origin without credentials, query, or fragment.")
        }
        val rawPath = uri.rawPath.orEmpty()
        if (rawPath.isNotEmpty() && rawPath != "/") {
            throw IllegalArgumentException("Server URL must be an origin without a path.")
        }
        val scheme = uri.scheme?.lowercase()
        val rawHost = uri.host?.lowercase() ?: throw IllegalArgumentException("Server URL must include a host.")
        val cleanHost = rawHost.removePrefix("[").removeSuffix("]")
        if (cleanHost.endsWith(".") || cleanHost.contains("..")) {
            throw IllegalArgumentException("Invalid server hostname.")
        }
        val isAllowedDevLocal = allowCleartextLocal &&
            (cleanHost == "localhost" || cleanHost == "127.0.0.1" || cleanHost == "10.0.2.2")

        if (scheme != "https" && !(isAllowedDevLocal && scheme == "http")) {
            throw IllegalArgumentException("Only HTTPS server URLs are allowed.")
        }
        if (!allowCleartextLocal && isLocalOrPrivateHost(cleanHost)) {
            throw IllegalArgumentException("Private or loopback server addresses are not allowed.")
        }
        val formattedHost = if (cleanHost.contains(':')) "[$cleanHost]" else cleanHost
        return buildString {
            append(scheme).append("://").append(formattedHost)
            if (uri.port > 0) append(":").append(uri.port)
        }
    }

    fun buildInviteUrl(
        baseUrl: String,
        roomId: String,
        joinToken: String,
        hostPubB64u: String,
        passphraseRequired: Boolean,
    ): String {
        val cleanBase = baseUrl.trimEnd('/')
        val jt = URLEncoder.encode(joinToken, "UTF-8")
        val pub = URLEncoder.encode(hostPubB64u, "UTF-8")
        val passPart = if (passphraseRequired) "&p=1" else ""
        return "$cleanBase/r/$roomId#jt=$jt&pub=$pub$passPart"
    }

    fun extractInviteUrlFromText(text: String): String? =
        INVITE_IN_TEXT_REGEX.find(text)?.value?.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}', '>', '"', '\'')

    fun parseInviteUrl(raw: String): ParsedInviteLink? {
        val candidate = raw.trim()
        val uri = try {
            URI(candidate)
        } catch (_: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https" && scheme != "http") return null
        if (!uri.rawUserInfo.isNullOrEmpty() || !uri.rawQuery.isNullOrEmpty()) return null
        val host = uri.host?.lowercase() ?: return null
        val match = ROOM_PATH_REGEX.matchEntire(uri.rawPath ?: "") ?: return null
        val roomId = match.groupValues[1]
        if (roomId.startsWith("__") && roomId.endsWith("__")) return null
        val fragment = uri.rawFragment ?: return null

        val params = mutableMapOf<String, String>()
        for (part in fragment.split("&")) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val k = try {
                URLDecoder.decode(part.substring(0, eq), "UTF-8")
            } catch (_: IllegalArgumentException) {
                return null
            }
            val v = try {
                URLDecoder.decode(part.substring(eq + 1), "UTF-8")
            } catch (_: IllegalArgumentException) {
                return null
            }
            params[k] = v
        }
        val joinToken = params["jt"].orEmpty().trim()
        val hostPub = params["pub"].orEmpty().trim()
        if (!JOIN_TOKEN_REGEX.matches(joinToken) || !HOST_PUB_REGEX.matches(hostPub)) {
            return null
        }
        try {
            SecretCrypto.validatePublicKeyB64u(hostPub)
        } catch (_: Exception) {
            return null
        }

        val origin = buildString {
            append(scheme).append("://").append(host)
            if (uri.port > 0) append(":").append(uri.port)
        }
        return ParsedInviteLink(
            serverOrigin = origin,
            roomId = roomId,
            joinToken = joinToken,
            hostPubB64u = hostPub,
            passphraseHint = params["p"] == "1",
        )
    }

    suspend fun createRoom(
        baseUrl: String,
        hostPubFp: String,
        ttlSeconds: Int,
        passphraseRequired: Boolean,
    ): CreateRoomResponse {
        val body = json.encodeToString(
            CreateRoomRequest(
                ttlSeconds = ttlSeconds,
                hostPubFp = hostPubFp,
                passphraseRequired = passphraseRequired,
            ),
        )
        val raw = requestJson("POST", "${baseUrl.trimEnd('/')}/api/rooms", body = body)
        return json.decodeFromString(raw)
    }

    suspend fun getRoomMeta(baseUrl: String, roomId: String, joinToken: String): RoomMetaResponse {
        val encoded = URLEncoder.encode(roomId, "UTF-8")
        val raw = requestJson(
            method = "GET",
            url = "${baseUrl.trimEnd('/')}/api/rooms/$encoded/meta",
            chatToken = joinToken,
        )
        return json.decodeFromString(raw)
    }

    suspend fun joinRoom(
        baseUrl: String,
        roomId: String,
        joinToken: String,
        guestPub: String,
    ): JoinRoomResponse {
        val encoded = URLEncoder.encode(roomId, "UTF-8")
        val body = json.encodeToString(JoinRoomRequest(guestPub = guestPub))
        val raw = requestJson(
            method = "POST",
            url = "${baseUrl.trimEnd('/')}/api/rooms/$encoded/join",
            chatToken = joinToken,
            body = body,
        )
        return json.decodeFromString(raw)
    }

    suspend fun sendMessage(
        baseUrl: String,
        roomId: String,
        authToken: String,
        envelope: EncryptedEnvelope,
    ): SendMessageResponse {
        val encoded = URLEncoder.encode(roomId, "UTF-8")
        val body = json.encodeToString(envelope)
        val raw = requestJson(
            method = "POST",
            url = "${baseUrl.trimEnd('/')}/api/rooms/$encoded/messages",
            chatToken = authToken,
            body = body,
        )
        return json.decodeFromString(raw)
    }

    suspend fun pollRoom(
        baseUrl: String,
        roomId: String,
        authToken: String,
        ackSeq: Int,
    ): PollRoomResponse {
        val encoded = URLEncoder.encode(roomId, "UTF-8")
        val body = json.encodeToString(PollRoomRequest(ackSeq = ackSeq))
        val raw = requestJson(
            method = "POST",
            url = "${baseUrl.trimEnd('/')}/api/rooms/$encoded/poll",
            chatToken = authToken,
            body = body,
            maxResponseBytes = POLL_MAX_RESPONSE_BYTES,
        )
        return json.decodeFromString(raw)
    }

    suspend fun registerShortCode(
        baseUrl: String,
        roomId: String,
        hostToken: String,
        lookupId: String,
        payload: String,
        iv: String,
    ): RegisterShortCodeResponse {
        val encoded = URLEncoder.encode(roomId, "UTF-8")
        val body = json.encodeToString(
            RegisterShortCodeRequest(
                lookupId = lookupId,
                payload = payload,
                iv = iv,
            ),
        )
        val raw = requestJson(
            method = "POST",
            url = "${baseUrl.trimEnd('/')}/api/rooms/$encoded/short-code",
            chatToken = hostToken,
            body = body,
        )
        return json.decodeFromString(raw)
    }

    suspend fun lookupShortCode(
        baseUrl: String,
        lookupId: String,
    ): LookupShortCodeResponse {
        val body = json.encodeToString(LookupShortCodeRequest(lookupId = lookupId))
        val raw = requestJson(
            method = "POST",
            url = "${baseUrl.trimEnd('/')}/api/codes/lookup",
            body = body,
        )
        return json.decodeFromString(raw)
    }

    suspend fun burnRoom(
        baseUrl: String,
        roomId: String,
        authToken: String,
    ) {
        val encoded = URLEncoder.encode(roomId, "UTF-8")
        requestJson(
            method = "DELETE",
            url = "${baseUrl.trimEnd('/')}/api/rooms/$encoded",
            chatToken = authToken,
        )
    }

    suspend fun registerMailbox(
        baseUrl: String,
        mailboxId: String,
        authToken: String,
        fcmToken: String,
        sigPub: String,
        boxPub: String,
        ts: Long,
        popSig: String,
    ): RegisterMailboxResponse {
        val body = json.encodeToString(
            RegisterMailboxRequest(
                mailboxId = mailboxId,
                fcmToken = fcmToken,
                sigPub = sigPub,
                boxPub = boxPub,
                ts = ts,
                popSig = popSig,
            ),
        )
        val raw = requestJson(
            method = "POST",
            url = "${baseUrl.trimEnd('/')}/api/mailboxes",
            mailboxToken = authToken,
            body = body,
        )
        return json.decodeFromString(raw)
    }

    suspend fun rotateMailboxToken(
        baseUrl: String,
        mailboxId: String,
        oldAuthToken: String,
        newAuthToken: String,
        sigPub: String,
        boxPub: String,
        ts: Long,
        popSig: String,
    ): RotateMailboxTokenResponse {
        val encoded = URLEncoder.encode(mailboxId, "UTF-8")
        val body = json.encodeToString(
            RotateMailboxTokenRequest(
                newAuthToken = newAuthToken,
                sigPub = sigPub,
                boxPub = boxPub,
                ts = ts,
                popSig = popSig,
            ),
        )
        val raw = requestJson(
            method = "POST",
            url = "${baseUrl.trimEnd('/')}/api/mailboxes/$encoded/rotate-token",
            mailboxToken = oldAuthToken,
            body = body,
        )
        return json.decodeFromString(raw)
    }

    suspend fun sendRing(
        baseUrl: String,
        mailboxId: String,
        ringId: String,
        ephemPub: String,
        ciphertext: String,
        iv: String,
    ): SendRingResponse {
        val encoded = URLEncoder.encode(mailboxId, "UTF-8")
        val body = json.encodeToString(
            SendRingRequest(
                ringId = ringId,
                ephemPub = ephemPub,
                ciphertext = ciphertext,
                iv = iv,
            ),
        )
        val raw = requestJson(
            method = "POST",
            url = "${baseUrl.trimEnd('/')}/api/mailboxes/$encoded/ring",
            body = body,
        )
        return json.decodeFromString(raw)
    }

    suspend fun pollMailbox(
        baseUrl: String,
        mailboxId: String,
        authToken: String,
        ackRingIds: List<String> = emptyList(),
    ): PollMailboxResponse {
        val encoded = URLEncoder.encode(mailboxId, "UTF-8")
        val body = json.encodeToString(PollMailboxRequest(ackRingIds = ackRingIds))
        val raw = requestJson(
            method = "POST",
            url = "${baseUrl.trimEnd('/')}/api/mailboxes/$encoded/poll",
            mailboxToken = authToken,
            body = body,
            maxResponseBytes = 262_144,
        )
        return json.decodeFromString(raw)
    }

    suspend fun deleteMailbox(
        baseUrl: String,
        mailboxId: String,
        authToken: String,
    ) {
        val encoded = URLEncoder.encode(mailboxId, "UTF-8")
        requestJson(
            method = "DELETE",
            url = "${baseUrl.trimEnd('/')}/api/mailboxes/$encoded",
            mailboxToken = authToken,
        )
    }

    suspend fun registerContactCode(
        baseUrl: String,
        lookupId: String,
        payload: String,
        iv: String,
    ): RegisterContactCodeResponse {
        val body = json.encodeToString(
            RegisterContactCodeRequest(lookupId = lookupId, payload = payload, iv = iv),
        )
        val raw = requestJson(
            method = "POST",
            url = "${baseUrl.trimEnd('/')}/api/contact-codes",
            body = body,
        )
        return json.decodeFromString(raw)
    }

    suspend fun lookupContactCode(
        baseUrl: String,
        lookupId: String,
    ): LookupShortCodeResponse {
        val body = json.encodeToString(LookupShortCodeRequest(lookupId = lookupId))
        val raw = requestJson(
            method = "POST",
            url = "${baseUrl.trimEnd('/')}/api/contact-codes/lookup",
            body = body,
        )
        return json.decodeFromString(raw)
    }

    private fun readBoundedText(stream: InputStream?, maxBytes: Int): String {
        if (stream == null) return ""
        return stream.use { input ->
            val buffer = ByteArray(8192)
            val out = ByteArrayOutputStream()
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) {
                    throw TunnelHttpException(502, "Relay response exceeded safety limit.")
                }
                out.write(buffer, 0, read)
            }
            out.toString(Charsets.UTF_8.name())
        }
    }

    private suspend fun requestJson(
        method: String,
        url: String,
        chatToken: String? = null,
        mailboxToken: String? = null,
        body: String? = null,
        maxResponseBytes: Int = DEFAULT_MAX_RESPONSE_BYTES,
    ): String {
        if (chatToken != null && chatToken.any { it.code !in 0x21..0x7E }) {
            throw IllegalArgumentException("Invalid token characters.")
        }
        if (mailboxToken != null && mailboxToken.any { it.code !in 0x21..0x7E }) {
            throw IllegalArgumentException("Invalid mailbox token characters.")
        }
        return withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
            suspendCancellableCoroutine<String> { cont ->
                val cancelled = AtomicBoolean(false)
                val connRef = AtomicReference<HttpURLConnection?>(null)
                val future = try {
                    httpExecutor.submit {
                        var conn: HttpURLConnection? = null
                        try {
                            if (cancelled.get()) return@submit
                            assertResolvedHostPublic(url, allowCleartextLocal = com.imediax.tunnel.BuildConfig.DEBUG)
                            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                                requestMethod = method
                                connectTimeout = 15_000
                                readTimeout = 15_000
                                useCaches = false
                                instanceFollowRedirects = false
                                setRequestProperty("Accept", "application/json")
                                setRequestProperty("Cache-Control", "no-store")
                                if (!chatToken.isNullOrBlank()) {
                                    setRequestProperty("X-Chat-Token", chatToken)
                                }
                                if (!mailboxToken.isNullOrBlank()) {
                                    setRequestProperty("X-Mailbox-Token", mailboxToken)
                                }
                                if (body != null) {
                                    doOutput = true
                                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                                }
                            }
                            connRef.set(conn)
                            if (cancelled.get()) {
                                conn.disconnect()
                                return@submit
                            }
                            if (body != null) {
                                conn.outputStream.use { out ->
                                    out.write(body.toByteArray(Charsets.UTF_8))
                                    out.flush()
                                }
                            }
                            val code = conn.responseCode
                            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                            val respText = readBoundedText(stream, maxResponseBytes)
                            if (code !in 200..299) {
                                val parsedMsg = try {
                                    json.decodeFromString<ErrorBody>(respText).error
                                } catch (_: Exception) {
                                    null
                                }
                                if (cont.isActive) {
                                    cont.resumeWithException(
                                        TunnelHttpException(
                                            statusCode = code,
                                            message = parsedMsg ?: "Server error ($code)",
                                        ),
                                    )
                                }
                                return@submit
                            }
                            if (cont.isActive) {
                                cont.resume(respText)
                            }
                        } catch (t: Throwable) {
                            if (cont.isActive) {
                                cont.resumeWithException(t)
                            }
                        } finally {
                            conn?.disconnect()
                            connRef.set(null)
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    if (cont.isActive) {
                        cont.resumeWithException(IOException("Too many concurrent network requests. Please retry."))
                    }
                    return@suspendCancellableCoroutine
                }
                cont.invokeOnCancellation {
                    cancelled.set(true)
                    future.cancel(true)
                    val activeConn = connRef.getAndSet(null)
                    if (activeConn != null) {
                        try {
                            disconnectExecutor.execute {
                                try {
                                    activeConn.disconnect()
                                } catch (_: Throwable) {
                                    // Best-effort socket shutdown off caller thread
                                }
                            }
                        } catch (_: RejectedExecutionException) {
                            // Pool saturated; socket times out naturally
                        }
                    }
                }
            }
        } ?: throw IOException("Relay request timed out.")
    }
}
