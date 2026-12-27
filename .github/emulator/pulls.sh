#!/usr/bin/env bash
# A trial beside the looks, which counts and judges nothing: on Android 12 two quick swipes on a song's menu moved nothing, with no word
# why. 4.7.0 and the new KJB in turn, the menu opened and pulled again and again, by two kinds of finger, and after each pull Android's
# own list of the touches. The functions down to `become` are the look's own (backup.sh, looks.sh), unchanged. Run by offline.sh from the
# new tree after update/build.sh.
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
  echo "$open|$now_at|installed: $(cat "$T/installed.txt"); it hung $(cat "$T/hung/when.txt"); $whose" >> "$T/hangs.txt"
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
# await <words>: there within a minute; where it is, in $at.
await() {
  local until=$((SECONDS + 60))
  while [ $SECONDS -lt $until ]; do
    if at=$(see "$1"); then return 0; fi
    sleep 2
  done
  return 1
}
# go <what am start is told>: KJB, on the page it is asked for.
go() { phone shell am start -W --activity-single-top -n $app/app.lyrify.ui.MainActivity "$@" > /dev/null; sleep 5; }
# on <words>: as see, on the page last looked at.
on() { python3 "$here/page.py" "$T/page.xml" "$1"; }
# menu <song|player>: the words that tell it is open, the page under it and its words, what opens it there.
menu() {
  if [ "$1" = song ]; then words="~Play next" under="~Search in this list" opener="~More for" page=(-a app.lyrify.action.FAVOURITES)
  else words="~Repeat a part" under="Close the player" opener="More options" page=(--es app.lyrify.destination player); fi
}
# look_at: a new look at the open menu, its place in $place, as sheet.py says it; 1 when it is not open.
look_at() { place=; see "$words" > /dev/null && place=$(python3 "$here/sheet.py" place "$T/page.xml" "$dpi"); }
# at_rest: the same place in two looks, one after the other.
at_rest() {
  local was=none _
  for _ in 1 2 3 4 5 6; do
    if look_at && [ "$place" = "$was" ]; then return 0; fi
    was=${place:-none}
  done
  return 1
}
# become: what the menu has become, in $now. Still there only in two looks, 2 s apart.
become() {
  if look_at && { sleep 2; look_at; }; then now="still there"
  elif on "$under" > /dev/null; then now=gone
  else now="another page"; fi
}

# The finger of the look: from 40 to 90 % of the phone's height, in the middle, between two tiles.
x=540 from=960 to=2160 shots=/data/local/tmp

