#!/bin/bash
# Gate (c)'s duplicate-class check, from A5 on (design section 4, A-60): assembleDebug lets a class defined in both :app
# and :shared through, since AGP dexes the project and the libraries apart. Usage: dexdup.sh <debug apk>. Lists every
# class descriptor defined more than once across the APK's classes*.dex; exit 1 if any, 2 if the APK cannot be read.
A=$(realpath "${1:?usage: dexdup.sh <debug apk>}") || exit 2
DEXDUMP=${DEXDUMP:-$HOME/Android/Sdk/build-tools/36.0.0/dexdump}
D=$(mktemp -d "${TMPDIR:-/tmp}/dexdup.XXXXXX") || exit 2
trap 'rm -rf "$D"' EXIT
(cd "$D" && unzip -q "$A" 'classes*.dex') || exit 2
for f in "$D"/classes*.dex; do "$DEXDUMP" "$f" | sed -n "s/^  Class descriptor  : '\(.*\)'$/\1/p"; done | sort > "$D/all.txt"
dup=$(uniq -d "$D/all.txt" | wc -l)
echo "dex files $(ls "$D"/classes*.dex | wc -l), classes $(wc -l < "$D/all.txt"), defined twice or more: $dup"
uniq -d "$D/all.txt" | head -20
[ "$dup" = 0 ]
