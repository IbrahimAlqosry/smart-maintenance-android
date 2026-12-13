pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "smart-maintenance-android"

// The protocol, queue, verifier and client: plain Kotlin, tested on any JVM
include(":core")

// The Android layer needs the Android SDK; without one (for example a plain JDK container) only :core is built
if (System.getenv("ANDROID_HOME") != null || System.getenv("ANDROID_SDK_ROOT") != null || file("local.properties").exists()) {
    include(":smartmaintenance")
    // A native test app with every Care feature, like the Flutter demo (built from this repo's SDK, never published)
    include(":example")
}
