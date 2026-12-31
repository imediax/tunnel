import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.google.services)
    alias(libs.plugins.kotlin.serialization)
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

fun signingProp(propKey: String, envKey: String): String? {
    return keystoreProps.getProperty(propKey)?.takeIf { it.isNotBlank() }
        ?: System.getenv(envKey)?.takeIf { it.isNotBlank() }
}

val releaseStoreFilePath = signingProp("storeFile", "TUNNEL_KEYSTORE_PATH")
val releaseStorePassword = signingProp("storePassword", "TUNNEL_KEYSTORE_PASSWORD")
val releaseKeyAlias = signingProp("keyAlias", "TUNNEL_KEY_ALIAS")
val releaseKeyPassword = signingProp("keyPassword", "TUNNEL_KEY_PASSWORD")
val hasCustomReleaseKeystore =
    releaseStoreFilePath != null &&
        releaseStorePassword != null &&
        releaseKeyAlias != null &&
        releaseKeyPassword != null &&
        rootProject.file(releaseStoreFilePath).exists()

android {
    namespace = "com.imediax.tunnel"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.imediax.tunnel"
        minSdk = 26
        targetSdk = 36
        versionCode = 7
        versionName = "1.5.0"
        buildConfigField("String", "DEFAULT_BASE_URL", "\"https://tunnel-me.web.app\"")
    }

    signingConfigs {
        if (hasCustomReleaseKeystore) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFilePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasCustomReleaseKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        aidl = false
        buildConfig = true
        shaders = false
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencyLocking {
    lockAllConfigurations()
}

gradle.taskGraph.whenReady {
    val releasePackageTasks = setOf("assembleRelease", "bundleRelease", "packageRelease")
    if (!hasCustomReleaseKeystore && allTasks.any { it.name in releasePackageTasks }) {
        throw GradleException(
            "Release signing keystore is required for release APK/AAB builds. Configure android/keystore.properties or TUNNEL_KEYSTORE_* environment variables."
        )
    }
}

dependencies {
    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.biometric)
    // Override biometric 1.1.0's transitive fragment 1.2.5 (crashes ActivityResult RequestPermission with 16-bit requestCode check)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    implementation(libs.kotlinx.serialization.json)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    implementation(libs.zxing.core)
    implementation(libs.zxing.android.embedded)
}
