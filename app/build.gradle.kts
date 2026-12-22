import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.androidx.baselineprofile)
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
    implementation(platform(libs.compose.bom))
    implementation(libs.activity.compose)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material.icons)
    implementation(libs.material3)
    implementation(libs.adaptive.navigation)
    implementation(libs.exifinterface)
    implementation(libs.androidsvg)
    implementation(libs.compose.ui)
    implementation(libs.androidx.core)
    implementation(libs.androidx.splashscreen)
    implementation(libs.lifecycle.runtime)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.navigation3.runtime)
    implementation(libs.navigation3.ui)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    implementation(libs.work.runtime)
    implementation(libs.commons.csv)
    implementation(libs.jackson.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.immutable.collections)
    implementation(libs.uuid.creator)
    ksp(libs.room.compiler)

    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.test.junit4)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.uiautomator)
    debugImplementation(platform(libs.compose.bom))
    debugImplementation(libs.compose.test.manifest)
}
