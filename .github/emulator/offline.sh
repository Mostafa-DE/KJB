#!/usr/bin/env bash
# offline.sh <script>: runs it in a network of its own with nothing in it but loopback. The emulator's network is the
# computer's, so no app in it reaches any server, whatever host it names.
set -euo pipefail
sudo unshare --net -- bash -c 'ip link set lo up && exec runuser -u "$0" -- env HOME="$1" PATH="$2" ANDROID_HOME="$3" RUNNER_TEMP="$4" "$5"' \
  "$(id -un)" "$HOME" "$PATH" "$ANDROID_HOME" "$RUNNER_TEMP" "$1"
