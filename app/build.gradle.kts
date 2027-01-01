import java.io.FileInputStream
import java.net.URI
import java.security.MessageDigest
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Automatically wire the real Lantern native engine when app/libs/liblantern.aar is present.
val lanternAarFile = file("libs/liblantern.aar")
val hasLanternAar = lanternAarFile.exists()
// Mozilla method: the bundled Go core (gomobile bind) built by CI into libs/core.aar.
val mozillaCoreAarFile = file("libs/core.aar")
val hasMozillaCoreAar = mozillaCoreAarFile.exists()

val lanternManifestText = rootProject.file("engine/lantern-manifest.json")
    .takeIf { it.exists() }
    ?.readText(Charsets.UTF_8)
    .orEmpty()
val lanternCoreVersion = Regex("\"upstreamReleaseTag\"\\s*:\\s*\"([^\"]+)\"")
    .find(lanternManifestText)
    ?.groupValues
    ?.getOrNull(1)
    ?.trim()
    ?.removePrefix("v")
    ?.takeIf { it.isNotBlank() }
    ?: "11.0.0"

// ---------------------------------------------------------------------------------------
// V2Ray method core: the official sing-box release binary for each ABI (GPL-3.0, source at
// https://github.com/SagerNet/sing-box), pinned by version + SHA-256 and shipped as
// lib/<abi>/libsingbox.so so Android installs it executable in nativeLibraryDir.
val singBoxVersion = "1.14.11"
val singBoxAssets = mapOf(
    "arm64-v8a" to ("android-arm64" to "04aa5868820357d39117ae30ac895651338947fa8d4b1c200206ece192258406"),
    "armeabi-v7a" to ("android-arm" to "ab58bbc2946eca4568e846bb1d03d0198c3d895970c8a8f9ef33e46ccbac4720"),
)
val singBoxJniDir = layout.buildDirectory.dir("singbox/jniLibs").get().asFile

val fetchSingBox by tasks.registering {
    description = "Downloads and verifies the sing-box binaries for the V2Ray method"
    outputs.dir(singBoxJniDir)
    doLast {
        singBoxAssets.forEach { (abi, asset) ->
            val (suffix, sha) = asset
            val out = File(singBoxJniDir, "$abi/libsingbox.so")
            if (out.exists() && out.length() > 1_000_000) return@forEach
            val cache = layout.buildDirectory.dir("singbox/dl").get().asFile.apply { mkdirs() }
            val archive = File(cache, "sing-box-$singBoxVersion-$suffix.tar.gz")
            if (!archive.exists()) {
                val url = "https://github.com/SagerNet/sing-box/releases/download/v$singBoxVersion/sing-box-$singBoxVersion-$suffix.tar.gz"
                logger.lifecycle("Downloading $url")
                URI(url).toURL().openStream().use { input -> archive.outputStream().use { input.copyTo(it) } }
            }
            val digest = MessageDigest.getInstance("SHA-256")
            archive.inputStream().use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (actual != sha) {
                archive.delete()
                throw GradleException("sing-box $suffix checksum mismatch: $actual")
            }
            out.parentFile.mkdirs()
            copy {
                from(tarTree(resources.gzip(archive))) {
                    include("**/sing-box")
                    eachFile { path = "libsingbox.so" }
                    includeEmptyDirs = false
                }
                into(out.parentFile)
            }
            check(out.exists()) { "sing-box binary missing after extracting $archive" }
            out.setExecutable(true, false)
        }
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(fetchSingBox) }

// ---------------------------------------------------------------------------------------
// Serverless method core: the official Xray-core release binary (MPL-2.0, source at
// https://github.com/XTLS/Xray-core), pinned by version + SHA-256 of the release zip and
// shipped as lib/<abi>/libxray.so (an executable, like libsingbox.so).
val xrayVersion = "26.12.31"
val xrayAssets = mapOf(
    "arm64-v8a" to ("android-arm64-v8a" to "cbe31e398a48ea0640705323e47df2a13c56d39f9f1c7447730718bca3675daa"),
    "armeabi-v7a" to ("linux-arm32-v7a" to "b912e3b77a1bced1ed2f5657cd6061eb6982d92ad2ec45cb35abc05b04d42fc5"),
)
val xrayJniDir = layout.buildDirectory.dir("xray/jniLibs").get().asFile

val fetchXray by tasks.registering {
    description = "Downloads and verifies the Xray-core binaries for the Serverless method"
    outputs.dir(xrayJniDir)
    doLast {
        xrayAssets.forEach { (abi, asset) ->
            val (suffix, sha) = asset
            val out = File(xrayJniDir, "$abi/libxray.so")
            if (out.exists() && out.length() > 1_000_000) return@forEach
            val cache = layout.buildDirectory.dir("xray/dl").get().asFile.apply { mkdirs() }
            val archive = File(cache, "Xray-$xrayVersion-$suffix.zip")
            if (!archive.exists()) {
                val url = "https://github.com/XTLS/Xray-core/releases/download/v$xrayVersion/Xray-$suffix.zip"
                logger.lifecycle("Downloading $url")
                URI(url).toURL().openStream().use { input -> archive.outputStream().use { input.copyTo(it) } }
            }
            val digest = MessageDigest.getInstance("SHA-256")
            archive.inputStream().use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (actual != sha) {
                archive.delete()
                throw GradleException("Xray $suffix checksum mismatch: $actual")
            }
            out.parentFile.mkdirs()
            copy {
                from(zipTree(archive)) {
                    include("xray")
                    eachFile { path = "libxray.so" }
                    includeEmptyDirs = false
                }
                into(out.parentFile)
            }
            check(out.exists()) { "Xray binary missing after extracting $archive" }
            out.setExecutable(true, false)
        }
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(fetchXray) }

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        FileInputStream(keystorePropsFile).use(::load)
    }
}

