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
// Psiphon + MITM method cores, both pinned by SHA-256 and shipped as executables in
// lib/<abi>/ (lib*.so names so Android installs them executable):
//  - libpsiphon.so: psiphon-tunnel-core ConsoleClient (GPL-3.0), built from the pinned
//    upstream commit by .github/workflows/psiphon-core.yml (pre-release psiphon-core-515c936).
//  - libxray.so: patterniha's Xray-core build v26.12.22 (MPL-2.0, https://github.com/patterniha/Xray-core),
//    which has the "merge" / "oob" masks the MITM-DomainFronting profile needs; geoip.dat and
//    geosite.dat from the same release go to assets/mitm/.
val psiphonBase = "https://github.com/sahandmarami/ShadowVPN/releases/download/psiphon-core-515c936"
val psiphonAssets = mapOf(
    "arm64-v8a" to ("psiphon-android-arm64" to "56b4fdb8c510e52154cd1e0a88bc20d2f7b969a3ef6144d137753d4dbc1cedae"),
    "armeabi-v7a" to ("psiphon-android-arm" to "92060d3f0fd066d9392c172f3b73c99b8cc79b413febbf76c9fd578a9858eac6"),
)
val xrayBase = "https://github.com/patterniha/Xray-core/releases/download/v26.12.22"
val xrayAssets = mapOf(
    "arm64-v8a" to ("Xray-android-arm64-v8a.zip" to "95b91cc6b22114b22cf03e91856e7418d0126754d0afba656fc4cf34c4b5394a"),
    "armeabi-v7a" to ("Xray-linux-arm32-v7a.zip" to "a5938f32c3254c5b1d064f32db8e002ef8a54ce0052c2d8290d9143fb26c86bd"),
)
val extraCoresJniDir = layout.buildDirectory.dir("extracores/jniLibs").get().asFile
val extraCoresAssetsDir = layout.buildDirectory.dir("extracores/assets").get().asFile

fun sha256Of(f: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    f.inputStream().use { input ->
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun fetchPinned(url: String, out: File, sha: String) {
    if (out.exists() && sha256Of(out) == sha) return
    out.parentFile.mkdirs()
    logger.lifecycle("Downloading $url")
    URI(url).toURL().openStream().use { input -> out.outputStream().use { input.copyTo(it) } }
    val actual = sha256Of(out)
    if (actual != sha) {
        out.delete()
        throw GradleException("${out.name} checksum mismatch: $actual")
    }
}

val fetchExtraCores by tasks.registering {
    description = "Downloads and verifies the Psiphon and MITM (Xray) cores"
    outputs.dir(extraCoresJniDir)
    outputs.dir(extraCoresAssetsDir)
    doLast {
        val cache = layout.buildDirectory.dir("extracores/dl").get().asFile.apply { mkdirs() }
        psiphonAssets.forEach { (abi, asset) ->
            val (name, sha) = asset
            val dl = File(cache, name)
            fetchPinned("$psiphonBase/$name", dl, sha)
            val out = File(extraCoresJniDir, "$abi/libpsiphon.so")
            out.parentFile.mkdirs()
            dl.copyTo(out, overwrite = true)
            out.setExecutable(true, false)
        }
        xrayAssets.forEach { (abi, asset) ->
            val (name, sha) = asset
            val zip = File(cache, name)
            fetchPinned("$xrayBase/$name", zip, sha)
            val out = File(extraCoresJniDir, "$abi/libxray.so")
            out.parentFile.mkdirs()
            copy {
                from(zipTree(zip)) {
                    include("xray")
                    eachFile { path = "libxray.so" }
                    includeEmptyDirs = false
                }
                into(out.parentFile)
            }
            check(out.exists()) { "xray missing after extracting $zip" }
            out.setExecutable(true, false)
            if (abi == "arm64-v8a") {
                copy {
                    from(zipTree(zip)) {
                        include("geoip.dat", "geosite.dat")
                        includeEmptyDirs = false
                    }
                    into(File(extraCoresAssetsDir, "mitm"))
                }
            }
        }
        check(File(extraCoresAssetsDir, "mitm/geosite.dat").exists()) { "geosite.dat missing" }
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(fetchExtraCores) }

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
// Public versionCode = 40 + CI run number. The previous repo's last build (v1.3.0) shipped
// versionCode 40 and run numbering restarted at 1 in the public repo, so updates keep counting up.
val shadowVersionCodeBase = 40
val shadowVersionCode = shadowVersionCodeBase + aimobixVersionCode

android {
    namespace = "io.aimobix.vpn"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.shadowvpn.app"
        minSdk = 24
        targetSdk = 36
        versionCode = shadowVersionCode
        // Keep the user-facing version clean; versionCode still increases for updates.
        versionName = "1.0.0"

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
        // MITM geo files are read with openFd (size check), so keep them stored.
        noCompress += listOf("dat")
    }

    sourceSets {
        getByName("main") {
            // V2Ray method: sing-box release binaries, fetched by fetchSingBox (below).
            jniLibs.srcDir(singBoxJniDir)
            // Psiphon + MITM methods: fetched by fetchExtraCores.
            jniLibs.srcDir(extraCoresJniDir)
            assets.srcDir(extraCoresAssetsDir)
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
            keepDebugSymbols += "**/libpsiphon.so"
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

// Assign distinct monotonic versionCodes per ABI split so arm64-v8a & armeabi-v7a coexist cleanly.
val abiVersionOffsets = mapOf("armeabi-v7a" to 1, "arm64-v8a" to 2)
androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters
                .find { it.filterType == com.android.build.api.variant.FilterConfiguration.FilterType.ABI }
                ?.identifier
            val offset = abiVersionOffsets[abi] ?: 0
            output.versionCode.set(shadowVersionCode + offset)
        }
    }
}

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
