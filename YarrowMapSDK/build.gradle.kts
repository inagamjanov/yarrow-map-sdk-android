plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    id("com.vanniktech.maven.publish") version "0.34.0"
}

version = "2.0.0"

android {
    namespace = "uz.yarrow.map_sdk"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }

    testOptions {
        // JVM unit tests run against the android.jar stubs: let android.util.Log & co. return
        // defaults instead of throwing, so pure-Kotlin logic that logs stays testable.
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)

    implementation(libs.maplibre)
    implementation(libs.okhttp)

    // Networking & serialization
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // Lifecycle (LocalLifecycleOwner for the Compose map view) & location puck
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("com.google.android.gms:play-services-location:21.3.0")

    // JVM unit tests (src/test): fixtures are real API responses shared with the iOS SDK's tests.
    testImplementation(libs.junit)
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
}

// The vanniktech plugin builds the release AAR + sources jar + javadoc jar publication
// ("maven") and wires the Central Portal upload tasks. See PUBLISHING.md for the
// credentials each destination needs.
mavenPublishing {
    coordinates("io.github.inagamjanov", "yarrow-map-sdk", version.toString())

    publishToMavenCentral()

    // Sign only when a key is configured (~/.gradle/gradle.properties), so the
    // GitHub Packages publish on CI keeps working without one.
    if (providers.gradleProperty("signing.keyId").isPresent ||
        providers.gradleProperty("signingInMemoryKey").isPresent
    ) {
        signAllPublications()
    }

    pom {
        name.set("YarrowMapSDK")
        description.set(
            "Android SDK for the Yarrow map platform: map rendering, annotations, search, " +
                "geocoding, routing, navigation, and offline maps for Uzbekistan."
        )
        url.set("https://github.com/inagamjanov/yarrow-map-sdk-android")
        licenses {
            license {
                name.set("The Apache License, Version 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
            }
        }
        developers {
            developer {
                id.set("inagamjanov")
                name.set("Umar Inagamjanov")
            }
        }
        scm {
            url.set("https://github.com/inagamjanov/yarrow-map-sdk-android")
            connection.set("scm:git:git://github.com/inagamjanov/yarrow-map-sdk-android.git")
            developerConnection.set("scm:git:ssh://git@github.com/inagamjanov/yarrow-map-sdk-android.git")
        }
    }
}

publishing {
    repositories {
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/inagamjanov/yarrow-map-sdk-android")
            credentials {
                username = System.getenv("GITHUB_USERNAME")
                password = System.getenv("GITHUB_TOKEN")
            }
        }
    }
}
