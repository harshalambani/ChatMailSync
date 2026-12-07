"""QA-07: run ktlint, and fail only on findings that sit on lines a change touched.

Usage (from the repository root):

    python tools/ktlint_changed_lines.py --ktlint PATH_TO_KTLINT_JAR \
        --event pull_request --base-sha BASE --head-sha HEAD
    python tools/ktlint_changed_lines.py --ktlint PATH --event push \
        --before-sha BEFORE --head-sha HEAD
    python tools/ktlint_changed_lines.py --ktlint PATH --event local   # vs origin/main

Why a diff filter and not a baseline file: ktlint's baseline matches a finding by file,
line and column, so editing a file shifts lines and revives old findings (D259). Here
no baseline exists. A finding counts only when its line is a line the change added or
changed. Old findings on untouched lines never fail a PR.

Known limit: a rule that reports on an UNCHANGED line because of a change next to it
(for example indentation of a following line, or a trailing comma after an appended
argument) is not caught. That is the price of "only lines a PR touched".

Standard library only. ktlint is run as `java -jar`, so it works on Windows and Linux.
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
from pathlib import Path

ZERO_SHA = "0" * 40
KOTLIN_SUFFIXES = (".kt", ".kts")
_HUNK = re.compile(r"^@@ -\d+(?:,\d+)? \+(\d+)(?:,(\d+))? @@")


def parse_changed_lines(diff_text: str) -> dict[str, set[int]]:
    """Map each Kotlin file's NEW path to the set of its added or changed line numbers.

    Reads `git diff -U0` output. Deleted lines never count (they no longer exist). A new
    file counts whole (its single hunk covers every line). A pure rename has no hunk, so
    it contributes nothing: only the lines that changed are checked, compared against the
    old path by git itself. A deleted file (`+++ /dev/null`) contributes nothing. CRLF
    line endings in the diff text are tolerated.
    """
    changed: dict[str, set[int]] = {}
    current: str | None = None
    for raw in diff_text.splitlines():
        line = raw.rstrip("\r")
        if line.startswith("+++ "):
            target = line[4:]
            if target == "/dev/null":
                current = None
            else:
                path = target[2:] if target.startswith("b/") else target
                path = path.strip('"')
                current = path if path.endswith(KOTLIN_SUFFIXES) else None
            continue
        if current is None:
            continue
        m = _HUNK.match(line)
        if m:
            start = int(m.group(1))
            count = 1 if m.group(2) is None else int(m.group(2))
            if count > 0:
                changed.setdefault(current, set()).update(range(start, start + count))
    return changed


def findings_on_changed_lines(report: list[dict], changed: dict[str, set[int]]) -> list[tuple[str, int, int, str, str]]:
    """Filter a ktlint JSON report to the findings that sit on a changed line."""
    out = []
    for entry in report:
        path = entry["file"].replace("\\", "/")
        lines = changed.get(path)
        if lines is None:
            # ktlint may print an absolute or ./ path; match on the repo-relative tail.
            for known, known_lines in changed.items():
                if path == "./" + known or path.endswith("/" + known):
                    lines = known_lines
                    break
        if not lines:
            continue
        for err in entry["errors"]:
            if err["line"] in lines:
                out.append((path, err["line"], err["column"], err["rule"], err["message"]))
    return out


def _git(*args: str) -> subprocess.CompletedProcess:
    return subprocess.run(["git", *args], capture_output=True, text=True)


def _reachable(sha: str) -> bool:
    return sha != ZERO_SHA and _git("cat-file", "-e", sha + "^{commit}").returncode == 0


def resolve_base(event: str, base_sha: str, before_sha: str, head_sha: str, log=print) -> str:
    """The commit to diff against, and say which rule picked it."""
    if event == "pull_request":
        r = _git("merge-base", base_sha, head_sha)
        if r.returncode != 0:
            raise SystemExit(f"cannot find the merge base of {base_sha} and {head_sha} (fetch-depth 0 needed)")
        base = r.stdout.strip()
        log(f"base: merge base of the PR base {base_sha[:7]} and head {head_sha[:7]} = {base[:7]}")
        return base
    if event == "push":
        if _reachable(before_sha):
            log(f"base: the commit before the push, {before_sha[:7]}")
            return before_sha
        r = _git("rev-parse", head_sha + "^1")
        if r.returncode != 0:
            raise SystemExit(f"no usable base: {before_sha[:7]} is unreachable and {head_sha[:7]} has no parent")
        log(f"base: before-sha {before_sha[:7]} is zero or unreachable, so the first parent {r.stdout.strip()[:7]}")
        return r.stdout.strip()
    r = _git("merge-base", "origin/main", head_sha)
    if r.returncode != 0:
        raise SystemExit("cannot find the merge base with origin/main (git fetch origin first)")
    log(f"base: merge base with origin/main = {r.stdout.strip()[:7]}")
    return r.stdout.strip()


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--ktlint", required=True, help="path to the ktlint 1.8.0 jar")
    ap.add_argument("--event", choices=["pull_request", "push", "local"], default="local")
    ap.add_argument("--base-sha", default="")
    ap.add_argument("--before-sha", default="")
    ap.add_argument("--head-sha", default="HEAD")
    args = ap.parse_args(argv)

    base = resolve_base(args.event, args.base_sha, args.before_sha, args.head_sha)
    # --no-renames is NOT used: with renames on, a moved file is compared against its old path.
    diff = _git("diff", "-U0", "--no-color", "-M", "--diff-filter=ACMR", base, args.head_sha, "--", "*.kt", "*.kts")
    if diff.returncode != 0:
        print(diff.stderr, file=sys.stderr)
        return 2
    changed = parse_changed_lines(diff.stdout)
    files = sorted(changed)
    if not files:
        print("ktlint: no Kotlin lines changed, nothing to check")
        return 0
    print(f"ktlint: {sum(len(v) for v in changed.values())} changed line(s) in {len(files)} file(s)")

    # The working tree must hold the head commit (CI checks it out; locally, commit first).
    run = subprocess.run(
        ["java", "-jar", args.ktlint, "--reporter=json", "--relative", *files],
        capture_output=True,
        text=True,
    )
    if run.returncode not in (0, 1):
        print(run.stdout, run.stderr, file=sys.stderr)
        print(f"ktlint itself failed (exit {run.returncode})", file=sys.stderr)
        return 2
    try:
        # ktlint may print log lines before the JSON; the report starts at the first "[" in column 0.
        start = re.search(r"^\[", run.stdout, re.M)
        report = json.loads(run.stdout[start.start():]) if start else json.loads("[]" if run.returncode == 0 else "x")
    except json.JSONDecodeError:
        print(run.stdout, run.stderr, file=sys.stderr)
        print("ktlint printed no readable JSON report", file=sys.stderr)
        return 2

    bad = findings_on_changed_lines(report, changed)
    for path, line, col, rule, message in bad:
        print(f"{path}:{line}:{col}: {message} ({rule})")
    if bad:
        print(f"ktlint: {len(bad)} finding(s) on changed lines")
        return 1
    print("ktlint: no findings on changed lines")
    return 0


if __name__ == "__main__":
    sys.exit(main())
