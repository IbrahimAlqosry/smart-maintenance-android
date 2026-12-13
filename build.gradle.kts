plugins {
    kotlin("jvm") version "2.1.21" apply false
    kotlin("android") version "2.1.21" apply false
    id("com.android.library") version "8.7.3" apply false
    id("com.android.application") version "8.7.3" apply false
}

allprojects {
    // On JitPack the library is served as com.github.IbrahimAlqosry.smart-maintenance-android:<module>:<tag>
    group = if (System.getenv("JITPACK") != null) "com.github.IbrahimAlqosry.smart-maintenance-android" else "io.github.ibrahimalqosry"
    version = System.getenv("VERSION")?.takeIf { System.getenv("JITPACK") != null } ?: "0.2.0"
}
