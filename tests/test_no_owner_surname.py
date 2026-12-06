"""Guard: the repo owner's real surname must never appear in sample data.

Older tests used the owner's real name (first + last) as stand-in chat/sender
data -- realistic-looking, but it is the maintainer's actual legal surname,
not a fictional one, and it does not belong in test fixtures. This test walks
every tracked, non-excluded file and fails if that surname shows up again.

The surname itself is deliberately not written out as a literal in this file
(so grep-for-the-name style scrubs of the source tree don't also have to
touch this guard, and so nobody can restore the name here by mistake) --
it is assembled from two pieces at runtime instead.

A handful of files are excluded, and are excluded deliberately, not by
oversight:

* Dated planning/history docs (root ``YYYY-MM-DD-*.md``, everything under
  ``Completed/``) and fastlane changelogs are a historical record; rewriting
  them would falsify what actually happened. Same exclusion the scrub PR
  itself used.
* ``CHANGELOG.md`` is a historical record and stays skipped.
* ``README.md`` and ``docs/RELEASING.md`` are scanned, with a narrow allow list (see
  ``_ALLOWED_FORMS``): the owner's GitHub handle inside a repo or site URL, and the real domain,
  and nothing else. A bare handle or surname in prose still fails.
* A short list of files that use the surname as part of two *real*, still-live
  identifiers rather than as sample personal data: the owner's actual GitHub
  username (as it appears in repo URLs), and the owner's actual domain name.
  Renaming those would break real links, not scrub test data. They are
  listed explicitly below so the exclusion is visible and reviewable,
  rather than a silent blanket skip.
"""

from __future__ import annotations

import re
import subprocess
from pathlib import Path

import pytest

REPO_ROOT = Path(__file__).resolve().parent.parent

# Built from parts on purpose -- see module docstring.
_SURNAME = "Amb" + "ani"

# Historical-record files: never rewritten, per the scrub PR's own scope.
_DATED_DOC_RE = re.compile(r"^\d{4}-\d{2}-\d{2}-.*\.md$")
_HISTORY_DIR_PREFIXES = ("Completed/",)
_FASTLANE_CHANGELOG_PREFIX = "fastlane/metadata/"
_FASTLANE_CHANGELOG_SEGMENT = "/changelogs/"

# A historical record, never rewritten.
_UNTOUCHED_BY_THIS_PR = {"CHANGELOG.md"}

# QA-05: files that ARE scanned, but with the allow rules below applied first. Anything left over
# after the allowed forms are removed is a hit.
_HANDLE = "harshal" + _SURNAME.lower()
_DOMAIN = "chatmailsync." + _SURNAME.lower() + ".tech"
_ALLOW_RULE_FILES = {"README.md", "docs/RELEASING.md"}
# name -> pattern (matched against the lower-cased line). Each rule says why it is safe.
_ALLOWED_FORMS = {
    # A repo URL, plain or percent-encoded inside an Obtainium redirect link.
    "repo-url": re.compile(r"github\.com(?:/|%2f)" + re.escape(_HANDLE) + r"(?:/|%2f)"),
    # A GitHub Pages site URL.
    "site-url": re.compile(re.escape(_HANDLE) + r"\.github\.io"),
    # The real, live domain of the project site.
    "real-domain": re.compile(re.escape(_DOMAIN)),
    # The Obtainium import link carries the repo owner as a JSON "author" field (percent-encoded).
    # It is the handle but not inside a URL; allowed because the link is a real, working one.
    "obtainium-author-field": re.compile(r"%22author%22%3a%22" + re.escape(_HANDLE) + r"%22"),
}

# Files where the surname is part of a real, live identifier (GitHub
# username in a repo URL, or the owner's real domain) or of real
# app-store-account documentation -- not sample/test data.
_REAL_IDENTIFIER_FILES = {
    "docs/CNAME",
    "docs/index.html",
    "docs/privacy.html",
    "docs/user-guide.md",
    "fastlane/metadata/android/en-US/full_description.txt",
    "store/galaxy/listing-copy.md",
    "android/app/src/main/java/com/chatmailsync/app/HelpScreen.kt",
    "android/app/src/main/java/com/chatmailsync/app/PrivacyScreen.kt",
    "android/app/src/main/java/com/chatmailsync/app/SettingsScreen.kt",
    "android/app/src/main/java/com/chatmailsync/app/OpenSourceLicensesScreen.kt",
    "android/app/src/test/java/com/chatmailsync/app/HelpLinkTest.kt",
}

_SKIP_DIR_PREFIXES = (
    ".git/",
    "auth/",
    "data/",
    "Issues/",
    "device-work/",
    "Claude outputs/",
)


def _is_excluded(rel_path: str) -> bool:
    if rel_path in _UNTOUCHED_BY_THIS_PR:
        return True
    if rel_path in _REAL_IDENTIFIER_FILES:
        return True
    if rel_path.startswith(_HISTORY_DIR_PREFIXES):
        return True
    if "/" not in rel_path and _DATED_DOC_RE.match(rel_path):
        return True
    if rel_path.startswith(_FASTLANE_CHANGELOG_PREFIX) and _FASTLANE_CHANGELOG_SEGMENT in rel_path:
        return True
    for prefix in _SKIP_DIR_PREFIXES:
        if rel_path.startswith(prefix):
            return True
    return False


