"""QA-12: the one retry of a Gradle download failure waits first (Maven Central rate-limits the CI runners), in the
emulator job and in the Android lint job; every other failure still fails at once. The tests never really sleep."""
import importlib.util
import os
import re
import subprocess
from pathlib import Path
from types import SimpleNamespace

import pytest

ROOT = Path(__file__).resolve().parent.parent
EMU = (ROOT / ".github" / "workflows" / "emulator-tests.yml").read_text(encoding="utf-8")
TESTS = (ROOT / ".github" / "workflows" / "tests.yml").read_text(encoding="utf-8")
WAIT_SH = ROOT / ".github" / "emulator" / "wait-before-retry.sh"
spec = importlib.util.spec_from_file_location("classify_gradle_failure", ROOT / "tools" / "classify_gradle_failure.py")
cls = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cls)

WAIT_NAME = "Wait before the retry (Maven Central rate limit)"
LINT_FINDING = "> Task :app:lintDebug FAILED\nLint found 1 errors, 0 warnings. First failure:\n\n/x/Foo.kt:3: Error: Hardcoded text [HardcodedText]\n"
LINT_DOWNLOAD = "> Configure project :app\nCould not resolve org.example:lint-lib:1.0.\n   > Could not GET 'https://repo.invalid/x.pom'. Received status code 429 from server: Too Many Requests\n"


def _step(text, name):
    m = re.search(r"^      - name: " + re.escape(name) + r"\n(.*?)(?=^      - name: |\n  [a-z-]+:\n|\Z)", text, re.M | re.S)
    assert m, name
    return m.group(1)


def _job(text, job):
    m = re.search(r"^  " + re.escape(job) + r":\n(.*?)(?=^  [a-z-]+:\n|\Z)", text, re.M | re.S)
    assert m, job
    return m.group(1)


def _if(step):
    c = re.search(r"^        if: (.+)$", step, re.M)
    return c.group(1) if c else None


def _holds(cond, **outs):
    ns = {k: SimpleNamespace(outcome=v[0], outputs=SimpleNamespace(**v[1])) for k, v in outs.items()}
    expr = cond.replace("&&", " and ").replace("||", " or ")
    return bool(eval(expr, {"__builtins__": {}}, {"steps": SimpleNamespace(**ns)}))


def _emu_state(emu1, booted, retry):
    return dict(emu1=(emu1, {}), boot=("", {"booted": booted}), gradlecls=("", {"retry": retry}))


def _lint_state(lint1, retry):
    return dict(lint1=(lint1, {}), lintcls=("", {"retry": retry}))


# ---- the wait value ------------------------------------------------------------------------------------------

def _wait_seconds(text, job):
    m = re.search(r'^      RETRY_WAIT_SECONDS: "(\d+)"$', _job(text, job), re.M)
    assert m, f"{job} has no RETRY_WAIT_SECONDS"
    return int(m.group(1))


@pytest.mark.parametrize("text,job", [(EMU, "emulator"), (TESTS, "android-lint")])
def test_the_wait_is_one_named_variable_in_the_5_to_10_minute_band(text, job):
    assert 300 <= _wait_seconds(text, job) <= 600


def test_both_jobs_use_the_same_wait():
    assert _wait_seconds(EMU, "emulator") == _wait_seconds(TESTS, "android-lint")


def test_every_retry_wait_in_the_two_workflows_is_the_same_600():
    values = re.findall(r'^      RETRY_WAIT_SECONDS: "(\d+)"$', EMU + TESTS, re.M)
    assert len(values) == 4  # the emulator job, Android lint, Release build, Android unit tests
    assert set(values) == {"600"}


def test_the_wait_step_passes_the_variable_not_a_literal():
    for text in (EMU, TESTS):
        run = _step(text, WAIT_NAME)
        assert '"$RETRY_WAIT_SECONDS"' in run
        assert not re.search(r"wait-before-retry\.sh\s+\d", run)


# ---- the emulator job: the wait sits before attempt 2, on the download path only ------------------------------

def test_the_emulator_wait_comes_after_the_classifier_and_before_the_gradle_retry():
    names = re.findall(r"^      - name: (.+)$", EMU, re.M)
    i = names.index(WAIT_NAME)
    assert names.index("Did Gradle fail on attempt 1 before any test ran") < i
    assert i < names.index("Retry the emulator step once (Gradle download failed before any test)")


def test_the_emulator_waits_only_when_the_classifier_says_retry():
    cond = _if(_step(EMU, WAIT_NAME))
    assert _holds(cond, **_emu_state("failure", "true", "true")) is True
    # a real test failure, a green run, a boot timeout, an unknown failure: no wait
    assert _holds(cond, **_emu_state("failure", "true", "false")) is False
    assert _holds(cond, **_emu_state("success", "true", "true")) is False
    assert _holds(cond, **_emu_state("failure", "false", "true")) is False
    assert _holds(cond, **_emu_state("failure", "false", "false")) is False


def test_a_boot_timeout_still_retries_at_once_without_the_wait():
    cond = _if(_step(EMU, WAIT_NAME))
    boot_retry = _if(_step(EMU, "Retry the emulator step once (failure before tests start)"))
    st = _emu_state("failure", "false", "")
    assert _holds(boot_retry, **st) is True and _holds(cond, **st) is False


