plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// Release signing and versioning come from the environment (see docs/RELEASING.md).
// Without them, assembleRelease produces an unsigned APK.
val releaseKeystore: String? = System.getenv("AIRI_KEYSTORE_FILE")

android {
    namespace = "dev.airi.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.airi.app"
        minSdk = 30 // AccessibilityService.takeScreenshot()
        targetSdk = 36
        versionCode = System.getenv("AIRI_VERSION_CODE")?.toInt() ?: 1
        versionName = System.getenv("AIRI_VERSION_NAME") ?: "0.1.0"
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storeType = "PKCS12"
                storePassword = System.getenv("AIRI_KEYSTORE_PASSWORD")
                keyAlias = "airi"
                keyPassword = System.getenv("AIRI_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += setOf(
            "META-INF/INDEX.LIST",
            "META-INF/io.netty.versions.properties",
            "META-INF/DEPENDENCIES",
            "META-INF/*.kotlin_module",
        )
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.androidx.core)
    implementation(libs.coroutines.android)
    implementation(libs.zxing.core)
    // Optional at runtime: used only if the owner opts in (see GooglePlaces.kt).
    implementation(libs.play.services.location)
}
