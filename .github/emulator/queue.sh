#!/usr/bin/env bash
# Release check 2: a queue of 7,500 plays while a hundred songs are tagged again a second apart; 4.6.0 against the new KJB,
# both as KJB dev. Run by offline.sh from the new tree after "update/build.sh dev".
app=app.lyrify.debug
source "$(dirname "$0")/boot.sh"
source "$(dirname "$0")/update/kjb.sh"

# device_test <old|new> <runner>: BigQueueDeviceTest once. The new one must pass; 4.6.0's result is for the reader.
device_test() {
  step "BigQueueDeviceTest, the $1 version"
  phone uninstall $app > /dev/null 2>&1 || true
  phone install -r "$T/$1.apk"; phone install -r "$T/$1-test.apk"
  reach
  phone logcat -c
  one am instrument -w -e class app.lyrify.player.BigQueueDeviceTest "$app.test/$2" > "$T/$1-test.txt" || true
  phone logcat -d -v tag -s KJB-CR1:I | tr -d '\r' | sed "s/^/$1 /"
  if grep -q '^OK (4 tests)' "$T/$1-test.txt"; then echo "$1: OK (4 tests)"; return 0; fi
  grep -vE '^\s+at ' "$T/$1-test.txt" | head -40 | cut -c1-300
  if [ "$1" = old ]; then old_red=" (4.6.0 is red there too: its limits are in seconds, so read both)"; else red+=("$now_at$old_red"); fi
}

# restarted: the phone started again, so that Android's own process begins afresh for each run.
restarted() {
  local before now until=$((SECONDS + 600))
  before=$(one cat /proc/sys/kernel/random/boot_id)
  phone reboot
  # The system that is going still answers for a while: only another start's id counts.
  while :; do
    [ $SECONDS -lt $until ] || fail "the phone is not back after 10 minutes"
    sleep 5
    phone root > /dev/null 2>&1 || true
    now=$(one cat /proc/sys/kernel/random/boot_id 2> /dev/null || true)
    [ -n "$now" ] && [ "$now" != "$before" ] && [ "$(one getprop sys.boot_completed 2> /dev/null || true)" = 1 ] && break
  done
  ready
  [ "$(one settings get global airplane_mode_on)" = 1 ] || fail "no airplane mode any more"
}
# memory <package> [process]: in KB, rubbish collected first.
memory() {
  local kb
  phone shell "kill -10 \$(pidof ${2:-$1})"; sleep 5
  one dumpsys meminfo "$1" > "$T/meminfo.txt"
  kb=$(sed -nE 's/.*TOTAL( PSS)?: +([0-9]+).*/\2/p' "$T/meminfo.txt" | sed -n 1p)
  [ -n "$kb" ] || { head -20 "$T/meminfo.txt" >&2; return 1; }
  echo "$kb"
}
# playing: KJB's own session says so.
playing() {
  one dumpsys media_session > "$T/session.txt"
  grep -A15 "package=$app" "$T/session.txt" > "$T/kjb-session.txt" || true
  grep -qE 'state=(PLAYING\(3\)|3),' "$T/kjb-session.txt"
}
stopped_playing() { cat "$T/kjb-session.txt"; fail "$1"; }

# retag <run> <old|new>
retag() {
  local before after system_before system_after new_tags
  step "$1: the phone started again"
  restarted
  step "$1: a hundred songs tagged again, the $2 version"
  phone uninstall $app > /dev/null 2>&1 || true
  fresh "$T/$2.apk" "$T/filled"
  start
  still
  phone shell input keyevent KEYCODE_MEDIA_PLAY; sleep 30
  playing || stopped_playing "the big queue does not play"
  grep -E 'queueTitle|state=' "$T/kjb-session.txt" | cut -c1-200 || true
  before=$(memory $app); system_before=$(memory system system_server)
  # Far from the song playing, the 701st.
  grep 'Paper Boat' "$IDS" | sed -n 3001,3100p | cut -f1 > "$T/again.txt"
  [ "$(wc -l < "$T/again.txt")" = 100 ] || fail "not a hundred songs to tag"
  python3 "$here/songs.py" again "$T/again-$1" "$T/again.txt" "$1"
  phone push "$T/again-$1" "/data/local/tmp/again-$1"; phone push "$T/again.txt" /data/local/tmp/again.txt
  phone shell "n=0; while read -r song; do cp \"/data/local/tmp/again-$1/\$n.mp3\" \"\$song\"; content call --uri content://media/ --method scan_file --arg \"\$song\" < /dev/null > /dev/null & n=\$((n + 1)); sleep 1; done < /data/local/tmp/again.txt; wait"
  sleep 60
  playing || stopped_playing "stopped playing"
  new_tags=$(one "content query --uri content://media/external/audio/media --projection _id --where \"album='Small Shelf $1'\"" | grep -c '^Row' || true)
  [ "$new_tags" = 100 ] || fail "$new_tags of the hundred in Android's list"
  after=$(memory $app); system_after=$(memory system system_server)
  phone logcat -d -v tag -s AndroidRuntime:E ActivityManager:E | tr -d '\r' > "$T/faults.txt"
  ! grep -E "Process: $app,|ANR in $app" "$T/faults.txt" || fail "KJB crashed or hung"
  echo "$1 $2 $before $after $system_before $system_after" >> "$T/memory.txt"
  screen
  phone shell am force-stop $app
}

red=(); old_red=""
ready
songs
step "filled by 4.6.0's stores"
store_test old Fill460Test PHONE_DIR="$T/filled"
device_test old androidx.test.runner.AndroidJUnitRunner
device_test new app.lyrify.TestRunner
: > "$T/memory.txt"
retag run1 old; retag run2 new; retag run3 new; retag run4 old
in_2027
room

step "memory"
printf 'run version KJB-before KJB-after system-before system-after (KB)\n'; cat "$T/memory.txt"
# Only the difference counts. The bound is a first guess: the new one may grow 20 MB more than 4.6.0's worst run.
awk '{ kjb = $4 - $3; sys = $6 - $5; if (!($2 in k) || kjb > k[$2]) k[$2] = kjb; if (!($2 in s) || sys > s[$2]) s[$2] = sys }
  END { printf "grew at most: KJB %d KB in 4.6.0, %d in the new; system %d and %d\n", k["old"], k["new"], s["old"], s["new"]
        exit !(NR == 4 && k["new"] <= k["old"] + 20480 && s["new"] <= s["old"] + 20480) }' "$T/memory.txt" || red+=("the new KJB grows more")
now_at="the results"
[ ${#red[@]} = 0 ] || fail "$(printf '%s; ' "${red[@]}")the lines are above"
echo "CHECK 2 GREEN on Android $(one getprop ro.build.version.release)"
