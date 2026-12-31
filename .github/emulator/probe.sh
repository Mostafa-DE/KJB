#!/usr/bin/env bash
# What the release's checks need of an image: arm64 (boot.sh), root to read KJB's own files, room.
source "$(dirname "$0")/boot.sh"
phone root
phone wait-for-device
echo "adb is user $(phone shell id -u)"
phone shell df -h /data
free -h
