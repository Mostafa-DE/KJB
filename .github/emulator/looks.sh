#!/usr/bin/env bash
# Three questions on KJB's menus, in the new KJB and in 4.6.0: whether a finger held still before its lift closes one, how often a
# quick swipe down does, and what a slow drag does to one scrolled equally far. Then one on the lyrics over the lock screen: are
# they gone once the phone is unlocked, by Android's own word and by a fingerprint? And whether Back closes a sheet. 4.6.0 is
# printed beside. Judged in the new KJB: every quick swipe and every held pull by finger.py closes its menu, Back closes every
# sheet, the page is gone after each unlock; what was not reached is red too, not green. Red as well if KJB stopped responding, or
# Android's System UI did: with the new KJB open, or installed and not open, or unread when, or four times in a step.
# Run by offline.sh from the new tree after update/build.sh.
# The check of the backups brings the taps: its functions, down to where the check itself begins.
source <(sed '/^red=()$/,$d' "$(dirname "$0")/backup.sh")

# The finger of run 51990647636: from 40 to 90 % of the phone's height, in the middle, between two tiles.
x=540 from=960 to=2160 shots=/data/local/tmp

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
# menu_opened: the menu opened anew from its page, at rest and not scrolled.
menu_opened() {
  place=
  if ! on "$under" > /dev/null; then go "${page[@]}"; await "$under" || return 1; fi
  at=$(on "$opener") || return 1
  phone shell input tap $at; sleep 1
  at_rest && [ "${place##* }" != - ]
}
# scrolled <px>: the content pushed up by so much, 5 px more or less, and at rest; how far it is, by its first tile, in $far.
scrolled() {
  local content top was way slip=21 _
  read -r _ _ content top <<< "$place"
  far=0
  for _ in 1 2 3 4 5 6 7 8; do
    was=$far way=$(($1 - far))
    if [ ${way#-} -le 5 ]; then
      at_rest || return 1
    else
      # Slowly, so that it doesn't run on. The first 8 dp of a finger's way scroll nothing; after that, what the last one lost.
      if [ $way -gt 0 ]; then way=$((way + slip)); else way=$((way - slip)); fi
      phone shell input swipe $x 1440 $x $((1440 - way)) 1500; sleep 1
      look_at || return 1
    fi
    if [ "${place##* }" = - ]; then far="over $((top - content))"; return 1; fi
    far=$((top - ${place##* }))
    if [ ${way#-} -le 5 ]; then [ $far != $was ] || return 0; continue; fi
    slip=$((way > 0 ? way - far + was : far - was - way))
    [ $slip -ge 21 ] || slip=21
  done
  return 1
}
# pull <held|not held|swipe|slow>: down the screen on the open menu. swipe: Android's own, 400 ms. slow: down, 20 moves and up,
# each sent for itself. held and not held go 700 px in 1500 ms, well over 56 dp and under half a
# menu, by finger.py while its touches reach KJB, else as slow and as swipe; held lies still for 300 ms before the up, not held
# goes up right after the last move. A picture before and one right after; what Android handed to KJB in $touched,
# how much of the picture stayed as it was in $alike.
pull() {
  local n line ms= hold= end=$to over=400 rest=10
  case "$1" in *held) end=$((from + 700)) over=1500 ;; esac
  [ "$1" != held ] || { rest=300; hold="sleep 0.3; "; }
  phone logcat -c || true
  if [ "$by" = finger.py ]; then
    python3 "$here/finger.py" play $x $from $end $over $rest 1080 2400 ${screen#* } | phone shell "screencap $shots/0.raw; cat > ${screen%% *}; screencap $shots/1.raw"
  else
    line="input swipe $x $from $x $end $over"
    if [ "$1" = slow ] || [ "$1" = held ]; then
      line="input motionevent DOWN $x $from"
      for n in $(seq 20); do line+="; sleep 0.025; input motionevent MOVE $x $((from + (end - from) * n / 20))"; done
      line+="; ${hold}input motionevent UP $x $end"
    fi
    # The phone's shell counts in 32 bits: the difference is taken here.
    ms=$(one "screencap $shots/0.raw; a=\$(date +%s%N); $line; b=\$(date +%s%N); screencap $shots/1.raw; echo \$b - \$a" | tail -1)
    if [[ "$ms" =~ ^[0-9]+\ -\ [0-9]+$ ]]; then ms=$(((ms) / 1000000)); else ms=; fi
  fi
  become
  phone logcat -d -v time -s InputTransport:D > "$T/touches.txt" || true
  touched=$(python3 "$here/sheet.py" touches "$T/touches.txt" $app)
  for n in 0 1; do phone exec-out "cat $shots/$n.raw" > "$T/$n.raw"; done
  alike=$(python3 "$here/sheet.py" same "$T/0.raw" "$T/1.raw") || alike=100
  told="pulled $((end - from)) px; picture 1 is $alike % as before;${ms:+ $ms ms by the clock of the phone;} $touched"
}
# become: what the menu has become, in $now. Still there only in two looks, 2 s apart.
become() {
  if look_at && { sleep 2; look_at; }; then now="still there"
  elif on "$under" > /dev/null; then now=gone
  else now="another page"; fi
}
# shut: an open menu put away for the next one, by its handle, or with KJB itself.
shut() {
  [ -z "$place" ] || phone shell input swipe $x ${place%% *} $x $to 1500
  if see "$words" > /dev/null; then
    phone shell am force-stop $app; start > /dev/null; sleep 10
    go "${page[@]}"; see "$under" > /dev/null || true
  fi
}
# look <old|new> <song|player> <kind of pull> <n>: one pull on a menu just opened, in one line; its result goes to the count.
look() {
  local result told= rest still high tile want=40 by="Android's input" what="$1, $2's menu, $3"
  case "$3" in *held) [ -z "$screen" ] || by=finger.py; what+=" by $by" ;; esac
  # 4.6.0's menu of the player has no more than 50 px to scroll, on Android 14.
  [ "$2" = player ] || want=200
  if [ $SECONDS -gt $ends ]; then result="NOT DONE, no time left"
  elif ! menu_opened; then result="NOT DONE, the menu is not open and at rest"; told="the page: $(python3 "$here/page.py" "$T/page.xml" | tr -s ' \n' ' ' | cut -c1-200)"
  else
    rest=$place
    if [ "$3" = slow ] && ! scrolled $want; then result="NOT EQUAL, not dragged"; told="scrolled $far px, not $want"
    else
      pull "$3"
      result=$now
      # Where Android's log says nothing at all, a picture that moved says that the touches arrived.
      if [ "$now" != gone ] && [[ "$touched" != "KJB got"* ]] && [[ "$touched" = none* || "$alike" -gt 98 ]]; then
        result="NOT DONE, no touch reached KJB"
        [ "$by" != finger.py ] || screen=
      fi
      # From Android 13 on the log shows a held pull's rest. A lift within 40 ms closes a menu without the mend too.
      if [ "$what" = "$1, $2's menu, held by finger.py" ] && ! [ "$sdk" -lt 33 ] && [[ "$result" != NOT* ]]; then
        still=$(sed -nE 's/^KJB got 1 DOWN, [0-9]+ MOVE, 1 UP in .* before the last ([0-9]+) ms$/\1/p' <<< "$touched")
        [ "${still:-0}" -ge 100 ] || result="NOT DONE, its rest before the lift was ${still:-not seen}${still:+ ms}"
      fi
      read -r _ high _ tile <<< "$rest"
      told="the menu is $high px high, its first tile lay at $tile px; $told"
      if [ "$3" = slow ]; then
        told="scrolled $far px; $told"
        [ "$now" != "still there" ] || told+="; its first tile is at ${place##* } px now"
      elif [ "$now" = "still there" ]; then
        # Where it was before the lift no picture shows: at least so far, as it goes back up from there.
        told="right after the lift it lay $(python3 "$here/sheet.py" down "$T/0.raw" "$T/1.raw" || echo "not known how many") px lower; $told"
      fi
    fi
  fi
  echo "LOOK: $what, $4: $result; $told"
  if on "$words" > /dev/null; then shut; fi
  # A finger that never arrived is not counted: the same pull again by Android's input.
  if [ "$by" = finger.py ] && [ -z "$screen" ]; then look "$@"; else echo "$what: $result" >> "$T/results.txt"; fi
}
# looks <old|new>: what is left after 20 minutes is named and left out.
looks() {
  local kind sheet n many ends=$((SECONDS + 1200)) from_s=$SECONDS
  phone uninstall $app
  fresh "$T/$1.apk" "$T/filled"
  start
  if await "Skip What's new" || await "Skip What's new"; then phone shell input tap $at; sleep 3
  else echo "What's new did not come in 2 minutes"; fi
  for kind in held "not held" swipe slow; do
    if [ "$kind" = swipe ]; then many=8; else many=4; fi
    for sheet in player song; do
      menu $sheet
      go "${page[@]}"; see "$under" > /dev/null || true
      for n in $(seq $many); do
        look "$1" $sheet "$kind" $n
      done
    done
  done
  echo "these looks took $((SECONDS - from_s)) s"
  touch "$T/looked-$1"
}
# print_count <count|accept>: Android's own number for this phone's one user: its fingerprints, or how often it took one.
print_count() { one dumpsys fingerprint > "$T/prints.txt"; sed -nE "s/.*\"prints\":\[\{\"id\":0,[^}]*\"$1\":([0-9]+).*/\1/p" "$T/prints.txt" | sed -n 1p; }
# enrol: a PIN, and one fingerprint through Android's own pages; 1 when Android doesn't count that one. The finger on the sensor is
# the emulator's own (developer.android.com, emulator console). Android 16 has the introduction and the sensor's pages in one
# activity, so there the buttons tell: "I agree", which is "More" till the page is scrolled to its end, and "Next" on Android 11.
# With none of them it is the sensor's turn. A touch that leaves the page as it was is never given again, the next way is taken:
# 1 a tap, 2 a finger, 3 the page scrolled by hand.
enrol() {
  local turn name button way=1
  : > "$T/enrol-was.txt"
  phone shell locksettings set-disabled false
  phone shell locksettings set-pin $pin
  phone shell am start -a android.settings.FINGERPRINT_ENROLL
  for turn in $(seq 20); do
    sleep 3
    if [ "$(print_count count)" = 1 ]; then echo "enrolled in $((turn - 1)) turns"; phone shell input keyevent KEYCODE_HOME; return 0; fi
    name=$(one dumpsys window | sed -nE 's/^ *mCurrentFocus=.* ([^ ]+)\}$/\1/p' | tail -1)
    echo "enrolling, turn $turn: $name"
    at=
    case "$name" in
      *ConfirmLock*) phone shell input text $pin; phone shell input keyevent KEYCODE_ENTER; continue ;;
      *EnrollIntroduction* | *FingerprintEnrollmentActivity*)
        # The sensor's pages move all the time, so that they may not be readable.
        if page; then
          for button in "I agree" Next More; do if at=$(on "$button"); then break; fi; done
          [ -n "$at" ] || python3 "$here/page.py" "$T/page.xml"
        fi ;;
      *FindSensor* | *EnrollEnrolling*) ;;
      # Also where System UI's window lies over it, which `see` counts.
      *) button=$(see Wait) || true; words; continue ;;
    esac
    if [ -z "$at" ]; then phone emu finger touch 1; sleep 1; phone emu finger remove; continue; fi
    grep -oE '(text|bounds)="[^"]*"' "$T/page.xml" > "$T/enrol-now.txt"
    if cmp -s "$T/enrol-now.txt" "$T/enrol-was.txt"; then way=$((way + 1)); else way=1; fi
    mv "$T/enrol-now.txt" "$T/enrol-was.txt"
    echo "   \"$button\" at $at, way $way"
    case $way in
      1) phone shell input tap $at ;;
      2) finger $at ;;
      3) swipe 70 30 ;;
      *) echo "LOOK: \"$button\" leads on by no tap, no finger and no scroll"; return 1 ;;
    esac
  done
  return 1
}
# at_point <old|new> <when>
at_point() { lock_page > "$T/point.txt"; echo "LOOK: $1 version, $2: the lyrics page $(sed -n 1p "$T/point.txt"), the phone $(locked)"; }
# by_finger <old|new> <what the finger finds>: the finger, the page 1, 5 and 15 s after, and whether Android took the finger.
by_finger() {
  local s was=0 took; took=$(print_count accept)
  phone emu finger touch 1
  for s in 1 5 15; do
    sleep $((s - was)); was=$s
    at_point "$1" "$2, $s s after the finger"
    [ $s != 1 ] || phone emu finger remove
  done
  echo "   the fingers Android took, before and after: ${took:-not known}, $(print_count accept); KJB $(if plays > /dev/null; then echo plays; else echo "doesn't play"; fi)"
}
# unlock: by the PIN, KJB closed, so that none of its pages is in the way.
unlock() {
  phone shell am force-stop $app
  phone shell input keyevent KEYCODE_WAKEUP; phone shell wm dismiss-keyguard; sleep 3
  lock_page > /dev/null
  if [ "$(locked)" = locked ]; then phone shell input text $pin; phone shell input keyevent KEYCODE_ENTER; sleep 4; lock_page > /dev/null; fi
  [ "$(locked)" = unlocked ]
}
# finger_looks <old|new>: the finger with the lyrics page in front, once; then three times on the dark phone, whose page went with
# the light. Android doesn't ask a sensor on the back, as this phone's is, while an app's page lies over the lock screen
# (KeyguardUpdateMonitor.shouldListenForFingerprint): the first may leave the phone locked.
finger_looks() {
  local n
  unlock || { echo "LOOK: $1 version, the fingerprint: not reached, the PIN did not unlock the phone"; screen; return 0; }
  lyrics_ready "$1" || return 0
  phone shell input keyevent KEYCODE_SLEEP; sleep 8
  phone shell input keyevent KEYCODE_WAKEUP; sleep 5
  at_point "$1" "locked, the screen on"
  by_finger "$1" "the page in front"
  for n in 1 2 3; do
    phone shell input keyevent KEYCODE_SLEEP; sleep 8
    at_point "$1" "the phone dark, time $n"
    by_finger "$1" "the phone dark, time $n"
    [ "$1" = old ] || echo "a fingerprint, time $n: $(locked), the lyrics page $(sed -n 1p "$T/point.txt")" >> "$T/unlocks.txt"
  done
}

