#!/bin/sh
# QA-12: wait before the one retry of a Gradle step. Maven Central answers 429 to the shared CI runners for a
# while; retrying at once hits the same refusal. Usage: wait-before-retry.sh SECONDS REASON
# Prints one line (the wait and the reason, never a secret) and then sleeps. SLEEP_CMD lets a test replace
# sleep with a stand-in so no test really waits.
secs="$1"
reason="$2"
case "$secs" in
  '' | *[!0-9]*)
    echo "wait-before-retry: SECONDS must be a whole number, got '$secs'" >&2
    exit 2
    ;;
esac
echo "Waiting $secs s before the one retry: $reason"
exec "${SLEEP_CMD:-sleep}" "$secs"
