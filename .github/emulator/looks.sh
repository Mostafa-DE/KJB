#!/usr/bin/env bash
# Three questions on KJB's menus, in the new KJB and in 4.6.0: whether a finger held still before its lift closes one, how often a
# quick swipe down does, and what a slow drag does to one scrolled equally far. Then one on the lyrics over the lock screen: are
# they gone once the phone is unlocked, by Android's own word and by a fingerprint? And whether Back closes a sheet. 4.6.0 is
# printed beside. And the words that are new: on What's new's first card, and where a backup's passphrase is set.
# Judged in the new KJB: every quick swipe and every held pull by finger.py closes its menu, Back closes every
# sheet, the page is gone after each unlock; what was not reached is red too, not green. A pull that Android 12.0's own Back took
# is void, named and sent again, 3 times at most; from two voids more than in the old version on it is red. A swipe for Back is told by finger.py and
# judged by Android's own word on whether it sent a Back; the rule is in update/backs.py. Red as well if KJB stopped responding, or
# Android's System UI did: with the new KJB open, or installed and not open, or unread when, or four times in a step.
# On the Back that did not close What's new on Android 12 in run 52094399015: `uiautomator dump` hands out the words only after a second
# in which the page reported no change (DumpCommand.java, line 91, uiAutomation.waitForIdle(1000, 1000 * 10), the same on 11, 12, 14
# and 16). So that page had been quiet for about a second before the swipe, and one still coming up is ruled out as the cause as far
# as Android's reader can tell. No swipe here goes sooner than those words either.
# Run by offline.sh from the new tree after update/build.sh.
# The check of the backups brings the taps: its functions, down to where the check itself begins.
source <(sed '/^red=()$/,$d' "$(dirname "$0")/backup.sh")

# The finger of run 51990647636: from 40 to 90 % of the phone's height, in the middle, between two tiles.
x=540 from=960 to=2160 shots=/data/local/tmp

# THREE SWITCHES, set by hand before the push, and printed.
# mend: "with" on a head that has the mend of a Back lost now and then from a finger on the cards, else "without": then that series is
# printed and not judged.
mend=with
# only_backs: with the sha of 4.7.0's head of 27 December the swipes for Back run alone, as its pulls and unlocks were read in run
# 52094399015; refused where the tree beside .github is not that head's. Empty, and everything runs, as it must on any other head.
only_backs=
# passphrase_words: "new" on a head whose passphrase sheet says what it doesn't lock, else "as before": then they are not looked for.
passphrase_words=new
[ "$passphrase_words" = new ] || [ "$passphrase_words" = "as before" ] || fail "passphrase_words is \"$passphrase_words\", not new or as before"
[ $mend = with ] || [ $mend = without ] || fail "mend is \"$mend\", not with or without"
if [ -n "$only_backs" ]; then
  tree=$(git ls-tree HEAD | grep -v $'\t.github$' | sha256sum | cut -d' ' -f1)
  [ "$only_backs $tree" = "1955de6ad059485ad472f98f7502e44d420b14c0 342d2e3339feba79c4b718df6f6f06ba35188978dff8a14213ed3d31e9908c91" ] ||
    fail "only_backs is for the app of 1955de6ad alone, and this is not it ($only_backs, $tree)"
  echo "THE SWIPES FOR BACK ALONE: pulls and unlocks not run here, see 52094399015"
