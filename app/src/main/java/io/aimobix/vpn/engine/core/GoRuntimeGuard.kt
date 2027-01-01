package io.aimobix.vpn.engine.core

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Process
import java.io.File

/**
 * Lantern (libgojni.so) and Mozilla (libmozgo.so) are two separate Go runtimes. Two Go runtimes
 * in one Android process fight over signal handlers and threads and the process dies — which is
 * what "the app closes when I switch method" was: switching Mozilla <-> Lantern loaded the second
 * runtime next to the first (WireGuard's Go runtime already lives in its own :proton process for
 * the same reason). The app now never loads the second one: it restarts itself instead, so the
 * new method starts in a clean process.
 */
object GoRuntimeGuard {
    private const val LANTERN_LIB = "libgojni.so"
    private const val MOZILLA_LIB = "libmozgo.so"

    private fun libFor(methodId: String): String? = when (methodId) {
        "lantern" -> LANTERN_LIB
        "mozilla" -> MOZILLA_LIB
        else -> null
    }

    /** Go libraries already mapped into this process. */
    fun loadedLibs(): Set<String> = runCatching {
        val out = HashSet<String>()
        File("/proc/self/maps").forEachLine { l ->
            if (l.endsWith("/$LANTERN_LIB")) out += LANTERN_LIB
            if (l.endsWith("/$MOZILLA_LIB")) out += MOZILLA_LIB
        }
        out
    }.getOrDefault(emptySet())

    /** True when starting [methodId] here would load a second Go runtime into this process. */
    fun conflicts(methodId: String): Boolean {
        val need = libFor(methodId) ?: return false
        val other = if (need == LANTERN_LIB) MOZILLA_LIB else LANTERN_LIB
        return other in loadedLibs()
    }

    /** Restarts the app in a fresh process (ProcessPhoenix-style, through a tiny :phoenix activity). */
    fun restartApp(context: Context) {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(context, Class.forName("io.aimobix.vpn.MainActivity"))
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val phoenix = Intent(context, PhoenixActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(PhoenixActivity.EXTRA_PID, Process.myPid())
            .putExtra(PhoenixActivity.EXTRA_INTENT, launch)
        context.startActivity(phoenix)
        (context as? Activity)?.finish()
        Runtime.getRuntime().exit(0)
    }
}

/** Runs in its own process: waits for the old app process to go, then opens the app again. */
class PhoenixActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pid = intent.getIntExtra(EXTRA_PID, -1)
        if (pid > 0) runCatching { Process.killProcess(pid) }
        @Suppress("DEPRECATION")
        val launch = intent.getParcelableExtra<Intent>(EXTRA_INTENT)
        if (launch != null) runCatching { startActivity(launch) }
        finish()
        Runtime.getRuntime().exit(0)
    }

    companion object {
        const val EXTRA_PID = "phoenix_pid"
        const val EXTRA_INTENT = "phoenix_intent"
    }
}
