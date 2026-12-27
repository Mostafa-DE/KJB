#!/usr/bin/env bash
# The emulator proof of app.lyrify.TestRunner: it stops an installed KJB dev that names a server before any test.
source "$(dirname "$0")/boot.sh"
test=app.lyrify.ui.BookLyricsDeviceTest
fail() { echo "NOT PROVEN: $1"; exit 1; }
run() { phone shell am instrument -w -r -e class "$test" app.lyrify.debug.test/app.lyrify.TestRunner | tr -d '\r' | tee "$RUNNER_TEMP/$1.txt"; }

echo "== the script with no phone named"
code=0; ANDROID_SERIAL='' tools/run-book-device-tests.sh "$test" || code=$?
[ "$code" = 2 ] || fail "it went on, exit $code"

echo "== a named host stops"
phone install -r "$RUNNER_TEMP/named.apk"
phone install -r "$RUNNER_TEMP/test.apk"
phone logcat -c
run named
phone logcat -d > "$RUNNER_TEMP/named-log.txt"
! grep -q INSTRUMENTATION_STATUS_CODE "$RUNNER_TEMP/named.txt" || fail "a test ran"
grep -hF 'the installed KJB dev names [named.invalid, huddle.invalid]' "$RUNNER_TEMP/named.txt" "$RUNNER_TEMP/named-log.txt" | head -3 | grep . || fail "stopped, but not by the runner's words"
left=$(phone shell run-as app.lyrify.debug find files databases -type f 2> /dev/null || true)
[ -z "$left" ] || fail "KJB started: $left"
code=0; OUT="$RUNNER_TEMP/script" tools/run-book-device-tests.sh "$test" || code=$?
[ "$code" = 1 ] || fail "the script's exit is $code"

echo "== control: the plain build runs"
# Every test of the class, as many as its file has now.
tests=$(grep -c '^    @Test$' app/src/androidTest/java/app/lyrify/ui/BookLyricsDeviceTest.kt)
phone install -r "$RUNNER_TEMP/plain.apk"
run plain
[ "$(grep -c '^INSTRUMENTATION_STATUS_CODE: 0$' "$RUNNER_TEMP/plain.txt")" = "$tests" ] || fail "not its $tests tests"
grep -q '^INSTRUMENTATION_CODE: -1$' "$RUNNER_TEMP/plain.txt" || fail "no end"
echo "PROVEN"
