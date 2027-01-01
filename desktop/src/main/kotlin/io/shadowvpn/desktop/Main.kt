package io.shadowvpn.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowScope
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.shadowvpn.desktop.engine.AppSettings
import io.shadowvpn.desktop.engine.MethodId
import io.shadowvpn.desktop.engine.VpnController
import io.shadowvpn.desktop.theme.ShadowStyle
import io.shadowvpn.desktop.ui.HomeScreen
import io.shadowvpn.desktop.ui.MethodSheet
import io.shadowvpn.desktop.ui.MozillaAccountsSheet
import io.shadowvpn.desktop.ui.MozillaServersSheet
import io.shadowvpn.desktop.ui.MozillaSignInDialog
import io.shadowvpn.desktop.ui.Res
import io.shadowvpn.desktop.ui.SHADOW_VPN_GITHUB_URL
import io.shadowvpn.desktop.ui.SettingsSheet
import io.shadowvpn.desktop.ui.V2RaySheet
import io.shadowvpn.desktop.ui.LanternServersSheet
import io.shadowvpn.desktop.ui.ShadowBackdrop
import kotlinx.coroutines.launch
import java.awt.Desktop
import java.awt.GraphicsEnvironment
import java.net.URI

fun openUrl(url: String) {
    runCatching {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            Desktop.getDesktop().browse(URI(url))
        } else {
            Runtime.getRuntime().exec(arrayOf("rundll32", "url.dll,FileProtocolHandler", url))
        }
    }
}

private fun logCrash(where: String, t: Throwable) {
    runCatching {
        val f = java.io.File(io.shadowvpn.desktop.engine.AppPaths.logs, "crash.log")
        f.appendText("---- ${java.time.LocalDateTime.now()} [$where]\n${t.stackTraceToString()}\n")
    }
}

fun main() {
    // Render with OpenGL/software instead of a transparent DirectX surface: on some Windows
    // GPUs a transparent undecorated window was created (taskbar icon) but never drawn.
    if (System.getProperty("skiko.renderApi") == null) {
        val api = runCatching { java.io.File(io.shadowvpn.desktop.engine.AppPaths.home, "render-api.txt").readText().trim() }
            .getOrNull()?.takeIf { it.isNotEmpty() } ?: "SOFTWARE_FAST"
        System.setProperty("skiko.renderApi", api)
    }
    Thread.setDefaultUncaughtExceptionHandler { th, e -> logCrash(th.name, e) }
    try {
        runApp()
    } catch (t: Throwable) {
        logCrash("main", t)
        runCatching {
            javax.swing.JOptionPane.showMessageDialog(null, "Shadow VPN could not start:\n${t}\n\nLog: %APPDATA%\\ShadowVPN\\logs\\crash.log", "Shadow VPN", javax.swing.JOptionPane.ERROR_MESSAGE)
        }
        kotlin.system.exitProcess(1)
    }
}

private fun runApp() {
    ShadowStyle.palette = ShadowStyle.Palettes.firstOrNull { it.id == AppSettings.paletteId } ?: ShadowStyle.Palettes[0]
    val controller = VpnController()
    Runtime.getRuntime().addShutdownHook(Thread { runCatching { controller.shutdown() } })

    // A phone-shaped window like the Android app; shorter on small screens.
    val screenH = runCatching {
        val b = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
        b.height
    }.getOrDefault(900)
    val h = minOf(800, screenH - 40).coerceAtLeast(560)

    application {
        val state = rememberWindowState(
            size = DpSize(410.dp, h.dp),
            position = WindowPosition(Alignment.Center),
            placement = WindowPlacement.Floating,
        )
        var shuttingDown by remember { mutableStateOf(false) }
        Window(
            visible = true,
            alwaysOnTop = false,
            onCloseRequest = {
                if (!shuttingDown) {
                    shuttingDown = true
                    controller.shutdown()
                    exitApplication()
                }
            },
            state = state,
            title = "Shadow VPN",
            icon = BitmapPainter(Res.bitmap("drawable/app_icon.png")),
            undecorated = true,
            transparent = false,
            resizable = false,
        ) {
            App(
                controller = controller,
                onMinimize = { state.isMinimized = true },
                onClose = {
                    if (!shuttingDown) {
                        shuttingDown = true
                        controller.shutdown()
                        exitApplication()
                    }
                },
            )
        }
    }
}

