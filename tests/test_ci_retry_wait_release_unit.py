"""QA-12 part 2: the Release build and Android unit tests jobs get the same classify, wait and retry as Android lint.

A dependency download that fails before any work started (a Maven Central 429, "Repository MavenRepo is disabled")
waits RETRY_WAIT_SECONDS and runs once more. A compile error, a failing unit test, or any failure after work started
fails the job at once with no wait. A second 429 on the retry fails the job: there is no third run.
"""
import importlib.util
import os
import re
import subprocess
from pathlib import Path
from types import SimpleNamespace

import pytest

ROOT = Path(__file__).resolve().parent.parent
TESTS = (ROOT / ".github" / "workflows" / "tests.yml").read_text(encoding="utf-8")
WAIT_SH = ROOT / ".github" / "emulator" / "wait-before-retry.sh"
spec = importlib.util.spec_from_file_location("classify_gradle_failure", ROOT / "tools" / "classify_gradle_failure.py")
cls = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cls)

WAIT_NAME = "Wait before the retry (Maven Central rate limit)"
# job id -> (job name, step id of attempt 1, step id of the classifier, attempt 1 name, classifier name, retry name, fail name, timeout)
JOBS = {
    "release-build": dict(
        name="Release build (unsigned, R8)", first="release1", cls="releasecls",
        first_name="Build the unsigned release APK",
        cls_name="Did Gradle fail before the build started because a download failed",
        again="Build the unsigned release APK once more",
        fail="Fail the job on a real release build failure", minutes=33, gradle=":app:assembleRelease",
    ),
    "android-unit-tests": dict(
        name="Android unit tests (Kotlin)", first="unit1", cls="unitcls",
        first_name="Run Kotlin unit tests",
        cls_name="Did Gradle fail before any work started because a download failed",
        again="Run Kotlin unit tests once more",
        fail="Fail the job on a real unit test or compile failure", minutes=38, gradle=":app:testDebugUnitTest :core:test",
    ),
}

# What CI printed on 19 Dec when Central refused the Kotlin standard library at configuration time (placeholder paths).
CENTRAL_429 = """FAILURE: Build failed with an exception.

* What went wrong:
A problem occurred configuring root project 'Demo'.
> Could not resolve all artifacts for configuration 'classpath'.
   > Could not resolve org.jetbrains.kotlin:kotlin-stdlib:2.4.21.
     Required by: project :
      > Could not resolve org.jetbrains.kotlin:kotlin-stdlib:2.4.21.
         > Could not get resource 'https://repo.invalid/kotlin-stdlib-2.4.21.pom'.
            > Could not GET 'https://repo.invalid/kotlin-stdlib-2.4.21.pom'. Received status code 429 from server: Too Many Requests
Caused by: Repository MavenRepo is disabled due to earlier error below:
"""
DISABLED_ONLY = "Repository MavenRepo is disabled due to earlier error below:\nCould not GET 'https://repo.invalid/x.pom'. Received status code 429\n"
COMPILE_ERROR = "> Task :app:compileDebugKotlin FAILED\ne: file:///x/Foo.kt:3:1 Unresolved reference: bar\nBUILD FAILED in 40s\n"
JAVAC_ERROR = "> Task :app:compileDebugJavaWithJavac FAILED\n/x/Foo.java:3: error: cannot find symbol\n"
R8_ERROR = "> Task :app:minifyReleaseWithR8 FAILED\nERROR: R8: Missing class com.example.Gone\n"
UNIT_FAILURE = "> Task :app:testDebugUnitTest FAILED\n\nSomeTest > aTest FAILED\n    java.lang.AssertionError: expected 1 but was 2\n\n41 tests completed, 1 failed\n"
UNIT_SUMMARY_ONLY = "41 tests completed, 1 failed\n"
NONE = "no-test-results"


def _job(job):
    m = re.search(r"^  " + re.escape(job) + r":\n(.*?)(?=^  [a-z-]+:\n|\Z)", TESTS, re.M | re.S)
    assert m, job
    return m.group(1)


def _step(job, name):
    m = re.search(r"^      - name: " + re.escape(name) + r"\n(.*?)(?=^      - name: |^      # |\Z)", _job(job), re.M | re.S)
    assert m, (job, name)
    return m.group(1)


def _if(step):
    c = re.search(r"^        if: (.+)$", step, re.M)
    return c.group(1) if c else None


def _holds(cond, first, cls_id, first_out, retry):
    steps = SimpleNamespace(**{
        first: SimpleNamespace(outcome=first_out),
        cls_id: SimpleNamespace(outputs=SimpleNamespace(retry=retry)),
    })
    expr = cond.replace("&&", " and ").replace("||", " or ")
    return bool(eval(expr, {"__builtins__": {}}, {"steps": steps}))


def _runs(job, first_out, retry):
    j = JOBS[job]
    out = {}
    for label, name in (("cls", j["cls_name"]), ("wait", WAIT_NAME), ("again", j["again"]), ("fail", j["fail"])):
        out[label] = _holds(_if(_step(job, name)), j["first"], j["cls"], first_out, retry)
    return out


# ---- the classifier, on the logs these two jobs print ------------------------------------------------------------

@pytest.mark.parametrize("log", [CENTRAL_429, DISABLED_ONLY])
def test_a_429_or_a_disabled_repository_before_work_started_is_retried(log, tmp_path):
    assert cls.should_retry(log, str(tmp_path / NONE)) is True


@pytest.mark.parametrize("log", [COMPILE_ERROR, JAVAC_ERROR, R8_ERROR, UNIT_FAILURE, UNIT_SUMMARY_ONLY])
def test_a_real_compile_unit_test_or_r8_failure_is_not_retried(log, tmp_path):
    assert cls.should_retry(log, str(tmp_path / NONE)) is False