fun signingProp(propKey: String, envKey: String): String? =
    System.getenv(envKey)?.takeIf { it.isNotBlank() }
        ?: keystoreProps.getProperty(propKey)?.takeIf { it.isNotBlank() }

val releaseStorePath = signingProp("storeFile", "AIMOBIX_KEYSTORE_PATH")
val releaseStorePassword = signingProp("storePassword", "AIMOBIX_KEYSTORE_PASSWORD")
val releaseKeyAlias = signingProp("keyAlias", "AIMOBIX_KEY_ALIAS")
val releaseKeyPassword = signingProp("keyPassword", "AIMOBIX_KEY_PASSWORD")
val hasReleaseSigning =
    releaseStorePath != null &&
        releaseStorePassword != null &&
        releaseKeyAlias != null &&
        releaseKeyPassword != null

val aimobixVersionCode = (System.getenv("AIMOBIX_VERSION_CODE")?.toIntOrNull() ?: 1).coerceAtLeast(1)
// User-facing version. versionCode is derived from it so every release is strictly higher than
// anything shipped before (1.0.1 and older used 40 + CI run number, i.e. < 100):
//   1.0.2 -> 10002000 + run (0..999). Same code for every ABI build, so the arm64, v7a and
//   universal APKs of one release can replace each other in either direction.
val shadowVersionName = "1.0.3"
val shadowVersionCode = shadowVersionName.split('.').map { it.toInt() }.let { (ma, mi, pa) ->
    (ma * 10000 + mi * 100 + pa) * 1000 + (aimobixVersionCode % 1000)
}

