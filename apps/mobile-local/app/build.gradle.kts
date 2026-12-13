import java.io.File
import java.text.SimpleDateFormat
import java.util.Date

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.rizetune.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.rizetune.local" // separate app: installs side by side with the server edition
        minSdk = 26
        targetSdk = 36
        // minutes since epoch → every build is newer than the last (in-app auto-update compares this)
        versionCode = (System.currentTimeMillis() / 60000L).toInt()
        versionName = "1.2." + SimpleDateFormat("yyMMdd.HHmm").format(Date())
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Release signing for open source: nothing is read from the repo. Set these as environment variables or in
    // ~/.gradle/gradle.properties (keep the keystore out of git and back it up — phones only accept updates signed
    // with the same key):
    //   RIZETUNE_KEYSTORE=/path/to/release.jks   RIZETUNE_KEYSTORE_PASSWORD=…   RIZETUNE_KEY_ALIAS=…   RIZETUNE_KEY_PASSWORD=…
    // When they are absent the release build falls back to the debug key, so anyone can build.
    fun signingValue(name: String): String? = (System.getenv(name) ?: providers.gradleProperty(name).orNull)?.takeIf { it.isNotBlank() }
    val keystorePath = signingValue("RIZETUNE_KEYSTORE")
    signingConfigs {
        if (keystorePath != null && File(keystorePath).exists()) create("release") {
            storeFile = File(keystorePath)
            storePassword = signingValue("RIZETUNE_KEYSTORE_PASSWORD")
            keyAlias = signingValue("RIZETUNE_KEY_ALIAS")
            keyPassword = signingValue("RIZETUNE_KEY_PASSWORD") ?: signingValue("RIZETUNE_KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        debug { applicationIdSuffix = ".qa"; versionNameSuffix = "-qa" } // side-by-side phone test build, never published
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true // required by NewPipeExtractor below minSdk 33
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    implementation("androidx.palette:palette-ktx:1.1.0")
    implementation("io.coil-kt.coil3:coil-compose:3.6.3")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.6.3")
    implementation("io.coil-kt.coil3:coil-gif:3.6.3")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:core:1.6.1")          // animated WebP/GIF stickers
    implementation("androidx.media3:media3-ui:1.11.1")         // chat video player
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    // on-device music search / streaming / download (YouTube Music), no server
    implementation("com.github.teamnewpipe:NewPipeExtractor:v0.27.1")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    // JVM unit tests (pure logic only: LRC parsing, matching, file naming, tag readers/writers)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // the real org.json: Android's is a stub on the JVM
}
