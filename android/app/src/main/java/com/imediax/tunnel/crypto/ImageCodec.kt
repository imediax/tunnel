package com.imediax.tunnel.crypto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * RAM-only image codec for Tunnel E2EE photo attachments.
 *
 * - Reads selected photos strictly into RAM (zero cache/temp files written to disk).
 * - Parses JPEG EXIF orientation in pure Kotlin (no extra AndroidX dependency) so rotated camera
 *   photos display upright even after stripping all EXIF/GPS metadata during re-encoding.
 * - Adaptively scales and compresses to WebP (or JPEG fallback) <= 512 KiB.
 * - Guards against decompression bombs (> 4096 px edges) before decoding received photos.
 */
object ImageCodec {
    private const val MAX_RAW_INPUT_BYTES = 25 * 1024 * 1024 // 25 MiB raw input safety cap
    private val MAX_EDGES = intArrayOf(2048, 1600, 1280, 960, 720, 512)
    private val QUALITIES = intArrayOf(86, 78, 68, 56, 44)

    /**
     * Parses JPEG EXIF Orientation tag (0x0112) from raw JPEG bytes without external libraries.
     * Returns 1..8 (1 = normal / missing / non-JPEG).
     */
    fun parseJpegExifOrientation(bytes: ByteArray): Int {
        if (bytes.size < 12) return 1
        if ((bytes[0].toInt() and 0xFF) != 0xFF || (bytes[1].toInt() and 0xFF) != 0xD8) return 1

        var offset = 2
        while (offset + 4 <= bytes.size) {
            // Skip any 0xFF fill bytes before marker
            while (offset < bytes.size && (bytes[offset].toInt() and 0xFF) == 0xFF) {
                offset++
            }
            if (offset >= bytes.size) return 1
            val marker = bytes[offset].toInt() and 0xFF
            offset++

            // SOS (0xDA) or EOI (0xD9): metadata segments finished
            if (marker == 0xDA || marker == 0xD9) return 1
            // Standalone markers without length
            if (marker == 0x01 || marker in 0xD0..0xD7) continue

            if (offset + 2 > bytes.size) return 1
            val segLen = readU16BE(bytes, offset)
            if (segLen < 2 || offset + segLen > bytes.size) return 1

            // APP1 (0xE1) with "Exif\0\0" header
            if (marker == 0xE1 && segLen >= 16) {
                val dataStart = offset + 2
                if (
                    bytes[dataStart] == 'E'.code.toByte() &&
                    bytes[dataStart + 1] == 'x'.code.toByte() &&
                    bytes[dataStart + 2] == 'i'.code.toByte() &&
                    bytes[dataStart + 3] == 'f'.code.toByte() &&
                    bytes[dataStart + 4] == 0.toByte() &&
                    bytes[dataStart + 5] == 0.toByte()
                ) {
                    return parseTiffOrientation(bytes, dataStart + 6, offset + segLen)
                }
            }
            offset += segLen
        }
        return 1
    }

    private fun parseTiffOrientation(bytes: ByteArray, tiffStart: Int, limit: Int): Int {
        if (tiffStart + 8 > limit) return 1
        val littleEndian = when {
            bytes[tiffStart] == 'I'.code.toByte() && bytes[tiffStart + 1] == 'I'.code.toByte() -> true
            bytes[tiffStart] == 'M'.code.toByte() && bytes[tiffStart + 1] == 'M'.code.toByte() -> false
            else -> return 1
        }
        val magic = readU16(bytes, tiffStart + 2, littleEndian)
        if (magic != 0x002A) return 1
        val ifdOffset = readU32(bytes, tiffStart + 4, littleEndian)
        if (ifdOffset < 8L) return 1
        val ifdStartLong = tiffStart.toLong() + ifdOffset
        if (ifdStartLong + 2L > limit.toLong() || ifdStartLong > Int.MAX_VALUE) return 1
        val ifdStart = ifdStartLong.toInt()
        val entryCount = readU16(bytes, ifdStart, littleEndian).coerceAtMost(256)
        var entryPos = ifdStart + 2
        for (i in 0 until entryCount) {
            if (entryPos + 12 > limit) break
            val tag = readU16(bytes, entryPos, littleEndian)
            if (tag == 0x0112) {
                val type = readU16(bytes, entryPos + 2, littleEndian)
                val count = readU32(bytes, entryPos + 4, littleEndian)
                if (type == 3 && count == 1L) {
                    val value = readU16(bytes, entryPos + 8, littleEndian)
                    return if (value in 1..8) value else 1
                }
                return 1
            }
            entryPos += 12
        }
        return 1
    }

    private fun readU16BE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    private fun readU16(bytes: ByteArray, offset: Int, littleEndian: Boolean): Int {
        val b0 = bytes[offset].toInt() and 0xFF
        val b1 = bytes[offset + 1].toInt() and 0xFF
        return if (littleEndian) (b1 shl 8) or b0 else (b0 shl 8) or b1
    }

