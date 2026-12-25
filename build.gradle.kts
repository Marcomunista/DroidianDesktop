plugins {
    id("com.android.application") version "8.9.2" apply false
    id("org.jetbrains.kotlin.android") version "2.1.10" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.10" apply false
}

// Pinned upstream Lorie currently requests Lifecycle 2.11.0, whose AAR
// metadata requires a newer Android toolchain. Keep the Lifecycle family
// compatible with this app's AGP 8.9.2 / compileSdk 36 toolchain.
allprojects {
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            if (requested.group == "androidx.lifecycle") {
                useVersion("2.9.4")
                because("Keep the embedded Lorie library compatible with AGP 8.9.2 and compileSdk 36")
            }
            // Lorie's Gradle file declares kotlin-stdlib-jdk8:2.5.0, but this
            // app compiles Kotlin with 2.1.10. Use the matching stdlib ABI
            // until the Kotlin Gradle plugin is upgraded as a coordinated change.
            if (requested.group == "org.jetbrains.kotlin" &&
                requested.name.startsWith("kotlin-stdlib")) {
                useVersion("2.1.10")
                because("Keep Kotlin runtime metadata compatible with the project's Kotlin 2.1.10 compiler")
            }
        }
    }
}