# menu_opened, shut: the look's, which here also say when the opener was tapped, in $tapped_at, and how the menu went, in $went.
menu_opened() {
  place=
  if ! on "$under" > /dev/null; then go "${page[@]}"; await "$under" || return 1; fi
  at=$(on "$opener") || return 1
  tapped_at=$(one "read -r up rest < /proc/uptime; echo \$up; input tap $at"); sleep 1
  at_rest && [ "${place##* }" != - ]
}
shut() {
  went="shut by its handle"
  [ -z "$place" ] || phone shell input swipe $x ${place%% *} $x $to 1500
  if see "$words" > /dev/null; then
    went="shut with KJB, which was started anew"
    phone shell am force-stop $app; start > /dev/null; sleep 10
    go "${page[@]}"; see "$under" > /dev/null || true
  fi
}
# pull <swipe|finger> <folder>: the look's quick swipe, 1200 px in 400 ms, by Android's `input swipe` or by finger.py on the touch
# screen: a picture before and one right after. At once after that, on the phone: Android's list of its last ten events and its windows,
# and KJB's frames; then what the menu has become, in $now, and how much of the picture is as before, in $alike.
pull() {
  local n file
  local before="log -t Pulls 'pull begins'; screencap $shots/0.raw; read -r up rest < /proc/uptime; echo BEGAN \$up"
  local after="read -r up rest < /proc/uptime; echo ENDED \$up; screencap $shots/1.raw; read -r up rest < /proc/uptime; echo DUMPED \$up; dumpsys input > $shots/input.txt; dumpsys window > $shots/window.txt; dumpsys gfxinfo $app framestats > $shots/frames.txt"
  rm -rf "${2:?}"; mkdir "$2"
  if [ "$1" = finger ]; then
    python3 "$here/finger.py" play $x $from $to 400 10 1080 2400 ${screen#* } | phone shell "$before; cat > ${screen%% *}; $after" | tr -d '\r' > "$2/times.txt" || echo "LOOK: the phone did not keep all of this pull"
  else
    # The phone's shell counts in 32 bits: the difference is taken here.
    one "$before; a=\$(date +%s%N); input swipe $x $from $x $to 400; b=\$(date +%s%N); $after; echo MS \$b - \$a" > "$2/times.txt" || echo "LOOK: the phone did not keep all of this pull"
  fi
  become
  for n in 0 1; do phone exec-out "cat $shots/$n.raw" > "$2/$n.raw"; done
  for file in input window frames; do one "cat $shots/$file.txt" > "$2/$file.txt" || true; done
  alike=$(python3 "$here/sheet.py" same "$2/0.raw" "$2/1.raw") || alike=100
}
# end_of: a pull's end in one word, by the look's own rule: a picture 99 % as before moved nothing.
end_of() {
  case "$now" in gone) echo closed ;; "still there") if [ "$alike" -gt 98 ]; then echo still; else echo moved; fi ;; *) echo other ;; esac
}
# said_by <folder> <swipe|finger>: how long the menu had been open, the picture, the swipe's time.
said_by() {
  local began ms
  # finger.py waits 2 s before its first touch: there the time is counted back from the lift.
  began=$(sed -nE "s/^$([ $2 = finger ] && echo ENDED || echo BEGAN) //p" "$1/times.txt"); ms=$(sed -nE 's/^MS ([0-9]+ - [0-9]+)$/\1/p' "$1/times.txt")
  echo "open for $(awk -v a="$began" -v b="$tapped_at" -v way="$2" 'BEGIN { if (a && b) printf "%.1f s", a - b - (way == "finger" ? 0.4 : 0); else printf "a time not known" }'); picture 1 is $alike % as before${ms:+; $(((ms) / 1000000)) ms by the clock of the phone}"
}
# missed <folder>: all that the phone kept of a pull that did not close the menu. The log was emptied before the menu was opened.
missed() {
  echo "-- Android's last ten events, right after the second picture"; python3 "$here/pulls.py" queue "$1" | cut -c1-520
  echo "-- the focus, and which windows a touch could go to"
  grep -E 'mCurrentFocus|mFocusedApp' "$1/window.txt" | sort -u | cut -c1-200 || true
  python3 "$here/pulls.py" windows "$1" $app | cut -c1-400
  echo "-- Android's input and windows in the log, all of it since the menu's opening"
  grep -E '^[^ ]+ +[^ ]+ +[VDIWEF]/(Input|WindowManager|Pulls)' "$1/log.txt" | head -200 | cut -c1-300 || true
  echo "-- KJB's last lines"
  grep -E "/KJB *\(|\( *$process\):|AndroidRuntime" "$1/log.txt" | tail -30 | cut -c1-300 || true
}
# one_pull <old|new> <song|player> <swipe|finger> <number>: the menu opened, pulled once, told and counted. Left open with nothing moved, it is
# pulled once more in the same way, for the reader, counted apart.
one_pull() {
  local end told row how before=$went file="$T/pulls.txt" what="$(named $1), $2's menu, $3, $4"
  phone logcat -c || true
  now=; alike=; tapped_at=
  if ! menu_opened; then
    echo "PULL: $what: NOT DONE, the menu is not open and at rest; the page: $(python3 "$here/page.py" "$T/page.xml" | tr -s ' \n' ' ' | cut -c1-200)"
    echo "$1|$2|$3|not done|$4" >> "$file"
    went="not open"
  else
    process=$(one pidof $app || true)
    pull $3 "$T/pull"
    end=$(end_of); how=$(said_by "$T/pull" $3); went="closed by the pull"
    phone logcat -d -v time | tr -d '\r' > "$T/pull/log.txt" || true
    [ "$(one pidof $app || true)" = "$process" ] || { end=other; how+="; KJB'S PROCESS ENDED, it was ${process:-none}"; }
    told=$(python3 "$here/pulls.py" told "$T/pull" $app $x $from $3 $end); row=${told%%|*}
    echo "PULL: $what: $row; opened anew, the menu before it was $before; $how; ${told#*|}"
    echo "$1|$2|$3|$row|$4" >> "$file"
    [ $row = closed ] || missed "$T/pull"
    if [ $end = still ]; then
      echo "-- lower right after the lift: $(python3 "$here/sheet.py" down "$T/pull/0.raw" "$T/pull/1.raw" || echo "not known how many") px"
      pull $3 "$T/again"
      end=$(end_of); how=$(said_by "$T/again" $3)
      phone logcat -d -v time | tr -d '\r' > "$T/again/log.txt" || true
      told=$(python3 "$here/pulls.py" told "$T/again" $app $x $from $3 $end)
      echo "PULL: $what, THE SAME PULL AGAIN on the same open menu, $(awk -v a="$(sed -n 's/^BEGAN //p' "$T/again/times.txt")" -v b="$(sed -n 's/^ENDED //p' "$T/pull/times.txt")" 'BEGIN { printf "%.1f", a - b }') s after the first: ${told%%|*}; $how; ${told#*|}"
      echo "$1|$2|$3|${told%%|*}|$4" >> "$T/again.txt"
      [ $end = closed ] || { echo "-- the second pull"; python3 "$here/pulls.py" queue "$T/again" | cut -c1-520; }
    fi
  fi
  if on "$words" > /dev/null; then shut; fi
}
named() { if [ $1 = old ]; then echo "$was"; else echo "the new version"; fi; }
# block <old|new> <number>: that version set up anew, ten pulls on the song's menu and two on the player's, the two fingers in turn. Which of
# them begins changes from block to block. No pull begins after 50 minutes, or the job would pass its 90.
block() {
  local n sheet by fingers=(swipe finger) already
  step "$(named $1), block $2"
  already=$(grep -c . "$T/pulls.txt" || true)
  [ ! -e "$T/installed.txt" ] || phone uninstall $app
  fresh "$T/$1.apk" "$T/filled"
  start
  if await "Skip What's new" || await "Skip What's new"; then phone shell input tap $at; sleep 3
  else echo "What's new did not come in 2 minutes"; fi
  went="none, KJB was just started"
  for sheet in song player; do
    menu $sheet
    go "${page[@]}"; see "$under" > /dev/null || true
    for n in $(seq $([ $sheet = song ] && echo 10 || echo 2)); do
      [ $SECONDS -lt 3000 ] || return 0
      by=${fingers[$(((n + $2) % 2))]}
      one_pull $1 $sheet $by $2.$n
    done
  done
  tail -n +$((already + 1)) "$T/pulls.txt" | grep -v '|not done|' > /dev/null || fail "no menu could be opened in a whole block"
}
counts() {
  echo "== what became of the pulls"
  python3 "$here/pulls.py" table "$T/pulls.txt"
  echo "== the same pull again on the menu left open, counted apart: version, menu, finger, how it ended"
  cut -d'|' -f1-4 "$T/again.txt" | sort | uniq -c
  echo "With counts as small as these the new version can be \"not shown to be worse\", never \"equal\"; and no miss at all clears nothing."
}
: > "$T/pulls.txt"; : > "$T/again.txt"
trap 'stopped; counts' EXIT

ready
songs
step "filled by $was's stores"
store_test old Fill470Test PHONE_DIR="$T/filled"
# The phone as the look has it.
dpi=$(one wm density | grep -oE '[0-9]+' | tail -1)
size=$(one wm size | grep -oE '[0-9]+x[0-9]+' | tail -1)
[ "$size" = 1080x2400 ] || fail "the screen is $size, not 1080x2400"
phone shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural || true
phone shell setprop log.tag.InputTransportPublisher DEBUG
one getevent -lp > "$T/devices.txt" || true
screen=$(python3 "$here/finger.py" find "$T/devices.txt") || fail "no touch screen for finger.py"
sleep 5
echo "$dpi dpi; the way Back is asked for, 2 for gestures: $(one settings get secure navigation_mode); the touch screen: $screen"
# In turn, so that both versions meet the same phone.
for number in $(seq 40); do
  for version in old new; do
    [ $SECONDS -lt 3000 ] || break 2
    block $version $number
  done
done
now_at="the count"
echo "TRIAL OVER on Android $(one getprop ro.build.version.release): it counts and judges nothing"
