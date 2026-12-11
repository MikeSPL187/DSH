"""Tests for infra/agent/fetch-pinned-agent.py and infra/agent/pin.json."""

from __future__ import annotations

import hashlib
import importlib.util
import io
import json
import tarfile
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "infra" / "agent" / "fetch-pinned-agent.py"
SPEC = importlib.util.spec_from_file_location("fetch_pinned_agent", SCRIPT)
assert SPEC and SPEC.loader
MOD = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MOD)


class AgentPinTest(unittest.TestCase):
    def test_repo_pin_json_is_valid(self) -> None:
        pin = MOD.load_pin(ROOT / "infra" / "agent" / "pin.json")
        self.assertEqual(pin["repository"], "MikeSPL187/DSH-agent")
        self.assertEqual(len(pin["commit"]), 40)
        self.assertEqual(len(pin["tarballSha256"]), 64)
        self.assertEqual(len(pin["upstreamCommit"]), 40)

    def test_verify_sha256_accepts_match_and_rejects_mismatch(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            blob = Path(tmp) / "archive.tar.gz"
            blob.write_bytes(b"pinned-agent-bytes")
            good = hashlib.sha256(b"pinned-agent-bytes").hexdigest()
            MOD.verify_sha256(blob, good)
            with self.assertRaises(ValueError):
                MOD.verify_sha256(blob, "0" * 64)

    def test_safe_extract_strips_top_and_blocks_traversal(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            good_tar = tmp_path / "good.tar.gz"
            with tarfile.open(good_tar, "w:gz") as tar:
                info = tarfile.TarInfo("DSH-agent-abc/packages/a.txt")
                payload = b"hello"
                info.size = len(payload)
                tar.addfile(info, io.BytesIO(payload))
            dest = tmp_path / "out"
            MOD.safe_extract_strip_top(good_tar, dest)
            self.assertEqual((dest / "packages" / "a.txt").read_text(encoding="utf-8"), "hello")

            bad_tar = tmp_path / "bad.tar.gz"
            with tarfile.open(bad_tar, "w:gz") as tar:
                info = tarfile.TarInfo("DSH-agent-abc/../../evil.txt")
                info.size = 1
                tar.addfile(info, io.BytesIO(b"x"))
            with self.assertRaises(ValueError):
                MOD.safe_extract_strip_top(bad_tar, tmp_path / "out2")

    def test_load_pin_rejects_bad_sha(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            pin_file = Path(tmp) / "pin.json"
            pin_file.write_text(json.dumps({"repository": "MikeSPL187/DSH-agent", "commit": "main", "tarballSha256": "abc"}), encoding="utf-8")
            with self.assertRaises(ValueError):
                MOD.load_pin(pin_file)


if __name__ == "__main__":
    unittest.main()
