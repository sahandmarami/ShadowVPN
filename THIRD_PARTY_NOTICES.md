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

## Xray-core (Serverless method)

- Android: the official release binaries `Xray-android-arm64-v8a.zip` / `Xray-linux-arm32-v7a.zip`
  (v26.12.31), the `xray` executable shipped unmodified as `lib/<abi>/libxray.so` (run as a separate
  process). Windows: `xray.exe` from `Xray-windows-64.zip`, shipped next to the app. All pinned by SHA-256.
- Source: https://github.com/XTLS/Xray-core (tag v26.12.31)
- Copyright Project X / XTLS and contributors
- License: Mozilla Public License 2.0. The Serverless configuration (fragment + DNS-over-HTTPS,
  `ServerlessConfig.kt`) is Shadow VPN's own (Apache-2.0); no third-party config files are included.

## Public DNS-tunnel config lists (DNS method)

- The DNS method fetches free public SlipNet config lists at run time from
  https://github.com/Surfboardv2ray/test-slip (MIT) and https://github.com/RaminTabriz/V2rayCollector.
  Nothing from them is copied into this repository or the app; the lists belong to their publishers.

## Country flags (Windows)

- Files: `desktop/src/main/resources/flags/*.png`, from https://flagcdn.com (flag images are in the public domain).


## Windscribe method

- Shadow VPN's own code (Apache-2.0) talks to Windscribe's account API with the person's own
  Windscribe account and connects to Windscribe's HTTPS proxy servers through the bundled
  sing-box core. No code from other Windscribe clients is included.
- Shadow VPN is not made, affiliated with or endorsed by Windscribe Limited. "Windscribe" is
  their trademark; use of their service follows Windscribe's own terms.

## dnstt (DNS method)

- Android: `dnstt-client` built by CI from the pinned commit (static linux/arm64 and linux/arm),
  shipped as `lib/<abi>/libdnstt.so` (an executable run as a separate process). Windows:
  `dnstt-client.exe` built by CI, shipped next to the app.
- Source: https://www.bamsoftware.com/git/dnstt.git (commit 0c5c52a57d899c05428c116898941761a2ed83c2, v1.20260501.0)
- Author: David Fifield
- License: public domain (CC0 1.0 Universal), see the COPYING file in the source.

## slipstream-rust (DNS method)

- Android: `slipstream-client` built by CI from tag v0.1.1 (cargo-ndk, vendored OpenSSL,
  picoquic), shipped as `lib/<abi>/libslipstream.so`. Windows: `slipstream-client.exe` from the
  official `slipstream-windows-x86_64.zip` of release v0.1.1, pinned by SHA-256, with
  Microsoft's redistributable `vcruntime140.dll` beside it.
- Source: https://github.com/Mygod/slipstream-rust (tag v0.1.1, commit c7b265c11dd13d6dfd601bc81d54d61ee9bdde23);
  based on https://github.com/EndPositive/slipstream
- Copyright the slipstream and slipstream-rust authors
- License: Apache License 2.0. It statically includes picoquic / picotls (MIT) and OpenSSL (Apache-2.0).

## Iranian public resolver list (DNS method)

- File: `engine/dnstunnel/resolvers-ir.json`, from https://github.com/dnstt-xyz/dnstt_xyz_app
  (`assets/dns/ir.json`), dedicated to the public domain under CC0 1.0 Universal.

## DNS-tunnel config formats

- `slipnet://` and `dnst://` links are read by Shadow VPN's own parser, written from the public
  format descriptions (the net2share dnst:// URL specification, MIT). No code from the SlipNet app
  is included. Configs are the user's own or from lists the user adds.

## Google method (Apps Script relay)

- Shadow VPN's own code (Apache-2.0): the local relay proxy, its per-device certificate authority
  and the Apps Script the user deploys in their own Google account. The approach (an Apps Script
  web app fetching pages with UrlFetchApp, reached through Google's front end) follows the idea of
  MasterHttpRelayVPN (github.com/masterking32/MasterHttpRelayVPN, MIT); none of its code is included.
- Shadow VPN is not affiliated with Google. Use of Apps Script follows Google's own terms and quotas.
