pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "DroidianDesktop"
include(":app")
include(":shell-loader:stub")
include(":lorie")
project(":shell-loader:stub").projectDir = file("third_party/termux-x11/shell-loader/stub")
project(":lorie").projectDir = file("third_party/termux-x11/lorie")
