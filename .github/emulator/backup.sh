#!/usr/bin/env bash
# Release check 3: a backup by 4.6.0 and one by the new KJB, saved and restored by taps as a person would. 4.6.0 with its own
# backup is the measure: each other pair must end with the same. Run by offline.sh from the new tree after update/build.sh.
source "$(dirname "$0")/boot.sh"
source "$(dirname "$0")/update/kjb.sh"

# System UI's windows that said it hangs, one line each: the version whose process was there when it hung, the stage, when it hung.
: > "$T/hangs.txt"
# A look at the page is mostly made in a shell of its own, whose end ends nothing: it writes why, and the check ends here.
trap 'fail "$(cat "$T/red-now.txt")"' USR1
red_now() { echo "$1" > "$T/red-now.txt"; kill -USR1 $$; }
hangs() { grep -c "^$1|" "$T/hangs.txt" || true; }
# hung_before: named and never red, no KJB was on the phone then.
hung_before() { [ "$(hangs before)" = 0 ] || echo ", before any KJB was installed $(hangs before)"; }
hang_count() {
  echo "System UI not responding: $was $(hangs old), new version $(hangs new)$([ "$(hangs none)" = 0 ] || echo ", KJB installed and not open $(hangs none)")$(hung_before)"
  sed 's/^/   /' "$T/hangs.txt"
  [ "$(hangs new)" = 0 ] || echo "FINDING: System UI hung with the new version open"
}
# kept <file> <words>: what the phone answers, for hung.py; an error is kept beside it by the file's name.
kept() {
  one "$2" > "$T/hung/$1" 2> "$T/hung/error.txt" || echo "exit $?" >> "$T/hung/error.txt"
  sed "s|^|$1: |" "$T/hung/error.txt" >> "$T/hung/errors.txt" || true
}
# hang_why: what tells why, fetched and read by hung.py. KJB's start empties the log, so what Android keeps elsewhere comes too.
# Android writes a hang's trace before it shows the window: nothing to wait for.
hang_why() {
  local f
  rm -rf "${T:?}/hung"; mkdir -p "$T/hung/anr"
  phone logcat -d -v time | tr -d '\r' > "$T/hung/log.txt" || true
  phone logcat -b events -d -v time | tr -d '\r' > "$T/hung/events.txt" || true
  kept list.txt "id -u; ls -la /data/anr"
  kept names.txt "ls /data/anr"
  for f in $(cat "$T/hung/names.txt"); do kept "anr/$f" "cat /data/anr/$f"; done
  kept lastanr.txt "dumpsys activity lastanr"
  kept dropbox.txt "dumpsys dropbox --print system_app_anr"
  kept media.txt "dumpsys media_session"
  echo "$1" > "$T/hung/pidof.txt"
  cp "$T/installs.txt" "$T/hung/" 2> /dev/null || true
  echo "when not known" > "$T/hung/when.txt"; echo "new why it hung can't be read: against the new version" > "$T/hung/whose.txt"
  python3 "$here/hung.py" "$T/hung" $app || echo "LOOK: why it hangs can't be read"
}
# hung: the page just read is Android's window on an app that doesn't respond. KJB's own is red at once. System UI's, by Android's
# focus and by its words: why, then "Wait", three times in a stage at most. 1 when it is neither.
hung() {
  local open now=none pid whose focus at flat=0
  focus=$(one dumpsys window | grep -oE 'mCurrentFocus=.*' | tail -1)
  case "$focus" in
    *"Not Responding: $app"*) red_now "KJB itself doesn't respond: $focus"; return 0 ;;
    *"Not Responding: com.android.systemui"*) at=$(python3 "$here/page.py" "$T/page.xml" "System UI isn't responding") || return 1 ;;
    *) return 1 ;;
  esac
  pid=$(one pidof $app) || true
  [ -z "$pid" ] || now=$(cat "$T/installed.txt")
  echo "LOOK: System UI isn't responding, at \"$now_at\"; KJB open now: ${now/old/$was}"
  hang_why "$pid"
  read -r open whose < "$T/hung/whose.txt"
  echo "LOOK: counted as \"${open/old/$was}\": $whose"
  echo "$open|$now_at|installed: $(cat "$T/installed.txt"); it hung $(cat "$T/hung/when.txt"); $whose" >> "$T/hangs.txt"
  if [ "$(grep -cF "|$now_at|" "$T/hangs.txt")" -gt 3 ]; then red_now "System UI hangs for the 4th time in this stage"; return 0; fi
  at=$(python3 "$here/page.py" "$T/page.xml" Wait) || return 0
  # The same hang, counted once.
  until sized; do
    if [ $flat = 5 ]; then red_now "no \"Wait\"$(unsized) on System UI's window"; return 0; fi
    sleep 2; page && at=$(python3 "$here/page.py" "$T/page.xml" Wait) || return 0
  done
  echo "LOOK: \"Wait\" tapped"; tap_at $at; sleep 5
}