ready
songs
step "filled by 4.6.0's stores"
store_test old Fill460Test PHONE_DIR="$T/filled"
dpi=$(one wm density | grep -oE '[0-9]+' | tail -1)
size=$(one wm size | grep -oE '[0-9]+x[0-9]+' | tail -1)
[ "$size" = 1080x2400 ] || fail "the screen is $size, not 1080x2400"
sdk=$(one getprop ro.build.version.sdk)
phone shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural || true
# Android then logs each touch it hands to a window (InputTransport.cpp, at once on an emulator's build).
phone shell setprop log.tag.InputTransportPublisher DEBUG
one getevent -lp > "$T/devices.txt" || true
screen=$(python3 "$here/finger.py" find "$T/devices.txt") || screen=
sleep 5
bar=$(one settings get secure navigation_mode)
if [ "$bar" = 2 ]; then back=swipes; else back=buttons; fi
echo "$dpi dpi; the way Back is asked for, 2 for gestures: $bar, so by $back; the touch screen: ${screen:-none}; the old version is $was"
red=()
: > "$T/results.txt"; : > "$T/back-red.txt"; : > "$T/unlocks.txt"
for version in new old; do
  step "held, quick and slow pulls in the $version version"
  looks $version 2>&1 | sed -u 's/^RED at/LOOK: not reached, it ended at/' || true
