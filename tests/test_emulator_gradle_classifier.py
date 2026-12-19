"""QA-09: a Gradle download failure before any test is retried once; a real test failure never is.

Three layers: the classifier on log text (tools/classify_gradle_failure.py), the log-keeping wrapper
(.github/emulator/run-gradle-tests.sh) and the workflow's step conditions, evaluated for every outcome.
"""
import importlib.util
import re
import shutil
import subprocess
from pathlib import Path
from types import SimpleNamespace

import pytest

ROOT = Path(__file__).resolve().parent.parent
WF = (ROOT / ".github" / "workflows" / "emulator-tests.yml").read_text(encoding="utf-8")
spec = importlib.util.spec_from_file_location("classify_gradle_failure", ROOT / "tools" / "classify_gradle_failure.py")
cls = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cls)

# Placeholder text modelled on the two failures of 18 Dec (no repository or account detail needed).
PLUGIN_NOT_FOUND = """Starting a Gradle Daemon (subsequent builds will be faster)

FAILURE: Build failed with an exception.

* Where:
Build file 'android/build.gradle.kts' line: 1

* What went wrong:
Plugin [id: 'org.jetbrains.kotlin.android', version: '2.4.21', apply: false] was not found in any of the following sources:

- Plugin Repositories (could not resolve plugin artifact 'org.jetbrains.kotlin.android:org.jetbrains.kotlin.android.gradle.plugin:2.4.21')
  Searched in the following repositories:
    Google
    MavenRepo
    Gradle Central Plugin Repository

BUILD FAILED in 4m 22s
"""
LIB_429 = "> Task :app:compileDebugKotlin FAILED\nCould not resolve org.example:lib:1.0.\n   > Could not GET 'https://repo.invalid/lib.pom'. Received status code 429 from server: Too Many Requests\n"
TEST_FAILURE = """> Task :app:connectedDebugAndroidTest
Starting 41 tests on test(AVD) - 14

SomeUiTest > aTest[test(AVD) - 14] FAILED
    java.lang.AssertionError: Expected exactly '1' node but found '2' nodes
BUILD FAILED in 6m 1s
"""
COMPILE_ERROR = "> Task :app:compileDebugKotlin FAILED\ne: file:///x/Foo.kt:3:1 Unresolved reference: bar\nBUILD FAILED in 40s\n"


def retry(text, results=None, tmp=None):
    return cls.should_retry(text, str(results if results is not None else tmp / "none"))


def test_plugin_not_found_before_any_test_is_retried(tmp_path):
    assert retry(PLUGIN_NOT_FOUND, tmp=tmp_path) is True


def test_a_refused_library_download_before_any_test_is_retried(tmp_path):
    assert retry(LIB_429, tmp=tmp_path) is True


@pytest.mark.parametrize("sig", ["Read timed out", "Connect timed out", "Connection reset",
                                 "Received status code 503", "UnknownHostException: repo.invalid",
                                 "Could not download kotlin-stdlib-2.4.21.jar"])
def test_each_download_signature_is_retried(sig, tmp_path):
    assert retry("> Task :x FAILED\n" + sig + "\n", tmp=tmp_path) is True


# ---- negative: none of these may be retried -------------------------------------------------------

def test_a_real_test_failure_is_not_retried(tmp_path):
    assert retry(TEST_FAILURE, tmp=tmp_path) is False


def test_a_download_message_after_tests_started_is_not_retried(tmp_path):
    assert retry(TEST_FAILURE + "Connection reset\n", tmp=tmp_path) is False
    assert retry(TEST_FAILURE + PLUGIN_NOT_FOUND, tmp=tmp_path) is False


def test_a_result_file_means_a_test_ran_so_no_retry(tmp_path):
    res = tmp_path / "androidTest-results" / "connected"
    res.mkdir(parents=True)
    (res / "TEST-x.xml").write_text("<testsuite/>", encoding="utf-8")
    assert retry(LIB_429, results=tmp_path / "androidTest-results") is False


def test_a_compile_error_is_not_retried(tmp_path):
    assert retry(COMPILE_ERROR, tmp=tmp_path) is False


def test_an_empty_or_unknown_failure_is_not_retried(tmp_path):
    assert retry("", tmp=tmp_path) is False
    assert retry("BUILD FAILED in 3s\nsomething odd\n", tmp=tmp_path) is False


def test_a_missing_log_or_bad_arguments_print_false(tmp_path, capsys):
    assert cls.main(["x", str(tmp_path / "missing.log"), str(tmp_path)]) == 0
    assert capsys.readouterr().out.strip() == "retry=false"
    assert cls.main(["x"]) == 0
    assert capsys.readouterr().out.strip() == "retry=false"


def test_the_printed_line_is_for_github_output(tmp_path, capsys):
    log = tmp_path / "g.log"
    log.write_text(PLUGIN_NOT_FOUND, encoding="utf-8")
    cls.main(["x", str(log), str(tmp_path / "none")])
    assert capsys.readouterr().out.strip() == "retry=true"


# ---- the wrapper keeps the log and Gradle's exit code ---------------------------------------------

