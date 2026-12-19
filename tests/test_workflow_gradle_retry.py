"""QA-08 guard: every CI job that runs Gradle retries a refused library download.

Gradle (9.9.3) retries a download that fails with a transient error (HTTP 408, 429, any 5xx, a
dropped connection) up to `org.gradle.internal.repository.max.tentatives` attempts (default 3),
sleeping `org.gradle.internal.repository.initial.backoff` ms (default 1000) before the second
attempt and doubling after each. Compile, lint and test failures are not downloads and are not
retried by this. The setting lives in each workflow job's `env:` (GRADLE_OPTS), never in
android/gradle.properties, so the F-Droid and release builds are untouched.

The second half pins the emulator job's retry rules, which this change must not loosen.
"""
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
WORKFLOWS = ROOT / ".github" / "workflows"
MIN_ATTEMPTS = 6        # waits 2+4+8+16+32 s = 62 s at 2 s initial: rides out a short refusal
MIN_BACKOFF_MS = 1000   # Gradle's own default; lower would shorten the wait it rides out
MAX_WAIT_S = 600        # worst wait per repository stays well inside the 30-60 min job limits

JOB = re.compile(r"^  ([A-Za-z0-9_-]+):\s*$")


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


def _code(lines):
    return [l for l in lines if not l.lstrip().startswith("#")]


def _gradle_opts(lines):
    """The GRADLE_OPTS value of a job-level `env:` (4-space indent), or None."""
    code = _code(lines)
    for i, l in enumerate(code):
        if l == "    env:":
            for e in code[i + 1:]:
                if not e.startswith("      "):
                    break
                m = re.match(r"^      GRADLE_OPTS:\s*(.+?)\s*$", e)
                if m:
                    return m.group(1)
    return None


def _problems_with_opts(opts):
    if opts is None:
        return "no job-level env GRADLE_OPTS"
    a = re.search(r"-Dorg\.gradle\.internal\.repository\.max\.tentatives=(\d+)(?!\d)", opts)
    b = re.search(r"-Dorg\.gradle\.internal\.repository\.initial\.backoff=(\d+)(?!\d)", opts)
    if not a or not b:
        return "GRADLE_OPTS lacks max.tentatives or initial.backoff"
    n, ms = int(a.group(1)), int(b.group(1))
    if n < MIN_ATTEMPTS:
        return f"max.tentatives={n} is below {MIN_ATTEMPTS}"
    if ms < MIN_BACKOFF_MS:
        return f"initial.backoff={ms} is below {MIN_BACKOFF_MS}"
    if ms * (2 ** (n - 1) - 1) / 1000 > MAX_WAIT_S:
        return "the worst wait per repository exceeds the bound"
    return None


def find_problems(workflow_texts):
    """[(file, job, problem)] for every job that calls gradlew without the retry setting."""
    out, seen = [], 0
    for name, text in workflow_texts.items():
        for job, lines in _jobs(text).items():
            if any("gradlew" in l for l in _code(lines)):
                seen += 1
                p = _problems_with_opts(_gradle_opts(lines))
                if p:
                    out.append((name, job, p))
    assert seen, "no job calls gradlew: the guard would pass vacuously"
    return out


def _real():
    return {f.name: f.read_text(encoding="utf-8") for f in sorted(WORKFLOWS.glob("*.y*ml"))}


def test_every_gradle_job_has_the_download_retry_setting():
    assert find_problems(_real()) == []


def test_the_expected_gradle_jobs_are_all_covered():
    covered = {(n, j) for n, t in _real().items() for j, ls in _jobs(t).items()
               if any("gradlew" in l for l in _code(ls))}
    assert covered == {
        ("tests.yml", "android-lint"), ("tests.yml", "release-build"),
        ("tests.yml", "android-unit-tests"), ("codeql.yml", "analyze"),
        ("emulator-tests.yml", "emulator"),
    }


def test_the_retry_setting_is_not_in_gradle_properties():
    props = (ROOT / "android" / "gradle.properties").read_text(encoding="utf-8")
    assert "org.gradle.internal.repository" not in props


def test_nothing_wraps_gradlew_in_a_retry():
    for name, text in _real().items():
        for l in _code(text.splitlines()):
            if "gradlew" in l:
                assert "||" not in l and "retry" not in l.lower(), (name, l.strip())
        assert "nick-fields/retry" not in text and "wretry" not in text, name


