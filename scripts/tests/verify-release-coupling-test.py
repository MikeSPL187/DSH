"""Unit tests for .github/scripts/verify-release-coupling.py."""

from __future__ import annotations

import importlib.util
import io
import json
import os
import unittest
import urllib.error
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / ".github" / "scripts" / "verify-release-coupling.py"
SPEC = importlib.util.spec_from_file_location("verify_release_coupling", SCRIPT)
assert SPEC and SPEC.loader
MOD = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MOD)


class VerifyReleaseCouplingTest(unittest.TestCase):
    def setUp(self) -> None:
        MOD.release.cache_clear()

    def test_auth_headers_use_gh_token_or_github_token(self) -> None:
        with mock.patch.dict(os.environ, {"GH_TOKEN": "tok-gh", "GITHUB_TOKEN": "tok-gha"}, clear=False):
            self.assertEqual(MOD.auth_headers()["Authorization"], "Bearer tok-gh")
        with mock.patch.dict(os.environ, {"GH_TOKEN": "", "GITHUB_TOKEN": "tok-gha"}, clear=False):
            self.assertEqual(MOD.auth_headers()["Authorization"], "Bearer tok-gha")

    def test_release_is_cached_across_abis(self) -> None:
        payload = json.dumps({"assets": [{"name": "a.tar.gz", "digest": "sha256:" + "a" * 64}]}).encode()
        with mock.patch.object(MOD.urllib.request, "urlopen") as mocked:
            mocked.return_value.__enter__.return_value = io.BytesIO(payload)
            first = MOD.release("MikeSPL187/DSH", "rootfs-v2.0.3")
            second = MOD.release("MikeSPL187/DSH", "rootfs-v2.0.3")
            self.assertEqual(first, second)
            self.assertEqual(mocked.call_count, 1)

    def test_release_handles_url_error_and_timeout(self) -> None:
        with (
            mock.patch.object(MOD.urllib.request, "urlopen", side_effect=urllib.error.URLError("offline")),
            self.assertRaises(SystemExit),
        ):
            MOD.release("MikeSPL187/DSH", "rootfs-v2.0.3")
        MOD.release.cache_clear()
        with (
            mock.patch.object(MOD.urllib.request, "urlopen", side_effect=TimeoutError("timed out")),
            self.assertRaises(SystemExit),
        ):
            MOD.release("MikeSPL187/DSH", "rootfs-v2.0.3")

    def test_parse_sha256_digest_validates_strict_format(self) -> None:
        valid = "sha256:" + "AB" * 32
        self.assertEqual(MOD.parse_sha256_digest(valid, "arm64-v8a"), "ab" * 32)
        for bad in ("", "md5:" + "a" * 32, "sha256:short", "a" * 64):
            with self.assertRaises(SystemExit):
                MOD.parse_sha256_digest(bad, "arm64-v8a")

    def test_main_verifies_bridge_archive_digest_and_optional_pin(self) -> None:
        rootfs_manifest = {
            "bridgeVersion": "2.0.8",
            "releaseTag": "rootfs-v2.0.4",
            "downloadUrls": {
                "arm64-v8a": "https://github.com/MikeSPL187/DSH/releases/download/rootfs-v2.0.4/dsh-rootfs-arm64.tar.gz",
            },
            "downloadSha256": {"arm64-v8a": "1" * 64},
        }
        bridge_manifest = {
            "packageName": "dsh-mobile-bridge-plugin",
            "version": "2.0.8",
            "repository": "https://github.com/MikeSPL187/DSH",
            "contentSha256": "2" * 64,
            "archiveSha256": "3" * 64,
        }

        def fake_load(path: str) -> dict:
            return bridge_manifest if "bridge-plugin.json" in path else rootfs_manifest

        def fake_release(_repo: str, tag: str) -> dict:
            if tag == "rootfs-v2.0.4":
                return {"assets": [{"name": "dsh-rootfs-arm64.tar.gz", "digest": "sha256:" + "1" * 64}]}
            return {"assets": [{"name": "dsh-mobile-bridge-plugin-2.0.8.zip", "digest": "sha256:" + "3" * 64}]}

        with (
            mock.patch.object(MOD, "load_json", side_effect=fake_load),
            mock.patch.object(MOD, "release", side_effect=fake_release),
        ):
            MOD.main()

        bridge_manifest["archiveSha256"] = "4" * 64
        with (
            mock.patch.object(MOD, "load_json", side_effect=fake_load),
            mock.patch.object(MOD, "release", side_effect=fake_release),
            self.assertRaises(SystemExit),
        ):
            MOD.main()


if __name__ == "__main__":
    unittest.main()
