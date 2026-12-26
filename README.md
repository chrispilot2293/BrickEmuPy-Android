# Emugotchi (BrickEmuPy for Android & Wear OS)

**Emugotchi** is a native Android and Wear OS handheld LCD & virtual pet emulator powered by **100% pure-Kotlin (ART)** emulation cores ported from [azya52/BrickEmuPy](https://github.com/azya52/BrickEmuPy), [maragotchi/tamaemu](https://github.com/maragotchi/tamaemu) (`S1C33`), [WavieGotchi/TamaNest](https://github.com/WavieGotchi/TamaNest) (`M!x`, `4U/4U+ NFC`, `T7 6502` Tama-Go & Friends), [TryTheSauceBoss/tamagotchi-libretro](https://github.com/TryTheSauceBoss/tamagotchi-libretro) (`Smart` u'nSP 2.0, `Pix` Sonix, `ON/Meets` IR), [oreo-fox/nijiiro-egg](https://github.com/oreo-fox/nijiiro-egg) (`GPBT03` ARM926 — Tamagotchi ON / Meets), and [infinition/capybara](https://github.com/infinition/capybara) (`SONIX_CM3` Cortex-M3 — Tamagotchi Paradise). Built with a **Material 3 Expressive** interface, **88+ switchable vector device shells**, **Dual-Device Concurrent Emulation & Virtual Linking** (side-by-side on foldables/tablets in landscape), **Tamagotchi P's Virtual Deco Pierce (VDP)**, **First-Run Setup Wizard with Archive.org ROM Pack Auto-Installer**, **Portable Save Backup Export/Restore**, **real-time Home Screen Widgets** (including **Frameless SVG Controls** with live audio), an **integrated Wear OS companion app**, and a **live interactive WFF Watch Face**.

<p align="center">
  <img src="docs/screenshots/tamagotchi-umino.png" width="215" alt="Tamagotchi Umino on Emugotchi Android" />
  <img src="docs/screenshots/tamagotchi-uratama.png" width="215" alt="Tamagotchi Uratama with custom LCD ink and floating controls" />
  <img src="docs/screenshots/tamagotchi-yasashii.png" width="215" alt="Tamagotchi Yasashii on Emugotchi Android" />
  <img src="docs/screenshots/wearos-clock-sync.png" width="215" alt="Device Clock Sync and Wear OS Watch Companion settings" />
</p>

## What This Android Fork Adds (v3.5.0)

- **Every Tamagotchi Generation in 100% Pure Kotlin (ART)**:
  - **NEW Tamagotchi M!x** (`S1C33L27` — Dream V1/V2, Spacey, Melody, Sanrio, Gift Version, 20th Anniversary Ver.) with live **M!x ↔ M!x** and **ON/Meets ↔ M!x** IR linking.
  - **NEW Tamagotchi Friends & TamaTown Tama-Go** (`T7 6502` / GPLB52320A — 4-shade LCD + 10 icons + EEPROM + **Friends ↔ Friends NFC/BUMP** linking).
  - **NEW Tamagotchi Pix** (Wave 1, Wave 2, Party on Sonix Cortex-M3 + `PixBoard` 128×128 sprite engine & PCF8563 RTC).
  - **NEW Tamagotchi Smart** (Japanese, English, NiziU Ver. on `u'nSP 2.0 + GPL951` with direct **4-corner capacitive touch & swipe LCD**, single Home button, 16-channel OKI ADPCM/PCM SPU, and acoustic **Smart ↔ Smart Sound Link**).
  - **NEW 4U / 4U+ Two-Instance NFC/BUMP Linking** and **ON / Meets ↔ ON / Meets & ON / Meets ↔ M!x IR Linking**!
  - Plus **E0C6200** (all vintage Tamagotchis + Digimon V1–V4), **SPLB32** (Connection V3 & Uratama with default `#2F857C` teal pixels), **HT943/HT4BIT/HTG12N0** (Brick Games), **S1C33** (Plus Color, Hexagontchi, iD, iD Melody, iD L + Princess Spacy, P's + VDP, 4U, 4U+), **GPBT03** (ON/Meets), and **Sonix Cortex-M3** (Tamagotchi Paradise).
- **New ON/Meets & Paradise Custom SVG Shells + Swipeable Zoom Dial**: 12 brand-new shells (6 ON/Meets + 6 Paradise, bringing the total to **88 built-in custom vector shells**) replacing the old generic placeholders. On **Tamagotchi Paradise**, swipe **UP** on the SVG zoom dial to Zoom In 1 level (5 rapid dial steps), swipe **DOWN** to Zoom Out, or tap to click the dial!
- **Foldable & Tablet Landscape Side-by-Side Dual-Device Linking**: In dual-device link mode on landscape screens, unfolded foldables, and tablets, both linked handhelds render **side by side** instead of stacked vertically.
- **First-Run Setup Wizard & Archive.org ROM Pack Auto-Installer**: Launches on first run with the Emugotchi SVG icon, prompts for Unrestricted Background Running, Notifications, and Keep Awake Color Screens, and optionally downloads, unzips, and automatically attaches all Tamagotchi ROMs from Archive.org (`tamaroms.zip`) — booting straight into **Tamagotchi P1 (JP)**.
- **Portable Save States Backup (Export & Restore `.zip`)**: Back up all save states, EEPROMs, color flash saves, VRAM snapshots, and custom multi-sessions from **Controls → Save States Backup** and restore them after clearing app data or switching phones.
- **Multi-Session Support, P's VDP, Home Screen Widgets & Wear OS Companion**: Create concurrent sessions (`+ Start New Tama`), attach `.png`/`.vdp` Deco Pierces, place Frameless SVG Home Screen Widgets with live audio, and sync/mirror to Wear OS watches via Bluetooth, Wi-Fi, or Cloud + the **Emugotchi Live** WFF Watch Face.

---

## Installation (APK)

### 1. Install on Android Phone or Tablet
1. Download the latest signed APK:
   - **[Emugotchi-Android-v3.5.0-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-Android-v3.5.0-signed.apk)** *(includes the embedded Wear OS companion app & Watch Face — installs cleanly over previous releases)*
   - Verification checksums: **[SHA256SUMS.txt](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/SHA256SUMS.txt)**
2. Open the downloaded `.apk` file on your Android device.
3. If prompted, allow **Install unknown apps** for your browser or file manager, then tap **Install**.
4. Open **Emugotchi** and follow the quick **First-Run Setup Wizard** to configure background running, notifications, color screen keep-awake, and ROM setup.

### 2. Install the Wear OS Companion App & Watch Face on Your Watch
Because Emugotchi is distributed directly as an APK rather than through Google Play, the phone app includes a built-in **Direct Wireless ADB Installer**:
1. Open **Emugotchi** on your phone and go to the **Controls** tab → **Wear OS Watch Companion**.
2. Tap **Direct Install to Watch (Wireless ADB)** and follow the 3-step on-screen wizard:
   - Connect your watch and phone to the same Wi-Fi network.
   - On your watch, unlock **Developer options** (*Settings → About watch → Software info → tap Build number 7 times*), then enable **ADB debugging** and **Wireless debugging**.
   - Tap **Pair new device** on your watch, enter (or auto-scan) the IP, Pairing Port, and 6-digit Pairing Code, then enter the main Wireless debugging Connection Port to push, install, and launch both the **Emugotchi** Wear OS app and **Emugotchi Live** Watch Face directly on your watch.
3. By default, the watch launches in **Live Phone Mirror** mode, or you can switch to **Standalone Watch** mode in the watch menu to play synced Classic & Color ROMs offline from local watch storage.

*(Prefer manual sideloading? You can also download the standalone **[Emugotchi-WearOS-v3.5.0-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WearOS-v3.5.0-signed.apk)** and **[Emugotchi-WatchFace-v3.5.0-signed.apk](https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/Emugotchi-WatchFace-v3.5.0-signed.apk)** directly.)*

### 3. Add a Live Home Screen Widget
1. Long-press an empty space on your Android home screen and open **Widgets**.
2. Drag **Emugotchi Handheld** onto your home screen.
3. Pick any loaded/playable ROM from the selector, toggle **Frameless SVG Controls** (for direct SVG button taps with no frame) and **Live Widget Sound**, then tap **Place Live Device on Home Screen**.

---

## Loading External ROMs (Tamagotchi & Other Virtual Pets)

Several handhelds (such as Classic & Color Tamagotchi, Digimon, Zelda Game Watch, and Super Mario Bros. Game Watch) are distributed **without** copyrighted ROM dumps.

> **Tip:** Community-preserved ROM dumps for Tamagotchi and other classic LCD handhelds can be found on **[archive.org](https://archive.org)** — and the **First-Run Setup Wizard** (or **Controls → Download Tamagotchi ROM Pack**) can automatically download, unzip, and attach them for you.

Once you have a ROM file (`.bin` / `.srom`) or custom `.brick` package on your phone:
1. Open the **Library** tab in Emugotchi.
2. Tap any handheld marked **Needs ROM** (or tap the **Change ROM** button on any playable card) to attach or swap its `.bin` file directly via Android's system file selector, **or** tap **Link Folder** to grant access to a whole folder of ROM dumps and `.brick` configs at once.

---

## List of Emulated Handheld Games

* **Tamagotchi (Chronological Order)**
  * Tamagotchi P1 Japanese, 1996 (Kotlin E0C6200) *(default first-run device)*
  * Tamagotchi P1, 1997 (Kotlin E0C6200)
  * Tamagotchi P2, 1997 (Kotlin E0C6200)
  * Tamagotchi Mothra, 1997 (Kotlin E0C6200)
  * Tamagotchi Angel, 1997 (Kotlin E0C6200)
  * Tamagotchi Genjintch, 1997 (Kotlin E0C6200)
  * Tamagotchi Morino, 1998 (Kotlin E0C6200)
  * Tamagotchi Umino, 1998 (Kotlin E0C6200)
  * Tamagotchi Yasashii, 1998 (Kotlin E0C6200)
  * Tamagotchi Connection V3 / Connection V3 (US), 2006 (Kotlin SPLB32 + IR Link)
  * Tamagotchi Uratama, 2006 (Kotlin SPLB32 + IR Link + `#2F857C` teal pixels)
  * **Tamagotchi Plus Color / Hexagontchi**, 2008–2009 (Kotlin S1C33 Color + IR Link)
  * **Tamagotchi iD / Lovely Melody**, 2009–2010 (Kotlin S1C33 Color + IR Link)
  * **TamaTown Tama-Go**, 2010 (Kotlin T7 6502 4-Shade LCD)
  * **Tamagotchi iD L / 15th Anniversary / Princess Spacy**, 2011–2012 (Kotlin S1C33 Color + IR Link)
  * **Tamagotchi P's**, 2012 (Kotlin S1C33 Color + VDP + IR Link)
  * **Tamagotchi Friends**, 2013 (Kotlin T7 6502 4-Shade LCD + NFC/BUMP Link)
  * **Tamagotchi 4U / 4U+**, 2014–2015 (Kotlin S1C33 Color + NFC/BUMP Link)
  * **Tamagotchi M!x** (Dream V1/V2, Spacey, Melody, Sanrio, Gift, 20th Anniv.), 2016–2017 (Kotlin S1C33L27 Color + IR Link with M!x & ON/Meets)
  * Tamagotchi Mini 2017 (GPL191X)
  * **Tamagotchi ON / Meets** (Magic, Fairy, Fantasy, Pastel, Sanrio, Sweets, Wonder Garden), 2018–2020 (Kotlin GPBT03 ARM926 Color + IR Link with ON/Meets & M!x)
  * **Tamagotchi Pix** (Wave 1, Wave 2, Party), 2021–2022 (Kotlin Sonix Cortex-M3 Color)
  * **Tamagotchi Smart** (Japanese, English, NiziU Ver.), 2021 (Kotlin u'nSP 2.0 + GPL951 Touch Screen + Sound Link)
  * **Tamagotchi Paradise** (Land, Water, Sky, Jade Forest, Tropical, Glacier, Neon Planets), 2025 (Kotlin Sonix Cortex-M3 Color + Swipe Zoom Dial + UART Link)
* **Digimon & Other Virtual Pets**
  * Digimon Ver. 1JA / 1JB / 1ES / 2J / 3J / 4J (Kotlin E0C6200 + 2-Pin Link)
  * D-Power Digivice EU 1.01, 2001 (SPL61X), D-Tector Digivice US 2.00, 2002 (GPL191X)
  * Nikko virtual pet, Pocket Pikachu, Mickey Deluxe, Apollo 2-in-1 / Prince & Princess / 8-in-1, Elfin Twins, Pocket Puppy, Big Cat 9-in-1, Super Gyaoppi 9-in-1, Hitorikko Chicken & Dinosaur, Mini Pets 8-in-1
* **Brick Games & Other Classic LCD Handhelds**
  * Brick Game E-23 PLUS MARK II 96-in-1 (Kotlin HT943), E-88, E-S88, E-33, GA888, Stack Challenge, Keychain 55-in-1 (Kotlin HT943), GA-878, Micon KC-32, Apollo 126-in-1 / 18-in-1, McDonald's Chicken Nugget, Zelda Game Watch, Super Mario Bros. Game Watch, and 25+ classic 1980s–1990s LCD handhelds.

---

## Credits & Licenses

- Original classic handheld CPU cores, peripherals, and SVG assets: [azya52/BrickEmuPy](https://github.com/azya52/BrickEmuPy).
- Color Series Tamagotchi (S1C33) emulation architecture: [maragotchi/tamaemu](https://github.com/maragotchi/tamaemu) (GPL-3.0).
- Tamagotchi M!x, 4U/4U+ NFC, Tama-Go, and Tamagotchi Friends emulation architecture: [WavieGotchi/TamaNest](https://github.com/WavieGotchi/TamaNest).
- Tamagotchi Smart (u'nSP 2.0 / GPL951), Pix, and ON/Meets IR emulation architecture: [TryTheSauceBoss/tamagotchi-libretro](https://github.com/TryTheSauceBoss/tamagotchi-libretro) (GPL-3.0).
- Tamagotchi ON / Meets (GPBT03 / ARM926) emulation architecture: [oreo-fox/nijiiro-egg](https://github.com/oreo-fox/nijiiro-egg).
- Tamagotchi Paradise (Sonix SNC73410 Cortex-M3) emulation architecture: [infinition/capybara](https://github.com/infinition/capybara).
