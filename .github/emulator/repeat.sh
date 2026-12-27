#!/usr/bin/env bash
# A trial beside check 3, which counts and judges nothing: on Android 12 a tap on Restore once opened nothing, with no word why.
# 4.7.0 and the new KJB, set up and empty, walked to that row and tapped once, again and again. Everything up to the main part is
# check 3's own (backup.sh), unchanged. Run by offline.sh from the new tree after update/build.sh.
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
  local open now=none pid whose focus at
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
  if at=$(python3 "$here/page.py" "$T/page.xml" Wait); then echo "LOOK: \"Wait\" tapped"; phone shell input tap $at; sleep 5; fi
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
  echo "ROW: Android's page is not in front; \"$1\" lies now: $row; the page:"
  python3 "$here/page.py" "$T/page.xml" | head -40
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

in_front() { one dumpsys window | grep 'mCurrentFocus=.*documentsui' > /dev/null; }
named() { if [ $1 = old ]; then echo "$was"; else echo "the new version"; fi; }
# missed: Android's page isn't there: what Android did with the last touches, when KJB last read its songs, all that Android's input and
# windows logged since KJB's start, which empties the log, and the last words of both. Android says there when it drops a touch, and why.
missed() {
  one dumpsys input | sed -n '/RecentQueue/,/PendingEvent/p;/PendingEvent/q' | cut -c1-300
  [ "$(one pidof $app)" = "$process" ] || echo "KJB's process is not the one it was opened as, $process"
  echo "-- KJB's songs read, the last times; the tap went out about 3 s before the first clock above"
  phone logcat -d -v time -s KJB:V | tr -d '\r' | grep 'songs read' | tail -5 | cut -c1-200 || echo "   (no such line since KJB's start)"
  echo "-- Android's input and windows"
  phone logcat -d -v time -s InputDispatcher:V InputReader:V InputManager:V WindowManager:V | tr -d '\r' | tail -200 | cut -c1-300 || true
  echo "-- the last words"
  phone logcat -d -v time -s KJB:V AndroidRuntime:E ActivityTaskManager:I ActivityManager:I WindowManager:I InputDispatcher:I | tr -d '\r' | tail -30 | cut -c1-300
}
# round <old|new> <number>: that version, set up and empty, a file in Download and scanned as check 3's backup is,
# then walked to Restore as check 3 does before a restore, and its row tapped once.
round() {
  local from end=came late
  step "$(named $1), round $2"
  [ ! -e "$T/installed.txt" ] || phone uninstall $app
  fresh "$T/$1.apk" "$T/empty"
  phone shell "rm -f '$card/Download/KJB check.zip'"
  phone push "$T/check.zip" "$card/Download/KJB check.zip"
  phone shell "touch '$card/Download/KJB check.zip'; content call --uri content://media/ --method scan_file --arg '$card/Download/KJB check.zip'"
  opened=$SECONDS; start; still; backup_rows
  tap Restore
  from=$SECONDS
  what_came Restore || true
  if ! in_front; then
    missed || true
    # As long as check 3 looks for the backup on the page it finds.
    until in_front || [ $((SECONDS - from)) -ge 25 ]; do sleep 2; done
    late=$((SECONDS - from))
    echo "-- $late s later"
    what_came Restore || true
    if in_front; then end="came late, up to $late s after the first look"
    # Such a window takes the focus: whether Android's page came under it isn't known.
    elif grep "t responding" "$T/page.xml" > /dev/null; then end="not counted, an app doesn't respond"
    else end=MISSED; fi
  fi
  # The row of the automatic backup opens Android's page too, on its folders.
  [[ "$asked" != *OPEN_DOCUMENT_TREE* ]] || end="MISSED, the page of folders came"
  if [ -n "$asked" ]; then asked=yes; else asked=no; fi
  echo "$1|$2|$end|tapped at $at${row:+, the row lies now: $row}; START: $asked" | tee -a "$T/rounds.txt"
  [[ "$end" = came* ]] || python3 "$here/page.py" "$T/page.xml" | head -6 | sed "s/^/$1|$2|   there:/" >> "$T/rounds.txt"
  for _ in 1 2 3; do in_front || break; phone shell input keyevent KEYCODE_BACK; sleep 2; done
  phone shell am force-stop $app
}
counts() {
  local v
  echo "== how often Android's page came after one tap on Restore"
  for v in old new; do
    echo "$(named $v): $(grep -c "^$v|[0-9]*|came" "$T/rounds.txt" || true) of $(grep -c "^$v|[0-9]*|[cM]" "$T/rounds.txt" || true)"
  done
  sed 's/^old|/4.7.0, round /; s/^new|/the new version, round /; s/|/: /' "$T/rounds.txt"
  echo "With counts as small as these the new version can be \"not shown to be worse\", never \"equal\"; and no miss at all clears nothing."
}
: > "$T/rounds.txt"
trap 'stopped; counts' EXIT

ready
songs
step "a phone set up and nothing more"
store_test old Fill470Test EMPTY=1 PHONE_DIR="$T/empty"
# As long as 4.7.0's plain backup was in the run that missed. Nothing opens it.
head -c 377448 /dev/urandom > "$T/check.zip"
# In turn, so that both versions meet the same phone; no round begins after 50 minutes, or the job would pass its 90.
for n in $(seq 40); do
  for v in old new; do
    [ $SECONDS -lt 3000 ] || break 2
    round $v $n
  done
done
now_at="the count"
echo "TRIAL OVER on Android $(one getprop ro.build.version.release): it counts and judges nothing"
