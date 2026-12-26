#!/usr/bin/env bash
# Release check 3: a backup by 4.6.0 and one by the new KJB, saved and restored by taps as a person would. 4.6.0 with its own
# backup is the measure: each other pair must end with the same. Run by offline.sh from the new tree after update/build.sh.
source "$(dirname "$0")/boot.sh"
source "$(dirname "$0")/update/kjb.sh"

# The page by its words (page.py): a text or a spoken label, whole, case aside; ~word for one that holds it.
see() {
  for _ in $(seq 10); do
    if phone shell uiautomator dump /data/local/tmp/page.xml 2>&1 | grep 'dumped to' > /dev/null; then
      one cat /data/local/tmp/page.xml > "$T/page.xml"
      python3 "$here/page.py" "$T/page.xml" "$1"; return
    fi
    sleep 2
  done
  fail "the page can't be read"
}
lost() { words; fail "$1, the page is above"; }
swipe() { phone shell "s=\$(wm size | tail -1 | sed 's/.*: //'); w=\${s%x*}; h=\${s#*x}; input swipe \$((w / 2)) \$((h * $1 / 100)) \$((w / 2)) \$((h * $2 / 100)) 400"; sleep 1; }
# seek <words>: scrolled down to, then up; where it is, in $at.
seek() {
  local way
  for way in "70 45" "45 70"; do
    for _ in $(seq 25); do
      if at=$(see "$1"); then return 0; fi
      swipe $way
    done
  done
  lost "no \"$1\""
}
tap() { seek "$1"; phone shell input tap $at; sleep 3; }
# logged <seconds> <pattern>: the first line KJB logs with it since its start, in $line.
logged() {
  local until=$((SECONDS + $1))
  while [ $SECONDS -lt $until ]; do
    said > "$T/said-now.txt"
    line=$(grep -E "$2" "$T/said-now.txt" | head -1 || true)
    [ -z "$line" ] || { echo "$line"; return 0; }
    sleep 3
  done
  lost "KJB logged no \"$2\" in $1 s"
}

