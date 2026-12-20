#!/usr/bin/env python3
"""Upload built .mrpack archives in dist/ to an existing Modrinth project.

Requires:
  MODRINTH_TOKEN       Modrinth Personal Access Token with CREATE_VERSION scope
  MODRINTH_PROJECT_ID  Target Modrinth project ID or slug
"""

from __future__ import annotations

import json
import os
import pathlib
import sys
import urllib.error
import urllib.request
import uuid
import zipfile

USER_AGENT = "PolskieWin/libre-optimized-uploader/2.0 (+https://polskiewin.github.io/)"
MODRINTH_API = "https://api.modrinth.com/v2/version"


def encode_multipart(fields: dict[str, str], files: list[tuple[str, str, bytes, str]]) -> tuple[bytes, str]:
    boundary = f"----LibreBoundary{uuid.uuid4().hex}"
    chunks: list[bytes] = []
    for name, value in fields.items():
        chunks.append(f"--{boundary}\r\n".encode())
        chunks.append(f'Content-Disposition: form-data; name="{name}"\r\n\r\n'.encode())
        chunks.append(value.encode("utf-8"))
        chunks.append(b"\r\n")
    for field_name, filename, content, content_type in files:
        chunks.append(f"--{boundary}\r\n".encode())
        chunks.append(
            f'Content-Disposition: form-data; name="{field_name}"; filename="{filename}"\r\n'.encode()
        )
        chunks.append(f"Content-Type: {content_type}\r\n\r\n".encode())
        chunks.append(content)
        chunks.append(b"\r\n")
    chunks.append(f"--{boundary}--\r\n".encode())
    return b"".join(chunks), f"multipart/form-data; boundary={boundary}"


def upload_mrpack(token: str, project_id: str, mrpack_path: pathlib.Path) -> None:
    with zipfile.ZipFile(mrpack_path) as zf:
        idx = json.loads(zf.read("modrinth.index.json").decode("utf-8"))
    mc_ver = idx["dependencies"]["minecraft"]
    ver_num = idx["versionId"]
    payload = {
        "project_id": project_id,
        "name": f"Libre Optimized {ver_num}",
        "version_number": ver_num,
        "changelog": (
            f"Libre Optimized for Libre Launcher ({ver_num}, MC {mc_ver} Fabric): "
            "12 pure-Java mods tuned for LibreMobile and MobileGlues."
        ),
        "dependencies": [],
        "game_versions": [mc_ver],
        "version_type": "release",
        "loaders": ["fabric"],
        "featured": True,
        "status": "listed",
        "file_parts": ["primary"],
        "primary_file": "primary",
    }
    body, ctype = encode_multipart(
        {"data": json.dumps(payload)},
        [("primary", mrpack_path.name, mrpack_path.read_bytes(), "application/x-minecraft-modpack")],
    )
    req = urllib.request.Request(
        MODRINTH_API,
        data=body,
        method="POST",
        headers={
            "Authorization": token,
            "Content-Type": ctype,
            "User-Agent": USER_AGENT,
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=60) as resp:
            res = json.loads(resp.read().decode("utf-8"))
        print(f"Uploaded {mrpack_path.name} -> version_id={res.get('id')} (MC {mc_ver})")
    except urllib.error.HTTPError as e:
        err_body = e.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"Modrinth upload failed ({e.code}) for {mrpack_path.name}: {err_body}") from e


def main() -> int:
    token = os.environ.get("MODRINTH_TOKEN", "").strip()
    project_id = os.environ.get("MODRINTH_PROJECT_ID", "").strip()
    if not token or not project_id:
        sys.stderr.write("Set MODRINTH_TOKEN and MODRINTH_PROJECT_ID before running upload_modrinth.py\n")
        return 1

    dist_dir = pathlib.Path(__file__).resolve().parent / "dist"
    mrpacks = sorted(dist_dir.glob("*.mrpack"))
    if not mrpacks:
        sys.stderr.write("No .mrpack files found in dist/. Run: python3 build_mrpack.py --all\n")
        return 1

    for path in mrpacks:
        upload_mrpack(token, project_id, path)
    return 0


if __name__ == "__main__":
    sys.exit(main())
