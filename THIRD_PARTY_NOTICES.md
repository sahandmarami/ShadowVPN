# Third-Party Notices & Attribution

Aimobix retains its own `NOTICE` file as the original project credit. When building and distributing
Aimobix with the bundled native Lantern core (`liblantern.aar`), the following upstream projects and
licenses apply:

## 1. Lantern (`getlantern/lantern`)
- **URL:** https://github.com/getlantern/lantern
- **License:** GNU General Public License v3.0 (GPLv3)
- **Usage in Aimobix:** Aimobix's `scripts/build-lantern-aar.sh` compiles the official upstream
  `lantern-core/mobile`, `lantern-core/utils`, and `sing-box/experimental/libbox` packages via
  `gomobile` into `app/libs/liblantern.aar`. Only the connection engine APIs are used — no UI assets
  or interface designs are copied.

## 2. MLM VPN Android (`mlmvpn/mlmvpn_android`)
- **URL:** https://github.com/mlmvpn/mlmvpn_android
- **Author:** mlmvpn
- **License:** GNU General Public License v3.0 (GPLv3) with additional attribution term
- **Usage in Aimobix:** Referenced to study Lantern 10+ Android connection lifecycle patterns
  (cached config behavior, network monitoring, and smart routing concepts). The public
  `openvpn-server-ca.crt` and Germany profile at commit
  [`87961aa31fc6e34c0e7a1ab6d88d350856e9b946`](https://github.com/mlmvpn/mlmvpn_android/tree/87961aa31fc6e34c0e7a1ab6d88d350856e9b946/app/src/main/assets/openvpn)
  corroborate the same McAfee CA those profiles rely on; TLS peer/hostname checks remain
  enabled. This is a third-party profile mirror, not an official CA publication. Aimobix
  implements its own
  original Kotlin/Compose UI and engine adapter layer without copying MLM VPN's interface.

## 3. arman-vpn client (`armanlife/arman-vpn-client`)
- **URL:** https://github.com/armanlife/arman-vpn-client
- **License:** GNU General Public License v3.0 (GPLv3)
- **Usage in Aimobix:** The Mozilla VPN method binds the upstream Go core
  (`core/mobile`, pinned at `d42be7573ae36d512dd178b54b61304174a53c3e`) with `gomobile` into
  `app/libs/core.aar` during CI, exactly as the upstream's own build does. Only the connection
  engine APIs are consumed — the Aimobix UI (Kotlin/Compose), service wiring, method settings,
  and server-list presentation are original and copy no upstream interface designs. Combined
  distribution remains GPLv3-compatible (see licensing note below).

## 4. hev-socks5-tunnel
- **URL:** https://github.com/heiher/hev-socks5-tunnel (vendored via arman-vpn-client at the pinned commit)
- **License:** MIT (Copyright (c) 2022 hev)
- **Usage in Aimobix:** Built as the `:hev-socks5-tunnel` ndk-build module; the library reads the
  VPN's TUN file descriptor and carries TCP/UDP flows to the Mozilla core's SOCKS5 endpoint.
  The Kotlin JNI bridge (`Tun2Socks.kt`) is a thin binding to the upstream native API.

## 5. Licensing Note for Releases
Because `liblantern.aar` (built from `getlantern/lantern`) is licensed under GPLv3, any combined APK
distributed with `liblantern.aar` bundled must comply with GPLv3 source-availability obligations and
retain attribution notices for both **Aimobix** (`NOTICE`) and upstream components listed above.

## Vazirmatn font

- Files: `app/src/main/res/font/vazirmatn_*.ttf` (v33.003)
- Source: https://github.com/rastikerdar/vazirmatn
- Copyright 2015 The Vazirmatn Project Authors
- License: SIL Open Font License 1.1 — full text in `docs/licenses/Vazirmatn-OFL.txt`

## sing-box (V2Ray method)

- Android: the official release binaries `sing-box-1.14.11-android-arm64` / `-android-arm`, shipped
  unmodified as `lib/<abi>/libsingbox.so` (an executable run as a separate process). Windows:
  `sing-box.exe` from `sing-box-1.14.11-windows-amd64.zip`, shipped next to the app. Both pinned by SHA-256.
- Source: https://github.com/SagerNet/sing-box (tag v1.14.11)
- Copyright SagerNet / nekohasekai and contributors
- License: GNU General Public License v3.0 or later. The complete corresponding source is the
  upstream tag above; Shadow VPN's own source is public in this repository.

## Country flags (Windows)

- Files: `desktop/src/main/resources/flags/*.png`, from https://flagcdn.com (flag images are in the public domain).

## psiphon-tunnel-core (Psiphon method)

- Psiphon's own open-source client, the `ConsoleClient` program, built unmodified from commit
  `515c9365b86dda204e0759e870f2ba6690e043f4` by `.github/workflows/psiphon-core.yml`
  (pre-release `psiphon-core-515c936`). Android: `lib/<abi>/libpsiphon.so`; Windows: `psiphon.exe`.
  Pinned by SHA-256. Uses Psiphon's public network settings for open-source builds.
- Source: https://github.com/Psiphon-Labs/psiphon-tunnel-core
- Copyright Psiphon Inc.
- License: GNU General Public License v3.0. Psiphon is a trademark of Psiphon Inc.; Shadow VPN is
  not made or endorsed by Psiphon Inc.

## Xray-core, patterniha build (MITM method)

- Release v26.12.22 of https://github.com/patterniha/Xray-core (a fork of XTLS/Xray-core with the
  "merge" / "oob" finalmask options), shipped unmodified. Android: `xray` from
  `Xray-android-arm64-v8a.zip` / `Xray-linux-arm32-v7a.zip` as `lib/<abi>/libxray.so`; Windows:
  `xray.exe` from `Xray-windows-64.zip`. `geoip.dat` / `geosite.dat` from the same archives. Pinned by SHA-256.
- Copyright Project X / XTLS and contributors, patterniha
- License: Mozilla Public License 2.0

## MITM-DomainFronting profile (MITM method)

- `app/src/main/assets/mitm/mitm-template.json` and `desktop/resources/windows/mitm-template.json`
  are the merged oob + fragA + fragB profile from https://github.com/patterniha/MITM-DomainFronting,
  with only the certificate paths and local ports replaced by placeholders.
- Copyright patterniha
- License: GNU General Public License v3.0