    private fun readU32(bytes: ByteArray, offset: Int, littleEndian: Boolean): Long {
        val b0 = (bytes[offset].toInt() and 0xFF).toLong()
        val b1 = (bytes[offset + 1].toInt() and 0xFF).toLong()
        val b2 = (bytes[offset + 2].toInt() and 0xFF).toLong()
        val b3 = (bytes[offset + 3].toInt() and 0xFF).toLong()
        return if (littleEndian) {
            b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        } else {
            (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        }
    }

    private fun computeInSampleSize(width: Int, height: Int, maxEdge: Int): Int {
        var sample = 1
        val maxDim = maxOf(width, height)
        while (maxDim / (sample * 2) >= maxEdge) {
            sample *= 2
        }
        return sample
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        if (orientation <= 1) return bitmap
        val matrix = Matrix()
        when (orientation) {
            2 -> matrix.setScale(-1f, 1f)
            3 -> matrix.setRotate(180f)
            4 -> {
                matrix.setRotate(180f)
                matrix.postScale(-1f, 1f)
            }
            5 -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            6 -> matrix.setRotate(90f)
            7 -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            8 -> matrix.setRotate(-90f)
            else -> return bitmap
        }
        val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (transformed !== bitmap) {
            bitmap.recycle()
        }
        return transformed
    }

    private fun readUriBounded(context: Context, uri: Uri): ByteArray {
        val mime = context.contentResolver.getType(uri)?.lowercase()
        if (mime != null && (mime == "image/svg+xml" || !mime.startsWith("image/"))) {
            throw IOException("Unsupported file type. Choose a standard photo.")
        }
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Could not open selected photo.")
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_RAW_INPUT_BYTES) {
                    throw IOException("Selected image file exceeds the 25 MB source limit.")
                }
                out.write(buf, 0, n)
            }
            val data = out.toByteArray()
            if (data.isEmpty()) throw IOException("Selected image file is empty.")
            return data
        }
    }

    /**
     * Reads a photo from [uri] strictly in RAM, strips EXIF/GPS metadata via re-encoding,
     * and compresses it under [maxBytes] (default 512 KiB) as WebP or JPEG.
     */
    fun encodeUriToPhoto(
        context: Context,
        uri: Uri,
        maxBytes: Int = SecretCrypto.MAX_IMAGE_BYTES,
    ): DecryptedImage {
        val rawBytes = readUriBounded(context, uri)
        var orientedBitmap: Bitmap? = null
        try {
            val orientation = parseJpegExifOrientation(rawBytes)
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, boundsOpts)
            val srcW = boundsOpts.outWidth
            val srcH = boundsOpts.outHeight
            if (srcW <= 0 || srcH <= 0) {
                throw IOException("Selected file is not a supported photo.")
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(srcW, srcH, MAX_EDGES[0])
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
                ?: throw IOException("Could not decode photo.")
            orientedBitmap = applyExifOrientation(decoded, orientation)

            val webpFormat = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            val formats = listOf(
                webpFormat to "image/webp",
                Bitmap.CompressFormat.JPEG to "image/jpeg",
            )

            for (maxEdge in MAX_EDGES) {
                val base = orientedBitmap
                val maxSide = maxOf(base.width, base.height)
                val scaled: Bitmap = if (maxSide > maxEdge) {
                    val scale = maxEdge.toFloat() / maxSide.toFloat()
                    val w = (base.width * scale).toInt().coerceAtLeast(1)
                    val h = (base.height * scale).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(base, w, h, true)
                } else {
                    base
                }
                try {
                    for ((fmt, mime) in formats) {
                        for (q in QUALITIES) {
                            val baos = ByteArrayOutputStream()
                            val ok = scaled.compress(fmt, q, baos)
                            if (!ok) continue
                            val outBytes = baos.toByteArray()
                            if (outBytes.isNotEmpty() && outBytes.size <= maxBytes) {
                                SecretCrypto.validateImageBytes(outBytes, mime)
                                return DecryptedImage(
                                    bytes = outBytes,
                                    mime = mime,
                                    width = scaled.width,
                                    height = scaled.height,
                                )
                            }
                        }
                    }
                } finally {
                    if (scaled !== base) {
                        scaled.recycle()
                    }
                }
            }
            throw IOException("Could not compress photo under the 512 KB limit.")
        } finally {
            SecretCrypto.zeroize(rawBytes)
            orientedBitmap?.recycle()
        }
    }

    /**
     * Safely decodes a validated decrypted photo in RAM with decompression-bomb protection.
     */
    fun decodePhotoBitmap(image: DecryptedImage, maxEdgePx: Int = 2048): Bitmap? {
        return try {
            SecretCrypto.validateImageBytes(image.bytes, image.mime)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(image.bytes, 0, image.bytes.size, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0 || w > SecretCrypto.MAX_IMAGE_DIM || h > SecretCrypto.MAX_IMAGE_DIM) {
                return null
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(w, h, maxEdgePx)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeByteArray(image.bytes, 0, image.bytes.size, opts)
        } catch (_: Exception) {
            null
        }
    }
}