@pytest.mark.parametrize("log", [COMPILE_ERROR, JAVAC_ERROR, R8_ERROR, UNIT_FAILURE])
def test_a_download_line_after_work_started_is_not_retried(log, tmp_path):
    assert cls.should_retry(log + DISABLED_ONLY, str(tmp_path / NONE)) is False
    assert cls.should_retry(CENTRAL_429 + log, str(tmp_path / NONE)) is False


def test_a_task_header_alone_is_not_work_started(tmp_path):
    # Gradle prints "> Task :x FAILED" when resolving that task's inputs fails, so it must still retry.
    assert cls.should_retry("> Task :app:compileDebugKotlin FAILED\n" + CENTRAL_429, str(tmp_path / NONE)) is True
    assert cls.should_retry("> Task :app:testDebugUnitTest FAILED\n" + DISABLED_ONLY, str(tmp_path / NONE)) is True


def test_an_unknown_failure_is_not_retried(tmp_path):
    assert cls.should_retry("BUILD FAILED\nsomething else\n", str(tmp_path / NONE)) is False


# ---- the workflow: names, timeouts, steps -------------------------------------------------------------------------

@pytest.mark.parametrize("job", sorted(JOBS))
def test_the_job_name_and_timeout_are_pinned(job):
    body = _job(job)
    assert f"    name: {JOBS[job]['name']}\n" in body
    assert f"    timeout-minutes: {JOBS[job]['minutes']}\n" in body


@pytest.mark.parametrize("job", sorted(JOBS))
def test_the_wait_variable_is_in_the_allowed_band_and_equals_the_other_jobs(job):
    m = re.search(r'^      RETRY_WAIT_SECONDS: "(\d+)"$', _job(job), re.M)
    assert m and 300 <= int(m.group(1)) <= 600
    assert m.group(1) == "600"


@pytest.mark.parametrize("job", sorted(JOBS))
def test_the_timeout_leaves_room_for_the_wait_and_a_second_run(job):
    wait = int(re.search(r'RETRY_WAIT_SECONDS: "(\d+)"', _job(job)).group(1))
    work = 600 if job == "android-unit-tests" else 300  # a long unit-test run (Robolectric) versus an R8 build
    need = 300 + 300 + wait + 300 + work  # setup, first failure, wait, plugin resolution, the second run
    assert JOBS[job]["minutes"] * 60 >= need, (job, need)


@pytest.mark.parametrize("job", sorted(JOBS))
def test_the_steps_exist_in_order_and_reuse_the_shared_scripts(job):
    j = JOBS[job]
    body = _job(job)
    names = re.findall(r"^      - name: (.+)$", body, re.M)
    assert names.index(j["first_name"]) < names.index(j["cls_name"]) < names.index(WAIT_NAME) < names.index(j["again"]) < names.index(j["fail"])
    first = _step(job, j["first_name"])
    assert "continue-on-error: true" in first and f"id: {j['first']}" in first
    assert ".github/emulator/run-gradle-tests.sh" in first and j["gradle"] in first
    assert "tools/classify_gradle_failure.py" in _step(job, j["cls_name"])
    assert '"$RETRY_WAIT_SECONDS"' in _step(job, WAIT_NAME) and ".github/emulator/wait-before-retry.sh" in _step(job, WAIT_NAME)
    again = _step(job, j["again"])
    assert j["gradle"] in again and "continue-on-error" not in again  # a second failure fails the job
    assert body.count(j["gradle"]) == 2  # exactly two runs: no third attempt


@pytest.mark.parametrize("job", sorted(JOBS))
def test_a_download_failure_waits_then_retries_and_does_not_fail_early(job):
    r = _runs(job, "failure", "true")
    assert r == {"cls": True, "wait": True, "again": True, "fail": False}


@pytest.mark.parametrize("job", sorted(JOBS))
def test_a_real_failure_fails_at_once_with_no_wait_and_no_retry(job):
    r = _runs(job, "failure", "false")
    assert r == {"cls": True, "wait": False, "again": False, "fail": True}


@pytest.mark.parametrize("job", sorted(JOBS))
def test_a_green_first_run_runs_none_of_the_follow_up_steps(job):
    r = _runs(job, "success", "")
    assert r == {"cls": False, "wait": False, "again": False, "fail": False}


def test_the_unit_test_job_keeps_its_other_steps_and_the_release_job_keeps_its_apk_check():
    assert "Check the unsigned APK was produced" in _job("release-build")
    unit = _job("android-unit-tests")
    for n in ("Cache Robolectric android-all jar", "Show Robolectric jars before the tests", "Fail if JUnit reaches a shipped classpath"):
        assert n in unit


# ---- the wait script, with a stand-in that always wins (executable, named by path) -----------------------------------

def test_the_wait_script_uses_the_stand_in_and_never_really_sleeps(tmp_path):
    stub = tmp_path / "fake-sleep"
    out = tmp_path / "slept.txt"
    stub.write_text(f'#!/bin/sh\necho "$@" > "{out.as_posix()}"\n', encoding="utf-8")
    stub.chmod(0o755)
    env = dict(os.environ, SLEEP_CMD=stub.as_posix())
    r = subprocess.run(["sh", str(WAIT_SH), "420", "a dependency download failed"], capture_output=True, text=True, env=env, cwd=tmp_path, timeout=30)
    assert r.returncode == 0 and out.read_text().strip() == "420"


def test_the_changed_files_are_ascii_only():
    for p in (ROOT / ".github" / "workflows" / "tests.yml", ROOT / "tools" / "classify_gradle_failure.py", Path(__file__)):
        p.read_bytes().decode("ascii")