done
step "how often"
sort "$T/results.txt" | uniq -c
python3 "$here/sheet.py" both "$T/results.txt"
if [ "$sdk" -lt 33 ]; then rested="the 300 ms rest was sent, not shown to arrive, on this Android; it supports the mend and doesn't prove it"
else rested="those counted rested 100 ms or more before the lift, by KJB's touch log"; fi
for sheet in player song; do
  gone=$(grep -cx "new, $sheet's menu, swipe: gone" "$T/results.txt" || true)
  missed=$(grep -c "^new, $sheet's menu, swipe: NOT " "$T/results.txt" || true)
  [ "$gone" = 8 ] || red+=("a quick swipe closed the $sheet's menu $gone of 8 times in the new version, $missed not reached")
  gone=$(grep -cx "new, $sheet's menu, held by finger.py: gone" "$T/results.txt" || true)
  missed=$((4 - $(grep "^new, $sheet's menu, held by finger.py: " "$T/results.txt" | grep -vc ": NOT " || true)))
  echo "LOOK: a held pull closed the $sheet's menu $gone of 4 times in the new version, $missed not reached; $rested"
  [ "$gone" = 4 ] || red+=("a held pull closed the $sheet's menu $gone of 4 times in the new version, $missed not reached")
done
phone shell settings put secure show_ime_with_hard_keyboard 1 || true
for version in old new; do
  step "Back on the sheets, the $version version"
  back_looks $version $back 2>&1 | sed -u 's/^RED at/LOOK: not reached, it ended at/' || true
