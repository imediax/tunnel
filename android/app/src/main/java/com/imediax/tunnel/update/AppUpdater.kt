package com.imediax.tunnel.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import com.imediax.tunnel.BuildConfig
import com.imediax.tunnel.crypto.SecretCrypto
import com.imediax.tunnel.data.TunnelApiClient
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

object AppUpdater {
    private const val UPDATES_DIR_NAME = "updates"
    private const val MAX_MANIFEST_BYTES = 65_536
    private const val MAX_APK_BYTES = 50L * 1024L * 1024L
    private const val MIN_FREE_SPACE_BUFFER_BYTES = 10L * 1024L * 1024L
    private const val MAX_DOWNLOAD_DURATION_MS = 5L * 60_000L
    private const val BUFFER_BYTES = 32_768

    private val json = Json {
        ignoreUnknownKeys = true
    }

    private fun updatesDir(context: Context): File = File(context.cacheDir, UPDATES_DIR_NAME)

    fun cleanupStaleUpdates(context: Context) {
        try {
            val dir = updatesDir(context)
            if (dir.exists()) {
                dir.listFiles()?.forEach { file ->
                    if (file.isFile && file.name.endsWith(".apk")) {
                        file.delete()
                    }
                }
            }
        } catch (_: Exception) {
            // Best-effort cleanup
        }
    }

    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun openUnknownAppsSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    suspend fun fetchLatestManifest(baseUrl: String): UpdateManifest = withContext(Dispatchers.IO) {
        val safeBase = TunnelApiClient.normalizeBaseUrl(baseUrl, allowCleartextLocal = BuildConfig.DEBUG)
        val url = "$safeBase/downloads/latest.json"
        TunnelApiClient.assertResolvedHostPublic(url, allowCleartextLocal = BuildConfig.DEBUG)
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Cache-Control", "no-store")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("Update check returned HTTP $code.")
            }
            val raw = conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var total = 0
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buf)
                    if (read < 0) break
                    total += read
                    if (total > MAX_MANIFEST_BYTES) {
                        throw IOException("Update manifest exceeded size limit.")
                    }
                    out.write(buf, 0, read)
                }
                out.toString(Charsets.UTF_8.name())
            }
            val parsed = json.decodeFromString<UpdateManifest>(raw)
            parsed.validate(serverBaseUrl = safeBase, allowCleartextLocal = BuildConfig.DEBUG)
        } finally {
            conn?.disconnect()
        }
    }

    private fun verifyApkPackageAndCert(context: Context, apkFile: File, expectedVersionCode: Int) {
        val pm = context.packageManager
        val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNATURES)
        } ?: throw SecurityException("Downloaded APK could not be parsed.")

        if (pkgInfo.packageName != context.packageName) {
            throw SecurityException("APK package name mismatch.")
        }
        val archiveVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.versionCode.toLong()
        }
        if (archiveVersionCode != expectedVersionCode.toLong()) {
            throw SecurityException("APK versionCode mismatch.")
        }
        val signerBytesList: List<ByteArray> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pkgInfo.signingInfo
                ?: throw SecurityException("APK is missing signing certificate.")
            val signers = if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
            signers?.map { it.toByteArray() }.orEmpty()
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.signatures?.map { it.toByteArray() }.orEmpty()
        }
        if (signerBytesList.isEmpty()) {
            throw SecurityException("APK contains no signing certificates.")
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val matchesOfficial = signerBytesList.any { certBytes ->
            val hex = SecretCrypto.buf2hex(digest.digest(certBytes))
            digest.reset()
            hex.equals(UpdateManifest.OFFICIAL_RELEASE_CERT_SHA256, ignoreCase = true)
        }
        if (!matchesOfficial && !BuildConfig.DEBUG) {
            throw SecurityException("APK signing certificate does not match official release key.")
        }
    }

    suspend fun downloadVerifiedApk(
        context: Context,
        manifest: UpdateManifest,
        onProgress: (Float) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val dir = updatesDir(context)
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Could not create update cache directory.")
        }
        val targetFile = File(dir, "tunnel-update-${manifest.versionCode}.apk")
        if (targetFile.exists()) {
            targetFile.delete()
        }

        val safeApkUrl = manifest.apkUrl.trim()
        TunnelApiClient.assertResolvedHostPublic(safeApkUrl, allowCleartextLocal = BuildConfig.DEBUG)

        var conn: HttpURLConnection? = null
        val digest = MessageDigest.getInstance("SHA-256")
        val startedElapsed = SystemClock.elapsedRealtime()
        var lastReportedPct = -1
        var lastReportedMs = 0L
        try {
            conn = (URL(safeApkUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 30_000
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Cache-Control", "no-store")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("APK download failed with HTTP $code.")
            }
            val expectedLength = conn.contentLengthLong
            if (expectedLength > MAX_APK_BYTES) {
                throw IOException("APK exceeds maximum allowed size.")
            }
            val requiredSpace = (if (expectedLength > 0L) expectedLength else MAX_APK_BYTES) + MIN_FREE_SPACE_BUFFER_BYTES
            if (dir.usableSpace < requiredSpace) {
                throw IOException("Not enough free storage space to download update.")
            }

            var downloaded = 0L
            conn.inputStream.use { input ->
                FileOutputStream(targetFile).use { output ->
                    val buf = ByteArray(BUFFER_BYTES)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (SystemClock.elapsedRealtime() - startedElapsed > MAX_DOWNLOAD_DURATION_MS) {
                            throw IOException("APK download timed out.")
                        }
                        val read = input.read(buf)
                        if (read < 0) break
                        downloaded += read
                        if (downloaded > MAX_APK_BYTES) {
                            throw IOException("APK download exceeded maximum allowed size.")
                        }
                        digest.update(buf, 0, read)
                        output.write(buf, 0, read)
                        if (expectedLength > 0L) {
                            val frac = (downloaded.toFloat() / expectedLength.toFloat()).coerceIn(0f, 1f)
                            val pct = (frac * 100f).toInt()
                            val nowElapsed = SystemClock.elapsedRealtime()
                            if (pct >= lastReportedPct + 1 || nowElapsed - lastReportedMs >= 100L) {
                                lastReportedPct = pct
                                lastReportedMs = nowElapsed
                                onProgress(frac)
                            }
                        }
                    }
                    output.fd.sync()
                }
            }
            if (downloaded <= 0L) {
                throw IOException("Downloaded APK is empty.")
            }
            val actualSha = SecretCrypto.buf2hex(digest.digest())
            if (!actualSha.equals(manifest.sha256, ignoreCase = true)) {
                targetFile.delete()
                throw SecurityException("APK SHA-256 verification failed. Download discarded.")
            }
            verifyApkPackageAndCert(context, targetFile, manifest.versionCode)
            onProgress(1f)
            targetFile
        } catch (e: Exception) {
            targetFile.delete()
            throw e
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun installApk(context: Context, apkFile: File) = withContext(Dispatchers.IO) {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            throw IOException("Verified APK file is missing.")
        }
        val packageInstaller = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apkFile.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                setPackageSource(PackageInstaller.PACKAGE_SOURCE_OTHER)
            }
        }
        val sessionId = packageInstaller.createSession(params)
        var session: PackageInstaller.Session? = null
        var committed = false
        try {
            session = packageInstaller.openSession(sessionId)
            session.openWrite("base.apk", 0L, apkFile.length()).use { out ->
                FileInputStream(apkFile).use { input ->
                    val buf = ByteArray(BUFFER_BYTES)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buf)
                        if (read < 0) break
                        out.write(buf, 0, read)
                    }
                }
                session.fsync(out)
            }
            val callbackIntent = Intent(context, UpdateInstallReceiver::class.java).apply {
                setPackage(context.packageName)
            }
            val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pendingIntent = PendingIntent.getBroadcast(context, sessionId, callbackIntent, pendingFlags)
            session.commit(pendingIntent.intentSender)
            committed = true
        } catch (e: Exception) {
            if (!committed) {
                try {
                    session?.abandon()
                } catch (_: Exception) {
                    // Ignore
                }
                try {
                    packageInstaller.abandonSession(sessionId)
                } catch (_: Exception) {
                    // Ignore if session already gone
                }
            }
            throw e
        } finally {
            try {
                session?.close()
            } catch (_: Exception) {
                // Ignore
            }
        }
    }
}
