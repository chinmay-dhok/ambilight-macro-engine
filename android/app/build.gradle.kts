import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun readConfig(key: String, fallback: String = ""): String {
    val raw = (localProps.getProperty(key) ?: System.getenv(key) ?: fallback)
    return raw.replace("\\", "\\\\").replace("\"", "\\\"")
}

android {
    namespace = "com.smarthome.ambilight"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.smarthome.ambilight"
        minSdk = 29
        targetSdk = 33 // Target 33 for Android 13/12 compatibility
        versionCode = 1
        versionName = "1.0"
        buildConfigField("String", "AMBIENT_BASE_URL", "\"${readConfig("AMBIENT_BASE_URL", "https://your-ambient-macro-engine.a.run.app")}\"")
        buildConfigField("String", "AMBIENT_API_TOKEN", "\"${readConfig("AMBIENT_API_TOKEN", "")}\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    
    // OkHttp for Cloud Run backend calls
    implementation("com.squareup.okhttp3:okhttp:4.11.0")
}