done
[ -e "$T/backed-new" ] || echo "the looks at the new version ended early" >> "$T/back-red.txt"
[ ! -s "$T/back-red.txt" ] || red+=("Back in the new version: $(paste -sd, "$T/back-red.txt")")
for version in old new; do
  step "the lyrics over the lock screen, the $version version"
  lyrics_locked $version 2>&1 | sed -u 's/^RED at/LOOK: not reached, it ended at/' || true
done
step "the lyrics over the lock screen, unlocked by a fingerprint"
pin=1234; missed=
if enrol; then
  for version in old new; do finger_looks $version 2>&1 | sed -u 's/^RED at/LOOK: not reached, it ended at/' || true; done
else
  missed=": the fingerprint was not reached, Android's own pages did not come to an enrolled finger"
  echo "LOOK$missed"; screen
fi
# Android drops the fingerprints with the PIN.
phone shell locksettings clear --old $pin || true
sleep 5
echo "the PIN and the finger taken away; fingerprints left: $(print_count count || true)"
# The swipes up say nothing of an unlock: KJB's page closes by the first.
step "the unlocks of the new version"
cat "$T/unlocks.txt"
gone=$(grep -cE "^(Android's own word|a fingerprint, time [123]): unlocked, the lyrics page gone$" "$T/unlocks.txt" || true)
[ "$gone" = 4 ] || red+=("the lyrics page was seen gone after $gone of 4 unlocks of the new version$missed")
[ -e "$T/looked-old" ] && [ -e "$T/looked-new" ] || red+=("the looks at the menus ended early, for the reason above")
[ "$(hangs none)" = 0 ] || red+=("OPEN: System UI hung with KJB not open")
[ "$(hangs new)" = 0 ] || red+=("FINDING: System UI hung with the new version open")
now_at="what is judged"
[ ${#red[@]} = 0 ] || fail "$(printf '%s; ' "${red[@]}")the lines are above"
echo "LOOKED at the menus, Back by $back and the unlocks of both versions on Android $(one getprop ro.build.version.release)$([ "$(hangs before)" = 0 ] || echo "; System UI hung$(hung_before)")"
