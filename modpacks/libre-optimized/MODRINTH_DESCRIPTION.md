# Modrinth & CurseForge Listing Copy — LibreOptimized

- **Title:** `LibreOptimized`
- **Summary:** `Lightweight Fabric FPS modpack for playing Minecraft Java on Android.`
- **Versions:** `1.21.11`, `26.1`, `26.1.1`, `26.1.2`, `26.2`, `26.3` (`Fabric`)
- **Categories:** `Optimization`, `Lightweight`
- **License:** `LGPL-3.0-only`
- **Discord:** `https://discord.gg/KJpCVzRzRy`

---

A lightweight Fabric performance modpack made for playing Minecraft: Java Edition on Android.

Most desktop optimization packs include mods that either slow down or cause glitches on mobile OpenGL and Vulkan wrappers (like MobileGlues, Turnip, and Zink). This pack keeps a small 12-mod Fabric setup with mobile defaults tuned for Android ARM64 devices.

### Why only 12 mods?
Desktop FPS packs throw in every culling and throttling mod available, which often hurts frame times on mobile GPUs and MobileGlues. This pack keeps only the mods that consistently help on Android and leaves out the ones that cause regressions:

- **Left out on purpose:** Dynamic FPS, Entity Culling, More Culling, Noisium, and BadOptimizations (can drop FPS on MobileGlues and other mobile renderers), plus Sodium Extra (can trigger FBO blit error-checking fallbacks instead of running with `MESA_NO_ERROR`).
- **Included (MC 1.21.11 to 26.3, Fabric):**
  - Sodium + Reese's Sodium Options
  - Lithium
  - FerriteCore
  - ImmediatelyFast
  - ModernFix (`modernfix-mvus`)
  - C2ME
  - ScalableLux
  - Krypton
  - Fabric API, Mod Menu, Text Placeholder API

### Included config tweaks
The pack ships lightweight mobile defaults so you do not have to configure everything from scratch:
- `options.txt`: 8 chunk render distance, 6 simulation distance, fast graphics, 120 FPS cap, VSync off, decreased particles.
- `sodium-options.json`: `use_no_error_g_l_context` enabled, `cpu_render_ahead_limit` set to 2, deferred chunk updates on.
- `immediatelyfast.json`: HUD batching and font/map atlas optimization enabled; experimental screen batching left off to avoid touch overlay glitches.
- `modernfix-mixins.properties`: dynamic resources and faster item rendering enabled, telemetry removed, and Java thread priorities turned off so Android's scheduler handles big.LITTLE cores cleanly.

### Recommended Android settings
- **Snapdragon (Adreno):** Mesa Turnip (Zink/Vulkan) or MobileGlues v2.0.1.
- **Mali / Exynos / Dimensity:** MobileGlues v2.0.1 or Zink.
- **4 GB RAM devices:** allocate around 1.5 to 2 GB RAM to Minecraft and drop render distance to 6 if needed.
