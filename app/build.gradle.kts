plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val updateManifestPublicKeyB64 = providers.gradleProperty("XLINK_UPDATE_MANIFEST_PUBLIC_KEY_B64")
    .orNull.orEmpty()
require(updateManifestPublicKeyB64.matches(Regex("[A-Za-z0-9+/=]*"))) {
    "XLINK_UPDATE_MANIFEST_PUBLIC_KEY_B64 must be standard Base64"
}

val releaseStorePath = providers.gradleProperty("XLINK_RELEASE_STORE_FILE")
    .orElse(providers.environmentVariable("XLINK_RELEASE_STORE_FILE")).orNull
val releaseStorePassword = providers.gradleProperty("XLINK_RELEASE_STORE_PASSWORD")
    .orElse(providers.environmentVariable("XLINK_RELEASE_STORE_PASSWORD")).orNull
val releaseKeyAlias = providers.gradleProperty("XLINK_RELEASE_KEY_ALIAS")
    .orElse(providers.environmentVariable("XLINK_RELEASE_KEY_ALIAS")).orNull
val releaseKeyPassword = providers.gradleProperty("XLINK_RELEASE_KEY_PASSWORD")
    .orElse(providers.environmentVariable("XLINK_RELEASE_KEY_PASSWORD")).orNull
val releaseSigningReady = listOf(
    releaseStorePath, releaseStorePassword, releaseKeyAlias, releaseKeyPassword
).all { !it.isNullOrBlank() } && releaseStorePath?.let { file(it).isFile } == true

if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}

android {
    namespace = "com.example.xxxlinkxxx"
    compileSdk = 34
    ndkVersion = "26.1.10909125"
    val projectDebugKeystore = file("signing/debug.keystore")

    defaultConfig {
        applicationId = "com.example.xxxlinkxxx"
        minSdk = 23
        targetSdk = 34
        versionCode = 3006
        versionName = "3.2.4-beta"
        buildConfigField("String", "UPDATE_MANIFEST_PUBLIC_KEY_B64", "\"$updateManifestPublicKeyB64\"")

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }

    }

    signingConfigs {
        getByName("debug") {
            if (projectDebugKeystore.exists()) {
                storeFile = projectDebugKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
        if (releaseSigningReady) {
            create("release") {
                storeFile = file(requireNotNull(releaseStorePath))
                storePassword = requireNotNull(releaseStorePassword)
                keyAlias = requireNotNull(releaseKeyAlias)
                keyPassword = requireNotNull(releaseKeyPassword)
            }
        }
    }

    buildTypes {
        getByName("release") {
            // R8 disabled in v1.14.22 — minified build crashed in
            // org.webrtc.NativeLibrary$DefaultLoader.load. Existing keep-rules
            // weren't enough; needs deeper investigation before re-enabling.
            isMinifyEnabled = false
            isShrinkResources = false
            if (releaseSigningReady) signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        getByName("debug") {
            isMinifyEnabled = false
            if (projectDebugKeystore.exists()) {
                signingConfig = signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    // Подключение CMake для сборки codec2_bridge и codec2
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }

    lint {
        baseline = file("lint-baseline.xml")
        warningsAsErrors = true
        disable += "GradleDependency"
    }

    // Rename APK outputs to `x-link-<versionName>[-debug].apk` so the file the
    // user downloads to their phone has a recognizable name.
    applicationVariants.all {
        val variant = this
        outputs.all {
            val output = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
            val suffix = if (variant.buildType.name == "debug") "-debug" else ""
            output.outputFileName = "x-link-${variant.versionName}${suffix}.apk"
        }
    }
}

// Aggregate tasks such as `assemble` eventually execute release-named child
// tasks, so guard execution rather than relying on the originally requested name.
fun String.isReleaseExecutionTask(): Boolean =
    contains("release", ignoreCase = true) && !contains("clean", ignoreCase = true)

tasks.configureEach {
    if (name.isReleaseExecutionTask()) {
        doFirst {
            require(releaseSigningReady) {
                "Release tasks require external XLINK_RELEASE_* signing configuration; debug signing is forbidden"
            }
        }
    }
}
gradle.taskGraph.whenReady {
    if (allTasks.any { it.project == project && it.name.isReleaseExecutionTask() }) {
        require(releaseSigningReady) {
            "Release task graph requires external XLINK_RELEASE_* signing configuration; debug signing is forbidden"
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")

    // ===== WebRTC =====
    implementation("io.github.webrtc-sdk:android:144.7559.01")

    // ===== Firebase Firestore + Auth + Functions =====
    implementation(platform("com.google.firebase:firebase-bom:33.2.0"))
    implementation("com.google.firebase:firebase-firestore-ktx")
    implementation("com.google.firebase:firebase-messaging-ktx")
    implementation("com.google.firebase:firebase-auth-ktx")
    implementation("com.google.firebase:firebase-functions-ktx")

    // ===== Kotlin stdlib =====
    implementation("org.jetbrains.kotlin:kotlin-stdlib:1.9.23")

    // ===== WorkManager =====
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // ===== QR (generation + scanning) =====
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0") { isTransitive = false }

    // ===== AndroidX UI =====
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")

    // ===== Biometric =====
    implementation("androidx.biometric:biometric:1.1.0")

    // ===== Encrypted SharedPreferences (Keystore-wrapped master key) =====
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // Reviewed lightweight EC arithmetic for the unwired portable-identity design seam.
    // No provider is registered globally; JCA remains responsible only for key materialization.
    implementation("org.bouncycastle:bcprov-jdk18on:1.84")
}
