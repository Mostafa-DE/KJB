#!/usr/bin/env bash
# How often Android's System UI hangs after a restart of the phone: without KJB (none), with 4.6.0 (old) and with the new version (new),
# in the order of order.txt, each for ten minutes with what the check of the long queue did. That version is on the phone as it restarts, and
# Android's last player, which its System UI asks for a card by itself (AOSP's MediaResumeListener). A measurement and no gate: it ends well once every
# restart was looked at, whatever was seen. Run by offline.sh after "update/build.sh dev".
app=app.lyrify.debug
source "$(dirname "$0")/boot.sh"
source "$(dirname "$0")/update/kjb.sh"
# Seconds after the restart. In that check KJB played after 258 to 299 s and songs were tagged from 298 s on; the window was there by 476 s.
PLAY=260; TAG=300; LOOK=600

# Android's last player if it is KJB, with the time it was kept.
last_player() { one "cat /data/user_de/0/com.android.systemui/shared_prefs/media_control_prefs.xml /data/data/com.android.systemui/shared_prefs/media_control_prefs.xml 2> /dev/null | grep -oE '$app/[^/:]+/[0-9]+'" || true; }
posts() { grep -c "notification_enqueue.*,$app," "$T/now-events.txt" || true; }
# look: the phone's state in one line. In $hang: "window" when Android says that System UI doesn't respond, "event" when only its log does.
look() {
  local state windows pid
  state=$(one 'echo "$(cut -d. -f1 /proc/uptime) s up, load $(cut -d" " -f1-3 /proc/loadavg), $(grep MemAvailable /proc/meminfo | tr -s " ")"')
  one logcat -b events -d -v time -s am_anr:V notification_enqueue:V > "$T/now-events.txt"
  pid=$(one pidof $app || true)
  one dumpsys window > "$T/window.txt" || true
  if ! grep -q mCurrentFocus= "$T/window.txt"; then
    unread=$((unread + 1)); windows="its windows can't be read"
  else
    windows=$(grep -oE 'Application Not Responding: [A-Za-z0-9._]+' "$T/window.txt" | sort -u | xargs || true)
  fi
  echo "look, $((SECONDS - from)) s after the restart: $state, KJB's process ${pid:-none}, its posts $(posts)${windows:+, $windows}"
  case "$windows" in *com.android.systemui*) hang=window ;; *) ! grep -q 'am_anr.*,com\.android\.systemui,' "$T/now-events.txt" || hang=event ;; esac
}
# watch <seconds>: a look now, then one every 10 s till that long after the restart, or till System UI hangs. Then why.
watch() {
  while :; do
    look
    [ -z "$hang" ] || break
    [ $((SECONDS - from)) -lt "$1" ] || return 0
    sleep 10
  done
  at=$((SECONDS - from))
  # Android's window and its file of all threads come some seconds after the event.
  if [ $hang = event ]; then sleep 20; look; fi
  screen
  echo "LOOK: the runner: load $(cut -d' ' -f1-3 /proc/loadavg), $(free -m | sed -n 2p | tr -s ' ')"
  hang_why
}