android {
    namespace = "io.aimobix.vpn"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.shadowvpn.app"
        minSdk = 24
        targetSdk = 36
        versionCode = shadowVersionCode
        // Keep the user-facing version clean; versionCode still increases for updates.
        versionName = shadowVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true
        // Three install targets, built as three separate APKs by CI:
        //   -PtargetAbi=arm64-v8a | -PtargetAbi=armeabi-v7a | no property = universal (both).
        // (AGP's `splits {}` path feeds CMake a legacy ABI list on this toolchain — CXX1201 —
        // so ABI selection stays on the proven abiFilters mechanism.)
        val targetAbiFilter = providers.gradleProperty("targetAbi").orNull
        ndk {
            if (targetAbiFilter != null) abiFilters += targetAbiFilter
            else abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }

        buildConfigField("boolean", "IS_DRAFT", "false")
        buildConfigField("boolean", "LANTERN_CORE_BUNDLED", hasLanternAar.toString())
        buildConfigField("boolean", "MOZILLA_CORE_BUNDLED", hasMozillaCoreAar.toString())
        buildConfigField("String", "LANTERN_CORE_VERSION", "\"$lanternCoreVersion\"")
        buildConfigField("String", "ENGINE_CHANNEL", "\"stable\"")
        buildConfigField(
            "String",
            "ENGINE_MANIFEST_URL",
            "\"https://api.github.com/repos/Aimobixnet517/Aimobix/contents/engine/lantern-manifest.json\""
        )
        buildConfigField(
            "String",
            "RELEASES_URL",
            "\"https://github.com/Aimobixnet517/Aimobix/releases\""
        )
    }

    // OpenVPN methods (Proton OpenVPN): native OpenVPN3 core (fetched by scripts/fetch-openvpn-deps.sh).
    // NDK/CMake versions match the CI toolchain (android-actions/setup-android packages).
    ndkVersion = "28.2.13676358"

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // Emit a conventional, standalone arm64 APK with no ABI split metadata.

    androidResources {
        localeFilters += listOf("en", "fa")
    }

    sourceSets {
        getByName("main") {
            // V2Ray method: sing-box release binaries, fetched by fetchSingBox (below).
            jniLibs.srcDir(singBoxJniDir)
            // DNS method: dnstt-client (libdnstt.so) and slipstream-client (libslipstream.so)
            // executables per ABI, built by CI into app/dnstunnel-bin/<abi>/ (not in git).
            jniLibs.srcDir(file("dnstunnel-bin"))
            // Serverless method: official Xray-core release binaries, fetched by fetchXray.
            jniLibs.srcDir(xrayJniDir)
            java.srcDir(if (hasLanternAar) "src/lanternFull/java" else "src/lanternPreview/java")
        java.srcDir(if (hasMozillaCoreAar) "src/mozillaCore/java" else "src/mozillaPreview/java")
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                val resolved = file(releaseStorePath!!).takeIf { it.isAbsolute }
                    ?: rootProject.file(releaseStorePath)
                storeFile = resolved
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-dev"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            // sing-box is an executable, not a JNI library: ship it byte for byte.
            keepDebugSymbols += "**/libsingbox.so"
            keepDebugSymbols += "**/libdnstt.so"
            keepDebugSymbols += "**/libslipstream.so"
            keepDebugSymbols += "**/libxray.so"
            excludes += listOf("**/x86/**", "**/x86_64/**", "**/mips/**", "**/mips64/**")
        }
        resources {
            excludes += listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/INDEX.LIST",
                "/META-INF/DEPENDENCIES",
                "DebugProbesKt.bin",
            )
        }
    }

    sourceSets.getByName("main").assets.srcDir(rootProject.file("engine"))
}

// No per-ABI versionCode offsets: the three APKs are built with abiFilters (not AGP splits),
// so they carry the same versionCode and can replace each other.

dependencies {
    if (hasLanternAar) {
        implementation(files(lanternAarFile))
    }
    if (hasMozillaCoreAar) {
        implementation(files(mozillaCoreAarFile))
    }
    implementation(project(":hev-socks5-tunnel"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.okhttp)
    // In-app browser sign-in: WebView proxy override through the core's
    // sign-in proxy (accounts.firefox.com may be blocked directly).
    implementation("androidx.webkit:webkit:1.15.0")
    implementation(libs.wireguard.tunnel)
    implementation(libs.eddsa)
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    testImplementation(libs.junit)
}
