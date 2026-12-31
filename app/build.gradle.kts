plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.leemarsh.gafasvr"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.leemarsh.gafasvr"
        minSdk = 29
        targetSdk = 34
        versionCode = 9
        versionName = "1.8"
    }
    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.webkit:webkit:1.11.0")
}
