#!/usr/bin/env python3
"""Архив bridge-плагина для телефона: zip с одной верхней папкой, как ждёт BridgePluginArchive.extract.

    python3 -I infra/bridge-plugin-zip.py <dist>

Берётся third_party/bridge-plugin; содержимое сначала сверяется с contentSha256 из APK.
Порядок записей и время фиксированы — один и тот же исходник даёт один и тот же zip.
"""
import json
import os
import subprocess
import sys
import zipfile

repo = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
source = os.path.join(repo, "third_party", "bridge-plugin")
with open(os.path.join(repo, "app/src/main/assets/bridge-plugin.json"), encoding="utf-8") as mf:
    manifest = json.load(mf)
version, expected = manifest["version"], manifest["contentSha256"]
with open(os.path.join(source, "package.json"), encoding="utf-8") as pf:
    pkg_version = json.load(pf)["version"]
if pkg_version != version:
    sys.exit("third_party/bridge-plugin: версия не совпадает с APK")
digest = subprocess.run([sys.executable, "-I", os.path.join(repo, "scripts/bridge-plugin-digest.py"), source],
                        capture_output=True, text=True, check=True).stdout.split()[1]
if digest != expected:
    sys.exit(f"bridge {version}: content SHA-256 {digest} != {expected} (APK)")

out_dir = sys.argv[1]
os.makedirs(out_dir, exist_ok=True)
name = f"{manifest['packageName']}-{version}"
path = os.path.join(out_dir, name + ".zip")
files = []
for dirpath, dirnames, names in os.walk(source):
    # Синхронизировано с scripts/bridge-plugin-digest.py: исключаем node_modules, симлинки и не-файлы.
    dirnames[:] = sorted(d for d in dirnames if d != "node_modules")
    for n in names:
        full = os.path.join(dirpath, n)
        if os.path.islink(full) or not os.path.isfile(full):
            continue
        rel = os.path.relpath(full, source).replace(os.sep, "/")
        files.append((rel.encode("utf-8"), rel, full))
with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
    for _, rel, full in sorted(files, key=lambda item: item[0]):
        info = zipfile.ZipInfo(f"{name}/{rel}", date_time=(1980, 1, 1, 0, 0, 0))
        info.external_attr = 0o644 << 16
        info.compress_type = zipfile.ZIP_DEFLATED
        with open(full, "rb") as src_file:
            z.writestr(info, src_file.read())
print(path, digest)
