#!/usr/bin/env python3
"""Build verified Modrinth .mrpack archives for Libre Optimized for Libre Launcher.

Supports MC 1.21.11 through 26.3 (Fabric) using live Modrinth v2 and Fabric Meta APIs
with zero third-party Python dependencies.
"""

from __future__ import annotations

import argparse
import json
import pathlib
import sys
import urllib.parse
import urllib.request
import zipfile

PACK_NAME = "Libre Optimized for Libre Launcher"
PACK_VERSION = "2.0.0"
PACK_SUMMARY = (
    "Lean 12-mod Fabric FPS pack (1.21.11-26.3) engineered for Libre Launcher, "
    "LibreMobile, and MobileGlues on Android."
)
TARGET_MC_VERSIONS = ["1.21.11", "26.1", "26.1.1", "26.1.2", "26.2", "26.3"]
DEFAULT_MC_VERSION = "26.3"
USER_AGENT = "PolskieWin/libre-optimized-builder/2.0 (+https://polskiewin.github.io/)"

# Engineered directly against LibreMobile's C++ hooks (mod_inspector.cpp,
# perf_memory_tuning.cpp, sodium_gl_bridge.cpp, compat/list.txt) while avoiding
# MobileGlues FPS regressions:
# - All 6 LibreMobile C++ native-hooked mods: sodium, lithium, ferrite-core,
#   immediatelyfast, modernfix-mvus (mod_id: modernfix), c2me-fabric
# - Excludes sodium-extra (disables MESA_NO_ERROR=1 via FBO_BLIT_MULTISAMPLE_FALLBACK)
# - Excludes dynamic-fps, entityculling, noisium, moreculling, badoptimizations
#   (can hurt FPS on MobileGlues and other mobile renderers)
MOD_SLUGS = [
    # Tier 1: 6 LibreMobile C++ native-hooked performance mods
    "sodium",
    "lithium",
    "ferrite-core",
    "immediatelyfast",
    "modernfix-mvus",
    "c2me-fabric",
    # Tier 2: Renderer-safe lighting & network boosts
    "scalablelux",
    "krypton",
    # Tier 3: Minimal loader & mobile-friendly config base
    "fabric-api",
    "reeses-sodium-options",
    "modmenu",
    "placeholder-api",
]


def fetch_json(url: str):
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=20) as resp:
        return json.loads(resp.read().decode("utf-8"))


def get_fabric_loader_version(mc_version: str) -> str:
    url = f"https://meta.fabricmc.net/v2/versions/loader/{urllib.parse.quote(mc_version)}"
    loaders = fetch_json(url)
    for entry in loaders:
        if entry.get("loader", {}).get("stable"):
            return entry["loader"]["version"]
    return loaders[0]["loader"]["version"]


def resolve_mod(slug: str, mc_version: str) -> tuple[dict, dict]:
    query = urllib.parse.urlencode(
        {
            "loaders": json.dumps(["fabric"]),
            "game_versions": json.dumps([mc_version]),
        }
    )
    versions = fetch_json(f"https://api.modrinth.com/v2/project/{slug}/version?{query}")
    if not versions:
        raise RuntimeError(f"No Fabric {mc_version} build found on Modrinth for '{slug}'")
    # Prefer release > beta > alpha.
    for vtype in ("release", "beta", "alpha"):
        match = next((v for v in versions if v.get("version_type") == vtype), None)
        if match is not None:
            chosen = match
            break
    else:
        chosen = versions[0]
    primary_file = next(
        (f for f in chosen["files"] if f.get("primary")),
        chosen["files"][0],
    )
    return chosen, primary_file


def build_pack(mc_version: str, pack_version: str, out_dir: pathlib.Path, write_root_index: bool) -> pathlib.Path:
    root = pathlib.Path(__file__).resolve().parent
    loader_version = get_fabric_loader_version(mc_version)
    print(f"\n=== MC {mc_version} (Fabric Loader {loader_version}) ===")

    files_index = []
    resolved_project_ids = set()
    required_deps = []

    for slug in MOD_SLUGS:
        ver, primary = resolve_mod(slug, mc_version)
        resolved_project_ids.add(ver["project_id"])
        for dep in ver.get("dependencies", []):
            if dep.get("dependency_type") == "required" and dep.get("project_id"):
                required_deps.append((slug, dep["project_id"]))

        files_index.append(
            {
                "path": f"mods/{primary['filename']}",
                "hashes": {
                    "sha1": primary["hashes"]["sha1"],
                    "sha512": primary["hashes"]["sha512"],
                },
                "env": {
                    "client": "required",
                    "server": "unsupported",
                },
                "downloads": [primary["url"]],
                "fileSize": primary["size"],
            }
        )
        print(f"  + {slug:22s} [{ver['version_type'][0]}] {ver['version_number']:26s} -> {primary['filename']}")

    missing = [
        (slug, pid)
        for slug, pid in required_deps
        if pid not in resolved_project_ids
    ]
    if missing:
        raise RuntimeError(f"Unresolved required dependencies for MC {mc_version}: {missing}")

    index_payload = {
        "formatVersion": 1,
        "game": "minecraft",
        "versionId": f"{pack_version}+mc{mc_version}",
        "name": PACK_NAME,
        "summary": PACK_SUMMARY,
        "files": files_index,
        "dependencies": {
            "minecraft": mc_version,
            "fabric-loader": loader_version,
        },
    }

    index_json = json.dumps(index_payload, indent=2) + "\n"
    if write_root_index:
        (root / "modrinth.index.json").write_text(index_json, encoding="utf-8")

    out_dir.mkdir(parents=True, exist_ok=True)
    mrpack_path = out_dir / f"Libre-Optimized-for-Libre-Launcher-{pack_version}-mc{mc_version}.mrpack"

    overrides_dir = root / "overrides"
    with zipfile.ZipFile(mrpack_path, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
        zf.writestr("modrinth.index.json", index_json)
        if overrides_dir.is_dir():
            for file_path in sorted(overrides_dir.rglob("*")):
                if file_path.is_file():
                    arcname = file_path.relative_to(root).as_posix()
                    zf.write(file_path, arcname)

    total_mb = sum(f["fileSize"] for f in files_index) / (1024 * 1024)
    print(f"  => Built {mrpack_path.name} ({mrpack_path.stat().st_size} B archive, {total_mb:.2f} MB mods)")
    return mrpack_path


def main() -> int:
    parser = argparse.ArgumentParser(description="Build Libre Optimized for Libre Launcher .mrpack files")
    parser.add_argument("--mc", default=DEFAULT_MC_VERSION, help=f"Single Minecraft version (default: {DEFAULT_MC_VERSION})")
    parser.add_argument("--all", action="store_true", help=f"Build all target versions ({', '.join(TARGET_MC_VERSIONS)})")
    parser.add_argument("--version", default=PACK_VERSION, help=f"Modpack version (default: {PACK_VERSION})")
    args = parser.parse_args()

    out_dir = pathlib.Path(__file__).resolve().parent / "dist"
    versions = TARGET_MC_VERSIONS if args.all else [args.mc]
    for mc in versions:
        build_pack(mc, args.version, out_dir, write_root_index=(mc == versions[-1]))
    return 0


if __name__ == "__main__":
    sys.exit(main())