fi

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
  # There without a size: looked for anew.
  [ -n "$at" ] || await "$opener" place || return 1
  tap_at $at; tapped=$at; sleep 1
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
# how much of the picture stayed as it was in $alike, whether Android took the finger away meanwhile in $stolen.
pull() {
  local n line ms= hold= end=$to over=400 rest=10 begins="log -t Look 'pull begins'"
  case "$1" in *held) end=$((from + 700)) over=1500 ;; esac
  [ "$1" != held ] || { rest=300; hold="sleep 0.3; "; }
  phone logcat -c || true
  if [ "$by" = finger.py ]; then
    python3 "$here/finger.py" play $x $from $end $over $rest 1080 2400 ${screen#* } | phone shell "screencap $shots/0.raw; $begins; cat > ${screen%% *}; screencap $shots/1.raw"
  else
    line="input swipe $x $from $x $end $over"
    if [ "$1" = slow ] || [ "$1" = held ]; then
      line="input motionevent DOWN $x $from"
      for n in $(seq 20); do line+="; sleep 0.025; input motionevent MOVE $x $((from + (end - from) * n / 20))"; done
      line+="; ${hold}input motionevent UP $x $end"
    fi
    # The phone's shell counts in 32 bits: the difference is taken here.
    ms=$(one "screencap $shots/0.raw; $begins; a=\$(date +%s%N); $line; b=\$(date +%s%N); screencap $shots/1.raw; echo \$b - \$a" | tail -1)
    if [[ "$ms" =~ ^[0-9]+\ -\ [0-9]+$ ]]; then ms=$(((ms) / 1000000)); else ms=; fi
  fi
  become
  phone logcat -d -v time -s InputTransport:D InputDispatcher:I Look:I > "$T/touches.txt" || true
  touched=$(python3 "$here/sheet.py" touches "$T/touches.txt" $app)
  stolen=$(python3 "$here/sheet.py" stolen "$T/touches.txt" $app "$sdk")
  for n in 0 1; do phone exec-out "cat $shots/$n.raw" > "$T/$n.raw"; done
  alike=$(python3 "$here/sheet.py" same "$T/0.raw" "$T/1.raw") || alike=100
  told="pulled $((end - from)) px; picture 1 is $alike % as before;${ms:+ $ms ms by the clock of the phone;} $touched; stealing touch: $stolen; the menu was opened by a tap at $tapped"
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
  local result told= rest was try still high tile want=40 by="Android's input" what="$1, $2's menu, $3"
  case "$3" in *held) [ -z "$screen" ] || by=finger.py; what+=" by $by" ;; esac
  # 4.6.0's menu of the player has no more than 50 px to scroll, on Android 14.
  [ "$2" = player ] || want=200
  if [ $SECONDS -gt $ends ]; then result="NOT DONE, no time left"
  elif ! menu_opened; then result="NOT DONE, the menu is not open and at rest"; told="the page: $(python3 "$here/page.py" "$T/page.xml" | tr -s ' \n' ' ' | cut -c1-200)"
  else
    rest=$place
    if [ "$3" = slow ] && ! scrolled $want; then result="NOT EQUAL, not dragged"; told="scrolled $far px, not $want"
    else
      was=$place
      # VOID, on Android 12.0 alone: the menu is still there, and this pull's own log has Back's steal from KJB. That Back judged the
      # pull by the touch before it, the tap on a button at the edge (EdgeBackGestureHandler.java, lines 749 to 755; 12.1 has it mended).
      # Android 12 logs no touch, but a steal needs a finger that is down and names the windows it is down on (InputDispatcher.cpp,
      # pilferPointers): so KJB's window in that line stands for the DOWN.
      # The same pull goes again on the menu left open: the taken pull's own DOWN, far from the edge, has cleared that tap. Waiting
      # doesn't, and opening the menu anew would tap there again.
      for try in 1 2 3; do
        pull "$3"
        result=$now
        if [ "$now" != "still there" ] || [[ "$stolen" != *"from KJB"* ]]; then break; fi
        result="NOT DONE, Android took the finger from KJB"
        if [ "$sdk" != 31 ] || ! [[ "$stolen" =~ by\ [^,]*edge-swipe[^,]*,\ from\ KJB ]]; then break; fi
        echo "$what" >> "$T/pull-voids.txt"
        echo "LOOK: $what, $4: VOID, try $try of 3, not counted: $(awk '/pull begins/ { on = 1 } on && / is stealing /' "$T/touches.txt" | paste -sd'|'); $told"
        if [ $try = 3 ]; then result+=" 3 times running"
        elif ! at_rest || [ "$place" != "$was" ]; then result+=", and the menu is not as it was for another try"; break; fi
      done
      # Where Android's log says nothing at all, a picture that moved says that the touches arrived.
      if [[ "$result" != NOT* ]] && [ "$now" != gone ] && [[ "$touched" != "KJB got"* ]] && [[ "$touched" = none* || "$alike" -gt 98 ]]; then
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
  if await "Skip What's new" place || await "Skip What's new" place; then tap_at $at; sleep 3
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
# words_look: the new version's own words, read off its pages; each line that is as it must be goes to $T/words.txt.
words_look() {
  phone uninstall $app
  fresh "$T/new.apk" "$T/filled"
  opened=$SECONDS; start
  if await "Skip What's new" place || await "Skip What's new" place; then
    if on "~Skip a few songs, then stay with one: Autoplay goes on with songs like that one, and Smart shuffle mixes some in." > /dev/null; then echo "the first card" >> "$T/words.txt"; fi
    words; tap_at $at; sleep 3
  else echo "LOOK: What's new did not come in 2 minutes"; fi
  [ "$passphrase_words" = new ] || return 0
  in_kjb
  tap Huddle; tap "More options"; tap "Backup passphrase"
  if see "~Your songs, playlists, plays, searches and settings are never locked." > /dev/null; then echo "the passphrase sheet" >> "$T/words.txt"; fi
  words
}
# print_count <count|accept>: Android's own number for this phone's one user: its fingerprints, or how often it took one.
print_count() { one dumpsys fingerprint > "$T/prints.txt"; sed -nE "s/.*\"prints\":\[\{\"id\":0,[^}]*\"$1\":([0-9]+).*/\1/p" "$T/prints.txt" | sed -n 1p; }
# enrol: a PIN, and one fingerprint through Android's own pages; 1 when Android doesn't count that one. The finger on the sensor is
# the emulator's own (developer.android.com, emulator console). Android 16 has the introduction and the sensor's pages in one
# activity, so there the buttons tell: "I agree", which is "More" till the page is scrolled to its end, and "Next" on Android 11.
# With none of them it is the sensor's turn. A touch that leaves the page as it was is never given again, the next way is taken:
# 1 a tap, 2 a finger, 3 the page scrolled by hand.
enrol() {
  local turn name button way=1 flat=0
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
          for button in "I agree" Next More; do if at=$(on "$button") && sized; then break; fi; done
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
      1) tap_at $at ;;
      2) finger $at ;;
      3) swipe 70 30 ;;
      *) echo "LOOK: \"$button\" leads on by no tap, no finger and no scroll"; return 1 ;;
    esac
  done
  [ $flat = 0 ] || echo "LOOK: no button$(unsized) on Android's page"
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

