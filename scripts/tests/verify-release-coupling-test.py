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


if __name__ == "__main__":
    unittest.main()
