"""QA-14 guard: the names of the CI checks that GitHub's rule for main asks for.

GitHub's rule for main asks for ten checks BY NAME. Nine come from the jobs of the three workflows;
"CodeQL" comes from GitHub's own code scanning, not from a job, so the repository cannot check it.
Two things can go wrong without a word, and this file guards both:

 - A renamed job, a dropped API level or a path filter on a workflow: the check never reports and
   every pull request waits for ever.
 - A job that is skipped (a job-level `if:` that is false, or `needs:` on a job that did not run):
   GitHub counts a skipped check as passed, so the rule would let through a pull request that
   nothing tested.

Only the standard library is used (the dev requirements hold no YAML reader), so the workflow files
are read with regular expressions, like the other workflow tests do.
"""
import itertools
import re
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent
WORKFLOWS = ROOT / ".github" / "workflows"
AGENTS = ROOT / "AGENTS.md"

EXPECTED = [
    "Analyze (java-kotlin)",
    "Analyze (python)",
    "Android emulator tests (API 30)",
    "Android emulator tests (API 34)",
    "Android lint",
    "Android unit tests (Kotlin)",
    "Kotlin format (changed lines)",
    "Linux (3.13, matches Chaquopy)",
    "Release build (unsigned, R8)",
]
# Comes from GitHub's own code scanning, not from a job of a workflow file.
CODEQL = "CodeQL"

WHAT_TO_DO = (
    "GitHub's rule for main asks for these checks by name. A new or renamed check needs that rule "
    "changed in the same step (repository Settings > Rules > Rulesets, the maintainer only)."
)

# Copied from test_workflow_gradle_retry.py (no test imports from another one).
JOB = re.compile(r"^  ([A-Za-z0-9_-]+):\s*$")
PLACEHOLDER = re.compile(r"\$\{\{\s*([^}]*?)\s*\}\}")


def _jobs(text):
    """{job id: its lines}, for the top-level `jobs:` mapping."""
    lines = text.splitlines()
    start = next(i for i, l in enumerate(lines) if l.rstrip() == "jobs:")
    jobs, cur = {}, None
    for l in lines[start + 1:]:
        if l and not l.startswith(" "):
            break
        m = JOB.match(l)
        if m:
            cur = m.group(1)
            jobs[cur] = []
        elif cur is not None:
            jobs[cur].append(l)
    return jobs


def _indent(line):
    return len(line) - len(line.lstrip(" "))


def _code(lines):
    return [l for l in lines if l.strip() and not l.lstrip().startswith("#")]


def _value(raw):
    v = raw.split(" #")[0].strip()
    if len(v) >= 2 and v[0] == v[-1] and v[0] in "\"'":
        v = v[1:-1]
    return v


def _matrix(lines):
    """The job's own matrix as a list of {key: value} combinations ([{}] when it has none)."""
    code = _code(lines)
    start = next((i for i, l in enumerate(code) if re.match(r"^      matrix:\s*$", l)), None)
    if start is None:
        return [{}]
    block = []
    for l in code[start + 1:]:
        if _indent(l) <= 6:
            break
        block.append(l)
    axes, include, cur, in_include = {}, [], None, False
    for l in block:
        s = l.strip()
        if _indent(l) == 8 and re.match(r"^include:\s*$", s):
            in_include = True
            continue
        if in_include and s.startswith("- "):
            cur = {}
            include.append(cur)
            s = s[2:]
        elif _indent(l) == 8:
            in_include = False
        if in_include:
            k, _, v = s.partition(":")
            cur[k.strip()] = _value(v)
        else:
            k, _, v = s.partition(":")
            v = v.strip()
            if v.startswith("["):
                axes[k.strip()] = [_value(x) for x in v.strip("[]").split(",") if x.strip()]
            else:
                axes[k.strip()] = [_value(v)]
    if axes and include:
        raise ValueError("a matrix with both lists and include: is not read by this guard")
    if include:
        return include
    if not axes:
        return [{}]
    keys = list(axes)
    return [dict(zip(keys, vals)) for vals in itertools.product(*(axes[k] for k in keys))]


def check_names(text, where="workflow"):
    """The check names the jobs of one workflow file give, matrix placeholders filled in.

    A job without `name:` gives its id. A placeholder that cannot be filled in raises ValueError
    naming the file and the job: the guard never skips or guesses."""
    names = []
    for job, lines in _jobs(text).items():
        code = _code(lines)
        raw = next((_value(l.strip()[len("name:"):]) for l in code
                    if _indent(l) == 4 and l.strip().startswith("name:")), None)
        if raw is None:
            names.append(job)
            continue
        for combo in _matrix(lines):
            def fill(m):
                expr = m.group(1)
                key = expr[len("matrix."):] if expr.startswith("matrix.") else None
                if key is None or key not in combo:
                    raise ValueError("%s, job %s: the placeholder ${{ %s }} in the name has no value in the job's matrix"
                                     % (where, job, expr))
                return combo[key]
            names.append(PLACEHOLDER.sub(fill, raw))
    return names


