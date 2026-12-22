
plugins {
    id("com.android.application")
    id("com.google.gms.google-services")
}

val turnUsername = providers.environmentVariable("METERED_TURN_USERNAME").orElse("").get()
val turnCredential = providers.environmentVariable("METERED_TURN_CREDENTIAL").orElse("").get()

android {
    namespace = "com.liveapp.controller"
    compileSdk = 35

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        applicationId = "com.liveapp.controller"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        buildConfigField("String", "METERED_TURN_USERNAME", "\"${turnUsername}\"")
        buildConfigField("String", "METERED_TURN_CREDENTIAL", "\"${turnCredential}\"")
    }
}

dependencies {
    implementation(platform("com.google.firebase:firebase-bom:35.3.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-database")
    implementation("io.github.webrtc-sdk:android:150.7871.10")
}
