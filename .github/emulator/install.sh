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
echo no | "$bin/avdmanager" create avd -n kjb -k "$image" -d pixel_6
du -sh "$ANDROID_HOME/emulator" "$ANDROID_HOME/system-images"
df -h /
"$ANDROID_HOME/emulator/emulator" -accel-check
