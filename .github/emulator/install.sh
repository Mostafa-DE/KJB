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
"$bin/sdkmanager" emulator platform-tools "$image"
# Left to itself avdmanager put the phone where the emulator does not look on this runner: one folder, and found there.
mkdir -p "$HOME/.android/avd"
echo no | ANDROID_AVD_HOME="$HOME/.android/avd" "$bin/avdmanager" create avd -n kjb -k "$image" -d pixel_6
env -u ANDROID_AVD_HOME "$ANDROID_HOME/emulator/emulator" -list-avds | grep -x kjb
du -sh "$ANDROID_HOME/emulator" "$ANDROID_HOME/system-images"
df -h /
"$ANDROID_HOME/emulator/emulator" -accel-check
