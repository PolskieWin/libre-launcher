# Changelog

All notable releases and changes to **Libre Launcher (Android)**, newest first.

For long-term milestones, see [ROADMAP.md](ROADMAP.md). For full release APKs and checksums, see [GitHub Releases](https://github.com/PolskieWin/libre-launcher/releases).

---

## [v4.50](https://github.com/PolskieWin/libre-launcher/releases/tag/v4.50) — 2026-12-31

### Added & Improved
- **Zero-Allocation Rust Play-Mode Controls & Unified Coordinate Space**: Rewrote play-mode touch controls in Rust (`liblibre_controls.so` + `RustControlsOverlayView`), raised the expression buffer from `256 B` to `1024 B`, unified editor and gameplay on `ControlCoordinateSpace` (normalized `0.0–1.0` ratios against the usable rect after `DisplayCutout`/system-bar insets, one-shot scale normalization, and atomic `fsync` saves), clipped gameplay labels to button bounds with missing-fill fallback, and shrank the joystick inner knob to `0.22×` clamped cleanly inside the ring.
- **Compact Lockable Telemetry Bar**: Moved `TelemetryOverlayView` into a dedicated sibling `hud_overlay_container` outside the controls canvas so exiting edit mode cannot hide or reset it, shrunk the pill to tight `wrap_content` sizing with zero filler space, cleared top-left `DEBUG` by default, added normalized drag position persistence (`PillDrag`), and added ~500 ms hold-to-lock/unlock with a padlock icon, border emphasis, haptics, toast, and persisted state.
- **Parallel Rust Backends, Rust AuthGuard & Kotlin Widgets**: Ported startup, mod, hash, LibrePack, MultiRT, Vulkan, BTA, loader, cape, and filesystem hotspots to parallel Rust, rewrote the `AuthGuard` core in Rust with a fail-closed anti-stub handshake, migrated 24 custom widgets to Kotlin, lowered the minimum resolution seekbar to 25%, and pruned dead code and unused dependencies (`exp4j`, `controlwear`).
- **LibreGL Fast Path & Touch Alignment**: Wired the thread-local LibreGL fast path, fixed viewport/FSR1 touch offset, and offloaded heavy paths to the GPU.

### Fixed
- **HUD & Controls Overlap / Bare Text**: Fixed `INV`/`GUI` and `HITBOX`/`EMOTE` drift after saving/exiting the controls editor, stopped stale views from surviving reloads via direct reverse removal in `ControlLayout`, and guarded against zero-alpha/collapsed controls rendering bare text in gameplay.
- **File Explorer Extraction Toast**: Fixed archive extraction completion toast resource in `FileExplorerFragment`.

---

## [v4.40](https://github.com/PolskieWin/libre-launcher/releases/tag/v4.40) — 2026-12-25

### Security & Added
- **Native C99 + Java Auth Hardening (`auth_guard.c` / `AuthGuard` in `libmojort.so`)**: Added pure-C99 FIPS 180-4 SHA-256 and RFC 2104 HMAC-SHA256 account sealing backed by a per-install CSPRNG key (`<dataDir>/.libre_auth.key`, mode `0600`), strict Minecraft JWT validation (`header.payload.sig`, non-`none` `alg`, `>=32 B` signature, `exp`/`nbf`, `xuid`/`yggt`/`auth`/`pfd` claims), username/UUID validation, and single-use 120s in-process launch tickets verified in `jre_launcher.c` before `JNI_CreateJavaVM`.
- **JVM Argument & Agent Filtering**: Blocks `-agentlib:`, `-agentpath:`, `-Dminecraft.api.*`, `-Dyggdrasil.*`, `-Dauthlib*`, and unauthorized `-javaagent:` (including `authlib-injector`) in both `JavaRunner` and native `jre_launcher.c`, while allowing `<gameHome>/caciocavallo17/*.jar` and `<dataDir>/libre-lib-patcher.jar`.
- **Synchronous Pre-Launch Session Refresh & Legacy Upgrade Sealing (`MicrosoftBackgroundLogin.refreshAccountBlocking`)**: Automatically refreshes expired or pre-hardening Microsoft sessions before launch, re-verifies ownership + profile, reads `expires_in` from the MC token response, and writes the HMAC `integrityTag`.
- **Token Log Redaction & Transport Hardening**: Removed raw OAuth/XBL/XSTS/MC tokens and auth codes from `MicrosoftBackgroundLogin` logs, redacted `--accessToken`/`--session` in `GameRunner` logs, and locked `netconfig.xml` to system trust-anchor CAs only (blocking user-installed MITM proxy certificates).
- **Repository Policy (`AGENTS.md`)**: Added explicit anti-piracy and anti-low-effort-reskin policy preserving official Microsoft OAuth verification and LGPLv3 attribution.

### Removed
- **Dead Non-Microsoft Auth Code**: Removed `AuthType.ELY_BY`, `AuthType.LOCAL`, `ElyByBackgroundLogin`, `ElyByLoginFragment`, `LocalLoginFragment`, `fragment_local_login.xml`, `button_local_authentication`, `MOJANG_LOGIN_TODO`/`ELYBY_LOGIN_TODO` listeners, and `DownloadUtils.pingInjectorUrl`.

---

## [v4.30](https://github.com/PolskieWin/libre-launcher/releases/tag/v4.30) — 2026-12-25

### Added
- **Native Rust Controls Schema & Converters (`liblibre_controls.so`)**: Added pure-`std` Rust controls layout schema with Pojav and Zalith layout converters, JNI/Java bindings (`LibreControls`, `LayoutConverter`), and 35 offline unit tests.
- **Hold-to-Lock Draggable Menu Button (`DrawerPullButton`)**: Replaced the fixed cogwheel with a `44dp × 44dp` draggable Material 3 Expressive menu button; tap opens the menu, drag repositions with normalized persisted coordinates, and hold (~500 ms) toggles drag Locked/Unlocked with haptic feedback, a padlock badge + primary border indicator, and a toast (`"Menu button locked"` / `"Menu button unlocked"`).
- **Material 3 Expressive Sliders (`M3ExpressiveSlider`)**: Unified custom M3 Expressive slider styling across launcher settings and control editor seekbars.
- **Upgraded Built-in File Explorer**: Defaulted to a clean single-column list layout with a 4-item toolbar, overflow menu, item count pluralization, and file management actions.
- **LibreGL Backend Option & Force Backend Toggle**: Added the experimental LibreGL fast-path backend inside LibreMobile alongside Mesa Zink Kopper and MobileGlues, plus a Force Backend override toggle.
- **Home-Screen Widgets**: Reworked Quick Launch and Time Played widgets with tonal cards, pill badges, and live theme sync.

### Fixed
- **Touch Click Offset (~5 cm) on LibreGL & LibreMobile (Normal + Alternate Surface)**: Fixed `glfw/src/android_window.c` failing to recreate the `EGLSurface` on resize (`surfaceUpdated`), never querying authoritative `eglQuerySurface(EGL_WIDTH / EGL_HEIGHT)` dimensions, and dropping window/framebuffer size callbacks registered after `glfwMakeContextCurrent()`. Fixed `FLAG_MOUSE_POS`/`FLAG_APP_FOCUS` bit-shift typo, added `GLFW.nativeGetWindowSizePacked()` for lock-free live size sync in `GameView`, clamped cursor before dispatching UI updates in `Platform.sendCursorPosition()`, stopped double-scaling in `SurfaceViewSurfaceProvider` / `TextureViewSurfaceProvider`, and guarded `GameView.realStart()` against writing `0×0` to `options.txt`.
- **Control Editor Properties Drawer & Stray Handles**: Added a docked `DELETE` / `CLONE` / `+ SUB` action bar inside the side drawer header (`SideDialogView` / `EditControlSideDialog`), enabled full-height scrolling with comfortable padding and `clipChildren`/`clipToPadding="false"`, replaced hardcoded `@dimen/_134sdp` width with weighted ConstraintLayout chains, enlarged seekbars to `44dp` to prevent thumb clipping, hid duplicate floating `ActionRow` pills and stray `ControlHandleView` handles on deselection/removal, clamped resize handles to screen bounds with minimum size enforcement, and fixed the Y-clamp bug in `ControlInterface.injectTouchEventBehavior()`.
- **3D Skin & Cape Preview (`PlayerPreviewView`)**: Restored the crisp native-resolution hardware-Canvas previewer (`setPolyToPoly` + unfiltered `Canvas.drawBitmap`), reverting the low-resolution software Z-buffer that looked blurry and pixelated.
- **Compile & Package Fixes**: Restored `PrebootScanner` missing brace and dialog helpers, fixed Java 8 compatibility in `MrpackExporter`, and added missing `JsonParser` import in `CurseforgeApi`.

---

## [v4.20](https://github.com/PolskieWin/libre-launcher/releases/tag/v4.20) — 2026-12-20

### Added
- **Per-Instance Resolution Settings**: Added Resolution preset selector (`Global Default`, `1280×960 Stretch`, `1440×900`, `1280×720`, `960×540`, `854×480`, and `Custom W×H`) directly in the Instance Editor, persisted per instance and applied automatically on launch.
- **Native OpenSL ES / AAudio Internal Audio Tee + Optional Android Built-in Audio**: Uses an in-process ELF GOT hook on `libopenal.so` (`audio_tee.c` + `NativeAudioTee.kt`) by default so recording needs zero screenshare prompt and zero microphone (OpenAL Soft defaults to `ALSOFT_DRIVERS=opensl`). OpenSL may introduce slight audio delay, so the `Recorder` panel also includes an optional **Android Built-in** (`AudioPlaybackCapture`) button for fewer bugs and lower delay (requires the Android screenshare prompt on start).
- **Custom Recorder Resolution, FPS & Bitrate**: Added a **Recording Quality** section inside the unified `Recorder` panel supporting `Auto / 1080p / 720p / 480p / Custom W×H`, `30 / 60 / 90 / 120 FPS`, and `4M / 8M / 12M / 16M / 24M / Custom (1–50 Mbps)` with dynamic Replay Buffer RAM estimates and graceful encoder fallbacks.
- **Auto-Stop on Low Storage**: Monitors free storage every 2 seconds while recording (`<250 MB` auto-stops cleanly and finalizes the MP4 intact) and guards replay clip saves (`<150 MB`).
- **Upgraded Mod Conflict Checker (`PrebootScanner`)**: Detects explicit `breaks`/`conflicts`/Forge `type = "incompatible"`, wrong mod loader (`FABRIC`/`QUILT`/`FORGE`/`NEOFORGE`), conservative Minecraft version range mismatches (Fabric SemVer + Maven ranges + `26.x` calendar versions), corrupt/truncated JARs, expanded hard-conflict pairs (`sodium`/`embeddium`/`rubidium`/`xenon`, `iris`/`oculus`/`optifine`/`vulkanmod`, `phosphor`/`starlight`, `lithium`/`canary`/`radium`), and nested Forge/NeoForge `META-INF/jarjar/*.jar` manifests.
- **Bundled LibreMobile v4.30 Engine**: Added async single-file shader cache pre-warming (`MESA_DISK_CACHE_SINGLE_FILE=1`, `MESA_GLSL_CACHE_MAX_SIZE=512M`, `nice(10)` detached `pthread`), `CAP_AUTO_GLSL_PRECISION` single-pass `glShaderSource` rewriter (64-bit FNV-1a skip cache + 4 × 64 KB lock-free cell pool for `#extension` hoisting, GLSL ES fragment precision injection, and Mali `#version 130/140/150/330` normalization), expanded `compat/list.txt` (`sodium`, `embeddium`, `immediatelyfast`, `entityculling`, `moreculling`, `distanthorizons`, `voxy` with `1G` shader cache override), and Mali/Immortalis TBDR `glFinish`→`glFlush` + `glInvalidateFramebuffer` default depth/stencil discard.

### Fixed
- **Dynamic Material 3 Warning Dialog**: Removed hardcoded Copper alert theme from `PrebootScanner.showWarningDialog` and added `[CONFLICT]` / `[ERROR]` labels with issue count.

---

## [v4.10](https://github.com/PolskieWin/libre-launcher/releases/tag/v4.10) — 2026-12-20

### Added
- **Internal Game Audio (AAC-LC) & Pure Game-Surface 60 FPS Recorder**: Captures internal Minecraft audio only (`AudioPlaybackCapture`, AAC-LC `audio/mp4a-latm`, 48 kHz stereo, 160 kbps — zero microphone) alongside pure `SurfaceView`/`TextureView` EGL14/GLES20 video into hardware `MediaCodec` (`video/avc`, 60 FPS / 8 Mbps with 30fps and 720p30 fallbacks), excluding touch controls, telemetry pill, toasts, and side drawer UI, muxed with shared monotonic presentation timestamps.
- **Off-Heap Rust Replay Buffer (`liblibre_replay.so`)**: Pre-allocated fixed circular video + audio ring buffer outside the JVM heap (zero GC pauses) with `15s / 30s / 60s` presets, strict keyframe-boundary GOP eviction, and timestamp-ordered A/V `MediaMuxer` draining to `Movies/LibreLauncher/replay_YYYYMMDD_HHMMSS.mp4`.
- **Rust Parallel Integrity Verifier (`liblibre_extractor.so`)**: Rayon-parallel SHA-1 / SHA-256 / SHA-512 batch file verifier wired into pre-download and post-download checks (with automatic Java fallback for offline source builds).
- **Rust Manifest Parser (`liblibre_extractor.so`)**: Strict Zip-Slip-safe `serde`/`serde_json` parser for Modrinth `.mrpack` (`modrinth.index.json`), CurseForge (`manifest.json`), and Minecraft `version.json` metadata.

### Changed
- **Unified `Recorder` Panel**: Renamed the side drawer entry to `Recorder` opening a single Material 3 panel containing Normal Recording (Start/Stop) and Replay Buffer (ON/OFF toggle, `15s`/`30s`/`60s` picker, RAM estimate, `Save Clip`); removed the standalone Replay Buffer card from the drawer.
- **Clean Static Telemetry Pill**: Removed the `AFK` button, `WARN`/`HIGH` labels, and recorder color changes from the top-left overlay so it stays a clean static `FPS | 1% | RAM MB | RAM %` readout.
- **3-APK CI Build Pipeline**: Fixed GitHub Actions & Gradle to build only the 3 release APKs (`stripped`, `full`, `noruntime`) with `arm64-v8a` / `armeabi-v7a` ABI filtering and minimal Rust binaries (`opt-level = "z"`, `lto = true`, stripped).

### Fixed
- **Live Stretch Resolution Recording**: Full-viewport encoder quad (`glViewport(0, 0, encW, encH)` with full-screen UVs) dynamically bakes Stretch Resolution toggles cleanly into the MP4 without restarting `MediaCodec` or `MediaMuxer`.
- **Material 3 Telemetry & AFK Theme Sync**: Replaced hardcoded Copper colors in `TelemetryOverlayView` and `HibernateAfkManager` with dynamic `ThemeColors` roles matching Copper, Amethyst, Basalt, Lapis, Material You Dynamic Color, and custom hue palettes in light and dark modes.
- **Minecraft 26.4.1 LWJGL & Java 25 FFM Launch Fix**: Excluded desktop `natives-linux` (x64) LWJGL JARs on Android arm64, mapped and extracted Android arm64 LWJGL 3.4.3 natives, guaranteed writable `SharedLibraryExtractPath` / `jna.tmpdir` / `netty_work` directories, and promoted `libmojort.so` with `RTLD_GLOBAL` for Java 25 FFM OSHI symbols.
- **Clean Recording UX**: Removed the `"Recording started (60 FPS)"` toast overlay while recording/buffering is active and registered `MediaProjection.Callback` for safe Android 14+ teardown.

---

## [v4.00](https://github.com/PolskieWin/libre-launcher/releases/tag/v4.00) — 2026-12-20

### Added
- **Rust Multi-Threaded Downloader (`liblibre_downloader.so`)**: Built a native Tokio + Reqwest + Rustls keep-alive HTTP/2 pool with streaming SHA-1 verification and atomic `.part` renames (up to 3.5x–5x faster asset & library downloads, with automatic Java fallback for offline source builds).
- **Rust Parallel Archive Extractor (`liblibre_extractor.so`)**: Built a native Rayon + zip extractor with strict Zip-Slip, symlink, and 2 GiB zip-bomb protection for `.mrpack` and `.librepack` archives.
- **Live Custom Resolution & Stretch**: Instant in-game resolution presets (Native, 1280×960 Stretch, 1440×900, 960×540, 854×480, Custom W×H) saved per profile with accurate stretched touch coordinate mapping.
- **Zero-Watermark 60 FPS Video Recorder**: Hardware MediaProjection + MediaCodec (AVC, 60 FPS / 8 Mbps) screen recording saving directly to `Movies/LibreLauncher/` via Android MediaStore.
- **Uncapped Minecraft F3 Telemetry**: Native swap-buffer hooks across `glfwSwapBuffers`, `SDL_GL_SwapWindow`, `eglSwapBuffers`, and `vkQueuePresentKHR` with `glfwSwapInterval(0)` override for true uncapped F3 FPS and 1% low readouts.
- **Basalt & Lapis Material 3 Themes**: Two new curated light/dark Material 3 theme overlays alongside Obsidian, Emerald, Amethyst, and Redstone.
- **Auto GPU Detection (`GpuRendererPicker`)**: Automatically detects MediaTek/Mali, Exynos/Xclipse, and PowerVR GPUs and defaults them cleanly to OpenLTW instead of Adreno-oriented defaults.
- **Updated Bundled Renderers**: Upgraded MobileGlues to **v2.0.1.1**, bundled latest OpenLTW, Mesa 26.3 / Zink / Turnip + Khronos Timeline Semaphore layer, ANGLE, SFPEW, and **LibreMobile v4.00** tuned for both MediaTek (Mali/Immortalis) and Snapdragon (Adreno) with 1+3+4 / 2+6 / 4+4 big+prime core affinity, debounced ADPF render-thread handoff, `RLIMIT_NOFILE` + allocator arena tuning, and `MESA_DISK_CACHE_SINGLE_FILE=1`.

### Fixed
- **Minecraft 26.4.1 JNA 404 Fix**: Strips `-mojang` on Maven Central `.aar` native URLs (`jna-5.19.1.aar`) while keeping Mojang `.jar` artifacts untouched.
- **Stripped APK LTW Swap & Profile Migration**: Replaced legacy GL4ES and SFPEW in `stripped` builds with OpenLTW and automatically migrated v3.90 `gl4es` profiles cleanly.
- **Native EGL Loader Null-Check Guard**: Verifies plugin EGL entrypoints before handoff and falls back safely to LTW instead of crashing with SIGSEGV `pc=0x0`.
- **Libre Optimized Modpack Refresh**: Updated `modpacks/libre-optimized` to Minecraft 26.3 Fabric with `export_curseforge.py`, `upload_modrinth.py`, and pre-tuned `immediatelyfast.json` / `modernfix-mixins.properties`.

---

## [v3.90](https://github.com/PolskieWin/libre-launcher/releases/tag/v3.90) — 2026-12-13

### Added
- **Added 32 pixel-art icons** (monochrome `?attr/colorOnSurface` vector drawables matching LibreLauncher's `ic_px_*` set):
  - **Home**: Pixel-art Discord (`ic_px_discord`) and dropdown chevron (`ic_px_spinner_arrow`, plus pixel-aligned `spinner_arrow.xml`).
  - **Video Settings**: Pixel-art MobileGlues renderer (`ic_px_mg_renderer`, replacing the 92 KB non-pixel `ic_mg_renderer.png`), Sustained Performance, Alternate Surface, Force 120Hz / High Refresh Rate, Performance Telemetry Overlay, Vulkan Driver, Force VSync, Use ANGLE (`ic_px_mg_angle`), and System ANGLE.
  - **Experimental Settings**: Shader Dumping, Big Core Affinity, Disable CurseForge, CurseForge API Key, Freedreno System Memory, and UBWC Workaround.
  - **MobileGlues MultiDraw Exceptions**: Dedicated icons for all 5 `glMultiDraw*` entries (`glMultiDrawArrays`, `glMultiDrawElements`, `glMultiDrawElementsBaseVertex`, `glMultiDrawArraysIndirect`, `glMultiDrawElementsIndirect`).
  - **Controls Settings**: Buttons Transparency, Gyroscope + 5 Gyro sub-settings (Sensitivity, Sample Rate, Smoothing, Invert X, Invert Y), Controller Key Bindings, Reset Controller Mapping, Joystick Deadzone, and Keyboard Panning.

---

## [v3.80](https://github.com/PolskieWin/libre-launcher/releases/tag/v3.80) — 2026-12-13

### Added
- **LibreMobile Layers of Compatibility**:
  - **Layer 1 (Pure C++ Capability Bitmask)**: Added `libremobile_caps.h` atomic `uint64_t` flags (`CAP_EXT_COMPUTE_EMULATION` TBDR memory barriers, `CAP_FBO_BLIT_MULTISAMPLE_FALLBACK` split/nearest multisample resolves, `CAP_IMMEDIATE_MODE_LINE_SMOOTH` range-clamped line widths, `CAP_POLYGON_OFFSET_FIX` mobile depth-bias guard, `CAP_FORCE_CORE_PROFILE_330`, `CAP_IGNORE_UNSUPPORTED_DSA`).
  - **Layer 2 (Declarative `compat/list.txt` Engine)**: Added bundled `assets/compat/list.txt` and `LibreMobileCompatibilityManager.kt` (`MOD_ID`, `FILENAME`, `SYS_PROP` matching for Fabric, Quilt, Forge, and NeoForge) with strict graphics env-key allowlisting and optional privacy-safe OTA sync from `https://polskiewin.github.io/compat/list.txt`.
  - **Layer 3 (W^X-Safe Non-Graphics `PATH` Shim)**: Added exec-allowed native/FFmpeg plugin `PATH` prepending for recording mods and desktop AWT stub flagging.
  - **Dual OpenGL & Native Vulkan F3 Branding**: Thread-safe `LibreMobile-3.80 (<backend>)` OpenGL `glGetString` branding and `vkGetPhysicalDeviceProperties`/`2` Vulkan `LibreMobile-3.80 | <device>` branding.
- **Sodium 0.6.x–0.9.x Promoted to Beta**: Promoted from Experimental to **Beta** on Adreno / Snapdragon Turnip (Iris shaderpacks remain Experimental).
- **Material 3 Amethyst Theme**: Added new Amethyst light/dark theme overlay alongside Copper, plus new pixel icons for cache and LibrePack settings.
- **MobileGlues v2.0.1**: Upgraded bundled MobileGlues library (`libmobileglues.so`) to v2.0.1 across all release flavors (including `stripped`).

### Fixed
- **Renderer & Launch**: Refreshed renderer state after compatibility auto-switches, restricted stripped-mode modern fallbacks, added LibreMobile preference to non-stripped Sodium fallback, fixed missing classpath entries still being passed to JVM, guarded null version metadata, and reported live `BuildConfig.VERSION_NAME` as `launcher_version`.
- **LibrePack (`.librepack`) Security & Reliability**: Atomic temp-file exports, symlink cycle/escape protection, canonical Zip-Slip and metadata overwrite checks, failed-import rollback, zip-bomb size caps, concurrent tap guard, and live instance selector summary updates.
- **Pre-Boot Mod Scanner**: Respected optional/incompatible Forge & NeoForge TOML dependencies (`mandatory = false`, `type = "optional"`), fixed Quilt version reading from `quilt_loader`, fixed native C JSON bounds/escaping, and hardened Rust Deflate EOF decoding and manifest size caps.
- **JNI, Rust & Android Fixes**: Fixed mutex races and `extern "C" JNI_OnLoad` in `mobileglues_info_getter.cpp`, fixed self-interposition fallback in `libremobile.cpp`, eliminated 10-second `AThermalManager` and `dlopen` leaks in C/Rust telemetry, switched Rust RSS math to live `getpagesize()` for Android 15+ 16 KB page devices, fixed Android 6–12 microphone permission visibility, and stopped `noruntime` builds from wiping Caciocavallo assets.
- **CI & F-Droid Alignment**: Fixed GitHub Actions Rust `libre_controls` build, Mesa/Turnip/GL4ES AAR packaging, and versioned APK collection (`27.5 MB` Lite, `27.3 MB` No-Runtime, `97.2 MB` Full); synced static `versionCode 380`, `arm64-v8a` `noruntime`, NDK API 23 Rust linking, `LGPL-3.0-only`, and `bump.sh` F-Droid sync.

---

## [v3.70](https://github.com/PolskieWin/libre-launcher/releases/tag/v3.70) — 2026-11-21
- Upgraded pre-launch mod compatibility scanner to proper JSON parsing (`org.json.JSONObject`).
- Fixed dependency resolution to extract keys and separate version ranges cleanly.
- Added nested JAR scanning (`META-INF/jars/`) to detect bundled Fabric API submodules.
- Excluded built-in runtime dependencies (`fabricloader`, `minecraft`, `java`, `fabric-api-base`, `modmenu`).

---

## [v3.60](https://github.com/PolskieWin/libre-launcher/releases/tag/v3.60) — 2026-11-21
- Added official website link (`https://polskiewin.github.io`) in About preferences.
- Hardened JNI telemetry, AFK, and touch-controls mutex concurrency and bounds checking.
- Improved LibreMobile driver manager and Turnip auto-selection.
- Streamlined `.librepack` exports by excluding transient folders (`saves`, `logs`, `crash-reports`).

---

## [v3.50](https://github.com/PolskieWin/libre-launcher/releases/tag/v3.50) — 2026-11-21
- Full Minecraft 26.3+ modloader parity: Fabric, Quilt (SemVer fix), Forge, and NeoForge.
- Fixed multi-touch and coordinate mapping with Alternate Surface Rendering on and off.
- Native Rust controls (`libre_controls`) and zero-overhead telemetry (~31 MB stripped build).
- Built-in Adreno Turnip driver manager and native `.librepack` instance archiving.

---

## [v3.00](https://github.com/PolskieWin/libre-launcher/releases/tag/v3.00) — 2026-11-20
- Compiled `libshaderc` 100% from source via CMake with full symbol export and hardened active linker namespace `dlsym` resolution.
- Minecraft 26.4 snapshot support with LWJGL 3.4.3 and Java 25 FFM compatibility.
- Expanded Snapdragon Turnip support for mid-range Snapdragon 6 Gen 1/3/4, 6s Gen 4, and 7-series SoCs alongside Adreno 7xx/8xx profiles.

---

## [v2.90](https://github.com/PolskieWin/libre-launcher/releases/tag/v2.90) — 2026-11-20
- Compiled real `libshaderc` from Android NDK sources with valid SPIR-V bytecode generation.
- Integrated SPIRV-Cross reflection and hardened Microsoft entitlement verification.

---

## [v2.83](https://github.com/PolskieWin/libre-launcher/releases/tag/v2.83) — 2026-11-20
- Built `shaderc`, `spvc`, and `vma` from source for LWJGL 3.4.3 and Minecraft 26.3+.
- Fixed `java.library.path` directory validation and enforced `debuggable false` on release builds.

---

## [v2.82](https://github.com/PolskieWin/libre-launcher/releases/tag/v2.82) — 2026-11-20
- Fixed Minecraft 26.3 and LWJGL 3.4.3 library search path and `libshaderc.so` resolution on Android 16.

---

## [v2.81](https://github.com/PolskieWin/libre-launcher/releases/tag/v2.81) — 2026-11-20
- Removed in-app APK self-updater for F-Droid compliance and streamlined `noruntime` build variant for source compilation.
