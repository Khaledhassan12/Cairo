plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
}

val cairoKeystore = rootProject.file("cairo.jks")
fun envOr(name: String, fallback: String): String = System.getenv(name)?.takeIf { it.isNotEmpty() } ?: fallback
val cairoStorePassword = System.getenv("CAIRO_KEYSTORE_PASSWORD").orEmpty()
val cairoKeyAlias = System.getenv("CAIRO_KEY_ALIAS").orEmpty()
val cairoKeyPassword = System.getenv("CAIRO_KEY_PASSWORD")?.takeIf { it.isNotEmpty() } ?: cairoStorePassword
val hasReleaseSigning = cairoKeystore.exists() && cairoStorePassword.isNotEmpty() && cairoKeyAlias.isNotEmpty()

android {
    namespace = "khaled.banzema.cairo.phone"
    compileSdk = 37
    defaultConfig {
        applicationId = "Banzema.Cairo"
        minSdk = 29
        targetSdk = 36
        versionCode = envOr("CAIRO_VERSION_CODE", "10").toInt()
        versionName = envOr("CAIRO_VERSION_NAME", "1.0.0")
    }
    buildFeatures { compose = true }
    // The dialog under test reads a string resource, so the unit test needs
    // the merged resources on its classpath.
    testOptions { unitTests.isIncludeAndroidResources = true }
    lint { checkReleaseBuilds = false }

    signingConfigs {
        if (hasReleaseSigning) {
            create("cairo") {
                storeFile = cairoKeystore
                storePassword = cairoStorePassword
                keyAlias = cairoKeyAlias
                keyPassword = cairoKeyPassword
            }
        }
    }
    buildTypes {
        getByName("debug") {
            isDebuggable = true
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("cairo")
        }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("cairo")
        }
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.haze)
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("com.google.android.gms:play-services-wearable:18.2.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.robolectric)
    testImplementation(libs.compose.ui.test.junit4)
    // Declares the host ComponentActivity in the debug manifest, so the Compose
    // test rule can resolve the activity it launches. Without it Robolectric
    // fails with "Unable to resolve activity for Intent ... ComponentActivity".
    debugImplementation(libs.compose.ui.test.manifest)
    testImplementation(platform(libs.compose.bom))
}
