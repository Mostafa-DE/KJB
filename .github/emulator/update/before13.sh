# Sourced by update.sh on Android 11 and 12 alone, where the released 4.6.0 ends as it starts: what a friend there meets.
# Each part is a process of its own, so that a red in one still lets the others be seen.
fault="java.lang.RuntimeException: Permission $app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION is required by your application to receive broadcasts, please add it to your manifest"

# part <name> <function>
part() {
  local code=0
  step "$1"
  (trap told EXIT; "$2") &
  wait $! || code=$?
  [ $code = 0 ] || red+=("$1")
}
# ended: KJB is closed, and Android's own "keeps stopping" page with it, which would lie over the next one.
ended() { phone shell am force-stop $app; phone shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS > /dev/null; }
none_there() { ended; phone uninstall $app > /dev/null 2>&1 || true; }
# dies <seconds>: waits so long since the start for a crash; its first line in $why, or nothing.
dies() {
  why=
  while [ -z "$why" ] && [ $((SECONDS - opened_at)) -lt "$1" ]; do sleep 2; said > "$T/said-now.txt"; why=$(died); done
}
# press <page> <button>: the button once it is there, or KJB's death in $why.
press() {
  local at flat=0 until=$((SECONDS + 60))
  [ -z "$why" ] || return 0
  on=$1
  while [ $SECONDS -lt $until ]; do
    said > "$T/said-now.txt"; why=$(died)
    [ -z "$why" ] || return 0
    if page && at=$(python3 "$here/page.py" "$T/page.xml" "$2") && sized; then tap_at $at; echo "\"$1\": $2"; sleep 3; return 0; fi
    sleep 2
  done
  words; fail "no \"$2\"$(unsized) on \"$1\", the page is above"
}
# set_up: through the first set-up by its buttons. The songs are allowed as Android's own switch does it, KJB in the back.
set_up() {
  phone shell input keyevent KEYCODE_HOME; sleep 2
  phone shell appops set $app MANAGE_EXTERNAL_STORAGE allow
  opened
  press "the first page" "Get started"
  press "Find your music" "Continue"
  press "Other music apps" "Not now"
  press "You're ready" "Skip tour"
}
# playing <when>: KJB's own session says so, within 30 s.
playing() {
  local until=$((SECONDS + 30))
  while :; do
    alive
    one dumpsys media_session > "$T/session.txt"
    [ -s "$T/session.txt" ] || fail "Android's sessions can't be read"
    grep -A15 "package=$app" "$T/session.txt" | cut -c1-200 > "$T/kjb-session.txt" || true
    if grep -E 'state=(PLAYING\(3\)|3),' "$T/kjb-session.txt"; then echo "KJB plays, $1"; return 0; fi
    [ $SECONDS -lt $until ] || break
    sleep 3
  done
  cat "$T/kjb-session.txt"
  fail "KJB does not play, $1"
}
# heard: a song for 30 s, then the screen off and on, all in the process KJB was opened as.
heard() {
  playing "asked to"
  sleep 30; playing "30 s later"
  phone shell input keyevent KEYCODE_SLEEP; sleep 5
  [ "$(one dumpsys power | grep -o 'mWakefulness=[A-Za-z]*' | sort -u)" != mWakefulness=Awake ] || fail "the screen did not go off"
  playing "the screen off"
  phone shell input keyevent KEYCODE_WAKEUP; phone shell wm dismiss-keyguard; sleep 5
  playing "the screen on again"
  echo "still the same process, $process"
}
# whats_new: whether What's new lies over the page.
whats_new() {
  for _ in $(seq 5); do
    if page; then
      if python3 "$here/page.py" "$T/page.xml" "Skip What's new" > /dev/null; then echo there; else echo gone; fi
      return 0
    fi
    sleep 2
  done
  echo "the page can't be read"
}
# looks: for the reader and never judged, as in the backup check: does Back put What's new away, or a drag down?
looks() {
  local is; is=$(whats_new)
  echo "LOOK: What's new, $((SECONDS - opened_at)) s after the start: $is"; screen
  [ "$is" = there ] || return 0
  phone shell input keyevent KEYCODE_BACK; sleep 4
  is=$(whats_new); echo "LOOK: What's new after Back: $is"; screen
  [ "$is" = there ] || return 0
  phone shell "s=\$(wm size | tail -1 | sed 's/.*: //'); w=\${s%x*}; h=\${s#*x}; input swipe \$((w / 2)) \$((h * 40 / 100)) \$((w / 2)) \$((h * 90 / 100)) 400"; sleep 4
  echo "LOOK: What's new after a drag down: $(whats_new)"
}

