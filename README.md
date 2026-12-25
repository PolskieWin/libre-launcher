# Libre Launcher (Android)

<p align="center">
  <img src="./app_libre/src/main/ic_launcher-playstore.png" width="128" height="128" alt="Libre Launcher (Android) logo"><br>
  <b>33.9 MB Open-Source Minecraft: Java Edition Launcher for Android</b><br>
  <i>Pure Rust native controls &bull; Official Microsoft OAuth &bull; Zero telemetry &bull; 100% built from source</i>
</p>

<p align="center">
  <a href="https://github.com/PolskieWin/libre-launcher/releases/latest"><img src="https://img.shields.io/github/v/release/PolskieWin/libre-launcher?label=Release&color=blue" alt="GitHub Release"></a>
  <a href="https://github.com/PolskieWin/libre-launcher/releases/latest"><img src="https://img.shields.io/badge/Lite%20APK-33.9%20MB-brightgreen?logo=android" alt="Lite APK 33.9 MB"></a>
  <a href="https://gitlab.com/fdroid/fdroiddata/-/merge_requests/58168"><img src="https://img.shields.io/badge/F--Droid-MR%20!58168-blue?logo=f-droid" alt="F-Droid MR"></a>
  <a href="https://discord.gg/KJpCVzRzRy"><img src="https://img.shields.io/badge/Discord-Join%20Community-5865F2?logo=discord&logoColor=white" alt="Discord"></a>
  <img src="https://img.shields.io/badge/License-LGPLv3-blue" alt="License: LGPLv3">
</p>

**Libre Launcher (Android)** is a lightweight, privacy-first **Minecraft: Java Edition** launcher engineered for `arm64-v8a` Android devices by PolskieWin. Built with native **Rust** touch controls (`libre_controls`), the **LibreMobile** Vulkan/Turnip compatibility engine, an instant pre-boot mod crash scanner, and strict **official Microsoft OAuth** sign-in.

> [!NOTE]
> **Android-Only Independent Project**: Libre Launcher (Android) is built specifically for Android mobile devices (`arm64-v8a`) by PolskieWin. It is unrelated to desktop PC launchers that share the "LibreLauncher" name.

---

## Download (Recommended)