def test_the_emulator_timeout_leaves_room_for_the_wait_and_a_full_second_attempt():
    minutes = int(re.search(r"^    timeout-minutes: (\d+)$", _job(EMU, "emulator"), re.M).group(1))
    setup, boot1, gradle1, cleanup = 300, 300, 300, 60
    boot2, gradle2, tests2 = 600, 300, 600  # the retry's own boot timeout, plugin resolution, a long test run
    need = setup + boot1 + gradle1 + cleanup + _wait_seconds(EMU, "emulator") + boot2 + gradle2 + tests2
    assert minutes * 60 >= need, (minutes, need)


# ---- the Android lint job ------------------------------------------------------------------------------------

def test_the_lint_job_runs_lint_twice_at_most_with_the_wait_between():
    lint = _job(TESTS, "android-lint")
    names = re.findall(r"^      - name: (.+)$", lint, re.M)
    first, wait, again = "Run Android lint", WAIT_NAME, "Run Android lint once more"
    assert names.index(first) < names.index("Did Gradle fail before lint ran because a download failed") < names.index(wait) < names.index(again)
    assert lint.count(":app:lintDebug") == 2
    assert "continue-on-error: true" in _step(lint, first)


def test_the_lint_retry_runs_only_for_a_download_failure():
    lint = _job(TESTS, "android-lint")
    wait, again = _if(_step(lint, WAIT_NAME)), _if(_step(lint, "Run Android lint once more"))
    fail = _if(_step(lint, "Fail the job on a real lint failure"))
    for cond in (wait, again):
        assert _holds(cond, **_lint_state("failure", "true")) is True
        assert _holds(cond, **_lint_state("failure", "false")) is False  # a lint finding: no wait, no second run
        assert _holds(cond, **_lint_state("success", "true")) is False
    assert _holds(fail, **_lint_state("failure", "false")) is True  # fails at once
    assert _holds(fail, **_lint_state("failure", "true")) is False
    assert _holds(fail, **_lint_state("success", "false")) is False


def test_the_lint_job_reuses_the_shared_script_and_classifier():
    lint = _job(TESTS, "android-lint")
    assert ".github/emulator/run-gradle-tests.sh" in lint
    assert "tools/classify_gradle_failure.py" in lint
    assert ".github/emulator/wait-before-retry.sh" in lint


def test_a_lint_finding_is_classified_do_not_retry(tmp_path):
    none = str(tmp_path / "no-test-results")
    assert cls.should_retry(LINT_FINDING, none) is False
    # even if a download line is also in the log: lint ran, so it is a real finding
    assert cls.should_retry(LINT_DOWNLOAD + LINT_FINDING, none) is False


def test_a_download_failure_before_lint_ran_is_classified_retry(tmp_path):
    assert cls.should_retry(LINT_DOWNLOAD, str(tmp_path / "no-test-results")) is True


def test_the_lint_timeout_leaves_room_for_the_wait():
    minutes = int(re.search(r"^    timeout-minutes: (\d+)$", _job(TESTS, "android-lint"), re.M).group(1))
    need = 300 + 300 + _wait_seconds(TESTS, "android-lint") + 300 + 300  # setup, first failure, wait, plugin resolution, lint run
    assert minutes * 60 >= need


# ---- the wait script (never really sleeps) ---------------------------------------------------------------------

def _stub_sleep(tmp_path):
    stub = tmp_path / "fake-sleep.sh"
    stub.write_text('#!/bin/sh\necho "$@" > "$STUB_OUT"\n', encoding="utf-8")
    return stub


def _run_wait(tmp_path, *args):
    out = tmp_path / "slept.txt"
    env = dict(os.environ, SLEEP_CMD=f"sh {_stub_sleep(tmp_path).as_posix()}", STUB_OUT=str(out))
    # SLEEP_CMD is one word in the script, so give it a wrapper that is a single path
    wrapper = tmp_path / "sleep-wrapper.sh"
    wrapper.write_text(f'#!/bin/sh\nexec sh "{_stub_sleep(tmp_path).as_posix()}" "$@"\n', encoding="utf-8")
    wrapper.chmod(0o755)  # the script execs it directly; a file without the execute bit fails with 126 on Linux
    env["SLEEP_CMD"] = wrapper.as_posix()
    r = subprocess.run(["sh", str(WAIT_SH), *args], capture_output=True, text=True, env=env, cwd=tmp_path)
    return r, (out.read_text().strip() if out.exists() else None)


def test_the_script_logs_one_line_and_sleeps_the_given_seconds(tmp_path):
    r, slept = _run_wait(tmp_path, "420", "a dependency download failed")
    assert r.returncode == 0
    assert slept == "420"
    lines = [l for l in r.stdout.splitlines() if l.strip()]
    assert lines == ["Waiting 420 s before the one retry: a dependency download failed"]


@pytest.mark.parametrize("bad", ["", "abc", "4 20", "-5", "1.5", "42;rm"])
def test_the_script_refuses_a_bad_wait_and_does_not_sleep(tmp_path, bad):
    r, slept = _run_wait(tmp_path, bad, "why")
    assert r.returncode == 2 and slept is None


def test_the_ci_files_are_ascii_only():
    for p in (WAIT_SH, ROOT / ".github" / "workflows" / "tests.yml", ROOT / ".github" / "workflows" / "emulator-tests.yml",
              ROOT / "tools" / "classify_gradle_failure.py"):
        p.read_bytes().decode("ascii")