# state: of KJB's session, in $state.
state() {
  one dumpsys media_session > "$T/session.txt"
  [ -s "$T/session.txt" ] || fail "Android's sessions can't be read"
  state=$(grep -A15 "package=$app" "$T/session.txt" | sed -nE 's/.*PlaybackState \{state=([^,]*),.*/\1/p' || true)
}
is_playing='^(PLAYING\(3\)|3)$'; is_paused='^(PAUSED\(2\)|2)$'
# by_key <when> <state> <seconds> <command>: a media key, and KJB's state before it and once it is as asked or the time is over.
# Android gives the key to the app that made sound last, or to the receiver it keeps of that app; on a phone where nothing has
# played yet, to nobody.
by_key() {
  local before until
  state; before=$state
  phone shell "$4"; until=$((SECONDS + $3))
  while sleep 2; state; ! [[ "$state" =~ $2 ]] && [ $SECONDS -lt $until ]; do :; done
  echo "LOOK: $1, $4: state ${before:-none}, then ${state:-none}"
  sed -nE 's/^ *((Media button session is|Last MediaButtonReceiver:) .*)/   \1/p' "$T/session.txt" | cut -c1-200
  screen
}
# nothing_played: for the reader and never judged, with What's new open and with it away.
nothing_played() {
  local is; is=$(whats_new)
  by_key "nothing played yet, What's new $is" "$is_playing" 10 "input keyevent KEYCODE_MEDIA_PLAY"
  by_key "nothing played yet, What's new $is" "$is_playing" 10 "cmd media_session dispatch play"
}
skip_whats_new() { if [ "$(whats_new)" = there ]; then press "What's new" "Skip What's new"; fi; }
# by_button: the bar's own Play, as a person's first one on a phone must be. It says Pause if a key did reach KJB.
by_button() { state; if [[ "$state" =~ $is_playing ]]; then echo "a key has started it"; else press "KJB" "Play"; fi; }
song_sheet() {
  one am start -n $app/app.lyrify.ui.MainActivity -a app.lyrify.action.FAVOURITES; sleep 3
  press "Favourites" "~More for"
  for _ in $(seq 5); do
    if page && python3 "$here/page.py" "$T/page.xml" "~Play next" > /dev/null; then return 0; fi
    sleep 2
  done
  words; fail "no song's sheet"
}
# headset <what is open> [function that opens it]: Pause and then Play by the key, as a headset sends them, once KJB has played.
# The new KJB must do both. The sheet is opened in between: a page that moves with the song can't always be read.
judged=yes
headset() {
  by_key "KJB has played" "$is_paused" 30 "input keyevent KEYCODE_MEDIA_PAUSE"
  [ $judged = no ] || [[ "$state" =~ $is_paused ]] || fail "Pause by the key: KJB is not paused"
  ${2:-}
  by_key "KJB has played and is paused, $1" "$is_playing" 30 "input keyevent KEYCODE_MEDIA_PLAY"
  [ $judged = no ] || [[ "$state" =~ $is_playing ]] || fail "Play by the key, $1: KJB does not play"
  alive
}
# printed <name> <function>: 4.6.0 beside the new one, for the reader. Nothing in it is red.
printed() { step "$1"; (trap told EXIT; judged=no; "$2") 2>&1 | sed 's/^RED at/LOOK: not reached, it ended at/' || true; }

real_with_data() {
  local why
  none_there
  fresh "$T/real.apk" "$T/filled"
  opened
  dies 60
  echo "the real 4.6.0, set up and with data: ${why:-no crash in 60 s}, $((SECONDS - opened_at)) s after its start"
  [ "$why" = "$fault" ] || fail "the real 4.6.0 did not crash with the permission's words"
  screen
  ended
  copy fell
}
new_over_it() {
  local installed
  [ -d "$T/fell" ] || fail "the real 4.6.0 didn't leave its files"
  installed=$(since)
  [ -n "$installed" ] || fail "no install time"
  phone install -r "$T/new.apk"
  reach
  [ "$(since)" = "$installed" ] || fail "installed anew, not over the real 4.6.0"
  start; stays 180
  still; words
  leave new-over
}
# A finding for the reader, whatever it is: only a walk that can't be made is red.
real_from_nothing() {
  local why on="the first page"
  none_there
  phone install "$T/real.apk"
  reach
  opened
  dies 60
  [ -n "$why" ] || set_up
  if [ -z "$why" ]; then on="the shell, the set-up ended"; dies $((SECONDS - opened_at + 60)); fi
  words
  if [ -n "$why" ]; then
    echo "FINDING: the real 4.6.0, new on the phone, crashed at \"$on\", $((SECONDS - opened_at)) s after it was opened last: $why"
  else
    echo "FINDING: the real 4.6.0, new on the phone, did not crash, through the set-up and 60 s in the shell"
  fi
}
old_never_played() {
  local why= on
  none_there
  fresh "$T/old.apk" "$T/filled"
  start; stays 30
  nothing_played
  skip_whats_new
  nothing_played
}
new_with_data() {
  local why= on
  none_there
  fresh "$T/new.apk" "$T/filled"
  start; stays 180
  words
  nothing_played
  looks
  skip_whats_new
  nothing_played
  by_button
  heard
  headset "no sheet open"
  headset "a song's sheet open" song_sheet
}
old_has_played() {
  local why= on
  none_there
  fresh "$T/old.apk" "$T/filled"
  start; stays 30
  skip_whats_new
  by_button
  playing "asked to"
  headset "no sheet open"
  headset "a song's sheet open" song_sheet
}
new_from_nothing() {
  local why= on
  none_there
  phone install "$T/new.apk"
  reach
  opened; stays 180
  words
  set_up
  [ -z "$why" ] || fail "KJB crashed at \"$on\": $why"
  songs_listed; stays 60
  # No queue yet, so its icon's "Shuffle all" starts one.
  one am start -n $app/app.lyrify.ui.MainActivity -a app.lyrify.action.SHUFFLE_ALL
  heard
  one cat $data/files/datastore/settings.json > "$T/settings-now.json"
  grep -qE '"setupDone": ?true' "$T/settings-now.json" || fail "the set-up is not done"
  words
  phone shell am force-stop $app
  start; stays 60
  words
}

part "the real 4.6.0, set up and with data, crashes as it starts" real_with_data
part "the new KJB installed over the crashed real 4.6.0" new_over_it
part "the real 4.6.0, new on the phone" real_from_nothing
# Before the new one: once a KJB has played, Android keeps its receiver, and uninstalling does not end that.
printed "not judged: $was, a media key before anything has played" old_never_played
part "the new KJB, set up and with data" new_with_data
printed "not judged: $was, Play by its button, then by a media key" old_has_played
part "the new KJB, new on the phone" new_from_nothing
none_there
