# Libre Launcher Roadmap

Architecture and feature roadmap for Libre Launcher.

---

## Releases

### v1.50 — UI Modernization & Social Ecosystem
- **Social Librepack Sharing**: Export and share curated modpack bundles directly with metadata and dependencies.
- **Material 3 Quick Settings**: In-game drawer replaced with a Copper Material 3 slide-out side sheet for fast renderer and control adjustments.
- **Dynamic Play-Time Widget**: Multi-size Android home screen app widget displaying player head, recent instance, and session duration.

### v1.60 — Auth Hardening & Driver Isolation
- **Microsoft Authentication Only**: Completely stripped offline and local login paths; launches require valid Microsoft tokens.
- **Per-Instance Hardware Profiles**: Isolated Turnip driver selection, snapshot-aware Libre Mobile renderer fallbacks, Rust control mapping, and custom JVM arguments per instance.
- **Mesa Diagnostics & Cache Cleaner**: One-tap Mesa and Libre shader cache cleaner plus `TU_DEBUG` (`sysmem`, `nobin`) runtime toggles in Custom Drivers.
- **Real SoC Model in F3 Debug**: Linux `/proc/cpuinfo` emulation passing real device chipsets (Snapdragon, Dimensity, Tensor, Exynos) into OSHI instead of `<unknown>`.

### v1.70 — Low-Latency Input & Controller Bridge
- **Rust TouchController Mod Bridge**: Direct native IPC channel bridging `libre_controls` events into in-game Fabric and NeoForge touch controller mods.
- **Raw USB Mouse PointerCapture**: Native `PointerCapture` implementation with full Mouse4 and Mouse5 button mapping for external mice.

### v1.80 — Native Modrinth Distribution & 26.4 Snapshot Engine
- **Built-in Rust Modrinth Client**: Native, asynchronous client querying Modrinth APIs for mods, resource packs, and shaders.
- **`mrpack` Streaming Installer**: Direct modpack installation with concurrent chunk downloading and SHA-512 cryptographic verification.
- **Libre Mobile 26.4 Snapshot Engine**: Full Core GLSL 460 compatibility, mid-shader extension directives, and core GL extensions for modern 26.4 snapshots.

### v2.00 — Flagship Core & Full Material 3 Architecture
- **Unified Rust Frame Pacing & Input Core**: Sub-millisecond touch sampling, low-latency ring buffer, zero-jitter frame timing, and unified JNI telemetry dispatch.
- **Thermal-Aware Hibernate Profiles**: Dynamic governor reading Android battery temperatures and SoC thermal status to scale down FPS, surface resolution, and polling when the device heats up.
- **100% Material 3 Copper Architecture**: Full audit eliminating all legacy dialogs and popups in favor of unified Material 3 Copper styling across the entire launcher.
- **Pre-Boot Mod Conflict Analyzer**: Fast static analysis scanning JAR manifests (fabric.mod.json and quilt.mod.json) for duplicate mod IDs, missing dependencies, incompatible x86 native libraries, and Android renderer conflicts with a Material 3 one-tap fix dialog.
- **Dynamic Launch Shortcuts**: Pin Minecraft instances directly to the Android home screen launcher to launch any instance with one tap.

### v2.30 — OpenJDK 21 Android 16 & F-Droid Pure Source Compliance
- **100% F-Droid Source Compliance**: Compiled `libfreetype.so` from source submodule without prebuilt binaries or non-free blobs.
- **Android 16 (API 36) Linker Namespace Isolation Fix**: Physical copying of native runtime libraries (`libfreetype.so`, `libawt_xawt.so`, `libgl4es_114.so`) into runtime directory with explicit execution permissions, resolving `clns-9` classloader namespace isolation failures.
- **OpenJDK 18 + 21 Compatibility**: Flawless booting of Minecraft 1.21.x with modern Java runtimes on Android 16.

