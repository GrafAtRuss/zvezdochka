plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val releaseStore = System.getenv("ZVEZDA_STORE_FILE")?.let { file(it) }

android {
    namespace = "com.zvezdochka.kids"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.zvezdochka.kids"
        minSdk = 24
        targetSdk = 34
        versionCode = 34
        versionName = "1.0.34"
    }

    signingConfigs {
        if (releaseStore != null) {
            create("upload") {
                storeFile = releaseStore
                storePassword = System.getenv("ZVEZDA_STORE_PASSWORD")
                keyAlias = System.getenv("ZVEZDA_KEY_ALIAS")
                keyPassword = System.getenv("ZVEZDA_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            if (releaseStore != null) {
                signingConfig = signingConfigs.getByName("upload")
            }
        }
        release {
            isMinifyEnabled = false
            signingConfig = if (releaseStore != null) {
                signingConfigs.getByName("upload")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.4.1")
}
