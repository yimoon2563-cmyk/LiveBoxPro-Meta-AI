plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.liveboxpro.byaa"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.liveboxpro.byaa"
        minSdk = 24
        targetSdk = 35
        versionCode = 2
        versionName = "2.0-complete"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.github.pedroSG94.RootEncoder:library:2.8.2")
    implementation("com.github.pedroSG94.RootEncoder:extra-sources:2.8.2")
    implementation("com.google.zxing:core:3.5.3")
}
