#!/bin/sh
# QA-07 self-test: prove, with the REAL ktlint jar, that tools/ktlint_changed_lines.py
#   (a) passes (exit 0) when the only finding sits on an UNCHANGED line, and
#   (b) fails (exit 1, printing that file:line) when the finding sits on a CHANGED line.
# Exit 2 from the filter in either case fails this script. Without this, the CI job could be
# green over nothing: a PR with no Kotlin changes never runs ktlint at all.
#
# Usage: sh tools/ktlint_selftest.sh PATH_TO_KTLINT_JAR SCRATCH_DIR
# SCRATCH_DIR must be a new, empty folder OUTSIDE the checkout (CI: $RUNNER_TEMP/selftest).
# Standard shell and git only. Run from the repository root.
set -u

KTLINT=$1
SCRATCH=$2
ROOT=$(pwd)
FILTER="$ROOT/tools/ktlint_changed_lines.py"
PY=${PYTHON:-python3}

[ -f "$ROOT/.editorconfig" ] || { echo "selftest: run from the repository root (no .editorconfig here)"; exit 2; }
mkdir -p "$SCRATCH" || exit 2
cd "$SCRATCH" || exit 2
[ -z "$(ls -A .)" ] || { echo "selftest: $SCRATCH is not empty"; exit 2; }

git init -q . || exit 2
cp "$ROOT/.editorconfig" .editorconfig
g() { git -c user.name=selftest -c user.email=selftest@example.com "$@"; }

# Commit 1: line 3 is clean, line 5 holds a known ktlint 1.8.0 violation (extra spaces).
printf '%s\n' 'package selftest' '' 'val unrelated = 1' '' 'fun   bad( ) = 2' > T.kt
g add .editorconfig T.kt && g commit -q -m c1 || exit 2
C1=$(git rev-parse HEAD)

# Commit 2: touch line 3 only. The violation on line 5 is not on a changed line: expect exit 0.
printf '%s\n' 'package selftest' '' 'val unrelated = 2' '' 'fun   bad( ) = 2' > T.kt
g commit -q -am c2 || exit 2
C2=$(git rev-parse HEAD)
echo "== selftest (a): finding on an unchanged line, expect exit 0"
"$PY" "$FILTER" --ktlint "$KTLINT" --event push --before-sha "$C1" --head-sha "$C2"
A=$?
echo "selftest (a) exit=$A"

# Commit 3: touch line 5, keeping the violation: expect exit 1 and a T.kt:5 line.
printf '%s\n' 'package selftest' '' 'val unrelated = 2' '' 'fun   bad( ) = 3' > T.kt
g commit -q -am c3 || exit 2
C3=$(git rev-parse HEAD)
echo "== selftest (b): finding on a changed line, expect exit 1 and T.kt:5"
OUT=$("$PY" "$FILTER" --ktlint "$KTLINT" --event push --before-sha "$C2" --head-sha "$C3")
B=$?
printf '%s\n' "$OUT"
echo "selftest (b) exit=$B"

FAIL=0
[ "$A" -eq 0 ] || { echo "selftest FAILED: (a) expected exit 0, got $A"; FAIL=1; }
[ "$B" -eq 1 ] || { echo "selftest FAILED: (b) expected exit 1, got $B"; FAIL=1; }
printf '%s\n' "$OUT" | grep -q '^T\.kt:5:' || { echo "selftest FAILED: (b) did not print a T.kt:5 finding"; FAIL=1; }
[ "$FAIL" -eq 0 ] && echo "selftest passed: ktlint 1.8.0 plus the filter pass an unchanged line and fail a changed one"
exit $FAIL
