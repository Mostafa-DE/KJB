# Sourced: starts the phone "kjb" as emulator-5554, offline twice over, and waits till it is up. Every adb call names it.
set -euo pipefail
export ANDROID_SERIAL=emulator-5554 ADB="$ANDROID_HOME/platform-tools/adb"
phone() { "$ADB" -s emulator-5554 "$@"; }
if [ -n "$(ip route)" ] || [ "$(ip -o link show up | grep -vc ': lo:')" != 0 ]; then echo "there is a way out: not started"; exit 1; fi
"$ANDROID_HOME/emulator/emulator" -avd kjb -port 5554 -no-window -no-audio -no-boot-anim -no-snapshot -memory 4096 -gpu swiftshader \
  > "$RUNNER_TEMP/emulator.log" 2>&1 &
emulator=$!
trap 'phone emu kill || true' EXIT
up=0
for _ in $(seq 120); do
  kill -0 "$emulator" 2> /dev/null || { tail -50 "$RUNNER_TEMP/emulator.log"; echo "the emulator ended"; exit 1; }
  if [ "$(phone shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" = 1 ]; then up=1; break; fi
  sleep 5
done
[ "$up" = 1 ] || { tail -50 "$RUNNER_TEMP/emulator.log"; echo "not up in 10 minutes"; exit 1; }
echo "up after ${SECONDS} s, Android $(phone shell getprop ro.build.version.sdk)"
phone shell cmd connectivity airplane-mode enable
[ "$(phone shell settings get global airplane_mode_on | tr -d '\r')" = 1 ] || { echo "no airplane mode"; exit 1; }
abis=$(phone shell getprop ro.product.cpu.abilist)
echo "runs $abis"
[[ "$abis" == *arm64-v8a* ]] || { echo "KJB is arm64 alone: this image can't run it"; exit 1; }