def workflow_problems(text, where="workflow"):
    """What in one workflow file would make a required check not report, or report without running."""
    out = []
    lines = text.splitlines()
    start = next((i for i, l in enumerate(lines) if re.match(r"^  pull_request:\s*$", l)), None)
    if start is None:
        out.append("%s: no pull_request trigger" % where)
    else:
        block = []
        for l in lines[start + 1:]:
            if l.strip() and not l.lstrip().startswith("#") and _indent(l) <= 2:
                break
            if l.strip() and not l.lstrip().startswith("#"):
                block.append(l)
        for l in block:
            key = l.strip().split(":")[0]
            if _indent(l) == 4 and key in ("paths", "paths-ignore", "branches-ignore", "types"):
                out.append("%s: pull_request has a '%s' filter, so the check can stay missing" % (where, key))
            if _indent(l) == 4 and key == "branches" and _value(l.strip()[len("branches:"):]) != "[main]":
                out.append("%s: pull_request does not name only main: %s" % (where, l.strip()))
    for job, jl in _jobs(text).items():
        for l in _code(jl):
            if _indent(l) == 4 and re.match(r"^(if|needs):", l.strip()):
                out.append("%s, job %s: job-level '%s' lets GitHub skip the job and count it as passed"
                           % (where, job, l.strip().split(":")[0]))
    return out


def name_problems(names):
    out = []
    for n in EXPECTED:
        if n not in names:
            out.append("missing check: " + n)
    for n in sorted(set(names)):
        if n not in EXPECTED:
            out.append("unexpected check: " + n)
        elif names.count(n) > 1:
            out.append("check given twice: " + n)
    return out


def _real():
    return {f.name: f.read_text(encoding="utf-8") for f in sorted(WORKFLOWS.glob("*.y*ml"))}


def _all_names(files):
    out = []
    for name, text in files.items():
        out += check_names(text, name)
    return out


def _agents_list():
    text = AGENTS.read_text(encoding="utf-8")
    sec = text.split("## Build and test (matches CI)", 1)[1].split("\n## ", 1)[0]
    return [m.group(1) for m in re.finditer(r"^- `([^`]+)`\s*$", sec, re.M)]


# ---- the real files ----------------------------------------------------------------------------

def test_the_three_workflows_give_exactly_the_expected_check_names():
    files = _real()
    assert sorted(files) == ["codeql.yml", "emulator-tests.yml", "tests.yml"]
    assert name_problems(_all_names(files)) == [], WHAT_TO_DO


def test_no_workflow_has_a_filter_or_a_skippable_job():
    for name, text in _real().items():
        assert workflow_problems(text, name) == [], name


def test_a_step_level_if_is_in_use_and_is_not_reported():
    text = _real()["codeql.yml"]
    assert "        if: matrix.language == 'java-kotlin'" in text
    assert workflow_problems(text, "codeql.yml") == []


def test_agents_md_lists_the_ten_checks():
    assert sorted(_agents_list()) == sorted(EXPECTED + [CODEQL]), WHAT_TO_DO


# ---- the checker finds each change (real text, one replacement, asserted to have happened) -------

def _mut(text, old, new):
    assert text.count(old) == 1, "the replacement must hit exactly once: %r" % old
    return text.replace(old, new)


def _names_after(file, old, new):
    files = dict(_real())
    files[file] = _mut(files[file], old, new)
    return name_problems(_all_names(files))


def _show(label, problems):
    print("%s -> %s" % (label, "; ".join(problems)))
    assert problems, label


def test_a_renamed_job_is_reported():
    p = _names_after("tests.yml", "    name: Android lint\n", "    name: Android lint (renamed)\n")
    _show("renamed job", p)
    assert "missing check: Android lint" in p and "unexpected check: Android lint (renamed)" in p


def test_a_dropped_api_level_is_reported():
    p = _names_after("emulator-tests.yml", "api-level: [30, 34]", "api-level: [34]")
    _show("dropped API level", p)
    assert p == ["missing check: Android emulator tests (API 30)"]


def test_an_added_api_level_is_reported():
    p = _names_after("emulator-tests.yml", "api-level: [30, 34]", "api-level: [30, 34, 35]")
    _show("added API level", p)
    assert p == ["unexpected check: Android emulator tests (API 35)"]