@Composable
private fun WindowScope.App(controller: VpnController, onMinimize: () -> Unit, onClose: () -> Unit) {
    var fa by remember { mutableStateOf(AppSettings.persian) }
    var showMethods by remember { mutableStateOf(false) }
    var showServers by remember { mutableStateOf(false) }
    var showAccounts by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showSignIn by remember { mutableStateOf(false) }
    var showV2Ray by remember { mutableStateOf(false) }
    var showWindscribe by remember { mutableStateOf(false) }
    var showDns by remember { mutableStateOf(false) }
    var showGoogle by remember { mutableStateOf(false) }
    var showLanternServers by remember { mutableStateOf(false) }
    var showUpdate by remember { mutableStateOf(false) }
    val ui = controller.ui
    // In-app update: check GitHub once at launch and offer a newer version once per run.
    LaunchedEffect(Unit) {
        val r = io.shadowvpn.desktop.engine.AppUpdater.check()
        if (r is io.shadowvpn.desktop.engine.AppUpdater.State.Available && !io.shadowvpn.desktop.engine.AppUpdater.prompted) {
            io.shadowvpn.desktop.engine.AppUpdater.prompted = true
            showUpdate = true
        }
    }

    LaunchedEffect(Unit) {
        controller.start()
        controller.refreshIp()
    }
    LaunchedEffect(controller.wantsV2RayConfigs) {
        if (controller.wantsV2RayConfigs) {
            showV2Ray = true
            controller.wantsV2RayConfigs = false
        }
    }
    LaunchedEffect(controller.wantsWindscribe) {
        if (controller.wantsWindscribe) {
            showWindscribe = true
            controller.wantsWindscribe = false
        }
    }
    LaunchedEffect(controller.wantsDnsConfigs) {
        if (controller.wantsDnsConfigs) {
            showDns = true
            controller.wantsDnsConfigs = false
        }
    }
    LaunchedEffect(controller.wantsGoogleSetup) {
        if (controller.wantsGoogleSetup) {
            showGoogle = true
            controller.wantsGoogleSetup = false
        }
    }
    LaunchedEffect(controller.wantsMozillaSignIn) {
        if (controller.wantsMozillaSignIn) {
            showSignIn = true
            controller.wantsMozillaSignIn = false
        }
    }

    val font = Res.Vazirmatn
    val base = TextStyle(fontFamily = font)
    val typography = Typography(
        bodyLarge = base, bodyMedium = base, bodySmall = base,
        titleLarge = base, titleMedium = base, titleSmall = base,
        labelLarge = base, labelMedium = base, labelSmall = base,
        headlineLarge = base, headlineMedium = base, headlineSmall = base,
        displayLarge = base, displayMedium = base, displaySmall = base,
    )
    MaterialTheme(
        colorScheme = darkColorScheme(primary = ShadowStyle.accent1, secondary = ShadowStyle.accent2, background = ShadowStyle.BgTop),
        typography = typography,
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides if (fa) LayoutDirection.Rtl else LayoutDirection.Ltr) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ShadowStyle.BgTop)
                    .border(1.dp, ShadowStyle.CardBorder),
            ) {
                ShadowBackdrop()
                Box(Modifier.fillMaxSize().padding(top = 30.dp)) {
                    HomeScreen(
                        ui = ui,
                        fa = fa,
                        onToggle = { controller.toggle() },
                        onRefreshIp = { controller.refreshIp() },
                        onOpenServers = {
                            when {
                                ui.method == MethodId.MOZILLA && (ui.mozillaAccounts ?: 0) > 0 -> showServers = true
                                ui.method == MethodId.V2RAY -> showV2Ray = true
                                ui.method == MethodId.WINDSCRIBE -> showWindscribe = true
                                ui.method == MethodId.DNS -> showDns = true
                                ui.method == MethodId.GOOGLE -> showGoogle = true
                                ui.method == MethodId.LANTERN -> showLanternServers = true
                                else -> showMethods = true
                            }
                        },
                        onOpenMethods = { showMethods = true },
                        onOpenSettings = { showSettings = true },
                        onCyclePalette = {
                            val list = ShadowStyle.Palettes
                            val next = list[(list.indexOfFirst { it.id == ShadowStyle.palette.id } + 1) % list.size]
                            ShadowStyle.palette = next
                            AppSettings.paletteId = next.id
                        },
                        onOpenSignIn = {
                            if ((ui.mozillaAccounts ?: 0) > 0) showAccounts = true else showSignIn = true
                        },
                        onDismissError = { controller.dismissError() },
                        onGitHub = { openUrl(SHADOW_VPN_GITHUB_URL) },
                        header = { content -> WindowDraggableArea { content() } },
                    )
                }
                // Title bar: drag area + minimize / close (always LTR, like Windows).
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    WindowDraggableArea(Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Shadow VPN", color = ShadowStyle.TextMuted, fontSize = 11.sp)
                            Spacer(Modifier.weight(1f))
                            TitleButton("–", ShadowStyle.TextSecondary, onMinimize)
                            Spacer(Modifier.width(8.dp))
                            TitleButton("×", ShadowStyle.Error, onClose)
                        }
                    }
                }

                MethodSheet(
                    visible = showMethods,
                    fa = fa,
                    selected = ui.method,
                    mozillaAccounts = ui.mozillaAccounts,
                    onSelect = { controller.selectMethod(it) },
                    onOpenAccounts = { showMethods = false; if ((ui.mozillaAccounts ?: 0) > 0) showAccounts = true else showSignIn = true },
                    onOpenServers = { showMethods = false; showServers = true },
                    onDismiss = { showMethods = false },
                    onOpenLanternServers = { showMethods = false; showLanternServers = true },
                    onOpenV2Ray = { showMethods = false; showV2Ray = true },
                    v2rayCount = remember(showMethods) { io.shadowvpn.desktop.engine.V2RayCore.profiles().size },
                    onOpenWindscribe = { showMethods = false; showWindscribe = true },
                    windscribeUser = remember(showMethods, showWindscribe) { io.shadowvpn.desktop.engine.WindscribeCore.info()?.username.orEmpty() },
                    onOpenDns = { showMethods = false; showDns = true },
                    onOpenGoogle = { showMethods = false; showGoogle = true },
                )
                io.shadowvpn.desktop.ui.DnsSheet(
                    visible = showDns,
                    fa = fa,
                    onPick = { controller.setDnsProfile(it) },
                    onDismiss = { showDns = false },
                )
                io.shadowvpn.desktop.ui.GoogleSheet(
                    visible = showGoogle,
                    fa = fa,
                    onDismiss = { showGoogle = false },
                )
                V2RaySheet(
                    visible = showV2Ray,
                    fa = fa,
                    onPick = { controller.setV2RayProfile(it) },
                    onDismiss = { showV2Ray = false },
                )
                io.shadowvpn.desktop.ui.WindscribeSheet(
                    visible = showWindscribe,
                    fa = fa,
                    onPick = { controller.setWindscribeCity(it) },
                    onDismiss = { showWindscribe = false },
                )
                LanternServersSheet(
                    visible = showLanternServers,
                    fa = fa,
                    onPick = { controller.setLanternServer(it) },
                    onDismiss = { showLanternServers = false },
                )
                MozillaServersSheet(
                    visible = showServers,
                    fa = fa,
                    selection = ui.selection,
                    onPick = { controller.setMozillaLocation(it) },
                    onDismiss = { showServers = false },
                )
                MozillaAccountsSheet(
                    visible = showAccounts,
                    fa = fa,
                    onAdd = { showAccounts = false; showSignIn = true },
                    onChanged = { kotlinx.coroutines.MainScope().launch { controller.refreshMozillaAccounts() } },
                    onDismiss = { showAccounts = false },
                )
                SettingsSheet(
                    visible = showSettings,
                    fa = fa,
                    onLanguage = { fa = it; AppSettings.persian = it },
                    onPalette = { id ->
                        ShadowStyle.palette = ShadowStyle.Palettes.first { it.id == id }
                        AppSettings.paletteId = id
                    },
                    onDismiss = { showSettings = false },
                    onQuitForUpdate = onClose,
                )
                io.shadowvpn.desktop.ui.UpdateSheet(
                    visible = showUpdate,
                    fa = fa,
                    onDismiss = { if (io.shadowvpn.desktop.engine.AppUpdater.state !is io.shadowvpn.desktop.engine.AppUpdater.State.Downloading) showUpdate = false },
                    onQuitForUpdate = onClose,
                )
                MozillaSignInDialog(
                    visible = showSignIn,
                    fa = fa,
                    onSignedIn = {
                        showSignIn = false
                        kotlinx.coroutines.MainScope().launch { controller.refreshMozillaAccounts() }
                    },
                    onDismiss = { showSignIn = false },
                    openUrl = ::openUrl,
                )
            }
        }
    }
}

@Composable
private fun TitleButton(label: String, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(color.copy(alpha = 0.16f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = color, fontSize = 13.sp)
    }
}
