# Sourced after boot.sh: the phone's songs, KJB filled, its files copied and read. Without the taps, which check 3 brings.
here="$(cd "$(dirname "$0")" && pwd)/update"
T="$RUNNER_TEMP"; app=app.lyrify.bench; data=/data/data/$app; card=/storage/emulated/0
# The version the phone has first, as its own build says it (build.sh).
export WAS WAS_CODE
WAS=$(sed -nE "s/^package.* versionName='([0-9.]*[0-9]).*/\1/p" "$T/old.txt") WAS_CODE=$(sed -nE "s/^package.* versionCode='([0-9]+)'.*/\1/p" "$T/old.txt")
# With the code, as the test build 29 has the new version's name.
was="$WAS ($WAS_CODE)"
step() { now_at="$*"; echo "== $*  (${SECONDS} s)"; }
fail() { said_why=1; echo "RED at \"$now_at\": $1"; exit 1; }
one() { phone shell "$@" | tr -d '\r'; }
# sized: whether the row just found has a size, and so a place in $at; if not, it is not there yet, and counted in $flat.
# unsized [how often the list was moved]: that count, for the words of a red.
flat=0
sized() { [ -n "$at" ] || { flat=$((flat + 1)); return 1; }; }
unsized() { [ $flat = 0 ] || echo " with a size, $flat times without one${1:+, the list moved $1 times}"; }
# tap_at <x> <y>: the one way a tap goes out. placed: red for what is no row's place, as 0 0.
placed() { [[ "$*" =~ ^[1-9][0-9]*\ [1-9][0-9]*$ ]] || fail "no touch is sent to \"$*\": that is no row's place"; }
tap_at() { placed "$@"; phone shell input tap $1 $2; }
# Whether the phone was awake, and which window had the focus. Printed for the reader, never judged.
screen() {
  { one dumpsys power; one dumpsys window; } 2>&1 | grep -oE 'mWakefulness=[A-Za-z]+|mCurrentFocus=.*|mFocusedApp=.*' | sort -u | cut -c1-200 | sed 's/^/screen: /' || true
}
# However it ends early: the step, the command, and the last KJB and Android said. All of it is made up.
told() {
  local code=$?
  if [ "$code" != 0 ]; then
    [ -n "$said_why" ] || echo "RED at \"$now_at\": exit $code of $last, its own words above"
    screen
    echo "-- KJB's and Android's last words"
    phone logcat -d -v time -s KJB:V AndroidRuntime:E ActivityManager:W 2>&1 | tail -60 | cut -c1-300 || true
    echo "-- the emulator"; tail -5 "$T/emulator.log" || true
  fi
  # Kept by the check of the backups alone.
  [ ! -e "$T/hangs.txt" ] || hang_count
}
stopped() { told; phone emu kill || true; }
# KJB neither crashed nor got there in its time.
open_end() { fail "KJB did not get there, not known whose fault: $1"; }
now_at=start; last=; said_why=
set -E
trap 'last="$BASH_COMMAND (line $LINENO)"' ERR
trap stopped EXIT

# reach [root]: till the phone answers as root, which is asked for each time with "root". Its side of the line is closed for
# a moment when it starts again by itself, as just after the start. A wait for the phone alone: no check is tried twice.
reach() {
  local tries=1 until=$((SECONDS + 60))
  while :; do
    [ "${1:-}" != root ] || phone root || true
    [ "$(one id -u 2> /dev/null || true)" != 0 ] || break
    [ $SECONDS -lt $until ] || fail "the phone does not answer as root after 60 s and $tries tries"
    tries=$((tries + 1)); sleep 2
  done
  echo "answers as root, try $tries"
}
room() { echo "room on the phone: $(one df -h /data | tail -1)"; }

# As root, and in January 2027, as the filled phone's plays.
ready() {
  step "root, and the date"
  reach root
  phone logcat -G 16M
  # A dark or locked screen takes the focus from KJB, and with it What's new and every tap.
  phone shell settings put system screen_off_timeout 86400000
  phone shell svc power stayon true
  phone shell input keyevent KEYCODE_WAKEUP
  phone shell wm dismiss-keyguard
  phone shell settings put global auto_time 0
  # Google's look at an app sent by adb wants a network.
  phone shell settings put global verifier_verify_adb_installs 0
  phone shell date -u 012008002027
  reach
  in_2027
  room
}
in_2027() { [ "$(one date -u +%Y%m)" = 202701 ] || fail "the phone's date is $(one date -u)"; }

