plugins {
    id("com.android.application")
}

android {
    namespace = "edu.purdue.cs536.sgstream.phone"
    compileSdk = 36

    defaultConfig {
        applicationId = "edu.purdue.cs536.sgstream.phone"
        minSdk = 28
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(project(":protocol"))
}
