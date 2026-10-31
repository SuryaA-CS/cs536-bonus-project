plugins {
    id("com.android.application")
}

android {
    namespace = "edu.purdue.cs536.sgai.glass"
    compileSdk = 36

    defaultConfig {
        applicationId = "edu.purdue.cs536.sgai.glass"
        minSdk = 28 // INMO Air2 runs Android 9
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(project(":common"))
}
