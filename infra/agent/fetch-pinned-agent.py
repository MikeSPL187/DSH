#!/usr/bin/env python3
"""Fetch and verify the pinned DSH-agent source tree by exact commit SHA and tarball SHA-256."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import sys
import tarfile
import tempfile
import urllib.error
import urllib.request
from pathlib import Path

PIN_PATH = Path(__file__).resolve().parent / "pin.json"
HEX_40 = re.compile(r"^[0-9a-f]{40}$")
HEX_64 = re.compile(r"^[0-9a-f]{64}$")
REPO_RE = re.compile(r"^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")


def load_pin(path: Path = PIN_PATH) -> dict[str, str]:
    data = json.loads(path.read_text(encoding="utf-8"))
    repo = str(data.get("repository", "")).strip()
    commit = str(data.get("commit", "")).strip().lower()
    digest = str(data.get("tarballSha256", "")).strip().lower()
    upstream = str(data.get("upstreamCommit", "")).strip().lower()
    if not REPO_RE.fullmatch(repo):
        raise ValueError(f"Invalid pinned repository: {repo!r}")
    if not HEX_40.fullmatch(commit):
        raise ValueError(f"Invalid pinned commit SHA: {commit!r}")
    if not HEX_64.fullmatch(digest):
        raise ValueError(f"Invalid pinned tarballSha256: {digest!r}")
    if upstream and not HEX_40.fullmatch(upstream):
        raise ValueError(f"Invalid upstreamCommit SHA: {upstream!r}")
    return {
        "repository": repo,
        "commit": commit,
        "tarballSha256": digest,
        "upstreamCommit": upstream,
    }


def archive_url(pin: dict[str, str]) -> str:
    return f"https://github.com/{pin['repository']}/archive/{pin['commit']}.tar.gz"


def verify_sha256(file_path: Path, expected_sha256: str) -> None:
    hasher = hashlib.sha256()
    with file_path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            hasher.update(chunk)
    actual = hasher.hexdigest().lower()
    if actual != expected_sha256.lower():
        raise ValueError(f"SHA-256 mismatch: expected {expected_sha256}, got {actual}")


def safe_extract_strip_top(tar_path: Path, dest: Path) -> None:
    dest_resolved = dest.resolve()
    dest_resolved.mkdir(parents=True, exist_ok=True)
    with tarfile.open(tar_path, "r:gz") as archive:
        for member in archive.getmembers():
            parts = Path(member.name).parts
            if len(parts) <= 1:
                continue
            rel = Path(*parts[1:])
            if rel.is_absolute() or ".." in rel.parts:
                raise ValueError(f"Unsafe tar member path: {member.name!r}")
            target = (dest_resolved / rel).resolve()
            if target != dest_resolved and dest_resolved not in target.parents:
                raise ValueError(f"Tar member escapes destination: {member.name!r}")
            if member.isdir():
                target.mkdir(parents=True, exist_ok=True)
            elif member.isfile():
                target.parent.mkdir(parents=True, exist_ok=True)
                extracted = archive.extractfile(member)
                if extracted is None:
                    raise ValueError(f"Cannot extract file member: {member.name!r}")
                with extracted, target.open("wb") as out:
                    shutil.copyfileobj(extracted, out)
                if member.mode & 0o111:
                    target.chmod(target.stat().st_mode | 0o111)
            elif member.issym():
                link_target = (target.parent / member.linkname).resolve()
                if link_target != dest_resolved and dest_resolved not in link_target.parents:
                    raise ValueError(f"Unsafe symlink target: {member.name!r} -> {member.linkname!r}")
                target.parent.mkdir(parents=True, exist_ok=True)
                if target.exists() or target.is_symlink():
                    target.unlink()
                target.symlink_to(member.linkname)
            else:
                raise ValueError(f"Unsupported tar member type: {member.name!r}")


def fetch_pinned_agent(dest: Path, pin_path: Path = PIN_PATH) -> dict[str, str]:
    pin = load_pin(pin_path)
    url = archive_url(pin)
    headers = {"User-Agent": "dsh-agent-pin-fetcher"}
    token = (os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN") or "").strip()
    if token:
        headers["Authorization"] = f"Bearer {token}"

    with tempfile.TemporaryDirectory(prefix="dsh-agent-fetch-") as tmp:
        tar_path = Path(tmp) / "agent.tar.gz"
        req = urllib.request.Request(url, headers=headers)
        try:
            with urllib.request.urlopen(req, timeout=120) as resp, tar_path.open("wb") as out:
                shutil.copyfileobj(resp, out)
        except (urllib.error.URLError, TimeoutError) as exc:
            raise RuntimeError(f"Failed to download {url}: {exc}") from exc

        verify_sha256(tar_path, pin["tarballSha256"])
        if dest.exists():
            shutil.rmtree(dest)
        safe_extract_strip_top(tar_path, dest)
    return pin


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Fetch pinned DSH-agent source archive.")
    parser.add_argument("dest", nargs="?", default="out/agent-src", help="Destination directory")
    parser.add_argument("--pin", default=str(PIN_PATH), help="Path to pin.json")
    parser.add_argument("--print-field", choices=("repository", "commit", "tarballSha256", "upstreamCommit"))
    args = parser.parse_args(argv)

    pin = load_pin(Path(args.pin))
    if args.print_field:
        print(pin[args.print_field])
        return 0
    fetch_pinned_agent(Path(args.dest), Path(args.pin))
    print(f"Verified {pin['repository']}@{pin['commit']} ({pin['tarballSha256'][:12]}...) -> {args.dest}")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as error:
        print(f"::error::{error}", file=sys.stderr)
        raise SystemExit(1) from error
