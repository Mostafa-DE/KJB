#!/usr/bin/env bash
# install.sh <api>: Google's emulator and the google_apis image of that Android, and a phone "kjb" of it.
set -euo pipefail
image="system-images;android-$1;google_apis;x86_64"
bin="$ANDROID_HOME/cmdline-tools/latest/bin"
# GitHub's own step for /dev/kvm (changelog, 2024-04-02).
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules
sudo udevadm control --reload-rules
sudo udevadm trigger --name-match=kvm
df -h /
(yes || true) | "$bin/sdkmanager" --licenses > /dev/null
# A download can arrive broken (run 51990647636): what is there of it is set aside, and the same is asked for again, twice at most.
for try in 1 2 3; do
  if "$bin/sdkmanager" emulator platform-tools "$image" 2>&1 | tee "$RUNNER_TEMP/sdk-$try.txt"; then break; fi
  grep -q 'Error on ZipFile' "$RUNNER_TEMP/sdk-$try.txt" || { echo "RED: sdkmanager failed, its own words above"; exit 1; }
  [ $try != 3 ] || { echo "RED: an archive arrived broken three times"; exit 1; }
  echo "an archive arrived broken, try $try; set aside:"
  mkdir "$RUNNER_TEMP/broken-$try"
  for part in .downloadIntermediates .temp; do
    [ ! -e "$ANDROID_HOME/$part" ] || mv "$ANDROID_HOME/$part" "$RUNNER_TEMP/broken-$try/"
  done
  find "$RUNNER_TEMP/broken-$try" -type f -size +1M -exec ls -l {} +
done
# Left to itself avdmanager put the phone where the emulator does not look on this runner: one folder, and found there.
mkdir -p "$HOME/.android/avd"
echo no | ANDROID_AVD_HOME="$HOME/.android/avd" "$bin/avdmanager" create avd -n kjb -k "$image" -d pixel_6
env -u ANDROID_AVD_HOME "$ANDROID_HOME/emulator/emulator" -list-avds | grep -x kjb
du -sh "$ANDROID_HOME/emulator" "$ANDROID_HOME/system-images"
df -h /
"$ANDROID_HOME/emulator/emulator" -accel-check
