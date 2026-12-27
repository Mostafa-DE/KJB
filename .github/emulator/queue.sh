#!/usr/bin/env bash
# Release check 2: a queue of 7,500 plays while a hundred songs are tagged again a second apart; 4.6.0 against the new KJB,
# both as KJB dev. Run by offline.sh from the new tree after "update/build.sh dev".
app=app.lyrify.debug
source "$(dirname "$0")/boot.sh"
source "$(dirname "$0")/update/kjb.sh"

# Each test and run is a process of its own (attempt), which ends in one of four ways:
#   ok, android (its system_server or the whole phone started again), fell (that version of KJB), harness (this check).
# Only what is known to be the version's is said with version_fell: anything else that fails is the harness's.
version_fell() { kind=fell; fail "$1"; }
# The phone's start, Android's own process and KJB's, asked in one go: an answer without a start is none.
pids() { one "echo \$(cat /proc/sys/kernel/random/boot_id)/\$(pidof system_server)/\$(pidof $app)"; }

# how_it_ended: the end of an attempt's process. Android is asked for first, then KJB: what failed may only follow from them.
how_it_ended() {
  local code=$? boot= server= kjb= came= waited=$SECONDS
  trap - ERR; set +e
  if [ $code = 0 ]; then kind=ok; else cause=${cause:-exit $code of $last}; fi
  while :; do
    IFS=/ read -r boot server kjb <<< "$(pids 2> /dev/null)"
    # After a failure Android gets 90 s: hung, it is ended by its own watchdog only after a minute. A phone that does not
    # answer gets 5 minutes, as it may be starting again.
    if [ -n "$boot" ]; then
      [ $code != 0 ] && [ "$boot/$server" = "$boot_was/$server_was" ] && [ $((SECONDS - waited)) -lt 90 ] || break
    else
      [ $((SECONDS - waited)) -lt 300 ] || break
    fi
    sleep 5
  done
  echo "$name: system_server $server_was, then ${server:-none}; KJB ${kjb_was:-not started}, then ${kjb:-none}"
  if [ -z "$boot" ]; then
    kind=harness; came="the phone does not answer any more"
  elif [ "$boot" != "$boot_was" ]; then
    kind=android; came="the whole phone started again by itself"
  elif [ "$server" != "$server_was" ]; then
    kind=android; came="Android restarted (system_server was $server_was, is now ${server:-gone})"
  elif [ -s "$T/start.txt" ] && ! grep -q '^Error' "$T/start.txt"; then
    phone logcat -d -v tag -s AndroidRuntime:E ActivityManager:E | tr -d '\r' > "$T/faults.txt"
    if grep -E "Process: $app,|ANR in $app" "$T/faults.txt"; then
      kind=fell; came="KJB crashed or hung"
    elif [ -z "$kjb" ] || [ "$kjb" != "${kjb_was:-$kjb}" ]; then
      kind=fell; came="KJB's process ended (it was ${kjb_was:-not asked yet}, is now ${kjb:-gone})"
    fi
  fi
  [ -z "$came" ] || cause="$came${cause:+; then: $cause}"
  screen
  if [ $kind = android ] || [ $kind = fell ]; then
    last_words
    echo "-- the crash buffer, and Android's watchdog"
    phone logcat -d -v time -b crash 2>&1 | grep -A25 -E "FATAL EXCEPTION IN SYSTEM PROCESS|>>> (system_server|$app) <<<" | head -60 | cut -c1-300
    phone logcat -d -v time -s Watchdog:W 2>&1 | tail -10 | cut -c1-300
  fi
  cause=${cause//[$'\n\t']/ }
  printf '%s\t%s\n' $kind "${cause:0:400}" > "$T/end.txt"
  [ $kind = ok ]; exit $?
}

# attempt <name> <old|new> <command ...>: the phone started again, then the command in a process of its own, so that a step
# that breaks ends it at once ("set -e" would be off inside an if or ||). The new KJB's fall is red. Whatever ends 4.6.0's turn,
# its own fall or this check's fault, is named here and in the last line, and the new one's turn comes all the same. This
# check's own fault in the new one's turn ends the job. Leaves the cause in $fell.
attempt() {
  local name=$1 v=$2 kind= cause= code=0 boot_was server_was kjb_was=
  shift 2
  step "$name, $v: the phone started again"
  restarted
  IFS=/ read -r boot_was server_was kjb_was <<< "$(pids)"
  [ -n "$boot_was" ] && [ -n "$server_was" ] || fail "Android's own process is not to be found"
  kjb_was=
  rm -f "$T/end.txt"; : > "$T/start.txt"
  step "$name, $v"
  (
    kind=harness; cause=
    fail() { cause=$1; exit 1; }
    trap how_it_ended EXIT
    "$@"
  ) &
  wait $! || code=$?
  [ -s "$T/end.txt" ] || printf 'harness\tno word of how it ended (exit %s)\n' $code > "$T/end.txt"
  IFS=$'\t' read -r kind cause < "$T/end.txt"
  fell=
  case $kind/$v in
    ok/*) [ $code = 0 ] || fail "the check itself: exit $code after an ok" ;;
    android/old | fell/old) fell=$cause; lame+=("$name: $cause"); echo "4.6.0 fell over in $name: $cause" ;;
    harness/old) fell="the check itself, not KJB: $cause"; lame+=("$name: $fell"); echo "4.6.0's turn is lost in $name, and on it goes: $fell" ;;
    android/new | fell/new) fell=$cause; red+=("$name: $cause"); echo "RED, and on it goes: the new KJB in $name: $cause" ;;
    *) fail "the check itself, not KJB: $cause" ;;
  esac
}

# device_test <old|new> <runner>: BigQueueDeviceTest once.
device_test() {
  phone uninstall $app > /dev/null 2>&1 || true
  phone install -r "$T/$1.apk"; phone install -r "$T/$1-test.apk"
  reach
  phone logcat -c
  # Its own text says how it went, whatever the command's exit is.
  one am instrument -w -e class app.lyrify.player.BigQueueDeviceTest "$app.test/$2" > "$T/$1-test.txt" || true
  phone logcat -d -v tag -s KJB-CR1:I | tr -d '\r' | sed "s/^/$1 /"
  if grep -q '^OK (4 tests)' "$T/$1-test.txt"; then echo "$1: OK (4 tests)"; return 0; fi
  grep -vE '^\s+at ' "$T/$1-test.txt" | head -40 | cut -c1-300 || true
  ! grep -qE '^FAILURES!!!|^Tests run:|Process crashed' "$T/$1-test.txt" || version_fell "the device test failed, its words above"
  fail "the device test gave no result"
}

# restarted: the phone started again, so that Android's own process begins afresh for each run.
restarted() {
  local before now until=$((SECONDS + 600))
  reach root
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
# plays <else>: KJB's own session says it plays, or that version fell with these words.
plays() {
  one dumpsys media_session > "$T/session.txt"
  [ -s "$T/session.txt" ] && ! grep "Can't find service" "$T/session.txt" || fail "Android's sessions can't be read"
  grep -A15 "package=$app" "$T/session.txt" | cut -c1-200 > "$T/kjb-session.txt" || true
  grep -E 'queueTitle|state=' "$T/kjb-session.txt" || true
  grep -qE 'state=(PLAYING\(3\)|3),' "$T/kjb-session.txt" || version_fell "$1"
}

# play: by the button of KJB's own bar. On a phone started again Android gives a media key, and "cmd media_session dispatch play"
# too, to the app that made sound last, or to nobody. What's new and a hang of Android's own System UI may lie over the bar.
play() {
  local at until=$((SECONDS + 120))
  while [ $SECONDS -lt $until ]; do
    # What can't be read is empty, never the page of before.
    : > "$T/page.xml"; words > "$T/words.txt"
    if [ ! -s "$T/page.xml" ]; then :
    elif grep "System UI isn.t responding" "$T/words.txt" && at=$(python3 "$here/page.py" "$T/page.xml" "Wait"); then
      echo "LOOK: System UI isn't responding, \"Wait\" tapped"; phone shell input tap $at
    elif at=$(python3 "$here/page.py" "$T/page.xml" "Skip What's new"); then phone shell input tap $at
    elif at=$(python3 "$here/page.py" "$T/page.xml" "Play"); then echo "Play tapped at $at"; phone shell input tap $at; sleep 30; return 0
    fi
    sleep 3
  done
  cat "$T/words.txt"; fail "no Play on KJB's page in 2 minutes, its words are above"
}

# retag <run> <old|new>: a hundred songs tagged again while that version plays. The numbers of a whole run go to its .mem.
retag() {
  local before after system_before system_after new_tags
  phone uninstall $app > /dev/null 2>&1 || true
  steady
  fresh "$T/$2.apk" "$T/filled"
  start
  kjb_was=$(one pidof $app)
  still
  play
  plays "the big queue does not play"
  before=$(memory $app); system_before=$(memory system system_server)
  # Far from the song playing, the 701st.
  grep 'Paper Boat' "$IDS" | sed -n 3001,3100p | cut -f1 > "$T/again.txt"
  [ "$(wc -l < "$T/again.txt")" = 100 ] || fail "not a hundred songs to tag"
  python3 "$here/songs.py" again "$T/again-$1" "$T/again.txt" "$1"
  phone push "$T/again-$1" "/data/local/tmp/again-$1"; phone push "$T/again.txt" /data/local/tmp/again.txt
  phone shell "n=0; while read -r song; do cp \"/data/local/tmp/again-$1/\$n.mp3\" \"\$song\"; content call --uri content://media/ --method scan_file --arg \"\$song\" < /dev/null > /dev/null & n=\$((n + 1)); sleep 1; done < /data/local/tmp/again.txt; wait"
  sleep 60
  plays "stopped playing"
  one "content query --uri content://media/external/audio/media --projection _id --where \"album='Small Shelf $1'\"" > "$T/new-tags.txt"
  new_tags=$(grep -c '^Row' "$T/new-tags.txt" || true)
  [ "$new_tags" = 100 ] || fail "$new_tags of the hundred in Android's list"
  after=$(memory $app); system_after=$(memory system system_server)
  in_2027
  echo "$1 $2 $before $after $system_before $system_after" > "$T/$1.mem"
}

red=(); lame=(); fell=
ready
songs
step "filled by 4.6.0's stores"
store_test old Fill460Test PHONE_DIR="$T/filled"
attempt "the device test" old device_test old androidx.test.runner.AndroidJUnitRunner
old_test=$fell
attempt "the device test" new device_test new app.lyrify.TestRunner
if [ -n "$fell" ] && [ -n "$old_test" ]; then red+=("4.6.0 fell in the device test too, whose limits are in seconds, so read both"); fi
: > "$T/memory.txt"
for run in run1/old run2/new run3/new run4/old; do
  attempt "${run%/*}" "${run#*/}" retag "${run%/*}" "${run#*/}"
  # A run that fell gives no numbers.
  [ -n "$fell" ] || cat "$T/${run%/*}.mem" >> "$T/memory.txt"
done
if [ -n "$fell" ]; then step "after the last run: the phone started again"; restarted; fi
room

step "memory"
printf 'run version KJB-before KJB-after system-before system-after (KB)\n'; cat "$T/memory.txt"
# Only the difference counts. The bound is a first guess: the new one may grow 20 MB more than 4.6.0's worst run. Without a
# run of 4.6.0 there is nothing to hold it against; a run of the new one that is missing is red already.
grew=0
awk '{ n[$2]++; kjb = $4 - $3; sys = $6 - $5; if (!($2 in k) || kjb > k[$2]) k[$2] = kjb; if (!($2 in s) || sys > s[$2]) s[$2] = sys }
  END { if (!n["new"]) { print "no run of the new KJB to judge"; exit 0 }
        if (!n["old"]) { print "no measure, read them: no run of 4.6.0 came to its end"; exit 0 }
        printf "grew at most: KJB %d KB in 4.6.0 (%d runs), %d in the new (%d runs); system %d and %d\n", k["old"], n["old"], k["new"], n["new"], s["old"], s["new"]
        exit (k["new"] <= k["old"] + 20480 && s["new"] <= s["old"] + 20480) ? 0 : 3 }' "$T/memory.txt" || grew=$?
case $grew in 0) ;; 3) red+=("the new KJB grows more") ;; *) fail "the memory table can't be read" ;; esac
now_at="the results"
beside=
if [ ${#lame[@]} != 0 ]; then
  if grep ' old ' "$T/memory.txt" > /dev/null; then beside=". 4.6.0 beside it only in part"; else beside=". THE NEW KJB JUDGED ALONE, its memory against nothing"; fi
  beside+=": $(printf '%s; ' "${lame[@]}")"
fi
[ ${#red[@]} = 0 ] || fail "$(printf '%s; ' "${red[@]}")the lines are above$beside"
echo "CHECK 2 GREEN on Android $(one getprop ro.build.version.release)$beside"
