# Modrinth Listing Copy — Libre Optimized

Use the fields below when publishing on Modrinth (`modrinth.com`).

---

## Metadata Fields

- **Project Name:** `Libre Optimized`
- **URL Slug:** `libre-optimized`
- **Summary (<= 100 chars):** `60–120 FPS Fabric modpack tuned for Android Java launchers (Libre Launcher, Pojav, Mojo, Zalith).`
- **Categories:** `Optimization`, `Lightweight`, `Challenging` *(optional — stick to `Optimization`, `Lightweight`)*
- **Environments:** Client (`Required`), Server (`Unsupported`)
- **License:** `LGPL-3.0-only`
- **External Links:**
  - **Source:** `https://github.com/PolskieWin/libre-launcher`
  - **Issues:** `https://github.com/PolskieWin/libre-launcher/issues`
  - **Discord:** `https://discord.gg/KJpCVzRzRy`
  - **Website:** `https://polskiewin.github.io/`

---

## Description (Copy-Paste into Modrinth Body)

# Libre Optimized — High-FPS Minecraft Java Modpack for Android

**Play Minecraft: Java Edition on Android at 60–120+ FPS without thermal throttling or mod crashes.**

Most optimization modpacks are built for desktop PCs and ship x86 native libraries or heavy multithreading mods that crash or overheat smartphones. **Libre Optimized** is tuned from the ground up for **Android ARM64 mobile GPUs** (Qualcomm Adreno / Snapdragon, MediaTek Dimensity / Mali, Samsung Exynos / Xclipse).

Built by the **[Libre Launcher](https://polskiewin.github.io/)** team — works out of the box on **Libre Launcher (27.4 MB Lite APK)** and is also compatible with **PojavLauncher**, **MojoLauncher**, and **Zalith Launcher**.

---

## Recommended Launcher: Libre Launcher (Android)

Pair this pack with **[Libre Launcher](https://polskiewin.github.io/)** for the best Android experience:

- **27.4 MB Lite APK** (auto-downloads Java 21 &amp; 25 — no bloated 150+ MB installer)
- **Native Rust Touch Controls (`libre_controls`)** with sub-2 ms touch latency and sprint debounce
- **Pre-Boot Mod Compatibility Scanner** catches renderer &amp; dependency mismatches before the game crashes
- **Unlocked 120Hz+ Frame Hook &amp; Thermal Hibernate AFK** (5 FPS pure-black OLED mode)
- **100% Open Source (LGPLv3) &amp; Official Microsoft OAuth** — zero telemetry, safe for real Minecraft accounts

> Download Libre Launcher: **[polskiewin.github.io](https://polskiewin.github.io/)** &bull; **[GitHub Releases](https://github.com/PolskieWin/libre-launcher/releases/latest)** &bull; **[Discord Support](https://discord.gg/KJpCVzRzRy)**

---

## Recommended Mobile Renderer Settings

| Phone GPU / SoC | Recommended Renderer | Notes |
|---|---|---|
| **Snapdragon (Adreno 6xx / 7xx / 8xx)** | **LibreMobile (Mesa Turnip)** or **MobileGlues v2.0.1** | Enable Turnip driver in Video Settings for best Sodium 0.6.x FPS |
| **Dimensity / Tensor / Exynos (Mali / Xclipse)** | **MobileGlues v2.0.1** or **OpenLTW** | Avoid GL4ES with Sodium 0.6.x; use MobileGlues for OpenGL 4.x |
| **Budget / Low RAM (4 GB Phones)** | **MobileGlues** + 1.5–2 GB JVM RAM | Lower Render Distance to `6` chunks, Simulation Distance to `5` |

---

## What's Inside (15 ARM64-Safe Performance Mods)

- **Rendering &amp; Draw Calls:** Sodium, ImmediatelyFast, Entity Culling, More Culling
- **CPU, AI &amp; RAM Savings:** Lithium, FerriteCore, BadOptimizations, Krypton
- **Battery &amp; Thermal Protection:** Dynamic FPS
- **Mobile-Friendly Video Menu:** Reese's Sodium Options, Sodium Extra, Mod Menu, Cloth Config, Fabric API, Text Placeholder API

### Pre-Tuned Mobile Defaults Included
- `8` Chunk Render Distance &amp; `6` Simulation Distance (smooth starting point on mid-range phones)
- `120 FPS` cap with VSync disabled for unlocked high-refresh screens
- Fast graphics, decreased particles, and `75%` entity distance scaling to eliminate frame-time spikes

---

## FAQ

**Does this work on PojavLauncher / MojoLauncher / Zalith / Copper?**
Yes. Every mod is standard Fabric 1.21.4 with zero x86-only binaries. For native Rust touch controls, pre-boot crash scanning, Android 16 support, and a 27.4 MB install, use **[Libre Launcher](https://polskiewin.github.io/)**.

**Does it require an official Minecraft account?**
Yes. Libre Optimized is built for legitimate Minecraft: Java Edition players using official Microsoft authentication.

**Can I add shaders (Iris)?**
Yes — install **Iris Shaders** via Libre Launcher's built-in Modrinth browser and select **LibreMobile (Adreno Turnip)** or **MobileGlues v2.0.1** on Snapdragon devices.
