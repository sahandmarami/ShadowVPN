package io.shadowvpn.desktop.engine

import java.io.File
import java.util.Properties

/**
 * Where Shadow VPN keeps its own files: %APPDATA%\ShadowVPN (or ~/.shadowvpn elsewhere).
 * Not %LOCALAPPDATA%\ShadowVPN: that is where the per-user installer puts the program, and an
 * update or uninstall must not touch the user's accounts and settings.
 */
object AppPaths {
    val home: File by lazy {
        val roaming = System.getenv("APPDATA")
        val dir = if (!roaming.isNullOrBlank()) File(roaming, "ShadowVPN") else File(System.getProperty("user.home"), ".shadowvpn")
        dir.apply { mkdirs() }
    }
    val logs: File get() = File(home, "logs").apply { mkdirs() }

    /**
     * Folder holding the engine executables. In the packaged app Compose sets
     * compose.application.resources.dir to the app's resources folder; while developing it
     * falls back to desktop/resources/windows.
     */
    val engines: File by lazy {
        System.getProperty("compose.application.resources.dir")?.let { File(it) }
            ?: File("resources/windows").absoluteFile
    }

    val isWindows: Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)

    fun engine(name: String): File = File(engines, if (isWindows) "$name.exe" else name)
}

/** Small persistent settings (method, language, palette, Mozilla connection mode). */
object AppSettings {
    private val file = File(AppPaths.home, "settings.properties")
    private val props = Properties().apply {
        runCatching { if (file.exists()) file.inputStream().use { load(it) } }
    }

    private fun save() {
        runCatching { file.outputStream().use { props.store(it, "Shadow VPN") } }
    }

    fun get(key: String, def: String): String = props.getProperty(key, def)
    fun set(key: String, value: String) {
        props.setProperty(key, value)
        save()
    }

    var method: String
        get() = get("method", MethodId.MOZILLA)
        set(v) = set("method", v)

    var persian: Boolean
        get() = get("lang", "fa") == "fa"
        set(v) = set("lang", if (v) "fa" else "en")

    var paletteId: String
        get() = get("palette", "neon")
        set(v) = set("palette", v)

    /** Mozilla: "tun" (every app, through the TUN service) or "set" (Windows system proxy). */
    var mozillaMode: String
        get() = get("mozilla_mode", "tun")
        set(v) = set("mozilla_mode", v)
}