### v2.33 — Precision Controls & Native Telemetry Uncap
- **Pinpoint Touch-Click Accuracy**: Replaced legacy screen-space mapping with surface-local coordinates dynamically scaled to active Minecraft framebuffer dimensions (`windowWidth` / `windowHeight` / view dimensions) on orientation and layout updates.
- **Virtual Control Event Isolation**: All virtual controls, buttons, drawers, and joysticks consume touch events completely (`return true`), preventing phantom clicks through to the underlying GUI canvas.
- **Direct Native Frame Swap Present Hook**: Unlocked telemetry FPS beyond 60 FPS cap by counting actual buffer swaps in native `eglSwapBuffers` using `CLOCK_MONOTONIC` (`Instant`) rather than Android UI `Choreographer` ticks.
- **120Hz+ Max Display Refresh Rate & Frame Rate Unlocking**: Automatic selection of highest supported `Display.Mode` refresh rate and unlocked surface frame rate (`setFrameRate(0f)`).
- **New Custom Libre Controlmap**: Replaced legacy 2021 Pojav default layout with modern custom Libre Launcher controlmap with zero legacy references.
- **F3 SoC Hardware Emulation**: Full SoC chipset reporting (Qualcomm Snapdragon, MediaTek Dimensity, Google Tensor, Samsung Exynos) into Minecraft F3 screen.

### v2.35 — Integrated Auto-Updater & In-App Release Installer
- **Automatic Update Checking**: Seamless background check querying GitHub Releases API on startup (`PolskieWin/libre-launcher`) with session caching and manual check support in Settings -> Miscellaneous.
- **Material 3 Update Dialog**: Interactive dialog displaying the new version, current version, and formatted release changelog with one-tap "Update", "GitHub", or "Later" actions.
- **In-App Download & Streamed Progress**: Direct HTTP asset downloading with 30x redirect following, real-time download progress tracking (MB downloaded / total size and percentage), and determinate progress bar.
- **Secure FileProvider APK Installation**: Seamless transition to the Android system package installer via `androidx.core.content.FileProvider` and `REQUEST_INSTALL_PACKAGES` permission management with unknown-sources recovery.

### v2.36 — Unlocked Telemetry & Dual-Path Real-Time Frame Metrics
- **Telemetry Frame Pacing Restoration**: Restored `Choreographer.FrameCallback` on `TelemetryOverlayView` to guarantee frame pacing up to 120Hz/144Hz.
- **Dual-Path Telemetry Pipeline**: Integrated native present precedence with 250ms monotonic timeout window, enabling automatic fallback to VSYNC display frame pacing when native EGL swap buffers is not directly linked.
- **Dynamic 16KB Page-Size RAM Metrics**: Upgraded memory reader to dynamically query `sysconf(_SC_PAGESIZE)` and inspect `/proc/self/status` (`VmRSS`) with JVM runtime memory fallback.
- **Immediate Telemetry Snapshot Dispatch**: Return populated telemetry buffers immediately upon activation instead of returning empty zero values before 120 frames have accumulated.

### v2.37 — Hardened Auto-Updater Pipeline & Build Reliability
- **Hardened Background Update Pipeline**: Wrapped all directory setup and APK cache purging within atomic exception guards in `UpdateManager` to guarantee complete IO safety across all Android versions.
- **Strict Compiler Exception Compliance**: Resolved unhandled `IOException` bounds on executor threads during automated update download handshakes.
- **Seamless Continuous Integration**: Verified flawless compilation and packaging across `full`, `noruntime`, and `stripped` build variants.

