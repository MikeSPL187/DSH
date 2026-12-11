#!/usr/bin/env python3
"""Unit tests for infra/rootfs/package_rootfs.py (per-ABI sizes, bounds, bundledPackages)."""
import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "infra" / "rootfs" / "package_rootfs.py"


class PackageRootfsTest(unittest.TestCase):
    def _make_tar(self, path: Path, payload: bytes) -> None:
        path.write_bytes(payload)

    def test_emits_per_abi_sizes_and_new_bundled_packages(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            t = Path(tmp)
            x86 = t / "x86.tar"
            arm = t / "arm.tar"
            out = t / "dist"
            self._make_tar(x86, b"A" * 4096 + os.urandom(2048))
            self._make_tar(arm, b"B" * 4096 + os.urandom(4096))
            env = dict(os.environ)
            env["DSH_ROOTFS_MIN_BYTES"] = "100"
            env["DSH_ROOTFS_MAX_BYTES"] = "1048576"
            proc = subprocess.run(
                [sys.executable, "-I", str(SCRIPT), "0.2.1-rc.2", "2.1.0", "2.0.7", str(x86), str(arm), "MikeSPL187/DSH", str(out)],
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(proc.returncode, 0, proc.stderr + proc.stdout)
            manifest = json.loads((out / "rootfs-manifest.json").read_text(encoding="utf-8"))
            by_abi = manifest["archiveSizeBytesByAbi"]
            self.assertGreater(by_abi["x86_64"], 0)
            self.assertGreater(by_abi["arm64-v8a"], 0)
            self.assertNotEqual(by_abi["x86_64"], by_abi["arm64-v8a"])
            self.assertEqual(manifest["archiveSizeBytes"], max(by_abi["x86_64"], by_abi["arm64-v8a"]))
            for pkg in ("ripgrep", "universal-ctags", "openssh-client"):
                self.assertIn(pkg, manifest["bundledPackages"])

    def test_rejects_archive_below_min_bound(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            t = Path(tmp)
            x86 = t / "x86.tar"
            arm = t / "arm.tar"
            out = t / "dist"
            self._make_tar(x86, b"tiny")
            self._make_tar(arm, b"tiny")
            env = dict(os.environ)
            env["DSH_ROOTFS_MIN_BYTES"] = "100000"
            env["DSH_ROOTFS_MAX_BYTES"] = "1048576"
            proc = subprocess.run(
                [sys.executable, "-I", str(SCRIPT), "0.2.1-rc.2", "2.1.0", "2.0.7", str(x86), str(arm), "MikeSPL187/DSH", str(out)],
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("out of bounds", proc.stderr + proc.stdout)

    def test_rejects_archive_above_max_bound(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            t = Path(tmp)
            x86 = t / "x86.tar"
            arm = t / "arm.tar"
            out = t / "dist"
            self._make_tar(x86, os.urandom(4096))
            self._make_tar(arm, os.urandom(4096))
            env = dict(os.environ)
            env["DSH_ROOTFS_MIN_BYTES"] = "1"
            env["DSH_ROOTFS_MAX_BYTES"] = "512"
            proc = subprocess.run(
                [sys.executable, "-I", str(SCRIPT), "0.2.1-rc.2", "2.1.0", "2.0.7", str(x86), str(arm), "MikeSPL187/DSH", str(out)],
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("out of bounds", proc.stderr + proc.stdout)


if __name__ == "__main__":
    unittest.main()
