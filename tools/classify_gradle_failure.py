"""QA-09: did Gradle fail before any instrumented test ran, because a download failed?

Used by .github/workflows/emulator-tests.yml after attempt 1 booted the emulator and then failed, and (QA-12) by the
Android lint job in tests.yml after its first run failed (pass a folder that does not exist as TEST_RESULTS_DIR).
Prints one line, `retry=true` or `retry=false`, for $GITHUB_OUTPUT. Only `retry=true` when BOTH hold:

  1. no instrumented test ran (no result file under the test-results folder and no "Starting N tests"
     line in the log), and
  2. the log shows a refused or failed download (plugin or library could not be resolved, a 429 or 5xx
     answer, a timeout, a dropped connection).

Anything else (a test failure, a compile error, an unknown failure, a missing log) is `retry=false`: the
job fails at once, exactly as before. A missing or unreadable log is never a reason to retry.

Usage: classify_gradle_failure.py LOG_FILE TEST_RESULTS_DIR
"""
import re
import sys
from pathlib import Path

# A run that started tests prints "Running tests on devices: <device>" (what AGP prints, seen on API 30 and 34);
# the older "Starting N tests on <device>" form is kept as an extra alternative.
# QA-12: the Android lint job uses the same classifier. Lint prints "Lint found N errors" (or warnings) only after the
# analysis ran, so a real lint finding is "work started" too and is never retried.
#
# QA-12: the Release build and Android unit tests jobs use it too. Work has started, so a later download line is not
# a reason to retry, when the log has a Kotlin compiler error ("e: file:///..."), a javac error, the R8 banner, the
# Gradle test summary ("N tests completed, M failed") or a failed test line ("SomeTest > aTest FAILED"). A task header
# alone proves nothing: a download that fails while Gradle resolves a task's inputs prints "> Task :x FAILED" too.
TESTS_STARTED = re.compile(
    r"\bRunning tests on devices\b|\bStarting \d+ tests? on\b|\bLint found \d+ (?:errors?|warnings?)"
    r"|^e: .+\.kt\b|\.java:\d+: error:|\bERROR: R8:|\b\d+ tests? completed, \d+ failed\b"
    r"|^(?!> Task).+ > .+ FAILED\s*$",
    re.M,
)

DOWNLOAD_FAILURE = re.compile(
    r"was not found in any of the following sources"
    r"|Could not resolve\b"
    r"|Could not (?:GET|HEAD|download)\b"
    r"|Received status code (?:408|429|5\d\d)"
    r"|(?:Read|Connect) timed out"
    r"|Connection reset"
    r"|Remote host terminated the handshake"
    r"|Premature end of Content-Length"
    r"|Network is unreachable"
    r"|UnknownHostException"
)


def tests_ran(log_text, results_dir):
    if TESTS_STARTED.search(log_text):
        return True
    d = Path(results_dir)
    return d.is_dir() and any(p.is_file() for p in d.rglob("*"))


def should_retry(log_text, results_dir):
    """True only for a download failure that happened before any test ran."""
    if tests_ran(log_text, results_dir):
        return False
    return DOWNLOAD_FAILURE.search(log_text) is not None


def main(argv):
    if len(argv) != 3:
        print("retry=false")
        return 0
    try:
        text = Path(argv[1]).read_text(encoding="utf-8", errors="replace")
    except OSError:
        print("retry=false")
        return 0
    print("retry=true" if should_retry(text, argv[2]) else "retry=false")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