@pytest.mark.parametrize("code", [0, 1, 7])
def test_the_wrapper_keeps_the_log_and_the_exit_code(tmp_path, code):
    log = tmp_path / "g.log"
    r = subprocess.run(
        ["sh", str(ROOT / ".github" / "emulator" / "run-gradle-tests.sh"), str(log),
         "sh", "-c", f"echo hello gradle; echo oops 1>&2; exit {code}"],
        capture_output=True, text=True, cwd=tmp_path,
    )
    assert r.returncode == code
    text = log.read_text(encoding="utf-8")
    assert "hello gradle" in text and "oops" in text
    assert "hello gradle" in r.stdout


# ---- the workflow's step conditions, evaluated for every outcome ----------------------------------

def _if(step_name):
    m = re.search(r"^      - name: " + re.escape(step_name) + r"\n(.*?)(?=^      - name: |\Z)", WF, re.M | re.S)
    assert m, step_name
    c = re.search(r"^        if: (.+)$", m.group(1), re.M)
    return c.group(1) if c else None


def _holds(cond, emu1, booted, retry_out):
    ns = SimpleNamespace(
        steps=SimpleNamespace(
            emu1=SimpleNamespace(outcome=emu1),
            boot=SimpleNamespace(outputs=SimpleNamespace(booted=booted)),
            gradlecls=SimpleNamespace(outputs=SimpleNamespace(retry=retry_out)),
        )
    )
    expr = cond.replace("&&", " and ").replace("||", " or ")
    return bool(eval(expr, {"__builtins__": {}}, {"steps": ns.steps}))


BOOT_RETRY = "Retry the emulator step once (failure before tests start)"
GRADLE_RETRY = "Retry the emulator step once (Gradle download failed before any test)"
FAIL = "Fail the job on a real test failure"
CLEAN = "Clean up before the retry"


def _run(emu1, booted, retry_out):
    """Which of the three outcome steps run for a given attempt-1 result."""
    return {
        n: _holds(_if(n), emu1, booted, retry_out) for n in (BOOT_RETRY, GRADLE_RETRY, FAIL, CLEAN)
    }


def test_a_real_test_failure_fails_at_once_and_nothing_is_retried():
    r = _run("failure", "true", "false")
    assert r[FAIL] is True
    assert r[BOOT_RETRY] is False and r[GRADLE_RETRY] is False and r[CLEAN] is False


def test_a_gradle_failure_with_no_test_is_retried_once_and_does_not_fail_early():
    r = _run("failure", "true", "true")
    assert r[GRADLE_RETRY] is True and r[CLEAN] is True
    assert r[FAIL] is False and r[BOOT_RETRY] is False


def test_a_boot_timeout_still_takes_the_old_retry_only():
    r = _run("failure", "false", "")
    assert r[BOOT_RETRY] is True and r[CLEAN] is True
    assert r[GRADLE_RETRY] is False and r[FAIL] is False


def test_a_green_attempt_runs_none_of_them():
    for booted in ("true", "false", ""):
        assert not any(_run("success", booted, "true").values())


def test_the_gradle_retry_needs_the_classifier_and_a_booted_emulator():
    c = _if(GRADLE_RETRY)
    assert "steps.gradlecls.outputs.retry == 'true'" in c and "booted == 'true'" in c
    assert "steps.emu1.outcome == 'failure'" in c


def test_attempt_two_has_no_marker_and_no_third_attempt():
    text = WF[WF.index(GRADLE_RETRY):]
    step = text[: text.index("      - name: ", 10)]
    assert "emulator-booted" not in step
    assert "continue-on-error" not in step
    assert WF.count("android-emulator-runner@") == 4  # snapshot, attempt 1, boot retry, gradle retry


def test_the_classifier_step_runs_only_after_a_booted_failure():
    c = _if("Did Gradle fail on attempt 1 before any test ran")
    assert c == "steps.emu1.outcome == 'failure' && steps.boot.outputs.booted == 'true'"


def test_the_workflow_files_are_ascii_only():
    for p in (ROOT / ".github" / "workflows" / "emulator-tests.yml", ROOT / ".github" / "emulator" / "run-gradle-tests.sh",
              ROOT / "tools" / "classify_gradle_failure.py"):
        p.read_bytes().decode("ascii")


# ---- QA-09 review: the real AGP line that says tests started ------------------------------------

def test_the_real_agp_running_tests_line_means_a_test_started_so_no_retry(tmp_path):
    # AGP prints this (API 30 and API 34 emulator logs); there is no "Starting N tests on" line.
    log = "> Task :app:connectedDebugAndroidTest\nRunning tests on devices: test(AVD) - 11\n" + LIB_429
    empty = tmp_path / "androidTest-results"
    empty.mkdir()
    assert cls.should_retry(log, str(empty)) is False
    assert cls.should_retry(log.replace("test(AVD) - 11", "test(AVD) - 14"), str(empty)) is False


def test_the_same_download_failure_without_that_line_is_still_retried(tmp_path):
    empty = tmp_path / "androidTest-results"
    empty.mkdir()
    assert cls.should_retry(LIB_429, str(empty)) is True
