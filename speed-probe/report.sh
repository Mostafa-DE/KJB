#!/bin/bash
# Throwaway: what the watch saw, then each test's time and the list check.
touch "$1.stop"; cat "$1"; exec python3 -I "$(dirname "$0")/cases.py"
