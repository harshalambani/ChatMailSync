"""QA-13 guard: every gradle/actions/setup-gradle step sets `cache-cleanup: never`.

The action's default clean-up deletes, at the end of each job, every cached library the job did not
use, then saves the cache. Jobs then swing between two saved sets and re-download thousands of files
per run, which Maven Central answers with 429s. The setting must be `never` on every such step.
Text-based (no YAML library needed); comments never count; a run with no setup-gradle step fails.
"""
import re
from pathlib import Path

WORKFLOWS = Path(__file__).resolve().parent.parent / ".github" / "workflows"
SETUP = "gradle/actions/setup-gradle@"


def _strip(line):
    return re.sub(r"(^|\s)#.*$", "", line).rstrip()


def _steps(text):
    """Yield each step (list of comment-stripped lines) of a workflow text."""
    lines = [_strip(l) for l in text.splitlines()]
    cur, indent = None, None
    for line in lines:
        m = re.match(r"^(\s*)-\s", line)
        if m and (indent is None or len(m.group(1)) <= indent):
            if cur is not None:
                yield cur
            cur, indent = [line], len(m.group(1))
        elif cur is not None:
            if line.strip() and len(line) - len(line.lstrip()) <= indent and not m:
                yield cur
                cur, indent = None, None
            else:
                cur.append(line)
    if cur is not None:
        yield cur


def problems(name, text):
    """(file, problem) for every setup-gradle step without `cache-cleanup: never`; [] if none; a
    file is only judged on the steps it has."""
    out = []
    for step in _steps(text):
        if not any(SETUP in l and re.search(r"\buses:", l) for l in step):
            continue
        in_with, val = False, None
        for l in step:
            if re.match(r"^\s*with:\s*$", l):
                in_with = True
            elif in_with:
                m = re.match(r"^\s+cache-cleanup:\s*(\S+)\s*$", l)
                if m:
                    val = m.group(1).strip("'\"")
        if val != "never":
            out.append((name, f"cache-cleanup is {val!r}, must be 'never'"))
    return out


def count_steps(text):
    return sum(1 for s in _steps(text) if any(SETUP in l for l in s))


def _all():
    return [(f.name, f.read_text(encoding="utf-8")) for f in sorted(WORKFLOWS.glob("*.y*ml"))]


def test_a_setup_gradle_step_exists_so_the_guard_cannot_pass_on_nothing():
    assert sum(count_steps(t) for _, t in _all()) >= 5


def test_every_setup_gradle_step_has_cache_cleanup_never():
    bad = [p for n, t in _all() for p in problems(n, t)]
    assert not bad, f"setup-gradle steps without cache-cleanup: never: {bad}"


# --- negatives on small made-up workflow text --------------------------------------------------
U = "      - name: Set up Gradle\n        uses: gradle/actions/setup-gradle@" + "0" * 40 + " # v5.0.2\n"
OK = U + "        with:\n          cache-cleanup: never\n"


def test_good_step_passes():
    assert problems("x", "steps:\n" + OK) == []
    assert problems("x", "steps:\n" + OK + "      - name: Next\n        run: echo hi\n") == []


def test_no_with_block_is_reported():
    assert len(problems("x", "steps:\n" + U)) == 1


def test_missing_setting_is_reported():
    assert len(problems("x", "steps:\n" + U + "        with:\n          gradle-version: 9\n")) == 1


def test_on_success_is_reported():
    assert len(problems("x", "steps:\n" + U + "        with:\n          cache-cleanup: on-success\n")) == 1


def test_always_is_reported():
    assert len(problems("x", "steps:\n" + U + "        with:\n          cache-cleanup: always\n")) == 1


def test_setting_only_in_a_comment_is_reported():
    t = "steps:\n" + U + "        with:\n          # cache-cleanup: never\n"
    assert len(problems("x", t)) == 1
    t = "steps:\n" + U + "        # cache-cleanup: never\n"
    assert len(problems("x", t)) == 1


def test_setting_on_a_different_step_is_reported():
    other = "      - name: Other\n        uses: actions/checkout@" + "1" * 40 + " # v4\n        with:\n          cache-cleanup: never\n"
    assert len(problems("x", "steps:\n" + U + other)) == 1
    assert len(problems("x", "steps:\n" + other + U)) == 1


def test_two_steps_one_bad_reports_exactly_one():
    assert len(problems("x", "steps:\n" + OK + U)) == 1