listed() { one content query --uri content://media/external/audio/media --projection _id:_data | sed -nE 's/^Row: [0-9]+ _id=([0-9]+), _data=(.*)$/\2\t\1/p'; }
# steady: till the card answers and Android's storage service has been one process for 20 s. After the date's jump it may crash.
steady() {
  local now was=unknown from=$SECONDS since=$SECONDS
  while [ $((SECONDS - from)) -lt 180 ]; do
    now=$(one "timeout 10 ls $card/ > /dev/null 2>&1 && ps -A -o PID,NAME | grep 'providers.media.module\$' | sort | xargs" || true)
    if [ "$now" != "$was" ]; then was=$now; since=$SECONDS; echo "the card: ${now:-no answer, or no storage service}"; fi
    if [ -n "$now" ] && [ $((SECONDS - since)) -ge 20 ]; then echo "steady after $((SECONDS - from)) s"; return 0; fi
    sleep 2
  done
  fail "Android's storage service is not steady in 180 s: Android's fault, KJB is not on the phone yet"
}
songs() {
  step "7,500 songs"
  python3 "$here/songs.py" all "$T/songs.tar" app/src/androidTest/assets/books/lantern-both.m4b
  phone push "$T/songs.tar" /data/local/tmp/songs.tar
  # The card takes no owners, so tar may grumble: the files are counted instead. If Android's storage service dies under
  # it, before KJB is on the phone at all, the songs are written once more, and only once.
  local there try
  for try in 1 2; do
    steady
    there=$(one "tar -xof /data/local/tmp/songs.tar -C $card > /data/local/tmp/tar.txt 2>&1; find '$card/Music/KJB test' '$card/Audiobooks/KJB test' -type f 2>> /data/local/tmp/tar.txt | wc -l")
    one cat /data/local/tmp/tar.txt > "$T/tar.txt"
    head -3 "$T/tar.txt"
    [ "$there" != 7500 ] || break
    grep 'Transport endpoint is not connected' "$T/tar.txt" > /dev/null || fail "$there files on the card, not 7500"
    echo "Android's storage service crashed while the songs were written, $there files there, time $try:"
    phone logcat -d -v time -s AndroidRuntime:E ActivityManager:W libc:F DEBUG:F 2>&1 | grep -F providers.media | tail -5 | cut -c1-300 || true
    [ $try = 1 ] || fail "Android's storage service crashed twice while the songs were written: Android's fault, KJB is not on the phone yet"
  done
  phone shell rm /data/local/tmp/songs.tar
  rm "$T/songs.tar"
  phone shell content call --uri content://media/ --method scan_volume --arg external_primary
  export IDS="$T/ids.tsv"
  for _ in $(seq 60); do
    listed > "$IDS"
    [ "$(wc -l < "$IDS")" != 7500 ] || { room; return 0; }
    sleep 10
  done
  fail "$(wc -l < "$IDS") songs in Android's list, not 7500"
}

# store_test <old|new> <class> [NAME=value ...]: a test of that version's own stores, started without Gradle.
store_test() {
  local v=$1 class=$2 log; shift 2
  log="$T/$v-$class-$(date +%s).txt"
  mapfile -t options < "$T/tests-$v/options"
  (cd "$(cat "$T/tests-$v/folder")" && env "$@" timeout 300 "$(cat "$T/tests-$v/java")" -Xmx1500m "${options[@]}" \
    -cp "$(cat "$T/tests-$v/classpath")" org.junit.runner.JUnitCore "app.lyrify.backup.$class") > "$log" 2>&1 || { grep -vE '^\s+at (org\.junit|java|jdk|org\.robolectric)' "$log" | head -40 | cut -c1-300; fail "$class of the $v version"; }
}
# read_by <old|new> <copy> <to>: a copy read by that version's own stores; beside it the playing queue's place as it lay.
read_by() { store_test "$1" Read470Test PHONE_DIR="$T/$2" READ_TO="$T/$3"; [ ! -e "$T/$2/files/playback.json" ] || cp "$T/$2/files/playback.json" "$T/$3/"; }

# put <apk> [-r]: KJB installed; the phone's clock and the version are written down before, as KJB may start by itself right after.
put() {
  echo "$(one "date '+%m-%d %T'")|$(basename "$1" .apk)" >> "$T/installs.txt"
  phone install ${2:-} "$1"; basename "$1" .apk > "$T/installed.txt"
}
# fresh <apk> <folder>: KJB installed with the files in the folder, and allowed what its first page asks for.
fresh() {
  put "$1"
  reach
  phone shell appops set $app MANAGE_EXTERNAL_STORAGE allow
  [ "$(one getprop ro.build.version.sdk)" -lt 33 ] || phone shell pm grant $app android.permission.POST_NOTIFICATIONS
  lay "$2"
}
# lay <folder>: the files in the folder as KJB's own, in place of those it has.
lay() {
  local owner label
  (cd "$1" && tar -cf "$T/put.tar" $(ls -d files databases shared_prefs 2> /dev/null))
  phone push "$T/put.tar" /data/local/tmp/put.tar
  owner=$(one stat -c %u $data)
  label=$(one ls -dZ $data | cut -d' ' -f1)
  # As KJB's own: its user, and the label its folder has, which names this one app.
  phone shell "cd $data && rm -rf files databases shared_prefs && tar -xof /data/local/tmp/put.tar && for d in files databases shared_prefs; do [ ! -d \$d ] || { chown -R $owner:$owner \$d && chcon -R '$label' \$d; }; done"
  echo "KJB's files: user $owner, $label"
  one "ls -lZ $data/files/datastore | head -3"
}

# copy <name>: KJB's files as they lie.
copy() {
  mkdir -p "$T/$1"
  phone exec-out "cd $data && tar -cf - \$(ls -d files databases shared_prefs no_backup 2>/dev/null)" | tar -xf - -C "$T/$1"
}
# Till nothing KJB keeps has changed for 30 seconds.
still() {
  local calm=0
  : > "$T/was.txt"
  for _ in $(seq 60); do
    phone shell "cd $data && find files databases shared_prefs -type f -exec md5sum {} + 2> /dev/null | sort -k 2" | tr -d '\r' > "$T/now.txt"
    if cmp -s "$T/was.txt" "$T/now.txt"; then calm=$((calm + 1)); else calm=0; diff "$T/was.txt" "$T/now.txt" > "$T/moving.txt" || true; fi
    [ "$calm" -lt 3 ] || return 0
    mv "$T/now.txt" "$T/was.txt"; sleep 10
  done
  echo "changed last:"; sed -nE 's/^> [0-9a-f]+ +/   /p' "$T/moving.txt" | head -20
  open_end "its files never still in 10 minutes"
}
said() { phone logcat -d -v tag -s KJB:V AndroidRuntime:E | tr -d '\r'; }
# What KJB died of, if the log just read says so: the exception's first line.
died() { sed -nE "/Process: $app,/{n;s/^[^:]*: *//p;q}" "$T/said-now.txt"; }
# opened: KJB started, or brought to the front; when, and as which process.
opened() {
  phone logcat -c
  one am start -W -n $app/app.lyrify.ui.MainActivity | tee "$T/start.txt"
  ! grep -q '^Error' "$T/start.txt" || fail "KJB did not start"
  opened_at=$SECONDS; process=$(one pidof $app || true)
}
# alive: no crash in the log, and the process it was opened as.
alive() {
  local why now
  now=$(one pidof $app || true)
  said > "$T/said-now.txt"
  why=$(died); [ -z "$why" ] || fail "KJB crashed: $why"
  [ -n "$process" ] && [ "$now" = "$process" ] || fail "KJB's process ended without a word (it was ${process:-none}, is now ${now:-none})"
}
# stays <seconds>: one and the same process for so long after it was opened.
stays() {
  while [ $((SECONDS - opened_at)) -lt "$1" ]; do alive; sleep 10; done
  alive
  echo "the same process, $process, $1 s after its start"
}
# Till it has listed the phone's songs: a build that lists none would keep everything and prove nothing.
songs_listed() {
  for _ in $(seq 120); do
    alive
    if grep -q 'library: 7500 songs read' "$T/said-now.txt"; then grep -m1 'library: 7500' "$T/said-now.txt"; return 0; fi
    sleep 5
  done
  grep 'library:' "$T/said-now.txt" || true
  open_end "its 7500 songs not listed in 10 minutes"
}
start() { opened; songs_listed; }
# leave <name> [as it is]: sent to the back, closed once still; its files and log kept. As it is: closed on the screen, as
# KJB sent to the back writes the playing queue's place anew, with the time of that moment.
leave() {
  screen
  [ -n "${2:-}" ] || phone shell input keyevent KEYCODE_HOME
  still
  [ -n "$(one pidof $app || true)" ] || fail "KJB is gone"
  phone shell am force-stop $app
  said | sort -u > "$T/$1.log"
  # Google's own apps may crash without a network.
  ! grep -q "Process: $app," "$T/$1.log" || fail "KJB crashed"
  copy "$1"
}
# page: what is on the screen, to page.xml.
page() { phone shell uiautomator dump /data/local/tmp/page.xml 2>&1 | grep 'dumped to' > /dev/null && one cat /data/local/tmp/page.xml > "$T/page.xml"; }
# For the reader of the log, never judged: the words on the page.
words() {
  for _ in $(seq 5); do
    if page; then
      python3 "$here/page.py" "$T/page.xml" | head -40 || true
      return 0
    fi
    sleep 2
  done
  echo "   (the page can't be read)"
}
