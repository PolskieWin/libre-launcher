#!/usr/bin/env python3
"""Build CurseForge modpack .zip archives (manifest.json + overrides/) for MC 1.21.11-26.3.

Requires CURSEFORGE_API_KEY (CurseForge Eternal Core API key) to resolve numeric
projectID and fileID pairs. Upload the resulting dist/*-curseforge.zip archives
in the CurseForge Authors Console (https://authors.curseforge.com/).
"""

from __future__ import annotations

import argparse
import json
import os
import pathlib
import sys
import urllib.parse
import urllib.request
import zipfile

from build_mrpack import PACK_NAME, PACK_VERSION, TARGET_MC_VERSIONS, get_fabric_loader_version

CF_API = "https://api.curseforge.com/v1"
CF_GAME_ID = 432  # Minecraft
CF_CLASS_MODS = 6
CF_LOADER_FABRIC = 4
USER_AGENT = "PolskieWin/libre-optimized-cf-exporter/2.0 (+https://polskiewin.github.io/)"

# CurseForge project slugs corresponding to our 12-mod pack
CF_MOD_SLUGS = [
    "sodium",
    "lithium",
    "ferritecore-fabric",
    "immediatelyfast",
    "modernfix-mvus",
    "c2me-fabric",
    "scalablelux",
    "krypton",
    "fabric-api",
    "reeses-sodium-options",
    "modmenu",
    "text-placeholder-api",
]


def cf_get(api_key: str, path: str, params: dict[str, str | int] | None = None):
    url = f"{CF_API}{path}"
    if params:
        url += "?" + urllib.parse.urlencode(params)
    req = urllib.request.Request(
        url,
        headers={
            "x-api-key": api_key,
            "Accept": "application/json",
            "User-Agent": USER_AGENT,
        },
    )
    with urllib.request.urlopen(req, timeout=20) as resp:
        return json.loads(resp.read().decode("utf-8"))


def resolve_cf_mod(api_key: str, slug: str, mc_version: str) -> tuple[int, int, str]:
    search = cf_get(
        api_key,
        "/mods/search",
        {"gameId": CF_GAME_ID, "classId": CF_CLASS_MODS, "slug": slug},
    )
    mods = search.get("data") or []
    if not mods:
        raise RuntimeError(f"CurseForge project not found for slug '{slug}'")
    project_id = mods[0]["id"]
    files_resp = cf_get(
        api_key,
        f"/mods/{project_id}/files",
        {"gameVersion": mc_version, "modLoaderType": CF_LOADER_FABRIC, "pageSize": 10},
    )
    files = files_resp.get("data") or []
    if not files:
        raise RuntimeError(f"No CurseForge Fabric {mc_version} file for '{slug}' (projectID={project_id})")
    chosen = next((f for f in files if f.get("releaseType") == 1), files[0])
    return project_id, chosen["id"], chosen["fileName"]


def build_cf_zip(api_key: str, mc_version: str, pack_version: str, out_dir: pathlib.Path) -> pathlib.Path:
    root = pathlib.Path(__file__).resolve().parent
    loader_version = get_fabric_loader_version(mc_version)
    print(f"\n=== CurseForge MC {mc_version} (Fabric {loader_version}) ===")

    manifest_files = []
    for slug in CF_MOD_SLUGS:
        try:
            pid, fid, fname = resolve_cf_mod(api_key, slug, mc_version)
            manifest_files.append({"projectID": pid, "fileID": fid, "required": True})
            print(f"  + {slug:22s} projectID={pid} fileID={fid} ({fname})")
        except RuntimeError as exc:
            print(f"  ! SKIP {slug}: {exc}")

    manifest = {
        "minecraft": {
            "version": mc_version,
            "modLoaders": [{"id": f"fabric-{loader_version}", "primary": True}],
        },
        "manifestType": "minecraftModpack",
        "manifestVersion": 1,
        "name": PACK_NAME,
        "version": f"{pack_version}+mc{mc_version}",
        "author": "PolskieWin",
        "files": manifest_files,
        "overrides": "overrides",
    }

    out_dir.mkdir(parents=True, exist_ok=True)
    zip_path = out_dir / f"Libre-Optimized-for-Libre-Launcher-{pack_version}-mc{mc_version}-curseforge.zip"
    overrides_dir = root / "overrides"
    with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
        zf.writestr("manifest.json", json.dumps(manifest, indent=2) + "\n")
        if overrides_dir.is_dir():
            for file_path in sorted(overrides_dir.rglob("*")):
                if file_path.is_file():
                    arcname = file_path.relative_to(root).as_posix()
                    zf.write(file_path, arcname)

    print(f"  => Built {zip_path.name} ({len(manifest_files)} mods)")
    return zip_path


def main() -> int:
    api_key = os.environ.get("CURSEFORGE_API_KEY", "").strip()
    if not api_key:
        sys.stderr.write("Set CURSEFORGE_API_KEY before running export_curseforge.py\n")
        return 1

    parser = argparse.ArgumentParser(description="Build CurseForge modpack .zip files")
    parser.add_argument("--mc", default=TARGET_MC_VERSIONS[-1], help="Single MC version")
    parser.add_argument("--all", action="store_true", help="Build all MC 1.21.11-26.3 versions")
    parser.add_argument("--version", default=PACK_VERSION)
    args = parser.parse_args()

    out_dir = pathlib.Path(__file__).resolve().parent / "dist"
    versions = TARGET_MC_VERSIONS if args.all else [args.mc]
    for mc in versions:
        build_cf_zip(api_key, mc, args.version, out_dir)
    return 0


if __name__ == "__main__":
    sys.exit(main())
