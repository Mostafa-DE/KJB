#!/usr/bin/env bash
# Release check 1: 4.6.0 filled by its own stores, the new KJB installed over it, KJB's own files compared.
# Run by offline.sh from the new tree after update/build.sh.
source "$(dirname "$0")/boot.sh"
source "$(dirname "$0")/update/kjb.sh"
ready
songs
step "filled by 4.6.0's stores"
store_test old Fill460Test PHONE_DIR="$T/filled"

red=()
since() { one dumpsys package $app | sed -n 's/.*firstInstallTime=//p' | sort -u; }
if [ "$(one getprop ro.build.version.sdk)" -lt 33 ]; then
  [ -e "$T/real.apk" ] || fail "no 4.6.0 with its manifest mended was built"
  source "$here/before13.sh"
fi
step "$was, filled"
fresh "$T/old.apk" "$T/filled"

# What the new version's first card says and 4.7.0's didn't.
CARD="~Skip a few songs, then stay with one: Autoplay goes on with songs like that one, and Smart shuffle mixes some in."
# news <there|none>: What's new over KJB's page or not, once KJB is still; there, by the first card's own words. System UI's "isn't
# responding" is put off by its "Wait": KJB shows What's new once it has the focus. A page not read, or not KJB's, is no answer.
news() {
  local at now flat=0
  for _ in $(seq 6); do
    rm -f "$T/page.xml"; words
    if [ ! -s "$T/page.xml" ]; then sleep 5; continue; fi
    if at=$(python3 "$here/page.py" "$T/page.xml" "System UI isn't responding" > /dev/null && python3 "$here/page.py" "$T/page.xml" Wait) && sized; then
      echo "LOOK: System UI isn't responding: \"Wait\" tapped"; tap_at $at; sleep 10; continue
    fi
    if python3 "$here/page.py" "$T/page.xml" "Skip What's new" > /dev/null; then now=there
    elif python3 "$here/page.py" "$T/page.xml" Tools > /dev/null; then now=none
    else sleep 5; continue; fi
    echo "What's new: $now, must be $1"
    [ $now = "$1" ] || red+=("What's new at $now_at: $now, must be $1")
    [ $now = none ] || python3 "$here/page.py" "$T/page.xml" "$CARD" > /dev/null || red+=("the first card at $now_at: not the new version's words")
    return 0
  done
  red+=("OPEN: What's new at $now_at: the page can't be read$([ $flat = 0 ] || echo ", no \"Wait\"$(unsized)")")
}
# visit <name> [there|none]: a start, and what What's new must do in it.
visit() {
  step "$1"
  start
  still
  if [ -n "${2:-}" ]; then news "$2"; else words; fi
  leave "$1"
}
visit old1
visit old2
installed=$(since)
[ -n "$installed" ] || fail "no install time"

step "the new KJB over $was"
phone install -r "$T/new.apk"
reach
[ "$(since)" = "$installed" ] || fail "installed anew, not over $was"
copy placed
visit new1 there
visit new2 none
in_2027
room

step "read by each version's own stores"
read_by old old1 read-old1
read_by old old2 read-old2
read_by new new2 read-new

check() { step "$1"; python3 "$here/compare.py" "${@:2}" || red+=("$1"); }
check "the update alone changes no file" same "$T/old2" "$T/placed"
check "every value of $was, after two starts of the new one" kept "$T/old1" "$T/old2" "$T/new2"
check "what KJB does once per version was done" once "$T/old2" "$T/new2"
check "both read the same" read "$T/read-old1" "$T/read-old2" "$T/read-new"
check "the comparison catches what is planted" planted "$T/old1" "$T/old2" "$T/new2"
check "and what is planted in a reading" planted-read "$T/read-old1" "$T/read-old2" "$T/read-new"
if [ -d "$T/new-over" ]; then
  over=("$T/filled" "$T/fell" "$T/old1" "$T/new-over")
  check "nothing lost by the new KJB over the crashed real 4.6.0" over "${over[@]}"
  check "and what is planted there" planted-over "${over[@]}"
fi
step "said by the new one and not by $was"
sort -u "$T/old1.log" "$T/old2.log" > "$T/old.log"
sort -u "$T/new1.log" "$T/new2.log" | comm -13 "$T/old.log" - > "$T/said.log"
cut -c1-300 "$T/said.log" | head -80
! grep -iE 'unreadable|not readable|not written|started over|starting over|work failed' "$T/said.log" || red+=("$now_at")
now_at="the comparisons with $was"
[ ${#red[@]} = 0 ] || fail "$(printf '%s; ' "${red[@]}")the values are above, under each name"
echo "CHECK 1 GREEN on Android $(one getprop ro.build.version.release), from $was"
