plugins {
    id("com.android.application") version "8.5.2" apply false
    id("com.android.library") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.20" apply false
}

// Optional: keep build outputs outside the source tree (set SNOOPLOG_BUILD_ROOT).
allprojects {
    System.getenv("SNOOPLOG_BUILD_ROOT")?.let { root -> layout.buildDirectory.set(file("$root/${project.name}")) }
}
