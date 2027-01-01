plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "be.thebrokebelgian.famomaps"
    compileSdk = 36
    buildToolsVersion = "36.1.0"
    defaultConfig {
        applicationId = "be.thebrokebelgian.famomaps"
        minSdk = 26
        targetSdk = 36
        versionCode = 27
        versionName = "0.13.0"
        // De x86-varianten zijn enkel nuttig voor een emulator.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") + if (project.hasProperty("emulator")) listOf("x86_64") else emptyList() }
    }
    // Vaste debug-sleutel: elke nieuwe APK kan over de vorige geïnstalleerd worden, met behoud van gegevens.
    signingConfigs { getByName("debug") { storeFile = file("debug.keystore") } }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // De kaarten in de app worden ter plekke gelezen, niet eerst uitgepakt.
    androidResources { noCompress += "pmtiles" }
    packaging { resources { excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1") } }
    testOptions { unitTests.isReturnDefaultValues = true }
}
dependencies {
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.compose.material3:material3:1.4.0")
    implementation("androidx.compose.foundation:foundation:1.10.3")
    implementation("androidx.compose.ui:ui:1.10.3")
    implementation("androidx.compose.animation:animation:1.10.3")
    implementation("io.github.kyant0:backdrop:1.0.6")
    implementation("io.github.kyant0:shapes:1.2.0")
    implementation("org.maplibre.gl:android-sdk:13.9.0")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation(project(":brouter"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
