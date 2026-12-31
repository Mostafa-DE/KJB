#!/usr/bin/env bash
# Release check 1: 4.6.0 filled by its own stores, the new KJB installed over it, KJB's own files compared, and its three books.
# Run by offline.sh from the new tree after update/build.sh.
source "$(dirname "$0")/boot.sh"
source "$(dirname "$0")/update/kjb.sh"
ready
# 4.7.1's own card is only for a phone whose Play services can cast.
echo "Google Play services: $(one dumpsys package com.google.android.gms | sed -n 's/^ *versionName=//p' | xargs)"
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

# Every card a phone that has seen 4.6.0's must be shown, in this order, as "title|words" (WhatsNew.kt, RELEASES): 4.7.1's, then 4.7.0's six.
CARDS=(
  "Take the stage on your TV|On Wi-Fi, tap the cast sign at the top, pick your TV and turn it up 🤘 Your phone is the remote. Podcasts, audiobooks and Camps play on phones only."
  "Every friend, any phone|Friends whose phone is a different kind from yours can have KJB now too. Ask whoever gave you KJB how they get it, then start a Camp and hear the same song at the same moment. Turn it up 🤘"
  "A friend sends a song?|With Listen first, you play it from its card. Tap Keep if it rocks, or it goes after 7 days. What KJB already saved stays. Want Always keep, or to be asked before each download? Pick it in Settings, Huddle."
  "Who did that?|Someone skipped your song? Now the Camp says who. It also says who went back, jumped ahead or picked a song. The host needs KJB 4.7 for it. No hard feelings 🎸"
  "Long titles move|A title or artist too long for the player now scrolls by, so you can read all of it. Yes, even that live version from 1987."
  "Chapters that read right|Chapter titles that came out as boxes now read as words, and chapters missing from the end of some long audiobooks show up. A long one without any says so."
  "Small things, tuned up|Your favourites show a heart in your library and in Search. Insights sits at the top of your main pages. Lyrics over the lock screen close once you unlock your phone."
)
shown() { python3 "$here/page.py" "$T/page.xml" "$1" > /dev/null; }
# card <n>: that card in front, whole and counted, with its button's place in $at: Next, or Done on the last.
card() {
  local card=${CARDS[$1 - 1]} button=Next
  [ $1 -lt ${#CARDS[@]} ] || button=Done
  for _ in $(seq 10); do
    if page && shown "${card%%|*}" && shown "${card#*|}" && shown "Card $1 of ${#CARDS[@]}" && at=$(python3 "$here/page.py" "$T/page.xml" $button) && sized; then return 0; fi
    sleep 2
  done
  words
  return 1
}
# cards: turned by Next, as a person does. The last one stays open.
cards() {
  local n at flat=0
  for n in $(seq ${#CARDS[@]}); do
    card $n || { red+=("What's new at $now_at: card $n of ${#CARDS[@]} is not \"${CARDS[$n - 1]%%|*}\"$(unsized), the page is above"); return 0; }
    echo "card $n of ${#CARDS[@]}: ${CARDS[$n - 1]%%|*}"
    [ $n = ${#CARDS[@]} ] || { tap_at $at; sleep 3; }
  done
}
# news <there|none>: What's new over KJB's page or not, once KJB is still; there, with every one of CARDS. System UI's "isn't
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
    [ $now = none ] || cards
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
grep -E '"whatsNewSeen": *26\b' "$T/old2/files/datastore/settings.json" > /dev/null || fail "OPEN: $was does not count its What's new as seen, so the new one's cards would be others"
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
check "a finished, a started-over and a half-heard book" books "$T/read-old2" "$T/read-new"
check "the comparison catches what is planted" planted "$T/old1" "$T/old2" "$T/new2"
check "and what is planted in a reading" planted-read "$T/read-old1" "$T/read-old2" "$T/read-new"
check "and in a book" planted-books "$T/read-old2" "$T/read-new"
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
