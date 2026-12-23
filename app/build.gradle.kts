// SPDX-License-Identifier: Apache-2.0
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

/** A setting of the machine that builds, from its environment. */
fun setting(name: String): String? = providers.environmentVariable("SOTTO_$name").orNull?.ifEmpty { null }

// The signing key comes from there too, so none of it is in the repository. Without it a release is signed with
// the debug key.
val store = setting("STORE_FILE")

android {
    namespace = "com.serigalan.sotto"
    compileSdk = 37
    // The NDK only strips debug symbols from Signal's libraries. A folder can be named instead of an installed one.
    ndkVersion = "28.2.13676358"
    setting("NDK")?.let { ndkPath = it }

    defaultConfig {
        applicationId = "com.serigalan.sotto"
        minSdk = 31
        // The Kompakt runs Android 12.
        targetSdk = 31
        versionCode = 6
        versionName = "0.5.1"
        ndk { abiFilters += "arm64-v8a" }
        manifestPlaceholders["label"] = setting("LABEL") ?: "Sotto"
        buildConfigField("String", "LIBSIGNAL", "\"${libs.versions.libsignal.get()}\"")
    }

    signingConfigs {
        if (store != null) {
            create("release") {
                storeFile = file(store)
                storePassword = setting("STORE_PASSWORD")
                keyAlias = setting("KEY_ALIAS")
                keyPassword = setting("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // Compose is noticeably slow on this phone without it.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            excludes += "**/libsignal_jni_testing.so"
            // A store would compress them on the way to the phone. Here the APK is loaded as it is, so it is done in it.
            useLegacyPackaging = true
        }
        // libsignal-client brings its libraries for desktop computers along.
        resources { excludes += setOf("libsignal_jni*.so", "libsignal_jni*.dylib", "signal_jni*.dll", "META-INF/{AL2.0,LGPL2.1}") }
    }

    // Libraries bring the licences of what they are made of along; those of a test library are of no use here.
    androidResources { ignoreAssetsPatterns += "libsignal-testing.md" }

    lint { disable += "ExpiredTargetSdkVersion" }

    testOptions { unitTests.isIncludeAndroidResources = true }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_21) } }

dependencies {
    implementation(project(":ui"))
    implementation(project(":signal"))
    implementation(project(":calls"))
    implementation(libs.libsignal.android)
    implementation(libs.coroutines.android)
    implementation(libs.sqldelight.android)
    implementation(libs.sqlcipher)
    implementation(libs.zxing)
    coreLibraryDesugaring(libs.desugar)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.sqldelight.jdbc)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test)
}

/** Unstripped libraries make the APK several times as big without any warning, so its size is checked. */
val mostMegabytes = 25

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val apk = variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.APK)
        val most = mostMegabytes
        val check = tasks.register("checkApkSize") {
            inputs.dir(apk)
            doLast {
                for (file in apk.get().asFile.listFiles().orEmpty().filter { it.extension == "apk" }) {
                    val size = file.length() / 1_000_000
                    if (size > most) throw GradleException("${file.name} has $size MB, at most $most: are the native libraries stripped?")
                    logger.lifecycle("${file.name}: $size MB")
                }
            }
        }
        tasks.matching { it.name == "assembleRelease" }.configureEach { finalizedBy(check) }
    }
}
