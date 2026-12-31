# Keep AndroidViewModel 1-arg Application constructor
-keep class com.imediax.tunnel.ui.TunnelViewModel {
    public <init>(android.app.Application);
}

# Keep kotlinx.serialization serializers for crypto, API, update, and contact models
-keepattributes *Annotation*, InnerClasses, Signature
-keep,includedescriptorclasses class com.imediax.tunnel.crypto.**$$serializer { *; }
-keep,includedescriptorclasses class com.imediax.tunnel.data.**$$serializer { *; }
-keep,includedescriptorclasses class com.imediax.tunnel.update.**$$serializer { *; }
-keep,includedescriptorclasses class com.imediax.tunnel.contacts.**$$serializer { *; }
-keepclassmembers class com.imediax.tunnel.crypto.** {
    *** Companion;
}
-keepclassmembers class com.imediax.tunnel.data.** {
    *** Companion;
}
-keepclassmembers class com.imediax.tunnel.update.** {
    *** Companion;
}
-keepclassmembers class com.imediax.tunnel.contacts.** {
    *** Companion;
}
-keepclasseswithmembers class com.imediax.tunnel.crypto.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.imediax.tunnel.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.imediax.tunnel.update.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.imediax.tunnel.contacts.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# ZXing Embedded QR scanner activity & app services/receivers
-keep class com.journeyapps.barcodescanner.CaptureActivity { *; }
-keep class com.imediax.tunnel.security.SecureCaptureActivity { *; }
-keep class com.imediax.tunnel.security.TunnelKeepAliveService { *; }
-keep class com.imediax.tunnel.contacts.TunnelFirebaseMessagingService { *; }
-keep class com.imediax.tunnel.contacts.RingActionReceiver { *; }
-keep class com.imediax.tunnel.update.UpdateInstallReceiver { *; }

# BiometricPrompt callbacks
-keepclassmembers class * extends androidx.biometric.BiometricPrompt$AuthenticationCallback {
    *;
}
