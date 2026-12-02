import java.util.Properties

plugins {
    id("com.android.application")
    kotlin("plugin.compose")
    kotlin("plugin.serialization")
    id("com.google.devtools.ksp")
    id("androidx.baselineprofile")
}

val localSigning = Properties()
val localSigningFile = rootProject.file(".secrets/signing.properties")
if (localSigningFile.isFile) localSigningFile.inputStream().use(localSigning::load)

fun signingValue(name: String): String? = providers.environmentVariable(name).orNull
    ?: localSigning.getProperty(name)

val appVersionName = providers.gradleProperty("subtrace.versionName").get()
val appVersionCode = providers.gradleProperty("subtrace.versionCode").get().toInt()
val semVer = Regex(
    """^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-((?:0|[1-9]\d*|\d*[A-Za-z-][0-9A-Za-z-]*)(?:\.(?:0|[1-9]\d*|\d*[A-Za-z-][0-9A-Za-z-]*))*))?(?:\+([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?$"""
)
require(semVer.matches(appVersionName)) { "subtrace.versionName must follow SemVer 2.0.0" }
require(appVersionCode in 1..2_100_000_000) { "subtrace.versionCode is outside the Android range" }
version = appVersionName

android {
    namespace = "icu.gxb.subtrace"
    compileSdk { version = release(37) }

    defaultConfig {
        applicationId = "icu.gxb.subtrace"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    val signingPath = signingValue("ANDROID_KEYSTORE_PATH")
    if (signingPath != null) {
        signingConfigs.create("release") {
            storeFile = rootProject.file(signingPath)
            storeType = "PKCS12"
            storePassword = requireNotNull(signingValue("ANDROID_KEYSTORE_PASSWORD"))
            keyAlias = requireNotNull(signingValue("ANDROID_KEY_ALIAS"))
            keyPassword = requireNotNull(signingValue("ANDROID_KEY_PASSWORD"))
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("release")
    }

    buildTypes.named("release") {
        isMinifyEnabled = true
        isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }

    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { animationsDisabled = true }
}

kotlin { jvmToolchain(17) }

ksp { arg("room.schemaLocation", file("schemas").absolutePath) }

baselineProfile {
    filter { include("icu.gxb.subtrace.**") }
}

dependencies {
    baselineProfile(project(":baselineprofile"))
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.compose.material3.adaptive:adaptive-navigation3:1.3.0")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("com.caverock:androidsvg-aar:1.4")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.4")
    implementation("androidx.navigation3:navigation3-runtime:1.2.2")
    implementation("androidx.navigation3:navigation3-ui:1.2.2")
    implementation("androidx.room:room-runtime:2.8.4")
    implementation("androidx.room:room-ktx:2.8.4")
    implementation("androidx.work:work-runtime-ktx:2.11.1")
    implementation("org.apache.commons:commons-csv:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    ksp("androidx.room:room-compiler:2.8.4")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.09.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
