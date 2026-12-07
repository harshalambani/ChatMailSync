"""QA-07: the ktlint diff filter fails on changed lines only.

Pure-function tests on `git diff -U0` text, plus a real throwaway git repo for the
choice of base commit. ktlint itself is not run here (CI has the jar).
"""

from __future__ import annotations

import subprocess
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(REPO / "tools"))

import ktlint_changed_lines as k  # noqa: E402

A = "android/app/src/main/java/com/chatmailsync/app/A.kt"


def _finding(path: str, line: int) -> dict:
    return {"file": path, "errors": [{"line": line, "column": 5, "rule": "standard:x", "message": "m"}]}


EDIT = f"""diff --git a/{A} b/{A}
index 1..2 100644
--- a/{A}
+++ b/{A}
@@ -10,0 +11,2 @@ fun f() {{
+a
+b
@@ -30 +32 @@ fun g() {{
-old
+new
"""


def test_a_finding_on_a_changed_line_fails() -> None:
    changed = k.parse_changed_lines(EDIT)
    assert changed == {A: {11, 12, 32}}
    assert k.findings_on_changed_lines([_finding(A, 12)], changed)


def test_a_finding_on_an_unchanged_line_passes() -> None:
    changed = k.parse_changed_lines(EDIT)
    assert not k.findings_on_changed_lines([_finding(A, 20)], changed)


def test_one_line_outside_a_hunk_passes() -> None:
    changed = k.parse_changed_lines(EDIT)
    # 13 sits right after the first hunk (11-12), 31 right before the second (32)
    assert not k.findings_on_changed_lines([_finding(A, 13)], changed)
    assert not k.findings_on_changed_lines([_finding(A, 31)], changed)
    assert not k.findings_on_changed_lines([_finding(A, 10)], changed)


def test_two_hunks_both_count() -> None:
    changed = k.parse_changed_lines(EDIT)
    assert k.findings_on_changed_lines([_finding(A, 11)], changed)
    assert k.findings_on_changed_lines([_finding(A, 32)], changed)


def test_a_new_file_counts_whole() -> None:
    new = "android/app/N.kt"
    diff = f"diff --git a/{new} b/{new}\nnew file mode 100644\n--- /dev/null\n+++ b/{new}\n@@ -0,0 +1,40 @@\n"
    changed = k.parse_changed_lines(diff)
    assert changed == {new: set(range(1, 41))}
    assert k.findings_on_changed_lines([_finding(new, 40)], changed)
    assert not k.findings_on_changed_lines([_finding(new, 41)], changed)


def test_a_pure_rename_checks_nothing_and_an_edited_rename_checks_only_the_edit() -> None:
    pure = "diff --git a/old/A.kt b/new/A.kt\nsimilarity index 100%\nrename from old/A.kt\nrename to new/A.kt\n"
    assert k.parse_changed_lines(pure) == {}
    edited = pure.replace("100%", "90%") + "--- a/old/A.kt\n+++ b/new/A.kt\n@@ -5 +5 @@\n-x\n+y\n"
    changed = k.parse_changed_lines(edited)
    assert changed == {"new/A.kt": {5}}
    assert not k.findings_on_changed_lines([_finding("new/A.kt", 6)], changed)


def test_deleted_lines_and_deleted_files_never_count() -> None:
    only_deleted = f"--- a/{A}\n+++ b/{A}\n@@ -10,3 +9,0 @@\n-a\n-b\n-c\n"
    assert k.parse_changed_lines(only_deleted) == {}
    gone = f"diff --git a/{A} b/{A}\ndeleted file mode 100644\n--- a/{A}\n+++ /dev/null\n@@ -1,3 +0,0 @@\n"
    assert k.parse_changed_lines(gone) == {}


def test_non_kotlin_files_are_ignored() -> None:
    assert k.parse_changed_lines("--- a/x.py\n+++ b/x.py\n@@ -1 +1 @@\n") == {}


def test_crlf_diff_text_parses_the_same() -> None:
    assert k.parse_changed_lines(EDIT.replace("\n", "\r\n")) == k.parse_changed_lines(EDIT)


def test_ktlint_path_forms_still_match() -> None:
    changed = k.parse_changed_lines(EDIT)
    assert k.findings_on_changed_lines([_finding("./" + A, 11)], changed)
    assert k.findings_on_changed_lines([_finding("C:\\work\\" + A.replace("/", "\\"), 11)], changed)


# --- the choice of base commit, on a real throwaway repository ---------------------------


def _repo(tmp_path: Path) -> tuple[Path, list[str]]:
    def git(*a: str) -> str:
        return subprocess.run(
            ["git", "-c", "user.name=t", "-c", "user.email=t@example.com", *a],
            cwd=tmp_path, capture_output=True, text=True, check=True,
        ).stdout.strip()

    git("init", "-q", "-b", "main")
    shas = []
    for i in range(3):
        (tmp_path / "f.txt").write_text(str(i))
        git("add", "f.txt")
        git("commit", "-q", "-m", f"c{i}")
        shas.append(git("rev-parse", "HEAD"))
    return tmp_path, shas


def test_push_uses_before_sha_and_falls_back_to_the_first_parent(tmp_path: Path, monkeypatch) -> None:
    repo, (c0, c1, c2) = _repo(tmp_path)
    monkeypatch.chdir(repo)
    logs: list[str] = []
    assert k.resolve_base("push", "", c0, c2, logs.append) == c0
    assert k.resolve_base("push", "", k.ZERO_SHA, c2, logs.append) == c1
    assert "first parent" in logs[-1]
    assert k.resolve_base("push", "", "f" * 40, c2, logs.append) == c1


def test_pull_request_uses_the_merge_base(tmp_path: Path, monkeypatch) -> None:
    repo, (c0, c1, c2) = _repo(tmp_path)
    monkeypatch.chdir(repo)

    def git(*a: str) -> str:
        return subprocess.run(
            ["git", "-c", "user.name=t", "-c", "user.email=t@example.com", *a],
            cwd=repo, capture_output=True, text=True, check=True,
        ).stdout.strip()

    # main is at c2; the PR branch left main at c1 and has one commit of its own
    git("checkout", "-q", "-b", "pr", c1)
    (repo / "g.txt").write_text("x")
    git("add", "g.txt")
    git("commit", "-q", "-m", "pr")
    head = git("rev-parse", "HEAD")
    logs: list[str] = []
    assert k.resolve_base("pull_request", c2, "", head, logs.append) == c1
    assert "merge base" in logs[-1]
