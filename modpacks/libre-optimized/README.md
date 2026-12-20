# Libre Optimized for Libre Launcher (MC 1.21.11–26.3)

**Libre Optimized for Libre Launcher** (`v2.0.0` &bull; Fabric &bull; Minecraft `1.21.11`, `26.1`, `26.1.1`, `26.1.2`, `26.2`, `26.3`) is a lean 12-mod performance pack engineered around **LibreMobile's native C++ engine** while avoiding mods that regress FPS on **MobileGlues** and other Android renderers.

---

## Build All 6 `.mrpack` Releases (`1.21.11`–`26.3`)

```bash
cd modpacks/libre-optimized
python3 build_mrpack.py --all
```

Builds 6 verified archives in `dist/`:
- `Libre-Optimized-for-Libre-Launcher-2.0.0-mc1.21.11.mrpack`
- `Libre-Optimized-for-Libre-Launcher-2.0.0-mc26.1.mrpack`
- `Libre-Optimized-for-Libre-Launcher-2.0.0-mc26.1.1.mrpack`
- `Libre-Optimized-for-Libre-Launcher-2.0.0-mc26.1.2.mrpack`
- `Libre-Optimized-for-Libre-Launcher-2.0.0-mc26.2.mrpack`
- `Libre-Optimized-for-Libre-Launcher-2.0.0-mc26.3.mrpack`

---

## Included Mods (12 Pure-Java Mods &bull; MC 1.21.11–26.3 Fabric)

### Tier 1 — All 6 LibreMobile Native C++ Hooked Mods
| Mod | LibreMobile Native Hook Triggered |
|---|---|
| **Sodium** | Page-aligned `glBufferStorage`/`glBufferData`, Mali coherent-map fallback, MDI bridge, Prime-core pinning, `MESA_NO_ERROR=1` |
| **Lithium** | `apply_lithium_thread_tuning()` pins tick/physics/AI threads onto Prime cores with 2s ADPF refresh |
| **FerriteCore** | `apply_ferritecore_memory_tuning()` sets `MALLOC_ARENA_MAX=2`, `RLIMIT_NOFILE=65536`, `M_DECAY_TIME=1`, `M_PURGE`, `MADV_HUGEPAGE` |
| **ImmediatelyFast** | `LIBRE_IMMEDIATELYFAST_FAST_VBO=1` + `guarded_glFinish` converts blocking `glFinish()` stalls into non-blocking `glFlush()` |
| **ModernFix (`modernfix-mvus`)** | Declares `mod_id: modernfix` -> triggers `apply_modernfix_memory_tuning()` Android LMK off-heap reclaim (`MADV_DONTNEED` + `M_PURGE`), dynamic resources, faster item rendering (`thread_priorities=false`) |
| **C2ME** | `LIBRE_C2ME_EFFICIENCY_AFFINITY=1` isolates `C2ME`/`WorldGen`/`ChunkIO`/`RegionFile` threads onto Efficiency cores |

### Tier 2 — Renderer-Safe Lighting &amp; Network
- **ScalableLux**: Multithreaded Starlight-derived lighting engine
- **Krypton**: Faster Netty networking for multiplayer servers

### Tier 3 — Minimal Loader &amp; Mobile UI
- **Fabric API**, **Reese's Sodium Options**, **Mod Menu**, **Text Placeholder API**

---

## Intentionally Excluded
- **Dynamic FPS, Entity Culling, Noisium, More Culling, BadOptimizations** (plus unused **Cloth Config**): removed to prevent FPS regressions on MobileGlues and other mobile renderers.
- **Sodium Extra**: triggers `FBO_BLIT_MULTISAMPLE_FALLBACK` in `compat/list.txt`, disabling `MESA_NO_ERROR=1`.
- **Enhanced Block Entities (EBE)**: no official `1.21.11`–`26.3` builds yet.
- **VulkanMod / Flashback / ReplayMod / Iris / Distant Horizons / Voxy / Exordium**: excluded from pure max-FPS base.

---

## Publishing to Modrinth &amp; CurseForge

### Modrinth (Automated API Upload)
1. Create project **Libre Optimized for Libre Launcher** on [Modrinth Dashboard](https://modrinth.com/dashboard/projects) using [MODRINTH_DESCRIPTION.md](MODRINTH_DESCRIPTION.md).
2. Create a Personal Access Token with `CREATE_VERSION` scope, then run:
   ```bash
   export MODRINTH_TOKEN="mrp_..."
   export MODRINTH_PROJECT_ID="<your_project_id>"
   python3 upload_modrinth.py
   ```

### CurseForge (Manifest Export + Upload)
1. CurseForge `.zip` modpacks require numeric CurseForge `projectID`/`fileID` pairs (queried via CurseForge API key).
2. Run:
   ```bash
   export CURSEFORGE_API_KEY="$2a$10$..."
   python3 export_curseforge.py --all
   ```
3. Upload the generated `dist/*-curseforge.zip` files to [CurseForge Authors Console](https://authors.curseforge.com/) using the description in [MODRINTH_DESCRIPTION.md](MODRINTH_DESCRIPTION.md).
