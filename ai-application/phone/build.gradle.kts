import java.util.Properties

plugins {
    id("com.android.application")
}

// The Anthropic API key is baked into the app at build time. It comes from local.properties
// (gitignored) or the ANTHROPIC_API_KEY environment variable - never from tracked source.
val anthropicApiKey: String = Properties().run {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
    getProperty("anthropic.apiKey") ?: System.getenv("ANTHROPIC_API_KEY") ?: ""
}

android {
    namespace = "edu.purdue.cs536.sgai.phone"
    compileSdk = 36

    defaultConfig {
        applicationId = "edu.purdue.cs536.sgai.phone"
        minSdk = 28
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        buildConfigField("String", "ANTHROPIC_API_KEY", "\"$anthropicApiKey\"")
        // Pixel phones are arm64; ML Kit's native libraries for other CPUs would double the APK.
        // (Add "x86_64" to run the app on the Android emulator.)
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    packaging {
        resources {
            // Duplicate license/metadata files shipped by the SDK's dependencies.
            excludes += setOf("META-INF/*.md", "META-INF/LICENSE*", "META-INF/NOTICE*",
                "META-INF/versions/**", "META-INF/*.kotlin_module", "META-INF/DEPENDENCIES")
        }
    }
}

dependencies {
    implementation(project(":common"))
    implementation("com.anthropic:anthropic-java:3.3.0")
    // On-device text recognition (bundled Latin model; works offline) for the slide check.
    implementation("com.google.mlkit:text-recognition:16.0.1")
}