# in_kjb: before the first tap after a start, till KJB's own page is there in two looks 5 s apart. What's new, which comes by
# itself once after an update, is skipped by its own button. Before that, for the reader and never judged: does Back put it
# away, or a drag down, as they would for a person?
in_kjb() {
  local calm=0 pressed=0 asked=0 from=$SECONDS
  while [ $((SECONDS - from)) -lt 120 ]; do
    if [ $asked = 0 ] && see "Skip What's new" > /dev/null; then
      asked=1; calm=0
      echo "What's new is there $((SECONDS - opened)) s after the start"; screen
      phone shell input keyevent KEYCODE_BACK; sleep 4
      if see "Skip What's new" > /dev/null; then
        echo "LOOK: Back did not close What's new"; screen
        swipe 40 90; sleep 4
        if see "Skip What's new" > /dev/null; then echo "LOOK: a drag down did not either"; else echo "LOOK: a drag down did"; fi
      else
        echo "LOOK: Back closed What's new"
      fi
    elif at=$(see "Skip What's new"); then
      echo "What's new lies over the page $((SECONDS - opened)) s after the start: its Skip pressed"
      phone shell input tap $at; pressed=$((pressed + 1)); calm=0
    elif see Tools > /dev/null; then
      calm=$((calm + 1)); [ $calm -lt 2 ] || return 0
    else
      calm=0
    fi
    sleep 5
  done
  [ $pressed -lt 2 ] || lost "What's new doesn't close: its Skip pressed $pressed times in 120 s"
  lost "KJB's own page not there in 120 s"
}
# Tools, Settings, Backup: its rows shown.
backup_rows() {
  in_kjb
  tap Tools; tap Settings; seek Backup; swipe 60 40
  # Opened once, KJB keeps it open.
  see "Back up now" > /dev/null || tap Backup
}
# A bench build saves in a folder that is picked, and in this one alone: known by the first of its albums.
pick_folder() {
  sleep 3
  for _ in 1 2 3; do
    if see "~Big Shelf" > /dev/null; then break; fi
    if see "KJB test" > /dev/null; then tap "KJB test"; else tap Music; fi
  done
  see "~Big Shelf" > /dev/null || lost "not in Music/KJB test"
  tap "Use this folder"; tap Allow
}
# back_up <name>: saved by KJB through Android's own page, fetched as <name>.zip; its files read too.
back_up() {
  step "backup $1"
  phone shell "rm -f '$card/Music/KJB test/'*.zip"
  opened=$SECONDS; start; still; backup_rows
  tap "Back up now"
  pick_folder
  logged 180 '(^|: )backup: (not )?saved'
  [[ "$line" != *"not saved"* ]] || fail "KJB saved no backup"
  phone exec-out "cat '$card/Music/KJB test/KJB backup '*.zip" > "$T/$1.zip"
  python3 -m zipfile -t "$T/$1.zip" || fail "no whole backup saved"
  echo "$1: $(wc -c < "$T/$1.zip") bytes"
  leave "$1"
}
# Android's page opens on the files last used, or not; Downloads has it.
pick_backup() {
  local way
  sleep 3
  for way in recent downloads; do
    [ $way = recent ] || { tap "Show roots"; tap Downloads; }
    for _ in 1 2 3 4 5; do
      if at=$(see "~KJB check"); then phone shell input tap $at; return 0; fi
      sleep 2
    done
  done
  lost "the backup is not on Android's page"
}
# restore <old|new> <made>: that version, set up and empty, restores <made>.zip; what it then holds goes to read-<made>-in-<version>.
restore() {
  local name="$2-in-$1"
  if [ "$1" = old ]; then step "$2 restored by $was"; else step "$2 restored by the new version"; fi
  phone uninstall $app
  fresh "$T/$1.apk" "$T/empty"
  phone push "$T/$2.zip" "$card/Download/KJB check.zip"
  phone shell "touch '$card/Download/KJB check.zip'; content call --uri content://media/ --method scan_file --arg '$card/Download/KJB check.zip'"
  opened=$SECONDS; start; still; backup_rows
  tap Restore
  pick_backup
  logged 180 'restore: (read|unreadable|file not opened)'
  [[ "$line" == *"restore: read"* ]] || fail "the backup not read"
  sleep 3; words
  # The sheet's button: the last of that word.
  tap Restore
  logged 600 'sections restored'
  sed -E 's/^.*(restore: )/\1/' <<< "$line" > "$T/$name.txt"
  grep -q ' 0 failed;' "$T/$name.txt" || red+=("$name: a part failed")
  sleep 3; words
  leave "$name"
  read_by "$1" "$name" "read-$name"
}
# lock_page: whether KJB's lyrics page is among Android's open pages; the page on top and the lock screen with it.
lock_page() {
  one dumpsys activity activities > "$T/pages.txt"
  if [ ! -s "$T/pages.txt" ]; then echo "not known, Android's pages can't be read"
  elif grep 'Hist .*LockLyricsActivity' "$T/pages.txt" > /dev/null; then echo there; else echo gone; fi
  grep -oE '[kK]eyguardShowing=[a-z]+|[a-z]*ResumedActivity[:=].*' "$T/pages.txt" | sort -u | cut -c1-160 | sed 's/^/   /'
}
# lyrics_locked: the lyrics over the lock screen, which has no code: are they gone 5 s after unlocking? The new version, on the
# filled phone, "Show when locked" on; the songs it plays have lyrics beside them.
lyrics_locked() {
  local n song plays=
  cp -r "$T/filled" "$T/locked"
  python3 -c 'import json, sys
f = sys.argv[1]; v = json.load(open(f)); v["nav"]["whatsNewSeen"] = 27; v.setdefault("lyrics", {})["showWhenLocked"] = True; open(f, "w").write(json.dumps(v))' "$T/locked/files/datastore/settings.json"
  phone uninstall $app
  fresh "$T/new.apk" "$T/locked"
  phone shell appops set $app SYSTEM_ALERT_WINDOW allow
  phone shell locksettings set-disabled false
  for n in $(seq 0 2 38); do printf '[00:%02d.00]Paper boat line %d\n' "$n" "$n"; done > "$T/lines.lrc"
  sed -n '701,710s/\.mp3\t.*//p' "$IDS" > "$T/play.txt"
  while read -r song; do phone push "$T/lines.lrc" "$song.lrc" < /dev/null > /dev/null; done < "$T/play.txt"
  opened
  for n in $(seq 36); do said > "$T/said-now.txt"; ! grep 'library: 7500 songs read' "$T/said-now.txt" || break; sleep 5; done
  phone shell input keyevent KEYCODE_MEDIA_PLAY
  for n in $(seq 10); do
    sleep 3
    one dumpsys media_session | grep -A15 "package=$app" > "$T/kjb-session.txt"
    if grep -E 'state=(PLAYING\(3\)|3),' "$T/kjb-session.txt" | cut -c1-160; then plays=1; break; fi
  done
  [ -n "$plays" ] || { echo "LOOK: the lyrics over the lock screen were not reached: no song plays"; words; return 0; }
  phone shell input keyevent KEYCODE_SLEEP; sleep 8; screen
  phone shell input keyevent KEYCODE_WAKEUP; sleep 5; screen
  echo "LOOK: the phone locked and its screen on, the lyrics page: $(lock_page)"; words
  phone shell wm dismiss-keyguard; sleep 5
  echo "LOOK: 5 s after unlocking, the lyrics page: $(lock_page)"; screen
  phone logcat -d | grep USER_PRESENT | tail -3 | cut -c1-400 | sed 's/^/   /'
}

red=()
ready
songs
step "filled by 4.6.0's stores, and a phone set up and nothing more"
store_test old Fill460Test PHONE_DIR="$T/filled"
store_test old Fill460Test EMPTY=1 PHONE_DIR="$T/empty"
step "$was, filled"
fresh "$T/old.apk" "$T/filled"
back_up made-old
step "the new KJB over $was"
phone install -r "$T/new.apk"
reach
back_up made-new

measure=made-old-in-old
restore old made-old
restore new made-old
restore old made-new
restore new made-new
in_2027
room

step "the measure is no empty phone"
read_by old empty read-empty
if python3 "$here/compare.py" restored "$T/read-$measure" "$T/read-empty" > "$T/empty.txt"; then fail "a phone with nothing restored passes"; fi
grep 'READ DIFFERENTLY' "$T/empty.txt"
for name in made-old-in-new made-new-in-old made-new-in-new; do
  step "$name holds what $measure does"
  cat "$T/$measure.txt" "$T/$name.txt"
  cmp "$T/$measure.txt" "$T/$name.txt" || red+=("$name says something else")
  python3 "$here/compare.py" restored "$T/read-$measure" "$T/read-$name" || red+=("$name")
done
step "not judged: what a restore by $was leaves behind or reads anew"
read_by old made-old read-made-old
python3 "$here/compare.py" restored "$T/read-made-old" "$T/read-$measure" || true
step "not judged: the lyrics over the lock screen, once it is unlocked"
lyrics_locked 2>&1 | sed 's/^RED at/LOOK: not reached, it ended at/' || true

now_at="the comparisons with $was"
[ ${#red[@]} = 0 ] || fail "$(printf '%s; ' "${red[@]}")the values are above, under each name"
echo "CHECK 3 GREEN on Android $(one getprop ro.build.version.release), against $was"