### v2.38 — Forge & NeoForge Parity, 26.4 Snapshots & LibreMobile 2.00 F3
- **Forge & NeoForge Stability & Inheritance**: Complete JVM argument and library inheritance merging without duplicates, full support for rule-based JVM arguments (`--add-opens`, `--add-modules`, system properties), automatic NeoForge Minecraft version detection (`neoforge-` prefix to MC version resolution), and Forge terminal/AWT workarounds (`-Dneoforge.earlyprogresswindow=false`, `-Dforge.forceNoStencil=true`, `-Dterminal.jline=false`, `-Djline.terminal=none`).
- **Resilient Forge/NeoForge Installer Automation**: Case-insensitive and HTML-stripped button normalization supporting "Install client", "Install", "OK", "Proceed", and non-blocking dialog inspection handling all `JOptionPane` variants.
- **Libre Mobile 2.00 in F3 Debug Screen**: Intercepted LWJGL `DynamicLinkLoader` and EGL proc address queries to report `"Libremobile 2.00"` on F3 debug screen instead of raw `turnip`, `zink`, or `mesa git`.
- **26.4 Snapshot Engine & Core GLSL Extensions**: Full compatibility with 26.4 snapshots via core GLSL 460 compat mode, compute shader / SSBO overrides, snapshot regex sorting in `ComparableVersionString`, and automatic Java 21 runtime resolution.
- **Pre-Boot Mod Compatibility for Forge & NeoForge**: Native Rust (`libre_controls`) and C (`preboot_scanner`) support for `mods.toml` and `neoforge.mods.toml` mod manifest inspection, detecting duplicate mod IDs, missing dependencies, and renderer conflicts across Forge and NeoForge.

### v2.40 — Anti-Piracy Enforcement, Microsoft Auth Hardening & F-Droid Pure Compliance
- **Complete Anti-Piracy Enforcement**: Decommissioned offline/cracked local session fallback (`account.toLocal()`) in `GameRunner`. All game launches strictly mandate authenticated Microsoft accounts with active tokens.
- **Loopback Auth Emulation Removal**: Decommissioned `LocalSkinServer` Yggdrasil-compatible loopback HTTP server and stripped unofficial Ely.by authorization backend.
- **Javaagent Security Neutralization**: Completely removed `authlib-injector.jar` and `NoBlocklist-1.0-SNAPSHOT-all.jar` JVM agent hooks, excised `NoBlocklist` submodule, and removed the server blocklist bypass toggle in Preferences to enforce Mojang's official blocked servers policy.
- **F-Droid Build Compliance**: Removed legacy builds (`2.34` - `2.38`) containing cracked piracy vectors from F-Droid metadata recipes, eliminated `authlib-injector` from `srclibs` and `prebuild`, and flavor-gated in-app `UpdateManager` for `noruntime` package-managed builds.
- **Ultra-Lightweight Stripped Flavor**: Dedicated standalone APK flavor containing 2 essential renderers (Libre Mobile + GL4ES) and zero bundled runtimes (~35–45 MB), tailored for standalone distribution and community mirrors.

### v2.50 — F-Droid Compliance, Offline Noruntime Flavor & Version Metadata Alignment
- **Strict F-Droid Offline Build Compliance**: Gated dynamic JitPack JAR dependency retrieval during `:app_libre` configuration for `noruntime` flavor, enforcing 100% compilation from source libraries (`caciocavallo`, `pro-grade`, `MobileGlues`, `mesa`, `gl4es`, `freetype`) in F-Droid's isolated offline environment.
- **Exact Version Name Identity**: Removed `-noruntime` versionNameSuffix on the `noruntime` build flavor, guaranteeing bit-for-bit package metadata alignment (`versionName: '2.50'`, `versionCode: 250`) with F-Droid build manifests.
- **Complete Fastlane Metadata & Visual Assets**: Updated full upstream Fastlane directory structure (`fastlane/metadata/android/en-US/`), including high-resolution app icon, localized summaries, and complete feature screenshots (`1_home.jpg`, `2_settings.jpg`, `3_skinChangerMenu.jpg`, `4_homeFolders.jpg`).
- **Unified Release Pipeline**: Synchronized release version tags and metadata recipes across GitHub and GitLab mirrors.

