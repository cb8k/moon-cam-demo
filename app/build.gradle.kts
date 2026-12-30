plugins {
    id("com.android.application")
}

val isolatedPose = providers.gradleProperty("moonIsolatedPose").orNull == "true"
val directorPoseEnabled = providers.gradleProperty("moonDirectorPose").orNull == "true" || isolatedPose

// Release signing credentials are injected, never committed to the repo.
// Keystore: $MOON_KS_PATH, else ~/.config/moon-cam/moon-cam-release.keystore,
// else ../signing/moon-cam-release.keystore (maintainer layout, outside the tree).
// Password: $MOON_KS_PASS, else ~/.config/moon-cam/ks-pass. Alias: $MOON_KS_ALIAS or "mooncam".
// Without both, release builds unsigned (assembleRelease still succeeds) so a
// fresh clone builds; check-release.sh rejects unsigned/debuggable APKs at ship time.
val moonHome = System.getenv("HOME") ?: System.getProperty("user.home")
val moonKsFile = listOfNotNull(
    System.getenv("MOON_KS_PATH"),
    "$moonHome/.config/moon-cam/moon-cam-release.keystore",
    rootProject.file("../signing/moon-cam-release.keystore").absolutePath
).map { File(it) }.firstOrNull { it.isFile }
val moonKsPass = System.getenv("MOON_KS_PASS")?.takeIf { it.isNotBlank() }
    ?: File(moonHome, ".config/moon-cam/ks-pass")
        .takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
val moonSigningReady = moonKsFile != null && moonKsPass != null
if (!moonSigningReady) {
    logger.lifecycle("Moon-Cam: release signing not configured (no keystore/password); release APK will be UNSIGNED.")
}

android {
    namespace = "io.github.mooncam.app"
    compileSdk = 37
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "io.github.kinggoer2088.mooncam"
        minSdk = 26
        targetSdk = 37
        if (providers.gradleProperty("moonQaAbi").orNull == "arm64-v8a") {
            ndk.abiFilters.add("arm64-v8a")
        }
        versionCode = 248
        versionName = "1.5.43"
    }

    sourceSets.named("main") {
        kotlin.directories.add(when {
            isolatedPose -> "src/isolatedPoseRuntime/java"
            directorPoseEnabled -> "src/directorPose/java"
            else -> "src/noDirectorPose/java"
        })
        if (isolatedPose) assets.directories.add("src/isolatedPose/assets")
        else if (directorPoseEnabled) assets.directories.add("src/directorPose/assets")
        if (isolatedPose) kotlin.directories.add("src/isolatedPose/java")
    }

    if (isolatedPose) {
        androidResources.noCompress.add("task")
        // Only the isolated service may ship. The GUI keeps INTERNET for explicit AI calls;
        // the pose service runs as an isolated UID with no permission inheritance.
        for (buildType in listOf("debug", "release")) {
            sourceSets.named(buildType) { manifest.srcFile("src/isolatedPose/AndroidManifest.xml") }
        }
    } else if (directorPoseEnabled) {
        // The official AAR unconditionally includes stats transport. The test APK must
        // be unable to make network calls until the production backend is isolated.
        sourceSets.named("debug") { manifest.srcFile("src/directorPose/AndroidManifest.xml") }
    }

    // APK download-size experiment only; compare install/startup before keeping.
    if (providers.gradleProperty("moonCompressedDex").orNull == "true") {
        packaging.dex.useLegacyPackaging = true
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
    defaultConfig.buildConfigField("boolean", "PLAY_BUILD", "false")

    signingConfigs {
        if (moonSigningReady) {
            create("release") {
                storeFile = moonKsFile
                storePassword = moonKsPass
                keyAlias = System.getenv("MOON_KS_ALIAS") ?: "mooncam"
                keyPassword = moonKsPass
            }
        }
    }

    buildTypes {
        debug {
            // Recovery builds must not silently replace the existing Android app signer.
            if (providers.gradleProperty("moonUnsignedCandidate").orNull == "true") signingConfig = null
        }
        release {
            isDebuggable = false
            // P0 hotfix 1.5.4: 1.5.3 was the first R8-minified release and
            // photo saving broke on device. Ship unminified (the codegen
            // every pre-1.5.3 build used) until R8 is re-verified on hardware.
            isMinifyEnabled = false
            isShrinkResources = false
            if (moonSigningReady) signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // Blocking again: verified 2026-12-19 lint has 0 errors
        // (353 warnings). Counts are annotated in CI via root build script.
        abortOnError = true
    }

}

androidComponents.beforeVariants(androidComponents.selector().withBuildType("release")) {
    // QA runs must never emit a release artifact. In-process pose stays debug-only
    // because the upstream MediaPipe AAR includes telemetry transports.
    if (directorPoseEnabled && !isolatedPose) it.enable = false
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.2")
    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")

    val cameraXVersion = "1.6.2"
    implementation("androidx.camera:camera-camera2:$cameraXVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraXVersion")
    implementation("androidx.camera:camera-view:$cameraXVersion")
    implementation("androidx.camera:camera-video:$cameraXVersion")
    implementation("androidx.camera:camera-extensions:$cameraXVersion")

    implementation("com.squareup.okhttp3:okhttp:5.5.0")
    if (directorPoseEnabled) implementation("com.google.mediapipe:tasks-vision:0.10.35")
}
