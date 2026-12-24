# Shadow VPN for Windows

Compose Multiplatform Desktop (Kotlin/JVM) version of the Shadow VPN Android app: same
navy / neon look, dragon power button, location / speed / stat cards and method sheet.
This folder is a standalone Gradle build; the Android build in the repository root does
not include it, and its CI is `.github/workflows/windows-build.yml` (Windows runner).

## Engines

| Method | Windows engine | Status |
| --- | --- | --- |
| Mozilla | `arman-vpn-core.exe -app` (armanlife/arman-vpn-client core at the same pinned commit as Android), driven through its local dashboard API (`X-Local-Token`). Whole-system mode uses `arman-vpn-tun.exe` (Windows service, Wintun embedded via sing-tun); system-proxy mode needs no admin. | enabled |
| Lantern | `lanternd.exe` (getlantern/radiance at the version pinned by `engine/lantern-manifest.json`) installed as the `LanternSvc` service, driven by `lantern.exe` (radiance's CLI plus an `identity` subcommand from `tools/lantern-cli/`, which hands the daemon the PC's time zone and locale like Lantern's own Windows app does) over its named pipe. After each connect the app checks that traffic really passes. | enabled |
| Proton | — | shown as "coming soon" |

The engine executables are built by CI and copied to `resources/windows/` before
packaging; they end up next to `ShadowVPN.exe` (Compose `appResourcesRootDir`).

## Build locally (Windows)

```
gradle packageExe packageMsi createDistributable   # Gradle 8.11.1, JDK 21
```

App data: `%APPDATA%\ShadowVPN` (settings, Mozilla core data/accounts, logs).
