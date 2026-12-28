#!/usr/bin/env bash
# Release check 3: backups by 4.7.0 and by the new KJB, plain and with a passphrase, saved and restored by taps as a person would.
# 4.7.0 with its own plain backup is the measure: each of the four, restored by the new KJB, must end with the same, but for what
# compare.py names. Run by offline.sh from the new tree after update/build.sh.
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
  echo "$open|$now_at|it hung $(cat "$T/hung/when.txt"); $whose" >> "$T/hangs.txt"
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
# what_came <words>: for the reader and never judged, after a tap on the row that opens Android's own page: the place tapped, when
# Android was last asked for that page since KJB's start, and what is in front. Only when that page isn't: where the row lies now
# and what stands there. All of it after the tap: a look before it would give a page that still moves the time to stop.
what_came() {
  asked=; row=; came=
  echo "ROW: \"$1\" tapped at $at; the phone's clock now: $(one "date '+%m-%d %T'")"
  asked=$(phone logcat -d -v time -s ActivityTaskManager:I | tr -d '\r' | grep -F 'act=android.intent.action.OPEN_DOCUMENT' | tail -1 | cut -c1-250)
  echo "ROW: Android's page asked for: ${asked:-no START since KJB began}"
  came=$(screen); echo "$came"
  if grep 'mCurrentFocus=.*documentsui' <<< "$came" > /dev/null; then echo "ROW: Android's page is in front"; return 0; fi
  page || { echo "ROW: Android's page is not in front, and the page can't be read"; return 0; }
  row=$(python3 "$here/page.py" "$T/page.xml" "$1") || row="nowhere on the page"
  row=${row:-on the page without a size}
  echo "ROW: Android's page is not in front; \"$1\" lies now: $row; the page:"
  python3 "$here/page.py" "$T/page.xml" | head -40
}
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
  what_came "Back up now" || true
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
# passphrase: typed into the restore sheet, which asks for it when the friends in the backup are locked.
passphrase() {
  tap Passphrase
  if ! one dumpsys input_method | grep mInputShown=true > /dev/null; then
    echo "LOOK: no keyboard after a tap on the field's name: one below it"
    tap_at ${at% *} $((${at#* } + 105)); sleep 3
  fi
  phone shell input text "$PASS"; sleep 3
  # The keyboard would lie over the sheet's button.
  if one dumpsys input_method | grep mInputShown=true > /dev/null; then phone shell input keyevent KEYCODE_BACK; sleep 3; fi
  see Passphrase > /dev/null || lost "the passphrase is typed and its field is gone"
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
  what_came Restore || true
  pick_backup
  logged 180 'restore: (read|unreadable|file not opened)'
  [[ "$line" == *"restore: read"* ]] || fail "the backup not read"
  sleep 3; words
  [[ "$2" != *-locked ]] || passphrase
  # The sheet's button: the last of that word.
  tap Restore
  logged 600 'sections restored'
  sed -E 's/^.*(restore: )/\1/' <<< "$line" > "$T/$name.txt"
  grep -q ' 0 failed;' "$T/$name.txt" || red+=("$name: a part failed")
  sleep 3; words
  leave "$name"
  read_by "$1" "$name" "read-$name"
}

red=()
PASS=paperlantern
ready
songs
step "filled by $was's stores, the same with a backup passphrase, and a phone set up and nothing more"
store_test old Fill470Test PHONE_DIR="$T/filled-plain"
store_test old Fill470Test PASSPHRASE=$PASS PHONE_DIR="$T/filled-locked"
store_test old Fill470Test EMPTY=1 PHONE_DIR="$T/empty"
for kind in plain locked; do
  step "$was, filled, $kind"
  [ $kind = plain ] || phone uninstall $app
  fresh "$T/old.apk" "$T/filled-$kind"
  back_up made-old-$kind
  # From the same files as 4.7.0: that one wrote the playing queue's place anew, with the time of its own backup.
  step "$was filled again, $kind, and the new KJB over it"
  phone uninstall $app
  fresh "$T/old.apk" "$T/filled-$kind"
  put "$T/new.apk" -r
  reach
  back_up made-new-$kind
  for v in old new; do python3 "$here/compare.py" sealed "$T/made-$v-$kind.zip" $kind || red+=("made-$v-$kind is not $kind"); done
done

step "the entries of a backup"
python3 "$here/compare.py" entries "$T/made-new-locked.zip" || red+=("$now_at")

measure=made-old-plain-in-old
restore old made-old-plain
for made in old-plain new-plain old-locked new-locked; do restore new made-$made; done
in_2027
room

step "the measure is no empty phone"
read_by old empty read-empty
if python3 "$here/compare.py" restored "$T/read-$measure" "$T/read-empty" plain old > "$T/empty.txt"; then fail "a phone with nothing restored passes"; fi
grep 'READ DIFFERENTLY' "$T/empty.txt"
for made in old-plain new-plain old-locked new-locked; do
  name=made-$made-in-new
  step "$name holds what $measure does"
  cat "$T/$measure.txt" "$T/$name.txt"
  cmp "$T/$measure.txt" "$T/$name.txt" || red+=("$name says something else")
  python3 "$here/compare.py" restored "$T/read-$measure" "$T/read-$name" ${made#*-} ${made%-*} || red+=("$name")
done
step "the comparison catches what is planted in two of them"
python3 "$here/compare.py" planted-restored "$T/read-$measure" "$T/read-made-old-locked-in-new" "$T/read-made-new-locked-in-new" || red+=("$now_at")
step "not judged: what a restore by $was leaves behind or reads anew"
read_by old made-old-plain read-made-old
python3 "$here/compare.py" restored "$T/read-made-old" "$T/read-$measure" plain old || true

[ "$(hangs none)" = 0 ] || red+=("OPEN: System UI hung with KJB not open")
[ "$(hangs new)" = 0 ] || red+=("FINDING: System UI hung with the new version open")
now_at="the comparisons with $was"
[ ${#red[@]} = 0 ] || fail "$(printf '%s; ' "${red[@]}")the values are above, under each name"
echo "CHECK 3 GREEN on Android $(one getprop ro.build.version.release), against $was$([ "$(hangs before)" = 0 ] || echo "; System UI hung$(hung_before)")"
