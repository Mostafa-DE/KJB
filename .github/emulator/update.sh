#!/usr/bin/env bash
# Release check 2: 4.7.0 filled by its own stores, the new KJB installed over it, KJB's own files compared, and its three books.
# Run by offline.sh from the new tree after update/build.sh.
source "$(dirname "$0")/boot.sh"
source "$(dirname "$0")/update/kjb.sh"
ready
songs
step "filled by $was's stores"
store_test old Fill470Test PHONE_DIR="$T/filled"
fresh "$T/old.apk" "$T/filled"

red=()
# What the new version's first card says and 4.7.0's didn't.
CARD="~Skip a few songs, then stay with one: Autoplay goes on with songs like that one, and Smart shuffle mixes some in."
# news <there|none>: What's new over KJB's page or not, once KJB is still; there, in the new one by the first card's own words.
# System UI's "isn't responding" is put off by its "Wait":
# KJB shows What's new once it has the focus. A page not read, or not KJB's, is no answer; what $was does is no fault of the new one.
news() {
  local at now flat=0 open=
  [[ "$now_at" != old* ]] || open="OPEN: "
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
    [ $now = "$1" ] || red+=("${open}What's new at $now_at: $now, must be $1")
    [ $now = none ] || [ -n "$open" ] || python3 "$here/page.py" "$T/page.xml" "$CARD" > /dev/null || red+=("the first card at $now_at: not the new version's words")
    return 0
  done
  red+=("OPEN: What's new at $now_at: the page can't be read$([ $flat = 0 ] || echo ", no \"Wait\"$(unsized)")")
}
# visit <name> <there|none>: a start, and what What's new must do in it.
visit() {
  step "$1"
  start
  still
  news "$2"
  leave "$1"
}
# Each version opens its own in the first of its starts, and then counts it as seen.
visit old1 there
visit old2 none
grep -E '"whatsNewSeen": *27\b' "$T/old2/files/datastore/settings.json" > /dev/null || fail "OPEN: $was does not count its What's new as seen, so the new one's start would say nothing"
since() { one dumpsys package $app | sed -n 's/.*firstInstallTime=//p' | sort -u; }
installed=$(since)
[ -n "$installed" ] || fail "no install time"

step "the new KJB over it"
put "$T/new.apk" -r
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
check "every value of $was's after two starts of the new one" kept "$T/old1" "$T/old2" "$T/new2"
check "What's new counts as seen, before and after" once "$T/old2" "$T/new2"
check "both read the same" read "$T/read-old1" "$T/read-old2" "$T/read-new"
check "a finished, a started-over and a half-heard book" books "$T/read-old2" "$T/read-new"
check "the comparison catches what is planted" planted "$T/old1" "$T/old2" "$T/new2"
check "and what is planted in a reading" planted-read "$T/read-old1" "$T/read-old2" "$T/read-new"
check "and in a book" planted-books "$T/read-old2" "$T/read-new"
step "said by the new one and not by $was"
sort -u "$T/old1.log" "$T/old2.log" > "$T/old.log"
sort -u "$T/new1.log" "$T/new2.log" | comm -13 "$T/old.log" - > "$T/said.log"
cut -c1-300 "$T/said.log" | head -80
! grep -iE 'unreadable|not readable|not written|started over|starting over|work failed' "$T/said.log" || red+=("$now_at")
[ ${#red[@]} = 0 ] || echo "SO FAR RED: $(printf '%s; ' "${red[@]}")"

# plays: whether KJB plays, by Android's own list.
plays() { one dumpsys media_session | grep -A15 "package=$app" | grep -E 'state=(PLAYING\(3\)|3),' > /dev/null; }
# ends <why>: no way on; what was red before is said with it.
ends() { words; fail "${red[*]:+$(printf '%s; ' "${red[@]}")}$1"; }
# song_over <old|new>: the half-heard book's queue plays the song at its end to its end; then KJB is closed and opened once more.
song_over() {
  local played= at
  start; still; news none
  flat=0
  at=$(python3 "$here/page.py" "$T/page.xml" Play) && sized || ends "OPEN: no Play$(unsized) on KJB's page"
  tap_at $at
  for _ in $(seq 60); do
    sleep 2
    if plays; then played=1; elif [ -n "$played" ]; then break; fi
  done
  [ -n "$played" ] || ends "OPEN: the song did not play"
  ! plays || ends "still plays 2 minutes after a song of 40 seconds"
  sleep 5; words
  leave "song-$1"
  start; still; words
  leave "again-$1"
  read_by "$1" "again-$1" "read-again-$1"
}
step "a half-heard book whose queue ends with a song"
store_test old Fill470Test BOOK_QUEUE=1 PHONE_DIR="$T/filled-book"
phone uninstall $app
fresh "$T/old.apk" "$T/filled-book"
put "$T/new.apk" -r
reach
song_over new
check "the song over and KJB opened again, the book is where it was" ended "$T/read-again-new"
step "not judged: the same in $was, to see that the comparison tells the two apart"
phone uninstall $app
fresh "$T/old.apk" "$T/filled-book"
song_over old 2>&1 | sed -u 's/^RED at/LOOK: not reached, it ended at/' || true
unreached="; the case of a song after a book NOT reached, so nothing is said of it"
if [ -d "$T/read-again-old" ]; then
  python3 "$here/compare.py" ended "$T/read-again-old" || true
  if python3 "$here/compare.py" reached "$T/read-again-old"; then unreached=; fi
fi
[ -z "$unreached" ] || echo "LOOK${unreached#;}"
now_at="the comparisons"
[ ${#red[@]} = 0 ] || fail "$(printf '%s; ' "${red[@]}")the values are above, under each name"
echo "CHECK 2 GREEN on Android $(one getprop ro.build.version.release)$unreached"