- **Recommended — [Download Lite APK (33.9 MB)](https://github.com/PolskieWin/libre-launcher/releases/download/v4.20/LibreLauncher-4.20-stripped-release.apk)** *(auto-downloads Java 21/25 on first launch — 3.4x smaller than Copper Launcher's 115.9 MB APK and 5.2x smaller than PojavLauncher's 176 MB APK)*
- **Automatic Updates — [Install via Obtainium (1-Tap)](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22org.libre.launcher%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FPolskieWin%2Flibre-launcher%22%2C%22author%22%3A%22PolskieWin%22%2C%22name%22%3A%22Libre%20Launcher%22%2C%22additionalSettings%22%3A%22%7B%5C%22apkFilterRegEx%5C%22%3A%5C%22stripped%5C%22%2C%5C%22invertAPKFilter%5C%22%3Afalse%7D%22%7D)**

<details>
<summary>Other APK Builds &amp; Channels (Full 80.0 MB &bull; No-Runtime 33.6 MB &bull; F-Droid)</summary>

| Build | Size | Best For | Download |
|---|---:|---|---|
| **Lite (`stripped`)** | **33.9 MB** | Most Android phones (auto-downloads Java 21/25) | [Download Lite APK](https://github.com/PolskieWin/libre-launcher/releases/download/v4.20/LibreLauncher-4.20-stripped-release.apk) |
| **Full (`full`)** | **80.0 MB** | Offline installs with bundled Java 21 &amp; Java 25 | [Download Full APK](https://github.com/PolskieWin/libre-launcher/releases/download/v4.20/LibreLauncher-4.20-full-release.apk) |
| **No-Runtime (`noruntime`)** | **33.6 MB** | Bring-your-own Java runtime / F-Droid source build | [Download No-Runtime APK](https://github.com/PolskieWin/libre-launcher/releases/download/v4.20/LibreLauncher-4.20-noruntime-release.apk) |
| **SHA-256 Checksums** | — | Verify APK integrity | [SHA256SUMS.txt](https://github.com/PolskieWin/libre-launcher/releases/download/v4.20/SHA256SUMS.txt) |

</details>

**Links**: [Official Website](https://polskiewin.github.io/) &bull; [vs Copper Launcher](https://polskiewin.github.io/libre-launcher-vs-copper-launcher/) &bull; [vs PojavLauncher](https://polskiewin.github.io/libre-launcher-vs-pojavlauncher/) &bull; [Changelog](CHANGELOG.md) &bull; [F-Droid MR !58168](https://gitlab.com/fdroid/fdroiddata/-/merge_requests/58168) &bull; [Discord](https://discord.gg/KJpCVzRzRy)

---

## Why Choose Libre Launcher

| Capability | Libre Launcher | Typical Android Forks |
|---|---|---|
| **Base Download** | **33.9 MB Lite** / 80.0 MB Full | 115–176+ MB monolithic APK |
| **Account Safety** | **Official Microsoft OAuth only** (zero token-stealing risk, zero telemetry) | Often mixes unofficial/offline auth paths |
| **Touch Pipeline** | **Native Rust (`libre_controls`)**, <2 ms latency, sprint debounce, EMA aim | Legacy Java touch dispatch |
| **Crash Prevention** | **Native Pre-Boot Mod &amp; Renderer Scanner** catches crashes before JVM boot | Crashes after full JVM startup |
| **High-Refresh &amp; AFK** | **Native `eglSwapBuffers` 120Hz+ hook** + Thermal Governor + 5 FPS OLED Hibernate | Standard Choreographer FPS overlay |
| **Modern Android &amp; MC** | **Android 16 (`clns-9`) fix** + Minecraft 26.3 / 26.4 + NeoForge 4-part parser | Frequent breakage on Android 16 / 26.x |
| **Source Transparency** | **100% source-built native libs** (`FDROID_INCLUSION.md`, MR `!58168`) | Relies on prebuilt external blobs |

---

## Screenshots

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1_home.jpg" width="23%" alt="Home Screen">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2_settings.jpg" width="23%" alt="Settings Screen">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3_skinChangerMenu.jpg" width="23%" alt="Skin Changer">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4_homeFolders.jpg" width="23%" alt="Instance Folders">
</p>

---

## Key Engineering Highlights

- **Verified Microsoft OAuth &amp; Zero Telemetry**:
  - Enforces official Microsoft authentication and verified Minecraft: Java Edition ownership ([GameRunner.java](app_libre/src/main/java/org/libre/launcher/utils/jre/GameRunner.java)), with zero trackers, zero ads, and zero analytics SDKs.
- **Native Rust Controls (`libre_controls`)**:
  - Zero-heap-allocation native touch engine with 1:1 surface-to-framebuffer coordinate scaling, touch event isolation (no phantom canvas clicks), diagonal-to-cardinal sprint debounce, and EMA aim smoothing.
- **Native Pre-Boot Mod Conflict Checker**:
  - Scans `fabric.mod.json`, `quilt.mod.json`, Forge/NeoForge TOML manifests, nested Jar-in-Jar mods, and ELF native libraries before launch — catching explicit `breaks`/`conflicts`, wrong mod loaders, Minecraft version mismatches, corrupt JARs, duplicate IDs, missing dependencies, x86-only `.so` binaries, and renderer conflicts with one-tap fixes.
- **Rust Parallel Downloader, Verifier, Manifest Parser &amp; Extractor (`liblibre_downloader.so` / `liblibre_extractor.so`)**:
  - Tokio + Reqwest + Rustls keep-alive download pool, Rayon-parallel SHA-1/SHA-256/SHA-512 batch verifier, Zip-Slip-safe serde `.mrpack`/`manifest.json`/`version.json` parser, and Rayon parallel archive extractor (with automatic Java fallback for offline source builds).
- **Per-Instance Resolution, Dual-Mode Audio Recorder &amp; Rust Replay Buffer (`liblibre_replay.so`)**:
  - Per-instance resolution presets and custom `W×H` in Instance Editor, unified in-game `Recorder` panel with custom Resolution/FPS/Bitrate controls, in-process OpenSL ES / AAudio audio tee by default (no screenshare prompt, zero mic) plus an optional **Android Built-in** (`AudioPlaybackCapture`) button for fewer bugs and lower delay, low-storage auto-stop (`<250 MB`), live full-viewport stretch capture, and an off-heap `15s / 30s / 60s` keyframe-aligned Replay Buffer.
- **LibreMobile v4.30 Compatibility Layers &amp; Custom Turnip Drivers**:
  - Decoupled C++ capability bitmask + declarative `compat/list.txt` mod profiles (including `CAP_AUTO_GLSL_PRECISION` single-pass `glShaderSource` patcher with FNV-1a skip cache &amp; 4×64 KB cell pool), async pre-warmed single-file shader cache (`512M` default / `1G` DH+Voxy), Mali/Immortalis TBDR `glInvalidateFramebuffer` + `glFinish`→`glFlush`, Sodium 0.6.x–0.9.x Beta support, GPU auto-detection, hot-swappable Mesa 26.3 Turnip/Freedreno, MobileGlues v2.0.1.1, Zink, OpenLTW, ANGLE, and SFPEW.
- **Uncapped 120Hz+ F3 Telemetry &amp; Thermal Hibernate AFK**:
  - Native `glfwSwapBuffers` / `SDL_GL_SwapWindow` / `eglSwapBuffers` / `vkQueuePresentKHR` frame counting (`CLOCK_MONOTONIC`) for true uncapped F3 FPS and 1% low, automatic 120Hz/144Hz display mode selection, real-time SoC/battery thermal scaling, pure AMOLED black 5 FPS AFK Hibernate, and real SoC detection (Snapdragon, Dimensity, Tensor, Exynos) in F3.
- **Android 16 (API 36) &amp; Minecraft 26.3 / 26.4.1 Ready**:
  - Solves Android 16 `clns-9` linker namespace isolation for OpenJDK 18/21/25, strips `-mojang` on Maven Central `.aar` JNA 5.19.1 native URLs, supports 2026 calendar versions (`26.1`–`26.4.1`, `26w...` snapshots), and fixes NeoForge 4-part (`26.x.y.z`) version parsing.
- **Pure Material Design 3 Interface &amp; `.librepack` Sharing**:
  - Unified Material Design 3 UI with custom pixel-art iconography, Basalt, Lapis, Obsidian, Emerald, Amethyst, and Redstone light/dark themes, Material You home-screen widgets, pinned instance shortcuts, Modrinth mod/shader browsing, and atomic `.librepack` instance exports.
- **100% F-Droid Source Compliance**:
  - All native dependencies (including `libfreetype.so`, `liblibre_controls.so`, and `shaderc`) build directly from source submodules — see [FDROID_INCLUSION.md](FDROID_INCLUSION.md).

---

## Optimization Modpack (`Libre Optimized`)

Want maximum FPS on Android with Sodium, Lithium, FerriteCore, and ImmediatelyFast pre-tuned for mobile GPUs? See the ready-to-build **[Libre Optimized](modpacks/libre-optimized/README.md)** Modrinth pack scaffold designed for Libre Launcher and compatible with Android Java launchers.

---

## Roadmap &amp; Changelog

See [CHANGELOG.md](CHANGELOG.md) for full release history and [ROADMAP.md](ROADMAP.md) for upcoming milestones.

If Libre Launcher works well on your device, **star this repository** to help other Android Minecraft Java players discover an open-source, bloat-free launcher, or join the [Discord community](https://discord.gg/KJpCVzRzRy).

---

## Building From Source

### Android APK Build via Gradle

```bash
# Clone the repository with submodules
git clone --recurse-submodules https://github.com/PolskieWin/libre-launcher.git
cd libre-launcher

# Build Debug APK (or assembleNoruntimeRelease / assembleStrippedRelease)
./gradlew :app_libre:assembleFullDebug
```

Output APK: `app_libre/build/outputs/apk/full/debug/app_libre-full-debug.apk`

### Building the Rust Controls Library

```bash
cd libre_controls
cargo build --release
cargo test
```

---

## Credits &amp; Lineage

Libre Launcher builds upon the open-source Minecraft-on-Android ecosystem:
- **[Copper Launcher](https://github.com/CopperLauncher/Copper-Android)** by MaxJubayerYT
- **[MojoLauncher](https://github.com/MojoLauncher/MojoLauncher)**
- **[Amethyst Launcher](https://github.com/AngelAuraMC/Amethyst-Android)**
- **[PojavLauncher](https://github.com/PojavLauncherTeam/PojavLauncher)**

Licensed under the **GNU Lesser General Public License v3.0 (LGPL-3.0-only)**.

---

## Legal &amp; Trademarks

**NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.**

Minecraft is a registered trademark of Mojang AB. Libre Launcher is an independent open-source launcher developed under the LGPL-3.0 license and is not affiliated with, endorsed by, or sponsored by Mojang Studios or Microsoft Corporation. All trademarks belong to their respective owners.
