# Libre Optimized — Android Minecraft: Java Edition FPS Modpack

**Libre Optimized** is a lean, zero-bloat Fabric optimization modpack engineered specifically for **Minecraft: Java Edition on Android** (built for **[Libre Launcher](https://polskiewin.github.io/)** and compatible with PojavLauncher, MojoLauncher, and Zalith).

Unlike desktop modpacks that bundle x86-only native libraries or aggressive thread pools that thermally throttle phones, **Libre Optimized** ships 15 pure-Java ARM64-safe performance mods with mobile-tuned configs.

---

## Build the `.mrpack` (100% Reproducible, Stdlib Python 3)

```bash
cd modpacks/libre-optimized
python3 build_mrpack.py
```

Outputs:
- `modrinth.index.json` — verified Modrinth index (SHA-1, SHA-512, file sizes, CDN URLs, Fabric Loader version)
- `dist/Libre-Optimized-1.0.0-mc1.21.4.mrpack` — upload-ready Modrinth `.mrpack` archive

---

## Included Mods (MC 1.21.4 &bull; Fabric)

| Mod | Role on Android |
|---|---|
| **Sodium** | Core chunk &amp; OpenGL/Vulkan rendering speedup (Beta on Adreno Turnip &amp; MobileGlues v2.0.1) |
| **Lithium** | Faster game ticks, mob AI, and physics with lower CPU heat |
| **FerriteCore** | Cuts JVM RAM usage dramatically on 4–8 GB Android phones |
| **ImmediatelyFast** | Batches HUD, text, and entity draw calls (big mobile GPU bottleneck fix) |
| **Entity Culling** | Skips rendering mobs &amp; block entities behind walls |
| **More Culling** | Skips hidden block/leaf/item-frame faces |
| **Dynamic FPS** | Drops idle/background FPS to protect phone battery &amp; thermals |
| **Krypton** | Faster Netty networking for multiplayer servers |
| **BadOptimizations** | Removes unnecessary sky/lightmap/tick overhead |
| **Reese's Sodium Options** | Scrollable video settings UI suited for phone screens |
| **Sodium Extra** | Granular particle &amp; animation toggles for low-end SoCs |
| **Mod Menu** + **Cloth Config** + **Text Placeholder API** + **Fabric API** | Zero-missing-dependency config &amp; loader base |

---

## Publishing to Modrinth

1. Run `python3 build_mrpack.py` to build `dist/Libre-Optimized-1.0.0-mc1.21.4.mrpack`.
2. Create a new **Modpack** project on [Modrinth](https://modrinth.com/dashboard/projects).
3. Copy the title, summary, categories, tags, and description verbatim from [MODRINTH_DESCRIPTION.md](MODRINTH_DESCRIPTION.md).
4. Upload `dist/Libre-Optimized-1.0.0-mc1.21.4.mrpack` as version `1.0.0` for Minecraft `1.21.4` (`Fabric`).
