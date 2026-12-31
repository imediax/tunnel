package com.imediax.tunnel.security

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

private val SUPPORTED_AUTHENTICATORS: Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
    } else {
        BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
    }

private tailrec fun Context.findFragmentActivity(): FragmentActivity? =
    when (this) {
        is FragmentActivity -> this
        is ContextWrapper -> baseContext.findFragmentActivity()
        else -> null
    }

fun Context.isChangingConfigurations(): Boolean =
    findFragmentActivity()?.isChangingConfigurations == true

fun canAuthenticateDeviceOrBiometric(context: Context): Boolean =
    BiometricManager.from(context).canAuthenticate(SUPPORTED_AUTHENTICATORS) ==
        BiometricManager.BIOMETRIC_SUCCESS

fun authenticateForAppUnlock(
    context: Context,
    onSuccess: () -> Unit,
    onErrorOrCancel: (String) -> Unit,
) {
    val activity = context.findFragmentActivity()
    if (activity == null) {
        onErrorOrCancel("Device authentication prompt is unavailable in this host.")
        return
    }
    if (!canAuthenticateDeviceOrBiometric(context)) {
        onErrorOrCancel(
            "No strong biometrics or device screen lock configured. Set a screen lock in Android Settings or disable App Lock below.",
        )
        return
    }

    val executor = ContextCompat.getMainExecutor(activity)
    val prompt = BiometricPrompt(
        activity,
        executor,
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                onSuccess()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (
                    errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_CANCELED
                ) {
                    onErrorOrCancel("Unlock canceled. Tap Unlock Tunnel to try again.")
                } else {
                    onErrorOrCancel("Authentication failed: $errString")
                }
            }
        },
    )

    val promptInfo = BiometricPrompt.PromptInfo.Builder()
        .setTitle("Unlock Tunnel")
        .setSubtitle("Authenticate with biometrics or your device PIN, pattern, or password")
        .setAllowedAuthenticators(SUPPORTED_AUTHENTICATORS)
        .build()

    try {
        prompt.authenticate(promptInfo)
    } catch (e: Exception) {
        onErrorOrCancel("Authentication failed: ${e.message ?: "prompt unavailable"}")
    }
}

fun clearClipboard(context: Context) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            clipboard.clearPrimaryClip()
        } else {
            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
        }
    } catch (_: Exception) {
        // Ignore platform clipboard restrictions when backgrounded
    }
}

fun copyToClipboard(
    context: Context,
    label: String,
    text: String,
    sensitive: Boolean = true,
) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(label, text)
    if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    clipboard.setPrimaryClip(clip)
    Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
}

fun shareInviteText(context: Context, inviteUrl: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Tunnel Private Invite")
        putExtra(Intent.EXTRA_TEXT, inviteUrl)
    }
    context.startActivity(Intent.createChooser(intent, "Share Tunnel Invite"))
}

fun generateQrBitmap(content: String, sizePx: Int = 560): Bitmap? {
    if (content.isBlank()) return null
    return try {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
            EncodeHintType.MARGIN to 2,
            EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val w = matrix.width
        val h = matrix.height
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val offset = y * w
            for (x in 0 until w) {
                pixels[offset + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
            }
        }
        Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565).apply {
            setPixels(pixels, 0, w, 0, 0, w, h)
        }
    } catch (_: Exception) {
        null
    }
}
