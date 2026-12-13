#!/usr/bin/env bash
set -euo pipefail

STEP="${1:-10}"
GRADLE_FILE="app_libre/build.gradle"
FDROID_FILE="metadata/org.libre.launcher.yml"

python3 - "$GRADLE_FILE" "$FDROID_FILE" "$STEP" <<'PY'
import os, re, sys

gradle_path, fdroid_path, step = sys.argv[1], sys.argv[2], int(sys.argv[3])
if step <= 0:
    sys.exit("❌ step must be a positive integer (Android/F-Droid require strictly increasing versionCode)")

with open(gradle_path, "r", encoding="utf-8") as f:
    src = f.read()

m = re.search(r'(^\s*versionCode\s+)(\d+)', src, flags=re.MULTILINE)
if not m:
    sys.exit(f"❌ versionCode not found in {gradle_path}")

old_code = int(m.group(2))
new_code = old_code + step
new_name = f"{new_code / 100:.2f}"

src = re.sub(r'(^\s*versionCode\s+)\d+', rf'\g<1>{new_code}', src, count=1, flags=re.MULTILINE)
src = re.sub(r'(^\s*versionName\s+")[^"]+(")', rf'\g<1>{new_name}\g<2>', src, count=1, flags=re.MULTILINE)

with open(gradle_path, "w", encoding="utf-8") as f:
    f.write(src)

print(f"✅ Bumped {gradle_path}: {old_code} -> {new_code} (versionName: \"{new_name}\")")

if os.path.isfile(fdroid_path):
    with open(fdroid_path, "r", encoding="utf-8") as f:
        yml = f.read()
    yml = re.sub(r"(^\s*-\s+versionName:\s+)'[^']+'", rf"\g<1>'{new_name}'", yml, count=1, flags=re.MULTILINE)
    yml = re.sub(r"(^\s*versionCode:\s+)\d+", rf"\g<1>{new_code}", yml, count=1, flags=re.MULTILINE)
    yml = re.sub(r"(^\s*commit:\s+)\S+", rf"\g<1>v{new_name}", yml, count=1, flags=re.MULTILINE)
    yml = re.sub(r"(^CurrentVersion:\s+)'[^']+'", rf"\g<1>'{new_name}'", yml, count=1, flags=re.MULTILINE)
    yml = re.sub(r"(^CurrentVersionCode:\s+)\d+", rf"\g<1>{new_code}", yml, count=1, flags=re.MULTILINE)
    with open(fdroid_path, "w", encoding="utf-8") as f:
        f.write(yml)
    print(f"✅ Synced {fdroid_path} to v{new_name} ({new_code})")
PY