# back_words <on|off>: Android's own words on a Back in its log: its report of each gesture, from Android 13 on the hand-over too.
back_words() {
  local off=0 text=disable-text
  [ "$1" = off ] || off= text=enable-text
  phone shell cmd stats print-logs $off || true
  [ "$sdk" -ge 33 ] || return 0
  phone shell wm logging $text WM_DEBUG_BACK_PREVIEW || true
  phone shell dumpsys activity service com.android.systemui/.SystemUIService WMShell protolog $text WM_SHELL_BACK_PREVIEW || true
}
# asked_back <once|rest> <coming|there> <words> <finger|android> <from x> <y> <to x> <ms>: one swipe for Back by back.sh, on a page
# that is there or that comes with KJB's start, made here once the phone waits for it. Android's word in $word and $said, how it went
# in $went, how things stood at the first touch in $stood, KJB's windows 1, 3 and 5 s after the lift in $windows. 1: no such page.
asked_back() {
  local since focus words=${3#\~} way=$4 at_x=$5 at_y=$6 to_x=$7 ms=$8 device=- run
  words=${words%%\'*}
  since=$(one "date '+%m-%d %H:%M:%S.000'")
  [ "$way" = android ] || device=${screen%% *}
  run="sh $shots/back.sh $1 '$words' $app $device $at_x $at_y $to_x $ms"
  # Gone before finger.py looks for its word there.
  rm -f "$T/after.txt"
  if [ "$way" = finger ]; then
    python3 "$here/finger.py" across $at_y $at_x $to_x $ms 0 1080 2400 ${screen#* } "$T/after.txt" 2> "$T/went.txt" | phone shell "$run" > "$T/after.txt" &
  else
    phone shell "$run" > "$T/after.txt" < /dev/null &
  fi
  if [ "$2" = coming ]; then
    until [ -e "$T/after.txt" ]; do sleep 0.1; done
    sleep 1; start > /dev/null
  fi
  wait $! || true
  grep -q '^GO' "$T/after.txt" || return 1
  if [ "$way" = finger ]; then went=$(cat "$T/went.txt")
  else
    went=$(sed -nE 's/^WENT ([0-9]+ - [0-9]+)$/\1/p' "$T/after.txt")
    went="${went:+$(((went) / 1000000)) ms with its start by the clock of the phone}"
  fi
  windows=$(sed -n 's/^WINDOWS //p' "$T/after.txt" | paste -sd ' ')
  for name in back back-windows back-frames; do one "cat $shots/$name.txt" > "$T/$name.txt" || true; done
  phone logcat -d -v time -T "$since" > "$T/back-log.txt" || true
  read -r word said <<< "$(python3 "$here/backs.py" sent "$T/back.txt" "$T/back-log.txt" "$sdk")"
  stood=$(python3 "$here/backs.py" before "$T/after.txt" "$T/back-windows.txt" "$T/back.txt" "$T/back-frames.txt" $ms)
  # A Back goes to the window in front.
  focus=$(grep -oE 'mCurrentFocus=.*' "$T/back-windows.txt" | tail -1)
  [[ "$focus" == *"$app/"* ]] || { word=unread; said="KJB was not in front: $focus; $said"; }
}
# why_open <what>: for the reader, what tells why a page did not close or no Back was named: its list, its own gesture, the
# log, the screen.
why_open() {
  local since
  echo "-- $1: Android's last events, 1 and 5 s after"; cut -c1-330 "$T/back.txt"
  echo "-- System UI on the touches at its edge"
  one dumpsys activity service com.android.systemui/.SystemUIService 2> /dev/null | grep -E 'Gesture \[|mEdgeWidth|mIsBackGestureAllowed|mDisabledForQuickstep|mInRejectedExclusion|mExcludeRegion' | tail -14 | cut -c1-330 || true
  echo "-- KJB, System UI and Android's input, the last minute; lines of statsd since the swipe: $(grep -c statsd "$T/back-log.txt" || true)"
  since=$(date -d "$(one "date '+%Y-%m-%d %H:%M:%S'") 60 seconds ago" '+%m-%d %H:%M:%S.000')
  phone logcat -d -v time -T "$since" | tr -d '\r' | grep -E "\( *$(one pidof $app || echo none)\)|KJB|$app|Choreographer|InputDispatcher|EdgeBack|BackPreview|BackNavigation|statsd.*\(224\)|[tT]riggerBack|not responding" | grep -v InputTransport | tail -120 | cut -c1-260 || true
  if [ $page = there ] && [ "$(ls "$T"/seen-*.raw 2> /dev/null | wc -l)" -lt 6 ]; then
    phone exec-out screencap > "$T/seen-$SECONDS$RANDOM.raw"
    echo "-- the screen, a PNG in base64"; python3 "$here/backs.py" picture "$(ls -t "$T"/seen-*.raw | head -1)" || true
  fi
  echo "-- so far"
}
# back_told <what> <series> <how many> <asked_back's>: one swipe, its line and its result; the page is $page. 1: no such page.
back_told() {
  local what=$1 series=$2 many=$3 version card name word= said= went= stood= windows= cause; shift 3
  version=$(cat "$T/installed.txt")
  asked_back "$@" || return 1
  one "cat $shots/back.xml" > "$T/before.xml"
  card=$(python3 "$here/page.py" "$T/before.xml" | grep -oiE 'card [0-9]+ of [0-9]+' | tail -1 || true)
  if see "$3" > /dev/null; then page=there; else page=gone; fi
  asked=$word
  echo "LOOK: $version, $what: the page $page, a Back $word ($said); ${went:-its time not known}; $stood; KJB's windows 1, 3 and 5 s after: $windows${card:+; $card in front}"
  echo "$version|$series|$many|$word|$page" >> "$T/backs.txt"
  if [ $page = there ] && { [ $word = none ] || [ $word = silent ]; }; then
    cause=$(python3 "$here/backs.py" why "$T/after.txt" "$T/back.txt" "$T/back-frames.txt" "$4" "$8") || cause="unknown|not read"
    echo "LOOK: $version, $what: VOID, ${cause#*|}"
    echo "$version|${cause%%|*}|$series" >> "$T/voids.txt"
  fi
  if [ $page = there ] || [ $word != sent ]; then why_open "$version, $what"; fi
}
# put_away <words>: a page left open closed for the next look, by a drag down, else with KJB.
put_away() {
  swipe 40 90; sleep 3
  if see "$1" > /dev/null; then echo "LOOK: a drag down did not close it either"; phone shell am force-stop $app; else echo "LOOK: a drag down did"; fi
}
# swiped_shut <sheet> <words>: in place of back_on's swipe, on an open sheet. A swipe without a Back says nothing of KJB: it is
# made again, three times at most, and only the last one counts; the others stay in the results as voids of no series.
swiped_shut() {
  local n
  [ -n "$screen" ] || { back_red "$1: no touch screen for a finger"; return 0; }
  for n in 1 2 3; do
    back_told "$1, 2 px from the edge, try $n" "$1 by a swipe" 1 once there "$2" finger 2 1200 540 200 || { back_red "$1: gone before the swipe"; return 0; }
    if [ $page = gone ] || [ $asked = sent ] || [ $asked = unread ] || [ $n = 3 ]; then break; fi
    sed -i '$s/|1|/|0|/' "$T/backs.txt"
  done
  [ $page = gone ] || put_away "$2"
}
# as_updated: KJB closed, with the filled phone's settings, so that its next start brings What's new, as after an update.
as_updated() { phone shell "am force-stop $app; cat $shots/settings.json > $data/files/datastore/settings.json"; }
# reader_fit: before anything else, whether the reader hears a Back on this Android at all, on What's new of 4.6.0: $T/reader-fit when
# it did. A page that goes with no Back named: not fit. No Back and the page there says nothing: three tries at most.
reader_fit() {
  local n page= asked= opened=$SECONDS
  phone uninstall $app
  fresh "$T/old.apk" "$T/filled"
  phone shell "cp $data/files/datastore/settings.json $shots/settings.json"
  trap 'phone shell touch $shots/back.stop; wait' EXIT
  for n in 1 2 3; do
    as_updated
    if ! back_told "the reader's own swipe, try $n" "the reader's own swipe" 1 once coming "Skip What's new" finger 2 1200 540 200; then
      echo "LOOK: What's new of 4.6.0 did not come, no swipe"; see "Skip What's new" > /dev/null || words
      continue
    fi
    if [ $asked = sent ]; then echo "LOOK: the reader heard the Back"; touch "$T/reader-fit"; return 0; fi
    echo "-- every line of the log since the swipe with statsd or Back in it"; grep -iE 'statsd|back' "$T/back-log.txt" | tail -60 | cut -c1-260 || true
    if [ $page = gone ]; then echo "LOOK: the page went and the reader heard no Back"; return 0; fi
    put_away "Skip What's new"
  done
}
# new_again <cold|settings>: What's new opened anew, by KJB's start, or by its row in Settings, which stays in sight under the sheet;
# by a start where that is not reached.
new_again() {
  opened_by=$1
  if [ "$1" = settings ]; then
    if [ -z "$row" ]; then
      if (in_kjb; tap Tools; tap Settings; seek "What's new"; swipe 60 40) > "$T/way.txt" 2>&1; then row=$(see "What's new") || row=; fi
      [ -n "$row" ] || { echo "LOOK: Settings was not reached, What's new opened cold: $(tail -1 "$T/way.txt")"; row=none; }
    fi
    if [ "$row" != none ]; then
      tap_at $row; sleep 1
      if await "Skip What's new"; then return 0; fi
      row=none
    fi
    opened_by=cold
  fi
  as_updated
  start > /dev/null
  await "Skip What's new" || await "Skip What's new"
}
# back_series <old|new> <plan>: What's new opened and swiped, as the plan's steps say: <kind>:<times>[:<cold|settings>].
# once and rest: a finger from 2 px, after a start of KJB, as soon as Android's reader lets the page's words through, or once the page
# is at rest.
# android: as once, by `input swipe`, as in the looks before this one. cards: a quick flick that starts on the cards, 20 dp in, at rest.
back_series() {
  local version=$1 step kind how times n try skip dots y row= from_s=$SECONDS mode come what page asked opened=$SECONDS; shift
  phone uninstall $app
  fresh "$T/$version.apk" "$T/filled"
  phone shell "cp $data/files/datastore/settings.json $shots/settings.json"
  # KJB's start may end this round: then no finger may be left waiting for a page.
  trap 'phone shell touch $shots/back.stop; wait' EXIT
  for step in "$@"; do
    IFS=: read -r kind times how <<< "$step"
    mode=rest come=coming
    case $kind in once) mode=once what="finger 2 1200 540 200" ;; rest) what="finger 2 1200 540 200" ;; android) mode=once what="android 2 1200 540 200" ;; esac
    [ -n "$screen" ] || [ $kind = android ] || { echo "LOOK: no touch screen for a finger"; continue; }
    for n in $(seq "$times"); do
      if [ $((SECONDS - series_from)) -gt 2100 ]; then echo "LOOK: $version, $kind: left out, 35 minutes are over"; continue; fi
      for try in 1 2; do
        if [ $kind = cards ]; then
          come=there
          new_again "$how" || { echo "LOOK: $version, $kind: What's new did not come"; words; continue; }
          skip=$(on "Skip What's new") && dots=$(on "~card 1 of ") && [ -n "$skip" ] && [ -n "$dots" ] || { echo "LOOK: $version: the cards were not found"; words; continue; }
          y=$(((${skip#* } + ${dots#* }) / 2)) what="finger $((20 * dpi / 160)) $y 540 120"
        else
          opened_by=cold; as_updated
        fi
        if back_told "${named[$kind]}, opened ${opened_by/settings/from Settings}, $n" "${named[$kind]}" ${many[$kind]} $mode $come "Skip What's new" $what; then
          [ $page = gone ] || put_away "Skip What's new"
          break
        fi
        echo "LOOK: $version, $kind: What's new did not come, no swipe"; see "Skip What's new" > /dev/null || words
      done
    done
  done
  echo "this series took $((SECONDS - from_s)) s"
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
phone push "$here/back.sh" $shots/back.sh
echo "A HEAD $mend THE MEND of a Back lost from a finger on the cards: that series is $([ $mend = with ] && echo judged || echo "printed and NOT JUDGED")"
red=()
: > "$T/results.txt"; : > "$T/words.txt"; : > "$T/back-red.txt"; : > "$T/unlocks.txt"; : > "$T/backs.txt"; : > "$T/voids.txt"; : > "$T/pull-voids.txt"
if [ $back = swipes ]; then
  step "the reader of Back first, on 4.6.0"
  [ -n "$screen" ] || fail "OPEN: no touch screen for a finger, no swipe for Back can be judged"
  back_words on
  reader_fit 2>&1 | sed -u 's/^RED at/LOOK: not reached, it ended at/' || true
  back_words off
  [ -e "$T/reader-fit" ] || fail "OPEN: no Back was heard on this Android, so nothing more is run and nothing is judged; its own words are above, how to read them is at the top of update/backs.py"
  : > "$T/backs.txt"; : > "$T/voids.txt"
fi
# Not indented, so that what was read before stays as it was.
if [ -z "$only_backs" ]; then
step "the words that are new; those of the passphrase sheet: $passphrase_words"
words_look 2>&1 | sed -u 's/^RED at/LOOK: not reached, it ended at/' || true
grep -qx "the first card" "$T/words.txt" || red+=("the new words of the first card were not seen")
[ "$passphrase_words" != new ] || grep -qx "the passphrase sheet" "$T/words.txt" || red+=("the new words of the passphrase sheet were not seen")
for version in new old; do
  step "held, quick and slow pulls in the $version version"
  looks $version 2>&1 | sed -u 's/^RED at/LOOK: not reached, it ended at/' || true
done
step "how often"
sort "$T/results.txt" | uniq -c
python3 "$here/sheet.py" both "$T/results.txt"
if [ "$sdk" -lt 33 ]; then rested="the 300 ms rest was sent, not shown to arrive, on this Android; it supports the mend and doesn't prove it"
else rested="those counted rested 100 ms or more before the lift, by KJB's touch log"; fi
# stolen_of <pull>: of the new version's, how many Android took the finger from; nothing for none.
stolen_of() { local n; n=$(grep -c "^new, $1: NOT DONE, Android took the finger from KJB" "$T/results.txt") && echo " ($n as Android took the finger from KJB)" || true; }
for sheet in player song; do
  gone=$(grep -cx "new, $sheet's menu, swipe: gone" "$T/results.txt" || true)
  missed=$(grep -c "^new, $sheet's menu, swipe: NOT " "$T/results.txt" || true)
  [ "$gone" = 8 ] || red+=("a quick swipe closed the $sheet's menu $gone of 8 times in the new version, $missed not reached$(stolen_of "$sheet's menu, swipe")")
  gone=$(grep -cx "new, $sheet's menu, held by finger.py: gone" "$T/results.txt" || true)
  missed=$((4 - $(grep "^new, $sheet's menu, held by finger.py: " "$T/results.txt" | grep -vc ": NOT " || true)))
  echo "LOOK: a held pull closed the $sheet's menu $gone of 4 times in the new version, $missed not reached$(stolen_of "$sheet's menu, held by finger.py"); $rested"
  [ "$gone" = 4 ] || red+=("a held pull closed the $sheet's menu $gone of 4 times in the new version, $missed not reached$(stolen_of "$sheet's menu, held by finger.py")")
done
# voids_in <old|new>: how many pulls were void in that version, and of which kind.
voids_in() { sed -n "s/^$1, //p" "$T/pull-voids.txt" | sort | uniq -c | awk '{ n += $1; sub(/^ +/, ""); of = of (of ? "; " : "") $0 } END { print n + 0 (of ? " (" of ")" : "") }'; }
pulled="PULLS VOID, taken by Android's own Back: $(voids_in new) in the new version, $(voids_in old) in $was"
[ $(($(grep -c "^new, " "$T/pull-voids.txt" || true) - $(grep -c "^old, " "$T/pull-voids.txt" || true))) -lt 2 ] ||
  red+=("look into it: two or more pulls void in the new version beyond those in $was")
echo "LOOK: $pulled"
fi
phone shell settings put secure show_ime_with_hard_keyboard 1 || true
[ $back != swipes ] || back_words on
for version in old new; do
  step "Back on the sheets, the $version version"
  back_looks $version $back 2>&1 | sed -u 's/^RED at/LOOK: not reached, it ended at/' || true
done
# The versions take turns. On Android 12, where one was missed on 27 December, 25 swipes each, else 6.
if [ $back = swipes ]; then
  series_from=$SECONDS
  declare -A many=([once]=2 [rest]=1 [cards]=3) named=(
    [once]="What's new, 2 px from the edge, as soon as Android's reader lets the words through" [rest]="What's new, 2 px from the edge, at rest" [cards]="What's new, from on the cards"
    [android]="What's new, by input swipe, as soon as Android's reader lets the words through (only a Back that was sent counts)")
  [ $mend = with ] || named[cards]+=" (not judged)"
  first="once:1 cards:2:cold" second="once:1 rest:1 cards:1:cold"
  if [ "$sdk" = 31 ] || [ "$sdk" = 32 ]; then
    many=([once]=5 [rest]=5 [cards]=10 [android]=5)
    first="once:3 android:3 rest:2 cards:5:settings" second="once:2 android:2 rest:3 cards:5:settings"
  fi
  for plan in "$first" "$second"; do
    for version in new old; do
      step "What's new and swipes for Back, the $version version: $plan"
      back_series $version $plan 2>&1 | sed -u 's/^RED at/LOOK: not reached, it ended at/' || true
    done
  done
  back_words off
  step "Android's word on each swipe for Back"
  awaited=()
  for kind in once rest cards android; do [ -z "${many[$kind]:-}" ] || awaited+=("${named[$kind]}|${many[$kind]}"); done
  python3 "$here/backs.py" judge "$T/backs.txt" "$T/backs-red.txt" "${awaited[@]}" | tee "$T/backs-said.txt"
  while read -r line; do red+=("$line"); done < "$T/backs-red.txt"
else
  red+=("OPEN: this phone has no swipe for Back")
  echo "BACKS NOT JUDGED IN THE NEW VERSION: this phone has no swipe for Back" > "$T/backs-said.txt"
fi
[ -e "$T/backed-new" ] || echo "the looks at the new version ended early" >> "$T/back-red.txt"
[ ! -s "$T/back-red.txt" ] || red+=("Back in the new version: $(paste -sd, "$T/back-red.txt")")
if [ -z "$only_backs" ]; then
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
fi
[ "$(hangs none)" = 0 ] || red+=("OPEN: System UI hung with KJB not open")
[ "$(hangs new)" = 0 ] || red+=("FINDING: System UI hung with the new version open")
step "each swipe for Back once more: a head $mend the mend"
cat "$T/backs-said.txt"
backs="$(tail -1 "$T/backs-said.txt"). $(python3 "$here/backs.py" voids "$T/voids.txt")" looked="the new words, the menus, Back by $back and the unlocks"
[ -z "$only_backs" ] || { looked="Back by $back alone"; backs+=". PULLS AND UNLOCKS NOT RUN HERE, see 52094399015"; }
[ -z "${pulled:-}" ] || backs+=". $pulled"
now_at="what is judged"
[ ${#red[@]} = 0 ] || fail "$(printf '%s; ' "${red[@]}")the lines are above; $backs"
echo "LOOKED at $looked of both versions on Android $(one getprop ro.build.version.release)$([ "$(hangs before)" = 0 ] || echo "; System UI hung$(hung_before)"); $backs"
