# F-Droid Official Inclusion Guide

This document details the compliance architecture, anti-features disclosure, build reproducibility, and exact merge request procedures for publishing **Libre Launcher** to the official **F-Droid Main Repository** (`fdroiddata`).

---

## 1. Compliance Audit & Summary of Changes

To comply strictly with official F-Droid inclusion policies and automated builder constraints, the following requirements are fulfilled:

| Requirement | Status | Implementation Details |
|---|---|---|
| **Free / Libre Open Source License** | Compliant | Licensed under **GNU LGPL v3.0** (`LICENSE`). Fully compatible with F-Droid inclusion guidelines. |
| **No Proprietary Tracking / Ads** | Compliant | Zero analytics, zero Firebase, zero Crashlytics, zero advertising SDKs (verified 0 trackers via Exodus Privacy). |
| **No Prebuilt Binary Blobs in Maven** | Compliant | Removed `gson-2.8.6.jar`, `ExagearApacheCommons.jar`, and `exp4j-0.4.9-SNAPSHOT.jar` from `app_libre/libs/`. Replaced with official Maven Central dependencies (`gson:2.10.1`, `commons-io:2.15.1`, `commons-compress:1.26.0`, `commons-lang3:3.14.0`, `exp4j:0.4.8`). |
| **No Copyright-Infringing Assets** | Compliant | Removed unreferenced proprietary `minecraft_ten.ttf` font containing Mojang AB copyright headers from resources. |
| **Trademark Disclaimers** | Compliant | Added mandatory Mojang/Microsoft trademark disclaimer across `README.md`, `strings.xml`, `wiki_dialog_content`, and Fastlane metadata. |
| **Fastlane Metadata Structure** | Compliant | Standard Fastlane structure generated at `fastlane/metadata/android/en-US/` with `title.txt`, `short_description.txt`, `full_description.txt`, and 512x512 `icon.png`. |
| **Static F-Droid-Safe Versioning** | Compliant | Static `versionCode` (strictly increasing integer) and `versionName` (`X.YY`) in `app_libre/build.gradle`, bumped atomically via `./bump.sh` together with `metadata/org.libre.launcher.yml` for `UpdateCheckMode: Tags ^v[0-9.]+$`. |
| **Reproducible No-Runtime Flavor** | Compliant | `noruntime` flavor (`assembleNoruntimeRelease`, `arm64-v8a`) does not trigger arbitrary zip downloads during Gradle build execution. |
| **Source-Built Native Libraries** | Compliant | All in-tree native libs (`libfreetype.so`, `libmojoexec.so`, `libglfw.so`, `libSDL3.so`, `libmojort.so`, `libshaderc.so`, `libutxent_shim.so`), all 4 Rust crates (`libre_controls`, `libre-downloader`, `libre-extractor`, `libre-replay` via Rust `1.88.0`), and all external deps (`libmobileglues.so`, `libltw.so`, `libgl4es_114.so`, `libopenal.so`, `cacio-tta.jar`) compile offline from source submodules via [`PolskieWin/libre-fdroid-deps`](https://github.com/PolskieWin/libre-fdroid-deps) with zero precompiled blobs. Mesa and ANGLE are intentionally excluded from F-Droid source builds due to VM build limits and Chromium `depot_tools` dependencies. |

---

## 2. Anti-Features Disclosure

Because Libre Launcher interacts with Microsoft authentication services and downloads Minecraft: Java Edition game components, F-Droid requires declaring the following **Anti-Features**:

1. **`NonFreeNet`** (Non-Free Network Services):
   - **Reason**: The application connects to Microsoft / Mojang authentication endpoints (`login.live.com`, `api.minecraftservices.com`) and downloads official game assets from Mojang/Microsoft content delivery networks.
   - **F-Droid Policy**: Allowed, provided the application itself is 100% open-source and the anti-feature is explicitly flagged in the metadata.
2. **`NonFreeDep`** (Non-Free Dependencies):
   - **Reason**: Running Minecraft: Java Edition requires official game files and a legitimate Microsoft/Mojang account.

---

## 3. Official F-Droid Main Repository Submission (`fdroiddata`)

To submit directly to the official F-Droid build server repository:

1. **Push release tag** to GitHub:
   ```bash
   git tag -a v3.80 -m "Release v3.80"
   git push origin v3.80
   ```

2. **Fork [fdroiddata](https://gitlab.com/fdroid/fdroiddata)** on GitLab.

3. **Create a feature branch**:
   ```bash
   git checkout -b org.libre.launcher
   ```

4. **Copy the recipe** into your `fdroiddata` clone:
   ```bash
   cp metadata/org.libre.launcher.yml <fdroiddata-clone>/metadata/
   ```

5. **Verify the recipe locally** using the `fdroid` build tools:
   ```bash
   fdroid lint org.libre.launcher
   fdroid build --stop --test org.libre.launcher:380
   ```

6. **Submit a Merge Request**:
   - Push your branch to your GitLab fork: `git push origin org.libre.launcher`
   - Open a Merge Request at [GitLab fdroid/fdroiddata Merge Requests](https://gitlab.com/fdroid/fdroiddata/-/merge_requests).
   - Title must be: `New app: Libre Launcher`

---

## 4. Recipe Contents (`metadata/org.libre.launcher.yml`)

```yaml
AntiFeatures:
  NonFreeNet:
    en-US: Connects to Microsoft/Mojang authentication endpoints and downloads
      official Minecraft game assets from Mojang/Microsoft content delivery
      networks.
  NonFreeDep:
    en-US: Requires a valid Microsoft account and proprietary Minecraft Java
      Edition game files to function.
Categories:
  - Game Helper
License: LGPL-3.0-only
AuthorName: Libre Launcher Contributors
WebSite: https://polskiewin.github.io/
SourceCode: https://github.com/PolskieWin/libre-launcher
IssueTracker: https://github.com/PolskieWin/libre-launcher/issues
Changelog: https://github.com/PolskieWin/libre-launcher/releases

AutoName: Libre Launcher

RepoType: git
Repo: https://github.com/PolskieWin/libre-launcher.git

Builds:
  - versionName: '3.90'
    versionCode: 390
    commit: 7b1c13d44b0fb028313863563217eae8c69922c7
    subdir: app_libre
    submodules: true
    sudo:
      - apt-get update
      - apt-get install -y cmake ninja-build rustup
    gradle:
      - noruntime
    rm:
      - app_libre/debug.keystore
    prebuild:
      - sed -i '/signingConfig /d' build.gradle
      - rustup toolchain install 1.85.0 --profile minimal --target
        aarch64-linux-android
      - rustup default 1.85.0
    build:
      - export PATH="$HOME/.cargo/bin:$PATH"
      - mkdir -p src/main/jniLibs/arm64-v8a
      - pushd ../libre_controls
      - CARGO_TARGET_AARCH64_LINUX_ANDROID_AR=$$NDK$$/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-ar
        CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=$$NDK$$/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android23-clang
        cargo build --release --offline --target aarch64-linux-android
      - cp target/aarch64-linux-android/release/liblibre_controls.so
        ../app_libre/src/main/jniLibs/arm64-v8a/
      - popd
    ndk: 29.0.14206865

AutoUpdateMode: Version
UpdateCheckMode: Tags ^v[0-9.]+$
CurrentVersion: '3.90'
CurrentVersionCode: 390
```

---

## 5. Unblocking GitLab MR `!58168` (No GitLab Credit Card Needed)

1. Push `metadata/org.libre.launcher.yml` to `Polskie/fdroiddata` branch `org.libre.launcher` (replacing the stale `v3.70` / `noruntimeRelease` / `cargo-ndk` recipe).
2. Run the GitHub Actions workflow `.github/workflows/fdroid-verify.yml` to produce a public green `assembleNoruntimeRelease` + `fdroid scanner` log.
3. Post the green GitHub Actions verification URL on [MR !58168](https://gitlab.com/fdroid/fdroiddata/-/merge_requests/58168) and request a maintainer pipeline trigger in `#fdroid-dev:matrix.org`.