# placed <old|new>: that version filled, started and played, till Android keeps it as its last player.
placed() {
  local was until
  was=$(last_player)
  fresh "$T/$1.apk" "$T/filled"
  start
  phone shell cmd media_session dispatch play
  until=$((SECONDS + 60))
  while kept=$(last_player); [ -z "$kept" ] || [ "$kept" = "$was" ]; do
    [ $SECONDS -lt $until ] || { kept=; echo "Android has not kept KJB as its last player in 60 s"; return 0; }
    sleep 5
  done
  echo "Android's last player: $kept"
}
# restarted <none|old|new>: the phone started again with no KJB on it, or with that version, which was playing.
restarted() {
  local before now until
  reach root
  phone uninstall $app > /dev/null 2>&1 || true
  kept=
  [ "$1" = none ] || placed "$1"
  # What Android kept of an earlier hang; the date is set to the same moment after each restart.
  phone shell 'rm -rf /data/anr/* /data/system/dropbox/*'
  before=$(one cat /proc/sys/kernel/random/boot_id)
  from=$SECONDS; until=$((SECONDS + 600))
  phone reboot
  # The system that is going still answers for a while: only another start's id counts.
  while :; do
    [ $SECONDS -lt $until ] || fail "the phone is not back after 10 minutes"
    sleep 5
    phone root > /dev/null 2>&1 || true
    now=$(one cat /proc/sys/kernel/random/boot_id 2> /dev/null || true)
    [ -n "$now" ] && [ "$now" != "$before" ] && [ "$(one getprop sys.boot_completed 2> /dev/null || true)" = 1 ] && break
  done
  ready
  # Every post since the start is counted from it.
  phone logcat -b events -G 16M
  [ "$(one settings get global airplane_mode_on)" = 1 ] || fail "no airplane mode any more"
}
# tag <name>: a hundred songs tagged again, a second apart, far from the one playing. In all three: Android's own work is the same.
tag() {
  python3 "$here/songs.py" again "$T/again-$1" "$T/again.txt" "$1"
  phone push "$T/again-$1" "/data/local/tmp/again-$1"; phone push "$T/again.txt" /data/local/tmp/again.txt
  phone shell "n=0; while read -r song; do cp \"/data/local/tmp/again-$1/\$n.mp3\" \"\$song\"; content call --uri content://media/ --method scan_file --arg \"\$song\" < /dev/null > /dev/null & n=\$((n + 1)); sleep 1; done < /data/local/tmp/again.txt; wait"
}
# measure <none|old|new>: what is done after one restart, till the ten minutes are over or System UI hangs.
measure() {
  # With the seconds since the phone's start, and in its words what KJB was started for.
  one logcat -b events -d -v monotonic -s am_proc_start:V | grep ",$app," | cut -c1-250 > "$T/by-itself.txt" || true
  if [ -s "$T/by-itself.txt" ]; then echo "Android started KJB by itself:"; cat "$T/by-itself.txt"; else echo "Android has not started KJB by itself"; fi
  watch 0; [ -z "$hang" ] || return 0
  if [ "$1" != none ]; then
    phone uninstall $app
    fresh "$T/$1.apk" "$T/filled"
    watch 0; [ -z "$hang" ] || return 0
    start
  fi
  watch $PLAY; [ -z "$hang" ] || return 0
  # To KJB's session itself: a key goes to the window on top.
  [ "$1" = none ] || phone shell cmd media_session dispatch play
  watch $TAG; [ -z "$hang" ] || return 0
  tag "$1" > "$T/tag.txt" 2>&1 &
  tagging=$!
  watch $LOOK
}
# row <name> <none|old|new|first>: one restart's result, in one line to count by. A hang before any process of KJB counts for no version.
row() {
  local when="no hang" counts="counts for $2"
  if [ "$2" = first ]; then counts="not counted"; fi
  if [ -n "$hang" ]; then
    when="it hung $(cat "$T/hung/when.txt")"
    case "$2:$when" in
      none:* | first:* | *" after "*) ;;
      *"when not known") grep -q "am_proc_start.*,$app," "$T/hung/events.txt" || counts="LEFT OUT, no process of KJB yet" ;;
      *) counts="LEFT OUT, no process of KJB yet" ;;
    esac
  fi
  echo "ROW Android $sdk | $1 | ${hang:-nothing} | $counts | $([ -n "$hang" ] && echo "seen $at s after the restart" || echo "looked for $((SECONDS - from)) s") | $when | KJB's posts $(posts) | looks not read $unread | last player before the restart: ${kept:-not KJB}" | tee -a "$T/rows.txt"
}

sdk=$(one getprop ro.build.version.sdk); read -r -a order < "$T/order.txt"
[ ${#order[@]} -gt 0 ] || fail "no order"
: > "$T/now-events.txt"
from=0; hang=; at=; unread=0; tagging=; kept=
ready
# From the next start on: the log of a whole start and ten minutes stays.
phone shell setprop persist.logd.size 16M
songs
step "filled by 4.6.0's stores"
store_test old Fill460Test PHONE_DIR="$T/filled"
grep 'Paper Boat' "$IDS" | sed -n 3001,3100p | cut -f1 > "$T/again.txt"
[ "$(wc -l < "$T/again.txt")" = 100 ] || fail "not a hundred songs to tag"
step "does Android connect to a player by Media3 (360196209, on for apps made for a newer Android)"
one dumpsys platform_compat > "$T/compat.txt" || true
grep -m1 360196209 "$T/compat.txt" || echo "not known to this Android, or not to be read ($(wc -l < "$T/compat.txt") lines)"
step "before any restart, with no KJB yet"
watch 0; row "first start" first

turn=0
for condition in "${order[@]}"; do
  turn=$((turn + 1))
  # A hung System UI may keep no last player.
  if [ -n "$hang" ]; then step "after the hang: the phone started again, not counted"; restarted none; fi
  hang=; at=; unread=0; tagging=
  step "restart $turn, $condition: the phone started again"
  restarted "$condition"
  server=$(one pidof system_server)
  step "restart $turn, $condition"
  measure "$condition"
  if [ -n "$(one pidof $app || true)" ]; then
    one dumpsys media_session > "$T/session.txt" || true
    grep -A15 "package=$app" "$T/session.txt" | grep -oE 'state=PlaybackState \{state=[^,]*|queueTitle=.*' || echo "no session of KJB"
  fi
  row "$condition, restart $turn" "$condition"
  if [ -z "$hang" ]; then
    [ "$(one pidof system_server)" = "$server" ] || fail "Android's own process ended meanwhile: this restart can't be counted"
    [ "$condition" = none ] || [ -n "$(one pidof $app || true)" ] || fail "KJB is gone: this restart can't be counted"
  fi
  # Every song whole before the next restart.
  [ -z "$tagging" ] || wait "$tagging" || { tail -5 "$T/tag.txt"; fail "the songs were not tagged: this restart can't be counted"; }
done
step "the restarts of this job"
cat "$T/rows.txt"
echo "MEASURED: all ${#order[@]} restarts looked at. This says nothing by itself: the counts of all jobs are read by the note's rules"