# ---- the checker itself must reject the bad forms (negative tests) -----------------------------

_GOOD = ("-Dorg.gradle.internal.repository.max.tentatives=8 "
         "-Dorg.gradle.internal.repository.initial.backoff=2000")


def _wf(env_lines):
    return "jobs:\n  build:\n    runs-on: x\n" + env_lines + "    steps:\n      - run: ./gradlew test\n"


def test_checker_accepts_the_good_form():
    t = _wf("    env:\n      GRADLE_OPTS: " + _GOOD + "\n")
    assert find_problems({"w.yml": t}) == []


def test_checker_rejects_missing_or_weak_settings():
    bad = [
        "",                                                                          # no env
        "    env:\n      OTHER: 1\n",                                                  # no GRADLE_OPTS
        "    env:\n      GRADLE_OPTS: -Xmx1g\n",                                       # unrelated
        "    env:\n      GRADLE_OPTS: " + _GOOD.replace("tentatives=8", "tentatives=3") + "\n",
        "    env:\n      GRADLE_OPTS: " + _GOOD.replace("backoff=2000", "backoff=100") + "\n",
        "    env:\n      GRADLE_OPTS: " + _GOOD.replace("tentatives=8", "tentatives=30") + "\n",
        "    # env:\n    #   GRADLE_OPTS: " + _GOOD + "\n",                              # commented out
        "    steps0:\n      GRADLE_OPTS: " + _GOOD + "\n",                              # not an env
    ]
    for env in bad:
        assert find_problems({"w.yml": _wf(env)}), env


def test_checker_ignores_a_job_without_gradle():
    t = "jobs:\n  py:\n    runs-on: x\n    steps:\n      - run: pytest\n  g:\n    runs-on: x\n" \
        "    env:\n      GRADLE_OPTS: " + _GOOD + "\n    steps:\n      - run: ./gradlew t\n"
    assert find_problems({"w.yml": t}) == []


# ---- the emulator job's no-retry-on-real-failure rules must stay exactly as they are -----------

def _emu():
    return (WORKFLOWS / "emulator-tests.yml").read_text(encoding="utf-8")


def _step(name):
    text = _emu()
    m = re.search(r"^      - name: " + re.escape(name) + r"\n(.*?)(?=^      - name: |\Z)", text, re.M | re.S)
    assert m, name
    return m.group(1)


def test_emulator_fails_the_job_on_a_real_test_failure_unchanged():
    s = _step("Fail the job on a real test failure")
    assert "if: steps.emu1.outcome == 'failure' && steps.boot.outputs.booted == 'true'" in s
    assert "exit 1" in s


def test_emulator_retry_only_before_the_tests_start_unchanged():
    s = _step("Retry the emulator step once (failure before tests start)")
    assert "if: steps.emu1.outcome == 'failure' && steps.boot.outputs.booted == 'false'" in s
    assert "booted == 'true'" not in s
    first = _step("Run the instrumented tests on the emulator")
    assert "continue-on-error: true" in first
    assert first.index("touch \"$RUNNER_TEMP/emulator-booted\"") < first.index("./gradlew")
    boot = _step("Did the emulator boot on attempt 1")
    assert "if: steps.emu1.outcome == 'failure'" in boot
    assert 'echo "booted=true" >> "$GITHUB_OUTPUT"' in boot


def test_emulator_job_name_and_timeouts_unchanged():
    t = _emu()
    assert "name: Android emulator tests (API ${{ matrix.api-level }})" in t
    assert "timeout-minutes: 53" in t  # QA-12: 40 -> 50 for the retry wait, 50 -> 53 for the 600 s wait
    assert "emulator-boot-timeout: 300" in t and "emulator-boot-timeout: 600" in t


def test_tests_yml_gradle_job_names_and_timeouts_are_pinned():
    # QA-12 parts 2 and 3: the 600 s retry wait adds 3 min to each job (lint and release 30 -> 33, unit tests 35 -> 38).
    t = _real()["tests.yml"]
    for job, name, minutes in (
        ("android-lint", "Android lint", 33),
        ("release-build", "Release build (unsigned, R8)", 33),
        ("android-unit-tests", "Android unit tests (Kotlin)", 38),
    ):
        body = _jobs(t)[job]
        text = "\n".join(body)
        assert f"    name: {name}" in text, job
        assert f"    timeout-minutes: {minutes}" in text, job
