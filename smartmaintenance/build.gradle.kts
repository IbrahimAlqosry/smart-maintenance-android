plugins {
    id("com.android.library")
    kotlin("android")
    `maven-publish`
}

android {
    namespace = "io.github.ibrahimalqosry.smartmaintenance.android"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions { unitTests.isIncludeAndroidResources = true }

    publishing { singleVariant("release") { withSourcesJar() } }
}

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":core"))
    // Only for SmSupportSqlExecutor (Room / SupportSQLiteDatabase); apps that use it already have it
    compileOnly("androidx.sqlite:sqlite:2.4.0")
    testImplementation("androidx.sqlite:sqlite:2.4.0")
    testImplementation("androidx.sqlite:sqlite-framework:2.4.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}

afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("release") {
                from(components["release"])
                artifactId = "smart-maintenance"
                pom {
                    name.set("Smart Maintenance for Android")
                    description.set("Error reporting, offline queue and consented remote help for QosriStudio Care.")
                    licenses { license { name.set("MIT"); url.set("https://opensource.org/licenses/MIT") } }
                }
            }
        }
    }
}

// Show the whole failure (message and stack) in CI logs, not just the exception's name
tasks.withType<Test>().configureEach {
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
