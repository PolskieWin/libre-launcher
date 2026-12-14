#!/usr/bin/env python3
"""Build a verified Modrinth .mrpack archive for Libre Optimized (Android Fabric).

Queries the live Modrinth v2 API and Fabric Meta API to resolve exact file URLs,
byte sizes, SHA-1, and SHA-512 checksums with zero third-party Python dependencies.
"""

from __future__ import annotations

import argparse
import json
import pathlib
import sys
import urllib.parse
import urllib.request
import zipfile

PACK_NAME = "Libre Optimized"
PACK_VERSION = "1.0.0"
PACK_SUMMARY = (
    "60-120 FPS Fabric optimization pack tuned for Android Java launchers "
    "(Libre Launcher, Pojav, Mojo, Zalith)."
)
DEFAULT_MC_VERSION = "1.21.4"
USER_AGENT = "PolskieWin/libre-optimized-builder/1.0 (+https://polskiewin.github.io/)"

MOD_SLUGS = [
    "fabric-api",
    "sodium",
    "lithium",
    "ferrite-core",
    "immediatelyfast",
    "entityculling",
    "moreculling",
    "dynamic-fps",
    "krypton",
    "badoptimizations",
    "modmenu",
    "placeholder-api",
    "reeses-sodium-options",
    "sodium-extra",
    "cloth-config",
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
        raise RuntimeError(f"No Fabric {mc_version} release found on Modrinth for '{slug}'")
    # Prefer release channel over beta/alpha when available.
    chosen = next((v for v in versions if v.get("version_type") == "release"), versions[0])
    primary_file = next(
        (f for f in chosen["files"] if f.get("primary")),
        chosen["files"][0],
    )
    return chosen, primary_file


def build_pack(mc_version: str, pack_version: str, out_dir: pathlib.Path) -> pathlib.Path:
    root = pathlib.Path(__file__).resolve().parent
    loader_version = get_fabric_loader_version(mc_version)
    print(f"Fabric Loader for MC {mc_version}: {loader_version}")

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
        print(f"  + {slug:24s} {ver['version_number']:24s} -> {primary['filename']}")

    missing = [
        (slug, pid)
        for slug, pid in required_deps
        if pid not in resolved_project_ids
    ]
    if missing:
        raise RuntimeError(f"Unresolved required dependencies: {missing}")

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

    index_path = root / "modrinth.index.json"
    index_path.write_text(json.dumps(index_payload, indent=2) + "\n", encoding="utf-8")

    out_dir.mkdir(parents=True, exist_ok=True)
    mrpack_path = out_dir / f"Libre-Optimized-{pack_version}-mc{mc_version}.mrpack"

    overrides_dir = root / "overrides"
    with zipfile.ZipFile(mrpack_path, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
        zf.write(index_path, "modrinth.index.json")
        if overrides_dir.is_dir():
            for file_path in sorted(overrides_dir.rglob("*")):
                if file_path.is_file():
                    arcname = file_path.relative_to(root).as_posix()
                    zf.write(file_path, arcname)

    print(f"\nBuilt verified archive: {mrpack_path} ({mrpack_path.stat().st_size} bytes)")
    return mrpack_path


def main() -> int:
    parser = argparse.ArgumentParser(description="Build Libre Optimized .mrpack")
    parser.add_argument("--mc", default=DEFAULT_MC_VERSION, help="Minecraft version (default: 1.21.4)")
    parser.add_argument("--version", default=PACK_VERSION, help="Modpack version (default: 1.0.0)")
    args = parser.parse_args()

    out_dir = pathlib.Path(__file__).resolve().parent / "dist"
    build_pack(args.mc, args.version, out_dir)
    return 0


if __name__ == "__main__":
    sys.exit(main())
