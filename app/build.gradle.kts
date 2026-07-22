import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// The Yarrow project key is read from local.properties (git-ignored) so it never lands in VCS:
//   yarrow.accessToken=yarrow_live_sk_...
// Imported as `Properties` above: inside a Gradle Kotlin script the bare `java.util.Properties`
// path collides with Gradle's `java {}` extension accessor and fails to resolve.
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val yarrowAccessToken: String =
    localProperties.getProperty("yarrow.accessToken") ?: "yarrow_live_sk_REPLACE_ME"

android {
    namespace = "uz.yarrow.sample"
    compileSdk = 35

    defaultConfig {
        applicationId = "uz.yarrow.sample"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        buildConfigField("String", "YARROW_ACCESS_TOKEN", "\"$yarrowAccessToken\"")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
}

dependencies {
    // The SDK under test.
    implementation(project(":YarrowMapSDK"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.material3)
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
}
