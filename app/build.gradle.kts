import org.jetbrains.kotlin.gradle.dsl.JvmTarget

val buildVersionName = (findProperty("versionName") as String?) ?: "0.1.0"
val buildVersionCode = (findProperty("versionCode") as String?)?.toIntOrNull() ?: 1

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.droidmcp"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.droidmcp"
        minSdk = 30          // Android 11: AccessibilityService.takeScreenshot()
        targetSdk = 35
        versionCode = buildVersionCode
        versionName = buildVersionName
    }

    buildFeatures {
        aidl = true          // Shizuku UserService interface
        buildConfig = true
    }

    signingConfigs {
        // CI (or a local shell) can supply a real release key; without one, release builds use the debug key.
        System.getenv("DROIDMCP_KEYSTORE")?.takeIf { it.isNotBlank() }?.let { path ->
            create("release") {
                storeFile = file(path)
                storePassword = System.getenv("DROIDMCP_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("DROIDMCP_KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: "droidmcp"
                keyPassword = System.getenv("DROIDMCP_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Sideload builds: sign with the debug key unless you configure your own.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            // Robolectric tests use the app's resources and manifest.
            isIncludeAndroidResources = true
        }
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/INDEX.LIST",
                "META-INF/DEPENDENCIES",
                "META-INF/io.netty.versions.properties",
                "META-INF/*.kotlin_module",
                "META-INF/versions/9/previous-compilation-data.bin",
            )
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("io.ktor:ktor-server-core:3.1.3")
    implementation("io.ktor:ktor-server-cio:3.1.3")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    testImplementation("org.robolectric:robolectric:4.18.1")
}
