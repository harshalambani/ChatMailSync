#!/bin/sh
# QA-09: run the Gradle command given as the arguments, show its output, keep a copy in the log file named by
# the first argument, and exit with Gradle's own exit code. The emulator action runs each `script` line in
# its own shell, and a plain `| tee` would turn a Gradle failure into tee's success, so the code is saved
# in a file first (POSIX sh has no pipefail). The log is read by tools/classify_gradle_failure.py.
log="$1"
shift
rc="$log.rc"
rm -f "$log" "$rc"
{ "$@"; echo $? > "$rc"; } 2>&1 | tee "$log"
exit "$(cat "$rc")"
