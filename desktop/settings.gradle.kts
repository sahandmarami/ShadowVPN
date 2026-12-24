// Shadow VPN for Windows — a standalone Gradle build, separate from the Android app
// in the repository root (the root build does not include this folder).
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
    }
}

rootProject.name = "shadowvpn-desktop"
