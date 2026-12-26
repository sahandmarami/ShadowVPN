import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.1.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.21"
    id("org.jetbrains.compose") version "1.8.2"
}

group = "io.shadowvpn.desktop"
version = "1.0.0"

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.json:json:20240303")
}

compose.desktop {
    application {
        mainClass = "io.shadowvpn.desktop.MainKt"
        jvmArgs += listOf("-Dfile.encoding=UTF-8", "-Dsun.java2d.d3d=false")

        nativeDistributions {
            targetFormats(TargetFormat.Exe, TargetFormat.Msi)
            packageName = "ShadowVPN"
            // The app calls itself 1.0.0 (first public version); the installer's own number keeps
            // counting up (1.0.3 test builds, 1.0.4 first 1.0.0) so Windows upgrades in place.
            // Raise it on every release.
            packageVersion = "1.0.5"
            description = "Shadow VPN"
            vendor = "Shadow VPN"
            copyright = "Shadow VPN"
            // Engine executables (Mozilla core + TUN service, Lantern daemon + CLI) are
            // dropped into resources/windows by the CI workflow and land next to the app.
            appResourcesRootDir.set(project.layout.projectDirectory.dir("resources"))
            modules("java.net.http", "java.naming", "jdk.crypto.ec", "java.prefs")

            windows {
                iconFile.set(project.file("icons/ShadowVPN.ico"))
                menuGroup = "Shadow VPN"
                perUserInstall = true
                dirChooser = true
                shortcut = true
                menu = true
                upgradeUuid = "6c0b6d7e-6a3e-4b5f-9d39-5b6f2a1e8c41"
            }
        }

        buildTypes.release.proguard {
            isEnabled.set(false)
        }
    }
}
