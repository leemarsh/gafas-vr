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
        versionCode = 11
        versionName = "1.9.1"
    }
    // Firma fija: así cada APK nuevo se instala encima del anterior sin borrar nada.
    signingConfigs {
        getByName("debug") {
            storeFile = file("gafasvr.keystore")
            storePassword = "gafasvr123"
            keyAlias = "gafasvr"
            keyPassword = "gafasvr123"
        }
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