# The page by its words (page.py): a text or a spoken label, whole, case aside; ~word for one that holds it.
see() {
  for _ in $(seq 10); do
    [ ! -e "$T/red-now.txt" ] || return 1
    if phone shell uiautomator dump /data/local/tmp/page.xml 2>&1 | grep 'dumped to' > /dev/null; then
      one cat /data/local/tmp/page.xml > "$T/page.xml"
      if grep "t responding" "$T/page.xml" > /dev/null && hung >&2; then continue; fi
      python3 "$here/page.py" "$T/page.xml" "$1"; return
    fi
    sleep 2
  done
  fail "the page can't be read"
}
lost() { words; fail "$1, the page is above"; }
swipe() { phone shell "s=\$(wm size | tail -1 | sed 's/.*: //'); w=\${s%x*}; h=\${s#*x}; input swipe \$((w / 2)) \$((h * $1 / 100)) \$((w / 2)) \$((h * $2 / 100)) 400"; sleep 1; }
# seek <words>: scrolled down to, then up, also while it has no size; where it is, in $at.
seek() {
  local way moved=0 flat=0
  for way in "70 45" "45 70"; do
    for _ in $(seq 25); do
      if at=$(see "$1") && sized; then return 0; fi
      swipe $way; moved=$((moved + 1))
    done
  done
  lost "no \"$1\"$(unsized $moved)"
}
tap() { seek "$1"; tap_at $at; sleep 3; }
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
  local calm=0 pressed=0 asked=0 flat=0 from=$SECONDS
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
      calm=0
      if sized; then
        echo "What's new lies over the page $((SECONDS - opened)) s after the start: its Skip pressed"
        tap_at $at; pressed=$((pressed + 1))
      fi
    elif see Tools > /dev/null; then
      calm=$((calm + 1)); [ $calm -lt 2 ] || return 0
    else
      calm=0
    fi
    sleep 5
  done
  [ $pressed -lt 2 ] || lost "What's new doesn't close: its Skip pressed $pressed times in 120 s"
  [ $flat = 0 ] || [ $pressed -gt 0 ] || lost "no \"Skip What's new\"$(unsized)"
  lost "KJB's own page not there in 120 s"
}
# Tools, Settings, Backup: its rows shown.
backup_rows() {
  in_kjb
  tap Tools; tap Settings; seek Backup; swipe 60 40
  # Opened once, KJB keeps it open.
  see "Back up now" > /dev/null || tap Backup
}
# finger <x> <y>: a short touch told by the phone's own touch screen. Android 11's `input tap` doesn't say that it is a finger, and
# the rows of Android's own page open for none else.
finger() {
  local file largest
  placed $1 $2
  phone shell getevent -lp > "$T/devices.txt"
  read -r file largest <<< "$(python3 "$here/finger.py" find "$T/devices.txt")"
  if [ -n "$file" ]; then python3 "$here/finger.py" play $1 $2 $2 80 10 1080 2400 $largest | phone shell "cat > $file"
  else echo "no touch screen named: a press of 0.1 s"; phone shell input swipe $1 $2 $1 $2 100; fi
}
# clear_row <words>: the list of Android's own page moved, slowly and by a little, till the row with those words lies whole between
# the top bar and the one of "Use this folder"; where it is, in $at.
clear_row() {
  local x y lies
  for _ in 1 2 3 4 5; do
    seek "$1"
    read -r x y lies <<< "$(python3 "$here/page.py" "$T/page.xml" "$1" "Use this folder")"
    at="$x $y"
    case "$lies" in
      low) phone shell input swipe 540 1440 540 1080 1000 ;;
      high) phone shell input swipe 540 1080 540 1440 1000 ;;
      *) return 0 ;;
    esac
    echo "\"$1\" at $at lies too $lies, behind a bar: the list moved"; sleep 2
  done
  lost "\"$1\" stays behind a bar"
}
# pick_folder: Android's own page, from wherever it opens (its top folder, which it lets nobody use, or the folder used last) down
# to Music/KJB test, known by the shelves in it. A touch that leaves the page as it was is never given again, the next way is
# taken: 1 a tap, 2 a finger, 3 and 4 the same from the list in place of the tiles. Android 11's page can miss its button when it
# opens in the folder used last, till another folder is opened: then out to Music, and in again.
pick_folder() {
  local turn name out way=1 flat=0
  sleep 3
  : > "$T/picker-was.txt"
  for turn in $(seq 8); do
    out=
    if see "~Big Shelf" > /dev/null; then
      if see "Use this folder" > /dev/null; then tap "Use this folder"; tap Allow; return 0; fi
      out=1; echo "Android's page shows the folder without \"Use this folder\": out of it, and in again"
    fi
    python3 "$here/page.py" "$T/page.xml" > "$T/picker.txt"
    if cmp -s "$T/picker.txt" "$T/picker-was.txt"; then way=$((way + 1)); fi
    [ $way -le 4 ] || break
    name="KJB test"; [ -z "$out" ] && see "$name" > /dev/null || name=Music
    if [ $way = 3 ] && see "List view" > /dev/null; then tap "List view"; fi
    if [ -n "$out" ]; then at=$(see Music) && sized || lost "no way out of the folder, no \"Music\"$(unsized)"; else clear_row "$name"; fi
    python3 "$here/page.py" "$T/page.xml" > "$T/picker-was.txt"
    echo "Android's page, turn $turn: \"$name\" at $at, way $way"
    case $way in 1 | 3) tap_at $at ;; *) finger $at ;; esac
    sleep 3
  done
  phone logcat -d -v time 2>&1 | grep -iE 'documentsui|externalstorage' | grep -v AccessibilityNodeInfoDumper | tail -20 | cut -c1-300 || true
  tr '>' '\n' < "$T/page.xml" | sed -nE 's/.* text="([^"]+)".* bounds="([^"]+)".*/   \2 \1/p'
  lost "Android's page never came to the shelves of Music/KJB test with its button"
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
  leave "$1" "as it is"
}
# Android's page opens on the files last used, or not; Downloads has it.
pick_backup() {
  local way flat=0
  sleep 3
  for way in recent downloads; do
    [ $way = recent ] || { tap "Show roots"; tap Downloads; }
    for _ in 1 2 3 4 5; do
      if at=$(see "~KJB check") && sized; then
        tap_at $at; sleep 4
        # Still Android's page: the tap opened nothing.
        if at=$(see "~KJB check") && sized && one dumpsys window | grep 'mCurrentFocus=.*documentsui' > /dev/null; then echo "a tap did not open the backup, a finger then"; finger $at; fi
        return 0
      fi
      sleep 2
    done
  done
  [ $flat = 0 ] || lost "no backup$(unsized) on Android's page"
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
# await <words> [place]: there within a minute; where it is, in $at. For a tap with "place": then it needs a size too.
await() {
  local flat=0 until=$((SECONDS + 60))
  while [ $SECONDS -lt $until ]; do
    if at=$(see "$1") && { [ -z "${2:-}" ] || sized; }; then return 0; fi
    sleep 2
  done
  [ $flat = 0 ] || echo "LOOK: no \"$1\"$(unsized)"
  return 1
}
# go <what am start is told>: KJB, on the page it is asked for.
go() { phone shell am start -W --activity-single-top -n $app/app.lyrify.ui.MainActivity "$@" > /dev/null; sleep 5; }
# press <words>: tapped once there, without a scroll.
press() { await "$1" place && tap_at $at && sleep 3; }
# back_red <what>: printed; the new version's are kept too, for a look that judges them.
back_red() { echo "LOOK: $1"; [ "$(cat "$T/installed.txt")" != new ] || echo "$1" >> "$T/back-red.txt"; }
# back_on <sheet> <words of it> <button|swipe|twice>: whether Back closes it. If not, a drag down, or KJB closed, for the next
# look. Twice: the keyboard is up, so the first Back may only put that away; the second counts.
back_on() {
  if ! await "$2"; then back_red "$1: not reached"; words; return 0; fi
  # looks.sh brings a finger of its own, and asks Android whether it sent a Back.
  if [ "$3" = swipe ] && declare -F swiped_shut > /dev/null; then swiped_shut "$1" "$2"; return 0; fi
  if [ "$3" = twice ]; then
    phone shell input keyevent KEYCODE_BACK; sleep 4
    if ! see "$2" > /dev/null; then echo "LOOK: the first Back closed $1"; return 0; fi
    echo "LOOK: the first Back, the keyboard up, left $1 open"
  fi
  if [ "$3" = swipe ]; then
    phone shell "s=\$(wm size | tail -1 | sed 's/.*: //'); w=\${s%x*}; h=\${s#*x}; input swipe 2 \$((h / 2)) \$((w / 2)) \$((h / 2)) 200"
  else
    phone shell input keyevent KEYCODE_BACK
  fi
  sleep 4
  if see "$2" > /dev/null; then
    back_red "Back ($3) did not close $1"; screen
    swipe 40 90; sleep 3
    if see "$2" > /dev/null; then echo "LOOK: a drag down did not either"; phone shell am force-stop $app; else echo "LOOK: a drag down did"; fi
  else
    echo "LOOK: Back ($3) closed $1"
  fi
}
song_sheet() { go -a app.lyrify.action.FAVOURITES; press "~More for" || true; back_on "a song's sheet" "~Play next" "$1"; }
player_sheet() { go --es app.lyrify.destination player; press "More options" || true; back_on "the player's sheet" "~Repeat a part" "$1"; }
# A search's result, its sheet opened while the keyboard is up.
typed_sheet() {
  local up
  go -a app.lyrify.action.SEARCH
  press "Search songs or artists" || true
  phone shell input text Paper; sleep 3
  echo "the keyboard: $(one dumpsys input_method | grep -oE 'mInputShown=[a-z]+' | sort -u | tr '\n' ' ')"
  press "More for 01 Paper Boat 0.mp3" || true
  up=$(one dumpsys input_method | grep -oE 'mInputShown=[a-z]+' | sort -u | tr '\n' ' ')
  echo "the keyboard, the sheet open: $up"
  if [[ "$up" = *=true* ]]; then up=twice; else up=button; fi
  back_on "a song's sheet opened over the keyboard" "~Play next" $up
}
# back_looks <old|new> <swipes|buttons|nothing>: Back on What's new, as named, and on the sheets, by the button and with swipes by
# both; for the reader here, judged by looks.sh. The last looks are left out after 15 minutes.
back_looks() {
  local look more=() from=$SECONDS
  [ "$2" != swipes ] || more=("song_sheet swipe" "player_sheet swipe")
  phone uninstall $app
  fresh "$T/$1.apk" "$T/filled"
  start
  if await "Skip What's new" || await "Skip What's new"; then
    if [ -n "$2" ]; then back_on "What's new" "Skip What's new" "${2%s}"; fi
    if see "Skip What's new" > /dev/null; then press "Skip What's new" || true; fi
  else
    back_red "What's new: not reached, it did not come in 2 minutes"
  fi
  song_sheet button; player_sheet button
  for look in typed_sheet "${more[@]}"; do
    if [ $((SECONDS - from)) -lt 900 ]; then $look; else back_red "left out for the time: $look"; fi
  done
  echo "these looks took $((SECONDS - from)) s"
  touch "$T/backed-$1"
}
# lock_page: whether KJB's lyrics page is among Android's open pages; the page on top and the lock screen with it.
lock_page() {
  { one dumpsys activity activities; one dumpsys window policy; } > "$T/pages.txt"
  if ! grep ActivityRecord "$T/pages.txt" > /dev/null; then echo "not known, Android's pages can't be read"
  elif grep 'Hist .*LockLyricsActivity' "$T/pages.txt" > /dev/null; then echo there; else echo gone; fi
  grep -oE '[kK]eyguardShowing=[a-z]+|^ +showing=[a-z]+|[a-z]*ResumedActivity[:=].*' "$T/pages.txt" | sed 's/^ *//' | sort -u | cut -c1-160 | sed 's/^/   /'
}
# locked: whether the phone is, by the pages lock_page read last.
locked() {
  if grep -E '(eyguardShowing|^ +showing)=true' "$T/pages.txt" > /dev/null; then echo locked
  elif grep -E '(eyguardShowing|^ +showing)=false' "$T/pages.txt" > /dev/null; then echo unlocked
  else echo "locked or not, Android doesn't say"; fi
}
# unlocked <old|new>: Android asked to take its lock screen away, till it is gone; 1, and said, when it isn't in 30 s.
unlocked() {
  phone shell input keyevent KEYCODE_WAKEUP
  for _ in $(seq 10); do
    phone shell wm dismiss-keyguard; sleep 3
    lock_page > /dev/null
    [ "$(locked)" != unlocked ] || return 0
  done
  echo "LOOK: $1 version, not reached: the phone is still locked"
  return 1
}
# lock_again: the screen off and on; the page KJB then puts over the lock screen.
lock_again() {
  phone shell input keyevent KEYCODE_SLEEP; sleep 8
  phone shell input keyevent KEYCODE_WAKEUP; sleep 5; screen
  echo "LOOK: $1 version, the phone locked and its screen on, the lyrics page: $(lock_page)"
}
# after_unlock <old|new> <how>: said in the same line when the phone is NOT unlocked.
after_unlock() {
  local s was=0 page is
  for s in 1 5 15; do
    sleep $((s - was)); was=$s
    page=$(lock_page); is=$(locked)
    [ "$is" = unlocked ] || is="NOT unlocked ($is)"
    echo "LOOK: $1 version, $is by $2, $s s after, the lyrics page: $page"
  done
  [ "$1" = old ] || echo "$2: $is, the lyrics page ${page%%$'\n'*}" >> "$T/unlocks.txt"
}
# plays: whether KJB plays, by Android's own list.
plays() {
  one dumpsys media_session | grep -A15 "package=$app" > "$T/kjb-session.txt"
  grep -E 'state=(PLAYING\(3\)|3),' "$T/kjb-session.txt" | cut -c1-160
}
# lyrics_ready <old|new>: the filled phone, unlocked, with "Show when locked" on; KJB plays songs that have lyrics beside them.
lyrics_ready() {
  local n song
  mkdir -p "$T/locked-$1"
  cp -r "$T/filled/." "$T/locked-$1"
  python3 -c 'import json, sys
f = sys.argv[1]; v = json.load(open(f)); v["nav"]["whatsNewSeen"] = 28; v.setdefault("lyrics", {})["showWhenLocked"] = True; open(f, "w").write(json.dumps(v))' "$T/locked-$1/files/datastore/settings.json"
  phone uninstall $app
  fresh "$T/$1.apk" "$T/locked-$1"
  phone shell appops set $app SYSTEM_ALERT_WINDOW allow
  phone shell locksettings set-disabled false
  for n in $(seq 0 2 38); do printf '[00:%02d.00]Paper boat line %d\n' "$n" "$n"; done > "$T/lines.lrc"
  sed -n '701,710s/\.mp3\t.*//p' "$IDS" > "$T/play.txt"
  while read -r song; do phone push "$T/lines.lrc" "$song.lrc" < /dev/null > /dev/null; done < "$T/play.txt"
  # Behind the lock screen KJB would list no songs.
  unlocked "$1" || return 1
  start
  # By the bar's button: a media key reaches nobody on a phone where nothing has played yet.
  if see "Play" > /dev/null; then press "Play" || true; fi
  for n in $(seq 10); do
    sleep 3
    if plays; then return 0; fi
  done
  echo "LOOK: $1 version, the lyrics over the lock screen were not reached: no song plays"; words
  return 1
}
# lyrics_locked <old|new>: the lyrics over the lock screen, which has no code. Is the page gone once the phone is unlocked? First
# by Android's own word, with no finger on the page; then by a person's swipes up, which KJB's page gets first.
lyrics_locked() {
  local n
  # The last look may leave the phone locked, and behind the lock screen KJB lists no songs.
  phone shell wm dismiss-keyguard; sleep 3
  lyrics_ready "$1" || return 0
  lock_again "$1"; words
  phone shell wm dismiss-keyguard
  after_unlock "$1" "Android's own word"
  phone logcat -d | grep USER_PRESENT | grep -F "$app" | tail -3 | cut -c1-400 | sed 's/^/   /' || true
  unlocked "$1" || return 0
  lock_again "$1"
  for n in 1 2 3; do
    swipe 90 20
    echo "LOOK: $1 version, a swipe up, number $n, the lyrics page: $(lock_page)"
    [ "$(locked)" != unlocked ] || break
  done
  after_unlock "$1" "$n swipes up"
  unlocked "$1" || true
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
# From the same files as 4.6.0: that one wrote the playing queue's place anew, with the time of its own backup.
step "$was filled again, and the new KJB over it"
phone uninstall $app
fresh "$T/old.apk" "$T/filled"
put "$T/new.apk" -r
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
step "not judged: Back on the sheets"
swipes=; bar=
phone shell settings put secure show_ime_with_hard_keyboard 1 || true
if [ "$(one getprop ro.build.version.sdk)" -ge 33 ]; then
  swipes=swipes
  bar=$(one cmd overlay list | sed -nE 's/^\[x\] (com\.android\.internal\.systemui\.navbar\.[a-z_]+)$/\1/p' | head -1) || true
  phone shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural || true
  sleep 5
  echo "the navigation bar was ${bar:-as Android sets it}; now, 2 for gestures: $(one settings get secure navigation_mode)"
fi
for version in old new; do
  echo "-- Back in the $version version"
  back_looks $version "$swipes" 2>&1 | sed 's/^RED at/LOOK: not reached, it ended at/' || true
done
if [ -n "$swipes" ]; then
  if [ -n "$bar" ]; then phone shell cmd overlay enable-exclusive --category "$bar" || true
  else phone shell cmd overlay disable com.android.internal.systemui.navbar.gestural || true; fi
fi
step "not judged: the lyrics over the lock screen, once it is unlocked"
for version in old new; do
  lyrics_locked $version 2>&1 | sed 's/^RED at/LOOK: not reached, it ended at/' || true
done

[ "$(hangs new)" = 0 ] || red+=("FINDING: System UI hung with the new version open")
now_at="the comparisons with $was"
[ ${#red[@]} = 0 ] || fail "$(printf '%s; ' "${red[@]}")the values are above, under each name"
echo "CHECK 3 GREEN on Android $(one getprop ro.build.version.release), against $was"
