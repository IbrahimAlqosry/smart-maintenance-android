plugins {
    kotlin("jvm")
    `java-library`
    `maven-publish`
}

kotlin { jvmToolchain(17) }

java { withSourcesJar() }

dependencies {
    testImplementation(kotlin("test"))
    testImplementation("org.xerial:sqlite-jdbc:3.47.1.0")
}

tasks.test {
    useJUnitPlatform()
    // The end-to-end test runs only when these point at a server (see README)
    listOf("SM_SERVER", "SM_APP_KEY").forEach { k -> System.getenv(k)?.let { environment(k, it) } }
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = false
    }
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            artifactId = "smart-maintenance-core"
            pom {
                name.set("Smart Maintenance core")
                description.set("Protocol, offline queue, command verification and client for QosriStudio Care (Smart Maintenance).")
                licenses { license { name.set("MIT"); url.set("https://opensource.org/licenses/MIT") } }
            }
        }
    }
}
