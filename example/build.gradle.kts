// The native Android test app: every Care feature, like the Flutter demo. Uses this repo's SDK source, so CI builds it
// with each SDK change. In your own app, use the JitPack dependency instead (see EXAMPLE.md).
plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "com.example.smdemo"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.smdemo"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "1.2.0"
    }

    buildTypes {
        // A test app: the release build is signed with the debug key so it installs straight away
        release { signingConfig = signingConfigs.getByName("debug") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions { unitTests.isIncludeAndroidResources = true }

    // A demo, not a product: lint findings (no launcher icon set, hard-coded strings) don't fail the build
    lint { abortOnError = false; checkReleaseBuilds = false }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":smartmaintenance"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}

tasks.withType<Test>().configureEach {
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
