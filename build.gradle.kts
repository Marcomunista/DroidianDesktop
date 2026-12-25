plugins {
    id("com.android.application") version "8.9.2" apply false
    id("org.jetbrains.kotlin.android") version "2.1.10" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.10" apply false
}


// The pinned upstream Lorie module currently requests Lifecycle 2.11.0,
// whose AAR metadata requires AGP 9.1 / compileSdk 37. Keep this app on
// AGP 8.9.2 + compileSdk 36 by aligning the Lifecycle family to 2.9.4.
allprojects {
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            if (requested.group == "androidx.lifecycle") {
                useVersion("2.9.4")
                because("Keep the embedded Lorie library compatible with AGP 8.9.2 and compileSdk 36")
            }
        }
    }
}
