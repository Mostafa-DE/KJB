#!/usr/bin/env bash
# Release check 1: 4.6.0 filled by its own stores, the new KJB installed over it, KJB's own files compared.
# Run by offline.sh from the new tree after update/build.sh.
source "$(dirname "$0")/boot.sh"
source "$(dirname "$0")/update/kjb.sh"
ready
songs
step "filled by 4.6.0's stores"
store_test old Fill460Test PHONE_DIR="$T/filled"

if [ "$(one getprop ro.build.version.sdk)" -lt 33 ]; then
  step "the real 4.6.0, as it was released, crashes as it starts"
  [ -e "$T/real.apk" ] || fail "no 4.6.0 with its manifest mended was built"
  fresh "$T/real.apk" "$T/filled"
  phone logcat -c
  one am start -W -n $app/app.lyrify.ui.MainActivity
  why=; until=$((SECONDS + 60))
  while [ -z "$why" ] && [ $SECONDS -lt $until ]; do sleep 2; said > "$T/said-now.txt"; why=$(died); done
  echo "the real 4.6.0: ${why:-no crash in 60 s}"
  [ "$why" = "java.lang.RuntimeException: Permission $app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION is required by your application to receive broadcasts, please add it to your manifest" ] \
    || fail "the fault isn't there any more"
  # Its data goes with it, and its error window.
  phone uninstall $app
  screen
fi
step "$was, filled"
fresh "$T/old.apk" "$T/filled"

visit() {
  step "$1"
  start
  still
  words
  leave "$1"
}
visit old1
visit old2
since() { one dumpsys package $app | sed -n 's/.*firstInstallTime=//p' | sort -u; }
installed=$(since)
[ -n "$installed" ] || fail "no install time"

step "the new KJB over $was"
phone install -r "$T/new.apk"
reach
[ "$(since)" = "$installed" ] || fail "installed anew, not over 4.6.0"
copy placed
visit new1
visit new2
in_2027
room

step "read by each version's own stores"
read_by old old1 read-old1
read_by old old2 read-old2
read_by new new2 read-new

red=()
check() { step "$1"; python3 "$here/compare.py" "${@:2}" || red+=("$1"); }
check "the update alone changes no file" same "$T/old2" "$T/placed"
check "every value of $was, after two starts of the new one" kept "$T/old1" "$T/old2" "$T/new2"
check "what KJB does once per version was done" once "$T/old2" "$T/new2"
check "both read the same" read "$T/read-old1" "$T/read-old2" "$T/read-new"
check "the comparison catches what is planted" planted "$T/old1" "$T/old2" "$T/new2"
check "and what is planted in a reading" planted-read "$T/read-old1" "$T/read-old2" "$T/read-new"
step "said by the new one and not by $was"
sort -u "$T/old1.log" "$T/old2.log" > "$T/old.log"
sort -u "$T/new1.log" "$T/new2.log" | comm -13 "$T/old.log" - > "$T/said.log"
cut -c1-300 "$T/said.log" | head -80
! grep -iE 'unreadable|not readable|not written|started over|starting over|work failed' "$T/said.log" || red+=("$now_at")
now_at="the comparisons with $was"
[ ${#red[@]} = 0 ] || fail "$(printf '%s; ' "${red[@]}")the values are above, under each name"
echo "CHECK 1 GREEN on Android $(one getprop ro.build.version.release), from $was"
