# Emugotchi (BrickEmuPy) Android & Wear OS Signed APKs (v3.5.0)

Signed with the same `brickemupy` release key (`com.brickemupy.android` / `com.brickemupy.watchface`) as all previous BrickEmuPy & Emugotchi releases so **Emugotchi v3.5.0** upgrades cleanly in-place without losing ROMs, saves, or settings.

## Latest Release — v3.5.0 (`versionCode = 20`)

- **[Emugotchi-Android-v3.5.0-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.5.0-signed.apk)** — Main Android Phone/Tablet APK (includes embedded Wear OS Companion & Watch Face APKs for 1-click Wireless ADB Direct Install).
- **[Emugotchi-WearOS-v3.5.0-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.5.0-signed.apk)** — Standalone Wear OS Companion APK (`armeabi-v7a` + `arm64-v8a`).
- **[Emugotchi-WatchFace-v3.5.0-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.5.0-signed.apk)** — Pure Watch Face Format (WFF v2, `hasCode="false"`) Watch Face APK (`Emugotchi Live`, for Google Pixel Watch & Wear OS 4–6).
- **[SHA256SUMS.txt](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/SHA256SUMS.txt)** — SHA-256 verification checksums.

### Highlights in v3.5.0

- **New Pure-Kotlin (ART) Emulators**:
  - **Tamagotchi M!x** (`S1C33L27` — Dream V1/V2, Spacey, Melody, Sanrio, Gift Version, 20th Anniversary Ver.)
  - **TamaTown Tama-Go & Tamagotchi Friends** (`T7 6502` / GPLB52320A — 4-shade LCD + 10 icons + EEPROM + live **Friends ↔ Friends NFC/BUMP** linking)
  - **Tamagotchi Pix** (Wave 1, Wave 2, Party — Sonix Cortex-M3 + 128×128 sprite engine & PCF8563 RTC)
  - **Tamagotchi Smart** (Japanese, English, NiziU Ver. — `u'nSP 2.0 + GPL951` with direct **4-corner capacitive touch & swipe LCD**, single Home button, 16-channel SPU, and acoustic **Smart ↔ Smart Sound Link**)
- **Expanded Virtual Linking**: Added **ON/Meets ↔ ON/Meets** & **ON/Meets ↔ M!x** IR linking, **4U / 4U+ NFC/BUMP** linking, **Friends NFC/BUMP** linking, and **Smart Sound** linking!
- **12 New ON/Meets & Paradise Vector Shells + Swipeable Zoom Dial**: Replaced the old generic shells with 6 new ON/Meets shells and 6 new Paradise shells (88 total built-in shells). Swipe **UP** on the Paradise SVG zoom dial to Zoom In 1 level (5 rapid ticks), swipe **DOWN** to Zoom Out, or tap to click.
- **Foldable & Tablet Landscape Side-by-Side Dual-Device Linking**: Displays linked handhelds side by side in landscape/unfolded layouts.
- **First-Run Setup Wizard & Archive.org ROM Auto-Installer**: Welcome screen with Emugotchi SVG icon, guided prompts for Unrestricted Background Running, Notifications, and Keep Awake Color Screens, plus 1-tap download/unzip/auto-attach of `tamaroms.zip` from Archive.org (defaulting first launch to **Tamagotchi P1 JP** and Uratama pixels to `#2F857C`).
- **Portable Save States Backup (Export & Restore `.zip`)**: Export and restore all save states, EEPROMs, color flash saves, VRAM snapshots, and custom sessions from **Controls → Save States Backup**.

---

## Previous Releases

- **v3.1.0**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.1.0-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.1.0-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.1.0-signed.apk)

- **v3.0.0**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.0.0-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.0.0-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.0.0-signed.apk)
- **v2.1.1**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v2.1.1-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v2.1.1-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v2.1.1-signed.apk)
- **v2.1.0**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v2.1.0-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v2.1.0-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v2.1.0-signed.apk)
- **v2.0.1**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v2.0.1-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v2.0.1-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v2.0.1-signed.apk)
- **v1.8.0**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-Android-v1.8.0-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WearOS-v1.8.0-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WatchFace-v1.8.0-signed.apk)
- **v1.7.2**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-Android-v1.7.2-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WearOS-v1.7.2-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WatchFace-v1.7.2-signed.apk)
- **v1.7.1**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-Android-v1.7.1-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WearOS-v1.7.1-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WatchFace-v1.7.1-signed.apk)
- **v1.7.0**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-Android-v1.7.0-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WearOS-v1.7.0-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WatchFace-v1.7.0-signed.apk)
- **v1.6.0**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-Android-v1.6.0-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WearOS-v1.6.0-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WatchFace-v1.6.0-signed.apk)
- **v1.5.1**: [Android](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-Android-v1.5.1-signed.apk) · [Wear OS](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WearOS-v1.5.1-signed.apk) · [Watch Face](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/BrickEmuPy-WatchFace-v1.5.1-signed.apk)
