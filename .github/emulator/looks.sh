#!/usr/bin/env bash
# What Back and a drag down do to KJB's sheets, in 4.6.0 and in the new KJB: printed for the reader, nothing is judged. Red only
# if the looks could not be made. Run by offline.sh from the new tree after update/build.sh.
# The check of the backups brings the taps and the looks on Back: its functions, down to where the check itself begins.
source <(sed '/^red=()$/,$d' "$(dirname "$0")/backup.sh")

# lies <words>: where the sheet with these words lies now; if it is gone, what the page says, and 1.
lies() {
  if see "$1" > /dev/null; then python3 "$here/sheet.py" lies "$T/page.xml" "$dpi" 2>&1 || true
  else echo "   the sheet is gone; the page: $(python3 "$here/page.py" "$T/page.xml" | sed -n 1,12p | tr -s ' \n' ' ' | cut -c1-300)"; return 1; fi
}
# moves <finger|swipe<ms>> <x> <from> <to>: what the phone is told. finger: down, 20 moves and up, each sent for itself. swipe:
# Android's own, which waits for KJB at each step and sends no more moves once its time is over.
moves() {
  local n line
  if [ "$1" != finger ]; then echo "input swipe $2 $3 $2 $4 ${1#swipe}"; return 0; fi
  line="input motionevent DOWN $2 $3"
  for n in $(seq 20); do line+="; sleep 0.025; input motionevent MOVE $2 $(($3 + ($4 - $3) * n / 20))"; done
  echo "$line; input motionevent UP $2 $4"
}
# drag <song|player> <handle|header|content|scrolled> <finger|swipe<ms>> [back]: on a sheet just opened, or 4 s after a Back.
# Scrolled: its content is pushed up first, and the finger lands on it as on "content".
drag() {
  local words shots=/data/local/tmp part=$2 x from to there n
  echo "-- $1's sheet, a drag down from its ${2/scrolled/scrolled content} by $3${4:+, 4 s after a Back}"
  phone logcat -c
  if [ "$1" = song ]; then words="~Play next"; go -a app.lyrify.action.FAVOURITES; press "~More for" || true
  else words="~Repeat a part"; go --es app.lyrify.destination player; press "More options" || true; fi
  if ! await "$words"; then echo "LOOK: not reached"; words; return 0; fi
  if [ -n "${4:-}" ]; then
    phone shell input keyevent KEYCODE_BACK; sleep 4
    if ! see "$words" > /dev/null; then echo "LOOK: Back closed it, no drag"; return 0; fi
  fi
  if [ "$2" = scrolled ]; then
    part=content
    x=$(one wm size | grep -oE '[0-9]+x[0-9]+' | tail -1)
    phone shell "$(moves finger $((${x%x*} / 2)) $((${x#*x} * 70 / 100)) $((${x#*x} * 35 / 100)))"; sleep 2
  fi
  # Twice, a second apart: whether it has come to rest.
  lies "$words" || true; sleep 1; lies "$words" || true
  if ! python3 "$here/sheet.py" spot "$T/page.xml" "$dpi" $part > "$T/spot.txt" 2>&1; then cat "$T/spot.txt"; echo "LOOK: not dragged"; return 0; fi
  read -r x from to there < "$T/spot.txt"
  echo "   the finger from $x $from to $x $to; it lands on the height of: $there"
  phone shell "screencap $shots/0.raw; echo down \$(date +%T.%N); $(moves "$3" $x $from $to); echo up \$(date +%T.%N)
    for n in 1 2 3 4; do echo picture \$n \$(date +%T.%N); screencap $shots/\$n.raw; done" | tr -d '\r' | sed -E 's/(\.[0-9]{3})[0-9]*$/\1/; s/^/   /'
  lies "$words" || true; sleep 3
  if lies "$words"; then n="still there"; else n=gone; fi
  for x in 0 1 2 3 4; do phone exec-out "cat $shots/$x.raw" > "$T/$x.raw"; done
  python3 "$here/sheet.py" shots "$T"/{0,1,2,3,4}.raw || true
  phone logcat -d -v time --pid="$(one pidof $app || true)" > "$T/drag.log" || true
  grep -E 'Skipped [0-9]+ frames|Davey!' "$T/drag.log" | tail -8 | cut -c1-160 | sed 's/^/   /' || echo "   no skipped frames in KJB's log since the sheet was asked for"
  echo "LOOK: $1's sheet, from its ${2/scrolled/scrolled content} by $3${4:+, after a Back}: $n"
  # The next one on a KJB at rest, not one just started.
  if [ "$n" != gone ]; then phone shell am force-stop $app; start > /dev/null; sleep 10; fi
}
# looks <old|new>: a song's sheet first; the player's and the last ones are left out after 25 minutes.
looks() {
  local look sheet back= from=$SECONDS
  [ "$1" = old ] || back=back
  phone uninstall $app
  fresh "$T/$1.apk" "$T/filled"
  start
  if await "Skip What's new" || await "Skip What's new"; then
    back_on "What's new" "Skip What's new" button
    # Closed by the look, as it stayed there: it comes once more.
    if [ -z "$(one pidof $app || true)" ]; then start; await "Skip What's new" || await "Skip What's new" || true; fi
    if at=$(see "Skip What's new"); then phone shell input tap $at; sleep 3; fi
  else
    echo "LOOK: What's new did not come in 2 minutes"
  fi
  for sheet in song player; do
    for look in "content finger" "content swipe400" "content swipe1500" "handle finger" "header finger" "scrolled finger" \
      ${back:+"content swipe400 back" "content finger back"}; do
      if [ $((SECONDS - from)) -lt 1500 ]; then drag $sheet $look; else echo "LOOK: left out for the time: $sheet $look"; fi
    done
    if [ $sheet = song ]; then song_sheet button; typed_sheet; else player_sheet button; fi
  done
  for look in "song_sheet swipe" "player_sheet swipe"; do
    if [ $((SECONDS - from)) -lt 1500 ]; then $look; else echo "LOOK: left out for the time: $look"; fi
  done
  echo "these looks took $((SECONDS - from)) s"
  touch "$T/looked-$1"
}

ready
songs
step "filled by 4.6.0's stores"
store_test old Fill460Test PHONE_DIR="$T/filled"
dpi=$(one wm density | grep -oE '[0-9]+' | tail -1)
phone shell settings put secure show_ime_with_hard_keyboard 1 || true
phone shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural || true
sleep 5
echo "$dpi dpi; the way Back is asked for, 2 for gestures: $(one settings get secure navigation_mode)"
for version in new old; do
  step "Back and a drag down in the $version version, not judged"
  looks $version 2>&1 | sed -u 's/^RED at/LOOK: not reached, it ended at/' || true
done
[ -e "$T/looked-old" ] && [ -e "$T/looked-new" ] || fail "the looks ended early, for the reason above"
echo "LOOKED at both versions on Android $(one getprop ro.build.version.release)"