def test_a_renamed_include_entry_is_reported():
    p = _names_after("tests.yml", "- name: Linux (3.13, matches Chaquopy)", "- name: Linux (3.14, matches Chaquopy)")
    _show("renamed include entry", p)
    assert "missing check: Linux (3.13, matches Chaquopy)" in p


def test_a_dropped_language_is_reported():
    p = _names_after("codeql.yml", "          - language: python\n            build-mode: none\n", "")
    _show("dropped language", p)
    assert p == ["missing check: Analyze (python)"]


def test_an_added_job_is_reported():
    files = dict(_real())
    files["tests.yml"] = files["tests.yml"].rstrip("\n") + "\n\n  extra:\n    name: Extra check\n    runs-on: ubuntu-latest\n"
    p = name_problems(_all_names(files))
    _show("added job", p)
    assert p == ["unexpected check: Extra check"]


def test_a_job_without_a_name_gives_its_id():
    files = dict(_real())
    files["tests.yml"] = files["tests.yml"].rstrip("\n") + "\n\n  extra:\n    runs-on: ubuntu-latest\n"
    p = name_problems(_all_names(files))
    _show("job without name", p)
    assert p == ["unexpected check: extra"]


def test_a_removed_job_is_reported():
    files = dict(_real())
    t = files["tests.yml"]
    a, b = t.index("  android-lint:\n"), t.index("  release-build:\n")
    assert a < b
    files["tests.yml"] = t[:a] + t[b:]
    p = name_problems(_all_names(files))
    _show("removed job", p)
    assert p == ["missing check: Android lint"]


def test_a_check_given_twice_is_reported():
    files = dict(_real())
    files["tests.yml"] = _mut(files["tests.yml"], "    name: Android lint\n", "    name: Release build (unsigned, R8)\n")
    p = name_problems(_all_names(files))
    _show("check given twice", p)
    assert "check given twice: Release build (unsigned, R8)" in p


def test_a_placeholder_without_a_value_fails_with_the_file_and_the_job():
    text = _mut(_real()["emulator-tests.yml"], "API ${{ matrix.api-level }})", "API ${{ matrix.api_level }})")
    with pytest.raises(ValueError) as exc:
        check_names(text, "emulator-tests.yml")
    print("placeholder without a value -> %s" % exc.value)
    assert "emulator-tests.yml" in str(exc.value) and "emulator" in str(exc.value) and "api_level" in str(exc.value)


def test_a_path_filter_on_pull_request_is_reported():
    text = _mut(_real()["tests.yml"], "  pull_request:\n    branches: [main]\n",
                "  pull_request:\n    branches: [main]\n    paths:\n      - android/**\n")
    p = workflow_problems(text, "tests.yml")
    _show("paths under pull_request", p)
    assert "'paths'" in p[0]


@pytest.mark.parametrize("key", ["paths-ignore", "branches-ignore", "types"])
def test_the_other_filters_on_pull_request_are_reported(key):
    text = _mut(_real()["tests.yml"], "  pull_request:\n    branches: [main]\n",
                "  pull_request:\n    branches: [main]\n    %s: [x]\n" % key)
    p = workflow_problems(text, "tests.yml")
    _show(key + " under pull_request", p)
    assert "'%s'" % key in p[0]


def test_a_missing_pull_request_trigger_is_reported():
    text = _mut(_real()["tests.yml"], "  pull_request:\n    branches: [main]\n", "")
    p = workflow_problems(text, "tests.yml")
    _show("pull_request removed", p)
    assert p == ["tests.yml: no pull_request trigger"]


def test_another_branch_on_pull_request_is_reported():
    text = _mut(_real()["tests.yml"], "  pull_request:\n    branches: [main]", "  pull_request:\n    branches: [dev]")
    p = workflow_problems(text, "tests.yml")
    _show("branches changed", p)
    assert "does not name only main" in p[0]


def test_a_job_level_if_is_reported():
    text = _mut(_real()["tests.yml"], "    name: Android lint\n", "    name: Android lint\n    if: github.event_name == 'push'\n")
    p = workflow_problems(text, "tests.yml")
    _show("job-level if", p)
    assert p == ["tests.yml, job android-lint: job-level 'if' lets GitHub skip the job and count it as passed"]


def test_a_job_level_needs_is_reported():
    text = _mut(_real()["tests.yml"], "    name: Android lint\n", "    name: Android lint\n    needs: release-build\n")
    p = workflow_problems(text, "tests.yml")
    _show("job-level needs", p)
    assert "job-level 'needs'" in p[0]


def test_a_step_level_if_is_not_reported():
    text = _mut(_real()["tests.yml"], "    name: Android lint\n", "    name: Android lint\n")
    text = text.replace("      - name: Check out\n", "      - name: Check out\n        if: always()\n", 1)
    assert "        if: always()\n" in text
    assert workflow_problems(text, "tests.yml") == []