### v2.60 — Forge/NeoForge Core Fixes, Snapshot 26.4 Stability & Multi-Flavor Hardening
- **Forge & NeoForge Main Class Startup Fix**: Full recursive expansion of `@argfile` directives (`@unix_args.txt`) in HotSpot JNI launcher, comprehensive injection of Java 16+ module opens (`java.base/java.util.jar`, `java.lang.invoke`, `java.lang`, `java.lang.reflect`, `java.util`, `java.io`, `java.net`, `java.nio`, `sun.nio.ch`, `jdk.internal.loader`, `jdk.internal.misc`, `sun.security.action`), and automated fallback resolution for `cpw.mods.bootstraplauncher.BootstrapLauncher`.
- **Minecraft 26.4 Snapshot Crash Resolution**: Aligned Mesa GL version override to `"4.6"` allowing OpenGL Core Profile context creation alongside compatibility profiles; implemented non-NULL fallback telemetry in `libre_glGetString` preventing JVM NPE during GLFW/LWJGL display init.
- **Modern LWJGL 3.4+ Unsafe Artifact Substitution**: Normalized classifier parsing in `SubstitutionMap` to strip `:unsafe` and `-unsafe` suffixes, mapping modern LWJGL snapshots to bundled Android binaries.
- **Multi-Flavor Runtime Integrity**: Fixed link path parameter order and pre-existing file pruning in `MultiRTUtils` runtime unarchiver; unblocked Java 8 and 17 execution in stripped flavor, and fortified Cacio `-Xbootclasspath/p` against empty parameter crashes on noruntime builds.

### v2.70 — JNI Native Linkage Hardening & Release Stability
- **MojoExec Native JNI Linkage Fix**: Added static initializer with `System.loadLibrary("mojoexec")` in `MojoExec.java` ensuring native methods including `setUseBigCoreAffinity` resolve reliably prior to invocation in stripped release builds; wrapped `GameRenderer` affinity setup with defensive boundary exception handling.
- **ProGuard / R8 Obfuscation Defense**: Enforced explicit keep rules for `git.artdeell.mojoexec.**` across `app_libre/proguard-rules.pro` and `mojoexec:jni_bindings` consumer rules, preventing signature stripping during release optimization.
- **Build Pipeline Verification**: Verified dynamic JNI symbol tables (`Java_git_artdeell_mojoexec_MojoExec_setUseBigCoreAffinity`) and APK packaging integrity across stripped and noruntime flavors.

### v2.80 — Multi-Process JNI Linkage & UnsatisfiedLinkError Hardening
- **Logger & MojoExec Multi-Process JNI Linkage**: Added static initializers loading `mojort` and `mojoexec` before any native JNI method invocation, ensuring correct symbol resolution across isolated `:game` and `:gui_installer` processes.
- **Dynamic CPU Core Affinity & Freetype Soname Normalization**: Fully implemented dynamic big-core affinity scheduling and all-core restoration in `MojoExec.setUseBigCoreAffinity` (`sched_setaffinity`), exported `Java_*` JNI bindings across native libraries, and eliminated static build directory paths from `libmojort.so` DT_NEEDED headers by restoring unversioned soname targets.
- **F-Droid Build Compliance**: Ensured 100% source-built NDK pipeline compliance with zero precompiled binary blobs.

### v2.90 — Real `libshaderc` SPIR-V Reflection & Minecraft 26.3 Fixes
- **Source-Compiled `libshaderc` SPIR-V Reflection**: Replaced broken shader reflection stubs with real `libshaderc` compiled from NDK source, resolving Minecraft 26.3 shader reflection crashes.
- **JNI & Build Hardening**: Hardened LWJGL symbol resolution hooks and aligned release packaging across `full`, `noruntime`, and `stripped` variants.

### v3.00 — Minecraft 26.4 Snapshot Parity & Expanded Snapdragon Turnip Support
- **Minecraft 26.4 Snapshot Support**: Full LWJGL 3.4.3 / Shaderc full-symbol export and Java 25 FFM (`setutxent`/`getutxent`/`endutxent`) compatibility with hardened active linker namespace `dlsym` resolution.
- **Expanded Snapdragon Turnip Profiles**: Added mid-range Snapdragon 6 Gen 1/3/4, 6s Gen 4, and 7-series SoCs alongside flagship Adreno 7xx/8xx profiles.

