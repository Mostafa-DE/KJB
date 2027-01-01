#!/usr/bin/env bash
# Release check 2: an older KJB filled by its own stores, the new one installed over it, KJB's own files compared, its three
# books, a backup of the old one restored by the new one, the history on its page, a song after a book, and Autoplay after a song.
# Run by offline.sh from the new tree after update/build.sh.
source "$(dirname "$0")/boot.sh"
source "$(dirname "$0")/update/kjb.sh"
ready
# The first card names Google Cast TVs only where Play services can cast. Every Android phone has all six.
echo "Google Play services: $(one dumpsys package com.google.android.gms | sed -n 's/^ *versionName=//p' | xargs)"
songs
step "filled by $was's stores"
store_test old Fill470Test PHONE_DIR="$T/filled"
fresh "$T/old.apk" "$T/filled"

red=()
# The new version's first card, which 4.7.0 has not, and how many it shows over either: the test build 29 has the same card, alone.
CARD="Take the stage on your TV" COUNT="Card 1 of 6"
# news <there|none>: What's new over KJB's page or not, once KJB is still; there, in the new one with its own first card and count.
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
    [ $now = none ] || [ -n "$open" ] || { python3 "$here/page.py" "$T/page.xml" "$CARD" && python3 "$here/page.py" "$T/page.xml" "$COUNT"; } > /dev/null || red+=("the first card at $now_at: not the new version's, \"$CARD\", \"$COUNT\"")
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
grep -E "\"whatsNewSeen\": *$WAS_CODE\b" "$T/old2/files/datastore/settings.json" > /dev/null || fail "OPEN: $was does not count its What's new as seen, so the new one's start would say nothing"
# Put in last, as any start ends it: the update comes while a play on a TV is still open.
step "a play still open"
cp -r "$T/old2" "$T/filled-open"
store_test old Fill470Test OPEN_PLAY=1 PHONE_DIR="$T/filled-open"
lay "$T/filled-open"
copy open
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
read_by old open read-open
read_by new new2 read-new

check() { step "$1"; python3 "$here/compare.py" "${@:2}" || red+=("$1"); }
check "the update alone changes no file" same "$T/open" "$T/placed"
check "every value of $was's after two starts of the new one" kept "$T/old1" "$T/open" "$T/new2"
check "What's new counts as seen, before and after" once "$T/open" "$T/new2"
check "both read the same" read "$T/read-old1" "$T/read-open" "$T/read-new"
check "a finished, a started-over and a half-heard book" books "$T/read-open" "$T/read-new"
check "the comparison catches what is planted" planted "$T/old1" "$T/open" "$T/new2"
check "and what is planted in a reading" planted-read "$T/read-old1" "$T/read-open" "$T/read-new"
check "and in a book" planted-books "$T/read-open" "$T/read-new"

step "a backup of $was's, restored by each version into an empty phone"
store_test old Fill470Test EMPTY=1 PHONE_DIR="$T/empty"
for v in old new; do store_test $v Read470Test PHONE_DIR="$T/empty" READ_TO="$T/back-$v" RESTORE="$T/read-open/backup.zip"; done
check "every play of $was's backup is in the new one" back "$T/read-open" "$T/back-new"
check "the new one restores it as $was does" restored "$T/back-old" "$T/back-new" stores old
check "and what is planted in a restored phone" planted-back "$T/back-old" "$T/read-open" "$T/back-new"
# said_anew <log>...: what the new one said in them and $was in none of its own (old.log); red for a word of something lost.
said_anew() {
  sort -u "$@" | comm -13 "$T/old.log" - > "$T/said.log"
  cut -c1-300 "$T/said.log" | head -80
  ! grep -iE 'unreadable|not readable|not written|started over|starting over|work failed' "$T/said.log" || red+=("$now_at")
}
step "said by the new one and not by $was"
sort -u "$T/old1.log" "$T/old2.log" > "$T/old.log"
said_anew "$T/new1.log" "$T/new2.log"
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
# After every copy the comparisons need, as opening Insights may keep what it showed.
step "the new one shows the history"
start; still; words
flat=0
at=$(python3 "$here/page.py" "$T/page.xml" Insights) && sized || ends "OPEN: no Insights$(unsized) on KJB's page"
tap_at $at
shown=none
for _ in $(seq 24); do
  sleep 5; alive
  rm -f "$T/page.xml"; page || continue
  if python3 "$here/page.py" "$T/page.xml" "~listening time" > /dev/null; then shown=there; break; fi
done
words
echo "the time listened this month: $shown, must be there"
[ $shown = there ] || red+=("$now_at: Insights has no time listened")
leave history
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
step "Autoplay, For you and the weekly mix as $was ships them"
# playing: the title of the song KJB plays, by Android's own list; nothing when it plays none.
playing() { one dumpsys media_session | grep -A15 "package=$app" | sed -nE '/state=(PLAYING\(3\)|3),/,/metadata:/s/.*metadata:.*description=([^,]*),.*/\1/p' | grep -vx null || true; }
store_test old Fill470Test SHIPPED=1 PHONE_DIR="$T/filled-shipped"
phone uninstall $app
fresh "$T/old.apk" "$T/filled-shipped"
# Closed on the screen, so that its own For you is there.
start; leave shipped-old "as it is"
put "$T/new.apk" -r
reach
start; still; alive; news none
# 2,000 songs heard once and 5,000 never: enough for its 20. Without a mix the card would not be there.
python3 "$here/page.py" "$T/page.xml" "For you, New through the day" || red+=("$now_at: no For you on KJB's page")
flat=0
at=$(python3 "$here/page.py" "$T/page.xml" Play) && sized || ends "OPEN: no Play$(unsized) on KJB's page"
tap_at $at
first= second= before=
for _ in $(seq 60); do
  sleep 2; now=$(playing)
  # Said twice, so no title on its way in is taken for a song.
  if [ -n "$now" ] && [ "$now" = "$before" ]; then
    first=${first:-$now}
    [ "$now" = "$first" ] || { second=$now; break; }
  fi
  before=$now
done
echo "played: ${first:-nothing}, then ${second:-nothing}"
[ -n "$first" ] || ends "OPEN: the song did not play"
[ -n "$second" ] || ends "no other song in 2 minutes after one of 40 seconds: Autoplay did not go on"
phone shell input keyevent KEYCODE_MEDIA_PAUSE
for _ in $(seq 15); do plays || break; sleep 2; done
! plays || ends "OPEN: it does not pause"
leave shipped-1
start; leave shipped-2 "as it is"
step "said then by the new one and not by $was"
sort -u "$T/shipped-old.log" -o "$T/old.log" "$T/old.log"
said_anew "$T/shipped-1.log" "$T/shipped-2.log"
check "every old play after Autoplay, and nothing new but what was played, offered and looked at since" since "$T/shipped-old" "$T/shipped-2"
check "and an old play lost then" planted-since "$T/shipped-old" "$T/shipped-2"
now_at="the comparisons"
[ ${#red[@]} = 0 ] || fail "$(printf '%s; ' "${red[@]}")the values are above, under each name"
echo "CHECK 2 GREEN from $was on Android $(one getprop ro.build.version.release)$unreached"