def _tracked_files() -> list[str]:
    out = subprocess.run(
        ["git", "ls-files"],
        cwd=REPO_ROOT,
        capture_output=True,
        text=True,
        check=True,
    )
    return [line for line in out.stdout.splitlines() if line]


def _strip_allowed(line_lower: str) -> str:
    for pattern in _ALLOWED_FORMS.values():
        line_lower = pattern.sub("", line_lower)
    return line_lower


def _scan(paths: list[Path], base: Path, allow_rule_files: frozenset = frozenset()) -> list[str]:
    """Return "relpath:lineno-or-<binary>" for every hit, case-insensitive.

    In a file listed in ``allow_rule_files`` the ``_ALLOWED_FORMS`` are removed from a line first.
    """
    hits = []
    needle = _SURNAME.lower()
    for path in paths:
        rel = str(path.relative_to(base)).replace("\\", "/")
        try:
            data = path.read_bytes()
        except OSError:
            continue
        try:
            text = data.decode("utf-8")
        except UnicodeDecodeError:
            if needle.encode("utf-8") in data.lower():
                hits.append(f"{rel}:<binary>")
            continue
        for lineno, line in enumerate(text.splitlines(), start=1):
            lowered = line.lower()
            if rel in allow_rule_files:
                lowered = _strip_allowed(lowered)
            if needle in lowered:
                hits.append(f"{rel}:{lineno}")
    return hits


def test_owner_surname_is_absent_from_tracked_files():
    tracked = _tracked_files()
    candidates = [
        REPO_ROOT / rel for rel in tracked if not _is_excluded(rel)
    ]
    hits = _scan(candidates, REPO_ROOT, frozenset(_ALLOW_RULE_FILES))
    assert not hits, (
        "the owner's real surname was found in tracked files that are not "
        "on the historical/real-identifier exclusion list "
        "(file:line only, name withheld): " + ", ".join(hits)
    )


def test_guard_actually_detects_the_surname(tmp_path):
    """Prove the scanner isn't vacuously passing: plant the name and see it caught."""
    planted = tmp_path / "planted.txt"
    planted.write_text(f"WhatsApp Chat with Some {_SURNAME}\n", encoding="utf-8")
    hits = _scan([planted], tmp_path)
    assert hits == ["planted.txt:1"]


def test_guard_passes_on_clean_content(tmp_path):
    clean = tmp_path / "clean.txt"
    clean.write_text("WhatsApp Chat with Rohan Mehta\n", encoding="utf-8")
    hits = _scan([clean], tmp_path)
    assert hits == []


def test_readme_and_releasing_are_under_the_guard():
    """QA-05: both files are scanned (not excluded), and CHANGELOG.md is the only skipped one."""
    for rel in _ALLOW_RULE_FILES:
        assert not _is_excluded(rel), f"{rel} must be scanned"
        assert (REPO_ROOT / rel).exists()
    assert _is_excluded("CHANGELOG.md")


def _planted(tmp_path, text):
    f = tmp_path / "README.md"
    f.write_text(text + "\n", encoding="utf-8")
    return _scan([f], tmp_path, frozenset({"README.md"}))


@pytest.mark.parametrize(
    "rule, allowed_text",
    [
        ("repo-url", f"see https://github.com/{_HANDLE}/Repo/releases"),
        ("repo-url", f"link %22url%22%3A%22https%3A%2F%2Fgithub.com%2F{_HANDLE}%2FRepo%22"),
        ("site-url", f"https://{_HANDLE}.github.io/Repo/"),
        ("real-domain", f"https://{_DOMAIN}/privacy"),
        ("obtainium-author-field", f"x%22author%22%3A%22{_HANDLE}%22y"),
    ],
)
def test_each_allow_rule_passes_its_form_and_only_its_form(tmp_path, rule, allowed_text):
    """Planted violation per rule: the allowed form passes; the same line plus a bare surname fails."""
    assert _ALLOWED_FORMS[rule].search(allowed_text.lower()), "the sample must match its rule"
    assert _planted(tmp_path, allowed_text) == []
    assert _planted(tmp_path, allowed_text + f" and Rohan {_SURNAME}") == ["README.md:1"]


def test_a_bare_handle_or_surname_in_prose_still_fails(tmp_path):
    assert _planted(tmp_path, f"written by {_HANDLE}") == ["README.md:1"]
    assert _planted(tmp_path, f"Meera {_SURNAME}") == ["README.md:1"]
    assert _planted(tmp_path, f"mail {_HANDLE}@example.com") == ["README.md:1"]
    # the handle as a path segment elsewhere than github.com is not the repo-url form
    assert _planted(tmp_path, f"https://example.com/{_HANDLE}/x") == ["README.md:1"]


def test_the_allow_rules_apply_only_to_the_listed_files(tmp_path):
    f = tmp_path / "notes.md"
    f.write_text(f"https://github.com/{_HANDLE}/Repo\n", encoding="utf-8")
    assert _scan([f], tmp_path, frozenset({"README.md"})) == ["notes.md:1"]


@pytest.mark.parametrize("rel", sorted(_REAL_IDENTIFIER_FILES | _UNTOUCHED_BY_THIS_PR))
def test_exclusion_list_entries_still_exist(rel):
    """Catch drift: if one of these paths gets renamed/removed, the exclusion
    list is stale and should be revisited rather than silently doing nothing."""
    assert (REPO_ROOT / rel).exists(), (
        f"{rel} is on the exclusion list but no longer exists in the repo"
    )