### v3.50 — 26.3 Modloader Parity & Native `.librepack` Archiving
- **Full 26.3 Modloader Parity**: Unified Fabric, Quilt (SemVer fix), Forge, and NeoForge launch and version resolution support.
- **Native `.librepack` Instance Archiving**: Introduced one-tap instance backup export and restore via `.librepack` archives.

### v3.60 — Official Website Integration & Concurrency Hardening
- **About & Website Integration**: Added official website (`https://polskiewin.github.io`) and build info screens in About preferences.
- **JNI & LibreMobile Hardening**: Hardened JNI telemetry, AFK pacing, and touch-control concurrency/bounds; improved LibreMobile Turnip auto-selection and streamlined `.librepack` archive layout.

### v3.70 — JSON Pre-Boot Mod Compatibility Scanner
- **Proper JSON Manifest Parsing**: Upgraded pre-launch mod compatibility scanner to `org.json.JSONObject`, fixing dependency key extraction and version-range separation.
- **Nested JAR Scanning (`META-INF/jars/`)**: Automatically detects bundled Fabric API submodules and excludes built-in runtime dependencies (`fabricloader`, `minecraft`, `java`, `fabric-api-base`, `modmenu`).

### v3.80 — LibreMobile Compatibility Layers, Amethyst Theme & Stability Release
- **LibreMobile Layers of Compatibility**:
  - **Layer 1 (Pure C++ Capability Bitmask)**: Added `libremobile_caps.h` atomic `uint64_t` capability flags with zero mod-specific coupling in C++ (`CAP_EXT_COMPUTE_EMULATION` TBDR memory barriers, `CAP_FBO_BLIT_MULTISAMPLE_FALLBACK` split/nearest resolves, `CAP_IMMEDIATE_MODE_LINE_SMOOTH` range-clamped line widths, `CAP_POLYGON_OFFSET_FIX` mobile depth-bias guard, `CAP_FORCE_CORE_PROFILE_330`, `CAP_IGNORE_UNSUPPORTED_DSA`).
  - **Layer 2 (Declarative `list.txt` Mod Profile Engine)**: Added bundled `compat/list.txt` + `LibreMobileCompatibilityManager.kt` (`MOD_ID`, `FILENAME`, `SYS_PROP` matching across Fabric, Quilt, Forge, and NeoForge) with strict graphics env-key allowlist and optional privacy-safe OTA sync from `https://polskiewin.github.io/compat/list.txt`.
  - **Layer 3 (Non-Graphics Shims)**: Added W^X-safe native library / FFmpeg plugin `PATH` redirection for recording mods and desktop AWT stub flagging.
  - **Dual OpenGL & Native Vulkan F3 Branding**: Thread-safe `LibreMobile-3.80 (<backend>)` OpenGL `glGetString` branding and `vkGetPhysicalDeviceProperties`/`2` Vulkan `LibreMobile-3.80 | <device>` branding.
- **Sodium 0.6.x–0.9.x Promoted to Beta**: Promoted Sodium 0.6.x–0.9.x (Minecraft 1.21.x & 26.2–26.4+) from Experimental to **Beta** on Adreno / Snapdragon Turnip (Iris shaderpacks remain Experimental).
- **Amethyst Material 3 Theme & MobileGlues v2.0.1**: Added new Material 3 Amethyst theme overlay alongside Copper, upgraded bundled MobileGlues to v2.0.1, refreshed renderer state after compat switches, and restricted stripped modern fallbacks.
- **Security, Bug & Telemetry Fixes**: Hardened `.librepack` export/import (atomic writes, symlink cycle/escape protection, canonical Zip-Slip guards, failed-import rollback, zip-bomb size caps), respected optional/incompatible Forge/NeoForge TOML deps, fixed Quilt version parsing, eliminated 10s `AThermalManager`/`dlopen` leaks, switched Rust RSS math to live `getpagesize()` for Android 15+ 16 KB pages, fixed Android 6–12 mic permission check, fixed `noruntime` Caciocavallo wiping, and fixed CI Rust/APK packaging.
- **F-Droid Alignment**: Synced static `v3.80` (`versionCode 380`), `arm64-v8a` `noruntime` ABI filter, NDK API 23 Rust target, `LGPL-3.0-only` SPDX metadata, and automated `bump.sh` sync.

