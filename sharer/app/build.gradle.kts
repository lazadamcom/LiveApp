
plugins {
    id("com.android.application")
    id("com.google.gms.google-services")
}

android {
    namespace = "com.liveapp.sharer"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.liveapp.sharer"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }
}

dependencies {
    implementation(platform("com.google.firebase:firebase-bom:35.3.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-database")

    // WebRTC for live screen video
    implementation("io.github.webrtc-sdk:android:150.7871.10")
}
