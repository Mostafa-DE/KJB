#!/bin/sh
# back.sh <once|rest> <words> <KJB's package> <touch screen's file, or -> <from x> <y> <to x> <ms>: on the phone itself, one swipe for
# Back on a page that is still to come or there already. The touch screen is open before the page comes, so nothing is lost between
# the words and the first touch. once: as soon as the words are in the page's tree. rest: once two looks, the second begun 200 ms
# after the first, have the page at the same place. Android's own look first waits till the page has reported no change for a second,
# so the words are never seen sooner than that; KJB's last frames (back-frames.txt) tell whether it still moved. finger.py plays the finger, through the input, when it reads GO; with - it is
# Android's own `input swipe`. Stops at a file back.stop, or after 150 s: then it says LEFT and nothing is touched.
mode=$1 words=$2 app=$3 screen=$4
cd "$(dirname "$0")" || exit 1
up() { cut -d' ' -f1 /proc/uptime; }
events() { dumpsys input | sed -n '/RecentQueue/,/PendingEvent/p;/PendingEvent/q'; }
windows() { echo "WINDOWS $(dumpsys window windows | grep -c "Window #.*$app/")"; }
rm -f back.stop
[ "$screen" = - ] || exec 3> "$screen"
end=$(($(date +%s) + 150)) was=
while :; do
  if [ -e back.stop ] || [ "$(date +%s)" -ge $end ]; then echo LEFT; exit; fi
  rm -f back.xml
  uiautomator dump "$PWD/back.xml" < /dev/null > /dev/null 2>&1
  now=$(tr '>' '\n' < back.xml 2> /dev/null | grep -i "$words" | tail -1 | grep -o 'bounds="[^"]*"')
  if [ -z "$now" ]; then sleep 0.2; continue; fi
  echo "SEEN $(up) $now"
  if [ "$mode" = once ] || [ "$now" = "$was" ]; then break; fi
  was=$now; sleep 0.2
done
echo "START $(cut -d' ' -f22 "/proc/$(pidof -s "$app")/stat")"
dumpsys window > back-windows.txt
echo GO
if [ "$screen" = - ]; then
  a=$(date +%s%N); input swipe "$5" "$6" "$7" "$6" "$8" < /dev/null; echo "WENT $(date +%s%N) - $a"
else
  cat >&3; exec 3>&-
fi
sleep 1
echo "LIST $(up)"; events > back.txt
windows
dumpsys gfxinfo "$app" framestats > back-frames.txt
sleep 2; windows; sleep 2; windows
events >> back.txt
