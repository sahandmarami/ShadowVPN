# Shadow VPN

<p align="center">
  <strong>وی‌پی‌ان اندروید ساده و سریع با سه روش اتصال: Mozilla، Lantern و Proton</strong><br/>
  <em>A simple, fast Android VPN with three connection methods: Mozilla, Lantern and Proton.</em>
</p>

## فارسی

**Shadow VPN** یک اپ VPN متن‌باز برای اندروید است با رابط کاربری تیره و نئونی، دکمهٔ اتصال یک‌لمسی و پشتیبانی کامل از فارسی و انگلیسی.

**روش‌های اتصال**
- **Mozilla** — اتصال با حساب Mozilla (ورود داخل خود برنامه).
- **Lantern** — بر پایهٔ هستهٔ رسمی Lantern.
- **Proton** — اتصال از طریق سرورهای Proton.

**ویژگی‌ها:** نمایش سرعت لحظه‌ای و زمان اتصال در اعلان، تونل‌سازی تفکیکی (Split tunnel)، تنظیم DNS و MTU، چهار تم رنگی.

**دانلود:** آخرین نسخهٔ APK را از بخش [Releases](https://github.com/sahandmarami/ShadowVPN/releases/latest) دریافت کنید.
- `ShadowVPN-v1.0-arm64-v8a.apk` — برای بیشتر گوشی‌های جدید
- `ShadowVPN-v1.0-armeabi-v7a.apk` — برای گوشی‌های قدیمی‌تر (۳۲ بیتی)
- `ShadowVPN-v1.0.apk` — نسخهٔ جامع (برای همهٔ گوشی‌ها)

حداقل اندروید ۷.۰ (API 24).

## English

**Shadow VPN** is an open-source Android VPN with a dark neon UI, one-tap connect and full Persian/English support.

**Connection methods**
- **Mozilla** — sign in with a Mozilla account inside the app.
- **Lantern** — powered by the official Lantern core.
- **Proton** — connects through Proton servers.

**Features:** live speed and connection time in the notification, split tunnelling, custom DNS & MTU, four colour themes.

**Download:** get the latest APK from [Releases](https://github.com/sahandmarami/ShadowVPN/releases/latest) (`arm64-v8a` for most modern phones, `armeabi-v7a` for older 32-bit phones, or the universal APK). Requires Android 7.0+ (API 24).

### Build

The release APKs are built by GitHub Actions (`.github/workflows/ci-build.yml`), which also compiles the native engines. Local debug build: `gradle assembleDebug`. Release signing is read from environment variables / an ignored `keystore.properties` (see `keystore.properties.example`); no keys are stored in this repository.

## License / مجوز

Licensed under the **Apache License 2.0** — see [`LICENSE`](LICENSE).

Shadow VPN is based on an open-source project released under Apache-2.0; the original project credit (Aimobix) is kept in the [`NOTICE`](NOTICE) file as that license and notice require. Bundled third-party engines keep their own licenses (several are GPLv3) — see [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

این برنامه تحت مجوز Apache-2.0 منتشر شده و بر پایهٔ یک پروژهٔ متن‌باز با همین مجوز ساخته شده است؛ اعتبار پروژهٔ اصلی طبق فایل `NOTICE` حفظ شده است.
