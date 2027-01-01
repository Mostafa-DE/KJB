#!/usr/bin/env bash
# Runs audiobook mode's device tests on the emulator ANDROID_SERIAL names. Put the books on it first with
# tools/push-librivox-books.sh; a test whose files are missing is skipped, and fails the run unless --skips allows it.
#
#   ANDROID_SERIAL=emulator-5554 tools/run-book-device-tests.sh [--real-phone] [--install] [--skips N] [TEST_CLASS...]
#
# --real-phone  ANDROID_SERIAL names a real phone. Only in a phone session its owner has said yes to.
# --install  "adb install -r" the debug build and its test APK from app/build/outputs first (build them with the lane
#            gate, which runs assembleDebug and assembleDebugAndroidTest). install -r keeps KJB dev's data and grants.
# --skips N  up to N tests of the whole run may be skipped, such as 1 without the long book of --with-big-m4b. Default 0.
# With no TEST_CLASS it runs BookChaptersDeviceTest, LibriVoxBooksDeviceTest, then BookLyricsDeviceTest (a book's
# "No lyrics for books" at font scale 2.0, no files needed). A TEST_CLASS can name one method,
# such as app.lyrify.books.LibriVoxBooksDeviceTest#bookBIsOneFolderBookOf25PartsInOrder. Anything else (the phone's
# shell would read it, and it names the log file) is refused: dotted Java names only, with one optional #method.
#
# Each class runs on its own with
#   adb shell am instrument -w -r -e class <TEST_CLASS> app.lyrify.debug.test/app.lyrify.TestRunner
# never with connectedDebugAndroidTest, which uninstalls KJB dev afterwards and wipes its data. KJB dev needs All files
# access (once: adb shell appops set --uid app.lyrify.debug MANAGE_EXTERNAL_STORAGE allow). The debug build writes only
# in Music/KJB test/ (BookChaptersDeviceTest's folder book, deleted after) and reads Audiobooks/KJB test/; it never
# touches any other file. The raw output of each class is kept in "$OUT" (default build/book-device-tests/).
# The exit status is 0 only when every test of every class ran and passed, but for the skips allowed.
set -euo pipefail

ADB="${ADB:-adb}"
REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="${OUT:-$REPO/build/book-device-tests}"
RUNNER="app.lyrify.debug.test/app.lyrify.TestRunner"
DEFAULT_CLASSES=(app.lyrify.books.BookChaptersDeviceTest app.lyrify.books.LibriVoxBooksDeviceTest app.lyrify.ui.BookLyricsDeviceTest)

install=0
real_phone=0
skips=0
classes=()
while [ $# -gt 0 ]; do
  case "$1" in
    -h | --help) sed -n '2,22p' "$0"; exit 0 ;;
    --install) install=1 ;;
    --real-phone) real_phone=1 ;;
    --skips)
      [[ "${2:-}" =~ ^[0-9]+$ ]] || { echo "--skips needs a number" >&2; exit 2; }
      skips=$2
      shift
      ;;
    -*) echo "unknown option: $1" >&2; exit 2 ;;
    *)
      if [[ ! "$1" =~ ^[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*(#[A-Za-z_][A-Za-z0-9_]*)?$ ]]; then
        echo "not a test class: $1" >&2
        exit 2
      fi
      classes+=("$1")
      ;;
  esac
  shift
done
[ ${#classes[@]} -gt 0 ] || classes=("${DEFAULT_CLASSES[@]}")

# A phone on adb is somebody's own: only an emulator, or the phone named with its owner's yes. Before any adb command.
if [[ ! "${ANDROID_SERIAL:-}" =~ ^emulator-[0-9]+$ ]] && { [ "$real_phone" = 0 ] || [ -z "${ANDROID_SERIAL:-}" ]; }; then
  echo "Set ANDROID_SERIAL to an emulator (emulator-5554). A real phone needs its owner's yes, ANDROID_SERIAL and --real-phone." >&2
  exit 2
fi

state="$("$ADB" get-state 2>/dev/null)" || state=""
if [ "$state" != "device" ]; then
  echo "No phone ready: \"$ADB get-state\" says \"${state:-nothing}\". Is $ANDROID_SERIAL in \"$ADB devices\"?" >&2
  exit 1
fi

if [ "$install" = 1 ]; then
  "$ADB" install -r "$REPO/app/build/outputs/apk/debug/app-debug.apk"
  "$ADB" install -r "$REPO/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
fi

mkdir -p "$OUT"
failed=0
all_skipped=0
for class in "${classes[@]}"; do
  log="$OUT/${class##*.}.txt"
  echo "== $class"
  # -r prints a status code per test: 0 passed, -2 failed, -1 error, -3 ignored, -4 skipped (a file not on the phone).
  "$ADB" shell am instrument -w -r -e class "$class" "$RUNNER" | tr -d '\r' >"$log" || true
  passed=$(grep -c '^INSTRUMENTATION_STATUS_CODE: 0$' "$log" || true)
  broke=$(grep -cE '^INSTRUMENTATION_STATUS_CODE: -(1|2)$' "$log" || true)
  skipped=$(grep -cE '^INSTRUMENTATION_STATUS_CODE: -(3|4)$' "$log" || true)
  # The runner names the number of tests it found with each test.
  found=$(sed -n 's/^INSTRUMENTATION_STATUS: numtests=//p' "$log" | sort -n | tail -1)
  all_skipped=$((all_skipped + skipped))
  echo "   passed $passed, failed $broke, skipped $skipped of ${found:-no} tests (raw output: $log)"
  if [ "$((passed + broke + skipped))" -ne "${found:-0}" ]; then
    echo "   not every test came to an end" >&2
    failed=1
  fi
  if [ "$passed" -eq 0 ]; then
    echo "   nothing passed: are the books on the phone, and the test APK installed?" >&2
    grep '^INSTRUMENTATION_RESULT: \(shortMsg\|longMsg\)=' "$log" >&2 || true
    failed=1
  fi
  if [ "$broke" -gt 0 ] || ! grep -q '^INSTRUMENTATION_CODE: -1$' "$log"; then
    failed=1
    grep -A6 '^INSTRUMENTATION_STATUS: stack=' "$log" | head -60 || true
  fi
done

if [ "$all_skipped" -gt "$skips" ]; then
  echo "$all_skipped tests skipped, $skips allowed: push the books, or say --skips $all_skipped" >&2
  failed=1
fi

echo "== chapter read times (logcat, tag KJB)"
"$ADB" logcat -d -s KJB:I | grep 'books device test' | tail -20 || true
exit "$failed"
