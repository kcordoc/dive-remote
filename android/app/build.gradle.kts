import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Reads a private file that isn't in the repo. Empty when there is none.
fun privateFile(path: String) = Properties().apply {
    val file = rootProject.file(path)
    if (file.exists()) file.inputStream().use { load(it) }
}

// The same file the iPhone app is built from.
val prefix = privateFile("../.env").getProperty("BUNDLE_PREFIX")?.trim('"', '\'', ' ') ?: "com.example"
val signing = privateFile("keystore.properties")

android {
    namespace = "app.diveremote"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "$prefix.diveremote"
        minSdk = 29 // The first with TLS 1.3, which the Mac requires.
        targetSdk = 37
        versionCode = 2
        versionName = "1.0"
    }

    signingConfigs {
        if (!signing.isEmpty) {
            create("release") {
                storeFile = rootProject.file(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // Leaves out the thousands of icons the app doesn't use.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }

    testOptions { unitTests { isIncludeAndroidResources = true } }

    sourceSets {
        getByName("main") { kotlin.directories += "src/main/kotlin" }
        getByName("test") { kotlin.directories += "src/test/kotlin" }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.animation)
    implementation(libs.compose.icons) // Only the drawings. Nothing here uses Material's theme.
    implementation(libs.okhttp)
    implementation(libs.serialization.json)
    implementation(libs.coroutines.android)
    testImplementation(libs.okhttp.tls)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
