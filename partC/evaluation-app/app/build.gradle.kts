plugins {
    id("com.android.application")
}

android {
    namespace = "edu.purdue.cs536.eval"
    compileSdk = 36

    defaultConfig {
        applicationId = "edu.purdue.cs536.eval"
        minSdk = 28
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