### v3.90 — Complete Pixel-Art UI Icon Parity (32 New Icons)
- **Added 32 Monochrome Pixel-Art Icons**: Unified every remaining non-pixel and iconless screen across Home (Discord, dropdown chevron), Video Settings (MobileGlues renderer, Sustained Performance, Alternate Surface, 120Hz Refresh, Telemetry Overlay, Vulkan Driver, VSync, System ANGLE), Experimental Settings (Shader Dumping, Big Core, Disable CurseForge, CurseForge API Key, Sysmem, UBWC), MobileGlues MultiDraw per-function exceptions (all 5 `glMultiDraw*` rows), and Controls Settings (Buttons Transparency, Gyroscope + 5 Gyro sub-settings, Controller Bindings, Reset Mapping, Joystick Deadzone, Keyboard Panning).
- **Asset Cleanup**: Removed legacy non-pixel `ic_mg_renderer.png` (92 KB) and `ic_discord.xml`; synced `versionCode 390` (`v3.90`) and `LibreMobile-3.90` branding.

### v4.00 — Native Rust Downloader/Extractor, Live Stretch, 60 FPS Recorder & MediaTek/Adreno Engine
- **Native Rust I/O Pipeline**: Added `liblibre_downloader.so` (Tokio + Reqwest + Rustls keep-alive pool with streaming SHA-1 verification) and `liblibre_extractor.so` (Rayon + zip parallel extractor with Zip-Slip & zip-bomb guards).
- **In-Game Stretch Resolution & 60 FPS Recorder**: Instant live resolution presets (Native, 1280×960 Stretch, 1440×900, 960×540, 854×480, Custom W×H) with stretched touch mapping, plus hardware zero-watermark 60 FPS / 8 Mbps MediaProjection + MediaCodec recording directly to `Movies/LibreLauncher/`.
- **Renderer Stack & Uncapped F3 Telemetry**: Upgraded to MobileGlues v2.0.1.1, latest LTW, Mesa 26.3 + Khronos Timeline Semaphore layer, ANGLE, SFPEW, and LibreMobile v4.00 (MediaTek Mali/Immortalis + Snapdragon Adreno big+prime affinity & debounced ADPF), native GL/Vulkan swap-buffer hooks for uncapped F3 FPS/1% low, EGL null-check fallback guard, GPU auto-detection, and stripped LTW swap with v3.90 `gl4es` migration.
- **Minecraft 26.4.1 & Themes**: Fixed Maven Central JNA `.aar` 404 (`-mojang` strip) and added Basalt & Lapis Material 3 light/dark themes.

---

## Upcoming Milestones

### v4.10 — F-Droid Official Inclusion & Source-Built Renderer Parity
- **F-Droid Official Repository Inclusion**: Sync `metadata/org.libre.launcher.yml` to `fdroid/fdroiddata!58168` and integrate source-built OpenGL renderer submodule(s) + `alsoft` source build so `noruntime` ships self-contained out of the box on F-Droid.
- **Iris Shaderpacks & Compute Sync**: Mature compute dispatch and shadow pass synchronization for full Iris shaderpack stability across Adreno Turnip and Mali GPUs.
- **Layer 3 Desktop Bridge Expansion**: Companion Mixin/IPC bridge for Android Storage Access Framework (`ACTION_OPEN_DOCUMENT` / `ACTION_OPEN_DOCUMENT_TREE`) file pickers.
