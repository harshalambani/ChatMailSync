"""Guard: local-only paths and signing material stay out of git (PRIV-05).

The root .gitignore ignores the local working folders and keystore files.
This asks git itself (`git check-ignore --no-index`, so a path that happens
to be tracked cannot hide a missing pattern) whether each sample path is
ignored, and also checks that ordinary source files and same-named folders
below the root are NOT ignored -- the folder patterns are anchored to the
repository root on purpose.

The test fails, rather than skips, when git is not available.
"""

from __future__ import annotations

import subprocess
from pathlib import Path

import pytest

REPO_ROOT = Path(__file__).resolve().parent.parent


def _is_ignored(rel: str) -> bool:
    result = subprocess.run(
        ["git", "check-ignore", "--no-index", "-q", "--", rel],
        cwd=REPO_ROOT,
        capture_output=True,
        text=True,
    )
    # Exit 0: ignored. Exit 1: not ignored. Anything else is a real error.
    assert result.returncode in (0, 1), (
        f"git check-ignore failed for {rel!r}: {result.stderr!r}"
    )
    return result.returncode == 0


@pytest.mark.parametrize(
    "rel",
    [
        "device-work/x.apk",
        "Claude outputs/note.md",
        "handover/HANDOVER.md",
        "release.jks",
        "some/dir/upload.keystore",
        "keystore.properties",
        "android/keystore.properties",
    ],
)
def test_local_only_and_signing_paths_are_ignored(rel):
    assert _is_ignored(rel), f"{rel} must be git-ignored (see root .gitignore)"


@pytest.mark.parametrize(
    "rel",
    [
        "README.md",
        "src/parser.py",
        "android/app/build.gradle.kts",
        # Proves /device-work/ and /handover/ are anchored to the repo root.
        "docs/device-work/x.md",
        "docs/handover/x.md",
    ],
)
def test_ordinary_paths_are_not_ignored(rel):
    assert not _is_ignored(rel), (
        f"{rel} must NOT be git-ignored: the ignore rules are too broad"
    )
