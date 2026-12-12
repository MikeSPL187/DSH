#!/bin/sh
# Положить bridge-плагин в build/bridge-plugin для сборки образа — из копии third_party/bridge-plugin и только
# если её содержимое совпало с contentSha256 из APK (app/src/main/assets/bridge-plugin.json).
# Тот же алгоритм, что проверяет приложение (BridgePluginArchive.contentDigest).
#   sh infra/rootfs/prepare-bridge.sh
set -eu
here=$(cd "$(dirname "$0")" && pwd)
repo_root=$(cd "$here/../.." && pwd)
source="$repo_root/third_party/bridge-plugin"
manifest="$repo_root/app/src/main/assets/bridge-plugin.json"
field() { python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1]))[sys.argv[2]])' "$1" "$2"; }
version=$(field "$manifest" version)
expected=$(field "$manifest" contentSha256)
packaged=$(field "$source/package.json" version)
if [ "$packaged" != "$version" ]; then
    echo "bridge: в third_party версия $packaged, в APK $version" >&2
    exit 1
fi
actual=$(python3 -I "$repo_root/scripts/bridge-plugin-digest.py" "$source" | cut -d' ' -f2)
if [ "$actual" != "$expected" ]; then
    echo "bridge $version: content SHA-256 $actual != $expected (APK)" >&2
    exit 1
fi
rm -rf "$here/build/bridge-plugin"
mkdir -p "$here/build/bridge-plugin"
# Копируем строго тот же набор обычных файлов (без node_modules и симлинков),
# который хэшируется в scripts/bridge-plugin-digest.py и infra/bridge-plugin-zip.py (DSH-091).
python3 -I - "$source" "$here/build/bridge-plugin" <<'PY'
import os, shutil, sys
src, dst = sys.argv[1], sys.argv[2]
for dirpath, dirnames, files in os.walk(src):
    dirnames[:] = sorted(d for d in dirnames if d != "node_modules" and not os.path.islink(os.path.join(dirpath, d)))
    for name in sorted(files):
        full = os.path.join(dirpath, name)
        if os.path.islink(full) or not os.path.isfile(full):
            continue
        rel = os.path.relpath(full, src)
        target = os.path.join(dst, rel)
        os.makedirs(os.path.dirname(target), exist_ok=True)
        shutil.copy2(full, target)
PY
copied_actual=$(python3 -I "$repo_root/scripts/bridge-plugin-digest.py" "$here/build/bridge-plugin" | cut -d' ' -f2)
if [ "$copied_actual" != "$expected" ]; then
    echo "bridge $version: staged content SHA-256 $copied_actual != $expected (APK)" >&2
    exit 1
fi
echo "bridge $version verified: $actual"
